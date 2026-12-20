/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.Format;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayabilityStatus;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.PlayerResponse;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.Status;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.StreamingData;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.ThumbnailEntry;
import app.morphe.extension.shared.innertube.PlayerResponseOuterClass.VideoDetails;
import app.morphe.extension.shared.patches.BaseInAppDownloadsPatch;
import app.morphe.extension.shared.settings.SharedYouTubeSettings;
import app.morphe.extension.shared.spoof.requests.StreamingDataRequest;

/**
 * Fetches deobfuscated downloadable format options &amp; video metadata from YouTube's InnerTube API
 * using {@link BaseInAppDownloadsPatch#DOWNLOAD_CLIENTS}.
 */
public final class DownloadStreamResolver {

    public static final class ResolvedVideo {
        public final String videoId;
        public final String title;
        public final String channel;
        public final long durationMs;
        @Nullable
        public final String thumbnailUrl;
        public final List<DownloadFormatOption> options;
        @Nullable
        public final String errorMessage;

        private ResolvedVideo(
                String videoId,
                String title,
                String channel,
                long durationMs,
                @Nullable String thumbnailUrl,
                List<DownloadFormatOption> options,
                @Nullable String errorMessage) {
            this.videoId = videoId;
            this.title = title;
            this.channel = channel;
            this.durationMs = Math.max(0L, durationMs);
            this.thumbnailUrl = thumbnailUrl;
            this.options = options;
            this.errorMessage = errorMessage;
        }
    }

    private DownloadStreamResolver() {
    }

    public static ResolvedVideo resolve(String videoId) {
        try {
            StreamingDataRequest.StreamData streams = StreamingDataRequest.fetchRequestForDownload(
                    videoId,
                    BaseInAppDownloadsPatch.DOWNLOAD_CLIENTS,
                    BaseInAppDownloadsPatch.DOWNLOAD_CLIENTS.get(0)
            ).getStream();
            if (streams == null) {
                return new ResolvedVideo(videoId, videoId, "", 0L,
                        fallbackThumbnailUrl(videoId), List.of(), "Could not fetch video streams");
            }

            PlayerResponse response = PlayerResponse.parseFrom(streams.streamingData());
            if (response.hasPlayabilityStatus()) {
                PlayabilityStatus status = response.getPlayabilityStatus();
                if (status.hasStatus() && status.getStatus() != Status.OK) {
                    String reason = status.hasReason() ? status.getReason() : status.getStatus().name();
                    return new ResolvedVideo(videoId, videoId, "", 0L,
                            fallbackThumbnailUrl(videoId), List.of(), reason);
                }
            }

            String title = videoId;
            String channel = "";
            long durationMs = 0L;
            String thumbnailUrl = fallbackThumbnailUrl(videoId);
            if (response.hasVideoDetails()) {
                VideoDetails details = response.getVideoDetails();
                if (details.hasTitle() && !details.getTitle().isBlank()) {
                    title = details.getTitle();
                }
                if (details.hasOwnerChannelName() && !details.getOwnerChannelName().isBlank()) {
                    channel = details.getOwnerChannelName();
                }
                if (details.hasLengthSeconds()) {
                    long sec = details.getLengthSeconds();
                    if (sec > 0L) {
                        durationMs = sec * 1000L;
                    }
                }
                if (details.hasThumbnail()) {
                    int maxWidth = -1;
                    for (ThumbnailEntry entry : details.getThumbnail().getThumbnailsList()) {
                        if (entry.hasUrl() && !entry.getUrl().isEmpty() && entry.getWidth() >= maxWidth) {
                            maxWidth = entry.getWidth();
                            thumbnailUrl = entry.getUrl();
                        }
                    }
                }
            }

            List<DownloadFormatSelector.RawStream> rawStreams = new ArrayList<>();
            long maxFormatDurationMs = durationMs;
            if (response.hasStreamingData()) {
                StreamingData sd = response.getStreamingData();
                collectRawStreams(sd.getAdaptiveFormatsList(), rawStreams);
                if (rawStreams.isEmpty()) {
                    collectRawStreams(sd.getFormatsList(), rawStreams);
                }
                if (maxFormatDurationMs <= 0L) {
                    for (Format f : sd.getAdaptiveFormatsList()) {
                        if (f.getApproxDurationMs() > maxFormatDurationMs) {
                            maxFormatDurationMs = f.getApproxDurationMs();
                        }
                    }
                }
            }

            String preferredLang = SharedYouTubeSettings.DOWNLOAD_AUDIO_LANGUAGE.get();
            List<DownloadFormatOption> options = DownloadFormatSelector.selectOptions(
                    rawStreams, preferredLang, streams.client().getUserAgent());
            if (options.isEmpty()) {
                return new ResolvedVideo(videoId, title, channel, maxFormatDurationMs, thumbnailUrl,
                        List.of(), "No downloadable streams found");
            }
            return new ResolvedVideo(videoId, title, channel, maxFormatDurationMs, thumbnailUrl, options, null);
        } catch (Exception ex) {
            Logger.printException(() -> "DownloadStreamResolver failed for " + videoId, ex);
            return new ResolvedVideo(videoId, videoId, "", 0L,
                    fallbackThumbnailUrl(videoId), List.of(),
                    ex.getMessage() != null ? ex.getMessage() : "Stream resolution error");
        }
    }

    /**
     * Resolves fresh stream URLs matching a previously selected {@link DownloadTask} after pause/expiry.
     */
    @Nullable
    public static DownloadFormatOption resolveMatchingOption(DownloadTask task) {
        ResolvedVideo resolved = resolve(task.videoId);
        if (resolved.options.isEmpty()) {
            return null;
        }
        for (DownloadFormatOption option : resolved.options) {
            if (option.isAudioOnly == task.isAudioOnly
                    && option.videoItag == task.videoItag
                    && option.audioItag == task.audioItag) {
                return option;
            }
        }
        // Fallback to closest matching container/type if an itag rotated on server.
        for (DownloadFormatOption option : resolved.options) {
            if (option.isAudioOnly == task.isAudioOnly && option.isWebm == task.isWebm) {
                return option;
            }
        }
        return resolved.options.get(0);
    }

    private static void collectRawStreams(List<Format> formats,
                                          List<DownloadFormatSelector.RawStream> out) {
        for (Format format : formats) {
            if (!format.hasUrl() || format.getUrl().isEmpty()) {
                continue;
            }
            long length = format.getContentLength();
            if (length <= 0L && format.getApproxDurationMs() > 0L && format.getBitrate() > 0) {
                length = (format.getApproxDurationMs() * (long) format.getBitrate()) / 8_000L;
            }
            String trackId = null;
            String displayName = null;
            boolean isDefault = false;
            if (format.hasAudioTrack()) {
                var track = format.getAudioTrack();
                trackId = track.hasId() ? track.getId() : null;
                displayName = track.hasDisplayName() ? track.getDisplayName() : null;
                isDefault = track.getAudioIsDefault();
            }
            out.add(new DownloadFormatSelector.RawStream(
                    format.getItag(),
                    format.getMimeType(),
                    format.getWidth(),
                    format.getHeight(),
                    format.getFps(),
                    format.getBitrate(),
                    length,
                    format.getUrl(),
                    trackId,
                    displayName,
                    isDefault
            ));
        }
    }

    public static String fallbackThumbnailUrl(String videoId) {
        return "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
    }
}

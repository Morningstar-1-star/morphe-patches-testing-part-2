/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure format selection policy for pairing adaptive video streams with mux-compatible audio streams
 * and ranking resolution choices cleanly.
 */
public final class DownloadFormatSelector {

    /**
     * Snapshot of a single format stream parsed from PlayerResponse.
     */
    public record RawStream(
            int itag,
            String mimeType,
            int width,
            int height,
            int fps,
            int bitrate,
            long contentLength,
            @Nullable String url,
            @Nullable String audioTrackId,
            @Nullable String audioDisplayName,
            boolean audioIsDefault
    ) {
        public boolean isAudio() {
            return mimeType != null && mimeType.startsWith("audio/");
        }

        public boolean isVideo() {
            return mimeType != null && mimeType.startsWith("video/");
        }

        public boolean isWebm() {
            return mimeType != null && mimeType.contains("/webm");
        }

        public boolean isAvc() {
            return mimeType != null && mimeType.contains("avc1");
        }

        public boolean isAv1() {
            return mimeType != null && mimeType.contains("av01");
        }

        public boolean isVp9() {
            return mimeType != null && (mimeType.contains("vp9") || mimeType.contains("vp09"));
        }

        public boolean isMp4Audio() {
            return mimeType != null && mimeType.startsWith("audio/mp4");
        }
    }

    private DownloadFormatSelector() {
    }

    /**
     * Groups available adaptive/progressive streams into sorted {@link DownloadFormatOption}s.
     * Prefers MP4 (AVC + AAC) up to 1080p for broad device player compatibility, and pairs
     * VP9/AV1 at 1440p+ with a matching container audio track so {@code MediaMuxer} succeeds cleanly.
     */
    public static List<DownloadFormatOption> selectOptions(
            List<RawStream> streams,
            @Nullable String preferredAudioLanguage,
            String userAgent) {
        if (streams == null || streams.isEmpty()) {
            return Collections.emptyList();
        }

        List<RawStream> mp4Audios = new ArrayList<>();
        List<RawStream> webmAudios = new ArrayList<>();
        List<RawStream> videos = new ArrayList<>();

        for (RawStream stream : streams) {
            if (stream.url() == null || stream.url().isEmpty()) {
                continue;
            }
            if (stream.isAudio()) {
                if (stream.isWebm()) {
                    webmAudios.add(stream);
                } else if (stream.isMp4Audio()) {
                    mp4Audios.add(stream);
                }
            } else if (stream.isVideo() && stream.height() > 0) {
                videos.add(stream);
            }
        }

        RawStream bestMp4Audio = pickBestAudio(mp4Audios, preferredAudioLanguage);
        RawStream bestWebmAudio = pickBestAudio(webmAudios, preferredAudioLanguage);

        Map<Integer, RawStream> bestVideoByHeight = new HashMap<>();
        for (RawStream video : videos) {
            int height = video.height();
            boolean compatibleAudioExists = video.isWebm() ? bestWebmAudio != null : bestMp4Audio != null;
            if (!compatibleAudioExists) {
                continue;
            }
            RawStream existing = bestVideoByHeight.get(height);
            if (existing == null || scoreVideoCandidate(video) > scoreVideoCandidate(existing)) {
                bestVideoByHeight.put(height, video);
            }
        }

        List<DownloadFormatOption> options = new ArrayList<>();
        List<Integer> heights = new ArrayList<>(bestVideoByHeight.keySet());
        heights.sort(Comparator.reverseOrder());

        for (int height : heights) {
            RawStream video = bestVideoByHeight.get(height);
            if (video == null) {
                continue;
            }
            boolean webm = video.isWebm();
            RawStream audio = webm ? bestWebmAudio : bestMp4Audio;
            if (audio == null) {
                continue;
            }
            String ext = webm ? ".webm" : ".mp4";
            String mime = webm ? "video/webm" : "video/mp4";
            String label = buildQualityLabel(video);
            options.add(new DownloadFormatOption(
                    video.itag(),
                    audio.itag(),
                    video.height(),
                    video.fps(),
                    false,
                    webm,
                    label,
                    ext,
                    mime,
                    Math.max(0L, video.contentLength()),
                    Math.max(0L, audio.contentLength()),
                    video.url(),
                    audio.url(),
                    userAgent
            ));
        }

        // Progressive fallback (e.g., itag 18/22 with muxed audio+video) when no adaptive pair exists.
        if (options.isEmpty()) {
            List<RawStream> fallbackVideos = new ArrayList<>(videos);
            fallbackVideos.sort((a, b) -> Integer.compare(b.height(), a.height()));
            for (RawStream video : fallbackVideos) {
                boolean webm = video.isWebm();
                options.add(new DownloadFormatOption(
                        video.itag(),
                        0,
                        video.height(),
                        video.fps(),
                        false,
                        webm,
                        buildQualityLabel(video),
                        webm ? ".webm" : ".mp4",
                        webm ? "video/webm" : "video/mp4",
                        Math.max(0L, video.contentLength()),
                        0L,
                        video.url(),
                        null,
                        userAgent
                ));
            }
        }

        RawStream audioOnly = bestMp4Audio != null ? bestMp4Audio : bestWebmAudio;
        if (audioOnly != null) {
            boolean webm = audioOnly.isWebm();
            String ext = webm ? ".webm" : ".m4a";
            String mime = webm ? "audio/webm" : "audio/mp4";
            String trackSuffix = audioOnly.audioDisplayName() != null && !audioOnly.audioDisplayName().isEmpty()
                    ? "Audio (" + audioOnly.audioDisplayName() + ")"
                    : (webm ? "Audio (Opus)" : "Audio (M4A)");
            options.add(new DownloadFormatOption(
                    0,
                    audioOnly.itag(),
                    0,
                    0,
                    true,
                    webm,
                    trackSuffix,
                    ext,
                    mime,
                    0L,
                    Math.max(0L, audioOnly.contentLength()),
                    null,
                    audioOnly.url(),
                    userAgent
            ));
        }
        return options;
    }

    @Nullable
    private static RawStream pickBestAudio(List<RawStream> candidates, @Nullable String preferredLang) {
        if (candidates.isEmpty()) {
            return null;
        }
        String normPref = preferredLang == null ? "" : preferredLang.trim().toLowerCase(Locale.US);
        RawStream best = null;
        int bestScore = Integer.MIN_VALUE;
        for (RawStream candidate : candidates) {
            int score = 0;
            String trackId = candidate.audioTrackId() == null ? "" : candidate.audioTrackId().toLowerCase(Locale.US);
            if (!normPref.isEmpty() && (trackId.equals(normPref) || trackId.startsWith(normPref + "."))) {
                score += 1_000_000;
            } else if (candidate.audioIsDefault() || trackId.endsWith(".4")) {
                score += 100_000;
            }
            // Prefer AAC/Opus around 128-192kbps over ultra-low 48kbps streams.
            score += Math.min(50_000, candidate.bitrate() / 10);
            if (candidate.contentLength() > 0L) {
                score += 1_000;
            }
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private static long scoreVideoCandidate(RawStream video) {
        long score = 0L;
        if (video.height() <= 1080) {
            // Prefer AVC (MP4 H.264) for fastest hardware playback & broad gallery support.
            if (video.isAvc()) score += 30_000_000L;
            else if (video.isVp9()) score += 20_000_000L;
            else if (video.isAv1()) score += 10_000_000L;
        } else {
            // 1440p / 2160p: prefer hardware-decoded VP9 (.webm) over software-heavy AV1 on mid-range SoCs.
            if (video.isVp9()) score += 30_000_000L;
            else if (video.isAvc()) score += 25_000_000L;
            else if (video.isAv1()) score += 10_000_000L;
        }
        if (video.fps() >= 50) {
            score += 5_000_000L;
        }
        score += Math.min(4_000_000L, video.bitrate() / 100L);
        return score;
    }

    private static String buildQualityLabel(RawStream video) {
        StringBuilder sb = new StringBuilder();
        sb.append(video.height()).append('p');
        if (video.fps() >= 50) {
            sb.append(video.fps());
        }
        if (video.height() >= 2160) {
            sb.append(" (4K)");
        } else if (video.height() >= 1440) {
            sb.append(" (2K)");
        } else if (video.height() >= 1080) {
            sb.append(" (HD)");
        }
        return sb.toString();
    }
}

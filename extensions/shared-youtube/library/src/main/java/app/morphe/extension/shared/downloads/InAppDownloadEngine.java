/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.ParcelFileDescriptor;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.patches.OfflineVideoExporter;

/**
 * Resumable chunked HTTP Range downloader &amp; {@link MediaMuxer} exporter running independently
 * of ExoPlayer's {@code PriorityTaskManager} so video playback and minimization never stall downloads.
 */
public final class InAppDownloadEngine {

    /** 8 MiB HTTP range chunk avoids YouTube un-ranged stream throttling while minimizing round-trips. */
    private static final long CHUNK_SIZE_BYTES = 8L * 1024 * 1024;
    private static final int IO_BUFFER_SIZE = 64 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 25_000;
    private static final int MAX_RETRIES = 3;

    public interface ServiceCallback {
        void onTaskNotificationUpdate(DownloadTask task);

        void onTaskFinished(DownloadTask task, boolean success, @Nullable String errorMessage);
    }

    private static final Map<String, DownloadFormatOption> cachedOptions = new ConcurrentHashMap<>();
    private static final Set<String> pauseRequestedIds = ConcurrentHashMap.newKeySet();
    private static final Set<String> cancelRequestedIds = ConcurrentHashMap.newKeySet();

    private InAppDownloadEngine() {
    }

    public static void cacheOption(String taskId, DownloadFormatOption option) {
        cachedOptions.put(taskId, option);
        pauseRequestedIds.remove(taskId);
        cancelRequestedIds.remove(taskId);
    }

    public static void requestPause(String taskId) {
        pauseRequestedIds.add(taskId);
    }

    public static void requestCancel(String taskId) {
        cancelRequestedIds.add(taskId);
        cachedOptions.remove(taskId);
    }

    public static void clearFlags(String taskId) {
        pauseRequestedIds.remove(taskId);
        cancelRequestedIds.remove(taskId);
    }

    public static boolean isPauseOrCancelRequested(String taskId) {
        return pauseRequestedIds.contains(taskId)
                || cancelRequestedIds.contains(taskId)
                || Thread.currentThread().isInterrupted();
    }

    /**
     * Executes a single queued {@link DownloadTask} synchronously on the worker thread,
     * resuming cleanly from any existing {@code .part} files and muxing/exporting when complete.
     */
    public static void executeTask(Context context, DownloadTask task, ServiceCallback callback) {
        DownloadRepository repo = DownloadRepository.getInstance(context);
        final String taskId = task.id;
        clearFlags(taskId);
        repo.transitionStatus(taskId, DownloadStatus.DOWNLOADING, null);

        try {
            DownloadFormatOption option = cachedOptions.get(taskId);
            if (option == null || needsFreshUrls(task, option)) {
                option = DownloadStreamResolver.resolveMatchingOption(task);
                if (option == null) {
                    throw new IOException("Could not resolve downloadable streams");
                }
                cachedOptions.put(taskId, option);
            }

            long[] videoTotals = new long[]{
                    option.videoBytes > 0 ? option.videoBytes : task.videoTotalBytes
            };
            long[] audioTotals = new long[]{
                    option.audioBytes > 0 ? option.audioBytes : task.audioTotalBytes
            };
            long[] videoDown = new long[]{fileLengthOrZero(task.partVideoPath)};
            long[] audioDown = new long[]{fileLengthOrZero(task.partAudioPath)};

            SpeedTracker speedTracker = new SpeedTracker();

            if (!task.isAudioOnly && task.partVideoPath != null && option.videoUrl != null) {
                option = downloadStreamWithRefresh(
                        task, true, option, task.partVideoPath,
                        videoDown, videoTotals, audioDown, audioTotals,
                        speedTracker, repo, callback
                );
            }

            if (isPauseOrCancelRequested(taskId)) {
                handleStopSignal(repo, taskId, callback);
                return;
            }

            if (task.partAudioPath != null && option.audioUrl != null) {
                option = downloadStreamWithRefresh(
                        task, false, option, task.partAudioPath,
                        audioDown, audioTotals, videoDown, videoTotals,
                        speedTracker, repo, callback
                );
            }

            if (isPauseOrCancelRequested(taskId)) {
                handleStopSignal(repo, taskId, callback);
                return;
            }

            // Re-read task with final downloaded sizes before muxing.
            DownloadTask readyTask = repo.getTask(taskId);
            if (readyTask == null) {
                return;
            }
            repo.transitionStatus(taskId, DownloadStatus.MUXING, null);
            DownloadTask muxingTask = repo.getTask(taskId);
            if (muxingTask != null) {
                callback.onTaskNotificationUpdate(muxingTask);
            }

            String exportTitle = task.hasClipRange()
                    ? task.title + " (" + DownloadClipRange.formatMs(task.clipStartMs)
                    + "-" + DownloadClipRange.formatMs(task.clipEndMs) + ")"
                    : task.title;
            OfflineVideoExporter.ExportHandle handle = OfflineVideoExporter.createExportHandle(
                    null, exportTitle, task.extension, task.mimeType);
            boolean exportedOk = false;
            try {
                if (!task.isAudioOnly && task.partAudioPath == null && !task.hasClipRange()) {
                    // Progressive single-file stream already muxed in container.
                    copyFileToDescriptor(task.partVideoPath, handle.getDescriptor(), taskId);
                } else if (task.isAudioOnly && task.partVideoPath == null && !task.hasClipRange()) {
                    // Full audio-only stream does not need MediaExtractor/MediaMuxer remuxing.
                    copyFileToDescriptor(task.partAudioPath, handle.getDescriptor(), taskId);
                } else {
                    muxPartsToDescriptor(task, handle.getDescriptor());
                }
                if (isPauseOrCancelRequested(taskId)) {
                    throw new DownloadInterruptedException();
                }
                String location = handle.finish();
                String uriStr = handle.getUriString();
                if (location != null && !location.isEmpty() && !location.startsWith("content://")) {
                    android.media.MediaScannerConnection.scanFile(
                            app.morphe.extension.shared.Utils.getContext(),
                            new String[]{location},
                            new String[]{task.mimeType},
                            null
                    );
                }
                exportedOk = true;
                cachedOptions.remove(taskId);
                repo.markCompleted(taskId, uriStr != null ? uriStr : "", location);
                DownloadTask doneTask = repo.getTask(taskId);
                if (doneTask != null) {
                    callback.onTaskFinished(doneTask, true, null);
                }
            } finally {
                if (!exportedOk) {
                    handle.deleteQuietly();
                }
            }
        } catch (DownloadInterruptedException ex) {
            handleStopSignal(repo, taskId, callback);
        } catch (Exception ex) {
            Logger.printException(() -> "InAppDownloadEngine failed for " + task.videoId, ex);
            String msg = ex.getMessage() != null && !ex.getMessage().isBlank()
                    ? ex.getMessage()
                    : "Download failed";
            repo.transitionStatus(taskId, DownloadStatus.FAILED, msg);
            DownloadTask failed = repo.getTask(taskId);
            if (failed != null) {
                callback.onTaskFinished(failed, false, msg);
            }
        } finally {
            clearFlags(taskId);
        }
    }

    private static void handleStopSignal(DownloadRepository repo, String taskId, ServiceCallback callback) {
        if (cancelRequestedIds.contains(taskId)) {
            repo.cancelAndDelete(taskId);
            return;
        }
        if (pauseRequestedIds.contains(taskId)) {
            repo.transitionStatus(taskId, DownloadStatus.PAUSED, null);
            DownloadTask paused = repo.getTask(taskId);
            if (paused != null) {
                callback.onTaskNotificationUpdate(paused);
            }
            return;
        }
        // Thread interrupted by OS stop: leave QUEUED so next start resumes cleanly.
        repo.transitionStatus(taskId, DownloadStatus.QUEUED, null);
    }

    private static DownloadFormatOption downloadStreamWithRefresh(
            DownloadTask task,
            boolean isVideo,
            DownloadFormatOption initialOption,
            String partPath,
            long[] thisDown,
            long[] thisTotal,
            long[] otherDown,
            long[] otherTotal,
            SpeedTracker speedTracker,
            DownloadRepository repo,
            ServiceCallback callback) throws IOException, DownloadInterruptedException {

        DownloadFormatOption currentOption = initialOption;
        boolean refreshedOnce = false;
        int attempt = 0;

        while (true) {
            if (isPauseOrCancelRequested(task.id)) {
                throw new DownloadInterruptedException();
            }
            String streamUrl = isVideo ? currentOption.videoUrl : currentOption.audioUrl;
            if (streamUrl == null || streamUrl.isEmpty()) {
                throw new IOException("Missing stream URL");
            }
            try {
                downloadChunks(
                        task, isVideo, streamUrl, currentOption.userAgent, partPath,
                        thisDown, thisTotal, otherDown, otherTotal,
                        speedTracker, repo, callback
                );
                return currentOption;
            } catch (ExpiredStreamException expired) {
                if (refreshedOnce) {
                    throw new IOException("Stream URL expired (HTTP " + expired.code + ")");
                }
                refreshedOnce = true;
                DownloadFormatOption refreshed = DownloadStreamResolver.resolveMatchingOption(task);
                if (refreshed == null) {
                    throw new IOException("Failed to refresh stream URL");
                }
                currentOption = refreshed;
                cachedOptions.put(task.id, refreshed);
            } catch (IOException ioEx) {
                if (isPauseOrCancelRequested(task.id)) {
                    throw new DownloadInterruptedException();
                }
                attempt++;
                if (attempt >= MAX_RETRIES) {
                    throw ioEx;
                }
                try {
                    Thread.sleep(500L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new DownloadInterruptedException();
                }
            }
        }
    }

    private static void downloadChunks(
            DownloadTask task,
            boolean isVideo,
            String streamUrl,
            String userAgent,
            String partPath,
            long[] thisDown,
            long[] thisTotal,
            long[] otherDown,
            long[] otherTotal,
            SpeedTracker speedTracker,
            DownloadRepository repo,
            ServiceCallback callback) throws IOException, DownloadInterruptedException, ExpiredStreamException {

        if (task.hasClipRange() && !task.isWebm) {
            File partFile = new File(partPath);
            if (new File(partPath + ".clip").exists() && partFile.length() > 0L) {
                long clipSize = partFile.length();
                thisDown[0] = clipSize;
                thisTotal[0] = clipSize;
                return;
            }
            if (!partFile.exists()
                    && tryDownloadMp4ClipRange(task, isVideo, streamUrl, userAgent, partPath,
                    thisDown, thisTotal, otherDown, otherTotal, speedTracker, repo, callback)) {
                return;
            }
        }
        downloadChunksFull(
                task, isVideo, streamUrl, userAgent, partPath,
                thisDown, thisTotal, otherDown, otherTotal, speedTracker, repo, callback
        );
    }

    /**
     * Attempts a byte-selective fMP4 clip fetch using the leading {@code sidx} segment table
     * so long videos only download the header plus segments covering {@code [clipStartMs, clipEndMs]}.
     */
    private static boolean tryDownloadMp4ClipRange(
            DownloadTask task,
            boolean isVideo,
            String streamUrl,
            String userAgent,
            String partPath,
            long[] thisDown,
            long[] thisTotal,
            long[] otherDown,
            long[] otherTotal,
            SpeedTracker speedTracker,
            DownloadRepository repo,
            ServiceCallback callback) throws DownloadInterruptedException, ExpiredStreamException {
        File partFile = new File(partPath);
        File partialFlag = new File(partPath + ".clip");
        try {
            byte[] headerProbe = fetchRangeBytes(streamUrl, userAgent, 0L, 131071L);
            if (headerProbe == null || headerProbe.length < 64) {
                return false;
            }
            ClipByteRangeParser.ClipFetchPlan plan = ClipByteRangeParser.planMp4SidxRange(
                    headerProbe, thisTotal[0], task.clipStartMs, task.clipEndMs);
            if (plan == null) {
                return false;
            }
            if (thisTotal[0] > 0L && plan.totalBytesToFetch() >= (long) (thisTotal[0] * 0.85)) {
                return false;
            }

            thisTotal[0] = plan.totalBytesToFetch();
            long written = 0L;
            File parent = partFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return false;
            }

            try (FileOutputStream out = new FileOutputStream(partFile, false)) {
                int initLen = (int) Math.min(headerProbe.length, plan.initEndInclusive() + 1L);
                out.write(headerProbe, 0, initLen);
                written += initLen;
                if (plan.initEndInclusive() + 1L > initLen) {
                    written += streamRangeInto(task.id, streamUrl, userAgent, initLen,
                            plan.initEndInclusive(), out, speedTracker,
                            thisDown, thisTotal, otherDown, otherTotal, isVideo, task, repo, callback);
                }

                long mediaStart = Math.max(written, plan.mediaStartByte());
                if (mediaStart <= plan.mediaEndInclusive()) {
                    long segRead = streamRangeInto(task.id, streamUrl, userAgent, mediaStart,
                            plan.mediaEndInclusive(), out, speedTracker,
                            thisDown, thisTotal, otherDown, otherTotal, isVideo, task, repo, callback);
                    if (segRead <= 0L) {
                        throw new IOException("Empty media slice response");
                    }
                    written += segRead;
                }
                out.flush();
            }

            if (!plan.isContiguousSingleFetch() && plan.sidxTypeOffset() >= 4
                    && plan.sidxTypeOffset() + 4 <= partFile.length()) {
                try (RandomAccessFile raf = new RandomAccessFile(partFile, "rw")) {
                    raf.seek(plan.sidxTypeOffset());
                    raf.write(new byte[]{'f', 'r', 'e', 'e'});
                }
            }

            MediaExtractor verify = new MediaExtractor();
            try {
                verify.setDataSource(partFile.getAbsolutePath());
                if (verify.getTrackCount() <= 0) {
                    throw new IOException("Clip range verify found zero tracks");
                }
            } finally {
                verify.release();
            }

            try {
                partialFlag.createNewFile();
            } catch (Exception ignored) {
            }
            thisDown[0] = written;
            thisTotal[0] = written;
            reportProgress(task, isVideo, thisDown[0], thisTotal[0],
                    otherDown[0], otherTotal[0], speedTracker.getSpeedBps(), true, repo, callback);
            return true;
        } catch (DownloadInterruptedException | ExpiredStreamException ex) {
            deleteQuietly(partFile);
            deleteQuietly(partialFlag);
            throw ex;
        } catch (Exception ex) {
            Logger.printDebug(() -> "Clip byte-range optimization fallback to full stream: " + ex.getMessage());
            deleteQuietly(partFile);
            deleteQuietly(partialFlag);
            return false;
        }
    }

    @Nullable
    private static byte[] fetchRangeBytes(String streamUrl, String userAgent, long start, long endInclusive)
            throws IOException, ExpiredStreamException {
        HttpURLConnection conn = (HttpURLConnection) new URL(streamUrl).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", userAgent);
        conn.setRequestProperty("Accept-Encoding", "identity");
        conn.setRequestProperty("Range", "bytes=" + start + "-" + endInclusive);
        try {
            int code = conn.getResponseCode();
            if (code == 403 || code == 410) {
                throw new ExpiredStreamException(code);
            }
            if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                return null;
            }
            int expected = (int) Math.min(262144L, endInclusive - start + 1L);
            byte[] buf = new byte[expected];
            int totalRead = 0;
            try (InputStream in = conn.getInputStream()) {
                while (totalRead < expected) {
                    int r = in.read(buf, totalRead, expected - totalRead);
                    if (r < 0) break;
                    totalRead += r;
                }
            }
            if (totalRead == buf.length) {
                return buf;
            }
            byte[] exact = new byte[totalRead];
            System.arraycopy(buf, 0, exact, 0, totalRead);
            return exact;
        } finally {
            conn.disconnect();
        }
    }

    private static long streamRangeInto(
            String taskId,
            String streamUrl,
            String userAgent,
            long startByte,
            long endByte,
            FileOutputStream out,
            SpeedTracker speedTracker,
            long[] thisDown,
            long[] thisTotal,
            long[] otherDown,
            long[] otherTotal,
            boolean isVideo,
            DownloadTask task,
            DownloadRepository repo,
            ServiceCallback callback) throws IOException, DownloadInterruptedException, ExpiredStreamException {
        long cursor = startByte;
        long totalWritten = 0L;
        byte[] buffer = new byte[IO_BUFFER_SIZE];
        long lastFlush = 0L;
        while (cursor <= endByte && !isPauseOrCancelRequested(taskId)) {
            long chunkEnd = Math.min(endByte, cursor + CHUNK_SIZE_BYTES - 1L);
            HttpURLConnection conn = (HttpURLConnection) new URL(streamUrl).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", userAgent);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=" + cursor + "-" + chunkEnd);
            try {
                int code = conn.getResponseCode();
                if (code == 403 || code == 410) {
                    throw new ExpiredStreamException(code);
                }
                if (code != HttpURLConnection.HTTP_PARTIAL) {
                    throw new IOException("Expected HTTP 206 for clip slice, got " + code);
                }
                try (InputStream in = conn.getInputStream()) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (isPauseOrCancelRequested(taskId)) {
                            out.flush();
                            throw new DownloadInterruptedException();
                        }
                        out.write(buffer, 0, read);
                        cursor += read;
                        totalWritten += read;
                        thisDown[0] = Math.min(thisTotal[0], thisDown[0] + read);
                        double speed = speedTracker.recordBytes(read);
                        long now = System.currentTimeMillis();
                        if (now - lastFlush >= 300L) {
                            lastFlush = now;
                            reportProgress(task, isVideo, thisDown[0], thisTotal[0],
                                    otherDown[0], otherTotal[0], speed, false, repo, callback);
                        }
                    }
                }
            } finally {
                conn.disconnect();
            }
        }
        return totalWritten;
    }

    private static void deleteQuietly(File file) {
        try {
            if (file.exists()) file.delete();
        } catch (Exception ignored) {
        }
    }

    private static void downloadChunksFull(
            DownloadTask task,
            boolean isVideo,
            String streamUrl,
            String userAgent,
            String partPath,
            long[] thisDown,
            long[] thisTotal,
            long[] otherDown,
            long[] otherTotal,
            SpeedTracker speedTracker,
            DownloadRepository repo,
            ServiceCallback callback) throws IOException, DownloadInterruptedException, ExpiredStreamException {
        File partFile = new File(partPath);
        File parent = partFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create parts directory");
        }
        long offset = partFile.exists() ? partFile.length() : 0L;
        thisDown[0] = offset;

        if (thisTotal[0] > 0L && offset >= thisTotal[0]) {
            return;
        }

        byte[] buffer = new byte[IO_BUFFER_SIZE];
        long lastProgressFlushMs = 0L;

        while (!isPauseOrCancelRequested(task.id)) {
            if (thisTotal[0] > 0L && offset >= thisTotal[0]) {
                break;
            }
            long rangeEnd = DownloadProgressMath.nextChunkEnd(offset, thisTotal[0], CHUNK_SIZE_BYTES);
            HttpURLConnection conn = (HttpURLConnection) new URL(streamUrl).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", userAgent);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=" + offset + "-" + rangeEnd);

            int code = conn.getResponseCode();
            if (code == 403 || code == 410 || code == 404) {
                conn.disconnect();
                throw new ExpiredStreamException(code);
            }
            if (code == 416) {
                // Range not satisfiable means existing file already reached full length.
                conn.disconnect();
                if (thisTotal[0] <= 0L) {
                    thisTotal[0] = offset;
                }
                break;
            }
            if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                conn.disconnect();
                throw new IOException("HTTP " + code);
            }

            long totalFromHeader = parseContentRangeTotal(conn.getHeaderField("Content-Range"));
            if (totalFromHeader > 0L) {
                thisTotal[0] = totalFromHeader;
            } else if (code == HttpURLConnection.HTTP_OK) {
                long contentLen = conn.getContentLengthLong();
                if (contentLen > 0L) {
                    thisTotal[0] = contentLen;
                }
            }

            // If server ignored Range (200 OK) while resuming, reopen overwrite vs seek cleanly.
            boolean append = (code == HttpURLConnection.HTTP_PARTIAL) || offset == 0L;
            if (!append) {
                offset = 0L;
                thisDown[0] = 0L;
            }

            long chunkBytesRead = 0L;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(partFile, append)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (isPauseOrCancelRequested(task.id)) {
                        out.flush();
                        throw new DownloadInterruptedException();
                    }
                    out.write(buffer, 0, read);
                    offset += read;
                    chunkBytesRead += read;
                    thisDown[0] = offset;
                    double speed = speedTracker.recordBytes(read);

                    long now = System.currentTimeMillis();
                    if (now - lastProgressFlushMs >= 300L) {
                        lastProgressFlushMs = now;
                        reportProgress(task, isVideo, thisDown[0], thisTotal[0],
                                otherDown[0], otherTotal[0], speed, false, repo, callback);
                    }
                }
                out.flush();
            } finally {
                conn.disconnect();
            }

            if (chunkBytesRead == 0L || code == HttpURLConnection.HTTP_OK) {
                if (thisTotal[0] <= 0L) {
                    thisTotal[0] = offset;
                }
                break;
            }
        }

        reportProgress(task, isVideo, thisDown[0], thisTotal[0],
                otherDown[0], otherTotal[0], speedTracker.getSpeedBps(), true, repo, callback);
    }

    private static void reportProgress(
            DownloadTask baseTask,
            boolean isVideo,
            long thisDown,
            long thisTotal,
            long otherDown,
            long otherTotal,
            double speedBps,
            boolean force,
            DownloadRepository repo,
            ServiceCallback callback) {
        long vDown = isVideo ? thisDown : otherDown;
        long vTot = isVideo ? thisTotal : otherTotal;
        long aDown = isVideo ? otherDown : thisDown;
        long aTot = isVideo ? otherTotal : thisTotal;
        repo.updateProgress(baseTask.id, vDown, vTot, aDown, aTot, speedBps, force);
        callback.onTaskNotificationUpdate(
                baseTask.withProgress(vDown, vTot, aDown, aTot, speedBps, System.currentTimeMillis()));
    }

    private static void muxPartsToDescriptor(DownloadTask task, ParcelFileDescriptor descriptor)
            throws IOException {
        List<MediaExtractor> extractors = new ArrayList<>(2);
        List<MediaFormat> formats = new ArrayList<>(2);
        try {
            if (!task.isAudioOnly && task.partVideoPath != null) {
                MediaExtractor vx = new MediaExtractor();
                vx.setDataSource(task.partVideoPath);
                extractors.add(vx);
                int vTrack = findTrackByPrefix(vx, "video/");
                if (vTrack < 0) {
                    throw new IOException("No video track found in downloaded stream");
                }
                vx.selectTrack(vTrack);
                formats.add(vx.getTrackFormat(vTrack));
                if (task.partAudioPath == null) {
                    int embeddedAudio = findTrackByPrefix(vx, "audio/");
                    if (embeddedAudio >= 0) {
                        MediaExtractor embeddedAx = new MediaExtractor();
                        embeddedAx.setDataSource(task.partVideoPath);
                        embeddedAx.selectTrack(embeddedAudio);
                        extractors.add(embeddedAx);
                        formats.add(embeddedAx.getTrackFormat(embeddedAudio));
                    }
                }
            }
            if (task.partAudioPath != null) {
                MediaExtractor ax = new MediaExtractor();
                ax.setDataSource(task.partAudioPath);
                extractors.add(ax);
                int aTrack = findTrackByPrefix(ax, "audio/");
                if (aTrack < 0) {
                    throw new IOException("No audio track found in downloaded stream");
                }
                ax.selectTrack(aTrack);
                formats.add(ax.getTrackFormat(aTrack));
            }
            if (extractors.isEmpty()) {
                throw new IOException("No downloaded tracks to export");
            }
            int outputFormat = task.isWebm
                    ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                    : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4;
            long startUs = task.hasClipRange() ? task.clipStartMs * 1000L : -1L;
            long endUs = task.hasClipRange() ? task.clipEndMs * 1000L : -1L;
            OfflineVideoExporter.muxClip(extractors, formats, descriptor, outputFormat, startUs, endUs, () -> {
                if (isPauseOrCancelRequested(task.id)) {
                    throw new IOException("Download interrupted during finalization");
                }
            });
            if (task.partVideoPath != null) deleteQuietly(new File(task.partVideoPath + ".clip"));
            if (task.partAudioPath != null) deleteQuietly(new File(task.partAudioPath + ".clip"));
        } finally {
            for (MediaExtractor ex : extractors) {
                try {
                    ex.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static void copyFileToDescriptor(@Nullable String sourcePath,
                                             ParcelFileDescriptor descriptor,
                                             String taskId) throws IOException {
        if (sourcePath == null) {
            throw new IOException("Missing progressive download part file");
        }
        byte[] buf = new byte[IO_BUFFER_SIZE];
        // Duplicate FD so closing the stream does not close the caller's ParcelFileDescriptor
        // (avoids Android 11+ fdsan SIGABRT when handle.finish() closes the original descriptor).
        try (FileInputStream in = new FileInputStream(sourcePath);
             ParcelFileDescriptor dup = ParcelFileDescriptor.dup(descriptor.getFileDescriptor());
             FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(dup)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                if (isPauseOrCancelRequested(taskId)) {
                    throw new IOException("Download interrupted");
                }
                out.write(buf, 0, n);
            }
            out.flush();
        }
    }

    private static int findTrackByPrefix(MediaExtractor extractor, String mimePrefix) {
        int count = extractor.getTrackCount();
        for (int i = 0; i < count; i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) {
                return i;
            }
        }
        return -1;
    }

    private static long parseContentRangeTotal(@Nullable String header) {
        if (header == null) {
            return -1L;
        }
        int slash = header.indexOf('/');
        if (slash < 0 || slash == header.length() - 1) {
            return -1L;
        }
        String tail = header.substring(slash + 1).trim();
        if ("*".equals(tail)) {
            return -1L;
        }
        try {
            return Long.parseLong(tail);
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static long fileLengthOrZero(@Nullable String path) {
        if (path == null) {
            return 0L;
        }
        File f = new File(path);
        return f.exists() ? f.length() : 0L;
    }

    private static boolean needsFreshUrls(DownloadTask task, DownloadFormatOption option) {
        if (!task.isAudioOnly && (option.videoUrl == null || option.videoUrl.isEmpty())) {
            return true;
        }
        return task.partAudioPath != null && (option.audioUrl == null || option.audioUrl.isEmpty());
    }

    private static final class SpeedTracker {
        private long windowStartMs = System.currentTimeMillis();
        private long windowBytes;
        private double smoothedBps;

        double recordBytes(int bytes) {
            windowBytes += bytes;
            long now = System.currentTimeMillis();
            long elapsed = now - windowStartMs;
            if (elapsed >= 400L) {
                double instant = (windowBytes * 1000.0) / elapsed;
                smoothedBps = smoothedBps <= 0.0 ? instant : (smoothedBps * 0.65 + instant * 0.35);
                windowBytes = 0L;
                windowStartMs = now;
            }
            return smoothedBps;
        }

        double getSpeedBps() {
            return smoothedBps;
        }
    }

    private static final class ExpiredStreamException extends Exception {
        final int code;

        ExpiredStreamException(int code) {
            this.code = code;
        }
    }

    private static final class DownloadInterruptedException extends Exception {
    }
}

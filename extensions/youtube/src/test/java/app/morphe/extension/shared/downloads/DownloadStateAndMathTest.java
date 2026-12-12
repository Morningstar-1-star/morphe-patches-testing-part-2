/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class DownloadStateAndMathTest {

    @Test
    public void stateTransitionsEnforceValidLifecycle() {
        assertTrue(DownloadStatus.QUEUED.canTransitionTo(DownloadStatus.DOWNLOADING));
        assertTrue(DownloadStatus.DOWNLOADING.canTransitionTo(DownloadStatus.PAUSED));
        assertTrue(DownloadStatus.PAUSED.canTransitionTo(DownloadStatus.QUEUED));
        assertTrue(DownloadStatus.DOWNLOADING.canTransitionTo(DownloadStatus.MUXING));
        assertTrue(DownloadStatus.MUXING.canTransitionTo(DownloadStatus.COMPLETED));
        assertTrue(DownloadStatus.FAILED.canTransitionTo(DownloadStatus.QUEUED));
        assertTrue(DownloadStatus.PAUSED.canTransitionTo(DownloadStatus.CANCELED));

        // Terminal COMPLETED state should not jump straight back to DOWNLOADING or FAILED.
        assertFalse(DownloadStatus.COMPLETED.canTransitionTo(DownloadStatus.DOWNLOADING));
        assertFalse(DownloadStatus.COMPLETED.canTransitionTo(DownloadStatus.FAILED));
        assertFalse(DownloadStatus.CANCELED.canTransitionTo(DownloadStatus.MUXING));
    }

    @Test
    public void chunkRangeAndProgressMathHandleBoundsAccurately() {
        // Known total of 20MB with 8MB chunk step.
        long total = 20L * 1024 * 1024;
        long chunk = 8L * 1024 * 1024;

        assertEquals(chunk - 1L, DownloadProgressMath.nextChunkEnd(0L, total, chunk));
        assertEquals(2L * chunk - 1L, DownloadProgressMath.nextChunkEnd(chunk, total, chunk));
        assertEquals(total - 1L, DownloadProgressMath.nextChunkEnd(2L * chunk, total, chunk));

        // Unknown total length still requests an 8MB range chunk safely.
        assertEquals(chunk - 1L, DownloadProgressMath.nextChunkEnd(0L, -1L, chunk));

        assertEquals(50, DownloadProgressMath.progressPercent(10L * 1024 * 1024, total));
        assertEquals(0, DownloadProgressMath.progressPercent(512L, 0L));
        assertEquals(100, DownloadProgressMath.progressPercent(total + 100L, total));
        assertEquals(10L * 1024 * 1024, DownloadProgressMath.remainingBytes(10L * 1024 * 1024, total));
        assertEquals(0L, DownloadProgressMath.remainingBytes(total + 50L, total));

        assertEquals(10L, DownloadProgressMath.computeEtaSeconds(10L * 1024 * 1024, 1024.0 * 1024.0));
        assertEquals(-1L, DownloadProgressMath.computeEtaSeconds(-1L, 1024.0));
        assertEquals(-1L, DownloadStatus.COMPLETED.isTerminal() ? -1L : 0L);
    }

    @Test
    public void formatFormattingProducesReadableSpeedAndSizes() {
        assertEquals("0 B", DownloadProgressMath.formatBytes(0L));
        assertEquals("512 B", DownloadProgressMath.formatBytes(512L));
        assertEquals("2.5 MB", DownloadProgressMath.formatBytes(2L * 1024 * 1024 + 512L * 1024));
        assertEquals("4.0 MB/s", DownloadProgressMath.formatSpeed(4.0 * 1024 * 1024));
        assertEquals("500 KB/s", DownloadProgressMath.formatSpeed(500.0 * 1024));
    }

    @Test
    public void formatSelectorBuildsSortedMuxableOptionsWithMatchedAudioContainers() {
        DownloadFormatSelector.RawStream mp4AudioEn = new DownloadFormatSelector.RawStream(
                140, "audio/mp4; codecs=\"mp4a.40.2\"", 0, 0, 0, 128_000, 4_000_000L,
                "https://cdn/140", "en.4", "English", true);
        DownloadFormatSelector.RawStream mp4AudioEs = new DownloadFormatSelector.RawStream(
                140, "audio/mp4; codecs=\"mp4a.40.2\"", 0, 0, 0, 128_000, 4_000_000L,
                "https://cdn/140-es", "es.4", "Spanish", false);
        DownloadFormatSelector.RawStream webmAudioEn = new DownloadFormatSelector.RawStream(
                251, "audio/webm; codecs=\"opus\"", 0, 0, 0, 160_000, 5_000_000L,
                "https://cdn/251", "en.4", "English", true);
        DownloadFormatSelector.RawStream video1080Avc = new DownloadFormatSelector.RawStream(
                137, "video/mp4; codecs=\"avc1.640028\"", 1920, 1080, 30, 4_000_000, 80_000_000L,
                "https://cdn/137", null, null, false);
        DownloadFormatSelector.RawStream video1080Vp9 = new DownloadFormatSelector.RawStream(
                248, "video/webm; codecs=\"vp9\"", 1920, 1080, 30, 2_800_000, 60_000_000L,
                "https://cdn/248", null, null, false);
        DownloadFormatSelector.RawStream video2160Vp9 = new DownloadFormatSelector.RawStream(
                315, "video/webm; codecs=\"vp9\"", 3840, 2160, 60, 20_000_000, 300_000_000L,
                "https://cdn/315", null, null, false);

        List<DownloadFormatOption> options = DownloadFormatSelector.selectOptions(
                List.of(mp4AudioEn, mp4AudioEs, webmAudioEn, video1080Avc, video1080Vp9, video2160Vp9),
                "es",
                "Mozilla/5.0"
        );

        assertEquals(3, options.size());
        // Highest first: 2160p60 WebM pairs with WebM audio (251) matching requested language.
        DownloadFormatOption uhd = options.get(0);
        assertEquals(315, uhd.videoItag);
        assertEquals(251, uhd.audioItag);
        assertEquals(".webm", uhd.extension);
        assertTrue(uhd.label.contains("2160p"));

        // 1080p prefers AVC MP4 (itag 137) paired with Spanish MP4 AAC audio (140-es) for universal playback.
        DownloadFormatOption fhd = options.get(1);
        assertEquals(137, fhd.videoItag);
        assertEquals(140, fhd.audioItag);
        assertEquals("https://cdn/140-es", fhd.audioUrl);
        assertEquals(".mp4", fhd.extension);

        // Last option: Audio-only MP4 M4A in preferred Spanish track.
        DownloadFormatOption audio = options.get(2);
        assertTrue(audio.isAudioOnly);
        assertEquals(140, audio.audioItag);
        assertEquals("https://cdn/140-es", audio.audioUrl);
        assertEquals(".m4a", audio.extension);
        assertNotNull(audio.userAgent);
    }
}

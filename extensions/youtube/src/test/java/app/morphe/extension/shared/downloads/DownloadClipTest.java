package app.morphe.extension.shared.downloads;

import org.junit.Assert;
import org.junit.Test;

import java.nio.ByteBuffer;

public class DownloadClipTest {

    @Test
    public void parseAndFormatClipTimesWork() {
        Assert.assertEquals(90_000L, DownloadClipRange.parseTimeToMs("1:30"));
        Assert.assertEquals(3_661_000L, DownloadClipRange.parseTimeToMs("1:01:01"));
        Assert.assertEquals(45_000L, DownloadClipRange.parseTimeToMs("45"));
        Assert.assertEquals(-1L, DownloadClipRange.parseTimeToMs("1:75"));
        Assert.assertEquals("1:30", DownloadClipRange.formatMs(90_000L));
        Assert.assertEquals("1:01:01", DownloadClipRange.formatMs(3_661_000L));
        Assert.assertEquals("Clip 0:15–1:45", DownloadClipRange.formatBadge(15_000L, 105_000L));

        long[] norm = DownloadClipRange.normalizeRange(10_000L, 90_000L, 60_000L);
        Assert.assertNotNull(norm);
        Assert.assertEquals(10_000L, norm[0]);
        Assert.assertEquals(60_000L, norm[1]);
        Assert.assertNull(DownloadClipRange.normalizeRange(50_000L, 40_000L, 120_000L));
    }

    @Test
    public void mp4SidxRangeSelectsOnlyTargetSubsegments() {
        // Construct minimal valid ftyp(16) + moov(16) + sidx(version 0, 4x 10s segments of 100KB each).
        int ftypSize = 16;
        int moovSize = 16;
        int sidxPayload = 4 + 4 + 4 + 4 + 4 + 4 + (4 * 12); // 72 bytes payload
        int sidxSize = 8 + sidxPayload; // 80 bytes
        int totalHeader = ftypSize + moovSize + sidxSize; // 112 bytes

        ByteBuffer buf = ByteBuffer.allocate(totalHeader);
        buf.putInt(ftypSize).putInt(0x66747970).putLong(0L); // ftyp
        buf.putInt(moovSize).putInt(0x6D6F6F76).putLong(0L); // moov
        buf.putInt(sidxSize).putInt(0x73696478); // sidx
        buf.putInt(0); // version=0, flags=0
        buf.putInt(1); // reference_ID
        buf.putInt(1000); // timescale = 1000 Hz
        buf.putInt(0); // earliest_pts = 0
        buf.putInt(0); // first_offset = 0 -> media starts immediately at byte 112
        buf.putShort((short) 0); // reserved
        buf.putShort((short) 4); // 4 subsegments

        for (int i = 0; i < 4; i++) {
            buf.putInt(100_000); // ref_type=0, size=100,000 bytes
            buf.putInt(10_000); // 10,000 ms each
            buf.putInt(0);
        }

        // Request clip 23s..27s (segment 2: 20s..30s -> offset [112+200_000 .. 112+300_000-1]).
        ClipByteRangeParser.ClipFetchPlan plan = ClipByteRangeParser.planMp4SidxRange(
                buf.array(), totalHeader + 400_000L, 23_000L, 27_000L);
        Assert.assertNotNull(plan);
        Assert.assertEquals(totalHeader - 1L, plan.initEndInclusive());
        Assert.assertEquals(totalHeader + 200_000L, plan.mediaStartByte());
        Assert.assertEquals(totalHeader + 300_000L - 1L, plan.mediaEndInclusive());
        Assert.assertFalse(plan.isContiguousSingleFetch());
        Assert.assertEquals(totalHeader + 100_000L, plan.totalBytesToFetch());
        Assert.assertEquals(ftypSize + moovSize + 4, plan.sidxTypeOffset());
    }
}

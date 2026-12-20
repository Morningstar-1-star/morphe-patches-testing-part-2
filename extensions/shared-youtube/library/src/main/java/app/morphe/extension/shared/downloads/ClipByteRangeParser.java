/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.downloads;

import androidx.annotation.Nullable;

import java.nio.ByteBuffer;

/**
 * Pure-Java ISO BMFF (fMP4 {@code sidx}) segment index parser for partial video clip downloads.
 * Allows downloading ONLY the container initialization header + byte range overlapping
 * {@code [clipStartMs, clipEndMs]} instead of fetching the entire stream on long videos.
 */
public final class ClipByteRangeParser {

    public record ClipFetchPlan(
            long initEndInclusive,
            long mediaStartByte,
            long mediaEndInclusive,
            int sidxTypeOffset
    ) {
        public long totalBytesToFetch() {
            long initBytes = initEndInclusive + 1L;
            if (mediaStartByte <= initEndInclusive + 1L) {
                return Math.max(initBytes, mediaEndInclusive + 1L);
            }
            return initBytes + (mediaEndInclusive - mediaStartByte + 1L);
        }

        public boolean isContiguousSingleFetch() {
            return mediaStartByte <= initEndInclusive + 1L;
        }
    }

    private static final long SEEK_PRE_ROLL_MS = 2_500L;
    private static final long SEEK_POST_ROLL_MS = 1_500L;

    private ClipByteRangeParser() {
    }

    /**
     * Scans the leading header bytes (typically first 64-128 KB) of a fragmented MP4 stream for
     * top-level {@code ftyp} / {@code moov} / {@code sidx} boxes and computes the byte plan
     * needed for {@code [clipStartMs, clipEndMs]}. Returns {@code null} if no valid {@code sidx} exists.
     */
    @Nullable
    public static ClipFetchPlan planMp4SidxRange(
            byte[] headerBytes,
            long totalStreamBytes,
            long clipStartMs,
            long clipEndMs) {
        if (headerBytes == null || headerBytes.length < 32 || clipStartMs < 0L || clipEndMs <= clipStartMs) {
            return null;
        }

        ByteBuffer buf = ByteBuffer.wrap(headerBytes);
        boolean sawMoov = false;
        int pos = 0;

        while (pos + 8 <= headerBytes.length) {
            buf.position(pos);
            long size = Integer.toUnsignedLong(buf.getInt());
            int type = buf.getInt();
            int headerSize = 8;
            if (size == 1L) {
                if (pos + 16 > headerBytes.length) {
                    return null;
                }
                size = buf.getLong();
                headerSize = 16;
            } else if (size == 0L) {
                break;
            }
            if (size < headerSize || size > Integer.MAX_VALUE) {
                return null;
            }
            long boxEndLong = pos + size;
            if (boxEndLong > headerBytes.length) {
                return null;
            }
            int boxEnd = (int) boxEndLong;

            if (type == 0x6D6F6F76) { // "moov"
                sawMoov = true;
            } else if (type == 0x73696478 && sawMoov) { // "sidx"
                return parseSidxBox(buf, pos + headerSize, boxEnd, totalStreamBytes, clipStartMs, clipEndMs);
            } else if (type == 0x6D646174) { // "mdat" before sidx -> progressive/unindexed
                return null;
            }
            pos = boxEnd;
        }
        return null;
    }

    @Nullable
    private static ClipFetchPlan parseSidxBox(
            ByteBuffer buf,
            int payloadStart,
            int boxEnd,
            long totalStreamBytes,
            long clipStartMs,
            long clipEndMs) {
        if (payloadStart + 12 > boxEnd) {
            return null;
        }
        buf.position(payloadStart);
        int version = (buf.getInt() >>> 24) & 0xFF;
        buf.getInt(); // reference_ID
        long timescale = Integer.toUnsignedLong(buf.getInt());
        if (timescale <= 0L) {
            return null;
        }

        long earliestPts;
        long firstOffset;
        if (version == 0) {
            if (buf.position() + 8 > boxEnd) return null;
            earliestPts = Integer.toUnsignedLong(buf.getInt());
            firstOffset = Integer.toUnsignedLong(buf.getInt());
        } else {
            if (buf.position() + 16 > boxEnd) return null;
            earliestPts = buf.getLong();
            firstOffset = buf.getLong();
        }
        if (buf.position() + 4 > boxEnd) {
            return null;
        }
        buf.getShort(); // reserved
        int referenceCount = Short.toUnsignedInt(buf.getShort());
        if (referenceCount <= 0 || buf.position() + referenceCount * 12 > boxEnd) {
            return null;
        }

        long initEndInclusive = (boxEnd - 1L);
        long baseDataOffset = boxEnd + firstOffset;
        long targetStartMs = Math.max(0L, clipStartMs - SEEK_PRE_ROLL_MS);
        long targetEndMs = clipEndMs + SEEK_POST_ROLL_MS;

        long curOffset = baseDataOffset;
        long curPtsTicks = earliestPts;
        long chosenStart = -1L;
        long chosenEnd = -1L;

        for (int i = 0; i < referenceCount; i++) {
            long firstWord = Integer.toUnsignedLong(buf.getInt());
            int refType = (int) ((firstWord >>> 31) & 1L);
            long refSize = firstWord & 0x7FFF_FFFFL;
            long subDurTicks = Integer.toUnsignedLong(buf.getInt());
            buf.getInt(); // SAP flags

            if (refType != 0 || refSize <= 0L) {
                return null;
            }
            long segStartMs = (curPtsTicks * 1000L) / timescale;
            long segEndMs = ((curPtsTicks + subDurTicks) * 1000L) / timescale;

            if (segEndMs >= targetStartMs && segStartMs <= targetEndMs) {
                if (chosenStart < 0L) {
                    chosenStart = curOffset;
                }
                chosenEnd = curOffset + refSize - 1L;
            }

            curOffset += refSize;
            curPtsTicks += subDurTicks;
        }

        if (chosenStart < 0L || chosenEnd < chosenStart) {
            return null;
        }
        if (totalStreamBytes > 0L) {
            chosenEnd = Math.min(chosenEnd, totalStreamBytes - 1L);
            if (chosenEnd < chosenStart) {
                return null;
            }
        }
        int sidxTypeOffset = payloadStart - 4;
        return new ClipFetchPlan(initEndInclusive, chosenStart, chosenEnd, sidxTypeOffset);
    }
}

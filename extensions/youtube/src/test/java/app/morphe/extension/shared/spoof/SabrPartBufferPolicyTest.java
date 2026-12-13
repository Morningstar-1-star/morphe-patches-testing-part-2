/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.spoof;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class SabrPartBufferPolicyTest {

    @Test
    public void acceptsListenedPartsUpToSixtyFourKilobytes() {
        byte[] buffer = SabrPartBufferPolicy.allocateCopiedPart(4096L);
        assertNotNull(buffer);
        assertEquals(4096, buffer.length);

        byte[] maxBuffer = SabrPartBufferPolicy.allocateCopiedPart(SabrPartBufferPolicy.MAX_COPIED_PART_SIZE);
        assertNotNull(maxBuffer);
        assertEquals(SabrPartBufferPolicy.MAX_COPIED_PART_SIZE, maxBuffer.length);
    }

    @Test
    public void skipsOversizedAndInvalidPartsWithoutThrowing() {
        assertNull(SabrPartBufferPolicy.allocateCopiedPart(SabrPartBufferPolicy.MAX_COPIED_PART_SIZE + 1L));
        assertNull(SabrPartBufferPolicy.allocateCopiedPart(-1L));
    }
}

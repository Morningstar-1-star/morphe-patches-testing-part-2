package app.morphe.extension.youtube.patches;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import app.morphe.extension.shared.ui.glass.LiquidGlassMath;

public class LiquidGlassAndNightModeTest {

    @Test
    public void roundedBoxSdfAndBevelRefractionBehavesLikeOpticalLens() {
        // Center of a 200x60 pill (halfW=100, halfH=30, radius=30):
        // Distance should be -30 (deep interior) and zero optical refraction so text remains crystal sharp.
        float centerSdf = LiquidGlassMath.signedDistanceRoundedBox(0f, 0f, 100f, 30f, 30f, 30f);
        assertTrue(centerSdf < -29f);
        assertEquals(0f, LiquidGlassMath.computeBevelRefractionFactor(centerSdf, 20f), 0.0001f);

        // Near the curved border (-3px inside): refraction pull factor rises strongly.
        float rimBand = LiquidGlassMath.computeBevelRefractionFactor(-3f, 20f);
        assertTrue("Expected noticeable rim refraction factor near border, got " + rimBand, rimBand > 0.75f);

        // Outside the box: zero pull factor.
        assertEquals(0f, LiquidGlassMath.computeBevelRefractionFactor(2f, 20f), 0.0001f);
    }

    @Test
    public void liquidMenuOpacityMaintainsReadableBwContrast() {
        assertEquals(52, LiquidGlassMath.effectiveMenuOpacityPercent(30, true, true, true));
        assertEquals(64, LiquidGlassMath.effectiveMenuOpacityPercent(30, true, false, true));
        assertEquals(92, LiquidGlassMath.effectiveMenuOpacityPercent(20, false, true, true));
        assertEquals(30, LiquidGlassMath.effectiveMenuOpacityPercent(30, true, true, false));
    }

    @Test
    public void monochromeGlassTintPreservesObsidianAndPorcelainNeutrality() {
        int dark = LiquidGlassMath.monochromeGlassFillArgb(true, 0.64f);
        int light = LiquidGlassMath.monochromeGlassFillArgb(false, 0.68f);
        assertEquals(0x0A, (dark >> 16) & 0xFF);
        assertEquals(0xF8, (light >> 16) & 0xFF);
    }

    @Test
    public void nightModeColorAndScopingRespectsPlayerOnlyAndHdrLimits() {
        assertFalse(NightModeOverlay.shouldShowForState(false, true, true));
        assertFalse(NightModeOverlay.shouldShowForState(true, true, false));
        assertTrue(NightModeOverlay.shouldShowForState(true, true, true));
        assertTrue(NightModeOverlay.shouldShowForState(true, false, false));

        // Non-warm neutral dimmer: pure black RGB with alpha scaled linearly.
        int neutral = NightModeOverlay.computeScrimColor(50, false, 100, false);
        assertEquals(0, (neutral >> 16) & 0xFF);
        assertEquals(0, (neutral >> 8) & 0xFF);
        assertEquals(0, neutral & 0xFF);

        // AMOLED-safe scrim stays pure black even with warm enabled; warmth applies via ColorMatrix filter.
        int warm = NightModeOverlay.computeScrimColor(50, true, 100, false);
        int r = (warm >> 16) & 0xFF;
        int g = (warm >> 8) & 0xFF;
        int b = warm & 0xFF;
        assertEquals(0, r);
        assertEquals(0, g);
        assertEquals(0, b);

        // HDR safety clamp restricts maximum alpha to <= 70% even when slider is at 85%.
        int hdrMax = NightModeOverlay.computeScrimColor(85, false, 45, true);
        int sdrMax = NightModeOverlay.computeScrimColor(85, false, 45, false);
        assertTrue(((hdrMax >>> 24) & 0xFF) < ((sdrMax >>> 24) & 0xFF));
        assertEquals(Math.round(0.70f * 255f), (hdrMax >>> 24) & 0xFF);
    }
}

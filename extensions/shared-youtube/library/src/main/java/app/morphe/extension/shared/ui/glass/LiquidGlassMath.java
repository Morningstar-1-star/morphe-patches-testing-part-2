/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.ui.glass;

/**
 * Pure JVM optical math helpers for iOS-inspired monochrome Liquid Glass:
 * rounded-rectangle signed distance, bevel refraction curve, and readable
 * black-and-white contrast opacity bounds.
 */
public final class LiquidGlassMath {

    private LiquidGlassMath() {
    }

    /**
     * Signed distance from point {@code (px, py)} centered inside a box of half-extents
     * {@code (halfW, halfH)} with top corner radius {@code topRadius} and bottom corner
     * radius {@code bottomRadius}. Negative values lie inside the shape; 0 is the rim.
     */
    public static float signedDistanceRoundedBox(float px, float py,
                                                 float halfW, float halfH,
                                                 float topRadius, float bottomRadius) {
        final float maxR = Math.max(0f, Math.min(halfW, halfH));
        final float r = clamp(py < 0f ? topRadius : bottomRadius, 0f, maxR);
        final float qx = Math.abs(px) - halfW + r;
        final float qy = Math.abs(py) - halfH + r;
        final float outside = (float) Math.hypot(Math.max(qx, 0f), Math.max(qy, 0f));
        final float inside = Math.min(Math.max(qx, qy), 0f);
        return inside + outside - r;
    }

    /**
     * Computes normalized bevel refraction pull factor in {@code [0, 1]}.
     * Zero at the center so interior text stays razor sharp; rises smoothly
     * near the curved rim to bend imagery like convex glass thickness.
     */
    public static float computeBevelRefractionFactor(float signedDistancePx, float bevelDepthPx) {
        if (signedDistancePx > 0f || bevelDepthPx <= 0.001f) {
            return 0f;
        }
        final float inward = -signedDistancePx;
        if (inward >= bevelDepthPx) {
            return 0f;
        }
        final float t = 1f - (inward / bevelDepthPx);
        return t * t * (3f - 2f * t);
    }

    /**
     * Computes effective B&amp;W surface opacity percentage ensuring crisp text legibility
     * even over bright thumbnails or when blur is unavailable.
     */
    public static int effectiveMenuOpacityPercent(int configuredPercent, boolean blurred,
                                                  boolean darkTheme, boolean liquidGlass) {
        final int clamped = Math.max(0, Math.min(100, configuredPercent));
        if (!blurred) {
            return Math.max(clamped, 92);
        }
        if (!liquidGlass) {
            return clamped;
        }
        final int minFloor = darkTheme ? 52 : 64;
        return Math.max(clamped, minFloor);
    }

    /**
     * Computes grayscale monochrome frost background tint color (0xAARRGGBB)
     * synced to light/dark theme without washed-out mid-gray mud.
     */
    public static int monochromeGlassFillArgb(boolean darkTheme, float alphaFraction) {
        final int alpha = Math.round(clamp(alphaFraction, 0f, 1f) * 255f);
        if (darkTheme) {
            return (alpha << 24) | 0x0A0A0E;
        }
        return (alpha << 24) | 0xF8F8FC;
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }
}

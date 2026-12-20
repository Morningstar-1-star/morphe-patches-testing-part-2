/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.ui.glass;

import android.content.Context;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.os.Build;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.SharedYouTubeSettings;

/**
 * Hardware-accelerated Android 13+ (API 33) AGSL {@link RuntimeShader} for iOS-style
 * Liquid Glass optical edge refraction and monochrome Fresnel caustic highlights.
 * <p>
 * Executed purely by Skia inside {@link android.graphics.RenderNode} with zero bitmap copies,
 * automatically falling back to pure blur when API &lt; 33, Android Power Saver is active,
 * or {@link SharedYouTubeSettings#GLASS_LIQUID_SHADER} is turned off.
 */
public final class LiquidGlassShader {

    /**
     * AGSL program performing rounded-box SDF optical bevel refraction near boundaries
     * while keeping interior typography 100% undistorted.
     */
    private static final String AGSL_REFRACTION_SOURCE = ""
            + "uniform shader content;\n"
            + "uniform float2 resolution;\n"
            + "uniform float4 rect;\n"
            + "uniform float2 radii;\n"
            + "uniform float darkMode;\n"
            + "uniform float strength;\n"
            + "float sdRoundedBox(float2 p, float2 b, float2 tbR) {\n"
            + "    float r = (p.y < 0.0) ? tbR.x : tbR.y;\n"
            + "    float2 q = abs(p) - b + float2(r, r);\n"
            + "    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0, 0.0))) - r;\n"
            + "}\n"
            + "half4 main(float2 fragCoord) {\n"
            + "    float2 size = max(rect.zw - rect.xy, float2(1.0, 1.0));\n"
            + "    float2 center = 0.5 * (rect.xy + rect.zw);\n"
            + "    float2 halfSize = 0.5 * size;\n"
            + "    float2 p = fragCoord - center;\n"
            + "    float maxR = min(halfSize.x, halfSize.y);\n"
            + "    float2 cr = clamp(radii, float2(1.0, 1.0), float2(maxR, maxR));\n"
            + "    float d = sdRoundedBox(p, halfSize, cr);\n"
            + "    if (d > 0.0) {\n"
            + "        return content.eval(fragCoord);\n"
            + "    }\n"
            + "    float edgeDepth = clamp(min(size.x, size.y) * 0.24, 14.0, 28.0);\n"
            + "    float band = 1.0 - smoothstep(0.0, edgeDepth, -d);\n"
            + "    float2 eps = float2(1.5, 0.0);\n"
            + "    float2 grad = float2(\n"
            + "        sdRoundedBox(p + eps.xy, halfSize, cr) - sdRoundedBox(p - eps.xy, halfSize, cr),\n"
            + "        sdRoundedBox(p + eps.yx, halfSize, cr) - sdRoundedBox(p - eps.yx, halfSize, cr)\n"
            + "    );\n"
            + "    float gradLen = max(length(grad), 0.001);\n"
            + "    float2 normal = grad / gradLen;\n"
            + "    float pull = band * band * 11.5 * strength;\n"
            + "    float2 maxCoord = max(resolution - float2(1.0, 1.0), float2(1.0, 1.0));\n"
            + "    float2 sampleCoord = clamp(fragCoord - normal * pull, float2(0.0, 0.0), maxCoord);\n"
            + "    half4 baseCol = content.eval(sampleCoord);\n"
            + "    float lightAlign = clamp(dot(normal, float2(-0.7071, -0.7071)), -1.0, 1.0);\n"
            + "    float glow = band * (0.35 + 0.65 * max(0.0, lightAlign)) * strength;\n"
            + "    float shade = band * max(0.0, -lightAlign) * strength;\n"
            + "    half delta = half(darkMode > 0.5 ? (0.20 * glow - 0.06 * shade) : (0.26 * glow - 0.05 * shade));\n"
            + "    return half4(clamp(baseCol.rgb + half3(delta), half3(0.0, 0.0, 0.0), half3(1.0, 1.0, 1.0)), baseCol.a);\n"
            + "}\n";

    private static volatile boolean shaderCompileFailed;
    private static volatile long lastPowerSaveCheckMs;
    private static volatile boolean lastPowerSaveMode;

    private LiquidGlassShader() {
    }

    /**
     * Returns whether AGSL optical refraction is supported and enabled on this device.
     */
    public static boolean isHardwareRefractionEnabled() {
        if (shaderCompileFailed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return false;
        }
        if (!SharedYouTubeSettings.GLASS_LIQUID_SHADER.get()) {
            return false;
        }
        return !isPowerSaveMode();
    }

    private static boolean isPowerSaveMode() {
        final long now = android.os.SystemClock.uptimeMillis();
        if (now - lastPowerSaveCheckMs < 4000L) {
            return lastPowerSaveMode;
        }
        lastPowerSaveCheckMs = now;
        try {
            Context ctx = Utils.getContext();
            if (ctx != null) {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                lastPowerSaveMode = pm != null && pm.isPowerSaveMode();
            }
        } catch (Throwable ignored) {
            lastPowerSaveMode = false;
        }
        return lastPowerSaveMode;
    }

    /**
     * Wraps a base blur {@link RenderEffect} with hardware AGSL optical refraction on API 33+,
     * or returns {@code baseEffect} untouched when disabled or unsupported.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    @Nullable
    public static RenderEffect applyRefractionEffect(@Nullable RenderEffect baseEffect,
                                                     int width, int height,
                                                     float topRadiusPx, float bottomRadiusPx,
                                                     boolean darkMode, float strength) {
        if (baseEffect == null || width <= 0 || height <= 0 || !isHardwareRefractionEnabled()) {
            return baseEffect;
        }
        try {
            RuntimeShader shader = new RuntimeShader(AGSL_REFRACTION_SOURCE);
            shader.setFloatUniform("resolution", (float) width, (float) height);
            shader.setFloatUniform("rect", 0f, 0f, (float) width, (float) height);
            shader.setFloatUniform("radii", Math.max(1f, topRadiusPx), Math.max(1f, bottomRadiusPx));
            shader.setFloatUniform("darkMode", darkMode ? 1f : 0f);
            shader.setFloatUniform("strength", Math.max(0f, Math.min(1f, strength)));
            RenderEffect refraction = RenderEffect.createRuntimeShaderEffect(shader, "content");
            return RenderEffect.createChainEffect(refraction, baseEffect);
        } catch (Throwable ex) {
            shaderCompileFailed = true;
            Logger.printDebug(() -> "LiquidGlassShader disabled after compile failure: " + ex.getMessage());
            return baseEffect;
        }
    }
}

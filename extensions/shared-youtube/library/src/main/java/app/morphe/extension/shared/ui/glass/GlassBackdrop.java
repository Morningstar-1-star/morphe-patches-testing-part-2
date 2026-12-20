/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches/pull/4621
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.ui.glass;

import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Rect;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import androidx.annotation.ColorInt;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The content behind a glass capsule, recorded again for each frame into a blurred render node.
 * The node only refers to the drawings of the views, so it is fast. Drawn by
 * {@link GlassCapsuleDrawable.Host#drawBackdrop(Canvas)} on a hardware accelerated canvas.
 * Videos are left out, see {@link #drawWithoutSurfaceViews(Canvas, View)}.
 */
@RequiresApi(Build.VERSION_CODES.S)
@SuppressWarnings("unused")
public final class GlassBackdrop {

    /**
     * The colors of the blurred content are made more vivid and slightly brighter, which looks like frosted
     * glass. A blur alone makes the colors dull and gray.
     */
    private static final ColorMatrix FROSTED_GLASS_COLORS = createFrostedGlassColors();

    private static ColorMatrix createFrostedGlassColors() {
        ColorMatrix colors = new ColorMatrix();
        // Keep backdrop colors calm and near-monochrome so B&W glass stays crystal clean.
        colors.setSaturation(0.28f);
        final float brightness = 6f;
        colors.postConcat(new ColorMatrix(new float[]{
                1, 0, 0, 0, brightness,
                0, 1, 0, 0, brightness,
                0, 0, 1, 0, brightness,
                0, 0, 0, 1, 0
        }));
        return colors;
    }

    /**
     * Android 12.0 can keep showing the old blurred content after a node is recorded again,
     * until the node is given a new render effect.
     */
    public static final boolean RENEW_BLUR_AFTER_RECORDING = Build.VERSION.SDK_INT == Build.VERSION_CODES.S;

    private static final Rect CLIP_BOUNDS = new Rect();
    private static final float[] MATRIX_VALUES = new float[9];

    /**
     * How many views are being drawn into a blurred backdrop. A backdrop drawn inside another one is
     * not recorded again, as the views behind a glass view can hold another glass view.
     */
    private static int recordingDepth;

    private final RenderNode node;
    private final int[] targetLocation = new int[2];
    private final int[] sourceLocation = new int[2];
    private float blurRadius;
    private boolean liquidRefractionEnabled;
    private float liquidTopRadiusPx;
    private float liquidBottomRadiusPx;
    private boolean liquidDarkMode;
    private int lastEffectWidth = -1;
    private int lastEffectHeight = -1;
    private boolean recording;

    public GlassBackdrop(String name, float blurRadius) {
        node = new RenderNode(name);
        setBlurRadius(blurRadius);
    }

    /**
     * @param blurRadius More than 0.
     */
    public void setBlurRadius(float blurRadius) {
        if (blurRadius == this.blurRadius) return;
        this.blurRadius = blurRadius;
        setRenderEffect();
    }

    /**
     * Configures optional API 33+ AGSL optical edge refraction synchronized with card/capsule geometry.
     */
    public void setLiquidRefraction(boolean enabled, float topRadiusPx, float bottomRadiusPx, boolean darkMode) {
        if (liquidRefractionEnabled == enabled
                && Math.abs(liquidTopRadiusPx - topRadiusPx) < 0.5f
                && Math.abs(liquidBottomRadiusPx - bottomRadiusPx) < 0.5f
                && liquidDarkMode == darkMode) {
            return;
        }
        liquidRefractionEnabled = enabled;
        liquidTopRadiusPx = topRadiusPx;
        liquidBottomRadiusPx = bottomRadiusPx;
        liquidDarkMode = darkMode;
        cachedDrawHash = Integer.MIN_VALUE;
        setRenderEffect();
    }

    private void setRenderEffect() {
        node.setRenderEffect(createFrostedChain(
                blurRadius,
                liquidRefractionEnabled,
                lastEffectWidth,
                lastEffectHeight,
                liquidTopRadiusPx,
                liquidBottomRadiusPx,
                liquidDarkMode));
    }

    /**
     * Builds the shared monochrome frosted blur + optional API 33+ AGSL optical refraction
     * effect chain reused by {@link GlassBackdrop} and glass menu backdrops.
     */
    public static RenderEffect createFrostedChain(float blurRadius, boolean liquidRefraction,
                                                int width, int height,
                                                float topRadiusPx, float bottomRadiusPx,
                                                boolean darkMode) {
        RenderEffect base = RenderEffect.createChainEffect(
                RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(FROSTED_GLASS_COLORS)),
                RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP));
        if (liquidRefraction && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && width > 0 && height > 0) {
            RenderEffect refracted = LiquidGlassShader.applyRefractionEffect(
                    base, width, height, topRadiusPx, bottomRadiusPx, darkMode, 0.92f);
            if (refracted != null) {
                return refracted;
            }
        }
        return base;
    }

    /**
     * @return If views are being drawn into a blurred backdrop.
     */
    public static boolean isRecording() {
        return recordingDepth > 0;
    }

    private static boolean isSurfaceView(View view) {
        return view instanceof SurfaceView || view instanceof TextureView;
    }

    private static boolean holdsSurfaceView(ViewGroup group) {
        for (int i = 0, count = group.getChildCount(); i < count; i++) {
            View child = group.getChildAt(i);
            if (isSurfaceView(child) || (child instanceof ViewGroup childGroup && holdsSurfaceView(childGroup))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDrawn(View child) {
        return !isSurfaceView(child) && child.getVisibility() == View.VISIBLE && child.getAlpha() > 0;
    }

    /**
     * Draws a view like {@link View#draw(Canvas)}, without the {@link SurfaceView}s and {@link TextureView}s in it.
     * A surface view moves its surface to where it is drawn, so a video drawn here too would be moved, and
     * Android 12 and 13 crash when the surface is moved from two places at once. Texture views share their
     * layer with every place they are drawn in.
     * <p>
     * Only the groups that hold such a view are drawn here view by view, so their own drawing and the positions of
     * their children are copied. The other views are drawn from their render nodes and stay up to date by
     * themselves. {@link #copiedStateHash(View)} changes when the copied part changes.
     */
    public static void drawWithoutSurfaceViews(Canvas canvas, View view) {
        recordingDepth++;
        try {
            drawSkippingSurfaceViews(canvas, view);
        } finally {
            recordingDepth--;
        }
    }

    private static void drawSkippingSurfaceViews(Canvas canvas, View view) {
        if (!(view instanceof ViewGroup group) || !holdsSurfaceView(group)) {
            view.draw(canvas);
            return;
        }

        // The canvas is already moved by the scroll of the group, as in View#updateDisplayListIfDirty.
        final int scrollX = group.getScrollX();
        final int scrollY = group.getScrollY();
        final int groupSaveCount = canvas.save();
        Drawable background = group.getBackground();
        if (background != null) {
            // The background does not scroll, as in View#drawBackground.
            canvas.translate(scrollX, scrollY);
            background.draw(canvas);
            canvas.translate(-scrollX, -scrollY);
        }
        if (group.getClipToPadding()) {
            canvas.clipRect(scrollX + group.getPaddingLeft(), scrollY + group.getPaddingTop(),
                    scrollX + group.getWidth() - group.getPaddingRight(),
                    scrollY + group.getHeight() - group.getPaddingBottom());
        }

        for (int i = 0, count = group.getChildCount(); i < count; i++) {
            View child = group.getChildAt(i);
            if (!isDrawn(child)) continue;

            final int width = child.getWidth();
            final int height = child.getHeight();
            final int saveCount = canvas.save();
            canvas.translate(child.getLeft(), child.getTop());
            canvas.concat(child.getMatrix());
            if (group.getClipChildren()) canvas.clipRect(0, 0, width, height);
            if (child.getClipBounds(CLIP_BOUNDS)) canvas.clipRect(CLIP_BOUNDS);
            final float alpha = child.getAlpha();
            if (alpha < 1) canvas.saveLayerAlpha(0, 0, width, height, Math.round(255 * alpha));
            canvas.translate(-child.getScrollX(), -child.getScrollY());
            drawSkippingSurfaceViews(canvas, child);
            canvas.restoreToCount(saveCount);
        }
        canvas.restoreToCount(groupSaveCount);
    }

    /**
     * A hash of what {@link #drawWithoutSurfaceViews(Canvas, View)} copies of a view: the backgrounds and scroll of
     * the groups that hold a surface view, and which children they draw, with their place, size, transformation
     * and alpha. A blurred copy is drawn again when the hash changes.
     */
    public static int copiedStateHash(View view) {
        if (!(view instanceof ViewGroup group) || !holdsSurfaceView(group)) return 0;

        int hash = System.identityHashCode(group.getBackground());
        hash = 31 * hash + group.getScrollX();
        hash = 31 * hash + group.getScrollY();
        for (int i = 0, count = group.getChildCount(); i < count; i++) {
            View child = group.getChildAt(i);
            if (!isDrawn(child)) continue;

            child.getMatrix().getValues(MATRIX_VALUES);
            hash = 31 * hash + System.identityHashCode(child);
            hash = 31 * hash + child.getLeft();
            hash = 31 * hash + child.getTop();
            hash = 31 * hash + child.getWidth();
            hash = 31 * hash + child.getHeight();
            hash = 31 * hash + Arrays.hashCode(MATRIX_VALUES);
            hash = 31 * hash + Float.floatToIntBits(child.getAlpha());
            hash = 31 * hash + copiedStateHash(child);
        }
        return hash;
    }

    /**
     * Draws the source blurred, over a background color, where it is behind the target.
     *
     * @param target     The view the glass is the background of.
     * @param source     The view behind the target, which must not hold the target.
     * @param background Drawn below the source, which may have no background of its own.
     *                   Without it, blurred text would be mostly clear and the sharp text would show.
     */
    public void draw(Canvas canvas, View target, View source, @ColorInt int background) {
        RecordingCanvas recording = beginRecording(canvas, target, background);
        if (recording == null) return;
        try {
            drawSource(recording, source);
        } finally {
            endRecording();
        }
        canvas.drawRenderNode(node);
    }

    /**
     * Draws the sources blurred, over a background color, where they are behind the target.
     *
     * @param sources The views behind the target, in the order they are drawn. None may hold the target.
     */
    public void draw(Canvas canvas, View target, List<View> sources, @ColorInt int background) {
        RecordingCanvas recording = beginRecording(canvas, target, background);
        if (recording == null) return;
        try {
            for (View source : sources) {
                drawSource(recording, source);
            }
        } finally {
            endRecording();
        }
        canvas.drawRenderNode(node);
    }

    /**
     * @return The canvas to draw the sources on, or null if nothing is recorded.
     */
    @Nullable
    private RecordingCanvas beginRecording(Canvas canvas, View target, @ColorInt int background) {
        final int width = target.getWidth();
        final int height = target.getHeight();
        if (width <= 0 || height <= 0) return null;
        if (isRecording()) {
            // Another backdrop is drawing this view (such as a glass menu blurring the activity).
            // Reuse the last recorded blur instead of drawing a solid fill, because drawing a dirty
            // view on a hardware canvas updates its live RenderNode and would make it flicker solid.
            if (!recording && node.hasDisplayList()
                    && node.getWidth() == width && node.getHeight() == height) {
                canvas.drawRenderNode(node);
            } else {
                canvas.drawColor(background);
                if (!recording) {
                    target.postInvalidateOnAnimation();
                }
            }
            return null;
        }

        target.getLocationInWindow(targetLocation);
        if (width != lastEffectWidth || height != lastEffectHeight) {
            lastEffectWidth = width;
            lastEffectHeight = height;
            if (liquidRefractionEnabled) {
                setRenderEffect();
            }
        }
        node.setPosition(0, 0, width, height);
        RecordingCanvas recordingCanvas = node.beginRecording(width, height);
        recordingCanvas.drawColor(background);
        recording = true;
        recordingDepth++;
        return recordingCanvas;
    }

    private int cachedDrawHash = Integer.MIN_VALUE;
    private int cachedDrawBg;
    private int cachedDrawWidth = -1;
    private int cachedDrawHeight = -1;

    /**
     * Draws the cached {@link RenderNode} without re-recording {@code sources} when target size,
     * background tint, and {@link #copiedStateHash(View)} across {@code sources} are unchanged.
     */
    public void drawCached(Canvas canvas, View target, List<View> sources, int background) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            draw(canvas, target, sources, background);
            return;
        }
        int hash = 17;
        hash = 31 * hash + sources.size();
        hash = 31 * hash + target.getTop();
        hash = 31 * hash + Float.floatToRawIntBits(target.getTranslationY());
        for (int i = 0, n = sources.size(); i < n; i++) {
            View source = sources.get(i);
            if (source != null) {
                hash = 31 * hash + copiedStateHash(source);
                hash = 31 * hash + source.getVisibility();
            }
        }
        final int w = target.getWidth();
        final int h = target.getHeight();
        if (hash == cachedDrawHash
                && background == cachedDrawBg
                && w == cachedDrawWidth
                && h == cachedDrawHeight
                && node.hasDisplayList()) {
            canvas.drawRenderNode(node);
            return;
        }
        cachedDrawHash = hash;
        cachedDrawBg = background;
        cachedDrawWidth = w;
        cachedDrawHeight = h;
        draw(canvas, target, sources, background);
    }

    private void endRecording() {
        recording = false;
        recordingDepth--;
        node.endRecording();
        if (RENEW_BLUR_AFTER_RECORDING) setRenderEffect();
    }

    private void drawSource(RecordingCanvas recording, View source) {
        source.getLocationInWindow(sourceLocation);
        final int saveCount = recording.save();
        recording.translate(sourceLocation[0] - targetLocation[0], sourceLocation[1] - targetLocation[1]);
        drawSkippingSurfaceViews(recording, source);
        recording.restoreToCount(saveCount);
    }

    /**
     * Finds visible sibling views stacked behind {@code host} (up to 6 ancestor levels)
     * suitable for backdrop blurring without drawing {@code host} itself.
     */
    public static List<View> findBackdropSources(View host) {
        List<View> sources = new ArrayList<>();
        View current = host;
        ViewParent parent = current.getParent();
        int depth = 0;
        while (parent instanceof ViewGroup group && depth < 6) {
            for (int i = 0, count = group.getChildCount(); i < count; i++) {
                View sibling = group.getChildAt(i);
                if (sibling == current) {
                    break;
                }
                if (sibling.getVisibility() == View.VISIBLE
                        && sibling.getWidth() > 0 && sibling.getHeight() > 0) {
                    sources.add(sibling);
                }
            }
            current = group;
            parent = current.getParent();
            depth++;
        }
        return sources;
    }
}

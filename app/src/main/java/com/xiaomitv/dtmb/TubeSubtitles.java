package com.xiaomitv.dtmb;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;

import androidx.media3.common.text.Cue;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * YouTube 双字幕叠加视图：主字幕在上（大号纯白）、次字幕在下（小号淡色）。
 * 支持用户自定义字幕缩放比例与垂直距底位置，并在底部推荐栏展开时整体自动上移避让。
 */
final class TubeSubtitles extends View {
    static final int MIN_SCALE_PERCENT = 70;
    static final int MAX_SCALE_PERCENT = 150;
    static final int DEFAULT_SCALE_PERCENT = 100;
    static final int SCALE_STEP_PERCENT = 5;

    static final int MIN_BOTTOM_PERCENT = 1;
    static final int MAX_BOTTOM_PERCENT = 30;
    static final int DEFAULT_BOTTOM_PERCENT = 4;
    static final int BOTTOM_STEP_PERCENT = 1;

    private static final float PRIMARY_TEXT_HEIGHT = 0.041f;
    private static final float SECONDARY_TEXT_HEIGHT = 0.032f;
    private static final float PAIR_GAP = 0.008f;

    private static final int PRIMARY_FILL = Color.WHITE;
    private static final int PRIMARY_STROKE = 0xe6000000;
    private static final int PRIMARY_SHADOW = 0x99000000;

    // 次字幕颜色明显更淡，描边与阴影同步减淡以突出主次层级
    private static final int SECONDARY_FILL = 0xb8ffffff;
    private static final int SECONDARY_STROKE = 0xa6000000;
    private static final int SECONDARY_SHADOW = 0x73000000;

    private final TextPaint primaryPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final TextPaint secondaryPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);

    private String primaryText = "";
    private String secondaryText = "";
    private boolean previewEnabled;
    private String previewPrimary = "";
    private String previewSecondary = "";
    private StaticLayout primaryLayout;
    private StaticLayout secondaryLayout;
    private int panelHeight;
    private int scalePercent = DEFAULT_SCALE_PERCENT;
    private int bottomPercent = DEFAULT_BOTTOM_PERCENT;

    TubeSubtitles(Context context) {
        super(context);
        setFocusable(false);
        primaryPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        primaryPaint.setStrokeJoin(Paint.Join.ROUND);

        secondaryPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        secondaryPaint.setStrokeJoin(Paint.Join.ROUND);
    }

    static int clampScale(int percent) {
        return Math.max(MIN_SCALE_PERCENT, Math.min(MAX_SCALE_PERCENT, percent));
    }

    static int clampBottom(int percent) {
        return Math.max(MIN_BOTTOM_PERCENT, Math.min(MAX_BOTTOM_PERCENT, percent));
    }

    /** 设置字幕大小缩放百分比（70% - 150%），主次字幕按同比例缩放。 */
    void setScalePercent(int percent) {
        int clamped = clampScale(percent);
        if (scalePercent == clamped) return;
        scalePercent = clamped;
        rebuildAllLayouts();
    }

    /** 设置字幕距底部边距百分比（1% - 30% 屏高），仅控制垂直上下位置。 */
    void setBottomPercent(int percent) {
        int clamped = clampBottom(percent);
        if (bottomPercent == clamped) return;
        bottomPercent = clamped;
        invalidate();
    }

    /** 调节大小或位置时开启预览：当前无实时台词时展示示例双字幕，结束后恢复。 */
    void setPreview(boolean enabled, String samplePrimary, String sampleSecondary) {
        String nextPrimary = samplePrimary == null ? "" : samplePrimary;
        String nextSecondary = sampleSecondary == null ? "" : sampleSecondary;
        if (previewEnabled == enabled
                && previewPrimary.equals(nextPrimary)
                && previewSecondary.equals(nextSecondary)) {
            return;
        }
        previewEnabled = enabled;
        previewPrimary = nextPrimary;
        previewSecondary = nextSecondary;
        rebuildAllLayouts();
    }

    /** 设置主字幕（来自 ExoPlayer 的 Cue 列表）。 */
    void setCues(List<Cue> cues) {
        // 忽略 VTT 自带的定位和底色，按时间片去重并保留行序。
        LinkedHashSet<String> lines = new LinkedHashSet<>();
        if (cues != null) {
            for (Cue cue : cues) {
                if (cue == null || cue.text == null) continue;
                for (String part : cue.text.toString().split("\\r?\\n")) {
                    String line = part.trim();
                    if (!line.isEmpty()) lines.add(line);
                }
            }
        }
        String next = String.join("\n", lines);
        if (primaryText.equals(next)) return;
        primaryText = next;
        updateContentDescription();
        rebuildAllLayouts();
    }

    /** 设置次字幕纯文本（来自独立 WebVTT 解析器）。 */
    void setSecondaryText(String text) {
        String next = text == null ? "" : text.trim();
        if (secondaryText.equals(next)) return;
        secondaryText = next;
        updateContentDescription();
        rebuildAllLayouts();
    }

    /** 清空主、次全部字幕。 */
    void clear() {
        boolean changed = !primaryText.isEmpty() || !secondaryText.isEmpty() || previewEnabled;
        primaryText = "";
        secondaryText = "";
        previewEnabled = false;
        primaryLayout = null;
        secondaryLayout = null;
        if (changed) {
            setContentDescription(null);
            invalidate();
        }
    }

    void setPanelHeight(int height) {
        if (panelHeight == height) return;
        panelHeight = height;
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        rebuildAllLayouts();
    }

    private boolean usePreviewSamples() {
        return previewEnabled && primaryText.isEmpty() && secondaryText.isEmpty();
    }

    private void updateContentDescription() {
        if (primaryText.isEmpty() && secondaryText.isEmpty()) {
            setContentDescription(null);
        } else if (secondaryText.isEmpty()) {
            setContentDescription(primaryText);
        } else if (primaryText.isEmpty()) {
            setContentDescription(secondaryText);
        } else {
            setContentDescription(primaryText + "\n" + secondaryText);
        }
    }

    private void rebuildAllLayouts() {
        float scale = scalePercent / 100f;
        boolean sample = usePreviewSamples();
        String shownPrimary = sample ? previewPrimary : primaryText;
        String shownSecondary = sample ? previewSecondary : secondaryText;
        primaryLayout = buildLayout(shownPrimary, primaryPaint, PRIMARY_TEXT_HEIGHT * scale, 0.085f);
        secondaryLayout = buildLayout(shownSecondary, secondaryPaint, SECONDARY_TEXT_HEIGHT * scale, 0.075f);
        invalidate();
    }

    private StaticLayout buildLayout(String text, TextPaint paint, float heightRatio, float strokeRatio) {
        int width = Math.round(getWidth() * 0.9f);
        if (text.isEmpty() || width <= 0 || getHeight() <= 0) return null;
        paint.setTextSize(getHeight() * heightRatio);
        paint.setStrokeWidth(Math.max(1f, paint.getTextSize() * strokeRatio));
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(true)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .build();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (primaryLayout == null && secondaryLayout == null) return;
        float scale = scalePercent / 100f;
        float gap = (primaryLayout != null && secondaryLayout != null) ? getHeight() * PAIR_GAP * scale : 0f;
        float totalHeight = (primaryLayout != null ? primaryLayout.getHeight() : 0f)
                + gap
                + (secondaryLayout != null ? secondaryLayout.getHeight() : 0f);
        float bottomMargin = getHeight() * (bottomPercent / 100f);
        float bottom = panelHeight > 0
                ? Math.max(bottomMargin, panelHeight + getHeight() * 0.025f)
                : bottomMargin;
        float y = Math.max(0f, getHeight() - bottom - totalHeight);

        if (primaryLayout != null) {
            drawLayout(canvas, primaryLayout, primaryPaint, y,
                    PRIMARY_FILL, PRIMARY_STROKE, PRIMARY_SHADOW, 0.08f, 0.045f);
            y += primaryLayout.getHeight() + gap;
        }
        if (secondaryLayout != null) {
            drawLayout(canvas, secondaryLayout, secondaryPaint, y,
                    SECONDARY_FILL, SECONDARY_STROKE, SECONDARY_SHADOW, 0.06f, 0.035f);
        }
    }

    private void drawLayout(Canvas canvas, StaticLayout layout, TextPaint paint, float top,
                            int fillColor, int strokeColor, int shadowColor,
                            float shadowRadiusRatio, float shadowDyRatio) {
        int saved = canvas.save();
        canvas.translate((getWidth() - layout.getWidth()) / 2f, top);
        float size = paint.getTextSize();
        paint.setStyle(Paint.Style.FILL_AND_STROKE);
        paint.setColor(strokeColor);
        paint.setShadowLayer(size * shadowRadiusRatio, 0f, size * shadowDyRatio, shadowColor);
        layout.draw(canvas);
        paint.clearShadowLayer();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fillColor);
        layout.draw(canvas);
        canvas.restoreToCount(saved);
    }
}

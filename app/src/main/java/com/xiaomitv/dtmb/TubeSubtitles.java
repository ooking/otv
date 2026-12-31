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

/** YouTube 文本字幕。复用同一份排版绘制阴影、描边和白字，背景完全透明。 */
final class TubeSubtitles extends View {
    private static final float TEXT_HEIGHT = 0.041f;
    private static final float BOTTOM_MARGIN = 0.075f;
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private String text = "";
    private StaticLayout layout;
    private int panelHeight;

    TubeSubtitles(Context context) {
        super(context);
        setFocusable(false);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    void setCues(List<Cue> cues) {
        // 忽略 VTT 自带的定位和底色，按时间片去重并保留行序。
        LinkedHashSet<String> lines = new LinkedHashSet<>();
        for (Cue cue : cues) {
            if (cue == null || cue.text == null) continue;
            for (String part : cue.text.toString().split("\\r?\\n")) {
                String line = part.trim();
                if (!line.isEmpty()) lines.add(line);
            }
        }
        String next = String.join("\n", lines);
        if (text.equals(next)) return;
        text = next;
        setContentDescription(text.isEmpty() ? null : text);
        rebuildLayout();
    }

    void setPanelHeight(int height) {
        if (panelHeight == height) return;
        panelHeight = height;
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        rebuildLayout();
    }

    private void rebuildLayout() {
        layout = null;
        int width = Math.round(getWidth() * 0.9f);
        if (!text.isEmpty() && width > 0 && getHeight() > 0) {
            paint.setTextSize(getHeight() * TEXT_HEIGHT);
            paint.setStrokeWidth(Math.max(1f, paint.getTextSize() * 0.085f));
            layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setIncludePad(true)
                    .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                    .build();
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (layout == null) return;
        float bottom = Math.max(getHeight() * BOTTOM_MARGIN, panelHeight + getHeight() * 0.025f);
        float top = Math.max(0f, getHeight() - bottom - layout.getHeight());
        int saved = canvas.save();
        canvas.translate((getWidth() - layout.getWidth()) / 2f, top);

        float size = paint.getTextSize();
        paint.setStyle(Paint.Style.FILL_AND_STROKE);
        paint.setColor(0xe6000000);
        paint.setShadowLayer(size * 0.08f, 0f, size * 0.045f, 0x99000000);
        layout.draw(canvas);
        paint.clearShadowLayer();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        layout.draw(canvas);
        canvas.restoreToCount(saved);
    }
}

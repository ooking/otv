package com.xiaomitv.dtmb;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Non-interactive loading indicator for full screens, player overlays and inline rows. */
final class OtvLoading extends LinearLayout {
    private final TextView message;
    private final TextView title;

    static OtvLoading centered(Context context, TvStyle style, int sizeDp, CharSequence text) {
        return new OtvLoading(context, style, sizeDp, false, text);
    }

    static OtvLoading inline(Context context, TvStyle style, CharSequence text) {
        return new OtvLoading(context, style, 26, true, text);
    }

    static OtvLoading player(Context context, TvStyle style) {
        OtvLoading view = centered(context, style, 56, "");
        view.setBackground(style.glassSurface());
        view.setPadding(style.dp(24), style.dp(18), style.dp(24), style.dp(18));
        return view;
    }

    private OtvLoading(Context context, TvStyle style, int sizeDp, boolean inline, CharSequence text) {
        super(context);
        setOrientation(inline ? HORIZONTAL : VERTICAL);
        setGravity(inline ? Gravity.START | Gravity.CENTER_VERTICAL : Gravity.CENTER);
        setBaselineAligned(false);
        int size = style.dp(sizeDp);
        addView(new Logo(context, sizeDp), new LayoutParams(size, size));

        int gap = style.dp(inline ? 8 : 10);
        if (inline) {
            title = null;
        } else {
            title = style.text(16, TvStyle.TEXT, true);
            title.setMaxWidth(style.dp(460));
            title.setGravity(Gravity.CENTER);
            title.setPadding(0, gap, 0, 0);
            style.trim(title, 1);
            title.setVisibility(GONE);
            addView(title, new LayoutParams(-2, -2));
        }
        message = style.text(sizeDp >= 80 ? 16 : 14, TvStyle.MUTED, false);
        message.setGravity(inline ? Gravity.START : Gravity.CENTER);
        message.setMaxWidth(style.dp(460));
        message.setPaddingRelative(inline ? gap : 0, inline ? 0 : gap, 0, 0);
        style.trim(message, 2);
        addView(message, new LayoutParams(-2, -2));
        setMessage(text);
    }

    void setMessage(CharSequence text) {
        message.setText(text);
        message.setVisibility(TextUtils.isEmpty(text) ? GONE : VISIBLE);
    }

    void setTitle(CharSequence text) {
        if (title == null) return;
        title.setText(text);
        boolean visible = !TextUtils.isEmpty(text);
        title.setVisibility(visible ? VISIBLE : GONE);
        message.setPadding(0, visible ? title.getPaddingTop() / 2 : title.getPaddingTop(), 0, 0);
    }

    /** Draw only inside the screen of the transparent logo. Coordinates are fractions of the square asset. */
    static final class Logo extends ImageView {
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint();
        private final ValueAnimator pulse = ValueAnimator.ofFloat(0f, 1f);

        Logo(Context context, int sizeDp) {
            super(context);
            setImageResource(sizeDp <= 36 ? R.drawable.otv_logo_small : R.drawable.otv_logo);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            dot.setColor(0xfffff9e7);
            pulse.setDuration(1350);
            pulse.setRepeatCount(ValueAnimator.INFINITE);
            pulse.setInterpolator(new LinearInterpolator());
            pulse.addUpdateListener(animation -> invalidate());
        }

        @Override public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            if (visible && ValueAnimator.areAnimatorsEnabled()) {
                if (!pulse.isStarted()) pulse.start();
            } else {
                pulse.cancel();
            }
        }

        @Override protected void onDetachedFromWindow() {
            pulse.cancel();
            super.onDetachedFromWindow();
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            if (w > 0 && h > 0) {
                glow.setShader(new RadialGradient(w * 0.5f, h * 0.56f, Math.min(w, h) * 0.2f,
                        0xffffffff, 0x00ffffff, Shader.TileMode.CLAMP));
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float size = getWidth();
            float phase = pulse.getAnimatedFraction();
            boolean running = pulse.isRunning();
            if (running) {
                glow.setAlpha(Math.round(16f * (1f - (float) Math.cos(phase * Math.PI * 2))));
                canvas.drawPaint(glow);
            }
            for (int i = 0; i < 3; i++) {
                float wave = running
                        ? Math.max(0f, 1f - Math.abs(phase - (0.3f + i * 0.2f)) / 0.3f)
                        : 1f;
                dot.setAlpha(108 + Math.round(147 * wave));
                canvas.drawCircle(size * (0.39f + i * 0.11f), size * (0.56f - 0.035f * wave),
                        size * (0.026f + 0.009f * wave), dot);
            }
        }
    }
}

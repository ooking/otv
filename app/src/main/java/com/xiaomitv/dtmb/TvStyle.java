package com.xiaomitv.dtmb;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.StateListAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

/**
 * 统一电视端视觉规范（tvOS 影院玻璃风），全面联动 TvTheme（主题色 / 窗口透明度 / 圆角大小）。
 */
final class TvStyle {
    static final int BG_DARK = 0xff0b0c10;
    static final int GRAPHITE = 0xff111318;
    static final int PANEL = 0xf216181f;
    static final int GLASS_STROKE = 0x30ffffff;
    static final int TILE = 0xb8242834;
    static final int TILE_BORDER = 0x24ffffff;
    static final int GAP = 0xff14161c;
    static final int EDGE = 0x30ffffff;
    static final int TEXT = 0xfff7f8fc;
    static final int MUTED = 0xb8d8dfee;
    static final int FOCUS = 0xffffffff;
    static final int FOCUS_TEXT = 0xff0d111a;
    static final int ACCENT = 0xff38bdf8;
    static final int LIVE_TEXT = 0xff6ee7b7;
    static final int LIVE_BG = 0x3810b981;
    static final int LIVE_BORDER = 0x6634d399;
    static final int LIVE_TEXT_ON_LIGHT = 0xff047857;
    static final int LIVE_BG_ON_LIGHT = 0x1f059669;
    static final int LIVE_BORDER_ON_LIGHT = 0x55059669;
    static final int GOLD_GUIDE = 0xfffbbf24;
    static final int PILL_DEFAULT = 0xe016181f;

    private static final int[] FOCUSED = {android.R.attr.state_focused};
    private static final int[] SELECTED = {android.R.attr.state_selected};
    private static final int[] DISABLED = {-android.R.attr.state_enabled};
    private static final int[] DEFAULT = {};

    private final Context context;
    private TvTheme theme;

    TvStyle(Context context) {
        this.context = context;
        this.theme = TvTheme.load(context);
    }

    TvTheme theme() {
        return theme;
    }

    void reloadTheme() {
        this.theme = TvTheme.load(context);
    }

    int accentColor() {
        return theme.palette.accent;
    }

    int panelRadius() {
        return theme.corner.panelDp;
    }

    int cardRadius() {
        return theme.corner.cardDp;
    }

    int itemRadius() {
        return theme.corner.itemDp;
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    int insetX() {
        return dp(Math.max(24, context.getResources().getConfiguration().screenWidthDp * 0.036f));
    }

    int insetY() {
        return dp(Math.max(18, context.getResources().getConfiguration().screenHeightDp * 0.042f));
    }

    TextView text(int size, int color, boolean medium) {
        TextView view = new TextView(context);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return view;
    }

    TextView title(String label) {
        TextView view = text(24, TEXT, true);
        view.setText(label);
        return view;
    }

    void trim(TextView view, int lines) {
        view.setMaxLines(lines);
        view.setEllipsize(TextUtils.TruncateAt.END);
    }

    GradientDrawable surface(int color, int radius, int stroke) {
        return surface(color, radius, stroke, 1);
    }

    GradientDrawable surface(int color, int radius, int stroke, float strokeDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) drawable.setStroke(Math.max(1, dp(strokeDp)), stroke);
        return drawable;
    }

    /** 联动当前主题色、窗口透明度与圆角大小的面板底盒 */
    GradientDrawable glassSurface() {
        return tvOsGlass(panelRadius());
    }

    GradientDrawable tvOsGlass(int radiusDp) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{
                        theme.withPanelAlpha(theme.palette.panelTop),
                        theme.withPanelAlpha(theme.palette.panelBottom)
                });
        drawable.setCornerRadius(dp(radiusDp));
        drawable.setStroke(Math.max(1, dp(1)), 0x33ffffff);
        return drawable;
    }

    /** 联动主题色与透明度的胶囊底色 */
    GradientDrawable chipSurface() {
        int alpha = Math.max(0xc4, theme.opacity.alpha);
        return surface(theme.withAlpha(theme.palette.panelTop, alpha), 99, 0x33ffffff);
    }

    /** 联动主题色、透明度与圆角的选台卡片底盒 */
    GradientDrawable cardSurface(boolean focused) {
        int bg = focused
                ? theme.withAlpha(theme.palette.rowHighlight, Math.min(255, theme.opacity.alpha + 14))
                : theme.withPanelAlpha(theme.palette.panelBottom);
        return surface(bg, cardRadius(), focused ? 0xf2ffffff : 0x2bffffff, focused ? 2f : 1f);
    }

    /** 100% 不透明影院环境光渐变底（联动当前主题色，用于节目表与全屏浏览墙，无复杂图片干扰阅读） */
    Drawable epgBackdrop() {
        return new AmbientBackdropDrawable(theme);
    }

    /** 纯代码绘制的电视大屏影院环境光背景：深色对角基底 + 左上/右下柔和主题微光 + 底部暗角收束 */
    private static final class AmbientBackdropDrawable extends Drawable {
        private final TvTheme theme;
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Paint topGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Paint bottomGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Paint vignettePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);

        AmbientBackdropDrawable(TvTheme theme) {
            this.theme = theme;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            int w = bounds.width();
            int h = bounds.height();
            if (w <= 0 || h <= 0) return;

            TvTheme.Palette p = theme.palette;
            // 1. 深邃对角影院基底：左上偏深、中段柔和过渡、右下沉稳收尾
            basePaint.setShader(new LinearGradient(
                    0, 0, w, h,
                    new int[]{p.bgTop, p.bgMid, p.bgTop},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP));

            // 2. 左上主氛围光晕（托起顶部 Hero 节目详情区）
            float topRadius = Math.max(w * 0.62f, h * 0.85f);
            topGlowPaint.setShader(new RadialGradient(
                    w * 0.14f, h * 0.04f, topRadius,
                    new int[]{
                            theme.withAlpha(p.accent, 0x26),
                            theme.withAlpha(p.accent, 0x0d),
                            Color.TRANSPARENT
                    },
                    new float[]{0f, 0.45f, 1f},
                    Shader.TileMode.CLAMP));

            // 3. 右下次氛围光晕（平衡大屏视觉重心，克制不抢卡片文字）
            float bottomRadius = Math.max(w * 0.55f, h * 0.78f);
            bottomGlowPaint.setShader(new RadialGradient(
                    w * 0.88f, h * 0.94f, bottomRadius,
                    new int[]{
                            theme.withAlpha(p.rowHighlight, 0x55),
                            theme.withAlpha(p.accent, 0x10),
                            Color.TRANSPARENT
                    },
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));

            // 4. 极轻底部与边缘暗角，增强节目卡片对比度
            vignettePaint.setShader(new LinearGradient(
                    0, 0, 0, h,
                    new int[]{0x00000000, 0x00000000, 0x38000000},
                    new float[]{0f, 0.72f, 1f},
                    Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            canvas.drawRect(b, basePaint);
            canvas.drawRect(b, topGlowPaint);
            canvas.drawRect(b, bottomGlowPaint);
            canvas.drawRect(b, vignettePaint);
        }

        @Override
        public void setAlpha(int alpha) {
            basePaint.setAlpha(alpha);
            topGlowPaint.setAlpha(alpha);
            bottomGlowPaint.setAlpha(alpha);
            vignettePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            basePaint.setColorFilter(colorFilter);
            topGlowPaint.setColorFilter(colorFilter);
            bottomGlowPaint.setColorFilter(colorFilter);
            vignettePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    /** 顶部无边界柔和暗角渐变遮罩 */
    GradientDrawable topScrim() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xe606080e, 0x8c06080e, 0x0006080e});
    }

    /** 底部无边界柔和暗角渐变遮罩 */
    GradientDrawable bottomScrim() {
        return new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xf206080e, 0xb8080a10, 0x33080a10, 0x00080a10});
    }

    LinearLayout panel(int horizontalPadding, int verticalPadding) {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(glassSurface());
        panel.setPadding(dp(horizontalPadding), dp(verticalPadding), dp(horizontalPadding),
                dp(verticalPadding));
        return panel;
    }

    ListView list() {
        ListView list = new ListView(context);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        return list;
    }

    Button button(String label, Runnable onClick) {
        return capsuleButton(label, onClick);
    }

    Button capsuleButton(String label, Runnable onClick) {
        Button button = new Button(context);
        button.setText(label);
        button.setTextSize(13.5f);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(14), dp(7), dp(14), dp(7));
        trim(button, 1);
        button.setTextColor(focusText(TEXT));
        capsuleSurface(button);
        button.setOnClickListener(view -> onClick.run());
        return button;
    }

    Button capsuleButton(String label, int iconRes, Runnable onClick) {
        Button button = capsuleButton(label, onClick);
        setLeadingIcon(button, iconRes, 15);
        return button;
    }

    void setLeadingIcon(TextView view, int iconRes, int sizeDp) {
        setLeadingIcon(view, iconRes, sizeDp, 7);
    }

    void setLeadingIcon(TextView view, int iconRes, int sizeDp, int paddingDp) {
        Drawable icon = context.getDrawable(iconRes).mutate();
        int size = dp(sizeDp);
        icon.setBounds(0, 0, size, size);
        view.setCompoundDrawablePadding(dp(paddingDp));
        view.setCompoundDrawablesRelative(icon, null, null, null);
        view.setCompoundDrawableTintList(view.getTextColors());
    }

    void styleLiveBadge(TextView badge, boolean onLight) {
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(dp(7), dp(2), dp(7), dp(2));
        badge.setTextColor(onLight ? LIVE_TEXT_ON_LIGHT : LIVE_TEXT);
        badge.setBackground(surface(
                onLight ? LIVE_BG_ON_LIGHT : LIVE_BG,
                99,
                onLight ? LIVE_BORDER_ON_LIGHT : LIVE_BORDER));
        setLeadingIcon(badge, R.drawable.ic_playing, 10, 4);
    }

    void styleSelectableLiveBadge(TextView badge) {
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(dp(7), dp(2), dp(7), dp(2));
        badge.setDuplicateParentStateEnabled(true);
        ColorStateList textColors = new ColorStateList(
                new int[][]{SELECTED, FOCUSED, DEFAULT},
                new int[]{LIVE_TEXT_ON_LIGHT, LIVE_TEXT_ON_LIGHT, LIVE_TEXT});
        badge.setTextColor(textColors);
        StateListDrawable background = new StateListDrawable();
        background.addState(SELECTED, surface(LIVE_BG_ON_LIGHT, 99, LIVE_BORDER_ON_LIGHT));
        background.addState(FOCUSED, surface(LIVE_BG_ON_LIGHT, 99, LIVE_BORDER_ON_LIGHT));
        background.addState(DEFAULT, surface(LIVE_BG, 99, LIVE_BORDER));
        badge.setBackground(background);
        setLeadingIcon(badge, R.drawable.ic_playing, 10, 4);
    }

    ColorStateList focusText(int restingColor) {
        return new ColorStateList(new int[][]{DISABLED, FOCUSED, SELECTED, DEFAULT},
                new int[]{MUTED, FOCUS_TEXT, FOCUS_TEXT, restingColor});
    }

    /** 高亮态文字/图标着色（用于已收藏的暖金色星标，聚焦时转为深琥珀以确保白底清晰对比） */
    ColorStateList highlightText(int restingColor, int focusedColor) {
        return new ColorStateList(new int[][]{DISABLED, FOCUSED, SELECTED, DEFAULT},
                new int[]{MUTED, focusedColor, focusedColor, restingColor});
    }

    void capsuleSurface(View view) {
        int alpha = Math.max(0xc4, theme.opacity.alpha);
        StateListDrawable background = new StateListDrawable();
        background.addState(FOCUSED, surface(FOCUS, 99, Color.TRANSPARENT));
        background.addState(SELECTED, surface(FOCUS, 99, Color.TRANSPARENT));
        background.addState(DEFAULT, surface(theme.withAlpha(theme.palette.panelTop, alpha), 99, 0x33ffffff));
        view.setBackground(background);
        attachTvOsFocus(view, 1.04f, dp(6));
    }

    void focusSurface(View view) {
        int r = itemRadius();
        StateListDrawable background = new StateListDrawable();
        background.addState(FOCUSED, surface(FOCUS, r, Color.TRANSPARENT));
        background.addState(SELECTED, surface(FOCUS, r, Color.TRANSPARENT));
        background.addState(DEFAULT, surface(0x1effffff, r, 0x1cffffff));
        view.setBackground(background);
        attachTvOsFocus(view, 1.03f, dp(4));
    }

    /** 激活/已收藏状态的磁贴材质（暖金色微光底色与细描边，视觉区分极清晰） */
    void activeTileSurface(View view, int accentRgb) {
        int r = itemRadius();
        int tintBg = theme.withAlpha(accentRgb, 0x36);
        int tintStroke = theme.withAlpha(accentRgb, 0xb8);
        StateListDrawable background = new StateListDrawable();
        background.addState(FOCUSED, surface(FOCUS, r, Color.TRANSPARENT));
        background.addState(SELECTED, surface(FOCUS, r, Color.TRANSPARENT));
        background.addState(DEFAULT, surface(tintBg, r, tintStroke, 1.2f));
        view.setBackground(background);
        attachTvOsFocus(view, 1.03f, dp(4));
    }

    /** 滚动列表内的全宽行样式：不做水平放大，杜绝聚焦时左右边缘被滚动容器裁切 */
    void listRowSurface(View view) {
        int r = itemRadius();
        StateListDrawable background = new StateListDrawable();
        background.addState(FOCUSED, surface(FOCUS, r, Color.TRANSPARENT));
        background.addState(SELECTED, surface(FOCUS, r, Color.TRANSPARENT));
        background.addState(DEFAULT, surface(0x1cffffff, r, 0x1affffff));
        view.setBackground(background);
        attachElevation(view, dp(3));
    }

    void attachElevation(View view, int height) {
        attachTvOsFocus(view, 1.0f, height);
    }

    /** tvOS 经典弹性聚焦反馈：平滑放大 + 抬升阴影 */
    void attachTvOsFocus(View view, float scale, int elevationPx) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setStateListAnimator(null);
            return;
        }
        StateListAnimator animator = new StateListAnimator();
        animator.addState(FOCUSED, focusAnimator(view, scale, elevationPx));
        animator.addState(SELECTED, focusAnimator(view, scale, elevationPx));
        animator.addState(DEFAULT, focusAnimator(view, 1f, 0));
        view.setStateListAnimator(animator);
    }

    private AnimatorSet focusAnimator(View view, float scale, int elevationPx) {
        AnimatorSet set = new AnimatorSet();
        set.setDuration(150);
        set.setInterpolator(new DecelerateInterpolator(1.6f));
        set.playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, scale),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, scale),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Z, elevationPx)
        );
        return set;
    }
}

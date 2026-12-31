package com.xiaomitv.dtmb;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 仿 SmartTube 风格的覆盖式可伸缩左侧导航栏：
 * - 焦点在右侧内容区时收起为 68dp 极简图标栏，把最大屏幕留给视频封面；
 * - 焦点移入侧栏时以浮层平滑展开至 216dp，图标位置纹丝不动、右侧画面零抖动；
 * - 激活项带经典左侧红条，严格边界裁剪杜绝溢出。
 */
final class TubeNavRail {
    private static final int YT_RED = 0xffe11d38;
    private static final int COLLAPSED_DP = 68;
    private static final int EXPANDED_DP = 216;

    record Item(String key, String label, int iconRes, boolean dividerBefore) {}

    final FrameLayout view;
    private final Context context;
    private final TvStyle style;
    private final LinearLayout panel;
    private final View scrimRight;
    private final TextView brandText;
    private final LinearLayout list;
    private final List<NavRow> rows = new ArrayList<>();
    private final Consumer<String> onSelect;
    private final Runnable onMoveRight;
    private String activeKey = "";
    private boolean expanded;
    private ValueAnimator widthAnim;
    private final Runnable collapseCheck = this::checkCollapse;

    private void checkCollapse() {
        if (!panel.hasFocus()) setExpanded(false);
    }

    TubeNavRail(Context context, TvStyle style, List<Item> items,
                Consumer<String> onSelect, Runnable onMoveRight) {
        this.context = context;
        this.style = style;
        this.onSelect = onSelect;
        this.onMoveRight = onMoveRight;

        // 外层容器：左侧实色/深曜石导航抽屉 + 右侧柔和渐隐过渡阴影
        view = new FrameLayout(context);
        view.setClipChildren(true);
        view.setClipToPadding(true);

        LinearLayout shell = new LinearLayout(context);
        shell.setOrientation(LinearLayout.HORIZONTAL);
        view.addView(shell, new FrameLayout.LayoutParams(-2, -1));

        panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClipChildren(true);
        panel.setClipToPadding(true);
        panel.setPadding(style.dp(10), style.dp(16), style.dp(10), style.dp(12));
        applyPanelBackground(false);
        shell.addView(panel, new LinearLayout.LayoutParams(style.dp(COLLAPSED_DP), -1));

        // 展开时在导航栏右侧投射柔和暗色渐隐阴影，增强浮层景深
        scrimRight = new View(context);
        scrimRight.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xaa000000, 0x33000000, 0x00000000}));
        scrimRight.setAlpha(0f);
        scrimRight.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        shell.addView(scrimRight, new LinearLayout.LayoutParams(style.dp(36), -1));

        // 顶部品牌行：红底白三角标 + 展开时淡入的 YouTube 标题（图标水平位置固定不变）
        LinearLayout brandRow = new LinearLayout(context);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.setPadding(style.dp(9), style.dp(4), style.dp(8), style.dp(14));

        TextView playMark = style.text(13, Color.WHITE, true);
        playMark.setText("▶");
        playMark.setGravity(Gravity.CENTER);
        playMark.setBackground(style.surface(YT_RED, 7, Color.TRANSPARENT));
        brandRow.addView(playMark, new LinearLayout.LayoutParams(style.dp(30), style.dp(22)));

        brandText = style.text(17, TvStyle.TEXT, true);
        brandText.setText("YouTube");
        brandText.setSingleLine(true);
        brandText.setVisibility(View.GONE);
        brandText.setAlpha(0f);
        LinearLayout.LayoutParams btLp = new LinearLayout.LayoutParams(-2, -2);
        btLp.leftMargin = style.dp(10);
        brandRow.addView(brandText, btLp);
        panel.addView(brandRow, new LinearLayout.LayoutParams(-1, -2));

        // 导航项列表（严格裁剪，一屏可完整显示 9 项，极低分辨率自动平滑滚动兜底）
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(true);
        scroll.setClipToPadding(true);

        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        buildItems(items);
    }

    int collapsedWidthPx() {
        return style.dp(COLLAPSED_DP);
    }

    boolean hasFocus() {
        return panel.hasFocus();
    }

    void setActive(String key) {
        this.activeKey = key == null ? "" : key;
        for (NavRow row : rows) row.updateStyle();
    }

    void focusActive() {
        setExpanded(true);
        for (NavRow row : rows) {
            if (row.item.key().equals(activeKey)) {
                row.root.requestFocus();
                return;
            }
        }
        if (!rows.isEmpty()) rows.get(0).root.requestFocus();
    }

    void collapseNow() {
        panel.removeCallbacks(collapseCheck);
        setExpanded(false);
    }

    void refreshTheme() {
        applyPanelBackground(expanded);
        for (NavRow row : rows) row.updateStyle();
    }

    private void buildItems(List<Item> items) {
        rows.clear();
        list.removeAllViews();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            if (item.dividerBefore()) {
                View div = new View(context);
                div.setBackgroundColor(0x22ffffff);
                LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, style.dp(1));
                divLp.setMargins(style.dp(6), style.dp(8), style.dp(6), style.dp(8));
                list.addView(div, divLp);
            }
            NavRow row = new NavRow(item, i, items.size());
            rows.add(row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, style.dp(42));
            if (i > 0 && !item.dividerBefore()) lp.topMargin = style.dp(4);
            list.addView(row.root, lp);
        }
    }

    private void applyPanelBackground(boolean isExpanded) {
        TvTheme.Palette pal = style.theme().palette;
        int bg = isExpanded
                ? style.theme().withAlpha(pal.panelBottom, 0xf8)
                : style.theme().withAlpha(pal.bgTop, 0xf2);
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(bg);
        panel.setBackground(drawable);
    }

    private void setExpanded(boolean target) {
        if (expanded == target) return;
        expanded = target;
        applyPanelBackground(target);

        int from = panel.getLayoutParams().width;
        int to = style.dp(target ? EXPANDED_DP : COLLAPSED_DP);
        if (widthAnim != null) widthAnim.cancel();

        if (!ValueAnimator.areAnimatorsEnabled()) {
            ViewGroup.LayoutParams lp = panel.getLayoutParams();
            lp.width = to;
            panel.setLayoutParams(lp);
            scrimRight.setAlpha(target ? 1f : 0f);
            updateLabelsVisibility(target, target ? 1f : 0f);
            return;
        }

        if (target) updateLabelsVisibility(true, 0f);
        widthAnim = ValueAnimator.ofInt(from, to);
        widthAnim.setDuration(180);
        widthAnim.setInterpolator(new DecelerateInterpolator(1.8f));
        widthAnim.addUpdateListener(anim -> {
            ViewGroup.LayoutParams lp = panel.getLayoutParams();
            lp.width = (int) anim.getAnimatedValue();
            panel.setLayoutParams(lp);
            float frac = anim.getAnimatedFraction();
            float alpha = target ? frac : (1f - frac);
            scrimRight.setAlpha(alpha);
            updateLabelsVisibility(target || frac < 0.85f, alpha);
        });
        widthAnim.start();
    }

    private void updateLabelsVisibility(boolean visible, float alpha) {
        int vis = visible ? View.VISIBLE : View.GONE;
        brandText.setVisibility(vis);
        brandText.setAlpha(alpha);
        for (NavRow row : rows) {
            row.label.setVisibility(vis);
            row.label.setAlpha(alpha);
        }
    }

    private final class NavRow {
        final Item item;
        final LinearLayout root;
        final View indicator;
        final ImageView icon;
        final TextView label;

        NavRow(Item item, int index, int total) {
            this.item = item;
            root = new LinearLayout(context);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setFocusable(true);
            root.setFocusableInTouchMode(true);
            root.setClickable(true);
            root.setPadding(style.dp(4), 0, style.dp(10), 0);

            // SmartTube 经典左侧激活红条
            indicator = new View(context);
            indicator.setBackground(style.surface(YT_RED, 99, Color.TRANSPARENT));
            LinearLayout.LayoutParams indLp = new LinearLayout.LayoutParams(style.dp(3), style.dp(18));
            indLp.rightMargin = style.dp(7);
            root.addView(indicator, indLp);

            // 固定宽度图标槽位：收起与展开时图标水平坐标完全一致，无位移跳动
            icon = new ImageView(context);
            icon.setImageResource(item.iconRes());
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            root.addView(icon, new LinearLayout.LayoutParams(style.dp(20), style.dp(20)));

            label = style.text(14, TvStyle.TEXT, true);
            label.setText(item.label());
            style.trim(label, 1);
            label.setVisibility(View.GONE);
            label.setAlpha(0f);
            LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(0, -2, 1f);
            lblLp.leftMargin = style.dp(14);
            root.addView(label, lblLp);

            root.setOnClickListener(v -> onSelect.accept(item.key()));
            root.setOnFocusChangeListener((v, hasFocus) -> {
                updateStyle();
                panel.removeCallbacks(collapseCheck);
                if (hasFocus) {
                    setExpanded(true);
                } else {
                    // 下一帧再检查焦点是否真正离开整个导航栏，避免上下切换菜单项时闪烁收起
                    panel.post(collapseCheck);
                }
            });
            root.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (onMoveRight != null) onMoveRight.run();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP && index == 0) return true;
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && index == total - 1) return true;
                return false;
            });

            updateStyle();
        }

        void updateStyle() {
            boolean isActive = item.key().equals(activeKey);
            boolean isFocused = root.isFocused();
            int rad = Math.min(style.itemRadius(), 14);
            indicator.setVisibility(isActive ? View.VISIBLE : View.INVISIBLE);

            if (isFocused) {
                root.setBackground(style.surface(TvStyle.FOCUS, rad, Color.TRANSPARENT));
                icon.setImageTintList(ColorStateList.valueOf(TvStyle.FOCUS_TEXT));
                label.setTextColor(TvStyle.FOCUS_TEXT);
            } else if (isActive) {
                root.setBackground(style.surface(0x1effffff, rad, 0x26ffffff));
                icon.setImageTintList(ColorStateList.valueOf(TvStyle.TEXT));
                label.setTextColor(TvStyle.TEXT);
            } else {
                root.setBackground(null);
                icon.setImageTintList(ColorStateList.valueOf(0xb0d8dfee));
                label.setTextColor(0xb8d8dfee);
            }
        }
    }
}

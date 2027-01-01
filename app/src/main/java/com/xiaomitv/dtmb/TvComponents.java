package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 电视端可复用 tvOS 风格组件库：
 * 超过 1 处使用的胶囊标签、分段切换栏、进度条、台号徽章、居中卡片弹窗与悬浮选择面板均在此封装。
 */
final class TvComponents {
    private TvComponents() {}

    /** 高可读深色圆角信息胶囊（联动当前主题色与透明度） */
    static TextView glassChip(Context context, TvStyle style, String text) {
        TextView view = style.text(12, 0xf2ffffff, true);
        view.setText(text);
        view.setFontFeatureSettings("tnum");
        view.setSingleLine(true);
        style.trim(view, 1);
        view.setPadding(style.dp(12), style.dp(5), style.dp(12), style.dp(5));
        view.setBackground(style.chipSurface());
        return view;
    }

    /** tvOS 白底圆角台号徽章（复用于切台 HUD 与节目表 Hero 区） */
    static TextView channelNumberBadge(Context context, TvStyle style, boolean large) {
        TextView badge = style.text(large ? 18 : 13, TvStyle.FOCUS_TEXT, true);
        badge.setFontFeatureSettings("tnum");
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(style.surface(0xf8ffffff, large ? 12 : 8, Color.TRANSPARENT));
        if (large) {
            badge.setMinWidth(style.dp(46));
            badge.setMinHeight(style.dp(46));
            badge.setPadding(style.dp(10), style.dp(6), style.dp(10), style.dp(6));
        } else {
            badge.setPadding(style.dp(8), style.dp(2), style.dp(8), style.dp(2));
        }
        return badge;
    }

    /** tvOS 极细圆角进度条（联动主题强调色，复用于切台 HUD 与频道大卡片） */
    static ProgressBar progressBar(Context context, TvStyle style, int heightDp, boolean onLight) {
        ProgressBar bar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(onLight ? 0xff2563eb : style.accentColor()));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(onLight ? 0x22000000 : 0x33ffffff));
        return bar;
    }

    /** 统一带绿点的 LIVE 徽章 */
    static TextView liveBadge(Context context, TvStyle style, String text, boolean onLight) {
        TextView badge = style.text(11, onLight ? TvStyle.LIVE_TEXT_ON_LIGHT : TvStyle.LIVE_TEXT, true);
        badge.setText(text);
        style.styleLiveBadge(badge, onLight);
        return badge;
    }

    /** 预约提醒琥珀色胶囊徽章 */
    static TextView reminderBadge(Context context, TvStyle style) {
        TextView badge = style.text(11, TvStyle.GOLD_GUIDE, true);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(style.dp(8), style.dp(2), style.dp(8), style.dp(2));
        badge.setBackground(style.surface(0x33f59e0b, 99, 0x66fbbf24));
        style.setLeadingIcon(badge, R.drawable.ic_reminder, 12, 4);
        return badge;
    }

    /**
     * tvOS 悬浮分段胶囊切换栏（严格边界裁剪防溢出）：
     * 复用于底部选台栏的高频分组切换，以及节目表右上角的日期快捷切换。
     */
    static final class PillBar {
        record Item(String key, String label) {}

        final HorizontalScrollView view;
        private final Context context;
        private final TvStyle style;
        private final LinearLayout track;
        private final List<Button> buttons = new ArrayList<>();
        private final List<Item> items = new ArrayList<>();
        private String activeKey = "";
        private Consumer<String> onSelect;
        private Runnable onDown;
        private Runnable onUp;
        private Runnable onLeftAtStart;
        private Consumer<String> onItemFocus;
        private boolean selectOnFocus;

        PillBar(Context context, TvStyle style) {
            this.context = context;
            this.style = style;
            view = new HorizontalScrollView(context);
            view.setHorizontalScrollBarEnabled(false);
            view.setHorizontalFadingEdgeEnabled(true);
            view.setFadingEdgeLength(style.dp(18));
            view.setOverScrollMode(View.OVER_SCROLL_NEVER);
            // 严格裁剪，绝不让滚动项溢出覆盖右侧按钮
            view.setClipChildren(true);
            view.setClipToPadding(true);
            view.setBackground(style.chipSurface());
            view.setPadding(style.dp(5), style.dp(4), style.dp(5), style.dp(4));

            track = new LinearLayout(context);
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setGravity(Gravity.CENTER_VERTICAL);
            view.addView(track, new HorizontalScrollView.LayoutParams(-2, -2));
        }

        void setSelectOnFocus(boolean enabled) {
            this.selectOnFocus = enabled;
        }

        void setOnSelect(Consumer<String> onSelect) {
            this.onSelect = onSelect;
        }

        void setOnMoveOut(Runnable onUp, Runnable onDown) {
            this.onUp = onUp;
            this.onDown = onDown;
        }

        void setOnItemFocus(Consumer<String> listener) {
            onItemFocus = listener;
        }

        Button button(String key) {
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).key().equals(key)) return buttons.get(i);
            }
            return null;
        }

        void setOnMoveLeftStart(Runnable onLeftAtStart) {
            this.onLeftAtStart = onLeftAtStart;
        }

        void setItems(List<Item> newItems, String activeKey) {
            this.activeKey = activeKey == null ? "" : activeKey;
            boolean sameStructure = newItems.size() == items.size();
            if (sameStructure) {
                for (int i = 0; i < newItems.size(); i++) {
                    if (!newItems.get(i).equals(items.get(i))) { sameStructure = false; break; }
                }
            }
            if (sameStructure) {
                refreshStyles();
                return;
            }
            items.clear();
            items.addAll(newItems);
            buttons.clear();
            track.removeAllViews();

            for (int i = 0; i < items.size(); i++) {
                Item item = items.get(i);
                Button btn = new Button(context);
                btn.setText(item.label());
                btn.setTextSize(13);
                btn.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
                btn.setAllCaps(false);
                btn.setGravity(Gravity.CENTER);
                btn.setMinWidth(0);
                btn.setMinimumWidth(0);
                btn.setMinHeight(0);
                btn.setMinimumHeight(0);
                btn.setMaxWidth(style.dp(140));
                btn.setPadding(style.dp(13), style.dp(6), style.dp(13), style.dp(6));
                style.trim(btn, 1);

                btn.setOnClickListener(v -> activate(item.key()));
                btn.setOnFocusChangeListener((v, hasFocus) -> {
                    applyPillStyle(btn, item.key().equals(this.activeKey), hasFocus);
                    if (hasFocus) {
                        scrollButtonIntoView(btn);
                        if (onItemFocus != null) onItemFocus.accept(item.key());
                        if (selectOnFocus && !item.key().equals(this.activeKey) && !item.key().startsWith("more:")) {
                            activate(item.key());
                        }
                    }
                });
                final int idx = i;
                btn.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && idx == 0 && onLeftAtStart != null) {
                        onLeftAtStart.run();
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && onDown != null) {
                        onDown.run();
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP && onUp != null) {
                        onUp.run();
                        return true;
                    }
                    return false;
                });

                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                if (i > 0) lp.leftMargin = style.dp(3);
                track.addView(btn, lp);
                buttons.add(btn);
            }
            refreshStyles();
        }

        void refreshTheme() {
            view.setBackground(style.chipSurface());
            refreshStyles();
        }

        boolean focusActive() {
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).key().equals(activeKey)) {
                    return buttons.get(i).requestFocus();
                }
            }
            return !buttons.isEmpty() && buttons.get(0).requestFocus();
        }

        boolean containsFocus() {
            return view.hasFocus();
        }

        private void activate(String key) {
            if (!key.startsWith("more:")) {
                this.activeKey = key;
                refreshStyles();
            }
            if (onSelect != null) onSelect.accept(key);
        }

        private void refreshStyles() {
            for (int i = 0; i < buttons.size(); i++) {
                Button btn = buttons.get(i);
                applyPillStyle(btn, items.get(i).key().equals(activeKey), btn.isFocused());
            }
        }

        private void applyPillStyle(Button btn, boolean active, boolean focused) {
            if (focused) {
                btn.setBackground(style.surface(TvStyle.FOCUS, 99, Color.TRANSPARENT));
                btn.setTextColor(TvStyle.FOCUS_TEXT);
            } else if (active) {
                btn.setBackground(style.surface(0x36ffffff, 99, 0x66ffffff));
                btn.setTextColor(TvStyle.TEXT);
            } else {
                btn.setBackground(style.surface(Color.TRANSPARENT, 99, Color.TRANSPARENT));
                btn.setTextColor(TvStyle.MUTED);
            }
        }

        private void scrollButtonIntoView(View btn) {
            view.post(() -> {
                int target = btn.getLeft() - (view.getWidth() - btn.getWidth()) / 2;
                view.smoothScrollTo(Math.max(0, target), 0);
            });
        }
    }

    /**
     * tvOS 居中大圆角深曜石卡片弹窗容器：
     * 复用于扫码配对双栏卡片、手机连接管理弹窗等，彻底替代粗糙的系统原生弹窗。
     */
    static final class ModalCard {
        static Dialog show(Activity activity, TvStyle style, View content, int maxWidthDp) {
            Dialog dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            content.setBackground(style.glassSurface());
            dialog.setContentView(content);
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                window.setDimAmount(0.64f);
                WindowManager.LayoutParams lp = window.getAttributes();
                int screenW = activity.getResources().getConfiguration().screenWidthDp;
                lp.width = style.dp(Math.min(maxWidthDp, Math.max(320, screenW * 0.78f)));
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                lp.gravity = Gravity.CENTER;
                window.setAttributes(lp);
            }
            dialog.show();
            return dialog;
        }
    }

    /**
     * tvOS 右侧悬浮深曜石选择面板（严格裁剪防滚动溢出）：
     * 统一替代原生 AlertDialog 单选弹窗（用于分组、线路、播放源、音轨、语言、日期等）。
     */
    static final class ChoiceSheet {
        record Option(String label, String subtitle, boolean checked, Runnable action, boolean loading) {
            Option(String label, String subtitle, boolean checked, Runnable action) {
                this(label, subtitle, checked, action, false);
            }

            Option(String label, boolean checked, Runnable action) {
                this(label, "", checked, action);
            }
        }

        static int indexOf(Context context, List<Option> options, int labelRes) {
            if (labelRes == 0) return -1;
            String label = context.getString(labelRes);
            for (int i = 0; i < options.size(); i++) {
                if (label.equals(options.get(i).label())) return i;
            }
            return -1;
        }

        static Dialog show(Activity activity, TvStyle style, String title, String subtitle, List<Option> options) {
            return show(activity, style, title, subtitle, options, -1);
        }

        static Dialog show(Activity activity, TvStyle style, String title, String subtitle, List<Option> options,
                           int focusIndex) {
            Dialog dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(style.glassSurface());
            card.setPadding(style.dp(20), style.dp(20), style.dp(20), style.dp(18));

            TextView heading = style.text(19, TvStyle.TEXT, true);
            heading.setText(title);
            card.addView(heading);

            if (subtitle != null && !subtitle.isEmpty()) {
                TextView sub = style.text(13, TvStyle.MUTED, false);
                sub.setText(subtitle);
                sub.setPadding(0, style.dp(4), 0, 0);
                card.addView(sub);
            }

            View divider = new View(activity);
            divider.setBackgroundColor(0x22ffffff);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, style.dp(1));
            divLp.setMargins(0, style.dp(12), 0, style.dp(10));
            card.addView(divider, divLp);

            ScrollView scroll = new ScrollView(activity);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setClipChildren(true);
            scroll.setClipToPadding(true);

            LinearLayout list = new LinearLayout(activity);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(style.dp(6), style.dp(4), style.dp(6), style.dp(4));

            View initialFocus = null;
            for (int i = 0; i < options.size(); i++) {
                Option opt = options.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setFocusable(true);
                row.setFocusableInTouchMode(true);
                row.setClickable(true);
                row.setMinimumHeight(style.dp(46));
                row.setPadding(style.dp(14), style.dp(9), style.dp(14), style.dp(9));
                style.listRowSurface(row);

                if (opt.loading()) {
                    LinearLayout.LayoutParams logo = new LinearLayout.LayoutParams(style.dp(26), style.dp(26));
                    logo.setMarginEnd(style.dp(10));
                    row.addView(new OtvLoading.Logo(activity, 26), logo);
                }
                LinearLayout labels = new LinearLayout(activity);
                labels.setOrientation(LinearLayout.VERTICAL);
                labels.setDuplicateParentStateEnabled(true);
                TextView label = style.text(15, TvStyle.TEXT, true);
                label.setText(opt.label());
                label.setTextColor(style.focusText(TvStyle.TEXT));
                label.setDuplicateParentStateEnabled(true);
                style.trim(label, 1);
                labels.addView(label);

                if (opt.subtitle() != null && !opt.subtitle().isEmpty()) {
                    TextView meta = style.text(12, TvStyle.MUTED, false);
                    meta.setText(opt.subtitle());
                    meta.setTextColor(style.focusText(TvStyle.MUTED));
                    meta.setDuplicateParentStateEnabled(true);
                    style.trim(meta, 1);
                    labels.addView(meta);
                }
                row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));

                if (opt.checked()) {
                    TextView check = style.text(16, style.accentColor(), true);
                    check.setText("✓");
                    check.setTextColor(style.focusText(style.accentColor()));
                    check.setDuplicateParentStateEnabled(true);
                    row.addView(check);
                    if (focusIndex < 0) initialFocus = row;
                }
                if (i == focusIndex) initialFocus = row;

                row.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (opt.action() != null) opt.action().run();
                });

                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) rowLp.topMargin = style.dp(7);
                list.addView(row, rowLp);
                if (initialFocus == null && i == 0) initialFocus = row;
            }
            scroll.addView(list);
            card.addView(scroll, new LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT));

            dialog.setContentView(card);
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                window.setDimAmount(0.5f);
                WindowManager.LayoutParams lp = window.getAttributes();
                int screenW = activity.getResources().getConfiguration().screenWidthDp;
                lp.width = style.dp(Math.min(400, Math.max(300, screenW * 0.35f)));
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
                lp.x = style.dp(28);
                window.setAttributes(lp);
            }
            dialog.show();
            View focusTarget = initialFocus;
            if (focusTarget != null) card.post(focusTarget::requestFocus);
            return dialog;
        }
    }
}

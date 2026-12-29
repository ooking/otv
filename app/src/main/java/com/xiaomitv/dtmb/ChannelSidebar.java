package com.xiaomitv.dtmb;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.xiaomitv.dtmb.TvListings.Channel;
import com.xiaomitv.dtmb.TvListings.Program;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

final class ChannelSidebar {
    final LinearLayout view;
    private final Context context;
    private final TvStyle style;
    private final TvScreen.Actions actions;
    private final DateFormat timeFormat;
    private final SimpleDateFormat clockFormat;
    private final ChannelPreviews previews;

    // 顶部控制胶囊行 (图 2 胶囊条)
    private final LinearLayout controlsRow;
    private final Button filterBtn;
    private final Button guideBtn;
    private final Button optionsBtn;
    private final Button helpBtn;
    private final TextView clockView;
    private final Runnable clockTicker = new Runnable() {
        @Override
        public void run() {
            refreshClock();
            view.postDelayed(this, 15_000L);
        }
    };
    private boolean showingFavorites;
    private int windowStart;
    private static final int CARD_WINDOW = 15;

    // 中部横向电视频道走马灯 (图 2 底部横向频道卡片)
    private final HorizontalScrollView scroll;
    private final LinearLayout cardsContainer;

    // 提示及空状态操作区
    private final LinearLayout emptyContainer;
    private final TextView emptyText;
    private final Button emptyActionBtn;
    private Runnable emptyAction;

    private List<Channel> channels = Collections.emptyList();
    private Set<String> favorites = Collections.emptySet();
    private Function<Channel, Program> nowPlaying = channel -> null;
    private long playingId = -1;
    private long selectedId = -1;

    ChannelSidebar(Context context, TvStyle style, TvScreen.Actions actions, ChannelPreviews previews) {
        this.previews = previews;
        this.context = context;
        this.style = style;
        this.actions = actions;
        this.timeFormat = android.text.format.DateFormat.getTimeFormat(context);
        this.clockFormat = new SimpleDateFormat(
                context.getString(R.string.guide_clock_format),
                AppLanguage.activeLocale(context));

        // 底部整体浮层面板：深色毛玻璃，位于屏幕下部
        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackground(bottomGlassSurface());
        view.setPadding(style.dp(28), style.dp(18), style.dp(28), style.dp(20));

        // 1. 控制胶囊行
        controlsRow = new LinearLayout(context);
        controlsRow.setOrientation(LinearLayout.HORIZONTAL);
        controlsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams controlsParams = new LinearLayout.LayoutParams(-1, -2);
        controlsParams.bottomMargin = style.dp(14);
        view.addView(controlsRow, controlsParams);

        filterBtn = style.capsuleButton(context.getString(R.string.sidebar_all_channels), R.drawable.ic_channels, actions::filter);
        guideBtn = style.capsuleButton(context.getString(R.string.sidebar_guide), R.drawable.ic_guide, actions::openGuide);
        optionsBtn = style.capsuleButton(context.getString(R.string.sidebar_options), R.drawable.ic_settings, actions::options);
        helpBtn = style.capsuleButton(context.getString(R.string.sidebar_help), R.drawable.ic_help, actions::openHelp);

        addCapsule(controlsRow, filterBtn);
        Button browse = style.capsuleButton(context.getString(R.string.ip_browse), R.drawable.ic_channels, actions::browse);
        addCapsule(controlsRow, browse);
        addCapsule(controlsRow, guideBtn);
        addCapsule(controlsRow, optionsBtn);
        addCapsule(controlsRow, helpBtn);

        // 右侧单行展示当前日期与时间（等宽数字对齐，强制单行不断行）
        View spacer = new View(context);
        spacer.setFocusable(false);
        spacer.setMinimumWidth(style.dp(14));
        spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        controlsRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        clockView = style.text(12, 0xffd4d8e4, true);
        clockView.setTextSize(12.5f);
        clockView.setFontFeatureSettings("tnum");
        clockView.setSingleLine(true);
        style.trim(clockView, 1);
        clockView.setFocusable(false);
        clockView.setPadding(style.dp(12), style.dp(5), style.dp(12), style.dp(5));
        clockView.setBackground(style.surface(0x66222530, 12, 0x28ffffff));
        refreshClock();
        controlsRow.addView(clockView, new LinearLayout.LayoutParams(-2, -2));

        // 2. 空状态提示与快捷操作按钮
        emptyContainer = new LinearLayout(context);
        emptyContainer.setOrientation(LinearLayout.VERTICAL);
        emptyContainer.setPadding(style.dp(4), style.dp(10), style.dp(4), style.dp(8));
        emptyContainer.setVisibility(View.GONE);

        emptyText = style.text(16, 0xffc4c8d6, false);
        emptyContainer.addView(emptyText, new LinearLayout.LayoutParams(-1, -2));

        emptyActionBtn = style.capsuleButton("", () -> {
            if (emptyAction != null) emptyAction.run();
        });
        emptyActionBtn.setTextSize(15);
        emptyActionBtn.setPadding(style.dp(18), style.dp(9), style.dp(18), style.dp(9));
        emptyActionBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams emptyBtnParams = new LinearLayout.LayoutParams(-2, -2);
        emptyBtnParams.topMargin = style.dp(12);
        emptyContainer.addView(emptyActionBtn, emptyBtnParams);
        view.addView(emptyContainer, new LinearLayout.LayoutParams(-1, -2));

        // 3. 横向电视频道卡片走马灯
        scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setHorizontalFadingEdgeEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        cardsContainer = new LinearLayout(context);
        cardsContainer.setOrientation(LinearLayout.HORIZONTAL);
        cardsContainer.setClipChildren(false);
        cardsContainer.setClipToPadding(false);
        scroll.addView(cardsContainer, new LinearLayout.LayoutParams(-2, -2));
        view.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        // 按键导航绑定
        View.OnKeyListener topRowDownListener = (v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.getAction() == KeyEvent.ACTION_DOWN) {
                focusPrimaryContent();
                return true;
            }
            return false;
        };
        filterBtn.setOnKeyListener(topRowDownListener);
        browse.setOnKeyListener(topRowDownListener);
        guideBtn.setOnKeyListener(topRowDownListener);
        optionsBtn.setOnKeyListener(topRowDownListener);
        helpBtn.setOnKeyListener(topRowDownListener);
        emptyActionBtn.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_DOWN) {
                filterBtn.requestFocus();
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
        });
    }

    private void addCapsule(LinearLayout parent, Button button) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = style.dp(10);
        parent.addView(button, lp);
    }

    private GradientDrawable bottomGlassSurface() {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xf21a1c24, 0xf9101116});
        drawable.setCornerRadii(new float[]{
                style.dp(24), style.dp(24),
                style.dp(24), style.dp(24),
                0, 0,
                0, 0
        });
        drawable.setStroke(style.dp(1), 0x33ffffff);
        return drawable;
    }

    void startClock() {
        stopClock();
        refreshClock();
        view.postDelayed(clockTicker, 15_000L);
    }

    void stopClock() {
        view.removeCallbacks(clockTicker);
    }

    private void refreshClock() {
        clockView.setText(clockFormat.format(new Date()));
    }

    void update(List<Channel> channels, Set<String> favorites, long playingId, boolean onlyFavorites,
                TvScreen.EmptyState emptyState, Function<Channel, Program> nowPlaying) {
        refreshClock();
        boolean cardHadFocus = cardsContainer.hasFocus();
        boolean actionWasVisible = emptyActionBtn.getVisibility() == View.VISIBLE;
        boolean actionHadFocus = emptyActionBtn.hasFocus();
        boolean sidebarHasFocus = view.hasFocus();
        long focusId = this.playingId == playingId ? selectedId : playingId;
        this.channels = channels;
        this.favorites = favorites;
        this.playingId = playingId;
        this.nowPlaying = nowPlaying;

        filterBtn.setText(actions.groupLabel());
        filterBtn.setMaxWidth(style.dp(165));
        filterBtn.setSingleLine();
        filterBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (showingFavorites != onlyFavorites) {
            showingFavorites = onlyFavorites;
            style.setLeadingIcon(filterBtn,
                    onlyFavorites ? R.drawable.ic_favorite : R.drawable.ic_channels, 16);
        }
        emptyText.setText(emptyState.message());
        emptyAction = emptyState.action();
        boolean showAction = channels.isEmpty() && emptyState.hasAction();
        if (showAction) {
            emptyActionBtn.setText(emptyState.actionLabel());
            if (emptyState.iconRes() != 0) {
                style.setLeadingIcon(emptyActionBtn, emptyState.iconRes(), 16);
            } else {
                emptyActionBtn.setCompoundDrawablesRelative(null, null, null, null);
            }
            emptyActionBtn.setVisibility(View.VISIBLE);
        } else {
            emptyActionBtn.setVisibility(View.GONE);
        }
        emptyContainer.setVisibility(channels.isEmpty() ? View.VISIBLE : View.GONE);
        scroll.setVisibility(channels.isEmpty() ? View.GONE : View.VISIBLE);

        int target = 0;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).id() == focusId) { target = i; break; }
        }
        buildCards(target);
        if (channels.isEmpty()) {
            // 空状态按钮出现或原本聚焦于内容区时，自动引导焦点至主操作按钮
            if (showAction && (cardHadFocus || actionHadFocus || (!actionWasVisible && sidebarHasFocus))) {
                emptyActionBtn.requestFocus();
            } else if ((cardHadFocus || actionHadFocus) && !focusEmptyAction()) {
                filterBtn.requestFocus();
            }
        } else if ((cardHadFocus || actionHadFocus) && !focusCard(focusId)) {
            filterBtn.requestFocus();
        }
    }

    private void buildCards(int center) {
        windowStart = Math.max(0, Math.min(center - CARD_WINDOW / 2, channels.size() - CARD_WINDOW));
        cardsContainer.removeAllViews();
        if (channels.isEmpty()) return;

        int cardWidth = style.dp(196);
        int cardHeight = style.dp(102);

        for (int i = windowStart; i < Math.min(channels.size(), windowStart + CARD_WINDOW); i++) {
            Channel channel = channels.get(i);
            Program program = nowPlaying.apply(channel);
            boolean isCurrentPlaying = (playingId == channel.id());

            // 单个卡片容器
            LinearLayout card = new LinearLayout(context);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setClickable(true);
            card.setPadding(style.dp(12), style.dp(10), style.dp(12), style.dp(10));
            style.attachElevation(card, style.dp(6));

            // 1. 顶部行：台号徽章 + 频道名 + 播放状态点
            LinearLayout topRow = new LinearLayout(context);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            // 电台序号：不固定 3 位，有数字直接用数字
            String numStr = channel.number().isEmpty() ? String.valueOf(channel.id()) : channel.number();
            TextView numBadge = style.text(12, 0xffa0a4b5, true);
            numBadge.setText(favorites.contains(Long.toString(channel.id())) ? "★ " + numStr : numStr);
            numBadge.setPadding(style.dp(6), style.dp(1), style.dp(6), style.dp(2));
            numBadge.setBackground(style.surface(0x33ffffff, 6, Color.TRANSPARENT));
            topRow.addView(numBadge);

            TextView nameView = style.text(14, 0xffffffff, true);
            nameView.setText(channel.name());
            style.trim(nameView, 1);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0, -2, 1f);
            nameLp.leftMargin = style.dp(8);
            topRow.addView(nameView, nameLp);

            // 播放中胶囊徽章
            TextView liveBadge = style.text(10, TvStyle.LIVE_TEXT, true);
            liveBadge.setText(R.string.badge_playing);
            style.styleLiveBadge(liveBadge, false);
            liveBadge.setVisibility(isCurrentPlaying ? View.VISIBLE : View.GONE);
            LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(-2, -2);
            liveLp.leftMargin = style.dp(6);
            topRow.addView(liveBadge, liveLp);

            card.addView(topRow);

            // 2. 中部播放进度条（取代原先的普通分割线）
            android.widget.ProgressBar progressBar = new android.widget.ProgressBar(context, null,
                    android.R.attr.progressBarStyleHorizontal);
            progressBar.setMax(1000);
            LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(-1, style.dp(3));
            progressParams.setMargins(0, style.dp(8), 0, style.dp(6));
            card.addView(progressBar, progressParams);

            long nowTime = System.currentTimeMillis();
            boolean hasProgram = (program != null);
            boolean isPlayingNow = hasProgram && (nowTime >= program.start() && nowTime <= program.end());
            if (isPlayingNow && program.end() > program.start()) {
                int progressValue = (int) ((nowTime - program.start()) * 1000L / (program.end() - program.start()));
                progressBar.setProgress(Math.max(0, Math.min(1000, progressValue)));
                progressBar.setVisibility(View.VISIBLE);
            } else {
                progressBar.setProgress(0);
                progressBar.setVisibility(hasProgram ? View.VISIBLE : View.INVISIBLE);
            }

            // 3. 底部：播出完整起止时间与节目名
            TextView timeView = style.text(11, 0xff9094a6, false);
            style.trim(timeView, 1);
            if (program != null) {
                timeView.setText(timeFormat.format(new Date(program.start())) + " ~ "
                        + timeFormat.format(new Date(program.end())));
            } else {
                if (channel.iptv()) timeView.setText("IPTV");
                else timeView.setText(R.string.sidebar_current_slot);
            }
            LinearLayout details = new LinearLayout(context);
            details.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(details, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout labels = new LinearLayout(context);
            labels.setOrientation(LinearLayout.VERTICAL);
            details.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));
            labels.addView(timeView);

            TextView progView = style.text(13, 0xffdcdfe8, true);
            style.trim(progView, 1);
            progView.setPadding(0, style.dp(2), 0, 0);
            if (program != null) {
                progView.setText(program.title());
            } else {
                if (channel.iptv()) progView.setText(channel.group().isEmpty() ? channel.name() : channel.group());
                else progView.setText(isCurrentPlaying ? R.string.sidebar_on_air : R.string.sidebar_no_program);
            }
            labels.addView(progView);
            android.graphics.Bitmap image = channel.logo().startsWith("local:") ? null : previews.get(channel);
            if (image != null || !channel.logo().isEmpty()) {
                android.widget.ImageView thumbnail = new android.widget.ImageView(context);
                if (image != null) thumbnail.setImageBitmap(image);
                else previews.loadLogo(channel,thumbnail);
                thumbnail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(style.dp(56), style.dp(32));
                size.leftMargin = style.dp(6);
                details.addView(thumbnail, size);
            }

            // 动态焦点样式切换函数（彻底解决白底白字问题，确保高对比度）
            Runnable applyStyle = () -> {
                boolean hasFocus = card.isFocused();
                if (hasFocus) {
                    // 聚焦态：纯白底色，深黑色文字
                    card.setBackground(style.surface(0xffffffff, 12, Color.TRANSPARENT));
                    numBadge.setBackground(style.surface(0x1a000000, 6, Color.TRANSPARENT));
                    numBadge.setTextColor(0xff4b5563);
                    nameView.setTextColor(0xff121316); // 纯黑粗体电台名！彻底解决看不见问题
                    progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff2563eb));
                    progressBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x22000000));
                    timeView.setTextColor(0xff6b7280);
                    progView.setTextColor(0xff121316); // 纯黑粗体节目名！
                    if (isCurrentPlaying) style.styleLiveBadge(liveBadge, true);
                } else {
                    // 未聚焦态：深灰半透，白色及浅灰文字
                    card.setBackground(style.surface(0xdf222530, 12, 0x33ffffff));
                    numBadge.setBackground(style.surface(0x33ffffff, 6, Color.TRANSPARENT));
                    numBadge.setTextColor(0xffa0a4b5);
                    nameView.setTextColor(0xffffffff);
                    progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff3b82f6));
                    progressBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x26ffffff));
                    timeView.setTextColor(0xff9094a6);
                    progView.setTextColor(0xffdcdfe8);
                    if (isCurrentPlaying) style.styleLiveBadge(liveBadge, false);
                }
            };

            // 应用初始样式
            applyStyle.run();

            // 点击与按键切台
            final Channel currentChannel = channel;
            int cardIndex = i;
            card.setOnClickListener(v -> actions.select(currentChannel));
            card.setOnKeyListener((v, keyCode, event) -> handleCardKey(cardIndex, keyCode, event));

            card.setOnFocusChangeListener((v, hasFocus) -> {
                applyStyle.run();
                if (hasFocus) selectedId = currentChannel.id();
            });

            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(cardWidth, cardHeight);
            cardParams.rightMargin = style.dp(12);
            cardsContainer.addView(card, cardParams);
        }
    }

    private boolean handleCardKey(int cardIndex, int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_DOWN) {
            guideBtn.requestFocus();
            return true;
        }
        if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            boolean right = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
            boolean rtl = cardsContainer.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            int index = cardIndex + (right == rtl ? -1 : 1);
            if (index < 0 || index >= channels.size()) return true;
            if (index < windowStart || index >= windowStart + CARD_WINDOW) buildCards(index);
            View next = cardsContainer.getChildAt(index - windowStart);
            // 滚动容器会在相邻卡片超出可见范围时将它移入视野。
            if (next != null) next.requestFocus(right ? View.FOCUS_RIGHT : View.FOCUS_LEFT);
        }
        return true;
    }

    void restoreFocus(View previousFocus) {
        if (previousFocus != null
                && previousFocus.getVisibility() == View.VISIBLE
                && (previousFocus.getParent() == cardsContainer
                || previousFocus.getParent() == controlsRow
                || previousFocus == emptyActionBtn)
                && previousFocus.requestFocus()) {
            return;
        }
        if (!focusCard(selectedId) && !focusEmptyAction()) filterBtn.requestFocus();
    }

    void focusInitial() {
        selectedId = -1;
        if (!focusCard(playingId) && !focusEmptyAction()) filterBtn.requestFocus();
    }

    private boolean focusPrimaryContent() {
        if (!channels.isEmpty()) return focusCard(selectedId);
        return focusEmptyAction();
    }

    private boolean focusEmptyAction() {
        return emptyContainer.getVisibility() == View.VISIBLE
                && emptyActionBtn.getVisibility() == View.VISIBLE
                && emptyActionBtn.requestFocus();
    }

    private boolean focusCard(long preferredId) {
        int targetIndex = 0;
        for (int i = 0; i < channels.size(); i++) {
            long id = channels.get(i).id();
            if (id == preferredId) {
                targetIndex = i;
                break;
            }
            if (id == playingId) targetIndex = i;
        }
        if (targetIndex < windowStart || targetIndex >= windowStart + CARD_WINDOW) buildCards(targetIndex);
        View card = cardsContainer.getChildAt(targetIndex - windowStart);
        if (card == null || !card.requestFocus()) return false;
        selectedId = channels.get(targetIndex).id();
        return true;
    }
}

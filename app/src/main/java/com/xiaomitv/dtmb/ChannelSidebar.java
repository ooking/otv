package com.xiaomitv.dtmb;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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

/**
 * tvOS 风格无边界底部选台浮层（Shelf）：
 * 上方为可复用悬浮分段胶囊栏（实时切分组）与快捷胶囊，下方为 16:9 影院大卡片走马灯，
 * 焦点态采用 tvOS 经典 1.07x 弹性放大 + 纯白外光环，保留海报渐变质感。
 */
final class ChannelSidebar {
    private static final int[][] CARD_GRADIENTS = {
            {0xd91d4e89, 0xe80f1d36},
            {0xd90f6b5c, 0xe80d1d24},
            {0xd97c4a1d, 0xe81f1612},
            {0xd9433878, 0xe8141428},
            {0xd97a2944, 0xe8201219},
            {0xd9155e75, 0xe80d1c26}
    };

    final LinearLayout view;
    private final Context context;
    private final TvStyle style;
    private final TvScreen.Actions actions;
    private final DateFormat timeFormat;
    private final SimpleDateFormat clockFormat;
    private final ChannelPreviews previews;

    // 顶部行：可复用悬浮分段胶囊栏 + 右侧快捷操作胶囊 + 时钟
    private final TvComponents.PillBar groupBar;
    private final Button browseBtn;
    private final Button guideBtn;
    private final Button optionsBtn;
    private final TextView clockView;
    private final Runnable clockTicker = new Runnable() {
        @Override
        public void run() {
            refreshClock();
            view.postDelayed(this, 15_000L);
        }
    };
    private int windowStart;
    private static final int CARD_WINDOW = 15;

    // 下方横向 16:9 影院频道卡片走马灯
    private final HorizontalScrollView scroll;
    private final LinearLayout cardsContainer;

    // 空状态区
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
        this.clockFormat = new SimpleDateFormat("HH:mm", AppLanguage.activeLocale(context));

        // 无边界底部柔和渐变遮罩，取代硬边框贴边抽屉
        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackground(style.bottomScrim());
        view.setClipChildren(false);
        view.setClipToPadding(false);
        view.setPadding(style.insetX(), style.dp(42), style.insetX(), style.insetY());

        // 1. 顶部控制行：左侧精简分组胶囊栏（严格裁剪防溢出），右侧快捷操作与时钟
        LinearLayout controlsRow = new LinearLayout(context);
        controlsRow.setOrientation(LinearLayout.HORIZONTAL);
        controlsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams controlsParams = new LinearLayout.LayoutParams(-1, -2);
        controlsParams.bottomMargin = style.dp(12);
        view.addView(controlsRow, controlsParams);

        groupBar = new TvComponents.PillBar(context, style);
        groupBar.setSelectOnFocus(false);
        groupBar.setOnSelect(actions::selectGroup);
        groupBar.setOnMoveOut(null, this::focusPrimaryContent);
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(0, -2, 1f);
        groupLp.rightMargin = style.dp(12);
        controlsRow.addView(groupBar.view, groupLp);

        browseBtn = style.capsuleButton(context.getString(R.string.ip_browse), R.drawable.ic_channels, actions::browse);
        guideBtn = style.capsuleButton(context.getString(R.string.sidebar_guide), R.drawable.ic_guide, actions::openGuide);
        optionsBtn = style.capsuleButton(context.getString(R.string.sidebar_options), R.drawable.ic_settings, actions::options);
        addCapsule(controlsRow, browseBtn);
        addCapsule(controlsRow, guideBtn);
        addCapsule(controlsRow, optionsBtn);

        clockView = TvComponents.glassChip(context, style, "");
        clockView.setFocusable(false);
        refreshClock();
        controlsRow.addView(clockView, new LinearLayout.LayoutParams(-2, -2));

        // 2. 空状态提示与快捷操作按钮
        emptyContainer = new LinearLayout(context);
        emptyContainer.setOrientation(LinearLayout.VERTICAL);
        emptyContainer.setPadding(style.dp(4), style.dp(12), style.dp(4), style.dp(8));
        emptyContainer.setVisibility(View.GONE);

        emptyText = style.text(16, 0xd8e0ecff, false);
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

        // 3. 下方横向 16:9 影院频道卡片走马灯（左右留足安全内边距，防止聚焦放大被边沿裁切）
        scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setHorizontalFadingEdgeEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(style.dp(12), style.dp(14), style.dp(12), style.dp(14));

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
        browseBtn.setOnKeyListener(topRowDownListener);
        guideBtn.setOnKeyListener(topRowDownListener);
        optionsBtn.setOnKeyListener(topRowDownListener);
        emptyActionBtn.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_DOWN) {
                groupBar.focusActive();
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
        });
    }

    private void addCapsule(LinearLayout parent, Button button) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = style.dp(8);
        parent.addView(button, lp);
    }

    void startClock() {
        refreshClock();
        view.removeCallbacks(clockTicker);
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
        boolean sidebarHasFocus = view.hasFocus();
        boolean groupHadFocus = groupBar.containsFocus();
        boolean cardHadFocus = cardsContainer.hasFocus();
        boolean actionHadFocus = emptyActionBtn.isFocused();
        boolean actionWasVisible = emptyActionBtn.getVisibility() == View.VISIBLE;
        long focusId = selectedId != -1 ? selectedId : playingId;

        this.channels = channels;
        this.favorites = favorites;
        this.playingId = playingId;
        this.nowPlaying = nowPlaying;

        groupBar.setItems(actions.groupItems(), actions.activeGroupKey());

        TvScreen.EmptyState effectiveEmpty = onlyFavorites && channels.isEmpty()
                ? TvScreen.EmptyState.messageOnly(context.getString(R.string.empty_no_favorites))
                : emptyState;
        emptyText.setText(effectiveEmpty.message());
        emptyAction = effectiveEmpty.action();
        boolean showAction = channels.isEmpty() && effectiveEmpty.hasAction();
        emptyActionBtn.setText(effectiveEmpty.actionLabel());
        if (showAction && effectiveEmpty.iconRes() != 0) {
            style.setLeadingIcon(emptyActionBtn, effectiveEmpty.iconRes(), 16);
        } else {
            emptyActionBtn.setCompoundDrawablesRelative(null, null, null, null);
        }
        emptyActionBtn.setVisibility(showAction ? View.VISIBLE : View.GONE);
        emptyContainer.setVisibility(channels.isEmpty() ? View.VISIBLE : View.GONE);
        scroll.setVisibility(channels.isEmpty() ? View.GONE : View.VISIBLE);

        int target = 0;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).id() == focusId) { target = i; break; }
        }
        buildCards(target);
        if (groupHadFocus) return;
        if (channels.isEmpty()) {
            if (showAction && (cardHadFocus || actionHadFocus || (!actionWasVisible && sidebarHasFocus))) {
                emptyActionBtn.requestFocus();
            } else if ((cardHadFocus || actionHadFocus) && !focusEmptyAction()) {
                groupBar.focusActive();
            }
        } else if ((cardHadFocus || actionHadFocus) && !focusCard(focusId)) {
            groupBar.focusActive();
        }
    }

    private void buildCards(int center) {
        windowStart = Math.max(0, Math.min(center - CARD_WINDOW / 2, channels.size() - CARD_WINDOW));
        cardsContainer.removeAllViews();
        if (channels.isEmpty()) return;

        int cardWidth = style.dp(212);

        for (int i = windowStart; i < Math.min(channels.size(), windowStart + CARD_WINDOW); i++) {
            Channel channel = channels.get(i);
            Program program = nowPlaying.apply(channel);
            boolean isCurrentPlaying = (playingId == channel.id());
            int[] palette = CARD_GRADIENTS[Math.abs((int) (channel.id() % CARD_GRADIENTS.length))];

            // tvOS 16:9 影院大卡片容器
            LinearLayout card = new LinearLayout(context);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setClickable(true);
            card.setClipToOutline(true);
            style.attachTvOsFocus(card, 1.07f, style.dp(12));

            // 上半部：海报渐变区（台号胶囊 + LIVE 徽章 + 台标 + 频道名）
            LinearLayout poster = new LinearLayout(context);
            poster.setOrientation(LinearLayout.VERTICAL);
            poster.setPadding(style.dp(12), style.dp(10), style.dp(12), style.dp(10));
            GradientDrawable posterBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, palette);
            posterBg.setCornerRadii(new float[]{
                    style.dp(15), style.dp(15), style.dp(15), style.dp(15), 0, 0, 0, 0
            });
            poster.setBackground(posterBg);

            LinearLayout topRow = new LinearLayout(context);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            String numStr = channel.number().isEmpty() ? String.valueOf(channel.id()) : channel.number();
            TextView numBadge = style.text(11, 0xf2ffffff, true);
            numBadge.setFontFeatureSettings("tnum");
            numBadge.setText(favorites.contains(Long.toString(channel.id())) ? "★ " + numStr : numStr);
            numBadge.setPadding(style.dp(7), style.dp(2), style.dp(7), style.dp(2));
            numBadge.setBackground(style.surface(0x55000000, 7, Color.TRANSPARENT));
            topRow.addView(numBadge);

            View topSpacer = new View(context);
            topRow.addView(topSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

            if (isCurrentPlaying) {
                TextView liveBadge = TvComponents.liveBadge(context, style, context.getString(R.string.badge_playing), false);
                topRow.addView(liveBadge);
            }
            poster.addView(topRow);

            LinearLayout posterBottom = new LinearLayout(context);
            posterBottom.setOrientation(LinearLayout.HORIZONTAL);
            posterBottom.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(-1, -2);
            pbLp.topMargin = style.dp(14);
            poster.addView(posterBottom, pbLp);

            TextView nameView = style.text(15, TvStyle.TEXT, true);
            nameView.setText(channel.name());
            style.trim(nameView, 1);
            posterBottom.addView(nameView, new LinearLayout.LayoutParams(0, -2, 1f));

            android.graphics.Bitmap image = channel.logo().startsWith("local:") ? null : previews.get(channel);
            if (image != null || !channel.logo().isEmpty()) {
                ImageView thumbnail = new ImageView(context);
                thumbnail.setScaleType(ImageView.ScaleType.FIT_CENTER);
                if (image != null) thumbnail.setImageBitmap(image);
                else previews.loadLogo(channel, thumbnail);
                thumbnail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(style.dp(46), style.dp(24));
                size.leftMargin = style.dp(6);
                posterBottom.addView(thumbnail, size);
            }

            card.addView(poster, new LinearLayout.LayoutParams(-1, style.dp(74)));

            // 下半部：玻璃信息区（极细进度条 + 当前节目 + 时间）
            LinearLayout info = new LinearLayout(context);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(style.dp(12), style.dp(8), style.dp(12), style.dp(10));

            ProgressBar progressBar = TvComponents.progressBar(context, style, 3, false);
            LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(-1, style.dp(3));
            progressParams.bottomMargin = style.dp(6);
            info.addView(progressBar, progressParams);

            long nowTime = System.currentTimeMillis();
            boolean hasProgram = (program != null);
            boolean isPlayingNow = hasProgram && (nowTime >= program.start() && nowTime <= program.end());
            if (isPlayingNow && program.end() > program.start()) {
                int progressValue = (int) ((nowTime - program.start()) * 1000L / (program.end() - program.start()));
                progressBar.setProgress(Math.max(0, Math.min(1000, progressValue)));
                progressBar.setVisibility(View.VISIBLE);
            } else {
                progressBar.setProgress(0);
                progressBar.setVisibility(View.GONE);
            }

            TextView progView = style.text(13, 0xf2ffffff, true);
            style.trim(progView, 1);
            if (program != null) {
                progView.setText(program.title());
            } else if (channel.iptv()) {
                progView.setText(channel.group().isEmpty() ? channel.name() : channel.group());
            } else {
                progView.setText(isCurrentPlaying ? R.string.sidebar_on_air : R.string.sidebar_no_program);
            }
            info.addView(progView);

            TextView timeView = style.text(11, TvStyle.MUTED, false);
            timeView.setFontFeatureSettings("tnum");
            style.trim(timeView, 1);
            timeView.setPadding(0, style.dp(2), 0, 0);
            if (program != null) {
                timeView.setText(timeFormat.format(new Date(program.start())) + " – "
                        + timeFormat.format(new Date(program.end())));
            } else {
                timeView.setText(channel.iptv() ? "IPTV" : context.getString(R.string.sidebar_current_slot));
            }
            info.addView(timeView);

            card.addView(info, new LinearLayout.LayoutParams(-1, -2));

            // tvOS 焦点样式：高不透深曜石下半底色（避免透出新闻字幕），聚焦时亮白细外光环
            Runnable applyStyle = () -> {
                boolean hasFocus = card.isFocused();
                if (hasFocus) {
                    card.setBackground(style.surface(0xf71c2334, 16, 0xf2ffffff, 2f));
                } else {
                    card.setBackground(style.surface(0xee121724, 16, 0x2bffffff, 1f));
                }
            };
            applyStyle.run();

            final Channel currentChannel = channel;
            int cardIndex = i;
            card.setOnClickListener(v -> actions.select(currentChannel));
            card.setOnKeyListener((v, keyCode, event) -> handleCardKey(cardIndex, keyCode, event));
            card.setOnFocusChangeListener((v, hasFocus) -> {
                applyStyle.run();
                if (hasFocus) {
                    selectedId = currentChannel.id();
                    scroll.post(() -> {
                        int targetScroll = card.getLeft() - (scroll.getWidth() - card.getWidth()) / 2;
                        scroll.smoothScrollTo(Math.max(0, targetScroll), 0);
                    });
                }
            });

            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(cardWidth, -2);
            cardParams.rightMargin = style.dp(14);
            cardsContainer.addView(card, cardParams);
        }
    }

    private boolean handleCardKey(int cardIndex, int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_DOWN) {
            groupBar.focusActive();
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
            if (next != null) next.requestFocus(right ? View.FOCUS_RIGHT : View.FOCUS_LEFT);
        }
        return true;
    }

    void restoreFocus(View previousFocus) {
        if (previousFocus != null && previousFocus.isAttachedToWindow() && previousFocus.isShown()
                && previousFocus.requestFocus()) {
            return;
        }
        focusInitial();
    }

    void focusInitial() {
        selectedId = playingId;
        if (focusCard(playingId)) return;
        if (focusEmptyAction()) return;
        groupBar.focusActive();
    }

    private void focusPrimaryContent() {
        if (!focusCard(selectedId != -1 ? selectedId : playingId) && !focusEmptyAction()) {
            groupBar.focusActive();
        }
    }

    private boolean focusEmptyAction() {
        return emptyActionBtn.getVisibility() == View.VISIBLE && emptyActionBtn.requestFocus();
    }

    private boolean focusCard(long channelId) {
        if (channels.isEmpty()) return false;
        int target = 0;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).id() == channelId) { target = i; break; }
        }
        if (target < windowStart || target >= windowStart + CARD_WINDOW) buildCards(target);
        View card = cardsContainer.getChildAt(target - windowStart);
        if (card == null) return false;
        boolean focused = card.requestFocus();
        scroll.post(() -> {
            int offset = card.getLeft() - (scroll.getWidth() - card.getWidth()) / 2;
            scroll.scrollTo(Math.max(0, offset), 0);
        });
        return focused;
    }
}

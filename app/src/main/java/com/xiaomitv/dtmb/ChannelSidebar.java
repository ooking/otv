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
 * 卡片采用“左上台徽 + 右上序号与直播标 + 中部整行频道名”布局，
 * 全面联动主题色、窗口透明度与圆角大小，并过滤脏分组名。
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

    private final HorizontalScrollView scroll;
    private final LinearLayout cardsContainer;

    private final LinearLayout emptyContainer;
    private final TextView emptyText;
    private final OtvLoading channelLoading;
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

        view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackground(style.bottomScrim());
        view.setClipChildren(false);
        view.setClipToPadding(false);
        view.setPadding(style.insetX(), style.dp(42), style.insetX(), style.insetY());

        // 1. 顶部控制行：左侧 App Logo + 贴合内容宽度的分组胶囊 + 弹性留白 + 右侧快捷按钮 + 无框柔和时钟
        LinearLayout controlsRow = new LinearLayout(context);
        controlsRow.setOrientation(LinearLayout.HORIZONTAL);
        controlsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams controlsParams = new LinearLayout.LayoutParams(-1, -2);
        controlsParams.bottomMargin = style.dp(12);
        view.addView(controlsRow, controlsParams);

        ImageView appLogo = new ImageView(context);
        appLogo.setImageResource(R.drawable.otv_logo_small);
        appLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        appLogo.setFocusable(false);
        appLogo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(style.dp(34), style.dp(34));
        logoLp.rightMargin = style.dp(12);
        controlsRow.addView(appLogo, logoLp);

        groupBar = new TvComponents.PillBar(context, style);
        groupBar.setSelectOnFocus(false);
        groupBar.setOnSelect(actions::selectGroup);
        groupBar.setOnMoveOut(null, this::focusPrimaryContent);
        // 宽度包裹自身内容，避免内容少时右边空出一大截边框
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(-2, -2);
        groupLp.rightMargin = style.dp(12);
        controlsRow.addView(groupBar.view, groupLp);

        View barSpacer = new View(context);
        barSpacer.setFocusable(false);
        barSpacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        controlsRow.addView(barSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        browseBtn = style.capsuleButton(context.getString(R.string.ip_browse), R.drawable.ic_browse, actions::browse);
        guideBtn = style.capsuleButton(context.getString(R.string.sidebar_guide), R.drawable.ic_guide, actions::openGuide);
        optionsBtn = style.capsuleButton(context.getString(R.string.sidebar_options), R.drawable.ic_settings, actions::options);
        addCapsule(controlsRow, browseBtn);
        addCapsule(controlsRow, guideBtn);
        addCapsule(controlsRow, optionsBtn);

        // 无边框柔和时钟：与可点击胶囊按钮明确区分，不刺眼
        clockView = style.text(15, 0xa8d4dcee, true);
        clockView.setFontFeatureSettings("tnum");
        clockView.setSingleLine(true);
        clockView.setFocusable(false);
        clockView.setPadding(style.dp(6), 0, style.dp(2), 0);
        refreshClock();
        controlsRow.addView(clockView, new LinearLayout.LayoutParams(-2, -2));

        // 2. 空状态提示与快捷操作按钮
        emptyContainer = new LinearLayout(context);
        emptyContainer.setOrientation(LinearLayout.VERTICAL);
        emptyContainer.setPadding(style.dp(4), style.dp(12), style.dp(4), style.dp(8));
        emptyContainer.setVisibility(View.GONE);

        channelLoading = OtvLoading.inline(context, style, "");
        emptyContainer.addView(channelLoading, new LinearLayout.LayoutParams(-1, -2));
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

        // 3. 下方横向影院频道卡片走马灯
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

        view.addView(youtubeHint(), new LinearLayout.LayoutParams(-1, style.dp(24)));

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
            if (openYouTube(keyCode, event)) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_DOWN) {
                groupBar.focusActive();
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
        });
    }

    private View youtubeHint() {
        LinearLayout link = new LinearLayout(context);
        link.setOrientation(LinearLayout.HORIZONTAL);
        link.setGravity(Gravity.CENTER);
        link.setContentDescription(context.getString(R.string.yt_link));
        link.setOnClickListener(v -> actions.youtube());
        link.setFocusable(false);

        TextView arrow = style.text(16, TvStyle.TEXT, true);
        arrow.setText("↓");
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        link.addView(arrow);

        ImageView logo = new ImageView(context);
        logo.setImageResource(R.drawable.ic_youtube);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(style.dp(28), style.dp(20));
        params.leftMargin = style.dp(8);
        link.addView(logo, params);

        ImageView label = new ImageView(context);
        label.setImageResource(R.drawable.youtube_wordmark);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        link.addView(label, new LinearLayout.LayoutParams(style.dp(64), style.dp(20)));
        return link;
    }

    /** 主题色、窗口透明度或圆角切换时即时刷新样式 */
    void applyTheme() {
        groupBar.refreshTheme();
        style.capsuleSurface(browseBtn);
        style.capsuleSurface(guideBtn);
        style.capsuleSurface(optionsBtn);
        if (view.getVisibility() == View.VISIBLE && !channels.isEmpty()) {
            int center = 0;
            long targetId = selectedId != -1 ? selectedId : playingId;
            for (int i = 0; i < channels.size(); i++) {
                if (channels.get(i).id() == targetId) { center = i; break; }
            }
            buildCards(center);
        }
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
        channelLoading.setVisibility(effectiveEmpty.loading() ? View.VISIBLE : View.GONE);
        emptyText.setVisibility(effectiveEmpty.loading() ? View.GONE : View.VISIBLE);
        if (effectiveEmpty.loading()) channelLoading.setMessage(effectiveEmpty.message());
        else emptyText.setText(effectiveEmpty.message());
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

        int cardWidth = style.dp(220);
        int topRadius = style.dp(Math.max(4, style.cardRadius() - 1));

        for (int i = windowStart; i < Math.min(channels.size(), windowStart + CARD_WINDOW); i++) {
            Channel channel = channels.get(i);
            Program program = nowPlaying.apply(channel);
            boolean isCurrentPlaying = (playingId == channel.id());
            boolean isFav = favorites.contains(Long.toString(channel.id()));
            int[] palette = CARD_GRADIENTS[Math.abs((int) (channel.id() % CARD_GRADIENTS.length))];

            LinearLayout card = new LinearLayout(context);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setClickable(true);
            card.setClipToOutline(true);
            style.attachTvOsFocus(card, 1.07f, style.dp(12));

            // 上半部：渐变海报区（左上角放台徽，右上角放序号与直播标，底部整行给频道名）
            LinearLayout poster = new LinearLayout(context);
            poster.setOrientation(LinearLayout.VERTICAL);
            poster.setPadding(style.dp(12), style.dp(10), style.dp(12), style.dp(10));
            GradientDrawable posterBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, palette);
            posterBg.setCornerRadii(new float[]{
                    topRadius, topRadius, topRadius, topRadius, 0, 0, 0, 0
            });
            poster.setBackground(posterBg);

            LinearLayout topRow = new LinearLayout(context);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            // 左上角：台徽（无台徽时优雅降级显示来源小标签，绝不空洞）
            android.graphics.Bitmap image = channel.logo().startsWith("local:") ? null : previews.get(channel);
            if (image != null || !channel.logo().isEmpty()) {
                ImageView thumbnail = new ImageView(context);
                thumbnail.setScaleType(ImageView.ScaleType.FIT_START);
                if (image != null) thumbnail.setImageBitmap(image);
                else previews.loadLogo(channel, thumbnail);
                thumbnail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                topRow.addView(thumbnail, new LinearLayout.LayoutParams(style.dp(54), style.dp(24)));
            } else {
                TextView srcTag = style.text(10, 0xd8ffffff, true);
                srcTag.setText(channel.sourceLabel());
                srcTag.setPadding(style.dp(6), style.dp(2), style.dp(6), style.dp(2));
                srcTag.setBackground(style.surface(0x40000000, 6, Color.TRANSPARENT));
                topRow.addView(srcTag);
            }

            View topSpacer = new View(context);
            topRow.addView(topSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

            // 右上角：直播绿标 + 独立暖金收藏星标 + 纯数字序号胶囊（彼此独立，避免“★ 11”歧义）
            if (isCurrentPlaying) {
                TextView liveBadge = TvComponents.liveBadge(context, style, "LIVE", false);
                LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(-2, -2);
                liveLp.rightMargin = style.dp(6);
                topRow.addView(liveBadge, liveLp);
            }

            if (isFav) {
                ImageView favStar = new ImageView(context);
                favStar.setImageResource(R.drawable.ic_favorite_filled);
                favStar.setImageTintList(android.content.res.ColorStateList.valueOf(TvStyle.GOLD_GUIDE));
                favStar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(style.dp(15), style.dp(15));
                favLp.rightMargin = style.dp(6);
                topRow.addView(favStar, favLp);
            }

            String numStr = channel.number().isEmpty() ? String.valueOf(channel.id()) : channel.number();
            TextView numBadge = style.text(11, 0xf2ffffff, true);
            numBadge.setFontFeatureSettings("tnum");
            numBadge.setText(numStr);
            numBadge.setPadding(style.dp(7), style.dp(2), style.dp(7), style.dp(2));
            numBadge.setBackground(style.surface(0x5a000000, 7, Color.TRANSPARENT));
            topRow.addView(numBadge);
            poster.addView(topRow);

            // 上半部底行：左侧频道名称 + 右侧柔和节目起止时间（把下半部空间完整让给节目名）
            LinearLayout nameRow = new LinearLayout(context);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams nameRowLp = new LinearLayout.LayoutParams(-1, -2);
            nameRowLp.topMargin = style.dp(14);

            TextView nameView = style.text(15, TvStyle.TEXT, true);
            nameView.setText(channel.name());
            style.trim(nameView, 1);
            nameRow.addView(nameView, new LinearLayout.LayoutParams(0, -2, 1f));

            if (program != null) {
                TextView timeView = style.text(10, 0xc8eef2ff, false);
                timeView.setFontFeatureSettings("tnum");
                timeView.setSingleLine(true);
                timeView.setText(timeFormat.format(new Date(program.start())) + "–"
                        + timeFormat.format(new Date(program.end())));
                LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(-2, -2);
                timeLp.leftMargin = style.dp(6);
                nameRow.addView(timeView, timeLp);
            }
            poster.addView(nameRow, nameRowLp);

            card.addView(poster, new LinearLayout.LayoutParams(-1, style.dp(76)));

            // 下半部：极细进度条 + 2 行完整节目名称空间（不再被时间挤占）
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

            String cleanGroup = TvTheme.cleanGroup(channel.group());
            TextView progView = style.text(13, 0xf2ffffff, true);
            style.trim(progView, 2);
            progView.setLines(2);
            progView.setLineSpacing(style.dp(2), 1f);
            if (program != null) {
                progView.setText(program.title());
            } else if (!cleanGroup.isEmpty()) {
                progView.setText(cleanGroup);
            } else {
                progView.setText(isCurrentPlaying ? R.string.sidebar_on_air : R.string.sidebar_no_program);
            }
            info.addView(progView);

            card.addView(info, new LinearLayout.LayoutParams(-1, -2));

            // 边框绘制在 Foreground 顶层，确保聚焦时卡片上下四周 360° 完整高亮纯白边框
            int rad = style.cardRadius();
            Runnable applyStyle = () -> {
                boolean focused = card.isFocused();
                TvTheme t = style.theme();
                int bg = focused
                        ? t.withAlpha(t.palette.rowHighlight, Math.min(255, t.opacity.alpha + 14))
                        : t.withPanelAlpha(t.palette.panelBottom);
                card.setBackground(style.surface(bg, rad, Color.TRANSPARENT));
                card.setForeground(style.surface(Color.TRANSPARENT, rad,
                        focused ? 0xf5ffffff : 0x2bffffff, focused ? 2.5f : 1f));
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

    private boolean openYouTube(int code, KeyEvent event) {
        if (code != KeyEvent.KEYCODE_DPAD_DOWN) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) actions.youtube();
        return true;
    }

    private boolean handleCardKey(int cardIndex, int keyCode, KeyEvent event) {
        if (openYouTube(keyCode, event)) return true;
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
        if (!focusCard(selectedId)) focusInitial();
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

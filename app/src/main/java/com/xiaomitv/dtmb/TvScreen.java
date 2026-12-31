package com.xiaomitv.dtmb;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvInputManager;
import android.media.tv.TvView;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.xiaomitv.dtmb.TvListings.Channel;
import com.xiaomitv.dtmb.TvListings.Program;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * 电视端顶层画面管理器（tvOS 影院玻璃风）：
 * 协调直播画面、无边界切台 HUD、底部选台 Shelf、全屏毛玻璃节目表与右侧悬浮控制中心。
 */
final class TvScreen {
    interface Actions {
        void select(Channel channel);
        void renderChannels();
        void filter();
        void browse();
        void youtube();
        String groupLabel();
        List<TvComponents.PillBar.Item> groupItems();
        String activeGroupKey();
        void selectGroup(String key);
        void openGuide();
        void options();
        void openHelp();
        void importXmlTv();
        void programDetails(Channel channel, Program program);
    }

    record EmptyState(String message, String actionLabel, int iconRes, Runnable action, boolean loading) {
        EmptyState(String message, String actionLabel, int iconRes, Runnable action) {
            this(message, actionLabel, iconRes, action, false);
        }

        static EmptyState loading(String message) {
            return new EmptyState(message, "", 0, null, true);
        }

        static EmptyState messageOnly(String message) {
            return new EmptyState(message, "", 0, null);
        }

        boolean hasAction() {
            return action != null && !actionLabel.isEmpty();
        }
    }

    record Option(String label, int iconRes, String summary, boolean dividerBefore, int accentColor, Runnable action) {
        Option(String label, int iconRes, Runnable action) {
            this(label, iconRes, "", false, 0, action);
        }

        Option(String label, int iconRes, String summary, Runnable action) {
            this(label, iconRes, summary, false, 0, action);
        }

        Option(String label, int iconRes, String summary, boolean dividerBefore, Runnable action) {
            this(label, iconRes, summary, dividerBefore, 0, action);
        }
    }

    private enum Layer { CHANNELS, GUIDE, OPTIONS }

    final TvView video;
    final FrameLayout tubePlayer, tubeOverlay;
    private androidx.media3.ui.PlayerView stream;
    private final Actions actions;
    private final ChannelPreviews previews;
    private final ProgramReminders reminders;
    private final OtvLoading startup;
    private OtvLoading playbackLoading;
    private boolean starting;
    private boolean channelsDirty = true;
    final PlaybackClock clock;

    private final Activity activity;
    final TvStyle style;
    private final FrameLayout root;
    private ChannelSidebar sidebar;
    private GuideGrid guide;
    private FrameLayout optionsBackdrop;
    private LinearLayout options;
    private LinearLayout quickTilesGrid;
    private ListView optionsList;
    private final OptionsAdapter optionRows = new OptionsAdapter();
    private final View transition;
    private final ProgramOverlay banner;
    private final TextView status;
    private final TextView digitOverlay;
    private final Deque<Layer> history = new ArrayDeque<>();
    private List<Option> allOptionItems = Collections.emptyList();
    private List<Option> listOptionItems = Collections.emptyList();
    private boolean showingMoreOptions;
    private View sidebarFocus;
    private int optionSelection;
    private int parentSelection;
    private TextView optTitle, optSub, optClock, optFoot;
    private SimpleDateFormat clockFormat;
    private final Handler handler;
    private static final long BACK_CONFIRM_MS = 3000L;
    private int pendingBackMessage;
    private long backDeadline;
    private final Runnable hideTip = this::fadeOutTip;

    private void fadeOutTip() {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            cancelBackConfirmation();
            return;
        }
        status.animate().alpha(0f).setDuration(200)
                .withEndAction(this::cancelBackConfirmation).start();
    }

    TvScreen(Activity activity, Handler handler, Actions actions, ChannelPreviews previews,
             SharedPreferences preferences, ProgramReminders reminders) {
        this.activity = activity;
        this.handler = handler;
        style = new TvStyle(activity);
        this.actions = actions;
        this.previews = previews;
        this.reminders = reminders;
        root = new FrameLayout(activity);
        root.setBackgroundColor(Color.BLACK);
        root.setFocusableInTouchMode(true);
        root.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        TvView tvView = null;
        if (activity.getSystemService(TvInputManager.class) != null) {
            try {
                tvView = new TvView(activity);
                tvView.setFocusable(false);
                root.addView(tvView, new FrameLayout.LayoutParams(-1, -1));
            } catch (RuntimeException | LinkageError unavailable) {
                Log.w("TvScreen", "TvView unavailable on this device, falling back to IPTV-only mode", unavailable);
                tvView = null;
            }
        }
        video = tvView;

        tubePlayer = new FrameLayout(activity);
        tubePlayer.setBackgroundColor(Color.BLACK);
        tubePlayer.setVisibility(View.GONE);
        root.addView(tubePlayer, new FrameLayout.LayoutParams(-1, -1));

        transition = new View(activity);
        transition.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        transition.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff182032, TvStyle.BG_DARK}));
        transition.setVisibility(View.GONE);
        root.addView(transition, new FrameLayout.LayoutParams(-1, -1));

        startup = OtvLoading.centered(activity, style, 80, activity.getString(R.string.empty_loading_channels));
        startup.setBackgroundResource(R.drawable.startup_gradient);
        // Keep the logo aligned with the system preview while the caption is below it.
        startup.setPadding(style.dp(48), style.dp(30), style.dp(48), 0);
        root.addView(startup, new FrameLayout.LayoutParams(-1, -1));

        clock = new PlaybackClock(activity, preferences, root, style);
        banner = new ProgramOverlay(activity, handler, style, reminders);
        // 顶部无边界渐变 HUD 直接贴顶全宽铺展
        root.addView(banner, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        status = TvComponents.glassChip(activity, style, "");
        status.setTextSize(15);
        status.setPadding(style.dp(18), style.dp(10), style.dp(18), style.dp(10));
        root.addView(status, inset(new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL)));
        status.setVisibility(View.GONE);

        // 数字键直选频道时的 tvOS 毛玻璃浮显徽章
        digitOverlay = style.text(32, TvStyle.TEXT, true);
        digitOverlay.setFontFeatureSettings("tnum");
        digitOverlay.setPadding(style.dp(24), style.dp(10), style.dp(24), style.dp(10));
        digitOverlay.setGravity(Gravity.CENTER);
        digitOverlay.setBackground(style.glassSurface());
        FrameLayout.LayoutParams digitLp = inset(new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
        digitLp.topMargin += style.dp(44);
        root.addView(digitOverlay, digitLp);
        digitOverlay.setVisibility(View.GONE);

        tubeOverlay = new FrameLayout(activity);
        root.addView(tubeOverlay, new FrameLayout.LayoutParams(-1, -1));
        activity.setContentView(root);
        // The system preview uses the same artwork. Only the in-app layer should remain behind video.
        activity.getWindow().setBackgroundDrawableResource(android.R.color.black);
        root.requestFocus();
    }

    androidx.media3.ui.PlayerView stream() {
        if (stream != null) return stream;
        stream = new androidx.media3.ui.PlayerView(activity);
        stream.setUseController(false);
        stream.setFocusable(false);
        stream.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        stream.setVisibility(View.GONE);
        root.addView(stream, root.indexOfChild(tubePlayer), new FrameLayout.LayoutParams(-1, -1));

        return stream;
    }

    void beginStartup() {
        startup.animate().cancel();
        hidePlaybackLoading();
        status("");
        starting = true;
        startup.setMessage(activity.getString(R.string.empty_loading_channels));
        startup.setAlpha(1f);
        startup.setVisibility(View.VISIBLE);
    }

    boolean starting() { return starting; }

    void startupChannel(Channel channel) {
        if (starting) startup.setMessage(channel.label());
    }

    void endStartup(boolean fade) {
        if (!starting && fade) return;
        starting = false;
        startup.animate().cancel();
        if (fade && ValueAnimator.areAnimatorsEnabled()) {
            startup.animate().alpha(0f).setDuration(160)
                    .withEndAction(() -> startup.setVisibility(View.GONE)).start();
        } else {
            startup.setVisibility(View.GONE);
        }
    }

    private void ensureSidebar() {
        if (sidebar != null) return;
        sidebar = new ChannelSidebar(activity, style, actions, previews);
        root.addView(sidebar.view, root.indexOfChild(tubeOverlay), new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        sidebar.view.setVisibility(View.GONE);
    }

    private void ensureGuide() {
        if (guide != null) return;
        guide = new GuideGrid(activity, style, actions, reminders);
        root.addView(guide, root.indexOfChild(tubeOverlay), new FrameLayout.LayoutParams(-1, -1));
        guide.setVisibility(View.GONE);
    }

    private void ensureOptions() {
        if (optionsBackdrop != null) return;
        clockFormat = new SimpleDateFormat("HH:mm", AppLanguage.activeLocale(activity));
        // 右侧 tvOS 悬浮控制中心（高不透深曜石卡片，严格裁剪防止列表滚动穿模）
        optionsBackdrop = new FrameLayout(activity);
        optionsBackdrop.setBackgroundColor(0x55000000);

        options = new LinearLayout(activity);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setBackground(style.glassSurface());
        options.setClipChildren(true);
        options.setClipToPadding(true);
        options.setPadding(style.dp(20), style.dp(20), style.dp(20), style.dp(16));

        // 顶部标题行：左侧标题与副标题，右侧等宽时钟
        LinearLayout optHeader = new LinearLayout(activity);
        optHeader.setOrientation(LinearLayout.HORIZONTAL);
        optHeader.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout optHeadLeft = new LinearLayout(activity);
        optHeadLeft.setOrientation(LinearLayout.VERTICAL);
        optTitle = style.text(20, TvStyle.TEXT, true);
        optTitle.setText(R.string.options_title);
        optHeadLeft.addView(optTitle);

        optSub = style.text(12, TvStyle.MUTED, false);
        optSub.setText(R.string.options_subtitle);
        optSub.setPadding(0, style.dp(3), 0, 0);
        optHeadLeft.addView(optSub);
        optHeader.addView(optHeadLeft, new LinearLayout.LayoutParams(0, -2, 1f));

        optClock = style.text(15, 0xe6ffffff, true);
        optClock.setFontFeatureSettings("tnum");
        optHeader.addView(optClock);
        options.addView(optHeader);

        // 高频 2×2 快捷磁贴区（留足四周内边距，防止 1.03x 焦点缩放被左右裁切）
        quickTilesGrid = new LinearLayout(activity);
        quickTilesGrid.setOrientation(LinearLayout.VERTICAL);
        quickTilesGrid.setClipChildren(false);
        quickTilesGrid.setClipToPadding(false);
        quickTilesGrid.setPadding(style.dp(6), style.dp(4), style.dp(6), style.dp(4));
        LinearLayout.LayoutParams tilesLp = new LinearLayout.LayoutParams(-1, -2);
        tilesLp.topMargin = style.dp(12);
        tilesLp.bottomMargin = style.dp(8);
        options.addView(quickTilesGrid, tilesLp);

        View optDivider = new View(activity);
        optDivider.setBackgroundColor(0x22ffffff);
        options.addView(optDivider, new LinearLayout.LayoutParams(-1, style.dp(1)));

        optionsList = style.list();
        // 必须开启裁剪，避免滚动列表项溢出覆盖上方磁贴或底部提示
        optionsList.setClipChildren(true);
        optionsList.setClipToPadding(true);
        optionsList.setVerticalFadingEdgeEnabled(true);
        optionsList.setFadingEdgeLength(style.dp(14));
        optionsList.setPadding(style.dp(6), style.dp(8), style.dp(6), style.dp(8));
        optionsList.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        optionsList.setDividerHeight(style.dp(7));
        optionsList.setAdapter(optionRows);
        optionsList.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < listOptionItems.size()) {
                listOptionItems.get(position).action().run();
            }
        });
        optionsList.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_DOWN
                    && optionsList.getSelectedItemPosition() == 0 && quickTilesGrid.getVisibility() == View.VISIBLE) {
                focusLastQuickTile();
                return true;
            }
            return false;
        });
        options.addView(optionsList, new LinearLayout.LayoutParams(-1, 0, 1));

        View footDivider = new View(activity);
        footDivider.setBackgroundColor(0x1affffff);
        options.addView(footDivider, new LinearLayout.LayoutParams(-1, style.dp(1)));

        optFoot = style.text(11, 0x99d0d8ea, false);
        optFoot.setGravity(Gravity.CENTER);
        style.trim(optFoot, 1);
        optFoot.setPadding(0, style.dp(10), 0, 0);
        options.addView(optFoot);

        optionsBackdrop.addView(options, inset(new FrameLayout.LayoutParams(panelWidth(0.35f, 380), -1, Gravity.END)));
        root.addView(optionsBackdrop, root.indexOfChild(tubeOverlay), new FrameLayout.LayoutParams(-1, -1));
        optionsBackdrop.setVisibility(View.GONE);
    }

    // Rebind before restoring focus, including when returning from another panel.
    private void refreshSidebar() {
        if (channelsDirty) actions.renderChannels();
    }

    void invalidateChannels() {
        channelsDirty = true;
        if (history.peek() == Layer.CHANNELS) refreshSidebar();
    }

    boolean panelOpen() {
        return !history.isEmpty();
    }

    boolean guideOpen() {
        return history.contains(Layer.GUIDE);
    }

    boolean optionsOpen() {
        return history.peek() == Layer.OPTIONS;
    }

    boolean handleGuideKey(KeyEvent event) {
        return history.peek() == Layer.GUIDE && guide.handleKey(event);
    }

    void returnToChannels() {
        if (push(Layer.CHANNELS)) {
            sidebar.startClock();
            sidebar.restoreFocus(sidebarFocus);
        }
    }

    void saveChannelFocus() { sidebarFocus = sidebar == null ? null : sidebar.view.findFocus(); }

    void showChannels() {
        if (push(Layer.CHANNELS)) {
            sidebar.startClock();
            sidebar.focusInitial();
            if (ValueAnimator.areAnimatorsEnabled()) {
                sidebar.view.setTranslationY(style.dp(24));
                sidebar.view.setAlpha(0f);
                sidebar.view.animate().translationY(0f).alpha(1f).setDuration(200)
                        .withEndAction(() -> root.requestTransparentRegion(sidebar.view))
                        .start();
            }
        }
    }

    void showGuide(List<Channel> channels, long playingId, boolean onlyFavorites,
                   Function<Channel, List<Program>> schedules) {
        if (push(Layer.GUIDE)) guide.show(channels, playingId, onlyFavorites, schedules);
    }

    void updateGuide(List<Channel> channels, long playingId, boolean onlyFavorites,
                     Function<Channel, List<Program>> schedules) {
        if (guideOpen()) guide.update(channels, playingId, onlyFavorites, schedules);
    }

    void chooseGuideDay() {
        if (optionsOpen()) back();
        if (history.peek() == Layer.GUIDE) guide.chooseDay();
    }

    void closeGuide() {
        if (history.peek() == Layer.GUIDE) back();
        else history.remove(Layer.GUIDE);
    }

    void showOptions(List<Option> items) {
        showOptions(items, 0, activity.getString(R.string.options_phone_footer));
    }

    void showOptions(List<Option> items, int focusIndex, String footer) {
        ensureOptions();
        showingMoreOptions = false;
        optionsHeading(false);
        optFoot.setText(footer);
        boolean opened = push(Layer.OPTIONS);
        updateOptions(items);
        if (opened) {
            int index = focusIndex >= 0 && focusIndex < items.size() ? focusIndex : 0;
            int tiles = items.size() - listOptionItems.size();
            optionSelection = Math.max(0, index - tiles);
            if (index < tiles) {
                ViewGroup row = (ViewGroup) quickTilesGrid.getChildAt(index / 2);
                row.getChildAt(index % 2).requestFocus();
            } else {
                focusOptions(false);
            }
            if (ValueAnimator.areAnimatorsEnabled()) {
                options.animate().cancel();
                options.setTranslationX(style.dp(32));
                options.setAlpha(0f);
                options.animate().translationX(0f).alpha(1f).setDuration(200).start();
            }
        }
    }

    private void optionsHeading(boolean more) {
        optTitle.setText(more ? R.string.option_more : R.string.options_title);
        optSub.setVisibility(more ? View.GONE : View.VISIBLE);
        optClock.setText(clockFormat.format(new Date()));
    }

    void replaceOptions(List<Option> items, boolean more) {
        showingMoreOptions = more;
        if (more) parentSelection = Math.max(0, optionsList.getSelectedItemPosition());
        optionsHeading(more);
        updateOptions(items);
        optionSelection = more ? 0 : parentSelection;
        focusOptions(!more);
    }

    void updateOptions(List<Option> items) {
        allOptionItems = items;
        optClock.setText(clockFormat.format(new Date()));
        boolean useTiles = !showingMoreOptions && items.size() >= 4;
        if (useTiles) {
            buildQuickTiles(items.subList(0, 4));
            quickTilesGrid.setVisibility(View.VISIBLE);
            listOptionItems = items.subList(4, items.size());
        } else {
            quickTilesGrid.removeAllViews();
            quickTilesGrid.setVisibility(View.GONE);
            listOptionItems = items;
        }
        int selected = optionsList.getSelectedItemPosition();
        optionRows.notifyDataSetChanged();
        if (optionsOpen() && selected >= 0 && selected >= listOptionItems.size() && !listOptionItems.isEmpty()) {
            optionsList.setSelection(listOptionItems.size() - 1);
        }
    }

    private void buildQuickTiles(List<Option> tiles) {
        quickTilesGrid.removeAllViews();
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            for (int c = 0; c < 2; c++) {
                int idx = r * 2 + c;
                if (idx >= tiles.size()) break;
                Option opt = tiles.get(idx);
                LinearLayout tile = new LinearLayout(activity);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setFocusable(true);
                tile.setFocusableInTouchMode(true);
                tile.setClickable(true);
                tile.setMinimumHeight(style.dp(76));
                tile.setPadding(style.dp(13), style.dp(11), style.dp(13), style.dp(11));
                boolean accented = opt.accentColor() != 0;
                if (accented) style.activeTileSurface(tile, opt.accentColor());
                else style.focusSurface(tile);

                ImageView icon = new ImageView(activity);
                icon.setImageResource(opt.iconRes());
                icon.setImageTintList(accented
                        ? style.highlightText(opt.accentColor(), 0xffb45309)
                        : style.focusText(TvStyle.TEXT));
                icon.setDuplicateParentStateEnabled(true);
                tile.addView(icon, new LinearLayout.LayoutParams(style.dp(18), style.dp(18)));

                TextView label = style.text(13, accented ? opt.accentColor() : TvStyle.TEXT, true);
                label.setText(opt.label());
                label.setTextColor(accented
                        ? style.highlightText(opt.accentColor(), TvStyle.FOCUS_TEXT)
                        : style.focusText(TvStyle.TEXT));
                label.setDuplicateParentStateEnabled(true);
                label.setPadding(0, style.dp(6), 0, 0);
                style.trim(label, 1);
                tile.addView(label);

                TextView sub = style.text(11, TvStyle.MUTED, false);
                sub.setText(opt.summary().isEmpty() ? " " : opt.summary());
                sub.setTextColor(style.focusText(TvStyle.MUTED));
                sub.setDuplicateParentStateEnabled(true);
                sub.setPadding(0, style.dp(2), 0, 0);
                style.trim(sub, 1);
                tile.addView(sub);

                tile.setOnClickListener(v -> opt.action().run());
                final int rowIdx = r;
                tile.setOnKeyListener((v, keyCode, event) -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                            && rowIdx == 1 && !listOptionItems.isEmpty()) {
                        optionsList.requestFocus();
                        optionsList.setSelection(0);
                        return true;
                    }
                    return false;
                });

                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (c == 1) lp.leftMargin = style.dp(8);
                row.addView(tile, lp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (r == 1) rowLp.topMargin = style.dp(8);
            quickTilesGrid.addView(row, rowLp);
        }
    }

    private void focusLastQuickTile() {
        if (quickTilesGrid.getChildCount() > 0) {
            ViewGroup lastRow = (ViewGroup) quickTilesGrid.getChildAt(quickTilesGrid.getChildCount() - 1);
            if (lastRow.getChildCount() > 0) lastRow.getChildAt(0).requestFocus();
        }
    }

    void channels(List<Channel> channels, Set<String> favorites, long playingId,
                  boolean onlyFavorites, EmptyState emptyState, Function<Channel, Program> nowPlaying) {
        channelsDirty = false;
        sidebar.update(channels, favorites, playingId, onlyFavorites, emptyState, nowPlaying);
    }

    boolean back() {
        if (history.isEmpty()) {
            if (!hasProgramOverlay()) return false;
            cancelBackConfirmation();
            clearBanner();
            return true;
        }
        hide(history.pop());
        restoreTop();
        return true;
    }

    void hidePanels() {
        if (history.isEmpty()) return;
        hide(history.peek());
        history.clear();
        root.requestFocus();
    }

    void showProgram(Channel channel, Program now, Program next, String badges,
                     boolean temporary, boolean switching) {
        if (!panelOpen()) banner.show(channel, now, next, badges, temporary, switching);
    }

    void updateBanner(Channel channel, Program now, Program next, String badges) {
        if (hasProgramOverlay()) banner.update(channel, now, next, badges);
    }

    boolean hasProgramOverlay() {
        return banner.getVisibility() == View.VISIBLE;
    }

    void openProgramDescription() {
        banner.openDetails();
    }

    void clearBanner() {
        banner.close();
    }

    void showPlaybackLoading(String message) {
        if (pendingBackMessage == 0) status("");
        if (starting) {
            startup.setMessage(message);
            return;
        }
        if (playbackLoading == null) {
            playbackLoading = OtvLoading.player(activity, style);
            root.addView(playbackLoading, root.indexOfChild(startup),
                    new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        }
        playbackLoading.setMessage(message);
        playbackLoading.setVisibility(View.VISIBLE);
    }

    void playbackStatus(String message) {
        hidePlaybackLoading();
        // A background rebuffer may finish while the user is confirming Back.
        if (pendingBackMessage == 0 || !message.isEmpty()) status(message);
    }

    void hidePlaybackLoading() {
        if (playbackLoading != null) playbackLoading.setVisibility(View.GONE);
    }

    void beginTransition() {
        transition.animate().cancel();
        transition.setAlpha(1f);
        transition.setVisibility(View.VISIBLE);
    }

    void revealVideo() {
        if (transition.getVisibility() != View.VISIBLE) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            clearTransition();
            return;
        }
        transition.animate().alpha(0f).setDuration(220)
                .withEndAction(() -> transition.setVisibility(View.GONE)).start();
    }

    void clearTransition() {
        transition.animate().cancel();
        transition.setVisibility(View.GONE);
    }

    void programDetails(Channel channel, Program program) {
        banner.showDetails(channel, program);
    }

    void status(String message) {
        handler.removeCallbacks(hideTip);
        status.animate().cancel();
        pendingBackMessage = 0;
        status.setTranslationZ(0f);
        status.setAlpha(1f);
        status.setText(message);
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    void cancelBackConfirmation() {
        if (pendingBackMessage != 0) status("");
    }

    /** 只有连续确认同一操作才生效。 */
    boolean confirmBack(int messageRes) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (pendingBackMessage == messageRes && now <= backDeadline) {
            cancelBackConfirmation();
            return true;
        }
        status(activity.getString(messageRes));
        pendingBackMessage = messageRes;
        backDeadline = now + BACK_CONFIRM_MS;
        // 仅在退出确认期间抬高提示。
        status.setTranslationZ(style.dp(1));
        if (ValueAnimator.areAnimatorsEnabled()) {
            status.setAlpha(0f);
            status.animate().alpha(1f).setDuration(160).start();
        }
        handler.postDelayed(hideTip, BACK_CONFIRM_MS);
        return false;
    }

    void setBroadcastVisible(boolean visible) {
        if (video != null) video.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    void showChannelDigits(String digits) {
        if (digits == null || digits.isEmpty()) {
            digitOverlay.setVisibility(View.GONE);
        } else {
            digitOverlay.setText(digits);
            digitOverlay.setVisibility(View.VISIBLE);
        }
    }

    void clearChannelDigits() {
        digitOverlay.setVisibility(View.GONE);
    }

    /** 主题色、窗口透明度或圆角变更后，实时刷新全界面材质 */
    void applyTheme() {
        style.reloadTheme();
        if (options != null) options.setBackground(style.glassSurface());
        status.setBackground(style.chipSurface());
        if (playbackLoading != null) playbackLoading.setBackground(style.glassSurface());
        digitOverlay.setBackground(style.glassSurface());
        banner.applyTheme();
        if (sidebar != null) {
            sidebar.applyTheme();
            if (history.peek() != Layer.CHANNELS) channelsDirty = true;
        }
        if (guide != null) guide.applyTheme();
        if (!allOptionItems.isEmpty()) {
            updateOptions(allOptionItems);
            // 强制重建 ListView 可见行以立即刷新圆角大小
            optionsList.setAdapter(optionRows);
        }
    }

    void finish() {
        cancelBackConfirmation();
        clearBanner();
        clearTransition();
        hidePlaybackLoading();
        endStartup(false);
        if (sidebar != null) {
            sidebar.stopClock();
            sidebar.view.animate().cancel();
        }
        if (options != null) options.animate().cancel();
    }

    private boolean push(Layer layer) {
        Layer previous = history.peek();
        if (layer == previous) return false;
        cancelBackConfirmation();
        clearBanner();
        if (previous == Layer.CHANNELS) {
            sidebarFocus = sidebar.view.findFocus();
        } else if (previous == Layer.OPTIONS) {
            optionSelection = optionsList.getSelectedItemPosition();
        }
        if (previous != null) hide(previous);
        if (history.contains(layer)) {
            while (history.peek() != layer) history.pop();
            restoreTop();
            return false;
        }
        if (layer == Layer.CHANNELS) ensureSidebar();
        if (layer == Layer.GUIDE) ensureGuide();
        history.push(layer);
        if (layer == Layer.CHANNELS) refreshSidebar();
        viewFor(layer).setVisibility(View.VISIBLE);
        return true;
    }

    private void restoreTop() {
        Layer top = history.peek();
        if (top == null) {
            root.requestFocus();
            return;
        }
        if (top == Layer.CHANNELS) refreshSidebar();
        viewFor(top).setVisibility(View.VISIBLE);
        switch (top) {
            case CHANNELS -> {
                sidebar.startClock();
                sidebar.restoreFocus(sidebarFocus);
            }
            case GUIDE -> guide.restoreFocus();
            case OPTIONS -> focusOptions(false);
        }
    }

    private View viewFor(Layer layer) {
        return switch (layer) {
            case CHANNELS -> sidebar.view;
            case GUIDE -> guide;
            case OPTIONS -> optionsBackdrop;
        };
    }

    private void hide(Layer layer) {
        View view = viewFor(layer);
        if (layer == Layer.CHANNELS) {
            sidebar.stopClock();
            view.animate().cancel();
            view.setAlpha(1f);
            view.setTranslationY(0f);
        } else if (layer == Layer.OPTIONS) {
            options.animate().cancel();
            options.setAlpha(1f);
            options.setTranslationX(0f);
        }
        view.setVisibility(View.GONE);
    }

    private void focusOptions(boolean preferTiles) {
        if (preferTiles && quickTilesGrid.getVisibility() == View.VISIBLE && quickTilesGrid.getChildCount() > 0) {
            ViewGroup firstRow = (ViewGroup) quickTilesGrid.getChildAt(0);
            if (firstRow.getChildCount() > 0 && firstRow.getChildAt(0).requestFocus()) return;
        }
        if (!listOptionItems.isEmpty()) {
            optionsList.requestFocus();
            optionsList.setSelection(Math.max(0, Math.min(optionSelection, listOptionItems.size() - 1)));
        }
    }

    private int panelWidth(float fraction, int maxWidthDp) {
        int width = activity.getResources().getConfiguration().screenWidthDp;
        return style.dp(Math.min(maxWidthDp, Math.max(280, width * fraction)));
    }

    private FrameLayout.LayoutParams inset(FrameLayout.LayoutParams params) {
        params.setMargins(style.insetX(), style.insetY(), style.insetX(), style.insetY());
        return params;
    }

    private final class OptionsAdapter extends BaseAdapter {
        @Override public int getCount() { return listOptionItems.size(); }
        @Override public Option getItem(int position) { return listOptionItems.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            OptionRow row = recycled instanceof OptionRow existing ? existing : new OptionRow();
            row.bind(getItem(position), position);
            return row;
        }
    }

    private final class OptionRow extends LinearLayout {
        private final View divider;
        private final ImageView icon;
        private final TextView title;
        private final TextView summary;

        OptionRow() {
            super(activity);
            setOrientation(VERTICAL);
            setLayoutParams(new AbsListView.LayoutParams(-1, -2));

            divider = new View(activity);
            divider.setBackgroundColor(0x22ffffff);
            LayoutParams dividerParams = new LayoutParams(-1, style.dp(1));
            dividerParams.setMargins(style.dp(4), style.dp(4), style.dp(4), style.dp(10));
            addView(divider, dividerParams);

            LinearLayout tile = new LinearLayout(activity);
            tile.setOrientation(HORIZONTAL);
            tile.setGravity(Gravity.CENTER_VERTICAL);
            tile.setMinimumHeight(style.dp(46));
            tile.setPadding(style.dp(14), style.dp(8), style.dp(14), style.dp(8));
            tile.setDuplicateParentStateEnabled(true);
            style.listRowSurface(tile);
            addView(tile, new LayoutParams(-1, -2));

            icon = new ImageView(activity);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            icon.setDuplicateParentStateEnabled(true);
            icon.setImageTintList(style.focusText(TvStyle.MUTED));
            LayoutParams iconParams = new LayoutParams(style.dp(18), style.dp(18));
            iconParams.setMarginEnd(style.dp(11));
            tile.addView(icon, iconParams);

            title = optionText(14, TvStyle.TEXT, true);
            tile.addView(title, new LayoutParams(0, -2, 1f));

            summary = optionText(12, TvStyle.MUTED, false);
            summary.setPadding(style.dp(8), 0, style.dp(4), 0);
            tile.addView(summary);

            TextView arrow = optionText(16, TvStyle.MUTED, false);
            arrow.setText("›");
            tile.addView(arrow);
        }

        private TextView optionText(int size, int color, boolean medium) {
            TextView text = style.text(size, color, medium);
            text.setTextColor(style.focusText(color));
            text.setDuplicateParentStateEnabled(true);
            style.trim(text, 1);
            return text;
        }

        void bind(Option option, int position) {
            // 列表第一项上方已有固定分隔线，不再重复绘制第二根横线
            divider.setVisibility(position > 0 && option.dividerBefore() ? VISIBLE : GONE);
            icon.setImageResource(option.iconRes());
            title.setText(option.label());
            summary.setText(option.summary());
            summary.setVisibility(option.summary().isEmpty() ? GONE : VISIBLE);
        }
    }
}

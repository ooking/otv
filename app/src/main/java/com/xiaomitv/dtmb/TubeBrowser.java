package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.xiaomitv.dtmb.TubeBrowseFocus.Position;
import com.xiaomitv.dtmb.TubeCatalog.Feed;
import com.xiaomitv.dtmb.TubeLibrary.Shelf;
import com.xiaomitv.dtmb.TubeLibrary.Video;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;

/**
 * YouTube 浏览界面（全屏采用仿 SmartTube 覆盖式可伸缩左侧导航 + 媒体库合集视图，
 * 切换分类仅刷新右侧内容区，侧栏零重建零闪烁）。
 */
final class TubeBrowser {
    interface Actions {
        void play(Video video);
        void fromRow(List<Video> row, int index);
        void more(Video video);
        void account();
        TubeSync snapshot();
        void routes(Runnable onBack);
        void phone(Runnable onBack);
        void fullscreen();
        void back();
        void television();
    }

    private enum Tab {
        SEARCH(R.string.yt_search),
        HOME(R.string.yt_home),
        UPDATES(R.string.yt_subs),
        LIVE(R.string.yt_live),
        POPULAR(R.string.yt_popular),
        LIBRARY(R.string.yt_library),
        ACCOUNT(R.string.yt_account),
        MORE(R.string.yt_more),
        TV(R.string.yt_tv),
        // 次级/内部视图
        CLOUD(R.string.yt_playlists),
        CONTINUE(R.string.yt_continue),
        DISCOVER(R.string.yt_discover),
        RELATED(R.string.yt_related),
        AUTHOR(R.string.yt_author);

        final int label;
        Tab(int label) { this.label = label; }
    }

    private static final Tab[] QUICK = {Tab.CONTINUE, Tab.UPDATES, Tab.DISCOVER, Tab.SEARCH, Tab.HOME};
    private static final Tab[] RELATED_TABS = {Tab.RELATED, Tab.AUTHOR, Tab.LIBRARY};

    private final Activity activity;
    private final TvStyle style;
    private final TubeLibrary library;
    private final TubeCatalog catalog;
    private final Actions actions;
    private final Video related;
    private final FrameLayout container;

    // 全屏模式持久化骨架（切换分类不销毁左侧导航，杜绝闪烁与焦点跳动）
    private boolean fullLayoutBuilt;
    private TubeNavRail navRail;
    private ScrollView contentScroll;
    private LinearLayout body;

    // 底部快捷条/相关推荐模式控件
    private Button quickActive;
    private LinearLayout authorsBar;
    private TvComponents.PillBar libraryBar;
    private String libraryFilter = "all";
    private final HashMap<String, Position> libraryPositions = new HashMap<>();

    private Tab tab;
    private record Page(Tab tab, Position position, String filter, String query, String authorName, String authorId,
                        String cloudTitle, List<Video> videos, boolean likes, boolean full) {}

    private final Deque<Page> backStack = new ArrayDeque<>();
    private final EnumMap<Tab, Position> positions = new EnumMap<>(Tab.class);
    private final TubeBrowseFocus focus = new TubeBrowseFocus();
    private View authorFocus;
    private boolean rendering;
    private int loads, interaction;
    private OtvLoading feedLoading, accountLoading;
    private String query = "";
    private String authorName = "", authorId = "", cloudTitle = "";
    private boolean likes;
    private List<Video> cloudVideos = Collections.emptyList();
    private boolean full, televisionSuspended;
    private int revision;
    private View savedFocus;
    private Dialog searchDialog;
    private int cardWidth;
    private final List<View> rows = new ArrayList<>();
    private final List<Runnable> redraw = new ArrayList<>();

    TubeBrowser(Activity activity, TvStyle style, TubeLibrary library, TubeCatalog catalog,
                Actions actions, Video related) {
        this.activity = activity;
        this.style = style;
        this.library = library;
        this.catalog = catalog;
        this.actions = actions;
        this.related = related;
        container = new FrameLayout(activity);
    }

    private LinearLayout box(boolean vertical) {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        layout.setClipToPadding(false);
        layout.setClipChildren(false);
        return layout;
    }

    private int dp(float size) { return style.dp(size); }
    private String label(Tab t) { return activity.getString(t.label); }

    private TextView text(String value, int size, int color) {
        TextView v = style.text(size, color, true);
        style.trim(v, 1);
        v.setText(value);
        return v;
    }

    private int compactBodyHeight() {
        return cardWidth * 9 / 16 + dp(78);
    }

    // 与紧凑面板共用尺寸，字幕避开按钮、卡片和底部安全区。
    int compactHeight() {
        return dp(42) + compactBodyHeight() + dp(10);
    }

    void mount(FrameLayout parent, boolean home) {
        parent.addView(container, new FrameLayout.LayoutParams(-1, -1));
        full = home;
        fullLayoutBuilt = false;
        backStack.clear();
        show(related != null ? Tab.RELATED : home ? Tab.HOME :
                continuing().isEmpty() ? Tab.DISCOVER : Tab.CONTINUE, null, true);
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            container.setTranslationY(dp(18));
            container.setAlpha(0f);
            container.animate().translationY(0f).alpha(1f).setDuration(180).start();
        }
    }

    void hide() {
        hideAccountLoading();
        if (searchDialog != null) { searchDialog.dismiss(); searchDialog = null; }
        interaction++;
        savedFocus = container.findFocus();
        container.setVisibility(View.GONE);
    }

    void restore() {
        container.setVisibility(View.VISIBLE);
        if (navRail != null) navRail.refreshTheme();
        for (Runnable draw : redraw) draw.run();
        if (focus.pending() || savedFocus == null || !savedFocus.isShown() || !savedFocus.requestFocus())
            focusContent();
        savedFocus = null;
    }

    void remove() {
        if (searchDialog != null) { searchDialog.dismiss(); searchDialog = null; }
        revision++;
        interaction++;
        if (container.getParent() instanceof FrameLayout parent) parent.removeView(container);
    }

    int interaction() { return interaction; }
    boolean visibleAt(int version) { return version == interaction && container.isShown(); }
    boolean full() { return full; }

    // 用户已开始导航，异步结果只能更新内容，不能再代替用户移动焦点。
    void navigating() {
        hideAccountLoading();
        interaction++;
        if (!full || !body.isFocused()) focus.cancel();
    }

    private void rememberPage() {
        if (full && tab != null && tab != Tab.AUTHOR && tab != Tab.CLOUD && tab != Tab.SEARCH)
            positions.put(tab, focus.save(contentScroll));
    }

    private void openDestination(Tab next) {
        if (full && tab == next) {
            focusContent();
            return;
        }
        rememberPage();
        backStack.clear();
        cloudVideos = Collections.emptyList();
        full = true;
        show(next, positions.get(next), true);
    }

    private void home() { openDestination(Tab.HOME); }

    void author(Video video) { author(video.author(), video.owner()); }

    void author(String name, String id) {
        pushOrigin();
        authorName = name;
        authorId = id;
        full = true;
        show(Tab.AUTHOR, null, true);
    }

    void cloud(String title, List<Video> videos) {
        pushOrigin();
        likes = actions.snapshot() != null && videos == actions.snapshot().likes;
        cloudTitle = title;
        cloudVideos = videos;
        full = true;
        show(Tab.CLOUD, null, true);
    }

    private void pushOrigin() {
        rememberPage();
        if (backStack.size() >= 8) backStack.removeLast();
        backStack.push(new Page(tab, focus.save(contentScroll), libraryFilter, query, authorName, authorId,
                cloudTitle, tab == Tab.CLOUD ? cloudVideos : Collections.emptyList(), likes, full));
    }

    private void restorePage(Page page) {
        libraryFilter = page.filter;
        query = page.query;
        authorName = page.authorName;
        authorId = page.authorId;
        cloudTitle = page.cloudTitle;
        likes = page.likes;
        cloudVideos = likes && page.tab == Tab.CLOUD && actions.snapshot() != null
                ? actions.snapshot().likes : page.videos;
        full = page.full;
        if (!full) televisionSuspended = false;
        show(page.tab, page.position, true);
    }

    void showAccountLoading(int message) {
        if (accountLoading == null) {
            accountLoading = OtvLoading.inline(activity, style, "");
            accountLoading.setBackground(style.chipSurface());
            accountLoading.setPadding(dp(14), dp(8), dp(14), dp(8));
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-2, -2,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            params.bottomMargin = style.insetY();
            container.addView(accountLoading, params);
        }
        accountLoading.setMessage(activity.getString(message));
    }

    private void hideAccountLoading() {
        if (accountLoading == null) return;
        container.removeView(accountLoading);
        accountLoading = null;
    }

    void accountChanged() {
        hideAccountLoading();
        if (actions.snapshot() == null) {
            cloudVideos = Collections.emptyList();
            cloudTitle = "";
            likes = false;
            backStack.removeIf(page -> page.tab == Tab.CLOUD);
            if (tab == Tab.CLOUD) { home(); return; }
        }
        if (tab == Tab.CLOUD && likes && actions.snapshot() != null && cloudVideos != actions.snapshot().likes) {
            cloudVideos = actions.snapshot().likes;
            reload();
        } else if (tab == Tab.UPDATES && container.isShown()) {
            reload();
        }
    }

    void reload() {
        boolean enter = focus.pending() || (full ? !navRail.hasFocus() : body.hasFocus());
        show(tab, focus.save(contentScroll), enter);
    }

    void refreshLocal() { refreshLocal(null); }

    // 手机端可能批量修改列表。电视端已知具体变动时，只更新受影响的页面。
    void refreshLocal(Shelf changed) {
        boolean affected = switch (tab) {
            case CONTINUE, HOME -> changed == null || changed == Shelf.HISTORY;
            case UPDATES -> changed == null || changed == Shelf.FOLLOWING;
            case LIBRARY -> changed == null || changed == Shelf.QUEUE
                    || full && (changed == Shelf.HISTORY || changed == Shelf.SAVED || changed == Shelf.LATER);
            default -> false;
        };
        if (affected) reload();
    }

    boolean back() {
        if (!full) return false;
        if (!backStack.isEmpty()) {
            restorePage(backStack.pop());
            return true;
        }
        if (focus.pending() || !navRail.hasFocus()) {
            focusNav();
            return true;
        }
        return false;
    }

    private void selectByKey(String key) {
        select(Tab.valueOf(key));
    }

    private void select(Tab next) {
        switch (next) {
            case SEARCH -> search();
            case ACCOUNT -> actions.account();
            case MORE -> openMoreTools();
            case TV -> actions.television();
            case HOME -> home();
            default -> {
                if (full) openDestination(next);
                else show(next, null, true);
            }
        }
    }

    private void openMoreTools() { openMoreTools(0); }

    private void openMoreTools(int selected) {
        if (!container.isShown()) return;
        List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
        options.add(new TvComponents.ChoiceSheet.Option(
                activity.getString(R.string.yt_route), false, () -> actions.routes(this::openMoreTools)));
        options.add(new TvComponents.ChoiceSheet.Option(
                activity.getString(R.string.yt_phone), false, () -> actions.phone(() -> openMoreTools(1))));
        TvComponents.ChoiceSheet.show(activity, style, label(Tab.MORE), "YouTube", options, selected);
    }

    private void ensureFullLayout() {
        if (fullLayoutBuilt) return;
        fullLayoutBuilt = true;
        container.removeAllViews();
        container.setBackground(style.epgBackdrop());

        List<TubeNavRail.Item> navItems = Arrays.asList(
                new TubeNavRail.Item(Tab.SEARCH.name(), label(Tab.SEARCH), R.drawable.ic_yt_search, false),
                new TubeNavRail.Item(Tab.HOME.name(), label(Tab.HOME), R.drawable.ic_yt_home, false),
                new TubeNavRail.Item(Tab.UPDATES.name(), label(Tab.UPDATES), R.drawable.ic_yt_subs, false),
                new TubeNavRail.Item(Tab.LIVE.name(), label(Tab.LIVE), R.drawable.ic_yt_live, false),
                new TubeNavRail.Item(Tab.POPULAR.name(), label(Tab.POPULAR), R.drawable.ic_yt_hot, false),
                new TubeNavRail.Item(Tab.LIBRARY.name(), label(Tab.LIBRARY), R.drawable.ic_yt_library, false),
                new TubeNavRail.Item(Tab.ACCOUNT.name(), label(Tab.ACCOUNT), R.drawable.ic_yt_account, true),
                new TubeNavRail.Item(Tab.MORE.name(), label(Tab.MORE), R.drawable.ic_settings, false),
                new TubeNavRail.Item(Tab.TV.name(), label(Tab.TV), R.drawable.ic_channels, false)
        );
        navRail = new TubeNavRail(activity, style, navItems, this::selectByKey, this::focusContent);

        int width = activity.getResources().getDisplayMetrics().widthPixels;
        int leftInset = navRail.collapsedWidthPx() + dp(16);
        int rightInset = style.insetX();
        cardWidth = (width - leftInset - rightInset) / 4;

        body = box(true);
        body.setPadding(leftInset, dp(16), rightInset, dp(24));
        // 无可用卡片时由内容区暂时接收方向键。等候期间仍可按左展开菜单。
        body.setOnKeyListener((v, key, event) -> {
            if (!v.isFocused() || event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                focusNav();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_DPAD_UP) {
                View available = header();
                if (available == null && !rows.isEmpty()) available = rows.get(0);
                if (available == null) available = focus.action();
                if (available != null) available.requestFocus();
                return true;
            }
            return key == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        body.setOnFocusChangeListener((v, focused) -> {
            if (!focused) v.setFocusable(false);
        });

        contentScroll = new ScrollView(activity);
        contentScroll.setFocusable(false);
        contentScroll.setVerticalScrollBarEnabled(false);
        contentScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        contentScroll.setClipChildren(false);
        contentScroll.setClipToPadding(false);
        contentScroll.addView(body, new ScrollView.LayoutParams(-1, -2));

        // 底层放右侧内容区，顶层叠加覆盖式伸缩导航栏（展开绝不挤动视频卡片）
        container.addView(contentScroll, new FrameLayout.LayoutParams(-1, -1));
        container.addView(navRail.view, new FrameLayout.LayoutParams(-2, -1, Gravity.START));
    }

    private void buildCompactLayout() {
        fullLayoutBuilt = false;
        navRail = null;
        contentScroll = null;
        container.removeAllViews();
        container.setBackground(style.bottomScrim());

        int edge = style.insetX();
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        cardWidth = (width - 2 * edge) / 4;

        LinearLayout sheet = box(true);
        sheet.setGravity(Gravity.BOTTOM);
        sheet.setPadding(edge, 0, edge, dp(10));

        LinearLayout controls = box(false);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = text("▶  YouTube", 15, Color.WHITE);
        brand.setBackground(style.surface(0xffe11d38, 8, Color.TRANSPARENT));
        brand.setPadding(dp(10), dp(4), dp(10), dp(4));
        controls.addView(brand);

        quickActive = null;
        for (Tab item : related == null ? QUICK : RELATED_TABS) {
            Button b = style.capsuleButton(label(item), () -> select(item));
            b.setTextSize(13);
            b.setPadding(dp(12), dp(5), dp(12), dp(5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
            lp.leftMargin = dp(8);
            controls.addView(b, lp);
            if (item == tab) {
                quickActive = b;
                b.setText(activity.getString(R.string.yt_selected, label(item)));
            }
            b.setOnKeyListener((v, k, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (k == KeyEvent.KEYCODE_DPAD_DOWN) { focusContent(); return true; }
                if (k == KeyEvent.KEYCODE_DPAD_UP) { actions.back(); return true; }
                return false;
            });
        }
        sheet.addView(controls, new LinearLayout.LayoutParams(-1, dp(42)));

        body = box(true);
        sheet.addView(body, new LinearLayout.LayoutParams(-1, compactBodyHeight()));
        container.addView(sheet, new FrameLayout.LayoutParams(-1, -1));
    }

    private String railKeyFor(Tab current) {
        if (current == Tab.AUTHOR) {
            for (Page origin : backStack) {
                if (!origin.full) return Tab.HOME.name();
                if (origin.tab != Tab.AUTHOR) return railKeyFor(origin.tab);
            }
            return Tab.UPDATES.name();
        }
        if (current == Tab.CLOUD) return Tab.ACCOUNT.name();
        return current.name();
    }

    private void show(Tab next, Position restore, boolean enter) {
        if (full && !televisionSuspended) {
            televisionSuspended = true;
            actions.fullscreen();
        }
        int request = ++revision;
        interaction++;
        rendering = true;
        loads = 0;
        feedLoading = null;
        hideAccountLoading();
        focus.reset(restore, enter);
        tab = next;
        rows.clear();
        redraw.clear();
        authorsBar = null;
        libraryBar = null;
        authorFocus = null;
        catalog.clearCovers();

        if (full) {
            ensureFullLayout();
            body.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);
            body.removeAllViews();
            contentScroll.scrollTo(0, 0);
            navRail.setActive(railKeyFor(tab));
            if (!enter && !navRail.hasFocus()) navRail.focusActive();
        } else {
            buildCompactLayout();
            if (quickActive != null) quickActive.requestFocus();
        }

        switch (tab) {
            case LIBRARY -> renderLibrary();
            case CONTINUE -> {
                List<Video> videos = continuing();
                if (videos.isEmpty()) message(R.string.yt_empty);
                else row(label(Tab.CONTINUE), videos);
            }
            case UPDATES -> subscriptions(request);
            case HOME -> {
                List<Video> videos = continuing();
                if (!videos.isEmpty()) row(label(Tab.CONTINUE), videos);
                load(request, label(Tab.DISCOVER), defaultQuery(), "", Feed.SEARCH);
                load(request, label(Tab.POPULAR), "", "", Feed.POPULAR);
            }
            case LIVE -> load(request, label(tab), "", "", Feed.LIVE);
            case POPULAR -> load(request, label(tab), "", "", Feed.POPULAR);
            case SEARCH -> load(request, query, query, "", Feed.SEARCH);
            case RELATED -> {
                List<Video> items = catalog.related(related);
                if (items.isEmpty()) load(request, label(tab), related.title(), "", Feed.SEARCH);
                else row(label(tab), items);
            }
            case AUTHOR -> {
                String name = related == null ? authorName : related.author();
                load(request, name, name, related == null ? authorId : related.owner(), Feed.SEARCH);
            }
            case CLOUD -> {
                if (cloudVideos.isEmpty()) message(R.string.yt_cloud_empty);
                else section(cloudTitle, cloudVideos);
            }
            default -> load(request, label(tab), defaultQuery(), "", Feed.SEARCH);
        }
        if (full) body.setDescendantFocusability(LinearLayout.FOCUS_AFTER_DESCENDANTS);
        rendering = false;
        resolveFocus();
    }

    /** 媒体库聚合视图：用可复用 PillBar 统一管理历史、收藏、稍后观看与播放队列 */
    private void renderLibrary() {
        if (!full) {
            List<Video> queue = library.list(Shelf.QUEUE);
            if (queue.isEmpty()) message(R.string.yt_empty);
            else row(activity.getString(R.string.yt_queue), queue);
            return;
        }
        LinearLayout topBar = box(false);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(6), dp(2), dp(6), dp(12));

        TextView heading = text(label(Tab.LIBRARY), 22, TvStyle.TEXT);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(-2, -2);
        hLp.rightMargin = dp(18);
        topBar.addView(heading, hLp);

        libraryBar = new TvComponents.PillBar(activity, style);
        libraryBar.setSelectOnFocus(false);
        List<TvComponents.PillBar.Item> filters = Arrays.asList(
                new TvComponents.PillBar.Item("all", activity.getString(R.string.sidebar_filter_all)),
                new TvComponents.PillBar.Item("history", activity.getString(R.string.yt_history)),
                new TvComponents.PillBar.Item("saved", activity.getString(R.string.yt_saved)),
                new TvComponents.PillBar.Item("later", activity.getString(R.string.yt_later)),
                new TvComponents.PillBar.Item("queue", activity.getString(R.string.yt_queue))
        );
        libraryBar.setItems(filters, libraryFilter);
        libraryBar.setOnItemFocus(key -> focus.header(libraryBar.button(key), key));
        for (var item : filters) focus.registerHeader(libraryBar.button(item.key()), item.key());
        libraryBar.setOnSelect(key -> {
            if (key.equals(libraryFilter)) {
                if (!rows.isEmpty()) rows.get(0).requestFocus();
                return;
            }
            libraryFilter = key;
            show(Tab.LIBRARY, libraryPositions.getOrDefault(key, Position.firstVideo()), true);
        });
        libraryBar.setOnMoveOut(null, () -> {
            if (!rows.isEmpty()) rows.get(0).requestFocus();
        });
        libraryBar.setOnMoveLeftStart(this::focusNav);
        topBar.addView(libraryBar.view, new LinearLayout.LayoutParams(-2, -2));
        body.addView(topBar);

        boolean singleFilter = !"all".equals(libraryFilter);
        boolean any = false;
        if ("all".equals(libraryFilter) || "history".equals(libraryFilter)) {
            List<Video> list = library.list(Shelf.HISTORY);
            if (!list.isEmpty()) { if (singleFilter) grid(activity.getString(R.string.yt_history), list); else row(activity.getString(R.string.yt_history), list); any = true; }
        }
        if ("all".equals(libraryFilter) || "saved".equals(libraryFilter)) {
            List<Video> list = library.list(Shelf.SAVED);
            if (!list.isEmpty()) { if (singleFilter) grid(activity.getString(R.string.yt_saved), list); else row(activity.getString(R.string.yt_saved), list); any = true; }
        }
        if ("all".equals(libraryFilter) || "later".equals(libraryFilter)) {
            List<Video> list = library.list(Shelf.LATER);
            if (!list.isEmpty()) { if (singleFilter) grid(activity.getString(R.string.yt_later), list); else row(activity.getString(R.string.yt_later), list); any = true; }
        }
        if ("all".equals(libraryFilter) || "queue".equals(libraryFilter)) {
            List<Video> list = library.list(Shelf.QUEUE);
            if (!list.isEmpty()) { if (singleFilter) grid(activity.getString(R.string.yt_queue), list); else row(activity.getString(R.string.yt_queue), list); any = true; }
        }
        if (!any) message(R.string.yt_empty);
    }

    private boolean focusLibraryFilter() {
        Position current = focus.save(contentScroll);
        if (current != null && current.area() == TubeBrowseFocus.Area.VIDEO)
            libraryPositions.put(libraryFilter, current);
        return libraryBar.focusActive();
    }

    private List<Video> continuing() {
        List<Video> entries = new ArrayList<>();
        for (Video v : library.list(Shelf.HISTORY)) if (library.position(v) > 0) entries.add(v);
        return entries;
    }

    private String defaultQuery() { return activity.getString(R.string.yt_default_query); }

    private void subscriptions(int request) {
        List<TubeSync.Channel> following = new ArrayList<>();
        TubeSync synced = actions.snapshot();
        if (synced != null) following.addAll(synced.channels);
        for (Video v : library.list(Shelf.FOLLOWING)) {
            if (synced == null || synced.subscription(v.owner()).isEmpty())
                following.add(new TubeSync.Channel(v.owner(), v.author(), ""));
        }
        if (following.isEmpty()) { message(R.string.yt_no_subs); return; }

        if (full) {
            HorizontalScrollView scroll = new HorizontalScrollView(activity);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.setPadding(dp(4), dp(4), dp(4), dp(10));
            LinearLayout authors = box(false);
            authorsBar = authors;
            if (synced != null && synced.channels.size() > 12)
                authors.addView(style.capsuleButton(label(Tab.ACCOUNT), actions::account));
            for (int i = 0; i < following.size(); i++) {
                TubeSync.Channel c = following.get(i);
                if (i < 12 || c.subscription().isEmpty()) {
                    Button button = style.capsuleButton(c.title(), () -> author(c.title(), c.id()));
                    button.setTag(c.id());
                    authors.addView(button);
                }
            }
            for (int i = 0; i < authors.getChildCount(); i++) {
                int idx = i;
                View child = authors.getChildAt(i);
                String key = child.getTag() == null ? Tab.ACCOUNT.name() : (String) child.getTag();
                focus.registerHeader(child, key);
                child.setOnFocusChangeListener((v, focused) -> {
                    if (focused) {
                        authorFocus = v;
                        focus.header(v, key);
                    }
                });
                if (idx > 0) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                    lp.leftMargin = dp(8);
                    child.setLayoutParams(lp);
                }
                child.setOnKeyListener((v, k, e) -> {
                    if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (k == KeyEvent.KEYCODE_DPAD_LEFT && idx == 0) { focusNav(); return true; }
                    if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (!rows.isEmpty()) rows.get(0).requestFocus();
                        else if (focus.action() != null) focus.action().requestFocus();
                        return true;
                    }
                    if (k == KeyEvent.KEYCODE_DPAD_UP) return true;
                    return false;
                });
            }
            scroll.addView(authors);
            body.addView(scroll);
        }

        beginLoad();
        int count = Math.min(3, following.size());
        List<List<Video>> groups = new ArrayList<>(Collections.nCopies(count, null));
        int[] remaining = {count};
        for (int i = 0; i < count; i++) {
            int slot = i;
            TubeSync.Channel channel = following.get(i);
            catalog.load(channel.title(), channel.id(), Feed.SEARCH, found -> {
                if (request != revision) return;
                groups.set(slot, found);
                if (--remaining[0] != 0) return;
                List<Video> mix = new ArrayList<>();
                for (int j = 0; j < 8; j++) {
                    for (List<Video> entries : groups) {
                        if (entries != null && j < entries.size()) mix.add(entries.get(j));
                    }
                }
                if (mix.isEmpty()) retry();
                else section(label(Tab.UPDATES), mix);
                endLoad();
                resolveFocus();
            });
        }
    }

    private void load(int request, String title, String keywords, String owner, Feed feed) {
        beginLoad();
        catalog.load(keywords, owner, feed, result -> {
            if (request != revision) return;
            if (feed == Feed.POPULAR && (result == null || result.isEmpty())) {
                if (tab != Tab.HOME) load(request, title, activity.getString(R.string.yt_trend_query), "", Feed.SEARCH);
            } else if (result == null) {
                retry();
            } else {
                if (related != null) result.removeIf(v -> v.id().equals(related.id()));
                if (!result.isEmpty()) section(title, result);
                else message(R.string.yt_empty);
            }
            endLoad();
            resolveFocus();
        });
    }

    private void retry() {
        boolean configured = catalog.configured();
        contentAction(configured ? R.string.yt_offline : R.string.yt_no_proxy,
                configured ? () -> show(tab, null, true) : () -> actions.routes(null));
    }

    private void contentAction(int label, Runnable action) {
        Button button = style.capsuleButton(activity.getString(label), action);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(12);
        focus.registerAction(button);
        body.addView(button, lp);
        button.setOnKeyListener((v, k, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if ((full && k == KeyEvent.KEYCODE_DPAD_LEFT) || (!full && k == KeyEvent.KEYCODE_DPAD_UP)) {
                focusNav();
                return true;
            }
            if (tab == Tab.HOME && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN))
                return moveHome(v, k);
            if (k == KeyEvent.KEYCODE_DPAD_UP && authorsBar != null) return header().requestFocus();
            return false;
        });
    }

    // 首页的重试按钮与视频行按画面顺序参与上下导航，跳过标题和加载提示。
    private boolean moveHome(View from, int key) {
        int step = key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
        for (int i = body.indexOfChild(from) + step; i >= 0 && i < body.getChildCount(); i += step) {
            View child = body.getChildAt(i);
            if (child == focus.action() || rows.contains(child)) {
                child.requestFocus();
                break;
            }
        }
        return true;
    }

    // Home requests multiple feeds concurrently. Keep just one indicator per page.
    private void beginLoad() {
        if (++loads != 1) return;
        feedLoading = OtvLoading.centered(activity, style, 42, activity.getString(R.string.usage_loading));
        body.addView(feedLoading, new LinearLayout.LayoutParams(-1, dp(88)));
    }

    private void endLoad() {
        if (--loads == 0) {
            body.removeView(feedLoading);
            feedLoading = null;
        } else {
            // Keep loaded rows above the indicator so their positions stay stable.
            feedLoading.bringToFront();
        }
    }

    private void message(int id) {
        TextView note = text(activity.getString(id), 15, TvStyle.MUTED);
        note.setGravity(Gravity.CENTER);
        body.addView(note, new LinearLayout.LayoutParams(-1, dp(88)));
    }

    private void focusNav() {
        focus.rememberScroll(contentScroll);
        interaction++;
        focus.cancel();
        if (full && navRail != null) navRail.focusActive();
        else if (quickActive != null) quickActive.requestFocus();
    }

    private View header() {
        if (libraryBar != null) return libraryBar.button(libraryFilter);
        if (authorFocus != null) return authorFocus;
        return authorsBar == null ? null : authorsBar.getChildAt(0);
    }

    private void focusContent() {
        focus.enter();
        resolveFocus();
    }

    private void resolveFocus() {
        if (rendering) return;
        View top = header();
        if (full && loads == 0 && rows.isEmpty() && top == null && focus.action() == null) {
            if (tab == Tab.CLOUD) contentAction(R.string.yt_account, actions::account);
            else contentAction(R.string.yt_search, this::search);
        }
        if (!focus.pending() || !container.isShown()) return;
        View target = focus.resolve(rows, top, loads > 0);
        if (target == null) {
            if (full && loads > 0) {
                body.setDescendantFocusability(LinearLayout.FOCUS_BEFORE_DESCENDANTS);
                body.setFocusable(true);
                if (body.requestFocus()) navRail.collapseNow();
                body.setDescendantFocusability(LinearLayout.FOCUS_AFTER_DESCENDANTS);
            } else if (loads == 0) {
                focus.cancel();
            }
            return;
        }
        int scrollY = focus.scrollY();
        if (!target.requestFocus()) return;
        focus.cancel();
        if (!full) return;
        navRail.collapseNow();
        if (scrollY > 0) restoreScroll(target, scrollY);
    }

    private void restoreScroll(View target, int scrollY) {
        int version = interaction;
        Runnable restore = () -> {
            if (!visibleAt(version) || !target.hasFocus()) return;
            contentScroll.scrollTo(0, scrollY);
            target.requestRectangleOnScreen(new android.graphics.Rect(
                    0, 0, target.getWidth(), target.getHeight()), true);
        };
        if (target.isLaidOut()) {
            restore.run();
        } else {
            target.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                      int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    v.removeOnLayoutChangeListener(this);
                    v.post(restore);
                }
            });
        }
    }

    /** 全屏单列表页自动铺满 4 列多行网格，首页/快捷预览保持横向单行分栏。 */
    private void section(String title, List<Video> items) {
        if (full && tab != Tab.HOME) grid(title, items);
        else row(title, items);
    }

    /** 构造单张 16:9 视频卡片（封面、进度条、时长/直播徽章、2 行标题与作者）。 */
    private LinearLayout videoCard(Video v) {
        int coverRad = Math.max(8, style.itemRadius());
        LinearLayout tile = box(true);
        tile.setPadding(dp(6), dp(6), dp(6), dp(8));

        FrameLayout cover = new FrameLayout(activity);
        cover.setBackground(style.surface(TvStyle.GRAPHITE, coverRad, Color.TRANSPARENT));
        cover.setClipToOutline(true);

        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(style.surface(TvStyle.TILE, coverRad, Color.TRANSPARENT));
        cover.addView(image, new FrameLayout.LayoutParams(-1, -1));
        catalog.cover(image, v, library.has(Shelf.HISTORY, v));

        int seconds = library.position(v);
        String badge = v.live() ? label(Tab.LIVE) : v.duration();
        if (seconds > 0) badge = TubeControls.time(seconds) + (badge.isEmpty() ? "" : " / " + badge);
        if (!badge.isEmpty()) {
            TextView stamp = text(badge, 11, Color.WHITE);
            stamp.setFontFeatureSettings("tnum");
            stamp.setBackground(style.surface(v.live() ? 0xffe11d38 : 0xd006080d, 6, Color.TRANSPARENT));
            stamp.setPadding(dp(6), dp(2), dp(6), dp(2));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            lp.setMargins(0, 0, dp(7), dp(7));
            cover.addView(stamp, lp);
        }
        if (seconds > 0 && !v.duration().isEmpty()) {
            int total = 0;
            try {
                for (String n : v.duration().split(":")) total = total * 60 + Integer.parseInt(n);
            } catch (NumberFormatException ignored) { total = 0; }
            if (total > 0) {
                View progress = new View(activity);
                progress.setBackgroundColor(0xffff2442);
                int length = (int) ((cardWidth - dp(12)) * Math.min(1f, (float) seconds / total));
                cover.addView(progress, new FrameLayout.LayoutParams(length, dp(3), Gravity.BOTTOM | Gravity.START));
            }
        }
        tile.addView(cover, new LinearLayout.LayoutParams(-1, (cardWidth - dp(12)) * 9 / 16));

        TextView name = style.text(13, TvStyle.TEXT, true);
        style.trim(name, 2);
        name.setLines(2);
        name.setLineSpacing(dp(1.5f), 1f);
        name.setText(v.title());
        name.setPadding(dp(2), dp(7), dp(2), 0);
        tile.addView(name);

        TextView by = text(v.author(), 11, TvStyle.MUTED);
        by.setPadding(dp(2), dp(3), dp(2), 0);
        tile.addView(by);
        return tile;
    }

    private void applyTileFocus(LinearLayout tile, boolean focused) {
        int coverRad = Math.max(8, style.itemRadius());
        View cover = tile.getChildAt(0);
        TextView name = (TextView) tile.getChildAt(1);
        cover.setForeground(style.surface(Color.TRANSPARENT, coverRad,
                focused ? 0xf5ffffff : 0x20ffffff, focused ? 2.5f : 1f));
        float scale = focused ? 1.045f : 1f;
        tile.animate().scaleX(scale).scaleY(scale).setDuration(130).start();
        tile.setElevation(focused ? dp(8) : 0);
        name.setTextColor(focused ? Color.WHITE : 0xd0e2e8f5);
    }

    /** 4 列多行网格布局：用于搜索、热门、直播、订阅更新、作者页与媒体库单分类，充分利用大屏空间。 */
    private void grid(String title, List<Video> items) {
        LinearLayout header = box(false);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(6), dp(10), dp(6), dp(8));
        TextView heading = text(title, 20, TvStyle.TEXT);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        TextView counter = text("1 / " + items.size(), 12, TvStyle.MUTED);
        counter.setFontFeatureSettings("tnum");
        header.addView(counter);
        body.addView(header);

        int restoreIndex = focus.indexFor(title, items);
        int[] sharedCol = {Math.max(0, restoreIndex) % 4};
        for (int start = 0; start < items.size(); start += 4) {
            int base = start;
            int count = Math.min(4, items.size() - base);
            int rowIndex = rows.size();
            LinearLayout cards = box(false);
            cards.setFocusable(true);
            cards.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (start > 0) rowLp.topMargin = dp(8);
            body.addView(cards, rowLp);
            rows.add(cards);
            if (restoreIndex >= base && restoreIndex < base + count) focus.registerRow(cards);

            class GridRow {
                int col;
                void draw() {
                    cards.removeAllViews();
                    for (int i = 0; i < count; i++) {
                        cards.addView(videoCard(items.get(base + i)), new LinearLayout.LayoutParams(cardWidth, -2));
                    }
                    highlight();
                }
                void highlight() {
                    col = Math.max(0, Math.min(count - 1, col));
                    boolean focusedRow = cards.hasFocus();
                    int global = base + col;
                    cards.setContentDescription(items.get(global).title());
                    if (focusedRow) {
                        focus.video(cards, title, items.get(global), global, rowIndex, base);
                        counter.setText((global + 1) + " / " + items.size());
                        counter.setTextColor(TvStyle.TEXT);
                    }
                    for (int i = 0; i < cards.getChildCount(); i++) {
                        applyTileFocus((LinearLayout) cards.getChildAt(i), focusedRow && i == col);
                    }
                }
                boolean move(int k) {
                    if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (col == 0) {
                            focusNav();
                            return true;
                        }
                        col--;
                        sharedCol[0] = col;
                        highlight();
                        return true;
                    }
                    if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (col + 1 < count) {
                            col++;
                            sharedCol[0] = col;
                            highlight();
                        }
                        return true;
                    }
                    if (k == KeyEvent.KEYCODE_DPAD_UP) {
                        sharedCol[0] = col;
                        if (rowIndex > 0) return rows.get(rowIndex - 1).requestFocus();
                        if (tab == Tab.LIBRARY && libraryBar != null) return focusLibraryFilter();
                        if (tab == Tab.UPDATES && authorsBar != null && authorsBar.getChildCount() > 0)
                            return header().requestFocus();
                        return true;
                    }
                    if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                        sharedCol[0] = col;
                        if (rowIndex + 1 < rows.size()) return rows.get(rowIndex + 1).requestFocus();
                        return true;
                    }
                    return false;
                }
            }

            GridRow gridRow = new GridRow();
            redraw.add(gridRow::draw);
            gridRow.draw();
            cards.setOnFocusChangeListener((v, focus) -> {
                if (focus) {
                    gridRow.col = Math.min(sharedCol[0], count - 1);
                    cards.requestRectangleOnScreen(new android.graphics.Rect(
                            0, -dp(24), cards.getWidth(), cards.getHeight() + dp(24)), false);
                }
                gridRow.highlight();
            });
            cards.setOnKeyListener((v, k, e) -> e.getAction() == KeyEvent.ACTION_DOWN && gridRow.move(k));
            cards.setOnClickListener(v -> actions.fromRow(items, base + gridRow.col));
            cards.setOnLongClickListener(v -> { actions.more(items.get(base + gridRow.col)); return true; });
        }
    }

    private void row(String title, List<Video> items) {
        TextView counter = null;
        if (full) {
            LinearLayout header = box(false);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(dp(6), dp(12), dp(6), dp(6));
            TextView heading = text(title, 18, TvStyle.TEXT);
            header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
            counter = text("1 / " + items.size(), 12, TvStyle.MUTED);
            counter.setFontFeatureSettings("tnum");
            header.addView(counter);
            body.addView(header);
        }
        TextView positionCounter = counter;
        int rowIndex = rows.size();
        LinearLayout cards = box(false);
        cards.setFocusable(true);
        cards.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);
        body.addView(cards, new LinearLayout.LayoutParams(-1, -2));
        rows.add(cards);

        int restoreIndex = focus.indexFor(title, items);
        if (restoreIndex >= 0) focus.registerRow(cards);
        class Belt {
            int index = Math.max(0, restoreIndex);
            int offset = focus.offsetFor(restoreIndex, items.size());

            void draw() {
                cards.removeAllViews();
                for (int i = offset; i < Math.min(items.size(), offset + 4); i++) {
                    cards.addView(videoCard(items.get(i)), new LinearLayout.LayoutParams(cardWidth, -2));
                }
                highlight();
            }

            void highlight() {
                cards.setContentDescription(items.get(index).title());
                boolean rowFocused = cards.hasFocus();
                if (rowFocused) focus.video(cards, title, items.get(index), index, rowIndex, offset);
                if (positionCounter != null) {
                    positionCounter.setText((index + 1) + " / " + items.size());
                    positionCounter.setTextColor(rowFocused ? TvStyle.TEXT : TvStyle.MUTED);
                }
                for (int i = 0; i < cards.getChildCount(); i++) {
                    applyTileFocus((LinearLayout) cards.getChildAt(i), rowFocused && i + offset == index);
                }
            }

            boolean move(int k) {
                if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (index == 0 && full && k == KeyEvent.KEYCODE_DPAD_LEFT) {
                        focusNav();
                        return true;
                    }
                    index = Math.max(0, Math.min(items.size() - 1, index + (k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1)));
                    int old = offset;
                    offset = Math.max(index - 3, Math.min(offset, index));
                    if (offset != old) draw(); else highlight();
                    return true;
                }
                if (tab == Tab.HOME && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN))
                    return moveHome(cards, k);
                if (k == KeyEvent.KEYCODE_DPAD_UP) {
                    if (rowIndex > 0) return rows.get(rowIndex - 1).requestFocus();
                    if (tab == Tab.LIBRARY && full && libraryBar != null) return focusLibraryFilter();
                    if (tab == Tab.UPDATES && full && authorsBar != null && authorsBar.getChildCount() > 0)
                        return header().requestFocus();
                    if (full) return true;
                    focusNav();
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (rowIndex + 1 < rows.size()) return rows.get(rowIndex + 1).requestFocus();
                    if (!full && related == null) home();
                    return true;
                }
                return false;
            }
        }

        Belt belt = new Belt();
        redraw.add(belt::draw);
        belt.draw();
        cards.setOnFocusChangeListener((v, focused) -> belt.highlight());
        cards.setOnKeyListener((v, k, e) -> e.getAction() == KeyEvent.ACTION_DOWN && belt.move(k));
        cards.setOnClickListener(v -> actions.fromRow(items, belt.index));
        cards.setOnLongClickListener(v -> { actions.more(items.get(belt.index)); return true; });
    }

    private void search() { search(query, false); }

    private void search(String draft, boolean fromPhone) {
        if (searchDialog != null) { searchDialog.dismiss(); searchDialog = null; }
        LinearLayout card = box(true);
        int pad = dp(24);
        card.setPadding(pad, pad, pad, pad);

        TextView heading = style.text(20, TvStyle.TEXT, true);
        heading.setText(R.string.yt_search);
        card.addView(heading);

        TextView sub = style.text(13, TvStyle.MUTED, false);
        sub.setText(R.string.yt_input);
        sub.setPadding(0, dp(4), 0, dp(12));
        card.addView(sub);

        EditText input = new EditText(activity);
        input.setSingleLine();
        input.setHint(R.string.yt_input);
        input.setText(draft);
        input.setTextColor(TvStyle.TEXT);
        input.setHintTextColor(TvStyle.MUTED);
        input.setBackground(style.surface(TvStyle.TILE, Math.min(12, style.itemRadius()), TvStyle.GLASS_STROKE));
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(2048)});
        card.addView(input, new LinearLayout.LayoutParams(-1, -2));

        java.util.function.Consumer<String> runKeyword = term -> {
            pushOrigin();
            query = term.substring(0, Math.min(term.length(), 120));
            library.recordSearch(query);
            full = true;
            if (searchDialog != null) { searchDialog.dismiss(); searchDialog = null; }
            show(Tab.SEARCH, null, true);
        };

        Runnable submit = () -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) return;
            if (value.contains("://")) {
                try {
                    Video link = Video.link(value);
                    if (searchDialog != null) { searchDialog.dismiss(); searchDialog = null; }
                    actions.play(link);
                } catch (IllegalArgumentException bad) { input.setError(activity.getString(R.string.yt_invalid)); }
            } else {
                runKeyword.accept(value);
            }
        };

        // 最近搜索历史区域：按 OK 一键重搜，长按 OK 删除单条，右侧可一键清空
        LinearLayout historyBox = box(true);
        Runnable[] renderHistory = new Runnable[1];
        renderHistory[0] = () -> {
            historyBox.removeAllViews();
            List<String> recent = library.searchHistory();
            if (recent.isEmpty()) {
                historyBox.setVisibility(View.GONE);
                return;
            }
            historyBox.setVisibility(View.VISIBLE);
            LinearLayout head = box(false);
            head.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(-1, -2);
            headLp.topMargin = dp(14);
            headLp.bottomMargin = dp(6);
            TextView histTitle = style.text(12, TvStyle.MUTED, true);
            histTitle.setText(R.string.yt_search_history);
            head.addView(histTitle, new LinearLayout.LayoutParams(0, -2, 1));
            Button clearBtn = style.capsuleButton(activity.getString(R.string.yt_clear), () -> {
                library.clearSearchHistory();
                renderHistory[0].run();
                input.requestFocus();
            });
            clearBtn.setTextSize(11);
            clearBtn.setPadding(dp(10), dp(3), dp(10), dp(3));
            head.addView(clearBtn);
            historyBox.addView(head, headLp);

            HorizontalScrollView hScroll = new HorizontalScrollView(activity);
            hScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout chips = box(false);
            for (int i = 0; i < recent.size(); i++) {
                String term = recent.get(i);
                Button chip = style.capsuleButton(term, () -> runKeyword.accept(term));
                chip.setTextSize(13);
                chip.setPadding(dp(12), dp(5), dp(12), dp(5));
                chip.setOnLongClickListener(v -> {
                    library.removeSearch(term);
                    renderHistory[0].run();
                    input.requestFocus();
                    return true;
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                if (i > 0) lp.leftMargin = dp(8);
                chips.addView(chip, lp);
            }
            hScroll.addView(chips);
            historyBox.addView(hScroll, new LinearLayout.LayoutParams(-1, -2));
        };
        renderHistory[0].run();
        card.addView(historyBox, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout actionsRow = box(false);
        actionsRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.topMargin = dp(16);

        Button backBtn = style.capsuleButton(activity.getString(R.string.action_back), () -> {
            if (searchDialog != null) { searchDialog.dismiss(); searchDialog = null; }
        });
        Button phoneBtn = style.capsuleButton(activity.getString(R.string.yt_phone), () -> {
            if (searchDialog != null) { searchDialog.dismiss(); searchDialog = null; }
            String value = input.getText().toString();
            int version = interaction;
            actions.phone(() -> {
                if (visibleAt(version)) search(value, true);
            });
        });
        Button goBtn = style.capsuleButton(activity.getString(R.string.yt_search), submit);
        for (Button btn : new Button[]{backBtn, phoneBtn, goBtn}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = dp(8);
            actionsRow.addView(btn, lp);
        }
        card.addView(actionsRow, rowLp);

        searchDialog = TvComponents.ModalCard.show(activity, style, card, 620);
        searchDialog.setOnDismissListener(d -> { if (searchDialog == d) searchDialog = null; });
        input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            submit.run();
            return true;
        });
        if (fromPhone) phoneBtn.requestFocus();
        else input.requestFocus();
    }
}

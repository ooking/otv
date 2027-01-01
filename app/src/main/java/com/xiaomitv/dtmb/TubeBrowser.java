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
        LATER(R.string.yt_later),
        SAVED(R.string.yt_saved),
        HISTORY(R.string.yt_history),
        RELATED(R.string.yt_related),
        AUTHOR(R.string.yt_author);

        final int label;
        Tab(int label) { this.label = label; }
    }

    // Session data must not retain a browser, a view or a pending UI callback.
    static final class QuickSession {
        private Tab last;
        private final EnumMap<Tab, Position> positions = new EnumMap<>(Tab.class);
        private record Cached(Object source, TubeRowPager pager, long expires) {}
        private final EnumMap<Tab, Cached> feeds = new EnumMap<>(Tab.class);

        void clearFeeds() {
            expiry.removeCallbacksAndMessages(null);
            feeds.clear();
        }

        private TubeRowPager cached(Tab tab, Object source) {
            Cached entry = feeds.get(tab);
            if (entry == null) return null;
            if (android.os.SystemClock.elapsedRealtime() < entry.expires && entry.source.equals(source)
                    && (!entry.pager.hasMore() || entry.pager.ready())) return entry.pager;
            expiry.removeCallbacksAndMessages(entry);
            feeds.remove(tab);
            return null;
        }

        private void remember(Tab tab, Object source, TubeRowPager pager) {
            Cached entry = new Cached(source, pager, android.os.SystemClock.elapsedRealtime() + 90_000);
            Cached previous = feeds.put(tab, entry);
            if (previous != null) expiry.removeCallbacksAndMessages(previous);
            expiry.postAtTime(() -> feeds.remove(tab, entry), entry, android.os.SystemClock.uptimeMillis() + 90_000);
        }

        private final android.os.Handler expiry = new android.os.Handler(android.os.Looper.getMainLooper());
    }

    private final QuickSession quick;
    private final List<Tab> categories = new ArrayList<>();
    private List<TubeSync.Channel> following = Collections.emptyList();
    private Button quickHome;
    private TextView quickCounter;
    private HorizontalScrollView categoryStrip;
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
    private VideoGrid videoGrid;
    private TvComponents.PillBar libraryBar;
    private String libraryFilter = "all";
    private final HashMap<String, Position> libraryPositions = new HashMap<>();

    private Tab tab;
    private record Page(Tab tab, Position position, String filter, String query, String authorName, String authorId,
                        String cloudTitle, List<Video> videos, boolean likes, boolean full) {}

    private final Deque<Page> backStack = new ArrayDeque<>();
    private final EnumMap<Tab, Position> positions = new EnumMap<>(Tab.class);
    private final TubeBrowseFocus focus = new TubeBrowseFocus();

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
    private final HashMap<View, View> rowHeadings = new HashMap<>();
    private final List<Runnable> redraw = new ArrayList<>();

    TubeBrowser(Activity activity, TvStyle style, TubeLibrary library, TubeCatalog catalog,
                Actions actions, Video related, QuickSession quick) {
        this.quick = quick;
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
        return dp(42) + (isQuick() ? dp(32) : 0) + compactBodyHeight() + dp(10);
    }

    void mount(FrameLayout parent, boolean home) {
        parent.addView(container, new FrameLayout.LayoutParams(-1, -1));
        full = home;
        fullLayoutBuilt = false;
        backStack.clear();
        if (isQuick()) show(quick.last, quick.last == null ? null : quick.positions.get(quick.last), true);
        else show(related != null ? Tab.RELATED : Tab.HOME, null, true);
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            container.setTranslationY(dp(18));
            container.setAlpha(0f);
            container.animate().translationY(0f).alpha(1f).setDuration(180).start();
        }
    }

    private boolean isQuick() { return !full && related == null; }

    private Tab availableCategory(Tab requested) {
        categories.clear();
        TubeSync sync = actions.snapshot();
        following = TubeSync.following(sync == null ? Collections.emptyList() : sync.channels,
                library.list(Shelf.FOLLOWING));
        if (!continuing().isEmpty()) categories.add(Tab.CONTINUE);
        if (!following.isEmpty()) categories.add(Tab.UPDATES);
        categories.add(Tab.DISCOVER);
        if (!library.list(Shelf.LATER).isEmpty()) categories.add(Tab.LATER);
        if (!library.list(Shelf.SAVED).isEmpty()) categories.add(Tab.SAVED);
        categories.add(Tab.POPULAR);
        categories.add(Tab.LIVE);
        if (!library.list(Shelf.HISTORY).isEmpty()) categories.add(Tab.HISTORY);
        return categories.contains(requested) ? requested : categories.get(0);
    }

    // Handle the vertical axis even while a remote category has no focusable cards.
    boolean quickKey(KeyEvent event) {
        if (!isQuick() || !container.isShown()) return false;
        int key = event.getKeyCode();
        boolean tools = quickActive.hasFocus() || quickHome.hasFocus();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (!tools) return body.isFocused();
            if (down) (key == KeyEvent.KEYCODE_DPAD_LEFT ? quickActive : quickHome).requestFocus();
            return true;
        }
        if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN)
            return body.isFocused() && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER);
        if (!down || event.getRepeatCount() != 0) return true;
        interaction++;
        if (tools) {
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                body.requestFocus();
                focusContent();
            }
            return true;
        }
        int next = categories.indexOf(tab) + (key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
        if (next < 0) focusNav();
        else if (next < categories.size()) {
            Tab destination = categories.get(next);
            show(destination, quick.positions.get(destination), true);
        }
        return true;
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
        if (isQuick() && (tab == Tab.HISTORY || tab == Tab.CONTINUE)) {
            savedFocus = null;
            show(tab, quick.positions.get(tab), true);
            return;
        }
        if (isQuick()) {
            if (availableCategory(tab) != tab) { reload(); return; }
            renderCategories();
        }
        if (videoGrid == null) {
            for (Runnable draw : redraw) draw.run();
        } else {
            videoGrid.refreshVisible();
        }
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
        if (related != null || !body.isFocused()) focus.cancel();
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
        } else if (isQuick() && tab != Tab.UPDATES) {
            availableCategory(tab);
            renderCategories();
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
        if (isQuick()) {
            if (availableCategory(tab) != tab) { reload(); return; }
            renderCategories();
        }
        boolean affected = switch (tab) {
            case SAVED -> changed == null || changed == Shelf.SAVED;
            case LATER -> changed == null || changed == Shelf.LATER;
            case HISTORY -> changed == null || changed == Shelf.HISTORY;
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
            case UPDATES -> subscriptions();
            default -> {
                if (full) openDestination(next);
                else show(next, null, true);
            }
        }
    }

    private String regionName(String code) {
        if (code.isEmpty()) return activity.getString(R.string.yt_region_default);
        return new java.util.Locale("", code).getDisplayCountry(activity.getResources().getConfiguration().getLocales().get(0));
    }

    private void chooseRegion() {
        List<String> codes = new ArrayList<>();
        for (var country : org.schabi.newpipe.extractor.ServiceList.YouTube.getSupportedCountries())
            if (country.getCountryCode().matches("[A-Z]{2}")) codes.add(country.getCountryCode());
        java.text.Collator order = java.text.Collator.getInstance(activity.getResources().getConfiguration().getLocales().get(0));
        codes.sort(java.util.Comparator.comparing(this::regionName, order));
        codes.add(0, "");
        List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
        for (String code : codes) {
            options.add(new TvComponents.ChoiceSheet.Option(regionName(code), code.equals(library.region()), () -> {
                library.region(code);
                if (tab == Tab.HOME || tab == Tab.DISCOVER || tab == Tab.POPULAR) reload();
            }));
        }
        TvComponents.ChoiceSheet.show(activity, style, activity.getString(R.string.yt_region),
                activity.getString(R.string.yt_region_hint), options, codes.indexOf(library.region()));
    }

    private void openMoreTools() { openMoreTools(0); }

    private void openMoreTools(int selected) {
        if (!container.isShown()) return;
        List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
        options.add(new TvComponents.ChoiceSheet.Option(
                activity.getString(R.string.yt_route), false, () -> actions.routes(this::openMoreTools)));
        options.add(new TvComponents.ChoiceSheet.Option(
                activity.getString(R.string.yt_phone), false, () -> actions.phone(() -> openMoreTools(1))));
        options.add(new TvComponents.ChoiceSheet.Option(activity.getString(R.string.yt_region),
                regionName(library.region()), false, this::chooseRegion));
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
        if (isQuick()) {
            quickCounter = text("", 12, TvStyle.MUTED);
            quickCounter.setPadding(dp(12), 0, 0, 0);
            controls.addView(quickCounter);
            TextView hint = text(activity.getString(R.string.yt_quick_hint), 12, TvStyle.MUTED);
            hint.setGravity(Gravity.CENTER);
            controls.addView(hint, new LinearLayout.LayoutParams(0, -2, 1));
            quickActive = style.capsuleButton(label(Tab.SEARCH), this::search);
            quickHome = style.capsuleButton(label(Tab.HOME) + " ›", this::home);
            for (Button tool : new Button[]{quickActive, quickHome}) {
                tool.setTextSize(13);
                tool.setPadding(dp(12), 0, dp(12), 0);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
                lp.leftMargin = dp(8);
                controls.addView(tool, lp);
            }
        } else {
            addRelatedTabs(controls);
        }
        sheet.addView(controls, new LinearLayout.LayoutParams(-1, dp(42)));
        if (isQuick()) addCategoryStrip(sheet);
        body = box(true);
        sheet.addView(body, new LinearLayout.LayoutParams(-1, compactBodyHeight()));
        container.addView(sheet, new FrameLayout.LayoutParams(-1, -1));
    }

    private void addRelatedTabs(LinearLayout controls) {
        for (Tab item : RELATED_TABS) {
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
    }

    private void addCategoryStrip(LinearLayout sheet) {
        categoryStrip = new HorizontalScrollView(activity);
        categoryStrip.setFocusable(false);
        categoryStrip.setHorizontalScrollBarEnabled(false);
        categoryStrip.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sheet.addView(categoryStrip, new LinearLayout.LayoutParams(-1, dp(32)));
        renderCategories();
    }

    private void renderCategories() {
        categoryStrip.removeAllViews();
        LinearLayout labels = box(false);
        labels.setGravity(Gravity.CENTER_VERTICAL);
        categoryStrip.addView(labels, new FrameLayout.LayoutParams(-2, -1));
        for (Tab category : categories) {
            boolean selected = category == tab;
            TextView label = text(label(category), 14, selected ? TvStyle.TEXT : TvStyle.MUTED);
            label.setPadding(dp(12), dp(3), dp(12), dp(3));
            labels.addView(label);
            if (selected) {
                label.setBackground(style.chipSurface());
                HorizontalScrollView strip = categoryStrip;
                label.post(() -> strip.scrollTo(Math.max(0, label.getLeft()
                        - (strip.getWidth() - label.getWidth()) / 2), 0));
            }
        }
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
        if (isQuick()) {
            Tab available = availableCategory(next);
            if (available != next) restore = quick.positions.get(available);
            next = available;
            quick.last = next;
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
        rowHeadings.clear();
        redraw.clear();
        videoGrid = null;
        libraryBar = null;

        catalog.clearCovers();

        if (full) {
            ensureFullLayout();
            body.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);
            contentScroll.setOnScrollChangeListener(null);
            body.removeAllViews();
            contentScroll.scrollTo(0, 0);
            navRail.setActive(railKeyFor(tab));
            if (!enter && !navRail.hasFocus()) navRail.focusActive();
        } else {
            buildCompactLayout();
            if (isQuick()) body.setFocusable(true);
            if (isQuick() && enter) {
                body.requestFocus();
            } else if (quickActive != null) quickActive.requestFocus();
        }

        switch (tab) {
            case LIBRARY -> renderLibrary();
            case CONTINUE -> {
                List<Video> videos = continuing();
                if (videos.isEmpty()) message(R.string.yt_empty);
                else row(label(Tab.CONTINUE), videos);
            }
            case SAVED -> row(label(tab), library.list(Shelf.SAVED));
            case LATER -> row(label(tab), library.list(Shelf.LATER));
            case HISTORY -> row(label(tab), library.list(Shelf.HISTORY));
            case UPDATES -> {
                if (isQuick()) quickSubscriptions(request);
                else subscriptionPage(request, restore);
            }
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
                else grid(cloudTitle, cloudVideos);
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

    void subscriptions() { openDestination(Tab.UPDATES); }

    private void subscriptionPage(int request, Position restore) {
        TubeSync synced = actions.snapshot();
        List<TubeSync.Channel> following = TubeSync.following(
                synced == null ? Collections.emptyList() : synced.channels, library.list(Shelf.FOLLOWING));
        LinearLayout top = box(false);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(6), dp(4), dp(8), dp(10));
        top.addView(text(label(Tab.UPDATES) + "  ·  " + following.size(), 22, TvStyle.TEXT),
                new LinearLayout.LayoutParams(0,-2,1));
        if (following.size() > 8)
            top.addView(text(activity.getString(R.string.yt_jump_channel),13,TvStyle.MUTED));
        body.addView(top);
        if (synced != null && synced.channels.size() >= 1000)
            body.addView(text(activity.getString(R.string.yt_subscription_limit),13,TvStyle.MUTED));
        if (following.isEmpty()) {
            message(R.string.yt_no_subs_hint);
            contentAction(R.string.yt_account, actions::account);
            contentAction(R.string.yt_search, this::search);
            return;
        }
        int initial = 0;
        if (restore != null) {
            for (int i = 0; i < following.size(); i++)
                if (following.get(i).id().equals(restore.id())) initial = i;
        }
        new SubscriptionRows(request, following).start(initial);
    }

    // Only keep artwork and video views near the remote's current position.
    private final class SubscriptionRows {
        final int request;
        final List<TubeSync.Channel> channels;
        final List<LinearLayout> groups = new ArrayList<>();
        final int height = compactBodyHeight() + dp(68);
        int center = -1;
        Button discover;

        SubscriptionRows(int request, List<TubeSync.Channel> channels) {
            this.request = request;
            this.channels = channels;
        }

        void start(int initial) {
            around(initial);
            if (channels.size() < 3) {
                discover = style.capsuleButton(activity.getString(R.string.yt_add_subs), TubeBrowser.this::search);
                discover.setOnKeyListener((v,k,e) -> {
                    if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (k == KeyEvent.KEYCODE_DPAD_UP) return rows.get(rows.size()-1).requestFocus();
                    if (k == KeyEvent.KEYCODE_DPAD_LEFT) { focusNav(); return true; }
                    return false;
                });
                body.addView(discover);
            }
            contentScroll.setOnScrollChangeListener((v,x,y,oldX,oldY) -> {
                if (request != revision) return;
                int first=Math.min(channels.size()-1, Math.max(0,y / height));
                if (!body.hasFocus() || Math.abs(first-center)>2) around(first);
            });
        }

        void jump(int current, int start, int end) {
            if (request != revision) return;
            List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
            int step = end-start > 30 ? (end-start+19)/20 : 1;
            for (int i=start; i<end; i+=step) {
                int from=i, to=Math.min(i+step,end);
                String name=channels.get(from).title();
                if (to>from+1) name+="  …  "+channels.get(to-1).title();
                options.add(new TvComponents.ChoiceSheet.Option(name,current>=from && current<to,()->{
                    if (request!=revision) return;
                    if (to>from+1) jump(current,from,to);
                    else {
                        around(from);
                        groups.get(from).requestFocus();
                        groups.get(from).post(()->{
                            if (request==revision) contentScroll.scrollTo(0,groups.get(from).getTop()-dp(12));
                        });
                    }
                }));
            }
            TvComponents.ChoiceSheet.show(activity,style,label(Tab.UPDATES),"",options,
                    current>=start && current<end ? (current-start)/step : 0);
        }

        void placeholder(int pos, LinearLayout group) {
            group.removeAllViews();
            group.setOnKeyListener(null);
            group.setOnClickListener(null);
            group.setOnLongClickListener(null);
            group.setOnFocusChangeListener((v,has) -> {
                if (!has || request != revision) return;
                around(pos);
                focus.header(v, channels.get(pos).id());
            });
        }

        void around(int index) {
            if (request != revision || index == center) return;
            int last = Math.min(channels.size()-1, index+3);
            while (groups.size() <= last) {
                LinearLayout group = box(true);
                group.setFocusable(true);
                group.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);
                int pos = groups.size();
                placeholder(pos,group);
                focus.registerHeader(group, channels.get(pos).id());
                groups.add(group);
                rows.add(group);
                body.addView(group, new LinearLayout.LayoutParams(-1, height));
            }
            for (int i = Math.max(0, center-2); i <= center+3 && i < groups.size(); i++) {
                if (i < index-2 || i > last) placeholder(i, groups.get(i));
            }
            center = index;
            for (int i = Math.max(0,index-2); i <= last; i++)
                if (groups.get(i).getChildCount() == 0) bind(i, groups.get(i));
        }

        void bind(int index, LinearLayout group) {
            TubeSync.Channel channel = channels.get(index);
            LinearLayout heading = box(false);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.setPadding(dp(6),dp(3),dp(12),dp(3));
            FrameLayout icon = new FrameLayout(activity);
            icon.setBackground(style.surface(0xff394252,22,Color.TRANSPARENT));
            icon.setClipToOutline(true);
            String name = channel.title().isEmpty() ? channel.id() : channel.title();
            TextView initial = text(name.substring(0,name.offsetByCodePoints(0,1)),17,Color.WHITE);
            initial.setGravity(Gravity.CENTER);
            icon.addView(initial);
            ImageView avatar = new ImageView(activity);
            avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
            icon.addView(avatar);
            heading.addView(icon,new LinearLayout.LayoutParams(dp(38),dp(38)));
            TextView title = text(name,17,TvStyle.TEXT);
            title.setPadding(dp(10),0,dp(8),0);
            heading.addView(title,new LinearLayout.LayoutParams(0,-2,1));
            heading.addView(text((index+1)+" / "+channels.size()+"     "+activity.getString(R.string.yt_all_uploads),12,TvStyle.TEXT));
            group.addView(heading,new LinearLayout.LayoutParams(-1,dp(48)));
            LinearLayout cards = box(false);
            group.addView(cards,new LinearLayout.LayoutParams(-1,-2));
            cards.addView(text(activity.getString(R.string.usage_loading),13,TvStyle.MUTED));
            class Selection {
                int col = -1;
                List<Video> videos = Collections.emptyList();
                boolean active() { return request == revision && heading.getParent() == group; }
                void highlight() {
                    boolean selected = group.hasFocus();
                    heading.setBackground(style.surface(selected && col < 0 ? 0xff37455b : Color.TRANSPARENT,
                            12, selected && col < 0 ? Color.WHITE : Color.TRANSPARENT, 2f));
                    group.setContentDescription(col < 0 ? name : videos.get(col).title());
                    for (int i=0; i<videos.size(); i++)
                        applyTileFocus((LinearLayout)cards.getChildAt(i),selected && col==i);
                }
                void preview() {
                    if (!active()) return;
                    catalog.avatar(avatar,channel.avatar());
                    catalog.preview(channel.id(),name,page -> {
                        if (!active()) return;
                        cards.removeAllViews();
                        if (page == null || page.videos().isEmpty()) {
                            cards.addView(text(activity.getString(page == null ? R.string.yt_preview_error
                                    : R.string.yt_no_uploads),13,TvStyle.MUTED));
                            return;
                        }
                        videos = page.videos();
                        if (channel.avatar().isEmpty()) catalog.avatar(avatar,videos.get(0).avatar());
                        for (int i=0; i<videos.size(); i++) {
                            int selected=i;
                            LinearLayout tile=videoCard(videos.get(i));
                            tile.setOnClickListener(v -> actions.fromRow(videos,selected));
                            cards.addView(tile,new LinearLayout.LayoutParams(cardWidth,-2));
                        }
                        highlight();
                    });
                }
                boolean move(int key) {
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (col == -1) focusNav(); else { col--; highlight(); }
                    } else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (col+1 < videos.size()) { col++; highlight(); }
                    } else if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
                        int next = index + (key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                        if (next >= 0 && next < groups.size()) groups.get(next).requestFocus();
                        else if (next == channels.size() && discover != null) discover.requestFocus();
                    } else return false;
                    return true;
                }
            }
            Selection selection = new Selection();
            group.setOnFocusChangeListener((v,has) -> {
                if (has) {
                    around(index);
                    focus.header(group,channel.id());
                    group.requestRectangleOnScreen(new android.graphics.Rect(0,0,group.getWidth(),height),false);
                } else selection.col = -1;
                selection.highlight();
            });
            group.setOnKeyListener((v,key,e)->e.getAction()==KeyEvent.ACTION_DOWN && selection.move(key));
            heading.setOnClickListener(v -> author(name,channel.id()));
            group.setOnClickListener(v -> {
                if (selection.col < 0) author(name,channel.id());
                else actions.fromRow(selection.videos,selection.col);
            });
            group.setOnLongClickListener(v -> {
                if (selection.col < 0) {
                    if (channels.size()<=8) return false;
                    jump(index,0,channels.size());
                } else actions.more(selection.videos.get(selection.col));
                return true;
            });
            selection.highlight();
            group.postDelayed(selection::preview,120);
        }
    }

    private void quickSubscriptions(int request) {
        TubeQuickSubscriptions cached = (TubeQuickSubscriptions) quick.cached(tab, following);
        if (cached != null) {
            row(label(tab), cached.items, cached);
            return;
        }
        loadSubscriptions(request, new TubeQuickSubscriptions(catalog, following));
    }

    private void loadSubscriptions(int request, TubeQuickSubscriptions pager) {
        beginLoad();
        container.postDelayed(() -> {
            if (request != revision) return;
            pager.next(success -> {
                if (request != revision) return;
                endLoad();
                if (!success) retry();
                else if (!pager.items.isEmpty()) {
                    quick.remember(tab, following, pager);
                    row(label(tab), pager.items, pager);
                } else if (pager.hasMore()) {
                    contentAction(R.string.yt_page_next, () -> {
                        body.removeView(focus.action());
                        focus.reset(null, true);
                        body.requestFocus();
                        loadSubscriptions(request, pager);
                    });
                } else message(R.string.yt_no_uploads);
                resolveFocus();
            });
        }, 180);
    }

    private void load(int request, String title, String keywords, String owner, Feed feed) {
        String region = tab == Tab.DISCOVER || tab == Tab.HOME || tab == Tab.POPULAR ? library.region() : "";
        TubeCatalog.Query source = new TubeCatalog.Query(keywords, owner, feed, region);
        if (isQuick()) {
            TubeFeedPager cached = (TubeFeedPager) quick.cached(tab, source);
            if (cached != null) {
                row(title, cached.items, cached);
                return;
            }
        }
        beginLoad();
        // Cached pagers outlive the overlay. Guard their UI callbacks independently.
        TubeFeedPager pager = new TubeFeedPager(catalog, source, related == null ? "" : related.id(),
                isQuick() ? () -> true : () -> request == revision);
        Runnable fetch = () -> {
            if (request != revision) return;
            pager.next(success -> {
                if (request != revision) return;
                endLoad();
                if (feed == Feed.POPULAR && (!success || pager.items.isEmpty())) {
                    if (tab != Tab.HOME) load(request, title, activity.getString(R.string.yt_trend_query), "", Feed.SEARCH);
                } else if (!success) {
                    retry();
                } else if (pager.items.isEmpty()) {
                    message(tab == Tab.AUTHOR ? R.string.yt_no_uploads : R.string.yt_empty);
                } else if (full && tab != Tab.HOME) {
                    grid(title, pager.items, pager);
                } else {
                    if (isQuick()) quick.remember(tab, source, pager);
                    row(title, pager.items, pager);
                }
                resolveFocus();
            });
        };
        if (isQuick()) container.postDelayed(fetch, 180);
        else fetch.run();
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
        return null;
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

    private void revealRow(View target, int margin, boolean immediate) {
        // 标题和首行是 body 下的相邻视图，按实际布局计算标题在行内的相对位置。
        View heading = rowHeadings.get(target);
        int top = -margin;
        if (heading != null) {
            int headingTop = heading.getTop() == body.getPaddingTop() ? 0 : heading.getTop();
            top = headingTop - target.getTop();
        }
        target.requestRectangleOnScreen(new android.graphics.Rect(
                0, top, target.getWidth(), target.getHeight() + margin), immediate);
    }

    private void restoreScroll(View target, int scrollY) {
        int version = interaction;
        Runnable restore = () -> {
            if (!visibleAt(version) || !target.hasFocus()) return;
            contentScroll.scrollTo(0, scrollY);
            revealRow(target, 0, true);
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
        if (seconds > 0 && !v.duration().isEmpty()) {
            int total = 0;
            try {
                for (String n : v.duration().split(":")) total = total * 60 + Integer.parseInt(n);
            } catch (NumberFormatException ignored) { total = 0; }
            if (total > 0) {
                if (isQuick() && tab == Tab.CONTINUE && total > seconds)
                    badge = activity.getString(R.string.yt_quick_remaining, TubeControls.time(total - seconds));
                View progress = new View(activity);
                progress.setBackgroundColor(0xffff2442);
                int length = (int) ((cardWidth - dp(12)) * Math.min(1f, (float) seconds / total));
                cover.addView(progress, new FrameLayout.LayoutParams(length, dp(3), Gravity.BOTTOM | Gravity.START));
            }
        }
        if (!badge.isEmpty()) {
            TextView stamp = text(badge, 11, Color.WHITE);
            stamp.setFontFeatureSettings("tnum");
            stamp.setBackground(style.surface(v.live() ? 0xffe11d38 : 0xd006080d, 6, Color.TRANSPARENT));
            stamp.setPadding(dp(6), dp(2), dp(6), dp(2));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            lp.setMargins(0, 0, dp(7), dp(7));
            cover.addView(stamp, lp);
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
        LinearLayout metadata = box(false);
        metadata.addView(by, new LinearLayout.LayoutParams(0, -2, 1));
        String date = TubeDates.label(v.published(), System.currentTimeMillis(), java.time.ZoneId.systemDefault(),
                activity.getResources().getConfiguration().getLocales().get(0));
        if (!date.isEmpty()) {
            TextView stamp = text(date, 11, TvStyle.MUTED);
            stamp.setPadding(dp(4), dp(3), dp(2), 0);
            metadata.addView(stamp);
        }
        tile.addView(metadata);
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

    /** Keep lightweight focus targets for navigation, and bind cards only around the viewport. */
    private final class VideoGrid {
        final String title;
        final List<Video> items;
        final TubeFeedPager pager;
        final int[] column;
        final TextView counter;
        Button retryPage;
        int selected, center = -1;

        VideoGrid(String title, List<Video> items, TubeFeedPager pager) {
            this.title = title;
            this.items = items;
            this.pager = pager;
            column = new int[]{Math.max(0, focus.indexFor(title, items)) % 4};
            counter = gridHeading(title, items.size());
        }

        void append(int before) {
            int last = rows.size() - 1;
            if (before % 4 != 0 && items.size() > before && last <= center + 4) redraw.get(last).run();
            gridRows(title, items, counter, column, ((before + 3) / 4) * 4);
            updateCounter();
            near(Math.max(0, center));
        }

        void updateCounter() {
            counter.setText((selected + 1) + " / " + items.size() + (pager != null && pager.hasMore() ? "+" : ""));
        }

        void refreshVisible() {
            for (int i = Math.max(0, center - 3); i <= center + 4 && i < rows.size(); i++) {
                redraw.get(i).run();
            }
        }

        void onScroll(int y) {
            // Use actual bounds so header heights and font scaling cannot accumulate position errors.
            int low = 0, high = rows.size() - 1;
            if (high < 0 || !rows.get(high).isLaidOut()) return;
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (rows.get(mid).getBottom() <= y) low = mid + 1;
                else high = mid;
            }
            if (!body.hasFocus() || Math.abs(low - center) > 3) near(low);
        }

        void near(int row) {
            if (center != row) {
                for (int i = Math.max(0, center - 3); i <= center + 4 && i < rows.size(); i++) {
                    if (i < row - 3 || i > row + 4) ((LinearLayout) rows.get(i)).removeAllViews();
                }
                center = row;
            }
            for (int i = Math.max(0, row - 3); i <= row + 4 && i < rows.size(); i++) {
                if (((LinearLayout) rows.get(i)).getChildCount() == 0) redraw.get(i).run();
            }
            if (row >= rows.size() - 3 && retryPage == null) next();
        }

        void next() {
            if (pager == null || !pager.ready()) return;
            if (retryPage != null) {
                if (retryPage.hasFocus()) rows.get(rows.size() - 1).requestFocus();
                body.removeView(retryPage);
                retryPage = null;
            }
            int before = items.size();
            beginLoad();
            pager.next(success -> {
                endLoad();
                if (success) {
                    append(before);
                } else {
                    retryPage = style.capsuleButton(activity.getString(R.string.yt_next_error), this::next);
                    retryPage.setOnKeyListener((v, k, e) -> e.getAction() == KeyEvent.ACTION_DOWN
                            && k == KeyEvent.KEYCODE_DPAD_UP && rows.get(rows.size() - 1).requestFocus());
                    body.addView(retryPage);
                }
                resolveFocus();
            });
        }
    }

    private TextView gridHeading(String title, int size) {
        LinearLayout header = box(false);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(6), dp(10), dp(6), dp(8));
        TextView heading = text(title, 20, TvStyle.TEXT);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        TextView counter = text("1 / " + size, 12, TvStyle.MUTED);
        counter.setFontFeatureSettings("tnum");
        header.addView(counter);
        body.addView(header);

        return counter;
    }

    private void grid(String title, List<Video> items) {
        grid(title, items, null);
    }

    private void grid(String title, List<Video> items, TubeFeedPager pager) {
        videoGrid = new VideoGrid(title, items, pager);
        videoGrid.append(0);
        contentScroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            if (videoGrid != null) videoGrid.onScroll(y);
        });
    }

    private void gridRows(String title,List<Video> items,TextView counter,int[] sharedCol,int first) {
        int restoreIndex = focus.indexFor(title,items);
        for (int start = first; start < items.size(); start += 4) {
            int base = start;

            int rowIndex = rows.size();
            LinearLayout cards = box(false);
            cards.setFocusable(true);
            cards.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (start > 0) rowLp.topMargin = dp(8);
            body.addView(cards, rowLp);
            if (base == 0) rowHeadings.put(cards, (View) counter.getParent());
            rows.add(cards);
            if (restoreIndex >= base && restoreIndex < base + 4) focus.registerRow(cards);

            class GridRow {
                int count() { return Math.min(4,items.size()-base); }
                int col;
                void draw() {
                    cards.removeAllViews();
                    for (int i = 0; i < count(); i++) {
                        cards.addView(videoCard(items.get(base + i)), new LinearLayout.LayoutParams(cardWidth, -2));
                    }
                    highlight();
                }
                void highlight() {
                    col = Math.max(0, Math.min(count() - 1, col));
                    boolean focusedRow = cards.hasFocus();
                    int global = base + col;
                    cards.setContentDescription(items.get(global).title());
                    if (focusedRow) {
                        focus.video(cards, title, items.get(global), global, rowIndex, base);
                        videoGrid.selected = global;
                        videoGrid.updateCounter();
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
                        if (col + 1 < count()) {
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

                        return true;
                    }
                    if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                        sharedCol[0] = col;
                        if (rowIndex + 1 < rows.size()) return rows.get(rowIndex + 1).requestFocus();
                        if (videoGrid.retryPage != null) return videoGrid.retryPage.requestFocus();
                        return true;
                    }
                    return false;
                }
            }

            GridRow gridRow = new GridRow();
            redraw.add(gridRow::draw);
            cards.setMinimumHeight(compactBodyHeight());
            cards.setOnFocusChangeListener((v, focus) -> {
                if (focus) {
                    videoGrid.near(rowIndex);
                    gridRow.col = Math.min(sharedCol[0], gridRow.count() - 1);
                    revealRow(cards, dp(24), false);
                }
                gridRow.highlight();
            });
            cards.setOnKeyListener((v, k, e) -> e.getAction() == KeyEvent.ACTION_DOWN && gridRow.move(k));
            cards.setOnClickListener(v -> actions.fromRow(items, base + gridRow.col));
            cards.setOnLongClickListener(v -> { actions.more(items.get(base + gridRow.col)); return true; });
        }
    }

    private void row(String title, List<Video> items) {
        row(title, items, null);
    }

    private void row(String title, List<Video> items, TubeRowPager pager) {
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
        TextView positionCounter = isQuick() ? quickCounter : counter;
        int rowIndex = rows.size();
        LinearLayout cards = box(false);
        cards.setFocusable(true);
        cards.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);
        body.addView(cards, new LinearLayout.LayoutParams(-1, -2));
        if (counter != null) rowHeadings.put(cards, (View) counter.getParent());
        rows.add(cards);

        int restoreIndex = focus.indexFor(title, items);
        if (restoreIndex >= 0) focus.registerRow(cards);
        class Belt {
            int index = Math.max(0, restoreIndex);
            int offset = focus.offsetFor(restoreIndex, items.size());

            void prefetch() {
                if (pager == null || !pager.ready() || index < items.size() - 4) return;
                int before = items.size();
                int request = revision;
                pager.next(success -> {
                    if (request != revision || !success) return; // Another right press retries from the same cursor.
                    if (before < offset + 4 && items.size() > before) draw();
                    else highlight();
                });
            }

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
                if (rowFocused) {
                    focus.video(cards, title, items.get(index), index, rowIndex, offset);
                    if (isQuick()) quick.positions.put(tab, focus.save(null));
                }
                if (positionCounter != null) {
                    positionCounter.setText((index + 1) + " / " + items.size() + (pager != null && pager.hasMore() ? "+" : ""));
                    positionCounter.setTextColor(rowFocused ? TvStyle.TEXT : TvStyle.MUTED);
                }
                for (int i = 0; i < cards.getChildCount(); i++) {
                    applyTileFocus((LinearLayout) cards.getChildAt(i), rowFocused && i + offset == index);
                }
            }

            boolean move(int k) {
                if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (index == 0 && (full || isQuick()) && k == KeyEvent.KEYCODE_DPAD_LEFT) {
                        focusNav();
                        return true;
                    }
                    index = Math.max(0, Math.min(items.size() - 1, index + (k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1)));
                    int old = offset;
                    offset = Math.max(index - 3, Math.min(offset, index));
                    if (offset != old) draw(); else highlight();
                    if (k == KeyEvent.KEYCODE_DPAD_RIGHT) prefetch();
                    return true;
                }
                if (tab == Tab.HOME && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN))
                    return moveHome(cards, k);
                if (k == KeyEvent.KEYCODE_DPAD_UP) {
                    if (rowIndex > 0) return rows.get(rowIndex - 1).requestFocus();
                    if (tab == Tab.LIBRARY && full && libraryBar != null) return focusLibraryFilter();

                    if (full) return true;
                    focusNav();
                    return true;
                }
                if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (rowIndex + 1 < rows.size()) return rows.get(rowIndex + 1).requestFocus();

                    return true;
                }
                return false;
            }
        }

        Belt belt = new Belt();
        redraw.add(belt::draw);
        belt.draw();
        cards.setOnFocusChangeListener((v, focused) -> {
            if (focused && full && positionCounter != null) revealRow(v, 0, false);
            belt.highlight();
            if (focused && !(pager instanceof TubeQuickSubscriptions)) belt.prefetch();
        });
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

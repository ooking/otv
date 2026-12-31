package com.xiaomitv.dtmb;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import okhttp3.HttpUrl;

final class IptvCatalog {
    static final int MAX_PLAYLIST = 4 * 1024 * 1024;
    record Draft(long id, boolean proxy, String name, String url, String guide, boolean http) {
        @Override public String toString() { return name; }
    }
    record Preview(Draft draft, JSONObject config, byte[] data, Playlist list, int count) {
        @Override public String toString() { return draft.name(); }
    }
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final IptvStore store;
    private final StartupChannelCache cache;
    private boolean loading;
    private long priorityTarget = -1;
    final IptvNetwork network;
    final GuideSources sources;
    private final Runnable changed;
    private final Handler handler;
    private final SharedPreferences prefs;
    private final ProgramGuide guide;
    private final Consumer<Integer> message;
    private Runnable updateListener;
    private final Set<Long> updating = new HashSet<>();
    private volatile boolean closed;
    private boolean active;
    private List<IptvStore.Feed> feeds = Collections.emptyList();
    boolean ready;

    IptvCatalog(Context context, SharedPreferences prefs, Handler handler, ProgramGuide guide,
                Runnable changed, Consumer<Integer> message) {
        store = new IptvStore(context);
        cache = new StartupChannelCache(context, store);
        network = new IptvNetwork(context, prefs);
        this.prefs = prefs;
        this.handler = handler;
        this.guide = guide;
        this.changed = changed;
        this.message = message;
        sources = new GuideSources(prefs,store,network,handler,worker,guide);
    }

    List<IptvStore.Feed> feeds() { return feeds; }
    IptvStore.Feed feed(long id) {
        for (IptvStore.Feed feed : feeds) if (feed.id() == id) return feed;
        return null;
    }

    boolean canRestore(long target) {
        return ready || (target != -1 && priorityTarget == target
                && (!prefs.getBoolean("proxy_enabled", false) || network.activeProfile() != null));
    }

    TvListings.Channel startupChannel(long target) {
        for (var feed : feeds) {
            if (feed.proxy() || !feed.enabled()) continue;
            var channel = ChannelEdits.forStartup(feed.channels(), target, prefs);
            if (channel != null) return channel;
        }
        return null;
    }

    void remember(TvListings.Channel target) {
        if (!ready || closed) return;
        IptvStore.Feed feed = target != null && target.iptv() && !target.youtube() ? feed(target.feed()) : null;
        long id = target == null ? -1 : target.id();
        worker.execute(() -> cache.save(id, feed));
    }

    void start(long target, StartupTrace trace) {
        active = true;
        if (ready) {
            schedule();
            return;
        }
        if (loading) return;
        loading = true;
        worker.execute(() -> {
            long started = StartupTrace.now();
            IptvStore.Priority priority = null;
            if (target >= IptvStore.CHANNEL_BIT) {
                try {
                    var first = store.priority(target, prefs, cache);
                    priority = first;
                    post(() -> {
                        trace.duration(first.partialFeed() == -1 ? "priority_feed" : "channel_cache", started);
                        priorityTarget = target;
                        feeds = first.feeds();
                        network.setFeeds(feeds);
                        changed.run();
                    });
                } catch (Exception ignored) {
                    // A fast path failure must not prevent normal startup.
                }
            }
            List<IptvStore.Feed> snapshot;
            try { snapshot = store.load(priority); }
            catch (Exception error) {
                post(() -> {
                    loading = false;
                    priorityTarget = -1;
                    feeds = Collections.emptyList();
                    network.setFeeds(feeds);
                    ready = true;
                    trace.duration("catalog_error", started);
                    changed.run();
                    message.accept(R.string.ip_read_error);
                });
                return;
            }
            trace.duration("catalog_read", started);
            // Optional presets must never prevent access to existing subscriptions.
            try { store.addDefaults(snapshot,prefs); }
            catch (Exception error) { post(() -> message.accept(R.string.ip_read_error)); }
            publish(snapshot,0);
        });
    }

    private final Runnable poll = this::schedule;
    private boolean autoUpdating;

    private void schedule() {
        handler.removeCallbacks(poll);
        if (!active || closed) return;
        long now = System.currentTimeMillis();
        for (IptvStore.Feed f : feeds) {
            // Queue only one automatic download so phone edits can run between subscriptions.
            if (autoUpdating) break;
            if (!updating.contains(f.id()) && f.enabled() && f.hours() > 0
                    && now - f.updated() >= f.hours() * 3600000L
                    && now - prefs.getLong("attempt_" + f.id(), 0) >= 1800000L) {
                autoUpdating = true;
                update(f,false,ok -> {
                    autoUpdating = false;
                    schedule();
                });
                break;
            }
        }
        sources.refreshDue();
        handler.postDelayed(poll, 15 * 60000L);
    }

    void pause() {
        active = false;
        handler.removeCallbacks(poll);
    }

    void close() {
        pause();
        closed = true;
        sources.close();
        network.close();
        worker.execute(store::close);
        worker.shutdown();
    }

    private void post(Runnable action) { handler.post(() -> { if (!closed) action.run(); }); }

    void change(long id, String column, int value) {
        change(id, column, value, ok -> {});
    }

    void change(long id, String column, int value, Consumer<Boolean> done) {
        worker.execute(() -> {
            try {
                store.change(id, column, value);
                if ("delete".equals(column)) network.latency.clear(id);
                publish(store.load(), 0);
                post(() -> done.accept(true));
            } catch (Exception failure) {
                post(() -> { done.accept(false); message.accept(R.string.ip_read_error); });
            }
        });
    }

    private Preview fetch(Draft draft) throws Exception {
        HttpUrl url = HttpUrl.get(draft.url());
        IptvNetwork.checkUrl(url, false);
        if (!draft.guide().isEmpty()) IptvNetwork.checkUrl(HttpUrl.get(draft.guide()), false);
        IptvNetwork.Download result = network.download(url.toString(),
                draft.proxy() ? IptvNetwork.MAX_PROFILE : MAX_PLAYLIST,
                draft.proxy() ? Collections.singletonList(IptvNetwork.DIRECT)
                        : network.routes(draft.id(), 0), draft.proxy());
        JSONObject config = new JSONObject().put("url", draft.url()).put("name", draft.name())
                .put("http", draft.http()).put("base", result.base().toString());
        int count;
        Playlist list = null;
        if (draft.proxy()) {
            JSONArray names = network.nodes(result.data());
            config.put("nodes", names);
            count = names.length();
        } else {
            list = Playlist.parse(new String(result.data(), StandardCharsets.UTF_8), result.base(), draft.http());
            config.put("epg", draft.guide().isEmpty() ? list.guide() : draft.guide());
            config.put("custom", !draft.guide().isEmpty());
            count = list.entries().size();
        }
        return new Preview(draft, config, result.data(), list, count);
    }

    void preview(Draft draft, Consumer<Preview> result) {
        worker.execute(() -> {
            try {
                Preview preview = fetch(draft);
                post(() -> result.accept(preview));
            } catch (Exception failure) { post(() -> result.accept(null)); }
        });
    }

    void confirm(Preview preview) { confirm(preview, ok -> {}); }

    void confirm(Preview preview, Consumer<Boolean> done) {
        if (!updating.add(preview.draft().id())) { done.accept(false); return; }
        notifyUpdateState();
        worker.execute(() -> save(preview, true, done));
    }

    void onUpdateState(Runnable listener) { updateListener = listener; }

    private void notifyUpdateState() {
        if (updateListener != null) updateListener.run();
    }

    boolean updating(long id) { return updating.contains(id); }
    boolean updateFailed(long id) { return prefs.getBoolean("failed_" + id, false); }

    void update(IptvStore.Feed f, boolean notify) { update(f, notify, ok -> {}); }

    void update(IptvStore.Feed f, boolean notify, Consumer<Boolean> done) {
        if (!updating.add(f.id())) { done.accept(false); return; }
        notifyUpdateState();
        prefs.edit().putLong("attempt_" + f.id(), System.currentTimeMillis()).apply();
        worker.execute(() -> {
            if (closed) return;
            try {
                save(fetch(new Draft(f.id(), f.proxy(), f.name(), f.url(),
                        f.customGuide() ? f.guide() : "", f.http())), notify, done);
            } catch (Exception failure) { failed(f.id(), notify, done); }
        });
    }

    private void failed(long id, boolean notify, Consumer<Boolean> done) {
        post(() -> {
            updating.remove(id);
            prefs.edit().putBoolean("failed_" + id, true).apply();
            notifyUpdateState();
            done.accept(false);
            if (notify) message.accept(R.string.ip_update_failed);
        });
    }

    private void save(Preview preview, boolean notify, Consumer<Boolean> done) {
        if (closed) return;
        Draft draft = preview.draft();
        try {
            long id = store.save(draft.id(), preview.config(), preview.data(), preview.list());
            if (draft.proxy() && draft.id() == 0) post(() -> {
                if (network.activeProfile() == null)
                    prefs.edit().putLong("proxy_profile", id).putBoolean("proxy_enabled", true).apply();
            });
            publish(store.load(), id);
            post(() -> {
                updating.remove(draft.id());
                done.accept(true);
                if (notify) message.accept(R.string.ip_saved);
            });
        } catch (Exception failure) { failed(draft.id(), notify, done); }
    }

    private void publish(List<IptvStore.Feed> snapshot, long updated) {
        post(() -> {
            loading = false;
            priorityTarget = -1;
            feeds = snapshot;
            network.setFeeds(snapshot);
            ready = true;
            if (updated != 0) updating.remove(updated);
            if (updated != 0) prefs.edit().remove("failed_" + updated).apply();
            notifyUpdateState();
            changed.run();
            schedule();
            IptvStore.Feed f = feed(updated);
            if (f != null && f.proxy()) network.latency.prune(f.id(), f.nodes());
            if (f != null && f.enabled() && !f.guide().isEmpty()) refreshGuide(f);
        });
    }

    void refreshGuide(IptvStore.Feed f) {
        refreshGuide(f,ok -> { if (!ok) message.accept(R.string.ip_guide_failed); });
    }

    void refreshGuide(IptvStore.Feed f, Consumer<Boolean> done) {
        if (f.proxy() || !f.enabled() || f.guide().isEmpty()) { done.accept(false); return; }
        worker.execute(() -> {
            if (closed) return;
            try {
                byte[] xml = network.download(f.guide(), 12 * 1024 * 1024,
                        network.routes(f.id(), 0), false).data();
                var rows = XmlTvImporter.read(new ByteArrayInputStream(xml), f.channels(),
                        System.currentTimeMillis(), false,0,prefs.getAll());
                if (rows.isEmpty()) throw new java.io.IOException();
                post(() -> {
                    var current = feed(f.id());
                    if (current == null || !current.enabled() || !current.guide().equals(f.guide())) done.accept(false);
                    else guide.acceptIptv(rows,done);
                });
            } catch (Exception failure) { post(() -> done.accept(false)); }
        });
    }
}

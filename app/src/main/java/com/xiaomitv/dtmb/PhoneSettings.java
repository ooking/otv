package com.xiaomitv.dtmb;

import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.xiaomitv.dtmb.TvListings.Channel;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import okhttp3.HttpUrl;

/** Session-local commands. Only non-secret presentation data leaves the TV. */
final class PhoneSettings {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService serializer = Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;
    private final IptvCatalog catalog;
    private final PhoneCenter center;
    private final ChannelBrowser browser;
    private final Supplier<List<Channel>> lineup;
    private final Supplier<Channel> current;
    private final Runnable channelsChanged, networkChanged;
    private volatile boolean closed;
    private IptvCatalog.Preview pending;
    private String receipt;
    private long expires;
    private volatile boolean busy;

    PhoneSettings(SharedPreferences prefs,IptvCatalog catalog,ChannelBrowser browser,
                  Supplier<List<Channel>> lineup,Supplier<Channel> current,
                  Runnable channelsChanged,Runnable networkChanged,PhoneCenter center) {
        this.center = center;
        this.prefs = prefs;
        this.catalog = catalog;
        this.browser = browser;
        this.lineup = lineup;
        this.current = current;
        this.channelsChanged = channelsChanged;
        this.networkChanged = networkChanged;
    }

    void close() {
        closed = true;
        center.close();
        pending = null;
        serializer.shutdownNow();
    }

    CompletableFuture<JSONObject> execute(JSONObject cmd) {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        main.post(() -> {
            try {
                require(!closed && catalog.ready);
                switch (cmd.getString("action")) {
                    case "state" -> snapshot(result);
                    case "live", "schedule", "usage", "diagnostics", "probe", "cancelProbe" -> apply(cmd,result);
                    default -> {
                        require(!busy);
                        busy = true;
                        result.whenComplete((v,error) -> busy = false);
                        apply(cmd,result);
                    }
                }
            } catch (Exception invalid) { result.completeExceptionally(invalid); }
        });
        return result;
    }

    void replied(JSONObject command) {
        if ("preference".equals(command.optString("action")) && "language".equals(command.optString("key"))) {
            center.applyLanguage(command.optString("value"));
        }
    }

    private static void require(boolean allowed) {
        if (!allowed) throw new IllegalArgumentException();
    }

    private void snapshot(CompletableFuture<JSONObject> result) {
        List<Channel> channels = lineup.get();
        Channel playing = current.get();
        List<IptvStore.Feed> feeds = catalog.feeds();
        JSONObject options;
        try { options = center.options(); }
        catch (Exception error) { result.completeExceptionally(error); return; }
        var active = catalog.network.activeProfile();
        boolean enabled = catalog.network.enabled();
        boolean tubeProxy = catalog.network.tubeProxyEnabled();
        String tubeRoute = catalog.network.tubePolicy();
        serializer.execute(() -> {
            try {
                Map<String,?> saved = prefs.getAll();
                JSONArray sources = new JSONArray(), nodes = new JSONArray(), tiles = new JSONArray();
                for (var f : feeds) {
                    JSONObject item = new JSONObject().put("id",Long.toString(f.id())).put("name",f.name())
                            .put("proxy",f.proxy()).put("enabled",f.enabled()).put("hours",f.hours())
                            .put("http",f.http()).put("guide",!f.guide().isEmpty()).put("custom",f.customGuide())
                            .put("count",f.proxy() ? f.nodes().size() : f.channels().size())
                            .put("updated",f.updated()).put("active",f == active)
                            .put("failed",Boolean.TRUE.equals(saved.get("failed_" + f.id())))
                            .put("route",saved.get("route_feed_" + f.id()));
                    if (!f.proxy()) {
                        item.put("url", f.url());
                        if (f.customGuide()) item.put("guideUrl", f.guide());
                    }
                    sources.put(item);
                }
                if (active != null) for (String route : catalog.network.history.order(active,0)) {
                    nodes.put(new JSONObject().put("value",route).put("name",IptvNetwork.label(route))
                            .put("ms",catalog.network.history.timing(route)));
                }
                Set<?> favorites = saved.get("favorites") instanceof Set<?> f ? f : Collections.emptySet();
                Set<?> hidden = saved.get(ChannelManager.PREF_HIDDEN_CHANNELS) instanceof Set<?> h
                        ? h : Collections.emptySet();
                for (Channel c : channels) {
                    if (closed) throw new IllegalStateException();
                    // IPTV IDs exceed the JS integer range. Keep IDs as strings in both directions.
                    String id = Long.toString(c.id());
                    tiles.put(new JSONObject().put("id",id).put("number",c.number()).put("name",c.name())
                            .put("youtube",c.youtube()).put("feed",Long.toString(c.feed())).put("group",c.group())
                            .put("favorite",favorites.contains(id)).put("hidden",hidden.contains(id))
                            .put("original",c.originalName()).put("tvg",c.tvg()).put("xml",saved.get("xml_id_" + id))
                            .put("merged",saved.containsKey("merged_"+id)).put("art",saved.containsKey("art_"+id))
                            .put("streams",c.streams().size()).put("route",saved.get("route_channel_" + id)));
                }
                JSONArray groups = new JSONArray();
                for (String name : browser.names(channels)) {
                    groups.put(new JSONObject().put("name",name).put("alias",saved.get("group_name_" + name))
                            .put("hidden",Boolean.TRUE.equals(saved.get("hide_group_" + name))));
                }
                result.complete(new JSONObject().put("device",Build.MODEL).put("options",options).put("feeds",sources)
                        .put("channels",tiles).put("groups",groups).put("nodes",nodes)
                        .put("current",playing == null ? "" : Long.toString(playing.id()))
                        .put("tubeProxy",tubeProxy).put("tubeRoute",tubeRoute)
                        .put("enabled",enabled).put("route",prefs.getString("route_default",IptvNetwork.AUTO)));
            } catch (Exception failure) { result.completeExceptionally(failure); }
        });
    }

    private IptvStore.Feed feed(JSONObject command) throws Exception {
        var f = catalog.feed(Long.parseLong(command.getString("id")));
        require(f != null);
        return f;
    }

    private void apply(JSONObject cmd,CompletableFuture<JSONObject> result) throws Exception {
        Consumer<Boolean> finish = ok -> {
            if (ok) result.complete(new JSONObject());
            else result.completeExceptionally(new IllegalStateException());
        };
        switch (cmd.getString("action")) {
            case "restore" -> restore(cmd.getJSONObject("backup"),result);
            case "preview" -> preview(cmd,result);
            case "confirm" -> {
                require(pending != null && SystemClock.elapsedRealtime() < expires
                        && receipt.equals(cmd.getString("receipt")));
                var selected = pending;
                pending = null;
                catalog.confirm(selected,finish);
            }
            case "update" -> catalog.update(feed(cmd),false,finish);
            case "refreshGuide" -> catalog.refreshGuide(feed(cmd),finish);
            case "delete", "hours", "enabled" -> {
                var f = feed(cmd);
                String column = cmd.getString("action");
                int value = 0;
                if ("hours".equals(column)) {
                    value = cmd.getInt("hours");
                    require(value == 0 || value == 6 || value == 12 || value == 24 || value == 48);
                } else if ("enabled".equals(column)) {
                    require(!f.proxy());
                    value = cmd.getBoolean("enabled") ? 1 : 0;
                }
                boolean deletingActive = "delete".equals(column) && catalog.network.activeProfile() == f;
                catalog.change(f.id(),column,value,ok -> {
                    if (ok && deletingActive && prefs.getLong("proxy_profile",0) == f.id()) {
                        prefs.edit().remove("proxy_profile").remove(IptvNetwork.TUBE_ROUTE)
                                .putBoolean("proxy_enabled",false).apply();
                        networkChanged.run();
                    }
                    finish.accept(ok);
                });
            }
            case "proxy" -> {
                if (!cmd.getBoolean("enabled") && catalog.network.activeProfile() == null) {
                    prefs.edit().putBoolean("proxy_enabled",false).apply();
                    networkChanged.run();
                    finish.accept(true);
                    return;
                }
                var f = feed(cmd);
                require(f.proxy());
                var editor = prefs.edit().putLong("proxy_profile",f.id())
                        .putBoolean("proxy_enabled",cmd.getBoolean("enabled"));
                // A selected node must not silently fall back to a direct connection on profile change.
                if (catalog.network.activeProfile() != f && prefs.getString("route_default","").startsWith("node:"))
                    editor.putString("route_default",IptvNetwork.PROXY);
                if (catalog.network.activeProfile() != f && catalog.network.tubePolicy().startsWith("node:"))
                    editor.putString(IptvNetwork.TUBE_ROUTE,IptvNetwork.PROXY);
                editor.apply();
                networkChanged.run();
                finish.accept(true);
            }
            case "route" -> {
                if (cmd.optBoolean("youtube")) {
                    String next = cmd.getString("route");
                    require(next.equals(IptvNetwork.PROXY) || next.startsWith("node:"));
                    saveRoute(prefs.edit(),IptvNetwork.TUBE_ROUTE,next).apply();
                    center.youtubeRouteChanged();
                    finish.accept(true);
                    return;
                }
                String key = "route_default";
                Channel playing = current.get();
                boolean reconnect = true;
                if (cmd.has("id")) {
                    var f = feed(cmd);
                    require(!f.proxy());
                    key = "route_feed_" + f.id();
                    reconnect = playing != null && playing.feed() == f.id();
                }
                String route = cmd.getString("route");
                require(!route.isEmpty() || cmd.has("id"));
                saveRoute(prefs.edit(),key,route).apply();
                if (reconnect) networkChanged.run();
                finish.accept(true);
            }
            case "channel" -> { editChannel(cmd); finish.accept(true); }
            case "group" -> {
                List<String> names = browser.names(lineup.get());
                String name = cmd.getString("name");
                int index = cmd.getInt("index");
                require(names.contains(name) && index >= 0 && index < names.size());
                browser.editGroup(names,name,Playlist.clean(cmd.getString("alias")),cmd.getBoolean("hidden"),index);
                finish.accept(true);
            }
            case "batch" -> {
                JSONArray rows = cmd.getJSONArray("ids");
                Set<String> ids = new HashSet<>();
                for (int i=0; i<rows.length(); i++) ids.add(rows.getString(i));
                ChannelEdits.batch(prefs,lineup.get(),ids,cmd.getString("operation"),cmd.optString("value"));
                channelsChanged.run();
                finish.accept(true);
            }
            default -> center.execute(cmd,result,lineup.get(),channelsChanged);
        }
    }

    private void restore(JSONObject backup, CompletableFuture<JSONObject> result) {
        List<Channel> before = lineup.get();
        var feeds = catalog.feeds();
        Set<String> favorites = prefs.getStringSet("favorites",Collections.emptySet());
        serializer.execute(() -> {
            try {
                var restore = PhoneBackup.prepare(prefs,backup,before,feeds);
                JSONObject report = new JSONObject().put("matched",restore.matched()).put("total",restore.total());
                main.post(() -> {
                    try {
                        // The remote can still change channels or favorites while the backup is being read.
                        require(!closed && before == lineup.get()
                                && favorites.equals(prefs.getStringSet("favorites",Collections.emptySet())));
                        restore.edit().apply();
                        center.applyRestoredPreferences();
                        channelsChanged.run();
                        result.complete(report);
                    } catch (Exception error) { result.completeExceptionally(error); }
                });
            } catch (Exception error) { result.completeExceptionally(error); }
        });
    }

    private SharedPreferences.Editor saveRoute(SharedPreferences.Editor editor,String key,String route) {
        if (route.isEmpty()) return editor.remove(key);
        if (!route.equals(IptvNetwork.AUTO) && !route.equals(IptvNetwork.DIRECT) && !route.equals(IptvNetwork.PROXY)) {
            var profile = catalog.network.activeProfile();
            String name = IptvNetwork.label(route);
            require(profile != null && profile.nodes().contains(name) && IptvNetwork.node(profile,name).equals(route));
        }
        return editor.putString(key,route);
    }

    private void editChannel(JSONObject cmd) throws Exception {
        String id = cmd.getString("id");
        List<Channel> channels = lineup.get();
        Channel target = channels.stream().filter(c -> Long.toString(c.id()).equals(id))
                .findFirst().orElseThrow(IllegalArgumentException::new);
        var editor = prefs.edit();
        for (String field : new String[]{"favorite","hidden"}) {
            if (!cmd.has(field)) continue;
            String key = field.equals("favorite") ? "favorites" : ChannelManager.PREF_HIDDEN_CHANNELS;
            Set<String> values = new HashSet<>(prefs.getStringSet(key,Collections.emptySet()));
            if (cmd.getBoolean(field)) values.add(id); else values.remove(id);
            editor.putStringSet(key,values);
        }
        for (String field : new String[]{"name","xml_id"}) {
            if (!cmd.has(field)) continue;
            String value = Playlist.clean(cmd.getString(field));
            editor.putString(field+"_"+id,value.isEmpty() ? null : value);
        }
        if (cmd.has("index")) {
            int index = cmd.getInt("index");
            require(index >= 0 && index < channels.size());
            List<Long> ids = new ArrayList<>(ChannelManager.extractIds(channels));
            ids.remove(Long.valueOf(target.id()));
            ids.add(index,target.id());
            editor.putString(ChannelManager.PREF_CHANNEL_ORDER,ChannelManager.serializeOrder(ids));
        }
        if (cmd.has("source")) {
            int index = cmd.getInt("source");
            require(target.iptv() && index>=0 && index<target.streams().size()
                    && catalog.feed(target.feed()).updated()==cmd.getLong("updated"));
            editor.putInt("source_"+id,index);
        }
        if (cmd.has("route")) {
            require(target.iptv() && !target.youtube());
            saveRoute(editor,"route_channel_" + id,cmd.getString("route"));
        }
        editor.apply();
        channelsChanged.run();
        if ((cmd.has("route") || cmd.has("source")) && current.get() != null
                && target.id() == current.get().id()) networkChanged.run();
    }

    private void preview(JSONObject cmd,CompletableFuture<JSONObject> result) throws Exception {
        pending = null;
        IptvStore.Feed previous = cmd.has("id") ? feed(cmd) : null;
        boolean proxy = cmd.getBoolean("proxy");
        require(previous == null || previous.proxy() == proxy);
        String url = cmd.getString("url").trim();
        if (url.isEmpty() && previous != null) url = previous.url();
        String guide = proxy ? "" : cmd.optString("guide").trim();
        if (previous != null && previous.customGuide() && guide.isEmpty() && !cmd.optBoolean("resetGuide"))
            guide = previous.guide();
        require(url.length() <= 4096 && guide.length() <= 4096);
        String name = Playlist.clean(cmd.optString("name"));
        if (name.isEmpty()) name = HttpUrl.get(url).host();
        var draft = new IptvCatalog.Draft(previous == null ? 0 : previous.id(),proxy,name,url,guide,
                !proxy && cmd.optBoolean("http"));
        catalog.preview(draft,preview -> {
            try {
                require(!closed && preview != null);
                pending = preview;
                receipt = PhonePairing.secret();
                expires = SystemClock.elapsedRealtime() + 180000;
                result.complete(new JSONObject().put("receipt",receipt).put("count",preview.count())
                        .put("name",draft.name()).put("skipped",proxy ? 0 : preview.list().skipped())
                        .put("guide",!preview.config().optString("epg").isEmpty()));
            } catch (Exception invalid) { result.completeExceptionally(invalid); }
        });
    }
}

package com.xiaomitv.dtmb;

import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.xiaomitv.dtmb.TvListings.Channel;
import com.xiaomitv.dtmb.TvListings.Program;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

final class PhoneCenter {
    private final MainActivity activity;
    private final SharedPreferences prefs;
    private final TvScreen screen;
    private final ProgramGuide guide;
    private final ProgramReminders reminders;
    private final UsageTracker usage;
    private final Playback broadcast;
    private final IptvPlayer internet;
    private final IptvCatalog catalog;
    private final Supplier<List<Channel>> visible;
    private final Supplier<Channel> current;
    private final IntConsumer step;
    private final Runnable refresh;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private IptvProbe probing;
    private final TubePhone youtube;

    PhoneCenter(MainActivity activity,SharedPreferences prefs,TvScreen screen,ProgramGuide guide,
                ProgramReminders reminders,UsageTracker usage,Playback broadcast,IptvPlayer internet,
                IptvCatalog catalog,Supplier<List<Channel>> visible,Supplier<Channel> current,
                IntConsumer step,Runnable refresh) {
        this.activity = activity;
        youtube = new TubePhone(activity.youtubeController());
        this.prefs = prefs;
        this.screen = screen;
        this.guide = guide;
        this.reminders = reminders;
        this.usage = usage;
        this.broadcast = broadcast;
        this.internet = internet;
        this.catalog = catalog;
        this.visible = visible;
        this.current = current;
        this.step = step;
        this.refresh = refresh;
    }

    void youtubeRouteChanged() {
        activity.youtubeController().networkChanged();
        refresh.run();
    }

    void close() {
        closed = true;
        if (probing != null) probing.cancel();
        worker.shutdownNow();
    }

    JSONObject options() throws Exception {
        TvTheme theme = screen.style.theme();
        return new JSONObject().put("revision",activity.channelRevision())
                .put("clock",screen.clock.position()).put("language",AppLanguage.savedTag(activity))
                .put("theme",theme.palette.key).put("alpha",theme.opacity.percent).put("radius",theme.corner.key)
                .put("xiaomi",broadcast.supportsXiaomiAudio()).put("compat",broadcast.xiaomiAudioEnabled())
                .put("version",AppVersion.badgeText(activity)).put("android",Build.VERSION.RELEASE)
                .put("startup",Long.toString(prefs.getLong("startup_channel",-1)))
                .put("quality",prefs.getInt("video_limit",0)).put("audio",prefs.getString("audio_pref",""))
                .put("text",prefs.getString("text_pref","")).put("sources",catalog.sources.describe())
                .put("zone",ZoneId.systemDefault().getId()).put("today",LocalDate.now().toString());
    }

    private Channel find(List<Channel> rows,String id) {
        long key = Long.parseLong(id);
        for (Channel c : rows) if (c.id()==key) return c;
        throw new IllegalArgumentException();
    }

    void execute(JSONObject command,CompletableFuture<JSONObject> result,List<Channel> all,
                 Runnable changed) throws Exception {
        String action = command.getString("action");
        switch (action) {
            case "youtube" -> youtube.execute(command,result);
            case "live", "diagnostics", "remote" -> {
                if (action.equals("remote")) {
                    switch (command.getString("key")) {
                        case "next" -> step.accept(1);
                        case "previous" -> step.accept(-1);
                        case "select" -> activity.select(find(visible.get(),command.getString("id")));
                        case "guide" -> {
                            if(activity.youtubeController().active())activity.youtubeController().television();
                            activity.openGuide();
                        }
                        case "back" -> {
                            if(activity.youtubeController().active())activity.youtubeController().back();
                            else screen.hidePanels();
                        }
                        default -> throw new IllegalArgumentException();
                    }
                }
                result.complete(live("diagnostics".equals(action)));
            }
            case "schedule" -> schedule(command,result);
            case "reminder" -> {
                Channel c = find(visible.get(),command.getString("id"));
                long start = command.getLong("start");
                Program p = guide.schedule(c).stream().filter(t -> t.start()==start).findFirst()
                        .orElseThrow(IllegalArgumentException::new);
                boolean wanted = command.getBoolean("enabled");
                if (wanted && p.start() <= System.currentTimeMillis()) throw new IllegalArgumentException();
                if (wanted != reminders.contains(c,p)) reminders.set(c,p,wanted);
                result.complete(live(false));
            }
            case "cancelReminders" -> {
                JSONArray rows = command.getJSONArray("items");
                Set<ReminderSchedule.Key> keys = new HashSet<>();
                for (int i=0; i<rows.length(); i++) {
                    JSONObject r = rows.getJSONObject(i);
                    keys.add(new ReminderSchedule.Key(Long.parseLong(r.getString("id")),r.getLong("start")));
                }
                reminders.cancel(keys);
                result.complete(live(false));
            }
            case "usage" -> report(command,result);
            case "preference" -> {
                preference(command.getString("key"),command.getString("value"));
                refresh.run();
                result.complete(new JSONObject());
            }
            case "xmlSave","xmlDelete","xmlUpload" ->
                    catalog.sources.command(command,(byte[])command.opt("bytes"),result);
            case "logo" -> {
                Channel c = find(all,command.getString("id"));
                worker.execute(() -> {
                    try {
                        byte[] bytes = (byte[])command.opt("bytes");
                        String url = command.optString("url").trim();
                        if (!url.isEmpty()) bytes = catalog.network.download(url,2*1024*1024,
                                catalog.network.routes(c.feed(),c.id()),false).data();
                        if (closed) return;
                        ChannelEdits.storeLogo(activity,c.id(),bytes);
                        String version = bytes == null ? null : Long.toString(System.nanoTime());
                        main.post(() -> {
                            if (closed) return;
                            prefs.edit().putString("art_"+c.id(),version).apply();
                            changed.run();
                            result.complete(new JSONObject());
                        });
                    } catch (Exception failure) { result.completeExceptionally(failure); }
                });
            }
            case "probe" -> probe(command,all,result);
            case "cancelProbe" -> {
                if (probing != null && probing.ticket == command.getLong("ticket")) {
                    probing.cancel();
                    probing = null;
                }
                result.complete(new JSONObject());
            }
            case "backup" -> {
                var feeds = catalog.feeds();
                worker.execute(() -> {
                    try { result.complete(PhoneBackup.export(prefs,all,feeds)); }
                    catch (Exception failure) { result.completeExceptionally(failure); }
                });
            }
            default -> throw new IllegalArgumentException();
        }
    }

    void applyRestoredPreferences() {
        screen.clock.set(prefs.getInt("clock_position",0));
        screen.applyTheme();
        if (broadcast.supportsXiaomiAudio()) broadcast.setXiaomiAudioEnabled(prefs.getBoolean("xiaomi_audio",true));
        internet.applyPreferences();
    }

    private void preference(String key,String value) {
        switch (key) {
            case "clock" -> screen.clock.set(Integer.parseInt(value));
            case "theme" -> {
                TvTheme.Palette matched = null;
                for (TvTheme.Palette p : TvTheme.Palette.values()) {
                    if (p.key.equals(value)) { matched = p; break; }
                }
                if (matched == null) throw new IllegalArgumentException();
                TvTheme.savePalette(prefs, matched);
                screen.applyTheme();
            }
            case "alpha" -> {
                int percent = Integer.parseInt(value);
                TvTheme.Opacity matched = null;
                for (TvTheme.Opacity o : TvTheme.Opacity.values()) {
                    if (o.percent == percent) { matched = o; break; }
                }
                if (matched == null) throw new IllegalArgumentException();
                TvTheme.saveOpacity(prefs, matched);
                screen.applyTheme();
            }
            case "radius" -> {
                int radius = Integer.parseInt(value);
                TvTheme.Corner matched = null;
                for (TvTheme.Corner c : TvTheme.Corner.values()) {
                    if (c.key == radius) { matched = c; break; }
                }
                if (matched == null) throw new IllegalArgumentException();
                TvTheme.saveCorner(prefs, matched);
                screen.applyTheme();
            }
            case "startup" -> prefs.edit().putLong("startup_channel",
                    "-1".equals(value) ? -1 : find(visible.get(),value).id()).apply();
            case "compat" -> {
                if (!broadcast.supportsXiaomiAudio()) throw new IllegalArgumentException();
                boolean enabled = Boolean.parseBoolean(value);
                prefs.edit().putBoolean("xiaomi_audio",enabled).apply();
                broadcast.setXiaomiAudioEnabled(enabled);
            }
            case "language" -> {
                if (!Arrays.asList(AppLanguage.OPTIONS).contains(value)) throw new IllegalArgumentException();
                // Applying the language recreates the Activity. Wait for the server to flush its reply.
            }
            case "quality","audio","text" -> {
                PhoneBackup.setPlayback(prefs.edit(),key,value).apply();
                internet.applyPreferences();
            }
            default -> throw new IllegalArgumentException();
        }
    }

    void applyLanguage(String value) {
        main.post(() -> { if (!closed) AppLanguage.apply(activity,value); });
    }

    private JSONObject live(boolean diagnostics) throws Exception {
        long now = System.currentTimeMillis();
        JSONObject value = new JSONObject().put("now",now).put("recent",prefs.getString("recent_channels",""))
                .put("revision",activity.channelRevision()).put("panel",screen.panelOpen());
        Channel c = current.get();
        TubeController tube = activity.youtubeController();
        if (tube.watching()) {
            value.put("label",tube.current().title()).put("youtube",true).put("playing",tube.playing())
                    .put("panel",true);
        } else if (c != null) {
            value.put("id",Long.toString(c.id())).put("label",c.label()).put("iptv",c.iptv());
            value.put("youtube",c.youtube()).put("playing",c.youtube() ? tube.playing()
                    : c.iptv() ? internet.playing() : broadcast.isPlaying());
            for (Program p : guide.schedule(c)) {
                if (p.start()<=now && p.end()>now) value.put("program",program(c,p,false));
                if (p.start()>now) { value.put("next",p.title()); break; }
            }
            if (diagnostics) {
                if (c.iptv()) value.put("details",internet.details());
                else value.put("diagnostics",broadcast.diagnostics()).put("badge",broadcast.programBadges(c.id()));
            }
        }
        JSONArray items = new JSONArray();
        for (var r : reminders.pending()) {
            items.put(new JSONObject().put("id",Long.toString(r.key().channelId())).put("start",r.key().start())
                    .put("channel",r.channelName()).put("title",r.title()));
        }
        return value.put("reminders",items);
    }

    private JSONObject program(Channel c,Program p,boolean marked) throws Exception {
        return new JSONObject().put("id",Long.toString(c.id())).put("channel",c.name()).put("start",p.start())
                .put("end",p.end()).put("title",p.title()).put("marked",marked);
    }

    private void schedule(JSONObject cmd,CompletableFuture<JSONObject> result) throws Exception {
        int day = cmd.getInt("day");
        if (day < -14 || day > 7) throw new IllegalArgumentException();
        LocalDate date = LocalDate.now().plusDays(day);
        ZoneId zone = ZoneId.systemDefault();
        long from = date.atStartOfDay(zone).toInstant().toEpochMilli();
        long until = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        List<Channel> rows = visible.get();
        String id = cmd.optString("id");
        String keyword = Playlist.clean(cmd.optString("q")).toLowerCase(Locale.ROOT);
        var snapshot = guide.snapshot();
        Set<ReminderSchedule.Key> marked = new HashSet<>();
        for (var r : reminders.pending()) marked.add(r.key());
        worker.execute(() -> {
            try {
                JSONArray items = new JSONArray(), missing = new JSONArray();
                for (Channel c : rows) {
                    if (closed) return;
                    List<Program> programs = snapshot.get(c.guideKey());
                    if (programs == null || programs.isEmpty()) {
                        missing.put(Long.toString(c.id()));
                        continue;
                    }
                    if (keyword.isEmpty() && !id.equals(Long.toString(c.id()))) continue;
                    boolean byName = c.name().toLowerCase(Locale.ROOT).contains(keyword);
                    for (Program p : programs) {
                        if (p.start()>=until) break;
                        if (p.end()<=from || (!byName && !p.title().toLowerCase(Locale.ROOT).contains(keyword))) continue;
                        if (items.length()>=250) break;
                        items.put(program(c,p,marked.contains(new ReminderSchedule.Key(c.id(),p.start())))
                                .put("description",p.description().substring(0,Math.min(600,p.description().length()))));
                    }
                }
                result.complete(new JSONObject().put("items",items).put("missing",missing)
                        .put("date",date.toString()).put("now",System.currentTimeMillis()));
            } catch (Exception failure) { result.completeExceptionally(failure); }
        });
    }

    private void report(JSONObject cmd,CompletableFuture<JSONObject> result) throws Exception {
        int days = cmd.getInt("days");
        if (days!=1 && days!=7 && days!=30) throw new IllegalArgumentException();
        var dimension = UsageTracker.Dimension.valueOf(cmd.getString("dimension"));
        usage.report(days,dimension,report -> {
            try {
                if (report==null) throw new IllegalStateException();
                JSONArray bars = new JSONArray();
                for (var b : report.bars()) bars.put(new JSONObject().put("label",b.label()).put("ms",b.millis()));
                result.complete(new JSONObject().put("total",report.total()).put("watching",report.watching()).put("bars",bars));
            } catch (Exception error) { result.completeExceptionally(error); }
        });
    }

    private void probe(JSONObject cmd, List<Channel> all, CompletableFuture<JSONObject> result) throws Exception {
        if (probing != null) throw new IllegalStateException();
        var feed = catalog.feed(Long.parseLong(cmd.getString("feed")));
        Channel channel = null;
        if (cmd.has("channel")) {
            long id = Long.parseLong(cmd.getString("channel"));
            for (Channel c : all) if (c.id()==id) { channel=c; break; }
        }
        String node = cmd.has("node") ? cmd.getString("node") : null;
        var profile = catalog.network.activeProfile();
        boolean staleNode = node != null && (profile == null || !profile.nodes().contains(node));
        if (node != null && !staleNode) {
            staleNode = channel == null ? feed != profile
                    : !Long.toString(profile.id()).equals(cmd.optString("profile"))
                    || profile.updated()!=cmd.optLong("profileUpdated",-1);
        }
        boolean staleChannel = cmd.has("channel") && (channel == null || feed == null
                || channel.feed()!=feed.id() || !feed.enabled() || channel.streams().isEmpty());
        if (feed == null || cmd.getLong("updated") != feed.updated() || staleNode || staleChannel) {
            result.complete(new JSONObject().put("error","changed"));
            return;
        }
        int source = 0;
        if (channel != null) {
            int preferred = prefs.getInt("source_"+channel.id(),0) % channel.streams().size();
            source = cmd.optInt("source",preferred);
        }
        long ticket = cmd.getLong("ticket");
        IptvProbe job = new IptvProbe(catalog.network,feed,channel,source,ticket,profile,node);
        probing = job;
        worker.execute(() -> {
            try {
                JSONObject answer = job.run();
                main.post(() -> {
                    if (probing == job) probing = null;
                    result.complete(answer);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (probing == job) probing = null;
                    result.completeExceptionally(error);
                });
            }
        });
    }
}

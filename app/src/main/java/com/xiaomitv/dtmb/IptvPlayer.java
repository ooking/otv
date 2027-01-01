package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.OkHttpClient;

final class IptvPlayer {
    private final Activity context;
    private final IptvCatalog catalog;
    private final SharedPreferences prefs;
    private final Playback.Listener listener;
    private final java.util.function.Supplier<PlayerView> createView;
    private PlayerView view;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService connections = Executors.newSingleThreadExecutor();
    private ExoPlayer player;
    private java.util.concurrent.Future<?> pending;
    private okhttp3.Dispatcher playbackRequests;
    private TvListings.Channel channel;
    private List<String> routes;
    private int attempt, source, routeIndex;
    private volatile int generation;
    private String route;
    private boolean ready;
    private boolean bridge;
    private long started;
    private int stalls;
    private long firstFrame;
    private int lastError;
    private long bytes, measuredAt, bitrate;
    private final java.util.concurrent.atomic.AtomicLong transferred = new java.util.concurrent.atomic.AtomicLong();
    private final Runnable timeout = () -> fail(R.string.ip_timeout);

    IptvPlayer(Activity context, java.util.function.Supplier<PlayerView> createView, IptvCatalog catalog,
               SharedPreferences prefs, Playback.Listener listener) {
        this.context = context;
        this.createView = createView;
        this.catalog = catalog;
        this.prefs = prefs;
        this.listener = listener;
    }

    long id() { return channel == null ? -1 : channel.id(); }
    boolean ready() { return ready; }
    boolean playing() { return ready && player != null && player.isPlaying(); }
    boolean usingBridge() { return usingProxy() || (bridge && channel != null && attempt < 3); }
    boolean usingProxy() { return channel != null && (player != null || attempt < 3) && !IptvNetwork.DIRECT.equals(route); }
    boolean needsRefresh(TvListings.Channel next) {
        if (channel == null || id() != next.id()) return false;
        IptvStore.Feed feed = catalog.feed(next.feed());
        if (feed == null || bridge && !feed.http() || channel.streams().size() != next.streams().size()) return true;
        if (attempt == 3) return !channel.streams().equals(next.streams());
        if (!usingProxy()) return false;
        var profile = catalog.network.activeProfile();
        String name = IptvNetwork.label(route);
        return !catalog.network.enabled() || profile == null || !profile.nodes().contains(name)
                || !route.equals(IptvNetwork.node(profile,name));
    }

    int source() { return source; }
    String badge() {
        if (channel == null || route == null) return "IPTV";
        return "IPTV · " + (IptvNetwork.DIRECT.equals(route) ? context.getString(R.string.ip_direct)
                : IptvNetwork.label(route));
    }

    void tune(TvListings.Channel target) {
        if (target.youtube() || target.streams().isEmpty()) throw new IllegalArgumentException("Not an IPTV stream");
        stop();
        channel = target;
        stalls = 0;
        firstFrame = 0;
        lastError = 0;
        attempt = 0;
        routeIndex = 0;
        source = prefs.getInt("source_" + target.id(),0) % target.streams().size();
        routes = localAsset() != null ? java.util.Collections.singletonList(IptvNetwork.DIRECT)
                : catalog.network.routes(target.feed(), target.id());
        listener.onTuning(target.id(), true);
        connect();
        if (view == null) view = createView.get();
        view.setVisibility(View.VISIBLE);
    }

    private String localAsset() {
        return context instanceof LocalTv local && channel != null ? local.asset(channel.id()) : null;
    }

    private void connect() {
        started = android.os.SystemClock.elapsedRealtime();
        int token = ++generation;
        TvListings.Channel target = channel;
        route = routes.get(routeIndex);
        String selected = route;
        IptvStore.Feed feed = catalog.feed(target.feed());
        bridge = feed != null && feed.http();
        listener.onLoading(context.getString(attempt == 0 ? R.string.ip_connect : R.string.ip_retrying,
                target.name()));
        main.postDelayed(timeout, 10000);
        if (localAsset() != null) {
            main.post(() -> { if (token == generation) prepare(token, null); });
            return;
        }
        pending = connections.submit(() -> {
            if (token != generation) return;
            try {
                OkHttpClient client = catalog.network.client(selected, feed != null && feed.http());
                main.post(() -> { if (token == generation) prepare(token, client); });
            } catch (Exception failure) {
                main.post(() -> { if (token == generation) fail(R.string.ip_node_error); });
            }
        });
    }

    @androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
    private void prepare(int token, OkHttpClient client) {
        try {
            // Cancel only this tune, leaving playlist, artwork and guide downloads alone.
            String asset = localAsset();
            DataSource.Factory data;
            if (asset != null) {
                data = () -> new androidx.media3.datasource.AssetDataSource(context);
            } else {
                playbackRequests = new okhttp3.Dispatcher();
                OkHttpClient session = client.newBuilder().dispatcher(playbackRequests).build();
                data = new OkHttpDataSource.Factory(session).setUserAgent("OTV/1");
            }
            transferred.set(0);
            bytes = bitrate = 0;
            measuredAt = android.os.SystemClock.elapsedRealtime();
            TransferListener monitor = new TransferListener() {
                public void onTransferInitializing(DataSource source,
                        DataSpec spec,boolean net) {}
                public void onTransferStart(DataSource source,
                        DataSpec spec,boolean net) {}
                public void onBytesTransferred(DataSource source,
                        DataSpec spec,boolean net,int count) {
                    if (net && generation == token) transferred.addAndGet(count);
                }
                public void onTransferEnd(DataSource source,
                        DataSpec spec,boolean net) {}
            };
            DataSource.Factory measured = () -> {
                var source = data.createDataSource();
                source.addTransferListener(monitor);
                return source;
            };
            var buffer = new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(6000,18000,1250,2500).build();
            // 开启解码器自动回退，兼容老旧或小众芯片电视遇到特殊视频 Profile 时平滑切换软解/备用解码器
            var renderers = new DefaultRenderersFactory(context).setEnableDecoderFallback(true);
            ExoPlayer exo = new ExoPlayer.Builder(context, renderers).setLoadControl(buffer)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(measured)).build();
            player = exo;
            exo.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(), true);
            applyPreferences();
            exo.setVolume(0);
            view.setPlayer(exo);
            exo.addListener(new Player.Listener() {
                private boolean rebuffering;

                @Override public void onRenderedFirstFrame() {
                    if (token != generation || ready) return;
                    listener.onFirstFrame();
                    markReady(exo, "");
                }

                @Override public void onPlaybackStateChanged(int state) {
                    if (token != generation) return;
                    if (state == Player.STATE_ENDED) fail(R.string.ip_stream_error);
                    else if (state == Player.STATE_READY) {
                        Tracks currentTracks = exo.getCurrentTracks();
                        boolean hasVideoTrack = currentTracks.containsType(C.TRACK_TYPE_VIDEO);
                        boolean videoSelected = currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO);
                        boolean audioSelected = currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO);
                        if (!ready && !hasVideoTrack && audioSelected) {
                            // 兼容纯音频 IPTV 电台流
                            markReady(exo, context.getString(R.string.playback_audio_only));
                        } else if (hasVideoTrack && !videoSelected && !audioSelected) {
                            fail(R.string.ip_no_video);
                        } else if (ready) {
                            main.removeCallbacks(timeout);
                            if (rebuffering) {
                                rebuffering = false;
                                listener.onStatus(hasVideoTrack ? "" : context.getString(R.string.playback_audio_only));
                            }
                        }
                    } else if (state == Player.STATE_BUFFERING && ready) {
                        rebuffering = true;
                        listener.onLoading(context.getString(R.string.overlay_loading_iptv));
                        main.removeCallbacks(timeout);
                        stalls++;
                        main.postDelayed(timeout, 15000);
                    }
                }

                @Override public void onIsPlayingChanged(boolean value) {
                    if (token == generation && ready) listener.onPlaybackActiveChanged(value);
                }

                @Override public void onPlayerError(PlaybackException error) {
                    if (token != generation) return;
                    int reason = R.string.ip_stream_error;
                    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                        if (cause instanceof HttpDataSource.InvalidResponseCodeException status) {
                            if (status.responseCode == 403 || status.responseCode == 401) reason = R.string.ip_denied;
                            if (status.responseCode == 404) reason = R.string.ip_missing;
                        }
                    }
                    if (error.errorCode >= 4000 && error.errorCode < 5000) reason = R.string.ip_codec;
                    fail(reason);
                }
            });
            if (asset != null) exo.setRepeatMode(Player.REPEAT_MODE_ONE);
            exo.setMediaItem(MediaItem.fromUri(asset != null ? asset : channel.streams().get(source)));
            exo.prepare();
            exo.play();
        } catch (RuntimeException failure) { fail(R.string.ip_stream_error); }
    }

    private void markReady(ExoPlayer exo, String statusNotice) {
        main.removeCallbacks(timeout);
        ready = true;
        firstFrame = android.os.SystemClock.elapsedRealtime() - started;
        lastError = 0;
        exo.setVolume(1);
        catalog.network.history.success(id(), route, (int) firstFrame);
        prefs.edit().putInt("source_" + id(), source).apply();
        listener.onStatus(statusNotice);
        listener.onTuneReady(id(), "");
        listener.onPlaybackActiveChanged(exo.isPlaying());
    }

    private void fail(int reason) {
        if (channel == null) return;
        lastError = reason;
        if (reason == R.string.ip_timeout || reason == R.string.ip_node_error)
            catalog.network.history.failure(route);
        release();
        if (++attempt < Math.min(3, routes.size() * channel.streams().size())) {
            boolean badStream = reason == R.string.ip_missing || reason == R.string.ip_codec
                    || reason == R.string.ip_no_video;
            if (channel.streams().size() > 1 && (badStream || attempt == 2 || routes.size() == 1)) {
                source = (source + 1) % channel.streams().size();
            } else {
                routeIndex = (routeIndex + 1) % routes.size();
            }
            connect();
            return;
        }
        attempt = 3;
        listener.onTuneFailed();
        listener.onStatus(context.getString(R.string.ip_failed, context.getString(reason)));
    }

    private void release() {
        generation++;
        if (pending != null) pending.cancel(true);
        pending = null;
        if (playbackRequests != null) playbackRequests.cancelAll();
        playbackRequests = null;
        main.removeCallbacks(timeout);
        ready = false;
        if (player != null) {
            view.setPlayer(null);
            player.release();
            player = null;
        }
        listener.onPlaybackActiveChanged(false);
    }

    void stop() {
        if (channel == null) return;
        release();
        channel = null;
        listener.onStatus("");
        view.setVisibility(View.GONE);
    }

    void close() { stop(); connections.shutdownNow(); }

    void applyPreferences() {
        if (player == null) return;
        int height = prefs.getInt("video_limit",0);
        String audio = prefs.getString("audio_pref","");
        String text = prefs.getString("text_pref","");
        var params = player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO).clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setMaxVideoSize(Integer.MAX_VALUE,height == 0 ? Integer.MAX_VALUE : height)
                .setPreferredAudioLanguage(audio.isEmpty() ? null : audio)
                .setPreferredTextLanguage(text.isEmpty() || "off".equals(text) ? null : text)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,"off".equals(text));
        player.setTrackSelectionParameters(params.build());
    }

    @androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
    org.json.JSONObject details() throws org.json.JSONException {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - measuredAt >= 1000) {
            long current = transferred.get();
            bitrate = (current - bytes) * 8000 / (now - measuredAt);
            bytes = current;
            measuredAt = now;
        }
        Format video = player == null ? null : player.getVideoFormat();
        Format audio = player == null ? null : player.getAudioFormat();
        String path = route == null ? "IPTV" : context.getString(IptvNetwork.DIRECT.equals(route)
                ? R.string.ip_direct : R.string.ip_proxy_only);
        return new org.json.JSONObject().put("playing",playing()).put("route",path)
                .put("height",video == null ? 0 : video.height).put("width",video == null ? 0 : video.width)
                .put("video",video == null ? "" : video.sampleMimeType)
                .put("audio",audio == null ? "" : audio.sampleMimeType)
                .put("first",firstFrame).put("stalls",stalls).put("bps",bitrate)
                .put("source",source+1).put("error",lastError == 0 ? "" : context.getString(lastError));
    }

    void tracks(int type, int title) {
        ExoPlayer exo = player;
        if (exo == null) {
            android.widget.Toast.makeText(context,R.string.ip_no_data,android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<TrackSelectionOverride> options = new ArrayList<>();
        labels.add(context.getString(type == C.TRACK_TYPE_TEXT ? R.string.subtitle_off : R.string.ip_auto));
        for (Tracks.Group group : exo.getCurrentTracks().getGroups()) {
            if (group.getType() != type) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                Format f = group.getTrackFormat(i);
                String name = f.label != null ? f.label : f.language != null ? f.language : "#" + labels.size();
                labels.add(type == C.TRACK_TYPE_VIDEO && f.height > 0 ? f.height + "p" : name);
                options.add(new TrackSelectionOverride(group.getMediaTrackGroup(), i));
            }
        }
        new AlertDialog.Builder(context).setTitle(title).setItems(labels.toArray(new String[0]), (d,i) -> {
            if (exo != player) return;
            var params = exo.getTrackSelectionParameters().buildUpon().clearOverridesOfType(type)
                    .setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT && i == 0);
            if (i > 0) params.setOverrideForType(options.get(i-1));
            exo.setTrackSelectionParameters(params.build());
        }).show();
    }
}

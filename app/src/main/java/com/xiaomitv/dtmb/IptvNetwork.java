package com.xiaomitv.dtmb;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.os.SystemClock;

import org.json.JSONArray;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

final class IptvNetwork {
    static final String AUTO = "auto", DIRECT = "direct", PROXY = "proxy";
    static final int MAX_PROFILE = 384 * 1024;
    private final Context context;
    final RouteHistory history;
    final NodeLatencyStore latency;
    private final SharedPreferences prefs;
    // Initialize TLS and the connection pool on the first network worker, never on DTMB startup.
    private static class Transport {
        static final OkHttpClient BASE = new OkHttpClient.Builder()
                .connectTimeout(7, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
                .proxy(Proxy.NO_PROXY).followSslRedirects(false)
                .dns(host -> {
                    List<InetAddress> addresses = Dns.SYSTEM.lookup(host);
                    for (InetAddress ip : addresses) checkAddress(ip);
                    return addresses;
                }).build();
    }

    private volatile List<IptvStore.Feed> feeds = Collections.emptyList();
    private volatile Binding binding;
    private final Object transfers = new Object();
    private volatile long lastUse;
    private boolean closed;

    IptvNetwork(Context context, SharedPreferences prefs) {
        this.context = context.getApplicationContext();
        this.prefs = prefs;
        history = new RouteHistory(prefs);
        latency = new NodeLatencyStore(prefs);
    }

    private static void checkAddress(InetAddress address) throws UnknownHostException {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()
                || (address.getAddress().length == 16 && (address.getAddress()[0] & 254) == 252))
            throw new UnknownHostException();
    }

    static final class InsecureRedirect extends IOException {}

    static void checkUrl(HttpUrl url, boolean http) throws IOException {
        if (url == null || (!url.isHttps() && !http) || !url.username().isEmpty()
                || !url.password().isEmpty()) throw new IOException();
        String host = url.host();
        if (host.contains(":") || host.matches("[0-9.]+")) checkAddress(InetAddress.getByName(host));
        else if (!host.contains(".") || host.endsWith(".local") || host.endsWith(".localhost"))
            throw new UnknownHostException();
    }

    void setFeeds(List<IptvStore.Feed> feeds) { this.feeds = feeds; }

    IptvStore.Feed activeProfile() {
        long active = prefs.getLong("proxy_profile", 0);
        for (IptvStore.Feed f : feeds) if (f.proxy() && f.id() == active && f.enabled()) return f;
        return null;
    }

    static boolean sameProfile(IptvStore.Feed a, IptvStore.Feed b) {
        return a == b || a != null && b != null && a.id() == b.id() && a.updated() == b.updated();
    }

    // A profile switch must never turn a pinned route into a direct connection.
    void selectProxy(IptvStore.Feed profile, boolean enabled) {
        if (profile == null || !profile.proxy() || !profile.enabled() || !feeds.contains(profile))
            throw new IllegalArgumentException();
        var editor = prefs.edit().putLong("proxy_profile", profile.id()).putBoolean("proxy_enabled", enabled);
        if (activeProfile() != profile) {
            if (prefs.getString("route_default", "").startsWith("node:"))
                editor.putString("route_default", PROXY);
            if (tubePolicy().startsWith("node:")) editor.putString(TUBE_ROUTE, PROXY);
        }
        editor.apply();
    }

    boolean enabled() { return prefs.getBoolean("proxy_enabled", false) && activeProfile() != null; }

    String policy(long feed, long channel) {
        String global = prefs.getString("route_default", AUTO);
        String source = prefs.getString("route_feed_" + feed, global);
        return channel == 0 ? source : prefs.getString("route_channel_" + channel, source);
    }

    static String node(IptvStore.Feed profile, String name) {
        return "node:" + profile.id() + ":" + name;
    }

    static final String TUBE_ROUTE = "youtube_route";

    String tubePolicy() { return prefs.getString(TUBE_ROUTE, PROXY); }

    boolean tubeProxyEnabled() { return prefs.getBoolean("proxy_enabled",false); }

    boolean tubeAllowed(String route) {
        if (!tubeProxyEnabled()) return DIRECT.equals(route);
        IptvStore.Feed profile = activeProfile();
        if (profile == null || !enabled() || !route.startsWith("node:")) return false;
        String selected = tubePolicy();
        String name = label(route);
        return (PROXY.equals(selected) || selected.equals(route))
                && node(profile,name).equals(route) && profile.nodes().contains(name);
    }

    // Only an explicit proxy-off setting allows direct YouTube traffic.
    List<String> tubeRoutes() {
        if (!tubeProxyEnabled()) return Collections.singletonList(DIRECT);
        IptvStore.Feed profile = activeProfile();
        if (profile == null || !enabled()) return Collections.emptyList();
        String selected = tubePolicy();
        if (!PROXY.equals(selected)) return tubeAllowed(selected)
                ? Collections.singletonList(selected) : Collections.emptyList();
        List<String> ranked = history.order(profile, TubeLibrary.FEED);
        return ranked.subList(0, Math.min(3, ranked.size()));
    }

    List<String> routes(long feed, long channel) {
        if (feed == TubeLibrary.FEED) return tubeRoutes();
        // 代理总开关关闭时统一切换为直连，避免沿用旧节点或仅代理策略导致报错
        if (!enabled()) return Collections.singletonList(DIRECT);
        String policy = policy(feed, channel);
        if (!AUTO.equals(policy) && !PROXY.equals(policy)) return Collections.singletonList(policy);
        List<String> result = new ArrayList<>();
        if (AUTO.equals(policy)) result.add(DIRECT);
        IptvStore.Feed profile = activeProfile();
        if (enabled() && profile != null) {
            String last = prefs.getString("last_route_" + channel, "");
            List<String> ranked = history.order(profile, channel);
            if (!ranked.isEmpty() && ranked.get(0).equals(last)) result.add(0,last);
            for (String route : ranked) {
                if (!result.contains(route)) result.add(route);
                if (result.size() >= 3) break;
            }
        }
        if (result.isEmpty()) result.add(PROXY); // fail closed
        return result;
    }

    static String label(String route) {
        return route.startsWith("node:") ? route.substring(route.indexOf(':', 5) + 1) : route;
    }

    private static final class Binding implements ServiceConnection {
        final CountDownLatch ready = new CountDownLatch(1);
        volatile IMihomo api;
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            api = IMihomo.Stub.asInterface(binder);
            ready.countDown();
        }
        @Override public void onServiceDisconnected(ComponentName name) { api = null; }
        @Override public void onBindingDied(ComponentName name) { api = null; ready.countDown(); }
    }

    private IMihomo service() throws Exception {
        Binding current;
        synchronized (this) {
            if (closed) throw new IOException();
            lastUse = SystemClock.elapsedRealtime();
            if (binding != null && binding.ready.getCount() == 0 && binding.api == null) release();
            if (binding == null) {
                current = new Binding();
                if (!context.bindService(new Intent(context, MihomoService.class), current,
                        Context.BIND_AUTO_CREATE)) throw new IOException();
                binding = current;
            } else current = binding;
        }
        if (!current.ready.await(5, TimeUnit.SECONDS) || current.api == null) throw new IOException();
        return current.api;
    }

    synchronized void releaseIdle() {
        if (SystemClock.elapsedRealtime() - lastUse > 60000) release();
    }

    synchronized void close() {
        closed = true;
        release();
    }

    private synchronized void release() {
        if (binding != null) context.unbindService(binding);
        binding = null;
    }

    JSONArray nodes(byte[] profile) throws Exception {
        byte[] response;
        synchronized (transfers) { response = service().nodes(profile); }
        if (response == null) throw new IOException();
        JSONArray nodes = new JSONArray(new String(response, StandardCharsets.UTF_8));
        if (nodes.length() == 0) throw new IOException();
        return nodes;
    }

    private record Endpoint(int port, String auth) {
        @Override public String toString() { return "OTV loopback"; }
    }

    static final class NodeFailure extends IOException {
        NodeFailure(String reason) { super(reason); }
    }

    private Endpoint endpoint(String route, IptvStore.Feed probe) throws Exception {
        byte[] response;
        if (DIRECT.equals(route)) {
            response = service().open(new byte[]{0}, "http-direct", false);
        } else {
            IptvStore.Feed profile = probe == null ? activeProfile() : probe;
            String name = label(route);
            if (profile == null || !profile.proxy() || !route.equals(node(profile,name))
                    || !profile.nodes().contains(name)) throw new NodeFailure("nodeMissing");
            if (probe == null && !enabled()) throw new NodeFailure("proxy");
            if (probe != null && !sameProfile(probe, activeProfile())) throw new NodeFailure("changed");
            synchronized (transfers) { response = service().open(profile.data(),name,probe != null); }
        }
        if (response == null) throw new IOException();
        JSONArray result = new JSONArray(new String(response, StandardCharsets.UTF_8));
        if (result.length()==1) throw new NodeFailure(result.getString(0));
        return new Endpoint(result.getInt(0),result.getString(1));
    }

    OkHttpClient client(String route, boolean http) throws Exception {
        return client(route,http,null,false,Traffic.GENERAL);
    }

    OkHttpClient probeClient(IptvStore.Feed profile,String name,boolean http,boolean latency) throws Exception {
        return client(node(profile,name),http,profile,latency,Traffic.GENERAL).newBuilder()
                .connectionPool(new okhttp3.ConnectionPool(0,1,TimeUnit.SECONDS))
                .retryOnConnectionFailure(false).build();
    }

    private enum Traffic { GENERAL, VIDEO, ACCOUNT }

    OkHttpClient tubeClient(String route) throws Exception {
        return youtubeClient(route,Traffic.VIDEO);
    }

    OkHttpClient accountClient(String route) throws Exception {
        return youtubeClient(route,Traffic.ACCOUNT);
    }

    private OkHttpClient youtubeClient(String route, Traffic traffic) throws Exception {
        if (!tubeAllowed(route)) throw new NodeFailure("proxy");
        return client(route,false,null,false,traffic).newBuilder()
                .dispatcher(new okhttp3.Dispatcher())
                .connectionPool(new okhttp3.ConnectionPool(5,30,TimeUnit.SECONDS))
                .build();
    }

    private OkHttpClient client(String route, boolean http, IptvStore.Feed probe,boolean latency,
                                Traffic traffic) throws Exception {
        boolean direct = DIRECT.equals(route);
        Endpoint local = direct && !http ? null : endpoint(route,probe);
        OkHttpClient base = Transport.BASE;
        OkHttpClient.Builder builder = base.newBuilder().followRedirects(false);
        if (local != null) {
            builder.dns(host -> {
                if ("127.0.0.1".equals(host))
                    return Collections.singletonList(InetAddress.getByAddress(new byte[]{127,0,0,1}));
                if (!direct) throw new UnknownHostException();
                return base.dns().lookup(host);
            });
            if (!direct) {
                Proxy proxy = new Proxy(Proxy.Type.HTTP,new InetSocketAddress("127.0.0.1",local.port()));
                builder.proxy(proxy).proxyAuthenticator((connection,challenge) -> {
                    if (challenge.request().header("Proxy-Authorization") != null) return null;
                    return challenge.request().newBuilder().header("Proxy-Authorization",local.auth()).build();
                });
            }
        }
        return builder.addInterceptor(chain -> {
            Request request = chain.request();
            for (int redirects = 0; redirects <= 5; redirects++) {
                if (traffic != Traffic.GENERAL && (!tubeAllowed(route) ||
                        !(traffic == Traffic.ACCOUNT ? TubeApi.allowed(request.url()) : TubeNetwork.allowed(request.url()))))
                    throw new IOException("YouTube route unavailable");
                checkUrl(request.url(),http);
                Request wire = request;
                if (!request.url().isHttps()) {
                    if (local == null || !http) throw new IOException();
                    wire = request.newBuilder().url("http://127.0.0.1:" + local.port() + "/")
                            .header("X-Otv-Target",request.url().toString())
                            .header("Proxy-Authorization",local.auth()).build();
                }
                Response response = chain.proceed(wire).newBuilder().request(request).build();
                String location = response.header("Location");
                if (traffic == Traffic.ACCOUNT || latency || !response.isRedirect() || location == null) return response;
                response.close();
                HttpUrl next = request.url().resolve(location);
                if (next != null && request.url().isHttps() && !next.isHttps()) throw new InsecureRedirect();
                checkUrl(next,http);
                if (traffic == Traffic.VIDEO && !next.host().equals(request.url().host()) && request.body() != null)
                    throw new IOException("Unexpected cross-host redirect");
                request = request.newBuilder().url(next).removeHeader("Authorization")
                        .removeHeader("Cookie").removeHeader("Proxy-Authorization").build();
            }
            throw new IOException();
        }).build();
    }

    record Download(byte[] data, HttpUrl base) {}

    Download download(String address, int limit, List<String> routes, boolean profile) throws Exception {
        for (String route : routes) {
            try {
                OkHttpClient client = client(route, false).newBuilder().callTimeout(25, TimeUnit.SECONDS).build();
                Request request = new Request.Builder().url(address)
                        .header("User-Agent", profile ? "mihomo/1.19.15" : "OTV/1").build();
                try (Response response = client.newCall(request).execute()) {
                    if (!response.isSuccessful() || response.body() == null) throw new IOException();
                    return new Download(bytes(response.body().byteStream(), limit), response.request().url());
                }
            } catch (Exception failure) {
                if (Thread.currentThread().isInterrupted() || failure instanceof InterruptedException) throw failure;
            }
        }
        throw new IOException();
    }

    static byte[] bytes(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int count; (count = in.read(buffer)) != -1;) {
            if (out.size() + count > limit) throw new IOException();
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }
}

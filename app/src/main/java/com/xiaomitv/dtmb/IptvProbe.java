package com.xiaomitv.dtmb;

import android.os.SystemClock;

import com.xiaomitv.dtmb.TvListings.Channel;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** One read-only measurement from the TV. Only catalog entries can be targets. */
final class IptvProbe {
    private static final int MANIFEST_LIMIT = 256 * 1024;
    private final IptvNetwork network;
    private final IptvStore.Feed feed;
    private final Channel channel;
    private final int source;
    private final String node;
    private final IptvStore.Feed profile;
    final long ticket;
    private volatile boolean cancelled;
    private volatile Call active;
    private long start, deadline;

    IptvProbe(IptvNetwork network, IptvStore.Feed feed, Channel channel, int source, long ticket) {
        this(network,feed,channel,source,ticket,null,null);
    }

    static IptvProbe node(IptvNetwork network, IptvStore.Feed feed, String node, long ticket) {
        if (!feed.proxy() || !feed.nodes().contains(node)) throw new IllegalArgumentException();
        return new IptvProbe(network,feed,null,0,ticket,feed,node);
    }

    IptvProbe(IptvNetwork network, IptvStore.Feed feed, Channel channel, int source,
              long ticket, IptvStore.Feed profile, String node) {
        this.profile = profile;
        this.node = node;
        if (feed == null || (channel != null && (!channel.iptv() || !feed.enabled() ||
                feed.id()!=channel.feed() || source<0 || source>=channel.streams().size()))) {
            throw new IllegalArgumentException();
        }
        this.network = network;
        this.feed = feed;
        this.channel = channel;
        this.source = source;
        this.ticket = ticket;
    }

    void cancel() {
        cancelled = true;
        Call call = active;
        if (call != null) call.cancel();
    }

    JSONObject run() throws Exception {
        JSONObject result = new JSONObject();
        String route = node != null ? IptvNetwork.node(profile,node) : feed.proxy() ? IptvNetwork.DIRECT :
                network.routes(feed.id(),channel == null ? 0 : channel.id()).get(0);
        boolean direct = IptvNetwork.DIRECT.equals(route);
        result.put("direct",direct);
        if (!direct) result.put("node",IptvNetwork.label(route));
        if (channel != null) result.put("source",source);
        start = SystemClock.elapsedRealtime();
        deadline = start + (node == null && channel == null ? 15000 : 8000);
        try {
            checkTime();
            OkHttpClient client;
            try { client = node == null ? network.client(route,channel != null && feed.http())
                    : network.probeClient(profile,node,channel != null && feed.http(),channel == null); }
            catch (IptvNetwork.NodeFailure failed) { throw new Failure(failed.getMessage()); }
            catch (Exception unavailable) { throw new Failure(direct ? "bridge" : "proxy"); }
            if (node != null && channel == null) latency(client,result);
            else if (channel == null) subscription(client,result);
            else stream(client,result);
        } catch (Failure e) {
            result.put("error",e.getMessage());
        } catch (InterruptedIOException timeout) {
            result.put("error","timeout");
        } catch (UnknownHostException dns) {
            result.put("error","dns");
        } catch (SSLException tls) {
            result.put("error","tls");
        } catch (IptvNetwork.InsecureRedirect blocked) {
            result.put("error","downgrade");
        } catch (IOException unavailable) {
            // OkHttp reports tunnel rejection before a Response exists. Do not expose raw URLs or errors.
            String detail = unavailable.getMessage();
            String reason = "network";
            if (!direct && detail != null && detail.contains("CONNECT: ")) {
                if (detail.endsWith("526")) reason = "nodeTls";
                else if (detail.endsWith("504")) reason = "timeout";
                else if (detail.endsWith("502")) reason = "nodeDial";
                else if (detail.endsWith("407")) reason = "bridge";
            }
            result.put("error",reason);
        } finally {
            active = null;
        }
        if (cancelled) return new JSONObject().put("error","stopped");
        if (!result.has("ms")) result.put("ms",elapsed());
        return result;
    }

    private static final class Failure extends IOException {
        Failure(String code) { super(code); }
    }

    private long elapsed() { return SystemClock.elapsedRealtime()-start; }

    private long checkTime() throws IOException {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new Failure("stopped");
        long left = deadline-SystemClock.elapsedRealtime();
        if (left <= 0) throw new InterruptedIOException();
        return left;
    }

    private Response open(OkHttpClient client, HttpUrl url, JSONObject result) throws Exception {
        Request request = new Request.Builder().url(url).header("User-Agent",feed.proxy() ? "mihomo/1.19.15" : "OTV/1")
                .header("Cache-Control","no-cache").build();
        Call call = client.newCall(request);
        active = call;
        call.timeout().timeout(checkTime(),TimeUnit.MILLISECONDS);
        Response response = call.execute();
        if (!result.has("first")) result.put("first",elapsed());
        if (!response.isSuccessful() || response.body() == null) {
            response.close();
            result.put("code",response.code());
            throw new Failure("http");
        }
        return response;
    }

    private void latency(OkHttpClient client, JSONObject result) throws Exception {
        // Same authenticated CONNECT tunnel as playback, no user-supplied target or direct fallback.
        try (Response response = open(client,HttpUrl.get("https://www.gstatic.com/generate_204"),result)) {
            if (response.code()!=204) {
                result.put("code",response.code());
                throw new Failure("unexpected");
            }
            result.put("ok",true).put("ms",result.getLong("first"));
        }
    }

    private void subscription(OkHttpClient client, JSONObject result) throws Exception {
        byte[] data;
        HttpUrl base;
        try (Response response = open(client,HttpUrl.get(feed.url()),result)) {
            base = response.request().url();
            int limit = feed.proxy() ? IptvNetwork.MAX_PROFILE : IptvCatalog.MAX_PLAYLIST;
            if (response.body().contentLength()>limit) throw new Failure("limit");
            data = IptvNetwork.bytes(response.body().byteStream(),limit);
            result.put("ms",elapsed());
        }
        checkTime();
        int count;
        try {
            count = feed.proxy() ? network.nodes(data).length()
                    : Playlist.parse(new String(data,StandardCharsets.UTF_8),base,feed.http()).entries().size();
        } catch (Exception invalid) { throw new Failure("format"); }
        result.put("count",count).put("ok",true);
    }

    // Follow an HLS master, a media playlist and a segment within one shared time budget.
    private void stream(OkHttpClient client, JSONObject result) throws Exception {
        HttpUrl url = HttpUrl.get(channel.streams().get(source));
        boolean encrypted = false;
        for (int hop=0; hop<3; hop++) {
            try (Response response = open(client,url,result)) {
                BufferedInputStream in = new BufferedInputStream(response.body().byteStream());
                in.mark(512);
                byte[] prefix = new byte[512];
                int n = 0;
                while (n < prefix.length) {
                    int size = in.read(prefix,n,prefix.length-n);
                    if (size<0) break;
                    n += size;
                }
                if (n==0) throw new Failure("empty");
                String text = new String(prefix,0,n,StandardCharsets.ISO_8859_1);
                String head = new String(prefix,0,n,StandardCharsets.UTF_8).replace("\ufeff","").trim();
                if (head.startsWith("#EXTM3U")) {
                    in.reset();
                    String manifest = new String(IptvNetwork.bytes(in,MANIFEST_LIMIT),StandardCharsets.UTF_8);
                    encrypted = manifest.contains("#EXT-X-KEY:METHOD=AES-128");
                    HttpUrl next = response.request().url().resolve(mediaUri(manifest));
                    if (next!=null && !next.isHttps() && !feed.http()) throw new Failure("cleartext");
                    IptvNetwork.checkUrl(next,feed.http());
                    url = next;
                    continue;
                }
                if (encrypted) throw new Failure("encrypted");
                if (head.startsWith("<") || head.startsWith("{") || head.startsWith("[{"))
                    throw new Failure("page");
                boolean ts = n>376 && prefix[0]==0x47 && prefix[188]==0x47 && prefix[376]==0x47;
                boolean mp4 = text.startsWith("ftyp",4) || text.startsWith("styp",4)
                        || text.startsWith("moof",4) || text.startsWith("mdat",4) || text.startsWith("sidx",4);
                if (!ts && !mp4 && !text.startsWith("FLV")) throw new Failure("unknown");
                result.put("ok",true).put("ms",elapsed()).put("media",ts ? "TS" : mp4 ? "MP4" : "FLV");
                return;
            }
        }
        throw new Failure("manifest");
    }

    private static String mediaUri(String manifest) throws Failure {
        boolean variant = false, segment = false;
        String latest = null;
        for (String raw : manifest.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) variant = true;
            else if (line.startsWith("#EXTINF:")) segment = true;
            else if (!line.isEmpty() && !line.startsWith("#")) {
                if (variant) return line;
                if (segment) latest = line;
                segment = false;
            }
        }
        if (latest == null) throw new Failure("manifest");
        return latest;
    }
}

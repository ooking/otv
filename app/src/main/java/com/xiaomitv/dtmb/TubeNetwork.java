package com.xiaomitv.dtmb;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.RequestBody;

/** Process-wide extractor, scoped transport. Resolution never falls back to the system network. */
final class TubeNetwork extends Downloader {
    private static final ThreadLocal<OkHttpClient> CURRENT = new ThreadLocal<>();
    static final String AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static class Initializer {
        static void ensureReady() { }
        static { NewPipe.init(new TubeNetwork()); }
    }

    static boolean allowed(HttpUrl url) {
        if (url == null || !url.isHttps() || url.port()!=443 || !url.username().isEmpty()
                || !url.password().isEmpty()) return false;
        String host=url.host();
        return host.equals("youtube.com") || host.endsWith(".youtube.com")
                || host.equals("youtubei.googleapis.com") || host.equals("www.googleapis.com")
                || host.endsWith(".googlevideo.com") || host.endsWith(".ytimg.com")
                || host.equals("yt3.ggpht.com") || host.equals("yt3.googleusercontent.com")
                || host.equals("youtu.be") || host.endsWith(".youtube-nocookie.com");
    }

    static <T> T extract(OkHttpClient client, Callable<T> work) throws Exception {
        Initializer.ensureReady();
        CURRENT.set(client);
        try { return work.call(); }
        finally { CURRENT.remove(); }
    }

    @Override public Response execute(Request request) throws IOException {
        OkHttpClient client=CURRENT.get();
        if (client==null || Thread.currentThread().isInterrupted()) throw new IOException("No active YouTube session");
        byte[] data=request.dataToSend();
        okhttp3.Request.Builder builder=new okhttp3.Request.Builder().url(request.url())
                .header("User-Agent",AGENT)
                .method(request.httpMethod(),data==null?null:RequestBody.create(data,null));
        for(var entry:request.headers().entrySet()){
            String key=entry.getKey();
            if(key.equalsIgnoreCase("Host") || key.equalsIgnoreCase("Proxy-Authorization")
                    || key.equalsIgnoreCase("Accept-Encoding"))continue;
            builder.removeHeader(key);
            for(String header:entry.getValue())builder.addHeader(key,header);
        }
        try(okhttp3.Response response=client.newCall(builder.build()).execute()){
            String body=response.body()==null?"":new String(
                    IptvNetwork.bytes(response.body().byteStream(),8*1024*1024), StandardCharsets.UTF_8);
            return new Response(response.code(),response.message(),response.headers().toMultimap(),
                    body,response.request().url().toString());
        }
    }
}

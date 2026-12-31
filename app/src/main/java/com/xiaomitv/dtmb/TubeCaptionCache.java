package com.xiaomitv.dtmb;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.ByteString;

/** Shared across playback attempts. Only resolved VTT tracks can enter this cache. */
final class TubeCaptionCache implements Interceptor {
    private static final int MAX_TRACKS = 32;
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_TRACK_BYTES = 4 * 1024 * 1024;
    private final DiskLruCache cache;
    private final Map<HttpUrl, String> tracks = new HashMap<>();

    TubeCaptionCache(File cacheDir) {
        cache = new DiskLruCache(new File(cacheDir, "youtube-vtt"), ".vtt",
                MAX_TRACKS, MAX_BYTES, MAX_TRACK_BYTES);
    }

    void register(String videoId, String language, String uri) {
        HttpUrl url = HttpUrl.get(uri);
        // Exclude temporary CDN signatures but distinguish source and translation tracks.
        HttpUrl.Builder identity = url.newBuilder().query(null).fragment(null)
                .addQueryParameter("video", videoId).addQueryParameter("language", language);
        for (String param : new String[]{"lang", "kind", "name", "tlang", "vssId", "variant"})
            identity.addQueryParameter(param, url.queryParameter(param));
        tracks.put(url, identity.build().toString());
    }

    @Override public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        String key = tracks.get(request.url());
        if (key == null || !request.method().equals("GET") || request.header("Range") != null)
            return chain.proceed(request);

        byte[] cached = cache.get(key);
        if (cached != null && isVtt(cached)) {
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").header("Content-Type", "text/vtt")
                    .header("Content-Length", Integer.toString(cached.length))
                    .body(ResponseBody.create(cached, MediaType.get("text/vtt"))).build();
        }

        Response response = chain.proceed(request);
        if (response.code() == 200 && response.body() != null
                && response.body().contentLength() <= MAX_TRACK_BYTES) {
            try {
                byte[] data = response.peekBody(MAX_TRACK_BYTES + 1L).bytes();
                if (data.length <= MAX_TRACK_BYTES && isVtt(data)) cache.put(key, data);
            } catch (IOException error) {
                response.close();
                throw error;
            }
        }
        return response;
    }

    private static boolean isVtt(byte[] data) {
        ByteString header = ByteString.of(data, 0, Math.min(data.length, 10));
        return header.utf8().startsWith("WEBVTT") || header.utf8().startsWith("\uFEFFWEBVTT");
    }

}

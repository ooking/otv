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

/**
 * 字幕磁盘缓存与自动重试拦截器（同时服务主字幕与次字幕）。
 * 仅已解析注册的 VTT 轨道可进入缓存；遇到网络波动、429/5xx 或空响应时自动退避重试。
 */
final class TubeCaptionCache implements Interceptor {
    private static final int MAX_TRACKS = 32;
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_TRACK_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ATTEMPTS = 4;
    private static final long[] RETRY_DELAYS_MS = {400L, 900L, 1600L};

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
            return vttResponse(request, cached);
        }

        IOException lastError = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (chain.call().isCanceled() || Thread.currentThread().isInterrupted()) {
                throw new IOException("Caption request canceled");
            }
            if (attempt > 0) {
                sleepBackoff(attempt - 1, chain);
            }
            Response response = null;
            try {
                response = chain.proceed(request);
                int code = response.code();
                if (code == 200 && response.body() != null
                        && response.body().contentLength() <= MAX_TRACK_BYTES) {
                    byte[] data = response.peekBody(MAX_TRACK_BYTES + 1L).bytes();
                    if (data.length <= MAX_TRACK_BYTES && isVtt(data)) {
                        cache.put(key, data);
                        response.close();
                        return vttResponse(request, data);
                    }
                    // YouTube timedtext 偶发返回 200 空响应或非 VTT 错误内容，尝试重试
                    if (attempt + 1 < MAX_ATTEMPTS) {
                        response.close();
                        continue;
                    }
                    return response;
                }
                if (isRetryableCode(code) && attempt + 1 < MAX_ATTEMPTS) {
                    response.close();
                    continue;
                }
                return response;
            } catch (IOException error) {
                if (response != null) response.close();
                lastError = error;
                if (chain.call().isCanceled() || Thread.currentThread().isInterrupted()
                        || attempt + 1 >= MAX_ATTEMPTS) {
                    throw error;
                }
            }
        }
        throw lastError != null ? lastError : new IOException("Caption download failed");
    }

    private static Response vttResponse(Request request, byte[] data) {
        return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "text/vtt")
                .header("Content-Length", Integer.toString(data.length))
                .body(ResponseBody.create(data, MediaType.get("text/vtt")))
                .build();
    }

    private static boolean isRetryableCode(int code) {
        return code == 408 || code == 429 || (code >= 500 && code < 600);
    }

    private static void sleepBackoff(int retryIndex, Chain chain) throws IOException {
        long delay = RETRY_DELAYS_MS[Math.min(retryIndex, RETRY_DELAYS_MS.length - 1)];
        try {
            Thread.sleep(delay);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Caption retry interrupted", interrupted);
        }
        if (chain.call().isCanceled()) {
            throw new IOException("Caption request canceled");
        }
    }

    private static boolean isVtt(byte[] data) {
        if (data == null || data.length < 6) return false;
        ByteString header = ByteString.of(data, 0, Math.min(data.length, 10));
        return header.utf8().startsWith("WEBVTT") || header.utf8().startsWith("\uFEFFWEBVTT");
    }
}

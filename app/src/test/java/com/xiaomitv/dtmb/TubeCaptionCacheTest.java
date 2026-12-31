package com.xiaomitv.dtmb;

import java.io.File;
import java.nio.file.Files;
import okhttp3.*;

public final class TubeCaptionCacheTest {
    private static final String URL = "https://www.youtube.com/api/timedtext?lang=en";
    private static int downloads;

    private static String fetch(File root, String video, String suffix, String data) throws Exception {
        String url = URL + suffix;
        TubeCaptionCache cache = new TubeCaptionCache(root);
        cache.register(video, "en", url);
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(cache).addInterceptor(chain -> {
            downloads++;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(ResponseBody.create(data, MediaType.get("text/vtt"))).build();
        }).build();
        try (Response response = client.newCall(new Request.Builder().url(url).build()).execute()) {
            return response.body().string();
        }
    }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("caption-test").toFile();
        File dir = new File(root, "youtube-vtt");
        String vtt = "WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n";
        try {
            fetch(root, "a", "&sig=1", "");
            fetch(root, "a", "&sig=2", vtt);
            if (!vtt.equals(fetch(root, "a", "&sig=3", "")) || downloads != 2)
                throw new AssertionError("Empty response or renewed signature");
            fetch(root, "a", "&kind=asr", vtt);
            fetch(root, "a", "&tlang=zh-Hans", vtt);
            fetch(root, "a", "&tlang=zh-Hant", vtt);
            if (downloads != 5) throw new AssertionError("Track collision");
            for (int i = 0; i < 28; i++) fetch(root, "v" + i, "", vtt);
            for (File file : dir.listFiles()) file.setLastModified(1000000);
            fetch(root, "a", "", vtt);
            fetch(root, "new", "", vtt);
            fetch(root, "a", "", vtt);
            if (dir.list().length != 32 || downloads != 34) throw new AssertionError("LRU");
            String large = vtt + "x".repeat(4 * 1024 * 1024);
            fetch(root, "large", "", large);
            fetch(root, "large", "", vtt);
            if (downloads != 36) throw new AssertionError("Oversized track");
            for (int i = 0; i < 12; i++) fetch(root, "big" + i, "", large.substring(0, 3000000));
            long total = 0;
            for (File file : dir.listFiles()) total += file.length();
            if (total > 32 * 1024 * 1024) throw new AssertionError("Byte limit");
            System.out.println("TubeCaptionCacheTest passed");
        } finally {
            if (dir.exists()) for (File file : dir.listFiles()) file.delete();
            dir.delete();
            root.delete();
        }
    }
}

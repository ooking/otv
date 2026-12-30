package com.xiaomitv.dtmb;

import android.graphics.Bitmap;
import android.os.Handler;
import android.util.Log;
import android.util.LruCache;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

final class ChannelPreviews {
    private static final int WIDTH = 160, HEIGHT = 90;
    private final LruCache<String, Bitmap> images = new LruCache<>(32);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler handler;
    private volatile long generation;
    private volatile boolean unavailable;
    private Runnable pending;
    private IptvNetwork network;
    private TubeCatalog youtube;
    private final java.util.concurrent.ThreadPoolExecutor logos = new java.util.concurrent.ThreadPoolExecutor(
            1, 2, 20, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(16),
            new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());

    void network(IptvNetwork network, TubeCatalog youtube) {
        this.network = network;
        this.youtube = youtube;
    }

    void loadLogo(TvListings.Channel channel, android.widget.ImageView image) {
        if (channel.logo().isEmpty() || network == null) return;
        String key = channel.guideKey() + ":" + channel.logo();
        android.content.Context app = image.getContext().getApplicationContext();
        image.setTag(key);
        Bitmap cached = images.get(key);
        if (cached != null) { image.setImageBitmap(cached); return; }
        image.postDelayed(() -> {
            if (!image.isShown() || !key.equals(image.getTag()) || logos.isShutdown()) return;
            logos.execute(() -> {
                try {
                    byte[] data;
                    if (channel.logo().startsWith("local:")) data = ChannelEdits.logo(app,channel.id());
                    else if (channel.youtube()) data = youtube.coverBytes(channel.alias());
                    else data = network.download(channel.logo(),384 * 1024,
                            network.routes(channel.feed(),channel.id()),false).data();
                    android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    android.graphics.BitmapFactory.decodeByteArray(data,0,data.length,bounds);
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                            || bounds.outWidth > 4096 || bounds.outHeight > 4096) return;
                    bounds.inJustDecodeBounds = false;
                    bounds.inSampleSize = 1;
                    while (Math.max(bounds.outWidth,bounds.outHeight) / bounds.inSampleSize > 192)
                        bounds.inSampleSize *= 2;
                    Bitmap logo = android.graphics.BitmapFactory.decodeByteArray(data,0,data.length,bounds);
                    if (logo == null) return;
                    images.put(key,logo);
                    handler.post(() -> { if (key.equals(image.getTag())) image.setImageBitmap(logo); });
                } catch (Exception unavailable) { /* Optional artwork. */ }
            });
        }, 250);
    }

    ChannelPreviews(Handler handler) {
        this.handler = handler;
    }

    Bitmap get(TvListings.Channel channel) {
        return images.get(channel.guideKey());
    }

    void forget(TvListings.Channel channel) {
        images.remove(channel.guideKey());
    }

    void cancel() {
        generation++;
        if (pending != null) handler.removeCallbacks(pending);
        pending = null;
    }

    void schedule(TvListings.Channel channel, BooleanSupplier ready, Runnable updated) {
        cancel();
        if (unavailable) return;
        long request = generation;
        pending = () -> {
            if (!ready.getAsBoolean()) return;
            worker.execute(() -> {
                if (request != generation) return;
                Bitmap image = capture();
                if (image == null) return;
                handler.post(() -> {
                    if (request != generation || !ready.getAsBoolean()) return;
                    images.put(channel.guideKey(), image);
                    updated.run();
                });
            });
        };
        handler.postDelayed(pending, 2000);
    }

    private Bitmap capture() {
        try {
            Class<?> context = Class.forName("mitv.tv.TvContext");
            Object instance = context.getMethod("getInstance").invoke(null);
            Object manager = context.getMethod("getTvViewManager").invoke(instance);
            if (manager == null) return null;
            Method capture = Class.forName("mitv.tv.TvViewManager")
                    .getMethod("screenCapture", int.class, int.class);
            Bitmap frame = (Bitmap) capture.invoke(manager, WIDTH, HEIGHT);
            return frame == null ? null : Bitmap.createScaledBitmap(frame, WIDTH, HEIGHT, true);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            unavailable = true;
            Log.i("DtmbPreview", "Channel capture unavailable", failure);
            return null;
        }
    }

    void close() {
        cancel();
        worker.shutdownNow();
        logos.shutdownNow();
        images.evictAll();
    }
}

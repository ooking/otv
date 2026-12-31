package com.xiaomitv.dtmb;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** Keep watched covers separate so scrolling search results cannot displace them. */
final class TubeCoverCache<T> {
    static final int MAX_IMAGE = 256 * 1024;
    record Cover<T>(byte[] bytes, T image) {}
    interface Decoder<T> { T decode(byte[] data); }
    interface Download { byte[] fetch(String id) throws IOException; }

    private final DiskLruCache watched, browsing;
    private final Decoder<T> decoder;
    private final Download download;
    private final ConcurrentHashMap<String, FutureTask<Cover<T>>> pending = new ConcurrentHashMap<>();

    TubeCoverCache(File root, int historyLimit, Decoder<T> decoder, Download download) {
        this.decoder = decoder;
        this.download = download;
        watched = new DiskLruCache(new File(root, "youtube-watched"), ".jpg",
                historyLimit, (long) historyLimit * MAX_IMAGE, MAX_IMAGE);
        browsing = new DiskLruCache(new File(root, "youtube-covers"), ".jpg",
                300, 16 * 1024 * 1024, MAX_IMAGE);
    }

    private Cover<T> read(DiskLruCache store, String id) {
        byte[] bytes = store.get(id);
        if (bytes == null) return null;
        T image = decoder.decode(bytes);
        if (image != null) return new Cover<>(bytes, image);
        store.remove(id);
        return null;
    }

    Cover<T> local(String id) {
        Cover<T> hit = read(watched, id);
        return hit != null ? hit : read(browsing, id);
    }

    // A card, a channel logo and playback can all request the same image concurrently.
    Cover<T> load(String id) throws IOException {
        FutureTask<Cover<T>> task = new FutureTask<>(() -> {
            Cover<T> hit = local(id);
            if (hit != null) return hit;
            byte[] bytes = download.fetch(id);
            T image = decoder.decode(bytes);
            if (image == null) throw new IOException("Invalid YouTube cover");
            browsing.put(id, bytes);
            return new Cover<>(bytes, image);
        });
        FutureTask<Cover<T>> active = pending.putIfAbsent(id, task);
        try {
            if (active == null) task.run();
            return (active == null ? task : active).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } catch (ExecutionException failed) {
            throw new IOException(failed.getCause());
        } finally {
            if (active == null) pending.remove(id, task);
        }
    }

    Cover<T> promoteLocal(String id) {
        Cover<T> hit = read(watched, id);
        if (hit != null) return hit;
        Cover<T> cover = read(browsing, id);
        if (cover != null) promote(id, cover);
        return cover;
    }

    private void promote(String id, Cover<T> cover) {
        if (watched.put(id, cover.bytes())) browsing.remove(id);
    }

    Cover<T> remember(String id) throws IOException {
        Cover<T> hit = promoteLocal(id);
        if (hit != null) return hit;
        Cover<T> cover = load(id);
        promote(id, cover);
        return cover;
    }
}

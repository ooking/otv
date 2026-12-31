package com.xiaomitv.dtmb;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;

import okio.ByteString;

/** Bounded, best-effort binary storage. Use a dedicated directory per policy, off the UI thread. */
final class DiskLruCache {
    private static final Object LOCK = new Object();
    private final File directory;
    private final String suffix;
    private final int maxEntries, maxEntryBytes;
    private final long maxBytes;

    DiskLruCache(File directory, String suffix, int maxEntries, long maxBytes, int maxEntryBytes) {
        if (maxEntries < 1 || maxEntryBytes < 1 || maxEntryBytes > maxBytes
                || !suffix.matches("\\.[a-z0-9]+")) throw new IllegalArgumentException();
        this.directory = directory;
        this.suffix = suffix;
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
        this.maxEntryBytes = maxEntryBytes;
    }

    private File file(String key) {
        return new File(directory, ByteString.encodeUtf8(key).sha256().hex() + suffix);
    }

    byte[] get(String key) {
        File file = file(key);
        synchronized (LOCK) {
            try {
                long size = file.length();
                if (size <= 0 || size > maxEntryBytes) return null;
                byte[] data = Files.readAllBytes(file.toPath());
                file.setLastModified(System.currentTimeMillis());
                return data;
            } catch (IOException ignored) {
                return null;
            }
        }
    }

    boolean put(String key, byte[] data) {
        if (data.length == 0 || data.length > maxEntryBytes) return false;
        File target = file(key);
        synchronized (LOCK) {
            File temp = new File(directory, "pending.tmp");
            try {
                Files.createDirectories(directory.toPath());
                Files.write(temp.toPath(), data);
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                trim(target, data.length);
                return true;
            } catch (IOException ignored) {
                temp.delete();
                return false;
            }
        }
    }

    void remove(String key) {
        synchronized (LOCK) { file(key).delete(); }
    }

    private record Entry(File file, long modified, long size) {}

    private void trim(File newest, long bytes) {
        File[] files = directory.listFiles((dir, name) -> name.endsWith(suffix));
        if (files == null) return;
        ArrayList<Entry> others = new ArrayList<>();
        for (File file : files) {
            if (file.equals(newest)) continue;
            long size = file.length();
            bytes += size;
            others.add(new Entry(file, file.lastModified(), size));
        }
        if (others.size() < maxEntries && bytes <= maxBytes) return;
        others.sort(Comparator.comparingLong(Entry::modified));
        int count = others.size() + 1;
        for (Entry entry : others) {
            if (count <= maxEntries && bytes <= maxBytes) break;
            if (entry.file.delete()) {
                bytes -= entry.size;
                count--;
            }
        }
    }
}

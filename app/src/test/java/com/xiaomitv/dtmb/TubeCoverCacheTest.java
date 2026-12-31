package com.xiaomitv.dtmb;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class TubeCoverCacheTest {
    private static final byte[] IMAGE = {1, 2, 3};

    private static TubeCoverCache<String> store(File root, TubeCoverCache.Download download) {
        return new TubeCoverCache<>(root, 100,
                bytes -> Arrays.equals(bytes, IMAGE) ? "decoded" : null, download);
    }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("cover-test").toFile();
        var workers = Executors.newFixedThreadPool(2);
        AtomicInteger downloads = new AtomicInteger();
        try {
            var online = store(root, id -> { downloads.incrementAndGet(); return IMAGE; });
            online.load("a");
            online.remember("a");
            online.remember("b");
            if (downloads.get() != 2) throw new AssertionError("Promotion downloaded again");
            for (int i = 0; i < 305; i++) online.load("browse" + i);
            var offline = store(root, id -> { throw new IOException("Offline"); });
            if (!offline.load("a").image().equals("decoded") || offline.load("b") == null
                    || offline.load("browse304") == null || offline.local("browse0") != null)
                throw new AssertionError("Offline lookup or isolation");
            for (File file : new File(root, "youtube-watched").listFiles())
                Files.write(file.toPath(), new byte[]{0});
            if (offline.local("a") != null) throw new AssertionError("Corrupt hit");
            online.remember("a");
            if (offline.local("a") == null) throw new AssertionError("Recovery failed");
            try {
                store(root, id -> new byte[]{0}).load("bad");
                throw new AssertionError("Accepted invalid download");
            } catch (IOException expected) { }
            if (offline.local("bad") != null) throw new AssertionError("Cached invalid image");

            CountDownLatch downloading = new CountDownLatch(1), resume = new CountDownLatch(1);
            downloads.set(0);
            var simultaneous = store(root, id -> {
                downloads.incrementAndGet();
                downloading.countDown();
                try { resume.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { throw new IOException(e); }
                return IMAGE;
            });
            var first = workers.submit(() -> simultaneous.load("shared"));
            if (!downloading.await(5, TimeUnit.SECONDS)) throw new AssertionError("Download stalled");
            var second = workers.submit(() -> { simultaneous.remember("shared"); return true; });
            if (simultaneous.local("a") == null) throw new AssertionError("Blocked local read");
            resume.countDown();
            first.get();
            second.get();
            if (downloads.get() != 1 || offline.load("shared") == null)
                throw new AssertionError("Concurrent duplicate");
            System.out.println("TubeCoverCacheTest passed");
        } finally {
            workers.shutdownNow();
            for (File dir : root.listFiles()) {
                for (File file : dir.listFiles()) file.delete();
                dir.delete();
            }
            root.delete();
        }
    }
}

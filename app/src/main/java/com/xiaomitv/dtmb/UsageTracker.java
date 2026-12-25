package com.xiaomitv.dtmb;

import android.content.Context;
import android.database.sqlite.SQLiteException;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Main-thread lifecycle and context changes. Writes and snapshots share one FIFO queue. */
final class UsageTracker {
    enum Dimension {
        CHANNEL("channel", R.string.usage_channel),
        DATE("date", R.string.usage_day, "label DESC"),
        WEEKDAY("weekday", R.string.usage_weekday, "CAST(label AS INTEGER)"),
        HOUR("hour", R.string.usage_hour, "CAST(label AS INTEGER)"),
        STATE("state", R.string.usage_state);

        final String key;
        final int title;
        final String order;

        Dimension(String key, int title) {
            this(key, title, "duration DESC, label");
        }

        Dimension(String key, int title, String order) {
            this.key = key;
            this.title = title;
            this.order = order;
        }
    }

    private final UsageTimeline timeline = new UsageTimeline();
    private final UsageStore store;
    private final Handler main;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean foreground;
    private Map<String, String> context;
    private final Runnable checkpoint = new Runnable() {
        @Override public void run() {
            if (context == null) return;
            record(context);
            main.postDelayed(this, 60_000);
        }
    };

    UsageTracker(Context app, Handler main) {
        store = new UsageStore(app);
        this.main = main;
    }

    void resume() {
        if (foreground) return;
        foreground = true;
        live(null);
        main.postDelayed(checkpoint, 60_000);
    }

    void live(TvListings.Channel channel) {
        Map<String, String> tags = new HashMap<>();
        tags.put(Dimension.STATE.key, channel == null ? "idle" : "live");
        if (channel != null) tags.put(Dimension.CHANNEL.key, channel.label());
        setContext(tags);
    }

    void setContext(Map<String, String> tags) {
        if (!foreground || tags.equals(context)) return;
        if (tags.containsKey(Dimension.DATE.key) || tags.containsKey(Dimension.WEEKDAY.key)
                || tags.containsKey(Dimension.HOUR.key)) {
            throw new IllegalArgumentException("Time dimensions are derived automatically");
        }
        record(new HashMap<>(tags));
    }

    void pause() {
        foreground = false;
        main.removeCallbacks(checkpoint);
        record(null);
    }

    private void record(Map<String, String> next) {
        context = next;
        var interval = timeline.transition(System.currentTimeMillis(), SystemClock.uptimeMillis(),
                ZoneId.systemDefault(), next);
        if (interval == null) return;
        worker.execute(() -> {
            try {
                store.append(interval);
            } catch (SQLiteException error) {
                Log.w("Usage", "Cannot store usage", error);
            }
        });
    }

    void report(int days, Dimension dimension, Consumer<UsageStore.Report> callback) {
        record(context);
        worker.execute(() -> {
            try {
                var result = store.read(days, dimension);
                main.post(() -> callback.accept(result));
            } catch (SQLiteException error) {
                Log.w("Usage", "Cannot read usage", error);
                main.post(() -> callback.accept(null));
            }
        });
    }

    void close() {
        pause();
        worker.execute(store::close);
        worker.shutdown();
    }
}

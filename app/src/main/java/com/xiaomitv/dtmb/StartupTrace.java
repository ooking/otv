package com.xiaomitv.dtmb;

import android.os.SystemClock;
import android.util.Log;

/** One foreground entry. Log durations and source types only, never channel or network data. */
final class StartupTrace {
    private final long start = now();
    private long tuning;
    private boolean finished;
    private boolean merged;

    static long now() { return SystemClock.elapsedRealtime(); }

    void mark(String stage) {
        Log.i("OtvStartup", "session=" + start + " stage=" + stage + " elapsed_ms=" + (now() - start));
    }

    void duration(String stage, long since) {
        mark(stage + " duration_ms=" + (now() - since));
    }

    void merged(long since) {
        if (merged) return;
        merged = true;
        duration("lineup", since);
    }

    void tune(String source) {
        if (finished) return;
        tuning = now();
        mark("tune source=" + source);
    }

    void finish(String result) {
        if (finished) return;
        finished = true;
        if (tuning == 0) mark(result);
        else duration(result, tuning);
    }
}

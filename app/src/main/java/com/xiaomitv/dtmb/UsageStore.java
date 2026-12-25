package com.xiaomitv.dtmb;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Accessed only on the statistics worker. No session log or per-event timestamps. */
final class UsageStore extends SQLiteOpenHelper {
    record Report(long total, long watching, LocalDate today, List<UsageSeries.Entry> bars) {}

    UsageStore(Context context) {
        super(context.getApplicationContext(), "usage.db", null, 1);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE usage (dimension TEXT, day TEXT, label TEXT, millis INTEGER NOT NULL,"
                + " PRIMARY KEY(dimension, day, label)) WITHOUT ROWID");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException("Missing usage migration");
    }

    void append(UsageTimeline.Interval interval) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            UsageTimeline.split(interval, (day, weekday, hour, millis) -> {
                add(db, day, "date", day, millis);
                add(db, day, "weekday", Integer.toString(weekday), millis);
                add(db, day, "hour", Integer.toString(hour), millis);
                for (var tag : interval.tags().entrySet()) {
                    add(db, day, tag.getKey(), tag.getValue(), millis);
                }
            });
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static void add(SQLiteDatabase db, String day, String key, String label, long millis) {
        // Android 8 SQLite predates ON CONFLICT DO UPDATE.
        db.execSQL("INSERT OR IGNORE INTO usage VALUES (?,?,?,0)", new Object[]{key, day, label});
        db.execSQL("UPDATE usage SET millis=millis+? WHERE dimension=? AND day=? AND label=?",
                new Object[]{millis, key, day, label});
    }

    Report read(int days, UsageTracker.Dimension dimension) {
        LocalDate today = LocalDate.now();
        String since = days == 0 ? "" : today.minusDays(days - 1L).toString();
        String until = days == 0 ? "9999-12-31" : today.toString();
        SQLiteDatabase db = getReadableDatabase();
        long total;
        long watching;
        try (Cursor c = db.rawQuery("SELECT SUM(CASE WHEN dimension='date' THEN millis ELSE 0 END),"
                + " SUM(CASE WHEN dimension='channel' THEN millis ELSE 0 END) FROM usage"
                + " WHERE dimension IN ('date','channel') AND day BETWEEN ? AND ?",
                new String[]{since, until})) {
            c.moveToFirst();
            total = c.getLong(0);
            watching = c.getLong(1);
        }
        List<UsageSeries.Entry> bars = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT label, SUM(millis) AS duration FROM usage"
                + " WHERE dimension=? AND day BETWEEN ? AND ? GROUP BY label ORDER BY " + dimension.order,
                new String[]{dimension.key, since, until})) {
            while (c.moveToNext()) bars.add(new UsageSeries.Entry(c.getString(0), c.getLong(1)));
        }
        return new Report(total, watching, today, bars);
    }
}

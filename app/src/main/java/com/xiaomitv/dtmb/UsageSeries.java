package com.xiaomitv.dtmb;

import java.time.LocalDate;
import java.util.List;

/** Chart arithmetic kept independent of Android. Detail rows always retain their exact durations. */
final class UsageSeries {
    record Entry(String label, long millis) {}
    record Window(LocalDate first, long[] values) {}

    static double fraction(long value, long total) {
        return total > 0 ? (double) value / total : 0;
    }

    static long[] slots(List<Entry> entries, int first, int count) {
        long[] values = new long[count];
        for (Entry entry : entries) {
            int index = Integer.parseInt(entry.label()) - first;
            if (index >= 0 && index < count) values[index] = entry.millis();
        }
        return values;
    }

    // Date rows arrive newest first. Bound rendering even with years of history.
    static Window dates(List<Entry> entries, int selected, LocalDate today, int days) {
        long newest = days == 0 ? LocalDate.parse(entries.get(0).label()).toEpochDay() : today.toEpochDay();
        long oldest = days == 0 ? LocalDate.parse(entries.get(entries.size() - 1).label()).toEpochDay()
                : newest - days + 1;
        long focus = LocalDate.parse(entries.get(selected).label()).toEpochDay();
        long start = Math.max(oldest, Math.min(newest - 29, focus - 14));
        long[] values = new long[(int) Math.min(30, newest - start + 1)];
        for (int i = selected; i >= 0; i--) {
            if (!place(entries.get(i), start, values)) break;
        }
        for (int i = selected + 1; i < entries.size(); i++) {
            if (!place(entries.get(i), start, values)) break;
        }
        return new Window(LocalDate.ofEpochDay(start), values);
    }

    private static boolean place(Entry entry, long start, long[] values) {
        long index = LocalDate.parse(entry.label()).toEpochDay() - start;
        if (index < 0 || index >= values.length) return false;
        values[(int) index] = entry.millis();
        return true;
    }
}

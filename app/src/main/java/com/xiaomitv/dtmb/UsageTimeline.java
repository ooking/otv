package com.xiaomitv.dtmb;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** One foreground interval at a time. Wall time locates buckets, uptime measures duration. */
final class UsageTimeline {
    record Interval(long startMillis, long durationMillis, ZoneId zone, Map<String, String> tags) {}

    interface BucketSink {
        void add(String date, int weekday, int hour, long millis);
    }

    private long start;
    private long tick;
    private ZoneId zone;
    private Map<String, String> tags;

    // A null context denotes background. Replace the entire context to avoid stale tags.
    Interval transition(long wall, long uptime, ZoneId nextZone, Map<String, String> next) {
        Interval previous = tags != null && uptime > tick
                ? new Interval(start, uptime - tick, zone, tags) : null;
        start = wall;
        tick = uptime;
        zone = nextZone;
        tags = next == null ? null : Collections.unmodifiableMap(new HashMap<>(next));
        return previous;
    }

    static void split(Interval interval, BucketSink sink) {
        long cursor = interval.startMillis();
        long end = cursor + interval.durationMillis();
        while (cursor < end) {
            ZonedDateTime local = Instant.ofEpochMilli(cursor).atZone(interval.zone());
            long boundary = local.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli();
            long until = Math.min(end, boundary);
            sink.add(local.toLocalDate().toString(), local.getDayOfWeek().getValue(),
                    local.getHour(), until - cursor);
            cursor = until;
        }
    }
}

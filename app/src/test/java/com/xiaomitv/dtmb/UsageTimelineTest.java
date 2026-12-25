package com.xiaomitv.dtmb;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class UsageTimelineTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Hong_Kong");

    public static void main(String[] args) {
        UsageTimeline timeline = new UsageTimeline();
        Map<String, String> tags = new HashMap<>();
        tags.put("channel", "A");
        check(timeline.transition(0, 10, ZONE, tags) == null);
        tags.clear();
        var first = timeline.transition(1000, 110, ZONE, tags);
        check(first.durationMillis() == 100 && first.tags().get("channel").equals("A"));
        tags.put("channel", "B");
        var waiting = timeline.transition(500, 130, ZONE, tags);
        check(waiting.durationMillis() == 20 && waiting.tags().isEmpty());
        var second = timeline.transition(600, 230, ZONE, null);
        check(second.tags().get("channel").equals("B") && second.durationMillis() == 100);
        check(timeline.transition(9000, 9000, ZONE, tags) == null);
        check(timeline.transition(9000, 9000, ZONE, null) == null);

        var crossing = new UsageTimeline.Interval(Instant.parse("2026-12-13T15:59:59Z").toEpochMilli(),
                3_602_000, ZONE, tags);
        List<String> buckets = new ArrayList<>();
        UsageTimeline.split(crossing, (day, weekday, hour, ms) ->
                buckets.add(day + "/" + weekday + "/" + hour + "/" + ms));
        check(buckets.equals(List.of("2026-12-13/7/23/1000", "2026-12-14/1/0/3600000",
                "2026-12-14/1/1/1000")));
        System.out.println("Usage timeline checks passed");
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}

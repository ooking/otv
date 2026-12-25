package com.xiaomitv.dtmb;

import com.xiaomitv.dtmb.TvListings.Channel;
import com.xiaomitv.dtmb.TvListings.Program;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class GuideAndReminderTest {
    private static final long NOW = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli();
    private static final long MINUTE = 60_000;
    private static final Channel A = new Channel(1, "81", "A");
    private static final Channel B = new Channel(2, "82", "B");

    public static void main(String[] args) {
        historyAndFuture();
        denseSchedule();
        dayNavigation();
        simultaneousReminders();
        sameChannelAndLateReminders();
        System.out.println("Guide and reminder checks passed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void historyAndFuture() {
        long first = NOW - TimeUnit.DAYS.toMillis(14);
        long last = NOW + TimeUnit.DAYS.toMillis(7);
        check(!GuideCache.inWindow(first - MINUTE, first, NOW), "expired program");
        check(GuideCache.inWindow(first - MINUTE, first + 1, NOW), "overlapping left edge");
        check(GuideCache.inWindow(NOW - MINUTE, NOW, NOW), "just ended");
        check(GuideCache.inWindow(last - 1, last + MINUTE, NOW), "overlapping right edge");
        check(!GuideCache.inWindow(last, last + MINUTE, NOW), "outside future window");
        check(!GuideCache.inWindow(NOW, NOW, NOW), "zero duration");
    }

    private static void denseSchedule() {
        List<Program> history = new ArrayList<>();
        for (int i = 0; i < 14 * 24 * 12; i++) {
            long time = NOW - (i + 1) * 5 * MINUTE;
            history.add(new Program("Past", time, time + 5 * MINUTE, ""));
        }
        Program current = new Program("Live", NOW, NOW + MINUTE, "");
        Program next = new Program("Next", current.end(), current.end() + MINUTE, "");
        List<Program> merged = GuideCache.merge(GuideCache.merge(null, history), List.of(current, next));
        check(merged.size() == history.size() + 2, "short programs must not displace future slots");
        check(merged.get(0).start() == NOW - GuideCache.HISTORY, "oldest slot");
        check(GuideTimeline.slotAt(merged, NOW, NOW, next.end()).program().equals(current), "current slot");
        check(GuideTimeline.nextProgram(merged, NOW, next.end()).equals(next), "next slot");
        Program revised = new Program("Revision", NOW, NOW + MINUTE, "");
        List<Program> updated = GuideCache.merge(merged, List.of(revised));
        check(updated.get(history.size()).equals(revised) && updated.size() == merged.size(),
                "replacement does not remove neighboring programs");
    }

    private static void dayNavigation() {
        long first = NOW - GuideCache.HISTORY;
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long previous = GuideTimeline.onDay(NOW, LocalDate.of(2026, 12, 11), zone, first, NOW + 1);
        check(previous == NOW - TimeUnit.DAYS.toMillis(1), "same hour on previous day");
        check(GuideTimeline.onDay(NOW, LocalDate.of(2026, 11, 27), zone, first, NOW + 1)
                == first, "earliest time clamp");
        check(GuideTimeline.onDay(NOW, LocalDate.of(2026, 12, 13), zone, first, NOW + 1)
                == NOW, "latest time clamp");
    }

    private static Program startsIn(int minutes) {
        long start = NOW + minutes * MINUTE;
        return new Program("Program", start, start + MINUTE, "");
    }

    private static void simultaneousReminders() {
        ReminderSchedule schedule = new ReminderSchedule();
        Program first = startsIn(5);
        Program second = startsIn(10);
        check(!schedule.add(A, startsIn(0), NOW), "must be in the future");
        check(schedule.add(A, first, NOW) && schedule.add(B, first, NOW), "same time, two channels");
        check(!schedule.add(A, first, NOW), "duplicate ignored");
        schedule.add(A, second, NOW);
        schedule.cancel(A, second);
        check(schedule.contains(A, first) && !schedule.contains(A, second), "cancel only one slot");
        ReminderSchedule restored = new ReminderSchedule();
        schedule.ordered().forEach(restored::restore);
        long due = NOW + 4 * MINUTE;
        check(restored.nextAt(3) == due && restored.takeDue(due - 1, 3).isEmpty(), "no early delivery");
        check(restored.takeDue(due, 3).size() == 2, "deliver both");
        check(restored.takeDue(due, 3).isEmpty(), "no repeat");
    }

    private static void sameChannelAndLateReminders() {
        ReminderSchedule schedule = new ReminderSchedule();
        Program program = startsIn(2);
        schedule.add(A, program, NOW);
        check(schedule.takeDue(NOW + MINUTE, A.id()).isEmpty(), "already watching");
        check(schedule.takeDue(NOW + MINUTE + 1, B.id()).size() == 1, "left before airtime");
        schedule.add(A, program, NOW + MINUTE + 1);
        check(schedule.nextAt(B.id()) == program.start(), "late addition waits for airtime");
        check(schedule.takeDue(program.start() - 1, B.id()).isEmpty(), "no immediate prompt");
        check(schedule.takeDue(program.start(), B.id()).size() == 1, "late reminder at airtime");
        schedule.add(A, program, NOW);
        check(schedule.takeDue(program.start(), A.id()).isEmpty() && schedule.size() == 0, "on target at start");
        schedule.add(A, program, NOW);
        check(schedule.takeDue(program.end(), B.id()).isEmpty() && schedule.size() == 0, "expired on resume");
    }
}

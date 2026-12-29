package com.xiaomitv.dtmb;

import com.xiaomitv.dtmb.TvListings.Channel;
import com.xiaomitv.dtmb.TvListings.Program;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

final class ReminderSchedule {
    static final long LEAD = 60_000L;

    record Key(long channelId, long start) {}

    record Reminder(Key key, String channelName, String title, long end, long notifyAt) {
        boolean matches(Channel channel) {
            return channel.id() == key.channelId() && channel.originalName().equals(channelName);
        }

        long expiresAt() {
            return Math.min(end, key.start() + LEAD);
        }
    }

    private final Map<Key, Reminder> pending = new HashMap<>();

    boolean contains(Channel channel, Program program) {
        Reminder reminder = pending.get(new Key(channel.id(), program.start()));
        return reminder != null && reminder.matches(channel) && reminder.title().equals(program.title());
    }

    boolean add(Channel channel, Program program, long now) {
        if (program.start() <= now || contains(channel, program)) return false;
        Key key = new Key(channel.id(), program.start());
        // A reminder set in the final minute should not fire while closing the details dialog.
        long early = program.start() - LEAD;
        restore(new Reminder(key, channel.originalName(), program.title(), program.end(),
                early > now ? early : program.start()));
        return true;
    }

    void restore(Reminder reminder) {
        pending.put(reminder.key(), reminder);
    }

    boolean remove(Reminder reminder) {
        return pending.remove(reminder.key(), reminder);
    }

    void cancel(Channel channel, Program program) {
        if (contains(channel, program)) pending.remove(new Key(channel.id(), program.start()));
    }

    int size() {
        return pending.size();
    }

    List<Reminder> ordered() {
        List<Reminder> rows = new ArrayList<>(pending.values());
        rows.sort(Comparator.comparingLong(r -> r.key().start()));
        return rows;
    }

    long nextAt(long playingId) {
        long next = Long.MAX_VALUE;
        for (Reminder reminder : pending.values()) {
            next = Math.min(next, dueAt(reminder, playingId));
        }
        return next;
    }

    private long dueAt(Reminder reminder, long playingId) {
        // Keep the reminder armed if the viewer leaves this channel before airtime.
        return reminder.key().channelId() == playingId ? reminder.key().start() : reminder.notifyAt();
    }

    List<Reminder> takeDue(long now, long playingId) {
        List<Reminder> due = new ArrayList<>();
        Iterator<Reminder> rows = pending.values().iterator();
        while (rows.hasNext()) {
            Reminder reminder = rows.next();
            if (now < dueAt(reminder, playingId)) continue;
            rows.remove();
            if (now < reminder.expiresAt() && reminder.key().channelId() != playingId) due.add(reminder);
        }
        due.sort(Comparator.comparingLong(r -> r.key().start()));
        return due;
    }
}

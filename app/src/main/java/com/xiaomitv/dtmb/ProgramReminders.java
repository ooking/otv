package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.widget.Toast;

import com.xiaomitv.dtmb.ReminderSchedule.Key;
import com.xiaomitv.dtmb.ReminderSchedule.Reminder;
import com.xiaomitv.dtmb.TvListings.Channel;
import com.xiaomitv.dtmb.TvListings.Program;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongFunction;

final class ProgramReminders {
    private static final String PREF = "program_reminders";
    private static final long DISPLAY_MS = 25_000;

    private final Activity activity;
    private final Handler handler;
    private final SharedPreferences preferences;
    private final LongFunction<Channel> lookup;
    private final Consumer<Channel> select;
    private final Runnable onChange;
    private final ReminderSchedule schedule = new ReminderSchedule();
    private final Runnable check = this::check;
    private final Runnable dismiss = this::dismissAlert;
    private final List<Reminder> showing = new ArrayList<>();
    private AlertDialog alert;
    private long playingId = -1;

    ProgramReminders(Activity activity, Handler handler, SharedPreferences preferences,
                     LongFunction<Channel> lookup, Consumer<Channel> select, Runnable onChange) {
        this.activity = activity;
        this.handler = handler;
        this.preferences = preferences;
        this.lookup = lookup;
        this.select = select;
        this.onChange = onChange;
        restore();
    }

    void watching(long channelId) {
        playingId = channelId;
        handler.removeCallbacks(check);
        if (playingId != -1 && schedule.size() > 0) handler.post(check);
    }

    void stop() {
        watching(-1);
        dismissAlert();
    }

    boolean contains(Channel channel, Program program) {
        return schedule.contains(channel, program);
    }

    void set(Channel channel, Program program, boolean enabled) {
        long now = System.currentTimeMillis();
        int message = R.string.reminder_removed;
        if (enabled) {
            if (!schedule.add(channel, program, now)) {
                Toast.makeText(activity, R.string.reminder_unavailable, Toast.LENGTH_SHORT).show();
                return;
            }
            message = program.start() - now <= ReminderSchedule.LEAD
                    ? R.string.reminder_at_start : R.string.reminder_added;
        } else {
            schedule.cancel(channel, program);
        }
        save();
        watching(playingId);
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }

    String summary() {
        return activity.getString(R.string.reminder_count, schedule.size());
    }

    List<Reminder> pending() { return schedule.ordered(); }

    void cancel(java.util.Set<Key> keys) {
        boolean changed = false;
        for (Reminder r : schedule.ordered()) {
            if (keys.contains(r.key())) changed |= schedule.remove(r);
        }
        if (changed) {
            save();
            watching(playingId);
        }
    }

    void manage() {
        List<Reminder> rows = schedule.ordered();
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(R.string.option_reminders)
                .setNegativeButton(R.string.action_close, null);
        if (rows.isEmpty()) {
            builder.setMessage(R.string.reminder_empty);
        } else {
            builder.setItems(labels(rows, true), (dialog, index) -> {
                Reminder reminder = rows.get(index);
                new AlertDialog.Builder(activity).setTitle(R.string.reminder_cancel)
                        .setMessage(label(reminder, true))
                        .setPositiveButton(R.string.action_confirm, (view, which) -> {
                            if (schedule.remove(reminder)) {
                                save();
                                watching(playingId);
                            }
                            manage();
                        })
                        .setNegativeButton(R.string.action_back, (view, which) -> manage()).show();
            });
        }
        builder.show();
    }

    private void check() {
        if (playingId == -1) return;
        int before = schedule.size();
        List<Reminder> due = schedule.takeDue(System.currentTimeMillis(), playingId);
        if (schedule.size() != before) save();
        for (Reminder reminder : due) {
            Channel channel = lookup.apply(reminder.key().channelId());
            if (channel != null && reminder.matches(channel)) showing.add(reminder);
        }
        if (!due.isEmpty() && !showing.isEmpty()) showAlert();
        long next = schedule.nextAt(playingId);
        if (next != Long.MAX_VALUE) {
            // Re-evaluate wall time after TV clock adjustments, even for a distant reminder.
            handler.postDelayed(check, Math.max(0, Math.min(60_000, next - System.currentTimeMillis())));
        }
    }

    private void showAlert() {
        List<Reminder> rows = new ArrayList<>(showing);
        if (alert != null) alert.dismiss();
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(R.string.reminder_due)
                .setNegativeButton(R.string.reminder_stay, null);
        if (rows.size() == 1) {
            builder.setMessage(label(rows.get(0), false))
                    .setPositiveButton(R.string.guide_empty_slot_switch_channel,
                            (dialog, which) -> switchTo(rows.get(0)));
        } else {
            builder.setTitle(R.string.reminder_choose)
                    .setItems(labels(rows, false), (dialog, index) -> switchTo(rows.get(index)));
        }
        alert = builder.create();
        alert.setOnDismissListener(dialog -> {
            if (dialog == alert) {
                handler.removeCallbacks(dismiss);
                alert = null;
                showing.clear();
            }
        });
        alert.show();
        handler.removeCallbacks(dismiss);
        handler.postDelayed(dismiss, DISPLAY_MS);
    }

    private void switchTo(Reminder reminder) {
        Channel channel = lookup.apply(reminder.key().channelId());
        if (channel != null && reminder.matches(channel)) select.accept(channel);
    }

    private void dismissAlert() {
        handler.removeCallbacks(dismiss);
        if (alert != null) alert.dismiss();
        alert = null;
        showing.clear();
    }

    private String[] labels(List<Reminder> rows, boolean withDate) {
        String[] labels = new String[rows.size()];
        for (int i = 0; i < rows.size(); i++) labels[i] = label(rows.get(i), withDate);
        return labels;
    }

    private String label(Reminder reminder, boolean withDate) {
        Date start = new Date(reminder.key().start());
        String date = withDate ? DateFormat.getDateInstance(DateFormat.SHORT,
                AppLanguage.activeLocale(activity)).format(start) + "  " : "";
        String time = android.text.format.DateFormat.getTimeFormat(activity).format(start);
        return date + time + "  ·  " + reminder.channelName() + "  ·  " + reminder.title();
    }

    private void restore() {
        try {
            long now = System.currentTimeMillis();
            JSONArray rows = new JSONArray(preferences.getString(PREF, "[]"));
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                Key key = new Key(row.optLong("id", -1), row.optLong("start"));
                Reminder reminder = new Reminder(key, row.optString("channel"), row.optString("title"),
                        row.optLong("end"), row.optLong("notify"));
                if (key.channelId() >= 0 && reminder.expiresAt() > now && reminder.end() > key.start()
                        && reminder.notifyAt() >= key.start() - ReminderSchedule.LEAD
                        && reminder.notifyAt() <= key.start()) schedule.restore(reminder);
            }
        } catch (JSONException ignored) {
            // Invalid local data must not block playback.
        }
    }

    private void save() {
        JSONArray rows = new JSONArray();
        for (Reminder reminder : schedule.ordered()) {
            try {
                rows.put(new JSONObject().put("id", reminder.key().channelId())
                        .put("start", reminder.key().start()).put("channel", reminder.channelName())
                        .put("title", reminder.title()).put("end", reminder.end())
                        .put("notify", reminder.notifyAt()));
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
        preferences.edit().putString(PREF, rows.toString()).apply();
        onChange.run();
    }
}

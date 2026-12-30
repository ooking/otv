package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextClock;

final class PlaybackClock {
    private static final String PREF = "clock_position";
    private static final int OFF = 0;
    private static final int LEFT = 1;

    private final Activity activity;
    private final SharedPreferences preferences;
    private final TextClock clock;
    private final String[] choices;
    private int position;
    private boolean suppressed;

    PlaybackClock(Activity activity, SharedPreferences preferences, FrameLayout root, TvStyle style) {
        this.activity = activity;
        this.preferences = preferences;
        choices = activity.getResources().getStringArray(R.array.clock_positions);
        position = preferences.getInt(PREF, OFF);
        if (position < OFF || position >= choices.length) position = OFF;
        clock = new TextClock(activity);
        clock.setFormat12Hour("h:mm a");
        clock.setFormat24Hour("HH:mm");
        clock.setTextColor(TvStyle.TEXT);
        clock.setTextSize(19);
        clock.setPadding(style.dp(11), style.dp(4), style.dp(11), style.dp(4));
        clock.setBackground(style.surface(0x99000000, 9, Color.TRANSPARENT));
        clock.setFocusable(false);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-2, -2);
        params.setMargins(style.insetX(), style.insetY(), style.insetX(), style.insetY());
        root.addView(clock, params);
        apply();
    }

    String summary() {
        return choices[position];
    }

    int position() { return position; }

    void set(int index) {
        if (index < 0 || index >= choices.length) throw new IllegalArgumentException();
        position = index;
        preferences.edit().putInt(PREF,index).apply();
        apply();
    }

    void choose(Runnable onChange) {
        new AlertDialog.Builder(activity).setTitle(R.string.option_clock)
                .setSingleChoiceItems(choices, position, (dialog, index) -> {
                    set(index);
                    dialog.dismiss();
                    onChange.run();
                })
                .setNegativeButton(R.string.action_cancel, null).show();
    }

    void suppress(boolean hide) {
        if (suppressed == hide) return;
        suppressed = hide;
        apply();
    }

    private void apply() {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) clock.getLayoutParams();
        params.gravity = Gravity.TOP | (position == LEFT ? Gravity.LEFT : Gravity.RIGHT);
        clock.setLayoutParams(params);
        clock.setVisibility(suppressed || position == OFF ? View.GONE : View.VISIBLE);
    }
}

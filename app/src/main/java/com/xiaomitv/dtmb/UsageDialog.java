package com.xiaomitv.dtmb;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

final class UsageDialog extends Dialog {
    private static final int[] DAYS = {0, 1, 7, 30};
    private final UsageTracker tracker;
    private final TvStyle style;
    private final String[] ranges;
    private final Locale locale;
    private final Button rangeButton;
    private final Button dimensionButton;
    private final TextView summary;
    private final TextView empty;
    private final ListView list;
    private final Bars adapter = new Bars();
    private int range;
    private int dimension;
    private int request;
    private final Runnable refresh = () -> load(false);

    UsageDialog(Context context, TvStyle style, UsageTracker tracker) {
        super(context, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        this.style = style;
        this.tracker = tracker;
        ranges = context.getResources().getStringArray(R.array.usage_ranges);
        locale = context.getResources().getConfiguration().getLocales().get(0);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(0.76f);
        LinearLayout panel = style.panel(24, 18);
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(style.title(context.getString(R.string.usage_title)), weight());
        rangeButton = style.button("", () -> {
            range = (range + 1) % DAYS.length;
            load(true);
        });
        dimensionButton = style.button("", () -> {
            dimension = (dimension + 1) % UsageTracker.Dimension.values().length;
            load(true);
        });
        header.addView(rangeButton);
        header.addView(dimensionButton);
        header.addView(style.button(context.getString(R.string.action_close), this::dismiss));
        panel.addView(header);
        summary = style.text(18, TvStyle.LIVE_TEXT, true);
        summary.setPadding(0, style.dp(14), 0, style.dp(14));
        panel.addView(summary);
        empty = style.text(16, TvStyle.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        list = style.list();
        list.setVerticalScrollBarEnabled(true);
        list.setEmptyView(empty);
        list.setAdapter(adapter);
        panel.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView hint = style.text(12, TvStyle.MUTED, false);
        hint.setText(R.string.usage_hint);
        hint.setPadding(0, style.dp(10), 0, 0);
        panel.addView(hint);
        setContentView(panel);
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -2, 1);
    }

    @Override protected void onStart() {
        super.onStart();
        var metrics = getContext().getResources().getDisplayMetrics();
        getWindow().setLayout(Math.min(style.dp(850), (int) (metrics.widthPixels * .9)),
                (int) (metrics.heightPixels * .86));
        rangeButton.requestFocus();
        load(true);
    }

    @Override protected void onStop() {
        request++;
        list.removeCallbacks(refresh);
        super.onStop();
    }

    private void load(boolean reset) {
        list.removeCallbacks(refresh);
        int generation = ++request;
        var selected = UsageTracker.Dimension.values()[dimension];
        rangeButton.setText(ranges[range] + "  ▸");
        dimensionButton.setText(getContext().getString(selected.title) + "  ▸");
        tracker.report(DAYS[range], selected, report -> {
            if (generation != request) return;
            empty.setText(report == null ? R.string.usage_error : R.string.usage_empty);
            summary.setText(report == null ? "" : getContext().getString(R.string.usage_summary,
                    duration(report.total()), duration(report.watching())));
            adapter.update(selected, report == null ? Collections.emptyList() : report.bars());
            if (reset) list.setSelection(0);
            list.postDelayed(refresh, 60_000);
        });
    }

    private String duration(long millis) {
        long seconds = millis / 1000;
        return String.format(locale, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    private String label(UsageTracker.Dimension selected, String value) {
        return switch (selected) {
            case WEEKDAY -> DayOfWeek.of(Integer.parseInt(value)).getDisplayName(TextStyle.FULL, locale);
            case HOUR -> String.format(locale, "%02d:00", Integer.parseInt(value));
            case STATE -> switch (value) {
                case "live" -> getContext().getString(R.string.usage_live);
                case "idle" -> getContext().getString(R.string.usage_idle);
                default -> value;
            };
            default -> value;
        };
    }

    private final class Bars extends BaseAdapter {
        private List<UsageStore.Bar> data = Collections.emptyList();
        private UsageTracker.Dimension selected;
        private long maximum;

        void update(UsageTracker.Dimension selected, List<UsageStore.Bar> data) {
            this.selected = selected;
            this.data = data;
            maximum = 1;
            for (var bar : data) maximum = Math.max(maximum, bar.millis());
            notifyDataSetChanged();
        }

        @Override public int getCount() { return data.size(); }
        @Override public UsageStore.Bar getItem(int i) { return data.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View recycled, ViewGroup parent) {
            Row row = recycled instanceof Row existing ? existing : new Row(parent.getContext());
            var bar = getItem(i);
            row.name.setText(label(selected, bar.label()));
            row.time.setText(duration(bar.millis()));
            row.fill.setLayoutParams(new LinearLayout.LayoutParams(0, -1,
                    Math.max(.005f, (float) bar.millis() / maximum)));
            return row;
        }
    }

    private final class Row extends LinearLayout {
        final TextView name = style.text(15, TvStyle.TEXT, true);
        final TextView time = style.text(15, TvStyle.TEXT, true);
        final View fill = new View(getContext());

        Row(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(style.dp(12), style.dp(11), style.dp(12), style.dp(11));
            style.focusSurface(this);
            name.setTextColor(style.focusText(TvStyle.TEXT));
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            addView(name, style.dp(175), -2);
            LinearLayout track = new LinearLayout(context);
            track.setWeightSum(1);
            track.setBackground(style.surface(0x55778094, 5, 0));
            fill.setBackground(style.surface(0xff10b981, 5, 0));
            track.addView(fill);
            addView(track, new LinearLayout.LayoutParams(0, style.dp(10), 1));
            time.setTextColor(style.focusText(TvStyle.TEXT));
            time.setGravity(Gravity.END);
            time.setFontFeatureSettings("tnum");
            time.setMinWidth(style.dp(105));
            addView(time);
        }
    }
}

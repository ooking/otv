package com.xiaomitv.dtmb;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.time.DayOfWeek;
import java.time.format.TextStyle;
import java.util.Locale;

import static com.xiaomitv.dtmb.UsageTracker.Dimension;

final class UsageDialog extends Dialog {
    private static final int[] DAYS = {0, 1, 7, 30};
    private final UsageTracker tracker;
    private final TvStyle style;
    private final Locale locale;
    private final Button[] ranges = new Button[DAYS.length];
    private final Button[] tabs = new Button[Dimension.values().length];
    private final TextView total;
    private final TextView watching;
    private final TextView ratio;
    private final TextView chartTitle;
    private final TextView empty;
    private final OtvLoading loading;
    private final UsageChart chart;
    private final ListView list;
    private final Details adapter = new Details();
    private final Runnable refresh = () -> load(false);
    private int range;
    private Dimension dimension = Dimension.CHANNEL;
    private UsageStore.Report report;
    private int request;
    private int current;

    UsageDialog(Context context, TvStyle style, UsageTracker tracker) {
        super(context, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        this.style = style;
        this.tracker = tracker;
        locale = AppLanguage.activeLocale(context);
        getWindow().setBackgroundDrawable(new ColorDrawable(TvStyle.BG_DARK));
        LinearLayout panel = column();
        panel.setPadding(style.insetX(), style.dp(18), style.insetX(), style.dp(12));
        LinearLayout header = row();
        header.addView(style.title(context.getString(R.string.usage_title)), weight());
        String[] labels = context.getResources().getStringArray(R.array.usage_ranges);
        for (int i = 0; i < DAYS.length; i++) {
            int position = i;
            ranges[i] = choice(labels[i], () -> {
                range = position;
                load(true);
            });
            header.addView(ranges[i], spaced(-2));
        }
        header.addView(style.button(context.getString(R.string.action_close), this::dismiss), spaced(-2));
        panel.addView(header);
        LinearLayout metrics = row();
        metrics.setPadding(0, style.dp(14), 0, style.dp(10));
        total = metric(metrics, R.string.usage_total, TvStyle.TEXT);
        watching = metric(metrics, R.string.usage_live, TvStyle.LIVE_TEXT);
        ratio = metric(metrics, R.string.usage_ratio, 0xff91baff);
        panel.addView(metrics);

        LinearLayout filters = row();
        for (Dimension item : Dimension.values()) {
            Button tab = choice(context.getString(item.title), () -> {
                dimension = item;
                load(true);
            });
            tabs[item.ordinal()] = tab;
            filters.addView(tab, spaced(0));
        }
        panel.addView(filters);
        LinearLayout content = row();
        content.setGravity(Gravity.TOP);
        content.setPadding(0, style.dp(12), 0, 0);
        LinearLayout plot = card();
        chartTitle = style.text(16, TvStyle.TEXT, true);
        plot.addView(chartTitle);
        chart = new UsageChart(context);
        plot.addView(chart, new LinearLayout.LayoutParams(-1, 0, 1));
        loading = OtvLoading.centered(context, style, 48, context.getString(R.string.usage_loading));
        plot.addView(loading, new LinearLayout.LayoutParams(-1, 0, 1));
        empty = style.text(16, TvStyle.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        plot.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(plot, new LinearLayout.LayoutParams(0, -1, 1.48f));
        LinearLayout details = card();
        LinearLayout headings = row();
        TextView title = style.text(15, TvStyle.TEXT, true);
        title.setText(R.string.usage_details);
        headings.addView(title, weight());
        TextView units = style.text(12, TvStyle.MUTED, false);
        units.setText(R.string.usage_units);
        headings.addView(units);
        headings.setPadding(0, 0, 0, style.dp(9));
        details.addView(headings);
        list = style.list();
        list.setId(View.generateViewId());
        for (Button tab : tabs) {
            tab.setId(View.generateViewId());
            tab.setNextFocusDownId(list.getId());
        }
        list.setClipChildren(true);
        list.setVerticalScrollBarEnabled(true);
        list.setDivider(new ColorDrawable(TvStyle.GRAPHITE));
        list.setDividerHeight(style.dp(4));
        list.setAdapter(adapter);
        list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int i, long id) {
                if (i >= 0 && i < adapter.getCount()) select(i);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        list.setOnItemClickListener((parent, view, i, id) -> select(i));
        details.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout.LayoutParams side = new LinearLayout.LayoutParams(0, -1, 1);
        side.leftMargin = style.dp(12);
        content.addView(details, side);
        panel.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView hint = style.text(12, TvStyle.MUTED, false);
        hint.setText(R.string.usage_hint);
        hint.setPadding(0, style.dp(8), 0, 0);
        panel.addView(hint);
        setContentView(panel);
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(getContext());
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(getContext());
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private LinearLayout card() {
        LinearLayout view = column();
        view.setBackground(style.surface(TvStyle.GRAPHITE, 16, TvStyle.EDGE));
        int pad = style.dp(16);
        view.setPadding(pad, style.dp(12), pad, style.dp(12));
        return view;
    }

    private TextView metric(LinearLayout parent, int label, int tint) {
        LinearLayout tile = column();
        tile.setBackground(style.surface(TvStyle.TILE, 14, TvStyle.TILE_BORDER));
        tile.setPadding(style.dp(16), style.dp(8), style.dp(16), style.dp(8));
        TextView caption = style.text(13, 0xffbec4d0, false);
        caption.setText(label);
        tile.addView(caption);
        TextView value = style.text(28, tint, true);
        value.setFontFeatureSettings("tnum");
        value.setSingleLine();
        tile.addView(value);
        parent.addView(tile, spaced(0));
        return value;
    }

    private Button choice(String label, Runnable action) {
        Button button = style.button(label, action);
        StateListDrawable surface = new StateListDrawable();
        surface.addState(new int[]{android.R.attr.state_focused}, style.surface(TvStyle.FOCUS, 18, 0));
        surface.addState(new int[]{android.R.attr.state_activated},
                style.surface(TvStyle.LIVE_BG, 18, TvStyle.LIVE_BORDER));
        surface.addState(new int[]{}, style.surface(TvStyle.PILL_DEFAULT, 18, 0));
        button.setBackground(surface);
        return button;
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -2, 1);
    }

    private LinearLayout.LayoutParams spaced(int width) {
        LinearLayout.LayoutParams params = width == 0 ? weight() : new LinearLayout.LayoutParams(width, -2);
        params.setMarginEnd(style.dp(6));
        return params;
    }

    @Override protected void onStart() {
        super.onStart();
        tabs[dimension.ordinal()].requestFocus();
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
        for (int i = 0; i < ranges.length; i++) ranges[i].setActivated(i == range);
        for (int i = 0; i < tabs.length; i++) tabs[i].setActivated(i == dimension.ordinal());
        list.setNextFocusUpId(tabs[dimension.ordinal()].getId());
        chartTitle.setText(switch (dimension) {
            case CHANNEL -> R.string.usage_channel_share;
            case DATE -> R.string.usage_trend;
            case WEEKDAY -> R.string.usage_by_weekday;
            case HOUR -> R.string.usage_by_hour;
            case STATE -> R.string.usage_by_state;
            default -> dimension.title;
        });
        if (reset) {
            report = null;
            adapter.notifyDataSetChanged();
            chart.setVisibility(View.GONE);
            empty.setVisibility(View.GONE);
            loading.setVisibility(View.VISIBLE);
            total.setText("—");
            watching.setText("—");
            ratio.setText("—");
        }
        tracker.report(DAYS[range], dimension, result -> {
            if (generation != request) return;
            String previous = current < adapter.getCount() ? adapter.getItem(current).label() : null;
            report = result;
            boolean hasData = adapter.getCount() > 0;
            loading.setVisibility(View.GONE);
            empty.setText(result == null ? R.string.usage_error : R.string.usage_empty);
            empty.setVisibility(hasData ? View.GONE : View.VISIBLE);
            chart.setVisibility(hasData ? View.VISIBLE : View.GONE);
            total.setText(result == null ? "—" : duration(result.total()));
            watching.setText(result == null ? "—" : duration(result.watching()));
            ratio.setText(result == null ? "—" : percent(result.watching(), result.total()));
            adapter.notifyDataSetChanged();
            if (hasData) {
                int index = 0;
                for (int i = 0; previous != null && i < adapter.getCount(); i++) {
                    if (previous.equals(adapter.getItem(i).label())) {
                        index = i;
                        break;
                    }
                }
                if (reset || current != index) list.setSelection(index);
                select(index);
            }
            list.postDelayed(refresh, 60_000);
        });
    }

    private void select(int i) {
        current = i;
        var entry = adapter.getItem(i);
        chart.show(dimension, report, DAYS[range], i, label(entry.label()), duration(entry.millis()),
                share(entry));
    }

    private String duration(long millis) {
        long seconds = millis / 1000;
        return String.format(locale, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    private String percent(long value, long total) {
        return String.format(locale, "%.1f%%", 100 * UsageSeries.fraction(value, total));
    }

    private String share(UsageSeries.Entry entry) {
        return percent(entry.millis(), dimension == Dimension.CHANNEL ? report.watching() : report.total());
    }

    private String label(String value) {
        return switch (dimension) {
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

    private final class Details extends BaseAdapter {
        @Override public int getCount() { return report == null ? 0 : report.bars().size(); }
        @Override public UsageSeries.Entry getItem(int i) { return report.bars().get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View recycled, ViewGroup parent) {
            Row row = recycled instanceof Row existing ? existing : new Row(parent.getContext());
            var entry = getItem(i);
            row.dot.setBackground(style.surface(UsageChart.color(dimension, entry, i), 5, 0));
            row.name.setText(label(entry.label()));
            row.time.setText(duration(entry.millis()));
            row.percent.setText(share(entry));
            return row;
        }
    }

    private final class Row extends LinearLayout {
        final View dot = new View(getContext());
        final TextView name = style.text(14, TvStyle.TEXT, true);
        final TextView time = style.text(14, TvStyle.TEXT, true);
        final TextView percent = style.text(13, TvStyle.MUTED, false);

        Row(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            int pad = style.dp(10);
            setPadding(pad, pad, pad, pad);
            style.focusSurface(this);
            addView(dot, style.dp(8), style.dp(8));
            name.setPadding(style.dp(8), 0, style.dp(6), 0);
            style.trim(name, 1);
            name.setTextColor(style.focusText(TvStyle.TEXT));
            addView(name, weight());
            time.setFontFeatureSettings("tnum");
            time.setTextColor(style.focusText(TvStyle.TEXT));
            addView(time);
            percent.setTextColor(style.focusText(0xffb5bdcc));
            percent.setGravity(Gravity.END);
            percent.setMinWidth(style.dp(64));
            addView(percent);
        }
    }
}

package com.xiaomitv.dtmb;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 展示并维护当前代理订阅的节点测速读数。测速读数与真实播放历史严格分离。 */
final class ProxyNodeList extends BaseAdapter {
    private record Reading(int ms, String text) {}
    private static final String AUTOMATIC = ""; // Node names are non-empty.
    private final List<String> names = new ArrayList<>();
    private final Map<String, Reading> readings = new HashMap<>();
    private final TvStyle style;
    private final Context context;
    final ListView view;
    private String chosen, testing;
    private boolean fastestFirst;

    ProxyNodeList(Context context, TvStyle style) {
        this.style = style;
        this.context = context;
        view = style.list();
        view.setId(View.generateViewId());
        view.setClipChildren(true);
        view.setClipToPadding(true);
        view.setVerticalScrollBarEnabled(true);
        view.setDivider(new ColorDrawable(0));
        view.setDividerHeight(style.dp(5));
        view.setAdapter(this);
    }

    void reset() {
        fastestFirst = false;
        readings.clear();
        testing = null;
        names.clear();
    }

    void populate(IptvStore.Feed profile, boolean picker, String policy) {
        int previous = view.getSelectedItemPosition();
        String focused = previous >= 0 && previous < names.size() ? names.get(previous) : null;
        names.clear();
        chosen = null;
        if (profile != null) {
            if (picker) {
                names.add(AUTOMATIC);
                if (IptvNetwork.PROXY.equals(policy)) chosen = AUTOMATIC;
                else if (policy.equals(IptvNetwork.node(profile, IptvNetwork.label(policy))))
                    chosen = IptvNetwork.label(policy);
            }
            names.addAll(profile.nodes());
            if (fastestFirst) names.sort(Comparator.comparingInt(this::rank));
        }
        notifyDataSetChanged();
        int index = names.indexOf(view.hasFocus() && focused != null ? focused : chosen);
        view.setSelection(Math.max(0, index));
    }

    private int rank(String name) {
        if (name.isEmpty()) return -1;
        Reading value = readings.get(name);
        if (value == null) return Integer.MAX_VALUE - 1;
        return value.ms() < 0 ? Integer.MAX_VALUE : value.ms();
    }

    boolean hasReadings() { return !readings.isEmpty(); }
    boolean fastestFirst() { return fastestFirst; }
    void toggleSort() { fastestFirst = !fastestFirst; }

    void testing(String name) {
        String previous = testing;
        testing = name;
        // Rebind only the affected visible rows, without moving the remote focus.
        for (int i = 0; i < view.getChildCount(); i++) {
            Row row = (Row) view.getChildAt(i);
            if (row.node.equals(previous) || row.node.equals(name)) row.bind(row.node);
        }
    }

    void loadReadings(Map<String, NodeLatencyStore.Sample> samples) {
        readings.clear();
        if (samples == null || samples.isEmpty()) return;
        for (Map.Entry<String, NodeLatencyStore.Sample> entry : samples.entrySet()) {
            NodeLatencyStore.Sample sample = entry.getValue();
            if (sample != null) readings.put(entry.getKey(), toReading(sample));
        }
    }

    String saveReading(String name, NodeLatencyStore.Sample sample) {
        if (sample == null) {
            Reading existing = readings.get(name);
            return existing != null ? existing.text() : "—";
        }
        Reading reading = toReading(sample);
        readings.put(name, reading);
        return reading.text();
    }

    private Reading toReading(NodeLatencyStore.Sample sample) {
        int ms = sample.ok() ? sample.ms() : -1;
        String text = ms >= 0 ? ms + " ms" : failure(sample.code(), sample.error());
        return new Reading(ms, text);
    }

    private String failure(int code, String error) {
        if (code > 0) return "HTTP " + code;
        return context.getString(switch (error == null ? "" : error) {
            case "timeout" -> R.string.ip_timeout;
            case "nodeDns", "nodeBlocked", "dns" -> R.string.ip_latency_dns;
            case "nodeTls", "tls" -> R.string.ip_latency_tls;
            case "nodeConfig" -> R.string.ip_latency_config;
            case "nodeMissing", "changed" -> R.string.proxy_changed;
            default -> R.string.proxy_failed;
        });
    }

    @Override public int getCount() { return names.size(); }
    @Override public String getItem(int index) { return names.get(index); }
    @Override public long getItemId(int index) { return index; }

    @Override public View getView(int index, View recycled, ViewGroup parent) {
        Row row = recycled instanceof Row existing ? existing : new Row(context);
        row.bind(getItem(index));
        return row;
    }

    private final class Row extends LinearLayout {
        private final TextView check, name, value;
        private String node;

        Row(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(style.dp(43));
            setPadding(style.dp(10), style.dp(6), style.dp(14), style.dp(6));
            style.listRowSurface(this);
            check = label(16, style.accentColor());
            name = label(14, TvStyle.TEXT);
            value = label(13, TvStyle.MUTED);
            value.setFontFeatureSettings("tnum");
            value.setMaxWidth(style.dp(174));
            value.setPadding(style.dp(6), 0, 0, 0);
            addView(check, style.dp(21), -2);
            addView(name, new LayoutParams(0, -2, 1));
            addView(value);
        }

        private TextView label(int size, int color) {
            TextView text = style.text(size, color, true);
            style.trim(text, 1);
            text.setTextColor(style.focusText(color));
            text.setDuplicateParentStateEnabled(true);
            return text;
        }

        void bind(String node) {
            this.node = node;
            check.setText(node.equals(chosen) ? "✓" : "");
            name.setText(node.isEmpty() ? context.getString(R.string.yt_auto) : node);
            Reading reading = readings.get(node);
            boolean busy = node.equals(testing);
            int color = busy ? style.accentColor() : reading == null ? TvStyle.MUTED
                    : reading.ms() < 0 ? TvStyle.GOLD_GUIDE : TvStyle.LIVE_TEXT;
            value.setTextColor(style.focusText(color));
            value.setText(busy ? context.getString(R.string.proxy_testing)
                    : reading != null ? reading.text() : node.isEmpty() ? "" : "—");
        }
    }
}

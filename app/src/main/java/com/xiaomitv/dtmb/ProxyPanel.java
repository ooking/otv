package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.xiaomitv.dtmb.TvComponents.ChoiceSheet;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

/** Shared TV controls for the active Clash subscription. Only a route picker can pin a node. */
final class ProxyPanel {
    private final Activity activity;
    private final TvStyle style;
    private final IptvCatalog catalog;
    private final IptvNetwork network;
    private final Runnable networkChanged, phone;
    private final Consumer<String> select;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ProbeSession probes;
    private final ProxyNodeList nodes;
    private final TextView state, route, meta, hint, empty, status;
    private final Button subscription, update, test, sort, manage;
    private final ProgressBar meter;
    private final Dialog dialog;
    private Dialog choices;
    private IptvStore.Feed profile;
    private String policy;
    private boolean enabled, updating, ready, failed;
    private List<String> batch = Collections.emptyList();
    private int completed, passed;

    ProxyPanel(Activity activity, TvStyle style, IptvCatalog catalog, Runnable networkChanged,
               Runnable phone, Consumer<String> select, Runnable onBack, Runnable closed) {
        this.activity = activity;
        this.style = style;
        this.catalog = catalog;
        this.network = catalog.network;
        this.networkChanged = networkChanged;
        this.phone = phone;
        this.select = select;
        probes = new ProbeSession(network, worker);
        nodes = new ProxyNodeList(activity, style);

        LinearLayout card = column();
        card.setPadding(dp(22), dp(18), dp(22), dp(16));
        LinearLayout header = row();
        if (select != null) {
            ImageView icon = new ImageView(activity);
            icon.setImageResource(R.drawable.ic_youtube);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(30), dp(22));
            size.setMarginEnd(dp(10));
            header.addView(icon, size);
        }
        TextView title = style.title(select == null ? str(R.string.ip_proxy) : "YouTube  ·  " + str(R.string.yt_route));
        style.trim(title, 1);
        header.addView(title);
        route = label(13, TvStyle.MUTED);
        route.setGravity(Gravity.END);
        route.setPadding(dp(12), 0, dp(14), 0);
        header.addView(route, weight());
        state = label(13, TvStyle.LIVE_TEXT);
        state.setBackground(style.chipSurface());
        state.setPadding(dp(12), dp(5), dp(12), dp(5));
        header.addView(state);
        card.addView(header);

        LinearLayout body = row();
        body.setPadding(0, dp(15), 0, dp(12));
        int height = activity.getResources().getConfiguration().screenHeightDp;
        card.addView(body, -1, dp(Math.min(384, Math.max(300, height - 170))));
        LinearLayout actions = column();
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setBackground(style.surface(0x40000000, style.cardRadius(), 0x22ffffff));
        actions.setPadding(dp(12), dp(10), dp(12), dp(10));
        actions.setWeightSum(5);
        body.addView(actions, new LinearLayout.LayoutParams(0, -1, .38f));
        TextView caption = label(12, style.accentColor());
        caption.setText(R.string.proxy_subscription);
        actions.addView(caption);
        subscription = action(actions, R.drawable.ic_settings, this::chooseProfile);
        meta = label(12, TvStyle.MUTED);
        meta.setPadding(dp(4), dp(4), 0, dp(4));
        actions.addView(meta);
        update = action(actions, R.drawable.ic_refresh, this::update);
        test = action(actions, R.drawable.ic_usage, this::testAll);
        sort = action(actions, R.drawable.ic_channels, () -> {
            nodes.toggleSort();
            populate();
            nodes.view.setSelection(0);
        });
        manage = action(actions, R.drawable.ic_phone, () -> {
            probes.cancel();
            phone.run();
        });

        LinearLayout results = column();
        results.setPadding(dp(18), 0, 0, 0);
        body.addView(results, new LinearLayout.LayoutParams(0, -1, .62f));
        hint = label(13, TvStyle.MUTED);
        hint.setPadding(0, dp(2), 0, dp(9));
        results.addView(hint);
        empty = style.text(16, TvStyle.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        results.addView(empty, -1, -1);
        results.addView(nodes.view, -1, -1);
        nodes.view.setOnItemClickListener((parent, view, position, id) -> activate(nodes.getItem(position)));
        nodes.view.setOnKeyListener((view, key, event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            int position = nodes.view.getSelectedItemPosition();
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                    && position >= 0 && position < nodes.getCount()) {
                String name = nodes.getItem(position);
                if (!name.isEmpty()) testOne(name);
            }
            return true;
        });
        meter = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        meter.setProgressTintList(android.content.res.ColorStateList.valueOf(style.accentColor()));
        meter.setVisibility(View.INVISIBLE);
        card.addView(meter, -1, dp(5));
        status = label(13, TvStyle.MUTED);
        card.addView(status);

        dialog = TvComponents.ModalCard.show(activity, style, card, 880);
        dialog.setOnDismissListener(d -> {
            catalog.onUpdateState(null);
            if (choices != null) choices.dismiss();
            probes.cancel();
            worker.shutdownNow();
            closed.run();
        });
        if (onBack != null) dialog.setOnCancelListener(d -> onBack.run());
        catalog.onUpdateState(this::refresh);
        refresh();
        if (picking()) nodes.view.requestFocus();
        else if (updating) update.requestFocus();
        else if (profile != null) test.requestFocus();
        else manage.requestFocus();
    }

    boolean youtube() { return select != null && dialog.isShowing(); }
    void route(String label) { route.setText(label); }
    void dismiss() { dialog.dismiss(); }

    private boolean picking() { return youtube() && enabled && profile != null; }
    private int dp(int size) { return style.dp(size); }
    private String str(int id, Object... args) { return activity.getString(id, args); }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, -2, 1); }

    private TextView label(int size, int color) {
        TextView label = style.text(size, color, true);
        style.trim(label, 1);
        return label;
    }

    private Button action(LinearLayout parent, int icon, Runnable callback) {
        Button button = style.capsuleButton("", icon, callback);
        button.setId(View.generateViewId());
        button.setNextFocusRightId(nodes.view.getId());
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        style.listRowSurface(button);
        var params = new LinearLayout.LayoutParams(-1, 0, 1);
        params.topMargin = dp(6);
        parent.addView(button, params);
        return button;
    }

    // Catalog reloads also occur for unrelated IPTV edits. Preserve readings for the same revision.
    void refresh() {
        if (!dialog.isShowing()) return;
        var next = network.activeProfile();
        boolean busy = next != null && catalog.updating(next.id());
        boolean lastFailed = next != null && catalog.updateFailed(next.id());
        boolean changed = !IptvNetwork.sameProfile(profile, next);
        boolean switched = profile == null || next == null || profile.id() != next.id();
        if (policy != null && !changed && policy.equals(network.tubePolicy())
                && enabled == network.tubeProxyEnabled() && ready == catalog.ready
                && updating == busy && lastFailed == failed) {
            profile = next;
            return;
        }
        if (changed || busy) probes.cancel();
        if (switched) nodes.reset();
        if (changed && next != null) nodes.loadReadings(network.latency.snapshot(next.id()));
        ready = catalog.ready;
        updating = busy;
        failed = lastFailed;
        profile = next;
        enabled = network.tubeProxyEnabled();
        policy = network.tubePolicy();
        state.setText(enabled ? R.string.proxy_on : R.string.proxy_off);
        state.setTextColor(enabled ? TvStyle.LIVE_TEXT : TvStyle.MUTED);
        subscription.setText(profile == null ? str(R.string.proxy_choose) : profile.name() + "  ›");
        manage.setText(profile == null ? R.string.ip_scan : R.string.phone_settings);
        for (View action : new View[]{update, test, sort, meta, nodes.view, hint})
            action.setVisibility(profile == null ? GONE : VISIBLE);
        empty.setVisibility(profile == null ? VISIBLE : GONE);
        empty.setText(catalog.ready ? R.string.proxy_empty : R.string.ip_reading);
        hint.setText(picking() ? R.string.proxy_pick_hint : R.string.proxy_test_hint);
        if (profile != null) {
            String time = DateTimeFormatter.ofPattern("MM-dd HH:mm", AppLanguage.activeLocale(activity))
                    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(profile.updated()));
            meta.setText(str(R.string.proxy_meta, profile.nodes().size(), time));
        }
        populate();
        if (!probes.busy()) idle();
        test.setEnabled(!updating);
        nodes.view.setNextFocusLeftId(updating ? update.getId() : test.getId());
        if (updating) {
            update.setText(R.string.ip_reading);
            message(str(R.string.ip_reading), false);
        }
    }

    private void populate() {
        nodes.populate(profile, picking(), policy);
        sort.setEnabled(nodes.hasReadings());
        sort.setText(nodes.fastestFirst() ? R.string.proxy_original : R.string.proxy_sort);
    }

    private void idle() {
        update.setText(R.string.ip_update);
        test.setText(R.string.ip_latency_all);
        if (picking() && !IptvNetwork.PROXY.equals(policy) && !network.tubeAllowed(policy))
            message(str(R.string.yt_no_proxy), true);
        else if (failed)
            message(str(R.string.ip_old), true);
        else message(str(R.string.proxy_note), false);
    }

    private void message(String text, boolean warning) {
        status.setTextColor(warning ? TvStyle.GOLD_GUIDE : TvStyle.MUTED);
        status.setText(text);
    }

    private void chooseProfile() {
        List<ChoiceSheet.Option> items = new ArrayList<>();
        for (var feed : catalog.feeds()) {
            if (!feed.proxy() || !feed.enabled()) continue;
            items.add(new ChoiceSheet.Option(feed.name(), str(R.string.proxy_enable, feed.nodes().size()),
                    enabled && profile == feed, () -> switchTo(feed, true)));
        }
        if (items.isEmpty()) { phone.run(); return; }
        var selected = profile;
        if (selected != null) items.add(new ChoiceSheet.Option(str(R.string.proxy_disable),
                str(R.string.proxy_direct), !enabled, () -> switchTo(selected, false)));
        items.add(new ChoiceSheet.Option(str(R.string.action_cancel), false, null));
        choices = ChoiceSheet.show(activity, style, str(R.string.proxy_subscription),
                str(R.string.proxy_scope), items);
    }

    private void switchTo(IptvStore.Feed feed, boolean on) {
        if (!IptvNetwork.sameProfile(feed, catalog.feed(feed.id()))
                || (!on && !IptvNetwork.sameProfile(feed, profile))) {
            message(str(R.string.proxy_changed), true);
            return;
        }
        if (IptvNetwork.sameProfile(profile, feed) && enabled == on) return;
        network.selectProxy(catalog.feed(feed.id()), on);
        networkChanged.run();
        refresh();
    }

    private void update() {
        if (!catalog.ready || profile == null || updating) return;
        long id = profile.id();
        catalog.update(profile, false, ok -> {
            if (!dialog.isShowing() || profile == null || profile.id() != id) return;
            refresh();
            if (!ok) message(str(R.string.ip_update_failed), true);
            else if (!picking() || IptvNetwork.PROXY.equals(policy) || network.tubeAllowed(policy))
                message(str(R.string.proxy_updated, profile.nodes().size()), false);
        });
    }

    private void activate(String name) {
        if (!picking()) { testOne(name); return; }
        String route = name.isEmpty() ? IptvNetwork.PROXY : IptvNetwork.node(profile, name);
        if (!network.enabled() || !IptvNetwork.sameProfile(profile, network.activeProfile())) {
            refresh();
            return;
        }
        dialog.dismiss();
        select.accept(route);
    }

    private void testAll() {
        if (probes.busy()) probes.cancel();
        else if (profile != null) start(profile.nodes());
    }

    private void testOne(String name) {
        if (probes.busy()) probes.cancel();
        start(Collections.singletonList(name));
    }

    private void start(List<String> names) {
        if (profile == null || names.isEmpty() || updating) return;
        batch = names;
        completed = passed = 0;
        test.setText(R.string.proxy_stop);
        meter.setMax(batch.size());
        meter.setProgress(0);
        meter.setVisibility(VISIBLE);
        progress();
        probes.nodes(profile, batch, 0, this::measured);
    }

    private void progress() {
        String current = batch.get(completed);
        nodes.testing(current);
        message(str(R.string.proxy_progress, completed + 1, batch.size(), passed, current), false);
    }

    private void measured(String name, JSONObject result) {
        if (!dialog.isShowing()) return;
        String error = result.optString("error");
        if ("stopped".equals(error) || "changed".equals(error)) {
            nodes.testing(null);
            meter.setVisibility(View.INVISIBLE);
            if (nodes.fastestFirst()) populate();
            idle();
            message(str("changed".equals(error) ? R.string.proxy_changed : R.string.proxy_stopped), false);
            return;
        }
        NodeLatencyStore.Sample sample = network.latency.save(profile.id(), name, result);
        String reading = nodes.saveReading(name, sample);
        if (result.optBoolean("ok")) passed++;
        sort.setEnabled(true);
        meter.setProgress(++completed);
        if (completed < batch.size()) { progress(); return; }
        nodes.testing(null);
        meter.setVisibility(View.INVISIBLE);
        test.setText(R.string.ip_latency_all);
        if (nodes.fastestFirst()) populate();
        message(batch.size() == 1 ? reading + "  ·  " + name
                : str(R.string.proxy_done, passed, completed), passed == 0);
    }
}

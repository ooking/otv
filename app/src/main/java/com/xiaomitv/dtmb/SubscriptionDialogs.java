package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

final class SubscriptionDialogs {
    private final Activity context;
    private final SharedPreferences prefs;
    private final IptvCatalog catalog;
    private final Runnable changed;
    private final TvStyle style;
    private final Consumer<String> phone;
    private int sequence;
    private AlertDialog probeDialog;

    SubscriptionDialogs(Activity context, SharedPreferences prefs, IptvCatalog catalog, Runnable changed, Consumer<String> phone) {
        this.phone = phone;
        this.context = context;
        this.prefs = prefs;
        this.catalog = catalog;
        this.changed = changed;
        style = new TvStyle(context);
    }

    void pause() {
        sequence++;
        if (probeDialog != null) probeDialog.dismiss();
    }

    private String str(int id, Object... args) { return context.getString(id, args); }

    private final class Menu {
        final List<String> rows = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        void add(String label, Runnable action) { rows.add(label); actions.add(action); }
        void show(String title) {
            new AlertDialog.Builder(context).setTitle(title)
                    .setItems(rows.toArray(new String[0]), (d,i) -> actions.get(i).run())
                    .setNegativeButton(R.string.action_back, null).show();
        }
    }

    void list(boolean proxy) {
        Menu menu = new Menu();
        menu.add(str(R.string.phone_settings), () -> phone.accept(proxy ? "proxy" : "feeds"));
        if (proxy) {
            menu.add(str(R.string.ip_proxy) + " · " + str(catalog.network.enabled()
                    ? R.string.action_disable : R.string.action_enable), () -> {
                if (catalog.network.activeProfile() == null) { add(true); return; }
                prefs.edit().putBoolean("proxy_enabled", !catalog.network.enabled()).apply();
                changed.run();
                list(true);
            });
            var active = catalog.network.activeProfile();
            if (active != null && !active.nodes().isEmpty())
                menu.add(str(R.string.ip_latency),() -> latency(active));
            menu.add(str(R.string.ip_default) + " · " + label(prefs.getString("route_default", IptvNetwork.AUTO)),
                    () -> route("route_default"));
        }
        menu.add("＋ " + str(proxy ? R.string.ip_add_proxy : R.string.ip_add), () -> add(proxy));
        for (IptvStore.Feed feed : catalog.feeds()) {
            if (feed.proxy() != proxy) continue;
            String status = feed.enabled() ? "" : " · " + str(R.string.ip_disabled);
            if (feed == catalog.network.activeProfile()) status += " ✓";
            if (prefs.getBoolean("failed_" + feed.id(), false)) status += " · " + str(R.string.ip_old);
            String date = feed.updated() == 0 ? str(R.string.ip_not_synced)
                    : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(new Date(feed.updated()));
            menu.add(feed.name() + status + " · " + (proxy ? feed.nodes().size() : feed.channels().size())
                    + " · " + date, () -> manage(feed));
        }
        if (menu.rows.size() > (proxy ? 4 : 2)) menu.add(str(R.string.ip_update_all), () -> {
            for (IptvStore.Feed f : catalog.feeds()) if (f.enabled() && f.proxy() == proxy) catalog.update(f,true);
        });
        menu.show(str(proxy ? R.string.ip_proxy : R.string.ip_feeds));
    }

    private void latency(IptvStore.Feed feed) {
        Menu menu = new Menu();
        Consumer<List<String>> start = nodes -> probeDialog =
                new NodeLatencyDialog(context,catalog.network,feed).show(nodes);
        menu.add(str(R.string.ip_latency_all),() -> start.accept(feed.nodes()));
        for (String name : feed.nodes())
            menu.add(name,() -> start.accept(java.util.Collections.singletonList(name)));
        menu.show(str(R.string.ip_latency) + " · www.gstatic.com");
    }

    private void manage(IptvStore.Feed feed) {
        Menu menu = new Menu();
        if (feed.proxy()) {
            menu.add(str(R.string.ip_activate), () -> {
                prefs.edit().putLong("proxy_profile",feed.id()).putBoolean("proxy_enabled",true).apply();
                changed.run();
                list(true);
            });
        } else {
            menu.add(str(feed.enabled() ? R.string.action_disable : R.string.action_enable),
                    () -> catalog.change(feed.id(),"enabled",feed.enabled() ? 0 : 1));
            menu.add(str(R.string.ip_route) + " · " + label(catalog.network.policy(feed.id(),0)),
                    () -> route("route_feed_" + feed.id()));
            if (!feed.guide().isEmpty()) menu.add(str(R.string.ip_guide), () -> catalog.refreshGuide(feed));
        }
        menu.add(str(R.string.ip_probe), () -> checkSubscription(feed));
        menu.add(str(R.string.ip_update), () -> catalog.update(feed,true));
        menu.add(str(R.string.ip_hours, feed.hours()), () -> new AlertDialog.Builder(context)
                .setTitle(R.string.ip_schedule).setItems(new String[]{str(R.string.ip_manual),
                        "6 h", "12 h", "24 h", "48 h"}, (d,i) ->
                        catalog.change(feed.id(),"hours",new int[]{0,6,12,24,48}[i])).show());
        menu.add(str(R.string.ip_edit) + " · " + str(R.string.phone_scan), () -> phone.accept("edit-" + feed.id()));
        menu.add(str(R.string.ip_delete), () -> new AlertDialog.Builder(context).setTitle(feed.name())
                .setMessage(R.string.ip_delete_hint).setNegativeButton(R.string.action_cancel,null)
                .setPositiveButton(R.string.ip_delete, (d,i) -> {
                    if (catalog.network.activeProfile() == feed)
                        prefs.edit().remove("proxy_profile").putBoolean("proxy_enabled",false).apply();
                    catalog.change(feed.id(),"delete",0);
                }).show());
        menu.show(feed.name());
    }

    private void checkSubscription(IptvStore.Feed feed) {
        if (probeDialog != null) probeDialog.dismiss();
        IptvProbe probe = new IptvProbe(catalog.network,feed,null,0,0);
        AlertDialog dialog = new AlertDialog.Builder(context).setTitle(feed.name())
                .setMessage(R.string.ip_reading).setNegativeButton(R.string.action_back,null).show();
        probeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            probe.cancel();
            if (probeDialog == dialog) probeDialog = null;
        });
        new Thread(() -> {
            String message;
            try {
                var result = probe.run();
                if (result.optBoolean("ok")) {
                    message = str(feed.proxy() ? R.string.ip_probe_nodes : R.string.ip_probe_channels,
                            result.getInt("count"),result.getLong("first"),result.getLong("ms"));
                } else {
                    message = switch (result.optString("error")) {
                        case "http" -> "HTTP " + result.optInt("code");
                        case "timeout" -> str(R.string.ip_timeout);
                        case "proxy" -> str(R.string.ip_node_error);
                        default -> str(R.string.ip_invalid);
                    };
                }
            } catch (Exception error) { message = str(R.string.ip_invalid); }
            String text = message;
            context.runOnUiThread(() -> {
                if (dialog.isShowing() && !context.isFinishing()) dialog.setMessage(text);
            });
        },"otv-check-link").start();
    }

    void add(boolean proxy) {
        Menu menu = new Menu();
        menu.add(str(R.string.ip_scan), () -> phone.accept(proxy ? "clash" : "add"));
        menu.add(str(R.string.ip_remote), () -> manual(proxy));
        menu.show(str(proxy ? R.string.ip_add_proxy : R.string.ip_add));
    }

    private EditText field(LinearLayout form, int hint, boolean secret) {
        EditText field = new EditText(context);
        field.setHint(hint);
        field.setSingleLine();
        if (secret) {
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            field.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
            field.setSaveEnabled(false);
        }
        form.addView(field, new LinearLayout.LayoutParams(-1,-2));
        return field;
    }

    void manual(boolean proxy) {
        ScrollView scroll = new ScrollView(context);
        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(style.dp(22),0,style.dp(22),0);
        scroll.addView(form);
        EditText name = field(form,R.string.ip_name,false);
        EditText url = field(form,R.string.ip_url,true);
        EditText guide = proxy ? null : field(form,R.string.ip_xml,true);
        CheckBox http = new CheckBox(context);
        if (!proxy) {
            http.setText(R.string.ip_http);
            form.addView(http);
        }
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(proxy ? R.string.ip_add_proxy : R.string.ip_add).setView(scroll)
                .setNegativeButton(R.string.action_cancel,null).setPositiveButton(R.string.ip_preview,null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String link = url.getText().toString().trim();
            okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(link);
            if (parsed == null || !parsed.isHttps() || link.length() > 4096) {
                url.setError(str(R.string.ip_url)); return;
            }
            String label = Playlist.clean(name.getText().toString());
            var draft = new IptvCatalog.Draft(0,proxy,
                    label.isEmpty() ? parsed.host() : label,link,
                    proxy ? "" : guide.getText().toString().trim(),http.isChecked());
            dialog.dismiss();
            preview(draft);
        });
    }

    private void preview(IptvCatalog.Draft draft) {
        int token = ++sequence;
        AlertDialog busy = new AlertDialog.Builder(context).setMessage(R.string.ip_reading)
                .setNegativeButton(R.string.action_cancel,(d,i) -> sequence++).show();
        busy.setOnCancelListener(d -> sequence++);
        catalog.preview(draft, preview -> {
            busy.dismiss();
            if (token != sequence || context.isFinishing()) return;
            if (preview == null) {
                Toast.makeText(context,R.string.ip_invalid,Toast.LENGTH_LONG).show();
                return;
            }
            String text = draft.proxy() ? str(R.string.ip_nodes,preview.count())
                    : str(R.string.ip_count,preview.count(),preview.list().skipped(),
                        preview.config().optString("epg").isEmpty() ? "—" : "✓");
            new AlertDialog.Builder(context).setTitle(draft.name()).setMessage(text)
                    .setPositiveButton(R.string.action_confirm,(d,i) -> catalog.confirm(preview))
                    .setNegativeButton(R.string.action_cancel,null).show();
        });
    }

    String label(String route) {
        return switch (route) {
            case IptvNetwork.AUTO -> str(R.string.ip_auto);
            case IptvNetwork.DIRECT -> str(R.string.ip_direct);
            case IptvNetwork.PROXY -> str(R.string.ip_proxy_only);
            default -> IptvNetwork.label(route);
        };
    }

    void route(String key) {
        Menu menu = new Menu();
        Consumer<String> save = value -> {
            prefs.edit().putString(key,value).apply();
            changed.run();
        };
        if (!"route_default".equals(key)) menu.add(str(R.string.ip_inherit),() -> save.accept(null));
        for (String value : new String[]{IptvNetwork.AUTO,IptvNetwork.DIRECT,IptvNetwork.PROXY})
            menu.add(label(value), () -> save.accept(value));
        IptvStore.Feed profile = catalog.network.activeProfile();
        if (profile != null) for (String route : catalog.network.history.order(profile,0)) {
            int timing = catalog.network.history.timing(route);
            menu.add(IptvNetwork.label(route) + (timing == 0 ? "" : " · " + str(R.string.ip_first_frame,timing)),
                    () -> save.accept(route));
        }
        menu.show(str(R.string.ip_route));
    }

    void sources(TvListings.Channel channel, int current) {
        String[] labels = new String[channel.streams().size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = (i+1) + " · " + okhttp3.HttpUrl.get(channel.streams().get(i)).host();
        new AlertDialog.Builder(context).setTitle(R.string.ip_stream)
                .setSingleChoiceItems(labels,current,(d,i) -> {
                    prefs.edit().putInt("source_" + channel.id(),i).apply();
                    d.dismiss();
                    changed.run();
                }).show();
    }
}

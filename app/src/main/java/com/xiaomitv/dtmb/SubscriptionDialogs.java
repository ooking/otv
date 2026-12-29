package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 电视端仅保留播放期间的轻量切换弹窗（切换当前频道线路与备用播放源）。
 * 订阅增删改查、Clash 代理配置与频道管理统一收敛到手机网页端。
 */
final class SubscriptionDialogs {
    private final Activity context;
    private final SharedPreferences prefs;
    private final IptvCatalog catalog;
    private final Runnable changed;

    SubscriptionDialogs(Activity context, SharedPreferences prefs, IptvCatalog catalog, Runnable changed) {
        this.context = context;
        this.prefs = prefs;
        this.catalog = catalog;
        this.changed = changed;
    }

    private String str(int id, Object... args) {
        return context.getString(id, args);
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
        List<String> rows = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        Consumer<String> save = value -> {
            prefs.edit().putString(key, value).apply();
            changed.run();
        };
        if (!"route_default".equals(key)) {
            rows.add(str(R.string.ip_inherit));
            actions.add(() -> save.accept(null));
        }
        for (String value : new String[]{IptvNetwork.AUTO, IptvNetwork.DIRECT, IptvNetwork.PROXY}) {
            rows.add(label(value));
            actions.add(() -> save.accept(value));
        }
        IptvStore.Feed profile = catalog.network.activeProfile();
        if (profile != null) {
            for (String route : catalog.network.history.order(profile, 0)) {
                int timing = catalog.network.history.timing(route);
                rows.add(IptvNetwork.label(route)
                        + (timing == 0 ? "" : " · " + str(R.string.ip_first_frame, timing)));
                actions.add(() -> save.accept(route));
            }
        }
        new AlertDialog.Builder(context)
                .setTitle(R.string.ip_route)
                .setItems(rows.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .setNegativeButton(R.string.action_back, null)
                .show();
    }

    void sources(TvListings.Channel channel, int current) {
        String[] labels = new String[channel.streams().size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = (i + 1) + " · " + okhttp3.HttpUrl.get(channel.streams().get(i)).host();
        }
        new AlertDialog.Builder(context)
                .setTitle(R.string.ip_stream)
                .setSingleChoiceItems(labels, current, (d, i) -> {
                    prefs.edit().putInt("source_" + channel.id(), i).apply();
                    d.dismiss();
                    changed.run();
                })
                .show();
    }
}

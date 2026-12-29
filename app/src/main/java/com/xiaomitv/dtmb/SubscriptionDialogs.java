package com.xiaomitv.dtmb;

import android.app.Activity;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 电视端仅保留播放期间的轻量切换面板（切换当前频道线路与备用播放源），
 * 复用 tvOS 悬浮毛玻璃 ChoiceSheet 组件。
 */
final class SubscriptionDialogs {
    private final Activity context;
    private final SharedPreferences prefs;
    private final IptvCatalog catalog;
    private final Runnable changed;
    private final TvStyle style;

    SubscriptionDialogs(Activity context, SharedPreferences prefs, IptvCatalog catalog, Runnable changed) {
        this.context = context;
        this.prefs = prefs;
        this.catalog = catalog;
        this.changed = changed;
        this.style = new TvStyle(context);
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
        style.reloadTheme();
        String current = prefs.getString(key, null);
        List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
        Consumer<String> save = value -> {
            prefs.edit().putString(key, value).apply();
            changed.run();
        };
        if (!"route_default".equals(key)) {
            options.add(new TvComponents.ChoiceSheet.Option(str(R.string.ip_inherit), current == null, () -> save.accept(null)));
        }
        for (String value : new String[]{IptvNetwork.AUTO, IptvNetwork.DIRECT, IptvNetwork.PROXY}) {
            options.add(new TvComponents.ChoiceSheet.Option(label(value), value.equals(current), () -> save.accept(value)));
        }
        IptvStore.Feed profile = catalog.network.activeProfile();
        if (profile != null) {
            for (String route : catalog.network.history.order(profile, 0)) {
                int timing = catalog.network.history.timing(route);
                String sub = timing == 0 ? "" : str(R.string.ip_first_frame, timing);
                options.add(new TvComponents.ChoiceSheet.Option(
                        IptvNetwork.label(route), sub, route.equals(current), () -> save.accept(route)));
            }
        }
        TvComponents.ChoiceSheet.show(context, style, str(R.string.ip_route), "", options);
    }

    void sources(TvListings.Channel channel, int current) {
        style.reloadTheme();
        List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
        for (int i = 0; i < channel.streams().size(); i++) {
            int idx = i;
            String host = okhttp3.HttpUrl.get(channel.streams().get(i)).host();
            options.add(new TvComponents.ChoiceSheet.Option(
                    str(R.string.ip_stream) + " " + (i + 1), host, i == current, () -> {
                prefs.edit().putInt("source_" + channel.id(), idx).apply();
                changed.run();
            }));
        }
        TvComponents.ChoiceSheet.show(context, style, str(R.string.ip_stream), channel.name(), options);
    }
}

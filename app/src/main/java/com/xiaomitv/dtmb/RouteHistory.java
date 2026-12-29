package com.xiaomitv.dtmb;

import android.content.SharedPreferences;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Passive timings from actual video playback. No synthetic traffic or background speed tests. */
final class RouteHistory {
    private record Sample(int firstFrameMs, long retryAfter) {}
    private final ConcurrentHashMap<String,Sample> samples = new ConcurrentHashMap<>();
    private final SharedPreferences prefs;

    RouteHistory(SharedPreferences prefs) { this.prefs = prefs; }

    void success(long channel, String route, int elapsed) {
        prefs.edit().putString("last_route_" + channel,route).apply();
        Sample last = samples.get(route);
        int previous = last == null ? 0 : last.firstFrameMs();
        samples.put(route, new Sample(previous <= 0 ? elapsed : (previous * 2 + elapsed)/3,0));
    }

    void failure(String route) {
        int prior = timing(route);
        samples.put(route,new Sample(prior,SystemClock.elapsedRealtime()+60000));
    }

    int timing(String route) {
        Sample sample = samples.get(route);
        return sample == null ? 0 : sample.firstFrameMs();
    }

    List<String> order(IptvStore.Feed profile, long channel) {
        List<String> routes = new ArrayList<>();
        String last = prefs.getString("last_route_" + channel,"");
        long now = SystemClock.elapsedRealtime();
        for (String name : profile.nodes()) routes.add(IptvNetwork.node(profile,name));
        routes.sort(Comparator.comparingInt(route -> {
            Sample sample = samples.get(route);
            if (sample != null && sample.retryAfter() > now) return Integer.MAX_VALUE;
            if (route.equals(last)) return 0;
            return sample == null || sample.firstFrameMs() == 0 ? 30000 : sample.firstFrameMs();
        }));
        return routes;
    }
}

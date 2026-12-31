package com.xiaomitv.dtmb;

import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * 持久化保存每个代理订阅下各节点的上一次测速延时结果，直到下次测速更新或订阅被删除。
 * 测速数据与 RouteHistory 的真实播放首帧耗时严格隔离。
 */
final class NodeLatencyStore {
    record Sample(int ms, int code, String error, long testedAt) {
        boolean ok() { return ms >= 0; }

        JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("ok", ok());
                obj.put("ms", ms);
                if (code > 0) obj.put("code", code);
                if (error != null && !error.isEmpty()) obj.put("error", error);
                if (testedAt > 0) obj.put("at", testedAt);
            } catch (Exception ignored) {}
            return obj;
        }
    }

    private static final String PREFIX = "node_latency_";
    private final SharedPreferences prefs;
    private final Map<Long, Map<String, Sample>> cache = new HashMap<>();

    NodeLatencyStore(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    synchronized Map<String, Sample> snapshot(long profileId) {
        Map<String, Sample> map = load(profileId);
        return map.isEmpty() ? Collections.emptyMap() : new HashMap<>(map);
    }

    synchronized Sample save(long profileId, String nodeName, JSONObject response) {
        if (profileId <= 0 || nodeName == null || nodeName.isEmpty() || response == null) return null;
        String error = response.optString("error", "");
        // 中途停止或订阅变更不构成有效测速，保留该节点上一次的结果
        if ("stopped".equals(error) || "changed".equals(error)) return null;
        boolean ok = response.optBoolean("ok");
        int ms = ok ? response.optInt("ms", -1) : -1;
        int code = !ok && response.has("code") ? response.optInt("code", 0) : 0;
        Sample sample = new Sample(ms, code, ok ? "" : error, System.currentTimeMillis());
        Map<String, Sample> map = load(profileId);
        map.put(nodeName, sample);
        persist(profileId, map);
        return sample;
    }

    synchronized void prune(long profileId, Collection<String> validNodes) {
        if (profileId <= 0) return;
        Map<String, Sample> map = load(profileId);
        if (map.isEmpty()) return;
        Set<String> keep = validNodes == null ? Collections.emptySet() : new HashSet<>(validNodes);
        if (map.keySet().retainAll(keep)) {
            persist(profileId, map);
        }
    }

    synchronized void clear(long profileId) {
        if (profileId <= 0) return;
        cache.remove(profileId);
        prefs.edit().remove(PREFIX + profileId).apply();
    }

    private Map<String, Sample> load(long profileId) {
        Map<String, Sample> existing = cache.get(profileId);
        if (existing != null) return existing;
        Map<String, Sample> parsed = decode(prefs.getString(PREFIX + profileId, null));
        cache.put(profileId, parsed);
        return parsed;
    }

    private void persist(long profileId, Map<String, Sample> map) {
        if (map.isEmpty()) {
            prefs.edit().remove(PREFIX + profileId).apply();
            return;
        }
        prefs.edit().putString(PREFIX + profileId, encode(map)).apply();
    }

    static String encode(Map<String, Sample> map) {
        JSONObject root = new JSONObject();
        for (Map.Entry<String, Sample> entry : map.entrySet()) {
            Sample s = entry.getValue();
            if (s == null) continue;
            try {
                JSONObject item = new JSONObject();
                item.put("ms", s.ms());
                if (s.code() > 0) item.put("code", s.code());
                if (s.error() != null && !s.error().isEmpty()) item.put("error", s.error());
                if (s.testedAt() > 0) item.put("at", s.testedAt());
                root.put(entry.getKey(), item);
            } catch (Exception ignored) {}
        }
        return root.toString();
    }

    static Map<String, Sample> decode(String raw) {
        Map<String, Sample> result = new HashMap<>();
        if (raw == null || raw.isEmpty()) return result;
        try {
            JSONObject root = new JSONObject(raw);
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                JSONObject item = root.optJSONObject(name);
                if (item == null) continue;
                int ms = item.optInt("ms", -1);
                int code = item.optInt("code", 0);
                String error = item.optString("error", "");
                long testedAt = item.optLong("at", 0);
                result.put(name, new Sample(ms, code, error, testedAt));
            }
        } catch (Exception ignored) {}
        return result;
    }
}

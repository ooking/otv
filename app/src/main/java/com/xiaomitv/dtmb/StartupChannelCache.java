package com.xiaomitv.dtmb;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.xiaomitv.dtmb.TvListings.Channel;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** One encrypted raw IPTV channel. Only used on the catalog worker after checking the live feed row. */
final class StartupChannelCache {
    private static final String KEY = "channel_v1";
    private static final int MAX_BYTES = 128 * 1024;
    private final SharedPreferences storage;
    private final IptvStore store;
    private long savedId = -1;
    private long savedRevision;

    StartupChannelCache(Context context, IptvStore store) {
        storage = context.getSharedPreferences("startup_cache", Context.MODE_PRIVATE);
        this.store = store;
    }

    Channel read(long id, long feed, long revision) {
        try {
            String value = storage.getString(KEY, "");
            if (value.isEmpty() || value.length() > MAX_BYTES * 2) return null;
            byte[] raw = store.unseal(Base64.decode(value, Base64.NO_WRAP));
            JSONObject json = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            if (json.getLong("id") != id || json.getLong("feed") != feed
                    || json.getLong("revision") != revision) return null;
            JSONArray entries = json.getJSONArray("streams");
            if (entries.length() == 0 || entries.length() > 12) return null;
            List<String> urls = new ArrayList<>();
            for (int i = 0; i < entries.length(); i++) urls.add(entries.getString(i));
            Channel channel = new Channel(id, json.getString("number"), json.getString("name"), feed,
                    json.getString("group"), json.getString("tvg"), json.getString("alias"),
                    json.getString("logo"), urls);
            savedId = id;
            savedRevision = revision;
            return channel;
        } catch (Exception ignored) {
            // Corrupt or unavailable cache is a miss. The original playlist remains authoritative.
            return null;
        }
    }

    void save(long id, IptvStore.Feed feed) {
        if (feed == null || !feed.enabled() || feed.proxy()) {
            if (storage.contains(KEY)) storage.edit().remove(KEY).apply();
            savedId = -1;
            return;
        }
        if (savedId == id && savedRevision == feed.updated()) return;
        for (Channel c : feed.channels()) {
            if (c.id() != id) continue;
            try {
                byte[] data = new JSONObject().put("id", id).put("feed", feed.id())
                        .put("revision", feed.updated()).put("number", c.number()).put("name", c.name())
                        .put("group", c.group()).put("tvg", c.tvg()).put("alias", c.alias())
                        .put("logo", c.logo()).put("streams", new JSONArray(c.streams()))
                        .toString().getBytes(StandardCharsets.UTF_8);
                if (data.length > MAX_BYTES) return;
                storage.edit().putString(KEY, Base64.encodeToString(store.seal(data), Base64.NO_WRAP)).apply();
                savedId = id;
                savedRevision = feed.updated();
            } catch (Exception ignored) {
                // Never block normal playback or write unencrypted fallback data.
            }
            return;
        }
    }
}

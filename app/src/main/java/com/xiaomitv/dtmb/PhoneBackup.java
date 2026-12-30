package com.xiaomitv.dtmb;

import android.content.SharedPreferences;
import com.xiaomitv.dtmb.TvListings.Channel;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Portable, allow-listed settings only. Never serialize raw preferences, source URLs or credentials. */
final class PhoneBackup {
    private PhoneBackup() {}

    static SharedPreferences.Editor setPlayback(SharedPreferences.Editor edit,String key,String value) {
        if ("quality".equals(key) && value.matches("0|480|720|1080|2160"))
            return edit.putInt("video_limit",Integer.parseInt(value));
        if (("audio".equals(key) || "text".equals(key)) && value.matches("|zh|yue|en|ja|ko")
                || "text".equals(key) && "off".equals(value))
            return edit.putString(key+"_pref",value);
        throw new IllegalArgumentException();
    }

    private static Map<Long,String> identities(List<Channel> channels,List<IptvStore.Feed> feeds) {
        Map<Long,String> sources = new HashMap<>(), result = new HashMap<>();
        for (var f : feeds) sources.put(f.id(),f.name());
        for (Channel c : channels) {
            String key = c.youtube() ? "YouTube\n"+c.alias() : c.iptv() ? "IPTV\n"+sources.get(c.feed())+"\n"+
                    (c.tvg().isEmpty() ? "name:"+c.originalName() : "id:"+c.tvg())
                    : "DTMB\n"+c.number()+"\n"+c.originalName();
            result.put(c.id(),key);
        }
        return result;
    }

    static JSONObject export(SharedPreferences prefs,List<Channel> channels,List<IptvStore.Feed> feeds) throws Exception {
        Map<Long,String> keys = identities(channels,feeds);
        Set<String> favorite = prefs.getStringSet("favorites",Collections.emptySet());
        Set<String> hidden = ChannelManager.loadHidden(prefs);
        JSONArray rows = new JSONArray(), groups = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (Channel c : channels) {
            String id = Long.toString(c.id());
            rows.put(new JSONObject().put("key",keys.get(c.id())).put("fav",favorite.contains(id))
                    .put("hidden",hidden.contains(id)).put("name",prefs.getString("name_"+id,""))
                    .put("xml",prefs.getString("xml_id_"+id,"")).put("category",prefs.getString("category_"+id,"")));
            String g = c.group();
            if (!g.isEmpty() && seen.add(g)) groups.put(new JSONObject().put("key",g)
                    .put("alias",prefs.getString("group_name_"+g,"")).put("hide",prefs.getBoolean("hide_group_"+g,false))
                    .put("order",prefs.getInt("group_order_"+g,Integer.MAX_VALUE)));
        }
        return new JSONObject().put("format","otv-settings-1").put("channels",rows).put("groups",groups)
                .put("startup",keys.get(prefs.getLong("startup_channel",-1)))
                .put("clock",prefs.getInt("clock_position",0)).put("compat",prefs.getBoolean("xiaomi_audio",true))
                .put("quality",prefs.getInt("video_limit",0)).put("audio",prefs.getString("audio_pref",""))
                .put("text",prefs.getString("text_pref",""));
    }

    record Restore(SharedPreferences.Editor edit, int matched, int total) {}

    static Restore prepare(SharedPreferences prefs,JSONObject root,List<Channel> channels,
                        List<IptvStore.Feed> feeds) throws Exception {
        if (!"otv-settings-1".equals(root.getString("format"))) throw new IllegalArgumentException();
        Map<String,Long> lookup = new HashMap<>();
        for (var entry : identities(channels,feeds).entrySet())
            lookup.merge(entry.getValue(),entry.getKey(),(a,b) -> -1L);
        var edit = prefs.edit();
        int clock = root.getInt("clock");
        if (clock<0 || clock>2) throw new IllegalArgumentException();
        edit.putInt("clock_position",clock).putBoolean("xiaomi_audio",root.getBoolean("compat"));
        for (String key : new String[]{"quality","audio","text"}) setPlayback(edit,key,root.getString(key));
        Set<String> favorite = new HashSet<>(prefs.getStringSet("favorites",Collections.emptySet()));
        Set<String> hidden = ChannelManager.loadHidden(prefs);
        JSONArray rows = root.getJSONArray("channels"), groups = root.getJSONArray("groups");
        if (rows.length()>15000 || groups.length()>5000) throw new IllegalArgumentException();
        // A repeated identifier on either TV is ambiguous, even if the other TV has only one copy.
        Set<String> sourceKeys = new HashSet<>();
        for (int i=0; i<rows.length(); i++) {
            String key = rows.getJSONObject(i).getString("key");
            if (!sourceKeys.add(key)) lookup.remove(key);
        }
        Set<String> groupKeys = new HashSet<>();
        for (Channel c : channels) groupKeys.add(c.group());
        List<Long> order = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (int i=0; i<rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            long id = lookup.getOrDefault(row.getString("key"),-1L);
            if (id<0 || !seen.add(id)) continue;
            order.add(id);
            String key = Long.toString(id);
            if (row.getBoolean("fav")) favorite.add(key); else favorite.remove(key);
            if (row.getBoolean("hidden")) hidden.add(key); else hidden.remove(key);
            put(edit,"name_"+key,row.getString("name"));
            String category = Playlist.clean(row.getString("category"));
            groupKeys.add(category);
            put(edit,"category_"+key,category);
            put(edit,"xml_id_"+key,row.getString("xml"));
        }
        for (int i=0; i<groups.length(); i++) {
            JSONObject row = groups.getJSONObject(i);
            String g = Playlist.clean(row.getString("key"));
            if (g.isEmpty() || !groupKeys.remove(g)) continue;
            put(edit,"group_name_"+g,row.getString("alias"));
            edit.putInt("group_order_"+g,row.getInt("order")).putBoolean("hide_group_"+g,row.getBoolean("hide"));
        }
        if (!order.isEmpty()) {
            for (Channel c : channels) if (!seen.contains(c.id())) order.add(c.id());
            edit.putString(ChannelManager.PREF_CHANNEL_ORDER,ChannelManager.serializeOrder(order));
        }
        String startup = root.optString("startup");
        long target = lookup.getOrDefault(startup,-1L);
        if (startup.isEmpty() || target >= 0) edit.putLong("startup_channel",target);
        edit.putStringSet("favorites",favorite).putStringSet(ChannelManager.PREF_HIDDEN_CHANNELS,hidden);
        return new Restore(edit,seen.size(),rows.length());
    }

    private static void put(SharedPreferences.Editor edit,String key,String raw) {
        String text = Playlist.clean(raw);
        edit.putString(key,text.isEmpty() ? null : text);
    }
}

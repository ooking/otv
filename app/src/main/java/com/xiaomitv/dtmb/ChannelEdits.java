package com.xiaomitv.dtmb;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;
import com.xiaomitv.dtmb.TvListings.Channel;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ChannelEdits {
    private ChannelEdits() {}

    // Merges stay within one feed. Ordinary channels need only their own presentation overrides.
    static Channel forStartup(List<Channel> channels, long target, SharedPreferences prefs) {
        for (Channel c : channels) {
            if (c.id() != target) continue;
            if (!prefs.contains("merge_" + target) && !prefs.getBoolean("merged_" + target, false)) {
                return decorate(Collections.singletonList(c), prefs).get(0);
            }
            for (Channel edited : decorate(channels, prefs)) if (edited.id() == target) return edited;
            break;
        }
        return null;
    }

    static List<Channel> decorate(List<Channel> raw,SharedPreferences prefs) {
        Map<String,?> values = prefs.getAll();
        Map<Long,Channel> index = new HashMap<>();
        for (Channel c : raw) index.put(c.id(),c);
        Map<Long,List<String>> alternate = new HashMap<>();
        Set<Long> absorbed = new HashSet<>();
        for (Channel c : raw) {
            if (!c.iptv() || c.youtube() || !(values.get("merge_"+c.id()) instanceof Long id)) continue;
            Channel parent = index.get(id);
            // Keep each subscription's network and HTTP consent boundary intact.
            if (parent == null || parent.feed()!=c.feed() || values.containsKey("merge_"+id)) continue;
            List<String> streams = alternate.computeIfAbsent(id,k -> new ArrayList<>(parent.streams()));
            for (String url : c.streams()) if (!streams.contains(url)) streams.add(url);
            absorbed.add(c.id());
        }
        List<Channel> result = new ArrayList<>(raw.size());
        for (Channel c : raw) {
            if (absorbed.contains(c.id())) continue;
            String id = Long.toString(c.id());
            String name = values.get("name_"+id) instanceof String n ? n : c.name();
            String group = values.get("category_"+id) instanceof String g ? g : c.group();
            String logo = values.get("art_"+id) instanceof String version ? "local:"+version : c.logo();
            if (!alternate.containsKey(c.id()) && name.equals(c.name()) && group.equals(c.group())
                    && logo.equals(c.logo())) result.add(c);
            else result.add(new Channel(c.id(),c.number(),name,c.feed(),group,c.tvg(),c.alias(),logo,
                    alternate.getOrDefault(c.id(),c.streams()),c.originalName(),c.inputId()));
        }
        return result;
    }

    static void batch(SharedPreferences prefs,List<Channel> lineup,Set<String> ids,String operation,String value) {
        if (ids.isEmpty() || ids.size()>250) throw new IllegalArgumentException();
        List<Channel> targets = new ArrayList<>();
        for (Channel c : lineup) if (ids.contains(Long.toString(c.id()))) targets.add(c);
        if (targets.size()!=ids.size()) throw new IllegalArgumentException();
        var editor = prefs.edit();
        switch (operation) {
            case "favorite","unfavorite","hide","show" -> {
                String key = operation.endsWith("favorite") ? "favorites" : ChannelManager.PREF_HIDDEN_CHANNELS;
                Set<String> entries = new HashSet<>(prefs.getStringSet(key,Collections.emptySet()));
                if (operation.equals("favorite") || operation.equals("hide")) entries.addAll(ids);
                else entries.removeAll(ids);
                editor.putStringSet(key,entries);
            }
            case "category" -> {
                String group = Playlist.clean(value);
                for (Channel c : targets) {
                    if (!c.iptv()) throw new IllegalArgumentException();
                    editor.putString("category_"+c.id(),group.isEmpty() ? null : group);
                }
            }
            case "merge" -> {
                Channel parent = targets.get(0);
                if (targets.size()<2 || targets.size()>12 || !parent.iptv() || parent.youtube()) throw new IllegalArgumentException();
                for (Channel c : targets) {
                    if (c.feed()!=parent.feed() || prefs.getBoolean("merged_"+c.id(),false))
                        throw new IllegalArgumentException();
                    if (c!=parent) editor.putLong("merge_"+c.id(),parent.id());
                }
                editor.putBoolean("merged_"+parent.id(),true);
            }
            case "split" -> {
                if (targets.size()!=1) throw new IllegalArgumentException();
                long parent = targets.get(0).id();
                for (var entry : prefs.getAll().entrySet()) {
                    if (entry.getKey().startsWith("merge_") && Long.valueOf(parent).equals(entry.getValue()))
                        editor.remove(entry.getKey());
                }
                editor.remove("merged_"+parent);
            }
            default -> throw new IllegalArgumentException();
        }
        editor.apply();
    }

    private static File file(Context context,long id) {
        return new File(context.getFilesDir(),"station-" + id + ".png");
    }

    static byte[] logo(Context context,long id) throws IOException {
        try (var in = new AtomicFile(file(context,id)).openRead()) { return IptvNetwork.bytes(in,512*1024); }
    }

    static void storeLogo(Context context,long id,byte[] data) throws IOException {
        AtomicFile file = new AtomicFile(file(context,id));
        if (data == null) { file.delete(); return; }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data,0,data.length,options);
        int size = Math.max(options.outHeight,options.outWidth);
        if (size<=0 || size>8192) throw new IOException();
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (size/options.inSampleSize > 256) options.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeByteArray(data,0,data.length,options);
        if (bitmap == null) throw new IOException();
        var out = file.startWrite();
        try {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG,100,out)) throw new IOException();
            file.finishWrite(out);
        } catch (Exception error) {
            file.failWrite(out);
            throw new IOException();
        } finally { bitmap.recycle(); }
    }
}

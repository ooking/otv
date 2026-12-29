package com.xiaomitv.dtmb;

import android.content.SharedPreferences;
import android.os.Handler;
import com.xiaomitv.dtmb.TvListings.Channel;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/** Independent XMLTV sources. URLs are encrypted with the same key as the IPTV catalog. */
final class GuideSources {
    private final SharedPreferences prefs;
    private final IptvStore store;
    private final IptvNetwork network;
    private final Handler main;
    private final ExecutorService worker;
    private final ProgramGuide guide;
    private final Set<String> loading = new HashSet<>();
    private List<Channel> channels = Collections.emptyList();
    private volatile boolean closed;

    GuideSources(SharedPreferences prefs,IptvStore store,IptvNetwork network,Handler main,
                 ExecutorService worker,ProgramGuide guide) {
        this.prefs = prefs;
        this.store = store;
        this.network = network;
        this.main = main;
        this.worker = worker;
        this.guide = guide;
    }

    void setChannels(List<Channel> channels) {
        this.channels = channels;
        if (!channels.isEmpty()) refreshDue();
    }

    void close() { closed = true; }

    private Set<String> ids() {
        return new HashSet<>(prefs.getStringSet("xml_sources",Collections.emptySet()));
    }

    JSONArray describe() throws Exception {
        JSONArray result = new JSONArray();
        for (String id : ids()) {
            result.put(new JSONObject().put("id",id).put("name",prefs.getString("xml_name_"+id,""))
                    .put("hours",prefs.getInt("xml_hours_"+id,24)).put("shift",prefs.getInt("xml_shift_"+id,0))
                    .put("updated",prefs.getLong("xml_updated_"+id,0)).put("failed",prefs.getBoolean("xml_failed_"+id,false)));
        }
        return result;
    }

    void refreshDue() {
        if (channels.isEmpty() || closed) return;
        long now = System.currentTimeMillis();
        for (String id : ids()) {
            int hours = prefs.getInt("xml_hours_"+id,24);
            if (hours > 0 && !loading.contains(id) && now - prefs.getLong("xml_updated_"+id,0) >= hours*3600000L
                    && now - prefs.getLong("xml_attempt_"+id,0) >= 1800000L) {
                importGuide(id,null,null,hours,prefs.getInt("xml_shift_"+id,0),null,new CompletableFuture<>());
            }
        }
    }

    void command(JSONObject cmd, byte[] file, CompletableFuture<JSONObject> result) throws Exception {
        String id = cmd.optString("id");
        Set<String> ids = ids();
        if (!id.isEmpty() && !ids.contains(id)) throw new IllegalArgumentException();
        if (loading.contains(id)) throw new IllegalStateException();
        if ("xmlDelete".equals(cmd.getString("action"))) {
            if (!ids.remove(id)) throw new IllegalArgumentException();
            var editor = prefs.edit().putStringSet("xml_sources",ids);
            for (String key : new String[]{"url","name","hours","shift","updated","attempt","failed"})
                editor.remove("xml_"+key+"_"+id);
            editor.apply();
            result.complete(new JSONObject());
            return;
        }
        int shift = cmd.optInt("shift",0), hours = cmd.optInt("hours",0);
        if (shift < -840 || shift > 840 || !(hours==0 || hours==6 || hours==12 || hours==24 || hours==48))
            throw new IllegalArgumentException();
        String url = cmd.optString("url").trim();
        if (file == null && id.isEmpty() && (url.isEmpty() || ids.size() >= 16)) throw new IllegalArgumentException();
        if (url.length() > 4096) throw new IllegalArgumentException();
        importGuide(id.isEmpty() ? UUID.randomUUID().toString() : id,Playlist.clean(cmd.optString("name")),
                url.isEmpty() ? null : url,hours,shift,file,result);
    }

    private void importGuide(String id,String name,String url,int hours,int shift,byte[] file,
                             CompletableFuture<JSONObject> result) {
        List<Channel> lineup = channels;
        if (lineup.isEmpty() || !loading.add(id)) {
            result.completeExceptionally(new IllegalStateException());
            return;
        }
        if (ids().contains(id)) prefs.edit().putLong("xml_attempt_"+id,System.currentTimeMillis()).apply();
        worker.execute(() -> {
            try {
                if (closed) return;
                byte[] data = file;
                String encoded = prefs.getString("xml_url_"+id,"");
                if (file == null) {
                    String address = url == null
                            ? new String(store.unseal(Base64.getDecoder().decode(encoded)),StandardCharsets.UTF_8) : url;
                    data = network.download(address,12*1024*1024,network.routes(0,0),false).data();
                    if (url != null) encoded = Base64.getEncoder().encodeToString(store.seal(url.getBytes(StandardCharsets.UTF_8)));
                }
                String encrypted = encoded;
                var rows = XmlTvImporter.read(new ByteArrayInputStream(data),lineup,
                        System.currentTimeMillis(),false,shift,prefs.getAll());
                if (rows.isEmpty()) throw new IllegalArgumentException();
                main.post(() -> {
                    if (closed) return;
                    guide.acceptIptv(rows,ok -> {
                        if (closed) return;
                        if (!ok) { failed(id,result); return; }
                        loading.remove(id);
                        if (file == null) {
                            var sources = ids();
                            sources.add(id);
                            prefs.edit().putStringSet("xml_sources",sources).putString("xml_url_"+id,encrypted)
                                    .putString("xml_name_"+id,name == null || name.isEmpty()
                                            ? prefs.getString("xml_name_"+id,"XMLTV") : name)
                                    .putInt("xml_hours_"+id,hours).putInt("xml_shift_"+id,shift)
                                    .putLong("xml_updated_"+id,System.currentTimeMillis()).remove("xml_failed_"+id).apply();
                        }
                        try { result.complete(new JSONObject().put("matched",rows.size())); }
                        catch (Exception error) { result.completeExceptionally(error); }
                    });
                });
            } catch (Exception error) { main.post(() -> failed(id,result)); }
        });
    }

    private void failed(String id,CompletableFuture<JSONObject> result) {
        loading.remove(id);
        if (ids().contains(id)) prefs.edit().putBoolean("xml_failed_"+id,true).apply();
        result.completeExceptionally(new IllegalArgumentException());
    }
}

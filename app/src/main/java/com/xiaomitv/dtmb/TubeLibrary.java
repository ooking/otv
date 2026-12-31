package com.xiaomitv.dtmb;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/** TV-local lists. Only a validated ID can cross from search or phone into the player. */
final class TubeLibrary {
    static final int HISTORY_LIMIT = 100;
    enum Shelf { HISTORY, SAVED, LATER, QUEUE, FOLLOWING, LIVE }
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{11}");
    static final Pattern AUTHOR = Pattern.compile("UC[a-zA-Z0-9_-]{22}");
    static final long FEED = 1L << 62;
    record Video(String id, String title, String author, String owner, String duration, boolean live,
                 long published, String avatar) {
        Video(String id,String title,String author,String owner,String duration,boolean live){
            this(id,title,author,owner,duration,live,0,"");
        }
        Video {
            if (!valid(id)) throw new IllegalArgumentException();
            title = clean(title,140);
            if (title.isEmpty()) title = id;
            author = clean(author,70);
            owner = AUTHOR.matcher(owner).matches() ? owner : "";
            avatar = avatar == null ? "" : avatar;
            duration = clean(duration,16);
        }

        static Video link(String value) {
            String id = value.trim();
            if (!valid(id)) {
                if (id.length()>2048) throw new IllegalArgumentException();
                HttpUrl url = HttpUrl.parse(id);
                if (url == null || !url.isHttps() || !url.username().isEmpty() ||
                        !url.password().isEmpty() || url.port()!=443) throw new IllegalArgumentException();
                List<String> path = url.pathSegments();
                id = switch (url.host()) {
                    case "youtu.be" -> path.size()==1 ? path.get(0) : "";
                    case "youtube.com","www.youtube.com","m.youtube.com","music.youtube.com" ->
                        path.size()==1 && "watch".equals(path.get(0)) ? url.queryParameter("v") :
                        path.size()==2 && path.get(0).matches("shorts|live|embed") ? path.get(1) : "";
                    default -> "";
                };
            }
            return new Video(id,id,"YouTube","","",false);
        }

        private static String clean(String text,int max) {
            if (text == null) return "";
            String plain = text.replaceAll("[\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]"," ").trim();
            return plain.substring(0,Math.min(max,plain.length()));
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("id",id).put("title",title).put("author",author)
                    .put("owner",owner).put("duration",duration).put("live",live).put("published",published);
        }
    }

    static boolean valid(String id) { return id!=null && ID.matcher(id).matches(); }

    private final SharedPreferences prefs;
    private final java.util.EnumMap<Shelf,List<Video>> lists = new java.util.EnumMap<>(Shelf.class);

    TubeLibrary(Context context) {
        prefs = context.getSharedPreferences("youtube_local",Context.MODE_PRIVATE);
    }

    String region(){ return prefs.getString("discovery_region",""); }
    void region(String code){ prefs.edit().putString("discovery_region",code).apply(); }

    List<Video> list(Shelf shelf) {
        List<Video> entries = lists.get(shelf);
        if (entries!=null) return entries;
        entries = new ArrayList<>();
        try {
            JSONArray raw = new JSONArray(prefs.getString(shelf.name(),"[]"));
            for(int i=0;i<raw.length() && i<HISTORY_LIMIT;i++) {
                JSONObject o=raw.optJSONObject(i);
                if(o!=null && valid(o.optString("id"))) entries.add(new Video(o.optString("id"),o.optString("title"),
                        o.optString("author"),o.optString("owner"),o.optString("duration"),o.optBoolean("live"),o.optLong("published"),o.optString("avatar")));
            }
        } catch (JSONException ignored) { }
        entries = Collections.unmodifiableList(entries);
        lists.put(shelf,entries);
        return entries;
    }

    private boolean same(Shelf shelf,Video a,Video b) {
        return shelf==Shelf.FOLLOWING ? a.owner.equals(b.owner) : a.id.equals(b.id);
    }

    boolean has(Shelf shelf,Video video) {
        for(Video item:list(shelf)) if(same(shelf,item,video)) return true;
        return false;
    }

    void set(Shelf shelf,Video video,boolean add) {
        if(shelf==Shelf.FOLLOWING && video.owner.isEmpty()) throw new IllegalArgumentException();
        List<Video> entries=new ArrayList<>(list(shelf));
        if(shelf==Shelf.QUEUE && add && has(shelf,video)) return;
        entries.removeIf(item->same(shelf,item,video));
        int limit=shelf==Shelf.HISTORY?HISTORY_LIMIT:50;
        if(add && entries.size()>=limit && shelf!=Shelf.HISTORY) throw new IllegalStateException();
        if(add) entries.add(shelf==Shelf.QUEUE?entries.size():0,video);
        SharedPreferences.Editor edit=prefs.edit();
        if(entries.size()>limit) edit.remove("pos_"+entries.remove(limit).id);
        if(shelf==Shelf.HISTORY && !add) edit.remove("pos_"+video.id);
        JSONArray json=new JSONArray();
        try { for(Video item:entries) {
            JSONObject row=item.json();
            if(shelf==Shelf.FOLLOWING)row.put("avatar",item.avatar());
            json.put(row);
        } }
        catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        lists.put(shelf,Collections.unmodifiableList(entries));
        edit.putString(shelf.name(),json.toString()).apply();
    }

    int position(Video v) { return v.live ? 0 : prefs.getInt("pos_"+v.id,0); }
    void position(Video v,int seconds) {
        if(!v.live && seconds>=0 && seconds<=604800 && seconds!=position(v))
            prefs.edit().putInt("pos_"+v.id,seconds).apply();
    }

    /** 读取本机最近搜索关键词（最多 12 条，按最近使用倒序）。 */
    List<String> searchHistory() {
        List<String> result = new ArrayList<>();
        try {
            JSONArray raw = new JSONArray(prefs.getString("search_history","[]"));
            for(int i=0;i<raw.length() && i<12;i++) {
                String term = raw.optString(i,"").trim();
                if(!term.isEmpty() && !result.contains(term)) result.add(term);
            }
        } catch (JSONException ignored) { }
        return result;
    }

    void recordSearch(String term) {
        String clean = term==null ? "" : term.trim();
        if(clean.isEmpty() || clean.contains("://")) return;
        if(clean.length()>120) clean = clean.substring(0,120);
        List<String> entries = new ArrayList<>(searchHistory());
        entries.remove(clean);
        entries.add(0,clean);
        if(entries.size()>12) entries = entries.subList(0,12);
        JSONArray json = new JSONArray();
        for(String s:entries) json.put(s);
        prefs.edit().putString("search_history",json.toString()).apply();
    }

    void removeSearch(String term) {
        List<String> entries = new ArrayList<>(searchHistory());
        if(!entries.remove(term)) return;
        JSONArray json = new JSONArray();
        for(String s:entries) json.put(s);
        prefs.edit().putString("search_history",json.toString()).apply();
    }

    void clearSearchHistory() {
        prefs.edit().remove("search_history").apply();
    }

    List<TvListings.Channel> channels() {
        List<TvListings.Channel> result=new ArrayList<>();
        for(Video v:list(Shelf.LIVE)) {
            long key=prefs.getLong("channel_"+v.id,0);
            if(key==0) {
                key=prefs.getLong("next_channel",1);
                prefs.edit().putLong("next_channel",key+1).putLong("channel_"+v.id,key).apply();
            }
            result.add(new TvListings.Channel(FEED+key,"YT"+key,v.title,FEED,"YouTube","",v.id,
                    "https://i.ytimg.com/vi/"+v.id+"/mqdefault.jpg",Collections.emptyList()));
        }
        return result;
    }
}

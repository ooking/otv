package com.xiaomitv.dtmb;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import okhttp3.HttpUrl;

/** All access runs on the subscription executor. An update commits the entire validated snapshot. */
final class IptvStore extends SQLiteOpenHelper {
    record Feed(long id, boolean proxy, String name, String url, String guide, boolean customGuide, boolean http,
                boolean enabled, int hours, long updated, byte[] data, List<String> nodes,
                List<TvListings.Channel> channels) {
        @Override public String toString() { return name; }
    }

    private static final String KEY = "otv.subscriptions.v1";
    private final DeviceCipher cipher = new DeviceCipher(KEY);
    private final AssetManager assets;

    IptvStore(Context context) {
        super(context.getApplicationContext(), "iptv.db", null, 1);
        assets = context.getApplicationContext().getAssets();
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE feeds(id INTEGER PRIMARY KEY AUTOINCREMENT, proxy INTEGER NOT NULL,"
                + "enabled INTEGER DEFAULT 1, hours INTEGER DEFAULT 24, updated INTEGER, config BLOB, data BLOB)");
        db.execSQL("CREATE TABLE identities(id INTEGER PRIMARY KEY AUTOINCREMENT, feed INTEGER NOT NULL,"
                + " identity TEXT NOT NULL, UNIQUE(feed,identity))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unknown schema");
    }

    byte[] seal(byte[] input) throws Exception { return cipher.seal(input); }
    byte[] unseal(byte[] data) throws Exception { return cipher.unseal(data); }

    private byte[] read(long id, String column) throws Exception {
        SQLiteDatabase db = getReadableDatabase();
        // Avoid the Android CursorWindow row size limit for large M3U files.
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        for (int pos = 1; ; pos += 262144) {
            try (Cursor cursor = db.rawQuery("SELECT substr(" + column + ",?,262144) FROM feeds WHERE id=?",
                    new String[]{String.valueOf(pos), String.valueOf(id)})) {
                if (!cursor.moveToFirst()) throw new IOException();
                byte[] chunk = cursor.getBlob(0);
                if (chunk == null) break;
                buffer.write(chunk);
                if (chunk.length < 262144) break;
            }
        }
        return unseal(buffer.toByteArray());
    }

    // Remove assets/iptv-defaults.json before distribution. Never recreate a deleted subscription.
    void addDefaults(List<Feed> feeds, SharedPreferences prefs) throws Exception {
        String marker = "iptv_defaults_v1";
        if (prefs.getBoolean(marker,false)) return;
        JSONArray defaults;
        try (var stream = assets.open("iptv-defaults.json")) {
            defaults = new JSONArray(new String(IptvNetwork.bytes(stream,16384),StandardCharsets.UTF_8));
        } catch (java.io.FileNotFoundException absent) {
            return;
        }

        List<Feed> added = new ArrayList<>();
        var urls = new java.util.HashSet<String>();
        for (Feed f : feeds) if (!f.proxy()) urls.add(HttpUrl.get(f.url()).toString());
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i=0; i<defaults.length(); i++) {
                JSONObject item = defaults.getJSONObject(i);
                HttpUrl url = HttpUrl.get(item.getString("url"));
                IptvNetwork.checkUrl(url,false);
                if (!urls.add(url.toString())) continue;
                String name = Playlist.clean(item.getString("name"));
                JSONObject config = new JSONObject().put("name",name).put("url",url.toString());
                ContentValues row = new ContentValues();
                row.put("config",seal(config.toString().getBytes(StandardCharsets.UTF_8)));
                row.put("proxy",false);
                row.put("updated",0); // No cached playlist yet. The normal scheduler fetches it.
                long id = db.insertOrThrow("feeds",null,row);
                added.add(new Feed(id,false,name,url.toString(),"",false,false,true,24,0,
                        null,java.util.Collections.emptyList(),java.util.Collections.emptyList()));
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        feeds.addAll(added);
        prefs.edit().putBoolean(marker,true).commit();
    }

    static final long CHANNEL_BIT = 1L << 61;
    private static final String FEEDS = "SELECT id,proxy,enabled,hours,updated FROM feeds";

    record Priority(List<Feed> feeds, long partialFeed) {}

    // Read the selected subscription and live proxy first. Never reuse a cached route or permission.
    Priority priority(long target, SharedPreferences prefs, StartupChannelCache cache) throws Exception {
        List<Feed> result = new ArrayList<>();
        long partial = -1;
        if (target < CHANNEL_BIT) return new Priority(result, partial);
        long profile = prefs.getBoolean("proxy_enabled", false) ? prefs.getLong("proxy_profile", 0) : 0;
        long row = target >= TubeLibrary.FEED ? -1 : target ^ CHANNEL_BIT;
        try (Cursor c = getReadableDatabase().rawQuery(FEEDS + " WHERE enabled=1 AND "
                + "((proxy=1 AND id=?) OR (proxy=0 AND id=(SELECT feed FROM identities WHERE id=?)))",
                new String[]{Long.toString(profile), Long.toString(row)})) {
            while (c.moveToNext()) {
                TvListings.Channel cached = null;
                if (c.getInt(1) == 0 && c.getLong(4) > 0 && !prefs.contains("merge_" + target)
                        && !prefs.getBoolean("merged_" + target, false)) {
                    cached = cache.read(target, c.getLong(0), c.getLong(4));
                    if (cached != null) partial = c.getLong(0);
                }
                result.add(readFeed(c, cached));
            }
        }
        return new Priority(result, partial);
    }

    List<Feed> load() throws Exception { return load(null); }

    List<Feed> load(Priority priority) throws Exception {
        List<Feed> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(FEEDS + " ORDER BY id", null)) {
            while (c.moveToNext()) {
                Feed loaded = null;
                if (priority != null && priority.partialFeed() != c.getLong(0)) {
                    for (Feed f : priority.feeds()) {
                        if (f.id() == c.getLong(0) && f.updated() == c.getLong(4)
                                && f.enabled() == (c.getInt(2) != 0) && f.hours() == c.getInt(3)) loaded = f;
                    }
                }
                result.add(loaded == null ? readFeed(c, null) : loaded);
            }
        }
        return result;
    }

    private Feed readFeed(Cursor c, TvListings.Channel cached) throws Exception {
        long id = c.getLong(0);
        JSONObject config = new JSONObject(new String(read(id, "config"), StandardCharsets.UTF_8));
        byte[] data = cached != null || c.getLong(4) == 0 ? null : read(id, "data");
        boolean proxy = c.getInt(1) != 0;
        List<String> nodes = new ArrayList<>();
        List<TvListings.Channel> channels = new ArrayList<>();
        String url = config.getString("url");
        boolean http = config.optBoolean("http");
        if (proxy) {
            JSONArray names = config.getJSONArray("nodes");
            for (int i = 0; i < names.length(); i++) nodes.add(names.getString(i));
        } else if (cached != null) {
            channels.add(cached);
        } else if (data != null) {
            Playlist list = Playlist.parse(new String(data, StandardCharsets.UTF_8),
                    HttpUrl.get(config.optString("base", url)), http);
            java.util.Map<String,Long> ids = new java.util.HashMap<>();
            try (Cursor rows = getReadableDatabase().rawQuery(
                    "SELECT id,identity FROM identities WHERE feed=?", args(id))) {
                while (rows.moveToNext()) ids.put(rows.getString(1), rows.getLong(0));
            }
            for (Playlist.Entry entry : list.entries()) {
                Long row = ids.get(entry.key());
                if (row == null) continue;
                // Separate positive namespace, preserving DTMB IDs and the -1 sentinel.
                channels.add(new TvListings.Channel(CHANNEL_BIT | row, entry.number(), entry.name(),
                        id, entry.group(), entry.tvg(), entry.alias(), entry.logo(), entry.urls()));
            }
        }
        return new Feed(id, proxy, config.getString("name"), url, config.optString("epg"), config.optBoolean("custom"),
                http, c.getInt(2) != 0, c.getInt(3), c.getLong(4), proxy ? data : null, nodes, channels);
    }

    long save(long id, JSONObject config, byte[] data, Playlist list) throws Exception {
        ContentValues values = new ContentValues();
        values.put("config", seal(config.toString().getBytes(StandardCharsets.UTF_8)));
        values.put("data", seal(data));
        values.put("updated", System.currentTimeMillis());
        values.put("proxy", list == null);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (id == 0) id = db.insertOrThrow("feeds", null, values);
            else if (db.update("feeds", values, "id=?", args(id)) != 1) throw new IOException();
            if (list != null) {
                try (android.database.sqlite.SQLiteStatement insert = db.compileStatement(
                        "INSERT OR IGNORE INTO identities(feed,identity) VALUES(?,?)")) {
                    insert.bindLong(1, id);
                    for (Playlist.Entry entry : list.entries()) {
                        insert.bindString(2, entry.key());
                        insert.executeInsert();
                    }
                }
            }
            db.setTransactionSuccessful();
            return id;
        } finally { db.endTransaction(); }
    }

    void change(long id, String column, int value) {
        SQLiteDatabase db = getWritableDatabase();
        if ("delete".equals(column)) {
            db.beginTransaction();
            try {
                db.delete("identities", "feed=?", args(id));
                db.delete("feeds", "id=?", args(id));
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        } else {
            ContentValues values = new ContentValues();
            values.put(column, value);
            db.update("feeds", values, "id=?", args(id));
        }
    }

    private static String[] args(long id) { return new String[]{Long.toString(id)}; }
}

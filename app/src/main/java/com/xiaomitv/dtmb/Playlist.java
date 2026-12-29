package com.xiaomitv.dtmb;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

record Playlist(List<Entry> entries, String guide, int skipped) {
    record Entry(String key, String name, String number, String group, String tvg,
                 String alias, String logo, List<String> urls) {}

    private static final Pattern ATTRIBUTE = Pattern.compile(
            "([a-zA-Z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]+))");
    private static final Pattern AUDIO = Pattern.compile(
            "(?i).*(?:\\.(?:aac|mp3|m4a|flac|ogg|opus|wav)|/audio)$");
    private static final Pattern RADIO = Pattern.compile(
            "(?i)(?:^|[ /_-])(?:radio|audio|fm)(?:$|[ /_-])|广播|廣播|电台|電台");

    static Playlist parse(String raw, HttpUrl base, boolean http) throws IOException {
        BufferedReader input = new BufferedReader(new StringReader(raw));
        Map<String, Entry> entries = new LinkedHashMap<>();
        String guide = "";
        Map<String, String> attrs = null;
        String title = "";
        int skipped = 0;
        for (String line; (line = input.readLine()) != null;) {
            if (line.length() > 16384) throw new IOException();
            line = line.trim().replace("\ufeff", "");
            if (line.startsWith("#EXT-X-")) throw new IOException("Expected channel list");
            if (line.startsWith("#EXTM3U")) {
                Map<String,String> header = attributes(line);
                guide = address(base, header.getOrDefault("x-tvg-url",
                        header.getOrDefault("url-tvg", "")).split(",", 2)[0], false);
            } else if (line.startsWith("#EXTINF:")) {
                int end = delimiter(line);
                attrs = attributes(end < 0 ? line : line.substring(0, end));
                title = end < 0 ? "" : clean(line.substring(end + 1));
            } else if (attrs != null && line.startsWith("#EXTGRP:")) {
                attrs.put("group-title", clean(line.substring(8)));
            } else if (attrs != null && !line.isEmpty() && !line.startsWith("#")) {
                Map<String,String> tags = attrs;
                attrs = null;
                String url = address(base, line, http);
                String group = tags.getOrDefault("group-title", "");
                String alias = tags.getOrDefault("tvg-name", "");
                String name = title.isEmpty() ? alias : title;
                String radio = tags.getOrDefault("radio", "");
                if (name.isEmpty() || url.isEmpty() || radio.matches("(?i)true|yes|1")
                        || RADIO.matcher(group + " " + name).find()
                        || AUDIO.matcher(HttpUrl.get(url).encodedPath()).matches()) {
                    skipped++;
                    continue;
                }
                String tvg = tags.getOrDefault("tvg-id", "");
                if (tvg.matches("(?i)0|-1|none|null|n/a")) tvg = "";
                String key = tvg.isEmpty() ? "name:" + group + "\n" + name : "id:" + tvg;
                Entry entry = entries.get(key);
                if (entry == null) {
                    if (entries.size() >= 5000) throw new IOException("Too many channels");
                    String number = tags.getOrDefault("tvg-chno", "");
                    if (!number.matches("[0-9.-]{1,8}")) number = String.valueOf(101 + entries.size());
                    entry = new Entry(key, name, number, group, tvg, alias,
                            address(base, tags.get("tvg-logo"), false), new ArrayList<>());
                    entries.put(key, entry);
                }
                if (entry.urls.size() < 12 && !entry.urls.contains(url)) entry.urls.add(url);
            }
        }
        if (entries.isEmpty()) throw new IOException("Empty playlist");
        return new Playlist(new ArrayList<>(entries.values()), guide, skipped);
    }

    private static int delimiter(String text) {
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '"') quoted = !quoted;
            if (!quoted && text.charAt(i) == ',') return i;
        }
        return -1;
    }

    private static Map<String,String> attributes(String line) {
        Map<String,String> result = new HashMap<>();
        Matcher m = ATTRIBUTE.matcher(line);
        while (m.find()) {
            String value = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4);
            result.put(m.group(1).toLowerCase(Locale.ROOT),
                    m.group(1).endsWith("url") || m.group(1).endsWith("logo") ? value : clean(value));
        }
        return result;
    }

    static String clean(String value) {
        String text = value.replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        return text.substring(0, Math.min(160, text.length()));
    }

    private static String address(HttpUrl base, String value, boolean http) {
        if (value == null || value.isEmpty() || value.length() > 8192) return "";
        HttpUrl url = base.resolve(value);
        return url != null && (http || url.isHttps()) && url.username().isEmpty()
                && url.password().isEmpty() ? url.toString() : "";
    }
}

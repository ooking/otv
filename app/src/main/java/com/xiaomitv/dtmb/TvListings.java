package com.xiaomitv.dtmb;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.media.tv.TvContract.Channels;
import android.media.tv.TvContract.Programs;
import android.net.Uri;
import android.os.CancellationSignal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class TvListings {
    static final String PERMISSION = "android.permission.READ_TV_LISTINGS";
    static final String INPUT_ID = "com.mediatek.tvinput/.tuner.TunerInputService/HW0";

    record Channel(long id, String number, String name, long feed, String group, String tvg,
                   String alias, String logo, List<String> streams, String originalName) {
        Channel(long id,String number,String name,long feed,String group,String tvg,
                String alias,String logo,List<String> streams) {
            this(id,number,name,feed,group,tvg,alias,logo,streams,name);
        }

        Channel(long id, String number, String name) {
            this(id, number, name, 0, "", "", "", "", java.util.Collections.emptyList());
        }

        boolean iptv() { return feed != 0; }

        @Override public String toString() { return label(); }

        String guideKey() {
            return iptv() ? "iptv:" + id : id + ":" + originalName;
        }

        String label() {
            return number.isEmpty() ? name : number + "  " + name;
        }

        long sortNumber() {
            int end = 0;
            while (end < number.length() && number.charAt(end) >= '0'
                    && number.charAt(end) <= '9') {
                end++;
            }
            try {
                return end == 0 ? Long.MAX_VALUE : Long.parseLong(number.substring(0, end));
            } catch (NumberFormatException ignored) {
                return Long.MAX_VALUE;
            }
        }
    }

    record Program(String title, long start, long end, String description) {
        Program {
            description = description == null ? "" : description.trim();
            if (description.length() > 4_000) {
                description = description.substring(0, description.offsetByCodePoints(0,
                        Math.min(3_999, description.codePointCount(0, description.length())))) + "…";
            }
        }

        Program withDescriptionFrom(Program other) {
            if (!description.isEmpty() || other == null || other.description.isEmpty()
                    || start != other.start || end != other.end || !title.equalsIgnoreCase(other.title)) {
                return this;
            }
            return new Program(title, start, end, other.description);
        }
    }

    private final Context context;
    private final ContentResolver resolver;

    TvListings(Context context) {
        this.context = context;
        this.resolver = context.getContentResolver();
    }

    List<Channel> channels(CancellationSignal signal) {
        List<Channel> dtmb = new ArrayList<>();
        List<Channel> tunerChannels = new ArrayList<>();
        String[] columns = {Channels._ID, Channels.COLUMN_DISPLAY_NUMBER,
                Channels.COLUMN_DISPLAY_NAME, Channels.COLUMN_TYPE, Channels.COLUMN_SERVICE_TYPE};
        try (Cursor cursor = resolver.query(TvContract.buildChannelsUriForInput(INPUT_ID),
                columns, null, null, null, signal)) {
            if (cursor == null) throw new IllegalStateException("TV provider unavailable");
            while (cursor.moveToNext()) {
                String service = cursor.getString(4);
                if (Channels.SERVICE_TYPE_AUDIO.equals(service)) continue;

                long id = cursor.getLong(0);
                Channel channel = new Channel(id, value(cursor.getString(1), ""),
                        value(cursor.getString(2), context.getString(R.string.default_channel_name, id)));
                tunerChannels.add(channel);
                String type = cursor.getString(3);
                if (Channels.TYPE_DTMB.equals(type)) {
                    dtmb.add(channel);
                }
            }
        }
        List<Channel> channels = dtmb.isEmpty() ? tunerChannels : dtmb;
        channels.sort(Comparator.comparingLong(Channel::sortNumber)
                .thenComparing(Channel::number).thenComparing(Channel::name)
                .thenComparingLong(Channel::id));
        return channels;
    }

    Map<String, List<Program>> programs(List<Channel> channels, long from, long until,
                                        CancellationSignal signal) {
        Map<Long, String> keys = new HashMap<>();
        for (Channel channel : channels) keys.put(channel.id(), channel.guideKey());
        Map<String, List<Program>> programs = new HashMap<>();
        String[] columns = {Programs.COLUMN_CHANNEL_ID, Programs.COLUMN_TITLE,
                Programs.COLUMN_START_TIME_UTC_MILLIS,
                Programs.COLUMN_END_TIME_UTC_MILLIS, Programs.COLUMN_SHORT_DESCRIPTION,
                Programs.COLUMN_LONG_DESCRIPTION};
        Uri uri = channels.size() == 1
                ? TvContract.buildProgramsUriForChannel(channels.get(0).id(), from, until)
                : Programs.CONTENT_URI;
        try (Cursor cursor = resolver.query(uri, columns, null, null, null, signal)) {
            if (cursor == null) throw new IllegalStateException("TV provider unavailable");
            while (cursor.moveToNext()) {
                signal.throwIfCanceled();
                String key = keys.get(cursor.getLong(0));
                if (key == null) continue;
                long start = cursor.getLong(2);
                long end = cursor.getLong(3);
                String title = cursor.getString(1);
                if (title != null && !title.trim().isEmpty()
                        && start < until && end > from && end > start) {
                    programs.computeIfAbsent(key, ignored -> new ArrayList<>())
                            .add(new Program(title.trim(), start, end,
                                    value(cursor.getString(5), cursor.getString(4))));
                }
            }
        }
        return programs;
    }

    private static String value(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }
}

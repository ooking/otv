package com.xiaomitv.dtmb;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.media.tv.TvContract.Channels;
import android.media.tv.TvContract.Programs;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.os.CancellationSignal;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class TvListings {
    private static final String TAG = "DtmbListings";
    static final String PERMISSION = "android.permission.READ_TV_LISTINGS";
    // 小米/MTK 默认调谐器 ID，仅作排序优先级参考，不再作为唯一硬编码来源
    static final String PREFERRED_MTK_INPUT_ID = "com.mediatek.tvinput/.tuner.TunerInputService/HW0";

    record Channel(long id, String number, String name, long feed, String group, String tvg,
                   String alias, String logo, List<String> streams, String originalName,
                   String inputId) {
        Channel {
            inputId = inputId == null ? "" : inputId;
        }

        Channel(long id, String number, String name, long feed, String group, String tvg,
                String alias, String logo, List<String> streams, String originalName) {
            this(id, number, name, feed, group, tvg, alias, logo, streams, originalName, "");
        }

        Channel(long id, String number, String name, long feed, String group, String tvg,
                String alias, String logo, List<String> streams) {
            this(id, number, name, feed, group, tvg, alias, logo, streams, name, "");
        }

        Channel(long id, String number, String name, String inputId) {
            this(id, number, name, 0, "", "", "", "", Collections.emptyList(), name, inputId);
        }

        Channel(long id, String number, String name) {
            this(id, number, name, "");
        }

        boolean iptv() { return feed != 0; }
        boolean youtube() { return feed == TubeLibrary.FEED; }
        String sourceLabel() { return youtube() ? "YouTube" : iptv() ? "IPTV" : "DTMB"; }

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

    /**
     * 动态发现设备上所有可用的 Android TIF 调谐器输入源（兼容不同品牌与芯片平台）。
     */
    static List<TvInputInfo> discoverTuners(Context context, TvInputManager manager) {
        if (manager == null) return Collections.emptyList();
        List<TvInputInfo> all;
        try {
            all = manager.getTvInputList();
        } catch (RuntimeException failure) {
            Log.w(TAG, "Unable to enumerate TV inputs", failure);
            return Collections.emptyList();
        }
        if (all == null || all.isEmpty()) return Collections.emptyList();
        List<TvInputInfo> tuners = new ArrayList<>();
        for (TvInputInfo info : all) {
            if (info == null || info.getType() != TvInputInfo.TYPE_TUNER) continue;
            try {
                if (info.isHidden(context)) continue;
            } catch (RuntimeException ignored) {
                // 部分定制 ROM 读取隐藏状态可能抛异常，默认视为可见
            }
            tuners.add(info);
        }
        tuners.sort(Comparator
                .comparingInt((TvInputInfo info) -> PREFERRED_MTK_INPUT_ID.equals(info.getId()) ? 0 : 1)
                .thenComparingInt(info -> info.isPassthroughInput() ? 1 : 0)
                .thenComparing(TvInputInfo::getId));
        return tuners;
    }

    /**
     * 判断是否为标准数字广播频道制式（用于无 DTMB 标记时在多制式电视上优先筛选数字频道）。
     */
    static boolean isDigitalBroadcastType(String type) {
        if (type == null || type.isEmpty()) return false;
        return switch (type) {
            case Channels.TYPE_DTMB,
                 Channels.TYPE_DVB_T, Channels.TYPE_DVB_T2,
                 Channels.TYPE_DVB_C, Channels.TYPE_DVB_C2,
                 Channels.TYPE_DVB_S, Channels.TYPE_DVB_S2,
                 Channels.TYPE_ATSC_T, Channels.TYPE_ATSC_C,
                 Channels.TYPE_ISDB_T, Channels.TYPE_ISDB_TB,
                 Channels.TYPE_ISDB_C, Channels.TYPE_ISDB_S,
                 Channels.TYPE_T_DMB, Channels.TYPE_S_DMB -> true;
            default -> false;
        };
    }

    List<Channel> channels(List<TvInputInfo> tuners, CancellationSignal signal) {
        if (tuners == null || tuners.isEmpty()) return Collections.emptyList();
        List<Channel> merged = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        boolean anyCursorAvailable = false;
        String[] columns = {Channels._ID, Channels.COLUMN_DISPLAY_NUMBER,
                Channels.COLUMN_DISPLAY_NAME, Channels.COLUMN_TYPE, Channels.COLUMN_SERVICE_TYPE};

        for (TvInputInfo tuner : tuners) {
            signal.throwIfCanceled();
            String inputId = tuner.getId();
            if (inputId == null || inputId.isEmpty()) continue;

            List<Channel> dtmb = new ArrayList<>();
            List<Channel> digital = new ArrayList<>();
            List<Channel> allForInput = new ArrayList<>();
            try (Cursor cursor = resolver.query(TvContract.buildChannelsUriForInput(inputId),
                    columns, null, null, null, signal)) {
                if (cursor == null) continue;
                anyCursorAvailable = true;
                while (cursor.moveToNext()) {
                    signal.throwIfCanceled();
                    String service = cursor.getString(4);
                    if (Channels.SERVICE_TYPE_AUDIO.equals(service)) continue;

                    long id = cursor.getLong(0);
                    if (!seenIds.add(id)) continue;
                    Channel channel = new Channel(id, value(cursor.getString(1), ""),
                            value(cursor.getString(2), context.getString(R.string.default_channel_name, id)),
                            inputId);
                    allForInput.add(channel);
                    String type = cursor.getString(3);
                    if (Channels.TYPE_DTMB.equals(type)) {
                        dtmb.add(channel);
                    }
                    if (isDigitalBroadcastType(type)) {
                        digital.add(channel);
                    }
                }
            }
            List<Channel> picked = !dtmb.isEmpty() ? dtmb
                    : (!digital.isEmpty() ? digital : allForInput);
            merged.addAll(picked);
        }

        if (!anyCursorAvailable) {
            throw new IllegalStateException("TV provider unavailable");
        }
        merged.sort(Comparator.comparingLong(Channel::sortNumber)
                .thenComparing(Channel::number).thenComparing(Channel::name)
                .thenComparingLong(Channel::id));
        return merged;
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

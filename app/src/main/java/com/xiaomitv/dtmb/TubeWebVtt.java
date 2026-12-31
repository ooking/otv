package com.xiaomitv.dtmb;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量纯 Java WebVTT 解析器与时间轴查询器，用于 YouTube 次字幕独立渲染。
 * 兼容标准 WebVTT 与 YouTube 自动生成字幕（含滚屏内联时间戳与 &lt;c&gt; 标签）。
 */
final class TubeWebVtt {
    record Cue(long startMs, long endMs, String text) {}

    static final TubeWebVtt EMPTY = new TubeWebVtt(Collections.emptyList());

    private static final Pattern TAG_PATTERN = Pattern.compile("<[^>]*>");
    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(x?[0-9a-fA-F]+);");

    private final List<Cue> cues;
    private final long[] prefixMaxEnd;

    private TubeWebVtt(List<Cue> cues) {
        this.cues = cues;
        this.prefixMaxEnd = new long[cues.size()];
        long max = 0L;
        for (int i = 0; i < cues.size(); i++) {
            long end = cues.get(i).endMs();
            if (end > max) max = end;
            prefixMaxEnd[i] = max;
        }
    }

    boolean isEmpty() {
        return cues.isEmpty();
    }

    int size() {
        return cues.size();
    }

    /** 解析 WebVTT 原文，返回按开始时间排序且可高效按时间片查询的实例。 */
    static TubeWebVtt parse(String raw) {
        if (raw == null || raw.isEmpty()) return EMPTY;
        String content = raw.startsWith("\uFEFF") ? raw.substring(1) : raw;
        String[] lines = content.split("\\r?\\n", -1);
        List<Cue> parsed = new ArrayList<>();

        int i = 0;
        while (i < lines.length) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                i++;
                continue;
            }
            // 跳过头部和元数据块（WEBVTT / NOTE / STYLE / REGION）
            if (line.startsWith("WEBVTT") || line.startsWith("NOTE")
                    || line.startsWith("STYLE") || line.startsWith("REGION")) {
                i++;
                while (i < lines.length && !lines[i].trim().isEmpty()) i++;
                continue;
            }

            // 兼容可选的 cue ID 行
            String timingLine = line;
            if (!timingLine.contains("-->")) {
                i++;
                if (i >= lines.length) break;
                timingLine = lines[i].trim();
                if (!timingLine.contains("-->")) {
                    while (i < lines.length && !lines[i].trim().isEmpty()) i++;
                    continue;
                }
            }

            long[] range = parseTiming(timingLine);
            i++;
            if (range == null) {
                while (i < lines.length && !lines[i].trim().isEmpty()) i++;
                continue;
            }

            LinkedHashSet<String> cueLines = new LinkedHashSet<>();
            while (i < lines.length && !lines[i].trim().isEmpty()) {
                String cleaned = cleanLine(lines[i]);
                if (!cleaned.isEmpty()) cueLines.add(cleaned);
                i++;
            }
            if (!cueLines.isEmpty() && range[1] > range[0]) {
                parsed.add(new Cue(range[0], range[1], String.join("\n", cueLines)));
            }
        }

        if (parsed.isEmpty()) return EMPTY;
        parsed.sort(Comparator.comparingLong(Cue::startMs));
        return new TubeWebVtt(parsed);
    }

    /** 查询指定播放时间点（毫秒）应显示的字幕文本，多条重叠时按行去重合并。 */
    String textAt(long positionMs) {
        if (cues.isEmpty() || positionMs < 0) return "";
        int lo = 0;
        int hi = cues.size() - 1;
        int lastStart = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (cues.get(mid).startMs() <= positionMs) {
                lastStart = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (lastStart < 0) return "";

        List<Cue> active = new ArrayList<>();
        for (int i = lastStart; i >= 0; i--) {
            if (prefixMaxEnd[i] <= positionMs) break;
            Cue cue = cues.get(i);
            if (cue.endMs() > positionMs) {
                active.add(cue);
            }
        }
        if (active.isEmpty()) return "";

        // 恢复按开始时间升序拼接并逐行去重
        LinkedHashSet<String> lines = new LinkedHashSet<>();
        for (int i = active.size() - 1; i >= 0; i--) {
            for (String part : active.get(i).text().split("\n")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) lines.add(trimmed);
            }
        }
        return String.join("\n", lines);
    }

    private static long[] parseTiming(String line) {
        int arrow = line.indexOf("-->");
        if (arrow <= 0) return null;
        String startPart = line.substring(0, arrow).trim();
        String rest = line.substring(arrow + 3).trim();
        if (rest.isEmpty()) return null;
        int space = rest.indexOf(' ');
        int tab = rest.indexOf('\t');
        int cut = space >= 0 && tab >= 0 ? Math.min(space, tab) : Math.max(space, tab);
        String endPart = cut > 0 ? rest.substring(0, cut).trim() : rest;

        long startMs = parseTimestamp(startPart);
        long endMs = parseTimestamp(endPart);
        if (startMs < 0 || endMs < 0) return null;
        return new long[]{startMs, endMs};
    }

    static long parseTimestamp(String raw) {
        if (raw == null || raw.isEmpty()) return -1L;
        String normalized = raw.trim().replace(',', '.');
        String[] parts = normalized.split(":");
        if (parts.length != 2 && parts.length != 3) return -1L;
        try {
            long hours = parts.length == 3 ? Long.parseLong(parts[0]) : 0L;
            long minutes = Long.parseLong(parts[parts.length - 2]);
            String secPart = parts[parts.length - 1];
            int dot = secPart.indexOf('.');
            long seconds;
            long millis = 0L;
            if (dot >= 0) {
                seconds = Long.parseLong(secPart.substring(0, dot));
                String frac = secPart.substring(dot + 1);
                if (frac.length() > 3) frac = frac.substring(0, 3);
                while (frac.length() < 3) frac += "0";
                millis = Long.parseLong(frac);
            } else {
                seconds = Long.parseLong(secPart);
            }
            if (hours < 0 || minutes < 0 || seconds < 0 || millis < 0) return -1L;
            return ((hours * 60L + minutes) * 60L + seconds) * 1000L + millis;
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static String cleanLine(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String stripped = TAG_PATTERN.matcher(raw).replaceAll("");
        String decoded = decodeEntities(stripped);
        return decoded.replace('\u00A0', ' ').trim();
    }

    private static String decodeEntities(String input) {
        if (input.indexOf('&') < 0) return input;
        String s = input
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ");
        if (s.indexOf("&#") < 0) return s;
        Matcher m = NUMERIC_ENTITY.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String token = m.group(1);
            try {
                int codePoint = token.startsWith("x") || token.startsWith("X")
                        ? Integer.parseInt(token.substring(1), 16)
                        : Integer.parseInt(token, 10);
                if (Character.isValidCodePoint(codePoint)) {
                    m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(codePoint))));
                    continue;
                }
            } catch (NumberFormatException ignored) {
                // 忽略非法数字实体，保留原文本
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}

package com.xiaomitv.dtmb;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

final class TubeDates {
    static long parse(String iso) {
        try { return Instant.parse(iso).toEpochMilli(); }
        catch (DateTimeParseException ignored) { return 0; }
    }

    static String label(long published, long now, ZoneId zone, Locale locale) {
        if (published <= 0) return "";
        LocalDate date = Instant.ofEpochMilli(published).atZone(zone).toLocalDate();
        long days = ChronoUnit.DAYS.between(date, Instant.ofEpochMilli(now).atZone(zone).toLocalDate());
        if (days < 0 || days >= 30) return date.toString();
        boolean zh = "zh".equals(locale.getLanguage());
        if (days == 0) return zh ? "今天" : "Today";
        if (zh) return days + " 天前";
        return days == 1 ? "1 day ago" : days + " days ago";
    }
}

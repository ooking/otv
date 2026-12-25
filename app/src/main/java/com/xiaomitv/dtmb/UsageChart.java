package com.xiaomitv.dtmb;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;

import static com.xiaomitv.dtmb.UsageSeries.fraction;

/** Non-focusable plot. The adjacent list provides exact values and remote selection. */
final class UsageChart extends View {
    private static final int[] COLORS = {0xff48dfb4, 0xff78acff, 0xfff4bd70, 0xffbf9af9, 0xfff18799};
    private static final int SOFT = 0xffaeb6c7;
    private static final int GRID = 0xff343a46;
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final float density;
    private final Locale locale;
    private final String[] weekdays = new String[7];
    private UsageTracker.Dimension dimension;
    private List<UsageSeries.Entry> rows;
    private long total;
    private long[] values;
    private LocalDate first;
    private int selected;
    private int slot;
    private String name;
    private String duration;
    private String share;
    private final String[] ticks = new String[5];
    private long scale;
    private LinearGradient gradient;
    private float gradientBottom;

    UsageChart(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        locale = getResources().getConfiguration().getLocales().get(0);
        for (int i = 0; i < 7; i++) {
            weekdays[i] = DayOfWeek.of(i + 1).getDisplayName(TextStyle.SHORT, locale);
        }
        paint.setTypeface(medium);
        paint.setFontFeatureSettings("tnum");
    }

    static int color(UsageTracker.Dimension dimension, UsageSeries.Entry entry, int index) {
        return switch (dimension) {
            case STATE -> entry.label().equals("live") ? COLORS[0] : COLORS[1];
            case CHANNEL -> index < COLORS.length ? COLORS[index] : 0xff8390a8;
            default -> COLORS[0];
        };
    }

    void show(UsageTracker.Dimension dimension, UsageStore.Report report, int days,
              int selected, String name, String duration, String share) {
        this.dimension = dimension;
        this.rows = report.bars();
        this.selected = selected;
        this.name = name;
        this.duration = duration;
        this.share = share;
        String key = rows.get(selected).label();
        total = dimension == UsageTracker.Dimension.CHANNEL ? report.watching() : report.total();
        switch (dimension) {
            case DATE -> {
                var window = UsageSeries.dates(rows, selected, report.today(), days);
                first = window.first();
                values = window.values();
                slot = (int) (LocalDate.parse(key).toEpochDay() - first.toEpochDay());
            }
            case HOUR, WEEKDAY -> {
                boolean hour = dimension == UsageTracker.Dimension.HOUR;
                values = UsageSeries.slots(rows, hour ? 0 : 1, hour ? 24 : 7);
                slot = Integer.parseInt(key) - (hour ? 0 : 1);
            }
            default -> values = null;
        }
        if (values != null) {
            scale = maximum();
            for (int i = 0; i < ticks.length; i++) {
                long seconds = Math.round(scale * (4 - i) / 4000.0);
                ticks[i] = String.format(locale, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
            }
        }
        setContentDescription(name + "  " + duration + "  " + share);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (rows == null || getHeight() < 90 * density) return;
        canvas.save();
        canvas.scale(density, density);
        float w = getWidth() / density;
        float h = getHeight() / density;
        switch (dimension) {
            case CHANNEL -> ring(canvas, w, h);
            case STATE -> split(canvas, w, h);
            case WEEKDAY -> weekdays(canvas, w, h);
            case HOUR, DATE -> timeline(canvas, w, h);
            default -> ring(canvas, w, h);
        }
        canvas.restore();
    }

    private void text(Canvas c, String value, float x, float y, float size, int color, Paint.Align align) {
        paint.setTextSize(size);
        paint.setColor(color);
        paint.setTextAlign(align);
        c.drawText(value, x, y - (paint.ascent() + paint.descent()) / 2, paint);
    }

    private void ring(Canvas c, float w, float h) {
        float radius = Math.min(w * .22f, h * .41f);
        float x = w * .26f;
        float y = h / 2;
        float angle = -90;
        paint.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            float sweep = (float) (360 * fraction(row.millis(), total));
            float gap = rows.size() == 1 ? 0 : Math.min(1.6f, sweep * .08f);
            paint.setStrokeWidth(radius * (i == selected ? .25f : .17f));
            paint.setColor(i == selected && i >= COLORS.length ? 0xffd4dfef : color(dimension, row, i));
            c.drawArc(x - radius, y - radius, x + radius, y + radius,
                    angle + gap / 2, sweep - gap, false, paint);
            angle += sweep;
        }
        paint.setStyle(Paint.Style.FILL);
        text(c, share, x, y, Math.min(31, radius * .34f), TvStyle.TEXT, Paint.Align.CENTER);
        float left = w * .55f;
        int accent = color(dimension, rows.get(selected), selected);
        text(c, "#" + (selected + 1), left, y - 39, 17, accent, Paint.Align.LEFT);
        paint.setTextSize(18);
        String title = TextUtils.ellipsize(name, paint,
                w - left, TextUtils.TruncateAt.END).toString();
        text(c, title, left, y - 9, 18, TvStyle.TEXT, Paint.Align.LEFT);
        text(c, duration, left, y + 28, Math.min(30, w / 18), accent, Paint.Align.LEFT);
    }

    private void split(Canvas c, float w, float h) {
        float x = 0;
        float y = h * .58f;
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            boolean live = row.label().equals("live");
            int tint = color(dimension, row, i);
            float next = x + (float) (w * fraction(row.millis(), total));
            paint.setColor(tint);
            c.drawRect(x, y, next, y + 26, paint);
            float anchor = i == 0 ? 0 : w;
            Paint.Align align = i == 0 ? Paint.Align.LEFT : Paint.Align.RIGHT;
            text(c, getContext().getString(live ? R.string.usage_live : R.string.usage_idle),
                    anchor, y - 72, 15, SOFT, align);
            text(c, String.format(locale, "%.1f%%", 100 * fraction(row.millis(), total)),
                    anchor, y - 34, 34, tint, align);
            x = next;
        }
        text(c, name + "   " + duration, w / 2, y + 53, 16, TvStyle.TEXT, Paint.Align.CENTER);
    }

    private long maximum() {
        long max = 1;
        for (long value : values) max = Math.max(max, value);
        return max;
    }

    private void weekdays(Canvas c, float w, float h) {
        float step = h / 7;
        for (int i = 0; i < 7; i++) {
            float y = (i + .5f) * step;
            int color = i == slot ? COLORS[0] : SOFT;
            text(c, weekdays[i], 0, y, 13, color, Paint.Align.LEFT);
            paint.setColor(GRID);
            c.drawRoundRect(48, y - 4, w - 76, y + 4, 4, 4, paint);
            if (values[i] == 0) continue;
            float end = 48 + (float) ((w - 124) * fraction(values[i], scale));
            paint.setColor(i == slot ? COLORS[0] : 0xff528d86);
            c.drawRoundRect(48, y - 5, end, y + 5, 5, 5, paint);
            text(c, String.format(locale, "%.1f%%", 100 * fraction(values[i], total)),
                    w, y, 13, color, Paint.Align.RIGHT);
        }
    }

    private void timeline(Canvas c, float w, float h) {
        float bottom = h - 26;
        float top = 43;
        boolean hourly = dimension == UsageTracker.Dimension.HOUR;
        text(c, name, 0, 13, 16, SOFT, Paint.Align.LEFT);
        text(c, duration, w, 13, 21, COLORS[0], Paint.Align.RIGHT);
        float axis = 65;
        paint.setStrokeWidth(1);
        for (int i = 0; i <= 4; i++) {
            float y = bottom - (bottom - top) * i / 4;
            if (i % 2 == 1 && (scale < 4000 || h < 165)) continue;
            if (i == 2 && scale < 2000) continue;
            text(c, ticks[i], axis - 10, y, 11, SOFT, Paint.Align.RIGHT);
            paint.setColor(GRID);
            c.drawLine(axis, y, w, y, paint);
        }
        c.translate(axis, 0);
        w -= axis;
        float inset = hourly ? 0 : 20;
        float step = (w - 2 * inset) / (hourly ? 24 : Math.max(1, values.length - 1));
        path.reset();
        float start = values.length == 1 ? w / 2 : inset;
        for (int i = 0; i < values.length; i++) {
            float x = hourly ? (i + .5f) * step : start + i * step;
            float y = bottom - (float) ((bottom - top) * fraction(values[i], scale));
            if (hourly) {
                paint.setColor(i == slot ? COLORS[0] : 0xff539c91);
                c.drawRoundRect(x - step * .35f, y, x + step * .35f, bottom, 3, 3, paint);
                if (i % 3 == 0 || i == 23) {
                    text(c, Integer.toString(i), x, h - 10, 12, SOFT, Paint.Align.CENTER);
                }
            } else {
                if (i == 0) path.moveTo(x, y);
                else path.lineTo(x, y);
                if (i == 0 || i == values.length - 1 || (i % 7 == 0 && values.length - i > 4)) {
                    LocalDate date = first.plusDays(i);
                    text(c, date.getMonthValue() + "/" + date.getDayOfMonth(), x, h - 10,
                            12, SOFT, Paint.Align.CENTER);
                }
            }
        }
        if (hourly) return;
        float focusX = start + slot * step;
        float focusY = bottom - (float) ((bottom - top) * fraction(values[slot], scale));
        paint.setColor(0x7748dfb4);
        c.drawLine(focusX, focusY, focusX, bottom, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.5f);
        paint.setColor(COLORS[0]);
        c.drawPath(path, paint);
        paint.setStyle(Paint.Style.FILL);
        path.lineTo(start + (values.length - 1) * step, bottom);
        path.lineTo(start, bottom);
        path.close();
        if (gradient == null || gradientBottom != bottom) {
            gradientBottom = bottom;
            gradient = new LinearGradient(0, top, 0, bottom, 0x6648dfb4, 0x0348dfb4, Shader.TileMode.CLAMP);
        }
        paint.setShader(gradient);
        c.drawPath(path, paint);
        paint.setShader(null);
        c.drawCircle(focusX, focusY, 5, paint);
    }
}

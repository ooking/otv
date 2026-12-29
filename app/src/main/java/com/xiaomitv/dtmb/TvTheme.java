package com.xiaomitv.dtmb;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import java.util.Locale;

/**
 * 电视端个性化外观配置中心（持久化到 live_tv 偏好）：
 * 统一管理 4 套精选主题色（默认高级黑）、4 档窗口透明度、4 档圆角大小与通用文案清洗。
 */
final class TvTheme {
    static final String PREF_THEME = "ui_theme";
    static final String PREF_ALPHA = "ui_alpha";
    static final String PREF_RADIUS = "ui_radius";

    enum Palette {
        OBSIDIAN("obsidian", R.string.theme_obsidian,
                0xff0b0c10, 0xff111318, 0xff16181f, 0xff101217, 0xff22252f, 0xff38bdf8),
        MIDNIGHT("midnight", R.string.theme_midnight,
                0xff090e1a, 0xff0f1628, 0xff172138, 0xff101726, 0xff22304d, 0xff60a5fa),
        AMBER("amber", R.string.theme_amber,
                0xff100d0b, 0xff181310, 0xff211a15, 0xff15110e, 0xff30251d, 0xfff59e0b),
        EMERALD("emerald", R.string.theme_emerald,
                0xff08110f, 0xff0e1b18, 0xff142521, 0xff0d1815, 0xff1d342e, 0xff34d399);

        final String key;
        final int labelRes;
        final int bgTop;
        final int bgMid;
        final int panelTop;
        final int panelBottom;
        final int rowHighlight;
        final int accent;

        Palette(String key, int labelRes, int bgTop, int bgMid, int panelTop, int panelBottom,
                int rowHighlight, int accent) {
            this.key = key;
            this.labelRes = labelRes;
            this.bgTop = bgTop;
            this.bgMid = bgMid;
            this.panelTop = panelTop;
            this.panelBottom = panelBottom;
            this.rowHighlight = rowHighlight;
            this.accent = accent;
        }

        static Palette of(String key) {
            for (Palette p : values()) if (p.key.equals(key)) return p;
            return OBSIDIAN;
        }
    }

    enum Opacity {
        SOLID(100, R.string.opacity_solid, 0xff),
        SUBTLE(95, R.string.opacity_subtle, 0xf2),
        MEDIUM(85, R.string.opacity_medium, 0xd9),
        GLASS(72, R.string.opacity_glass, 0xb8);

        final int percent;
        final int labelRes;
        final int alpha;

        Opacity(int percent, int labelRes, int alpha) {
            this.percent = percent;
            this.labelRes = labelRes;
            this.alpha = alpha;
        }

        static Opacity of(int percent) {
            for (Opacity o : values()) if (o.percent == percent) return o;
            return SUBTLE;
        }
    }

    enum Corner {
        SHARP(8, R.string.radius_sharp, 8, 6, 8),
        STANDARD(16, R.string.radius_standard, 16, 11, 12),
        ROUNDED(24, R.string.radius_rounded, 24, 15, 14),
        PILL(30, R.string.radius_large, 30, 18, 18);

        final int key;
        final int labelRes;
        final int panelDp;
        final int cardDp;
        final int itemDp;

        Corner(int key, int labelRes, int panelDp, int cardDp, int itemDp) {
            this.key = key;
            this.labelRes = labelRes;
            this.panelDp = panelDp;
            this.cardDp = cardDp;
            this.itemDp = itemDp;
        }

        static Corner of(int key) {
            for (Corner c : values()) if (c.key == key) return c;
            return ROUNDED;
        }
    }

    final Palette palette;
    final Opacity opacity;
    final Corner corner;

    private TvTheme(Palette palette, Opacity opacity, Corner corner) {
        this.palette = palette;
        this.opacity = opacity;
        this.corner = corner;
    }

    static TvTheme load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("live_tv", Context.MODE_PRIVATE);
        return new TvTheme(
                Palette.of(prefs.getString(PREF_THEME, Palette.OBSIDIAN.key)),
                Opacity.of(prefs.getInt(PREF_ALPHA, Opacity.SUBTLE.percent)),
                Corner.of(prefs.getInt(PREF_RADIUS, Corner.ROUNDED.key))
        );
    }

    static void savePalette(SharedPreferences prefs, Palette palette) {
        prefs.edit().putString(PREF_THEME, palette.key).apply();
    }

    static void saveOpacity(SharedPreferences prefs, Opacity opacity) {
        prefs.edit().putInt(PREF_ALPHA, opacity.percent).apply();
    }

    static void saveCorner(SharedPreferences prefs, Corner corner) {
        prefs.edit().putInt(PREF_RADIUS, corner.key).apply();
    }

    int withPanelAlpha(int rgbColor) {
        return Color.argb(opacity.alpha, Color.red(rgbColor), Color.green(rgbColor), Color.blue(rgbColor));
    }

    int withAlpha(int rgbColor, int alpha) {
        return Color.argb(Math.max(0, Math.min(255, alpha)),
                Color.red(rgbColor), Color.green(rgbColor), Color.blue(rgbColor));
    }

    /** 过滤 IPTV 公共源中常见的无意义脏分组名（如 Undefined / None / Uncategorized） */
    static String cleanGroup(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if ("undefined".equals(lower) || "none".equals(lower) || "null".equals(lower)
                || "unknown".equals(lower) || "uncategorized".equals(lower) || "other".equals(lower)) {
            return "";
        }
        return trimmed;
    }
}

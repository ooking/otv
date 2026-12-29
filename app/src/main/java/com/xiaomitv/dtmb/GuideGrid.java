package com.xiaomitv.dtmb;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.xiaomitv.dtmb.GuideTimeline.Slot;
import com.xiaomitv.dtmb.TvListings.Channel;
import com.xiaomitv.dtmb.TvListings.Program;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import static com.xiaomitv.dtmb.GuideTimeline.HOUR;
import static com.xiaomitv.dtmb.GuideTimeline.TICK;

/**
 * tvOS 影院玻璃风电子节目表（EPG）：
 * 半透明暗色毛玻璃叠在直播画面之上，顶部悬浮 Hero 详情 + 日期胶囊，
 * 中部为横向时间轴 × 纵向频道行圆角卡片矩阵，配当前时间发光竖线。
 */
final class GuideGrid extends LinearLayout {
    // 2 小时时间视窗让 15~30 分钟短节目也有充裕宽度完整展示标题
    private static final long VISIBLE_SPAN = 2 * HOUR;
    private static final long HALF_HOUR = HOUR / 2;

    private final Activity activity;
    private final String noProgramText;
    private final String cellLiveTagText;
    private final TvStyle style;
    private final TvScreen.Actions actions;
    private final ProgramReminders reminders;
    private final DateTimeFormatter dayFormat;
    private final DateTimeFormatter shortDayFormat;
    private final SimpleDateFormat clockFormat;
    private final SimpleDateFormat halfHourFormat;
    private final DateFormat timeFormat;

    // 顶部紧凑 Hero 区
    private final TextView heroNumBadge;
    private final TextView heroChannelName;
    private final TextView heroTimeSpan;
    private final TextView heroLiveTag;
    private final TextView reminderTag;
    private final TextView heroTitle;
    private final TextView heroSynopsis;
    private final TextView groupChip;
    private final TvComponents.PillBar dayBar;

    // 中部横向时间轴矩阵
    private final MatrixView matrix;

    private List<Channel> channels = Collections.emptyList();
    private Function<Channel, List<Program>> schedules = channel -> Collections.emptyList();
    private long playingId = -1;
    private int selectedChannelIndex;
    private long cursor;
    private long windowStart;
    private long earliest;
    private long latest;
    private long now;

    // 矩阵绘制几何参数
    private final int channelColWidth;
    private final int rulerHeight;
    private final int rowHeight;
    private final int rowGap;

    GuideGrid(Activity activity, TvStyle style, TvScreen.Actions actions, ProgramReminders reminders) {
        super(activity);
        this.activity = activity;
        this.style = style;
        this.actions = actions;
        this.reminders = reminders;
        this.noProgramText = activity.getString(R.string.sidebar_no_program);
        this.cellLiveTagText = activity.getString(R.string.guide_live_tag);
        Locale locale = AppLanguage.activeLocale(activity);
        dayFormat = DateTimeFormatter.ofPattern("MM/dd (E)", locale);
        shortDayFormat = DateTimeFormatter.ofPattern("MM/dd", locale);
        clockFormat = new SimpleDateFormat("HH:mm", locale);
        halfHourFormat = new SimpleDateFormat("HH:mm", locale);
        timeFormat = android.text.format.DateFormat.getTimeFormat(activity);

        setOrientation(VERTICAL);
        // 100% 不透明深色影院渐变底，紧凑边距把最大空间留给节目表网格
        setBackground(style.epgBackdrop());
        setPadding(style.insetX(), style.dp(14), style.insetX(), style.dp(10));
        setFocusable(true);
        setFocusableInTouchMode(true);

        channelColWidth = style.dp(168);
        rulerHeight = style.dp(32);
        rowHeight = style.dp(58);
        rowGap = style.dp(7);

        // 1. 顶部紧凑双行 Hero 区：最大程度释放下方节目表矩阵高度
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(VERTICAL);
        header.setPadding(0, 0, 0, style.dp(8));

        // 第一行：左侧[台号 + 频道 + 节目标题 + LIVE/预约]，右侧[分组胶囊 + 日期胶囊]
        LinearLayout topLine = new LinearLayout(activity);
        topLine.setOrientation(HORIZONTAL);
        topLine.setGravity(Gravity.CENTER_VERTICAL);

        heroNumBadge = TvComponents.channelNumberBadge(activity, style, false);
        topLine.addView(heroNumBadge);

        heroChannelName = style.text(14, 0xd8ffffff, true);
        style.trim(heroChannelName, 1);
        LayoutParams chLp = new LayoutParams(-2, -2);
        chLp.leftMargin = style.dp(8);
        topLine.addView(heroChannelName, chLp);

        heroTitle = style.text(19, TvStyle.TEXT, true);
        style.trim(heroTitle, 1);
        LayoutParams titleLp = new LayoutParams(0, -2, 1f);
        titleLp.leftMargin = style.dp(10);
        topLine.addView(heroTitle, titleLp);

        heroLiveTag = TvComponents.liveBadge(activity, style, cellLiveTagText, false);
        LayoutParams tagLp = new LayoutParams(-2, -2);
        tagLp.leftMargin = style.dp(8);
        topLine.addView(heroLiveTag, tagLp);

        reminderTag = TvComponents.reminderBadge(activity, style);
        reminderTag.setVisibility(GONE);
        topLine.addView(reminderTag, tagLp);

        groupChip = TvComponents.glassChip(activity, style, "");
        LayoutParams grpLp = new LayoutParams(-2, -2);
        grpLp.leftMargin = style.dp(10);
        topLine.addView(groupChip, grpLp);

        dayBar = new TvComponents.PillBar(activity, style);
        dayBar.setSelectOnFocus(false);
        dayBar.setOnSelect(this::selectDayKey);
        LayoutParams dayLp = new LayoutParams(-2, -2);
        dayLp.leftMargin = style.dp(8);
        topLine.addView(dayBar.view, dayLp);

        header.addView(topLine, new LayoutParams(-1, -2));

        // 第二行：精炼单行[起止时间 + 简介]（按 OK 可查看完整简介与预约）
        LinearLayout subLine = new LinearLayout(activity);
        subLine.setOrientation(HORIZONTAL);
        subLine.setGravity(Gravity.CENTER_VERTICAL);
        subLine.setPadding(0, style.dp(5), 0, 0);

        heroTimeSpan = style.text(13, TvStyle.ACCENT, true);
        heroTimeSpan.setFontFeatureSettings("tnum");
        style.trim(heroTimeSpan, 1);
        subLine.addView(heroTimeSpan);

        heroSynopsis = style.text(13, 0xb0d4dce8, false);
        style.trim(heroSynopsis, 1);
        LayoutParams synLp = new LayoutParams(0, -2, 1f);
        synLp.leftMargin = style.dp(12);
        subLine.addView(heroSynopsis, synLp);

        header.addView(subLine, new LayoutParams(-1, -2));
        addView(header, new LayoutParams(-1, -2));

        // 2. 中部：横向时间轴 × 纵向频道行矩阵（去掉页脚，占满剩余全部空间）
        matrix = new MatrixView(activity);
        dayBar.setOnMoveOut(null, () -> {
            requestFocus();
            matrix.invalidate();
        });
        addView(matrix, new LayoutParams(-1, 0, 1f));
    }

    /** 切换主题色或圆角大小时实时刷新节目表样式 */
    void applyTheme() {
        setBackground(style.epgBackdrop());
        groupChip.setBackground(style.chipSurface());
        heroTimeSpan.setTextColor(style.accentColor());
        dayBar.refreshTheme();
        matrix.invalidate();
    }

    void show(List<Channel> channels, long playingId, boolean onlyFavorites,
              Function<Channel, List<Program>> schedules) {
        cursor = System.currentTimeMillis();
        windowStart = halfHourOf(cursor);
        this.channels = Collections.emptyList();
        matrix.resetScroll();
        update(channels, playingId, onlyFavorites, schedules);
        requestFocus();
    }

    void update(List<Channel> channels, long playingId, boolean onlyFavorites,
                Function<Channel, List<Program>> schedules) {
        long selectedId = this.channels.isEmpty() || this.playingId != playingId
                ? playingId : this.channels.get(selectedChannelIndex).id();
        this.channels = channels;
        this.playingId = playingId;
        this.schedules = schedules;
        now = System.currentTimeMillis();
        earliest = now - GuideCache.HISTORY;
        groupChip.setText(actions.groupLabel());

        if (channels.isEmpty()) {
            heroNumBadge.setText("—");
            heroChannelName.setText("");
            heroTimeSpan.setText("");
            heroTitle.setText(onlyFavorites ? activity.getString(R.string.empty_no_favorites) : noProgramText);
            heroLiveTag.setVisibility(GONE);
            reminderTag.setVisibility(GONE);
            heroSynopsis.setText("");
            matrix.invalidate();
            return;
        }

        latest = halfHourOf(now) + VISIBLE_SPAN;
        for (Channel channel : channels) {
            List<Program> schedule = schedules.apply(channel);
            if (!schedule.isEmpty()) {
                long end = schedule.get(schedule.size() - 1).end();
                latest = Math.max(latest, Math.min(end, now + GuideCache.WINDOW));
            }
        }

        cursor = Math.max(earliest, Math.min(cursor, latest - 1));
        if (cursor < windowStart || cursor >= windowStart + VISIBLE_SPAN) windowStart = halfHourOf(cursor);
        int index = channelIndex(selectedId);
        selectedChannelIndex = index >= 0 ? index : Math.max(0, channelIndex(playingId));

        refreshDayBar();
        renderHeader();
        matrix.ensureVisible();
        matrix.invalidate();
    }

    private void refreshDayBar() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        LocalDate selected = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate();
        List<TvComponents.PillBar.Item> days = new ArrayList<>();
        for (int offset = -1; offset <= 2; offset++) {
            LocalDate d = today.plusDays(offset);
            String prefix = offset == -1 ? "昨天 " : offset == 0 ? "今天 " : offset == 1 ? "明天 " : "";
            days.add(new TvComponents.PillBar.Item(d.toString(), prefix + shortDayFormat.format(d)));
        }
        dayBar.setItems(days, selected.toString());
    }

    private void selectDayKey(String isoDate) {
        if (channels.isEmpty()) return;
        ZoneId zone = ZoneId.systemDefault();
        LocalDate target = LocalDate.parse(isoDate);
        LocalDate today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate();
        cursor = target.equals(today) ? System.currentTimeMillis()
                : GuideTimeline.onDay(cursor, target, zone, earliest, latest);
        windowStart = halfHourOf(cursor);
        renderHeader();
        matrix.invalidate();
    }

    void chooseDay() {
        if (channels.isEmpty()) return;
        ZoneId zone = ZoneId.systemDefault();
        LocalDate first = Instant.ofEpochMilli(earliest).atZone(zone).toLocalDate();
        LocalDate last = Instant.ofEpochMilli(latest - 1).atZone(zone).toLocalDate();
        LocalDate selected = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate();

        List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
        options.add(new TvComponents.ChoiceSheet.Option(activity.getString(R.string.guide_now), false, () -> {
            cursor = System.currentTimeMillis();
            windowStart = halfHourOf(cursor);
            refreshDayBar();
            renderHeader();
            restoreFocus();
        }));
        long spanDays = last.toEpochDay() - first.toEpochDay();
        for (int i = 0; i <= spanDays; i++) {
            LocalDate d = first.plusDays(i);
            options.add(new TvComponents.ChoiceSheet.Option(dayFormat.format(d), d.equals(selected), () -> {
                cursor = GuideTimeline.onDay(cursor, d, zone, earliest, latest);
                windowStart = halfHourOf(cursor);
                refreshDayBar();
                renderHeader();
                restoreFocus();
            }));
        }
        TvComponents.ChoiceSheet.show(activity, style, activity.getString(R.string.guide_choose_day), "", options);
    }

    void restoreFocus() {
        requestFocus();
        matrix.ensureVisible();
        matrix.invalidate();
    }

    boolean handleKey(KeyEvent event) {
        if (dayBar.containsFocus()) return false;
        int key = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_UP -> {
                    if (selectedChannelIndex == 0) {
                        dayBar.focusActive();
                        return true;
                    }
                    moveChannel(-1);
                    return true;
                }
                case KeyEvent.KEYCODE_DPAD_DOWN -> {
                    moveChannel(1);
                    return true;
                }
                case KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    moveTime(key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                    return true;
                }
                case KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    activate();
                    return true;
                }
            }
        }
        return false;
    }

    private void moveChannel(int direction) {
        if (channels.isEmpty()) return;
        selectedChannelIndex = (selectedChannelIndex + direction + channels.size()) % channels.size();
        renderHeader();
        matrix.ensureVisible();
        matrix.invalidate();
    }

    private void moveTime(int direction) {
        if (channels.isEmpty()) return;
        Slot slot = slotAt(selectedChannelIndex, cursor);
        if (direction > 0) {
            cursor = slot.program() == null ? Math.min(cursor + TICK, slot.end()) : slot.end();
        } else {
            cursor = slot.program() == null ? Math.max(cursor - TICK, slot.start() - 1) : slot.start() - 1;
        }
        cursor = Math.max(earliest, Math.min(cursor, latest - 1));
        while (cursor < windowStart) windowStart -= HALF_HOUR;
        while (cursor >= windowStart + VISIBLE_SPAN) windowStart += HALF_HOUR;

        refreshDayBar();
        renderHeader();
        matrix.ensureVisible();
        matrix.invalidate();
    }

    private void activate() {
        if (channels.isEmpty()) return;
        Channel channel = channels.get(selectedChannelIndex);
        Slot slot = slotAt(selectedChannelIndex, cursor);
        Program program = slot.program();
        long currentTime = System.currentTimeMillis();
        if (program != null && program.start() <= currentTime && program.end() > currentTime) {
            actions.select(channel);
        } else if (program != null) {
            actions.programDetails(channel, program);
        } else if (slot.start() > currentTime || channel.id() == playingId) {
            actions.importXmlTv();
        } else {
            List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
            options.add(new TvComponents.ChoiceSheet.Option(
                    activity.getString(R.string.guide_empty_slot_switch_channel), false, () -> actions.select(channel)));
            options.add(new TvComponents.ChoiceSheet.Option(
                    activity.getString(R.string.option_import_xmltv), false, actions::importXmlTv));
            TvComponents.ChoiceSheet.show(activity, style, channel.label(), "", options);
        }
    }

    private void renderHeader() {
        Channel channel = channels.get(selectedChannelIndex);
        Slot slot = slotAt(selectedChannelIndex, cursor);
        Program program = slot.program();

        now = System.currentTimeMillis();
        String numStr = channel.number().isEmpty() ? String.valueOf(channel.id()) : channel.number();
        heroNumBadge.setText(numStr);
        heroChannelName.setText(channel.name());
        reminderTag.setVisibility(GONE);

        if (program != null) {
            long minutes = Math.max(1, (program.end() - program.start()) / 60000L);
            heroTimeSpan.setText(timeFormat.format(new Date(program.start())) + " – "
                    + timeFormat.format(new Date(program.end())) + " · "
                    + activity.getString(R.string.guide_duration_minutes, minutes));
            heroTitle.setText(program.title());
            boolean isLive = now >= program.start() && now < program.end();
            heroLiveTag.setVisibility(isLive ? VISIBLE : GONE);
            if (program.start() > now) {
                reminderTag.setText(reminders.contains(channel, program)
                        ? R.string.reminder_set : R.string.reminder_hint);
                reminderTag.setVisibility(VISIBLE);
            }
            String desc = program.description();
            heroSynopsis.setText(TextUtils.isEmpty(desc) ? activity.getString(R.string.guide_no_description) : desc);
        } else {
            heroTimeSpan.setText(timeFormat.format(new Date(cursor)));
            heroTitle.setText(noProgramText);
            heroLiveTag.setVisibility(GONE);
            heroSynopsis.setText(R.string.guide_no_epg_slot);
        }
    }

    private int channelIndex(long id) {
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).id() == id) return i;
        }
        return -1;
    }

    private Slot slotAt(int channelIndex, long time) {
        return GuideTimeline.slotAt(schedules.apply(channels.get(channelIndex)), time, earliest, latest);
    }

    private long halfHourOf(long time) {
        ZonedDateTime dt = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault());
        int minute = dt.getMinute() >= 30 ? 30 : 0;
        return dt.withMinute(minute).withSecond(0).withNano(0).toInstant().toEpochMilli();
    }

    /**
     * tvOS 横向时间轴 × 纵向频道行自定义画布：
     * 渲染左侧圆角频道胶囊、右侧圆角节目卡片、焦点高亮与天蓝色当前时间发光线。
     */
    private final class MatrixView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint subText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint badgeText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float cellGap = style.dp(6);
        private int scrollY;

        MatrixView(Context context) {
            super(context);
            stroke.setStyle(Paint.Style.STROKE);
            text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            subText.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            badgeText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            badgeText.setTextSize(style.dp(10));
        }

        void resetScroll() {
            scrollY = 0;
        }

        void ensureVisible() {
            int bodyHeight = Math.max(1, getHeight() - rulerHeight);
            int step = rowHeight + rowGap;
            int top = selectedChannelIndex * step;
            int bottom = top + rowHeight;
            int total = Math.max(0, channels.size() * step - rowGap);
            int maxScroll = Math.max(0, total - bodyHeight);
            if (top < scrollY) scrollY = top;
            else if (bottom > scrollY + bodyHeight) scrollY = bottom - bodyHeight;
            scrollY = Math.max(0, Math.min(scrollY, maxScroll));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            ensureVisible();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (channels.isEmpty() || getWidth() <= channelColWidth) return;

            int timelineLeft = channelColWidth + style.dp(12);
            int timelineWidth = getWidth() - timelineLeft;
            if (timelineWidth <= 0) return;

            // 1. 顶部横向时间刻度栏（取消贯穿竖线，改为高亮当前时间所在刻度胶囊）
            subText.setColor(0x88ffffff);
            subText.setTextSize(style.dp(11.5f));
            canvas.drawText(activity.getString(R.string.guide_ruler_time), style.dp(8), rulerHeight - style.dp(12), subText);

            long windowEnd = windowStart + VISIBLE_SPAN;
            for (long tick = windowStart; tick < windowEnd; tick += HALF_HOUR) {
                float x = timelineLeft + (tick - windowStart) * (float) timelineWidth / VISIBLE_SPAN;
                boolean isCurrentSlot = now >= tick && now < tick + HALF_HOUR;
                String tickLabel = halfHourFormat.format(new Date(tick));
                if (isCurrentSlot) {
                    String activeLabel = "● " + tickLabel + " · " + clockFormat.format(new Date(now));
                    badgeText.setTextSize(style.dp(11.5f));
                    float pillW = badgeText.measureText(activeLabel) + style.dp(18);
                    float pillH = style.dp(24);
                    float pillTop = rulerHeight - pillH - style.dp(6);
                    rect.set(x, pillTop, x + pillW, pillTop + pillH);
                    fill.setColor(style.theme().withAlpha(style.accentColor(), 0x38));
                    canvas.drawRoundRect(rect, style.dp(99), style.dp(99), fill);
                    stroke.setStrokeWidth(style.dp(1));
                    stroke.setColor(style.accentColor());
                    canvas.drawRoundRect(rect, style.dp(99), style.dp(99), stroke);
                    badgeText.setColor(0xffffffff);
                    canvas.drawText(activeLabel, x + style.dp(9), pillTop + style.dp(16), badgeText);
                } else {
                    subText.setColor(0x99d0d8ea);
                    canvas.drawText(tickLabel, x + style.dp(4), rulerHeight - style.dp(12), subText);
                }
            }

            // 2. 裁剪滚动区域并绘制每一行频道 + 横向节目时间块
            canvas.save();
            canvas.clipRect(0, rulerHeight, getWidth(), getHeight());

            int step = rowHeight + rowGap;
            int firstRow = Math.max(0, scrollY / step);
            int lastRow = Math.min(channels.size() - 1, (scrollY + getHeight() - rulerHeight) / step + 1);
            boolean matrixFocused = !dayBar.containsFocus();

            for (int r = firstRow; r <= lastRow; r++) {
                float top = rulerHeight + r * step - scrollY;
                float bottom = top + rowHeight;
                Channel ch = channels.get(r);
                boolean isRowActive = (r == selectedChannelIndex) && matrixFocused;
                boolean isPlaying = (ch.id() == playingId);

                // 左侧频道胶囊（联动主题色与圆角大小）
                float cardRad = style.dp(Math.max(6, style.itemRadius()));
                TvTheme.Palette pal = style.theme().palette;
                rect.set(0, top, channelColWidth, bottom);
                fill.setColor(isRowActive ? pal.rowHighlight : pal.panelTop);
                canvas.drawRoundRect(rect, cardRad, cardRad, fill);
                stroke.setStrokeWidth(style.dp(1));
                stroke.setColor(isRowActive ? 0x88ffffff : 0x22ffffff);
                canvas.drawRoundRect(rect, cardRad, cardRad, stroke);

                String numStr = ch.number().isEmpty() ? String.valueOf(ch.id()) : ch.number();
                text.setColor(isRowActive ? TvStyle.TEXT : 0x99d0d8ea);
                text.setTextSize(style.dp(12));
                canvas.drawText(numStr, style.dp(12), top + style.dp(24), text);

                text.setColor(TvStyle.TEXT);
                text.setTextSize(style.dp(13.5f));
                CharSequence chName = TextUtils.ellipsize(ch.name(), text, channelColWidth - style.dp(50), TextUtils.TruncateAt.END);
                canvas.drawText(chName, 0, chName.length(), style.dp(44), top + style.dp(24), text);

                subText.setTextSize(style.dp(10.5f));
                subText.setColor(isPlaying ? TvStyle.LIVE_TEXT : 0x88c4cde0);
                String chMeta = isPlaying ? "● " + activity.getString(R.string.badge_playing)
                        : (ch.iptv() ? (ch.group().isEmpty() ? "IPTV" : ch.group()) : "DTMB");
                CharSequence metaClip = TextUtils.ellipsize(chMeta, subText, channelColWidth - style.dp(50), TextUtils.TruncateAt.END);
                canvas.drawText(metaClip, 0, metaClip.length(), style.dp(44), top + style.dp(43), subText);

                // 右侧横向节目卡片
                drawRowPrograms(canvas, ch, r, top, bottom, timelineLeft, timelineWidth, windowStart, windowEnd, isRowActive);
            }

            canvas.restore();
        }

        private void drawRowPrograms(Canvas canvas, Channel channel, int rowIndex,
                                     float top, float bottom, int timelineLeft, int timelineWidth,
                                     long winStart, long winEnd, boolean isRowActive) {
            List<Program> schedule = schedules.apply(channel);
            Slot focusedSlot = isRowActive ? slotAt(rowIndex, cursor) : null;
            List<Slot> slots = buildVisibleSlots(schedule, winStart, winEnd);

            // 先画未聚焦卡片，最后画聚焦卡片确保其高光外扩不被遮挡
            Slot deferredFocus = null;
            for (Slot s : slots) {
                boolean isFocused = focusedSlot != null && s.start() == focusedSlot.start() && s.end() == focusedSlot.end();
                if (isFocused) { deferredFocus = s; continue; }
                drawProgramCell(canvas, channel, s, top, bottom, timelineLeft, timelineWidth, winStart, false);
            }
            if (deferredFocus != null) {
                drawProgramCell(canvas, channel, deferredFocus, top, bottom, timelineLeft, timelineWidth, winStart, true);
            }
        }

        private List<Slot> buildVisibleSlots(List<Program> schedule, long winStart, long winEnd) {
            List<Slot> out = new ArrayList<>();
            long t = winStart;
            int guard = 0;
            while (t < winEnd && guard++ < 48) {
                Slot s = GuideTimeline.slotAt(schedule, t, earliest, latest);
                long next = Math.max(t + TICK, s.end());
                out.add(s);
                t = next;
            }
            return out;
        }

        private void drawProgramCell(Canvas canvas, Channel channel, Slot slot,
                                     float top, float bottom, int timelineLeft, int timelineWidth,
                                     long winStart, boolean focused) {
            long visStart = Math.max(slot.start(), winStart);
            long visEnd = Math.min(slot.end(), winStart + VISIBLE_SPAN);
            if (visEnd <= visStart) return;

            float left = timelineLeft + (visStart - winStart) * (float) timelineWidth / VISIBLE_SPAN;
            float right = timelineLeft + (visEnd - winStart) * (float) timelineWidth / VISIBLE_SPAN - cellGap;
            if (right - left < style.dp(12)) right = left + style.dp(12);

            Program p = slot.program();
            boolean isLive = p != null && now >= p.start() && now < p.end();
            boolean hasReminder = p != null && p.start() > now && reminders.contains(channel, p);

            float expand = focused ? style.dp(2) : 0;
            rect.set(left - expand, top - expand, right + expand, bottom + expand);

            float cardRad = style.dp(Math.max(6, style.itemRadius()));
            TvTheme.Palette pal = style.theme().palette;
            if (focused) {
                fill.setColor(0xffffffff);
                canvas.drawRoundRect(rect, cardRad, cardRad, fill);
                stroke.setStrokeWidth(style.dp(2));
                stroke.setColor(0x88ffffff);
                canvas.drawRoundRect(rect, cardRad, cardRad, stroke);
            } else if (isLive) {
                fill.setColor(0xff122d2b);
                canvas.drawRoundRect(rect, cardRad, cardRad, fill);
                stroke.setStrokeWidth(style.dp(1.2f));
                stroke.setColor(0x8834d399);
                canvas.drawRoundRect(rect, cardRad, cardRad, stroke);
            } else {
                fill.setColor(p == null ? pal.bgMid : pal.panelTop);
                canvas.drawRoundRect(rect, cardRad, cardRad, fill);
                stroke.setStrokeWidth(style.dp(1));
                stroke.setColor(p == null ? 0x14ffffff : 0x26ffffff);
                canvas.drawRoundRect(rect, cardRad, cardRad, stroke);
            }

            float availW = rect.width() - style.dp(20);
            if (availW < style.dp(16)) return;

            String titleStr = p == null ? noProgramText : p.title();
            text.setTextSize(style.dp(13));
            text.setColor(focused ? TvStyle.FOCUS_TEXT : (p == null ? 0x66ffffff : TvStyle.TEXT));
            CharSequence titleClip = TextUtils.ellipsize(titleStr, text, availW - (hasReminder ? style.dp(14) : 0), TextUtils.TruncateAt.END);
            canvas.drawText(titleClip, 0, titleClip.length(), rect.left + style.dp(10), rect.top + style.dp(23), text);

            if (hasReminder) {
                fill.setColor(TvStyle.GOLD_GUIDE);
                canvas.drawCircle(rect.right - style.dp(12), rect.top + style.dp(16), style.dp(4), fill);
            }

            String spanStr = timeFormat.format(new Date(slot.start())) + " – " + timeFormat.format(new Date(slot.end()));
            subText.setTextSize(style.dp(10.5f));
            subText.setColor(focused ? 0xff475569 : 0x80ffffff);
            CharSequence spanClip = TextUtils.ellipsize(spanStr, subText, availW - (isLive ? style.dp(34) : 0), TextUtils.TruncateAt.END);
            canvas.drawText(spanClip, 0, spanClip.length(), rect.left + style.dp(10), rect.bottom - style.dp(11), subText);

            if (isLive && availW > style.dp(60)) {
                badgeText.setColor(focused ? TvStyle.LIVE_TEXT_ON_LIGHT : TvStyle.LIVE_TEXT);
                float lw = badgeText.measureText("LIVE");
                canvas.drawText("LIVE", rect.right - style.dp(10) - lw, rect.bottom - style.dp(11), badgeText);
            }
        }
    }
}

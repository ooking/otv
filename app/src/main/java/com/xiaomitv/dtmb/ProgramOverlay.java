package com.xiaomitv.dtmb;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.xiaomitv.dtmb.TvListings.Channel;
import com.xiaomitv.dtmb.TvListings.Program;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * tvOS 风格播放器顶部信息 HUD：
 * 采用无边界顶部柔和暗角渐变，悬浮展示大号台号、节目进度、LIVE 呼吸点与规格胶囊。
 */
final class ProgramOverlay extends LinearLayout {
    private final Activity activity;
    private final Handler handler;
    private final TvStyle style;
    private final DateFormat time;
    private final SimpleDateFormat clockFormat;
    private final ProgramReminders reminders;
    private final TextView channelBadge;
    private final TextView title;
    private final TextView liveBadge;
    private final TextView metadata;
    private final ProgressBar progress;
    private final TextView nextView;
    private final TextView badges;
    private final TextView clockChip;
    private final TextView synopsis;
    private final TextView footer;
    private final Runnable dismiss = this::close;
    private Channel channel;
    private Program program;
    private boolean temporary;
    private boolean switching;

    ProgramOverlay(Activity activity, Handler handler, TvStyle style, ProgramReminders reminders) {
        super(activity);
        this.activity = activity;
        this.handler = handler;
        this.style = style;
        this.reminders = reminders;
        time = android.text.format.DateFormat.getTimeFormat(activity);
        clockFormat = new SimpleDateFormat("HH:mm", AppLanguage.activeLocale(activity));

        setOrientation(HORIZONTAL);
        setGravity(Gravity.TOP);
        setPadding(style.insetX(), style.insetY(), style.insetX(), style.dp(34));
        setBackground(style.topScrim());
        setVisibility(GONE);

        // 1. 左侧：tvOS 白底圆角大台号徽章
        channelBadge = TvComponents.channelNumberBadge(activity, style, true);
        LayoutParams badgeParams = new LayoutParams(-2, -2);
        badgeParams.rightMargin = style.dp(16);
        badgeParams.topMargin = style.dp(2);
        addView(channelBadge, badgeParams);

        // 2. 中间：节目大标题 + LIVE 徽章 + 时间进度行 + 简介
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(VERTICAL);
        addView(body, new LayoutParams(0, -2, 1f));

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(titleRow);

        title = style.text(24, TvStyle.TEXT, true);
        style.trim(title, 1);
        titleRow.addView(title, new LayoutParams(-2, -2));

        liveBadge = TvComponents.liveBadge(activity, style, "LIVE", false);
        LayoutParams liveLp = new LayoutParams(-2, -2);
        liveLp.leftMargin = style.dp(10);
        titleRow.addView(liveBadge, liveLp);

        LinearLayout meta = new LinearLayout(activity);
        meta.setOrientation(HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        meta.setPadding(0, style.dp(6), 0, 0);
        body.addView(meta);

        metadata = style.text(14, 0xe0ffffff, true);
        style.trim(metadata, 1);
        meta.addView(metadata, new LayoutParams(-2, -2));

        progress = TvComponents.progressBar(activity, style, 4, false);
        LayoutParams progressParams = new LayoutParams(style.dp(108), style.dp(4));
        progressParams.leftMargin = style.dp(14);
        meta.addView(progress, progressParams);

        nextView = style.text(13, TvStyle.MUTED, false);
        style.trim(nextView, 1);
        LayoutParams nextLp = new LayoutParams(-2, -2);
        nextLp.leftMargin = style.dp(14);
        meta.addView(nextView, nextLp);

        synopsis = style.text(13, 0xb8dde3f2, false);
        synopsis.setPadding(0, style.dp(6), 0, 0);
        style.trim(synopsis, 2);
        body.addView(synopsis);

        footer = style.text(12, TvStyle.MUTED, false);
        footer.setPadding(0, style.dp(4), 0, 0);
        style.trim(footer, 1);
        body.addView(footer);

        // 3. 右侧：tvOS 毛玻璃规格胶囊 + 实时时钟胶囊
        LinearLayout rightChips = new LinearLayout(activity);
        rightChips.setOrientation(HORIZONTAL);
        rightChips.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        LayoutParams rightLp = new LayoutParams(-2, -2);
        rightLp.leftMargin = style.dp(16);
        rightLp.topMargin = style.dp(4);
        addView(rightChips, rightLp);

        badges = TvComponents.glassChip(activity, style, "");
        rightChips.addView(badges);

        // 无边框柔和时钟，避免与按钮混淆
        clockChip = style.text(15, 0xa8d4dcee, true);
        clockChip.setFontFeatureSettings("tnum");
        clockChip.setSingleLine(true);
        LayoutParams clockLp = new LayoutParams(-2, -2);
        clockLp.leftMargin = style.dp(12);
        rightChips.addView(clockChip, clockLp);
    }

    void applyTheme() {
        badges.setBackground(style.chipSurface());
        progress.setProgressTintList(ColorStateList.valueOf(style.accentColor()));
    }

    void show(Channel channel, Program program, Program next, String labels,
              boolean temporary, boolean switching) {
        this.temporary = temporary;
        this.switching = switching;
        boolean wasHidden = getVisibility() != VISIBLE;
        update(channel, program, next, labels);
        setVisibility(VISIBLE);
        if (wasHidden && ValueAnimator.areAnimatorsEnabled()) {
            animate().cancel();
            setAlpha(0f);
            setTranslationY(-style.dp(12));
            animate().alpha(1f).translationY(0f).setDuration(200).start();
        } else {
            setAlpha(1f);
            setTranslationY(0f);
        }
        renewTimeout();
    }

    void update(Channel channel, Program program, Program next, String labels) {
        this.channel = channel;
        this.program = program;

        String numberStr = channel.number().isEmpty()
                ? String.valueOf(channel.id())
                : channel.number();
        channelBadge.setText(numberStr);

        title.setText(program == null ? channel.name() : program.title());
        liveBadge.setVisibility(switching ? GONE : VISIBLE);
        metadata.setText(program == null ? channel.name()
                : channel.name() + "  ·  " + time.format(new Date(program.start()))
                + " – " + time.format(new Date(program.end())));

        progress.setVisibility(program == null ? GONE : VISIBLE);
        if (program != null && program.end() > program.start()) {
            long elapsed = System.currentTimeMillis() - program.start();
            progress.setProgress((int) Math.max(0, Math.min(1000,
                    elapsed * 1000.0 / (program.end() - program.start()))));
        }

        String nextLabel = next == null ? "" : activity.getString(R.string.overlay_next_program, next.title());
        nextView.setText(nextLabel);
        nextView.setVisibility(nextLabel.isEmpty() ? GONE : VISIBLE);

        badges.setText(labels);
        badges.setVisibility(labels.isEmpty() ? GONE : VISIBLE);
        clockChip.setText(clockFormat.format(new Date()));

        String description = program == null ? "" : program.description();
        synopsis.setText(description);
        synopsis.setVisibility(description.isEmpty() ? GONE : VISIBLE);

        String action = switching
                ? activity.getString(channel.iptv() ? R.string.overlay_loading_iptv : R.string.overlay_tuning)
                : description.isEmpty() ? "" : activity.getString(R.string.overlay_more_info);
        footer.setText(action);
        footer.setVisibility(action.isEmpty() ? GONE : VISIBLE);
    }

    void openDetails() {
        if (!switching && channel != null && program != null && !program.description().isEmpty()) {
            handler.removeCallbacks(dismiss);
            showDetails(channel, program);
        }
    }

    void showDetails(Channel channel, Program program) {
        DateFormat date = android.text.format.DateFormat.getMediumDateFormat(activity);
        Date start = new Date(program.start());
        Date end = new Date(program.end());
        String startDay = date.format(start);
        String endDay = date.format(end);
        String when = startDay + "  " + time.format(start) + " – "
                + (startDay.equals(endDay) ? time.format(end) : endDay + "  " + time.format(end));

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(VERTICAL);
        card.setPadding(style.dp(26), style.dp(24), style.dp(26), style.dp(22));

        TextView heading = style.text(21, TvStyle.TEXT, true);
        heading.setText(program.title());
        card.addView(heading);

        TextView metaText = style.text(13, style.accentColor(), true);
        metaText.setFontFeatureSettings("tnum");
        metaText.setText(channel.label() + "  ·  " + when);
        metaText.setPadding(0, style.dp(6), 0, style.dp(14));
        card.addView(metaText);

        View sep = new View(activity);
        sep.setBackgroundColor(0x20ffffff);
        card.addView(sep, new LayoutParams(-1, style.dp(1)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        TextView content = style.text(15, 0xdce4ecf7, false);
        content.setLineSpacing(style.dp(5), 1f);
        content.setPadding(0, style.dp(14), 0, style.dp(18));
        content.setText(program.description().isEmpty()
                ? activity.getString(R.string.guide_no_description)
                : program.description());
        scroll.addView(content);
        card.addView(scroll, new LayoutParams(-1, -2));

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(HORIZONTAL);
        actions.setGravity(Gravity.END);

        final Dialog[] holder = new Dialog[1];
        Button primaryFocus = null;
        if (program.start() > System.currentTimeMillis()) {
            boolean enabled = reminders.contains(channel, program);
            Button remindBtn = style.capsuleButton(
                    activity.getString(enabled ? R.string.reminder_cancel : R.string.reminder_add),
                    R.drawable.ic_reminder, () -> {
                        reminders.set(channel, program, !enabled);
                        if (holder[0] != null) holder[0].dismiss();
                    });
            LayoutParams rLp = new LayoutParams(-2, -2);
            rLp.rightMargin = style.dp(10);
            actions.addView(remindBtn, rLp);
            primaryFocus = remindBtn;
        }
        Button closeBtn = style.capsuleButton(activity.getString(R.string.action_close), () -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        actions.addView(closeBtn);
        card.addView(actions, new LayoutParams(-1, -2));

        Dialog dialog = TvComponents.ModalCard.show(activity, style, card, 560);
        holder[0] = dialog;
        dialog.setOnDismissListener(d -> renewTimeout());
        Button focusTarget = primaryFocus != null ? primaryFocus : closeBtn;
        card.post(focusTarget::requestFocus);
    }

    void close() {
        handler.removeCallbacks(dismiss);
        animate().cancel();
        setVisibility(GONE);
    }

    private void renewTimeout() {
        handler.removeCallbacks(dismiss);
        if (temporary && !switching) handler.postDelayed(dismiss, 5500);
    }
}

package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;

import com.xiaomitv.dtmb.TvComponents.ChoiceSheet;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** YouTube 画质、音轨与双字幕选择面板（含字幕大小与上下位置实时调节）。 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class TubeTracks {
    private TubeTracks() {}

    static Dialog show(Activity activity, ExoPlayer exo, int type, int title,
                       Supplier<ExoPlayer> active, Runnable onBack) {
        List<ChoiceSheet.Option> choices = new ArrayList<>();
        boolean subtitle = type == C.TRACK_TYPE_TEXT;
        var current = exo.getTrackSelectionParameters();
        boolean automatic = subtitle ? current.disabledTrackTypes.contains(type)
                : current.overrides.values().stream().noneMatch(o -> o.getType() == type);
        String defaultLabel = activity.getString(subtitle ? R.string.subtitle_off : R.string.ip_auto);
        choices.add(new ChoiceSheet.Option(defaultLabel, automatic, () -> {
            if (exo == active.get()) {
                exo.setTrackSelectionParameters(exo.getTrackSelectionParameters()
                        .buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, subtitle).build());
                Toast.makeText(activity, activity.getString(R.string.yt_switched, defaultLabel), Toast.LENGTH_SHORT).show();
            }
        }));
        for (Tracks.Group group : exo.getCurrentTracks().getGroups()) {
            if (group.getType() != type) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                Format f = group.getTrackFormat(i);
                String label = f.label != null ? f.label : f.language != null ? f.language : "#" + choices.size();
                if (type == C.TRACK_TYPE_VIDEO && f.height > 0)
                    label = f.height + "p" + (f.frameRate > 35 ? " · " + Math.round(f.frameRate) + " fps" : "");
                String info = f.codecs == null ? "" : f.codecs;
                if (f.bitrate > 0) info += String.format(Locale.ROOT, "  %d kbps", f.bitrate / 1000);
                TrackSelectionOverride override = new TrackSelectionOverride(group.getMediaTrackGroup(), i);
                String chosen = label;
                choices.add(new ChoiceSheet.Option(label, info, group.isTrackSelected(i), () -> {
                    if (exo != active.get()) return;
                    exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
                            .setTrackTypeDisabled(type, false).setOverrideForType(override).build());
                    Toast.makeText(activity, activity.getString(R.string.yt_switched, chosen), Toast.LENGTH_SHORT).show();
                }));
            }
        }
        if (choices.size() == 1) {
            Toast.makeText(activity, R.string.ip_no_data, Toast.LENGTH_SHORT).show();
            if (onBack != null) onBack.run();
            return null;
        }
        Dialog dialog = ChoiceSheet.show(activity, new TvStyle(activity), activity.getString(title), "", choices);
        if (onBack != null) dialog.setOnCancelListener(d -> onBack.run());
        return dialog;
    }

    /** 显示双字幕二级菜单：主字幕、次字幕、字幕大小、字幕位置、关闭全部字幕。 */
    static Dialog showSubtitles(Activity activity, TubePlayer tubePlayer,
                                Consumer<Dialog> onDialogChanged, Runnable onBack) {
        return showSubtitles(activity, tubePlayer, onDialogChanged, onBack, 0);
    }

    private static Dialog showSubtitles(Activity activity, TubePlayer tubePlayer,
                                        Consumer<Dialog> onDialogChanged, Runnable onBack,
                                        int focusIndex) {
        ExoPlayer exo = tubePlayer.activePlayer();
        if (exo == null) return null;

        boolean hasPrimaryTracks = hasTextTracks(exo);
        boolean hasSecondaryTracks = !tubePlayer.captionTracks().isEmpty();
        if (!hasPrimaryTracks && !hasSecondaryTracks) {
            Toast.makeText(activity, R.string.ip_no_data, Toast.LENGTH_SHORT).show();
            if (onBack != null) onBack.run();
            return null;
        }

        String offText = activity.getString(R.string.subtitle_off);
        String primaryLabel = tubePlayer.primarySubtitleLabel();
        String secondaryLabel = tubePlayer.secondarySubtitleLabel();
        boolean allOff = primaryLabel.isEmpty() && secondaryLabel.isEmpty();

        List<ChoiceSheet.Option> choices = new ArrayList<>();
        choices.add(new ChoiceSheet.Option(
                activity.getString(R.string.yt_sub_primary),
                primaryLabel.isEmpty() ? offText : primaryLabel,
                !primaryLabel.isEmpty(),
                () -> {
                    Dialog next = showPrimarySubtitles(activity, tubePlayer, onDialogChanged,
                            () -> openSubtitles(activity, tubePlayer, onDialogChanged, onBack, 0));
                    if (onDialogChanged != null) onDialogChanged.accept(next);
                }));

        choices.add(new ChoiceSheet.Option(
                activity.getString(R.string.yt_sub_secondary),
                secondaryLabel.isEmpty() ? offText : secondaryLabel,
                !secondaryLabel.isEmpty(),
                () -> {
                    Dialog next = showSecondarySubtitles(activity, tubePlayer, onDialogChanged,
                            () -> openSubtitles(activity, tubePlayer, onDialogChanged, onBack, 1));
                    if (onDialogChanged != null) onDialogChanged.accept(next);
                }));

        choices.add(new ChoiceSheet.Option(
                activity.getString(R.string.yt_sub_size),
                activity.getString(R.string.yt_sub_size_value, tubePlayer.subtitleScalePercent()),
                false,
                () -> {
                    Dialog next = showSubtitleAdjuster(activity, tubePlayer, false,
                            () -> openSubtitles(activity, tubePlayer, onDialogChanged, onBack, 2));
                    if (onDialogChanged != null) onDialogChanged.accept(next);
                }));

        choices.add(new ChoiceSheet.Option(
                activity.getString(R.string.yt_sub_position),
                activity.getString(R.string.yt_sub_position_value, tubePlayer.subtitleBottomPercent()),
                false,
                () -> {
                    Dialog next = showSubtitleAdjuster(activity, tubePlayer, true,
                            () -> openSubtitles(activity, tubePlayer, onDialogChanged, onBack, 3));
                    if (onDialogChanged != null) onDialogChanged.accept(next);
                }));

        choices.add(new ChoiceSheet.Option(
                activity.getString(R.string.yt_sub_off_all),
                "",
                allOff,
                () -> {
                    if (tubePlayer.activePlayer() != exo) return;
                    tubePlayer.disableAllSubtitles();
                    Toast.makeText(activity,
                            activity.getString(R.string.yt_switched, offText),
                            Toast.LENGTH_SHORT).show();
                }));

        Dialog dialog = ChoiceSheet.show(
                activity,
                new TvStyle(activity),
                activity.getString(R.string.yt_cc),
                tubePlayer.subtitleSummary(),
                choices,
                focusIndex
        );
        if (onBack != null) dialog.setOnCancelListener(d -> onBack.run());
        return dialog;
    }

    private static void openSubtitles(Activity activity, TubePlayer tubePlayer,
                                      Consumer<Dialog> onDialogChanged, Runnable onBack,
                                      int focusIndex) {
        Dialog next = showSubtitles(activity, tubePlayer, onDialogChanged, onBack, focusIndex);
        if (onDialogChanged != null) onDialogChanged.accept(next);
    }

    /**
     * 顶部轻量实时调节浮层（不遮挡底部字幕、不压暗视频画面）。
     * positionMode = true 时严格仅支持上下方向键调整垂直位置；false 时调整字幕大小。
     */
    private static Dialog showSubtitleAdjuster(Activity activity, TubePlayer tubePlayer,
                                               boolean positionMode, Runnable onBack) {
        ExoPlayer exo = tubePlayer.activePlayer();
        if (exo == null) return null;

        TvStyle style = new TvStyle(activity);
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(style.glassSurface());
        card.setPadding(style.dp(24), style.dp(14), style.dp(24), style.dp(14));
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = style.text(16, TvStyle.TEXT, true);
        title.setText(positionMode ? R.string.yt_sub_position : R.string.yt_sub_size);
        header.addView(title);

        TextView valueView = style.text(16, style.accentColor(), true);
        valueView.setFontFeatureSettings("tnum");
        valueView.setPadding(style.dp(14), 0, 0, 0);
        header.addView(valueView);
        card.addView(header);

        TextView hint = style.text(12, TvStyle.MUTED, false);
        hint.setText(positionMode ? R.string.yt_sub_position_hint : R.string.yt_sub_size_hint);
        hint.setPadding(0, style.dp(6), 0, 0);
        card.addView(hint);

        Runnable refreshValue = () -> valueView.setText(positionMode
                ? activity.getString(R.string.yt_sub_position_value, tubePlayer.subtitleBottomPercent())
                : activity.getString(R.string.yt_sub_size_value, tubePlayer.subtitleScalePercent()));
        refreshValue.run();

        final boolean[] returned = {false};
        Runnable finish = () -> {
            if (returned[0]) return;
            returned[0] = true;
            tubePlayer.setSubtitlePreview(false);
            if (dialog.isShowing()) dialog.dismiss();
            if (onBack != null && tubePlayer.activePlayer() == exo) onBack.run();
        };

        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (tubePlayer.activePlayer() != exo) {
                finish.run();
                return true;
            }
            if (positionMode) {
                // 字幕位置严格仅允许上下移动，忽略左右方向键
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    tubePlayer.setSubtitleBottomPercent(
                            tubePlayer.subtitleBottomPercent() + TubeSubtitles.BOTTOM_STEP_PERCENT);
                    refreshValue.run();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    tubePlayer.setSubtitleBottomPercent(
                            tubePlayer.subtitleBottomPercent() - TubeSubtitles.BOTTOM_STEP_PERCENT);
                    refreshValue.run();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    return true;
                }
            } else {
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    tubePlayer.setSubtitleScalePercent(
                            tubePlayer.subtitleScalePercent() + TubeSubtitles.SCALE_STEP_PERCENT);
                    refreshValue.run();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    tubePlayer.setSubtitleScalePercent(
                            tubePlayer.subtitleScalePercent() - TubeSubtitles.SCALE_STEP_PERCENT);
                    refreshValue.run();
                    return true;
                }
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_BACK) {
                finish.run();
                return true;
            }
            return false;
        });

        dialog.setOnDismissListener(d -> tubePlayer.setSubtitlePreview(false));
        dialog.setOnCancelListener(d -> finish.run());

        dialog.setContentView(card);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setDimAmount(0f);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.width = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = style.dp(24);
            window.setAttributes(lp);
        }

        tubePlayer.setSubtitlePreview(true);
        dialog.show();
        card.post(card::requestFocus);
        return dialog;
    }

    /** 显示主字幕轨道选择列表。 */
    private static Dialog showPrimarySubtitles(Activity activity, TubePlayer tubePlayer,
                                               Consumer<Dialog> onDialogChanged, Runnable onBack) {
        ExoPlayer exo = tubePlayer.activePlayer();
        if (exo == null) return null;

        List<ChoiceSheet.Option> choices = new ArrayList<>();
        boolean disabled = exo.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
        String offLabel = activity.getString(R.string.subtitle_off);
        String secondaryId = tubePlayer.secondaryTrackId();

        choices.add(new ChoiceSheet.Option(offLabel, disabled, () -> {
            if (tubePlayer.activePlayer() != exo) return;
            tubePlayer.disablePrimarySubtitle();
            Toast.makeText(activity, activity.getString(R.string.yt_switched, offLabel), Toast.LENGTH_SHORT).show();
        }));

        for (Tracks.Group group : exo.getCurrentTracks().getGroups()) {
            if (group.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                Format f = group.getTrackFormat(i);
                String label = f.label != null && !f.label.isEmpty() ? f.label
                        : f.language != null && !f.language.isEmpty() ? f.language : "#" + choices.size();
                boolean isSecondary = !secondaryId.isEmpty() && secondaryId.equals(f.id);
                String hint = isSecondary ? activity.getString(R.string.yt_sub_used_as_secondary) : "";
                boolean selected = !disabled && group.isTrackSelected(i);
                int trackIndex = i;
                String chosen = label;
                choices.add(new ChoiceSheet.Option(label, hint, selected, () -> {
                    if (tubePlayer.activePlayer() != exo) return;
                    tubePlayer.selectPrimarySubtitle(group, trackIndex);
                    Toast.makeText(activity,
                            activity.getString(R.string.yt_switched, chosen),
                            Toast.LENGTH_SHORT).show();
                }));
            }
        }

        if (choices.size() == 1) {
            Toast.makeText(activity, R.string.ip_no_data, Toast.LENGTH_SHORT).show();
            if (onBack != null) onBack.run();
            return null;
        }
        Dialog dialog = ChoiceSheet.show(
                activity,
                new TvStyle(activity),
                activity.getString(R.string.yt_sub_primary),
                "",
                choices
        );
        if (onBack != null) dialog.setOnCancelListener(d -> onBack.run());
        return dialog;
    }

    /** 显示次字幕轨道选择列表（来自点播 WebVTT 轨道清单）。 */
    private static Dialog showSecondarySubtitles(Activity activity, TubePlayer tubePlayer,
                                                 Consumer<Dialog> onDialogChanged, Runnable onBack) {
        ExoPlayer exo = tubePlayer.activePlayer();
        if (exo == null) return null;

        List<TubeDualSubtitles.Track> tracks = tubePlayer.captionTracks();
        if (tracks.isEmpty()) {
            Toast.makeText(activity, R.string.yt_sub_secondary_unavailable, Toast.LENGTH_SHORT).show();
            if (onBack != null) onBack.run();
            return null;
        }

        List<ChoiceSheet.Option> choices = new ArrayList<>();
        String offLabel = activity.getString(R.string.subtitle_off);
        String currentSecondaryId = tubePlayer.secondaryTrackId();
        String currentPrimaryId = tubePlayer.primaryTrackId();

        choices.add(new ChoiceSheet.Option(offLabel, currentSecondaryId.isEmpty(), () -> {
            if (tubePlayer.activePlayer() != exo) return;
            tubePlayer.disableSecondarySubtitle();
            Toast.makeText(activity, activity.getString(R.string.yt_switched, offLabel), Toast.LENGTH_SHORT).show();
        }));

        for (TubeDualSubtitles.Track track : tracks) {
            String label = !track.label().isEmpty() ? track.label()
                    : !track.language().isEmpty() ? track.language() : "#" + choices.size();
            boolean isPrimary = !currentPrimaryId.isEmpty() && currentPrimaryId.equals(track.id());
            String hint = isPrimary ? activity.getString(R.string.yt_sub_used_as_primary) : "";
            boolean selected = track.id().equals(currentSecondaryId);
            String chosen = label;
            choices.add(new ChoiceSheet.Option(label, hint, selected, () -> {
                if (tubePlayer.activePlayer() != exo) return;
                tubePlayer.selectSecondarySubtitle(track);
                Toast.makeText(activity,
                        activity.getString(R.string.yt_switched, chosen),
                        Toast.LENGTH_SHORT).show();
            }));
        }

        Dialog dialog = ChoiceSheet.show(
                activity,
                new TvStyle(activity),
                activity.getString(R.string.yt_sub_secondary),
                "",
                choices
        );
        if (onBack != null) dialog.setOnCancelListener(d -> onBack.run());
        return dialog;
    }

    private static boolean hasTextTracks(ExoPlayer exo) {
        for (Tracks.Group group : exo.getCurrentTracks().getGroups()) {
            if (group.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int i = 0; i < group.length; i++) {
                if (group.isTrackSupported(i)) return true;
            }
        }
        return false;
    }
}

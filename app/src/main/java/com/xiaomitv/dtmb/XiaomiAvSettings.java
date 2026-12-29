package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.provider.Settings;
import android.util.Log;

/**
 * 音画快捷设置入口：小米电视优先呼出原厂悬浮快捷面板，其他品牌电视自动兜底至标准系统显示/声音设置。
 */
final class XiaomiAvSettings {
    private static final String TAG = "XiaomiAvSettings";
    private static final String PACKAGE = "com.xiaomi.mitv.settings";
    private static final ComponentName SERVICE = new ComponentName(PACKAGE, PACKAGE + ".TvSettingService");
    private final Activity activity;
    private final Runnable onOpened;

    XiaomiAvSettings(Activity activity, Runnable onOpened) {
        this.activity = activity;
        this.onOpened = onOpened;
    }

    boolean hasPictureSettings() {
        return hasXiaomiService() || canResolveActivity(Settings.ACTION_DISPLAY_SETTINGS);
    }

    boolean hasSoundSettings() {
        return hasXiaomiService() || canResolveActivity(Settings.ACTION_SOUND_SETTINGS);
    }

    private boolean hasXiaomiService() {
        ResolveInfo resolved = activity.getPackageManager().resolveService(
                new Intent().setComponent(SERVICE), 0);
        if (resolved == null || resolved.serviceInfo == null) return false;
        ServiceInfo info = resolved.serviceInfo;
        return info.exported && (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && (info.permission == null || activity.checkSelfPermission(info.permission)
                == PackageManager.PERMISSION_GRANTED);
    }

    private boolean canResolveActivity(String action) {
        try {
            return new Intent(action).resolveActivity(activity.getPackageManager()) != null;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    void openPicture() {
        String title = activity.getString(R.string.option_picture_settings);
        if (hasXiaomiService()) {
            openXiaomi(title, "DISPLAY_PARAMETER");
        } else {
            openSystemSettings(title, Settings.ACTION_DISPLAY_SETTINGS);
        }
    }

    void openSound() {
        String soundTitle = activity.getString(R.string.option_sound_settings);
        if (!hasXiaomiService()) {
            openSystemSettings(soundTitle, Settings.ACTION_SOUND_SETTINGS);
            return;
        }
        // Use the same model capability as the stock DTMB player when exposed by the firmware.
        try {
            Class<?> config = Class.forName("mitv.common.ConfigurationManager");
            Object manager = config.getMethod("getInstance").invoke(null);
            String capability = (String) config.getMethod("queryTvConfigByKey", String.class)
                    .invoke(manager, "dolby_effect_supported");
            if ("YES".equalsIgnoreCase(capability) || "NO".equalsIgnoreCase(capability)) {
                openXiaomi(soundTitle, "YES".equalsIgnoreCase(capability) ? "DOLBY_POPUP" : "SOUND_EFFECT_POPUP");
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.d(TAG, "Dolby capability unavailable", exception);
        }
        new AlertDialog.Builder(activity).setTitle(soundTitle)
                .setItems(new String[]{
                        activity.getString(R.string.xiaomi_av_standard),
                        activity.getString(R.string.xiaomi_av_dolby)
                }, (dialog, index) ->
                        openXiaomi(soundTitle, index == 0 ? "SOUND_EFFECT_POPUP" : "DOLBY_POPUP"))
                .setNegativeButton(R.string.action_cancel, null).show();
    }

    private void openXiaomi(String title, String action) {
        Intent intent = new Intent(PACKAGE + "." + action).setComponent(SERVICE)
                .putExtra("from", "tvPlayer");
        try {
            if (activity.startService(intent) != null) {
                onOpened.run();
                return;
            }
        } catch (SecurityException | IllegalStateException exception) {
            Log.w(TAG, "Cannot start " + action, exception);
        }
        showUnavailable(title);
    }

    private void openSystemSettings(String title, String action) {
        try {
            activity.startActivity(new Intent(action));
            onOpened.run();
        } catch (ActivityNotFoundException | SecurityException exception) {
            Log.w(TAG, "Cannot open system settings " + action, exception);
            showUnavailable(title);
        }
    }

    private void showUnavailable(String title) {
        new AlertDialog.Builder(activity).setTitle(title)
                .setMessage(activity.getString(R.string.xiaomi_av_unavailable, title))
                .setPositiveButton(R.string.action_close, null).show();
    }
}

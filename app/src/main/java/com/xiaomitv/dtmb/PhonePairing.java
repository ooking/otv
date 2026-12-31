package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 仅前台运行的局域网手机管理服务与 tvOS 双栏扫码配对卡片。
 */
final class PhonePairing {
    private static final int PORT = 8787;
    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PhoneSettings settings;
    private final Runnable changed;
    private final PhoneAccess access;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private volatile PhoneServer server;
    private volatile boolean closed;
    private InetAddress bound;
    private Dialog dialog;
    private final Runnable expire = this::dismiss;

    PhonePairing(Activity activity, PhoneSettings settings, Runnable changed) {
        this.activity = activity;
        this.settings = settings;
        this.changed = changed;
        access = new PhoneAccess(activity.getSharedPreferences("phone_access", Activity.MODE_PRIVATE),
                () -> main.post(this::pairingChanged));
    }

    boolean connected() { return access.paired(); }

    /** 返回当前可用的局域网访问地址，未监听时返回 null。 */
    String address() {
        InetAddress ip = bound;
        return server != null && ip != null ? "http://" + ip.getHostAddress() + ":" + PORT : null;
    }

    void start() {
        worker.scheduleWithFixedDelay(this::refreshListener, 0, 10, TimeUnit.SECONDS);
    }

    private void refreshListener() {
        InetAddress ip = null;
        try { ip = localAddress(); } catch (Exception ignored) {}
        if (closed || (server != null && !server.isClosed() && ip != null && ip.equals(bound))) return;
        if (server != null) {
            server.close();
            server = null;
            main.post(this::dismiss);
        }
        if (ip == null) return;
        try {
            ServerSocket socket = new ServerSocket();
            try {
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(ip, PORT), 6);
            } catch (IOException failure) {
                socket.close();
                throw failure;
            }
            bound = ip;
            PhoneServer listener = new PhoneServer(socket, activity.getResources(), settings, origin(), access);
            server = listener;
            if (closed) { listener.close(); return; }
            new Thread(() -> {
                try { listener.listen(); }
                catch (IOException ignored) { /* 已关闭或网络中断 */ }
                finally { listener.close(); }
            }, "otv-phone").start();
        } catch (IOException ignored) { /* 下次周期重试 */ }
    }

    private String origin() { return "http://" + bound.getHostAddress() + ":" + PORT; }

    /** 展示 tvOS 风格双栏扫码配对卡片（左：纯白圆角二维码托盘，右：大号网址、配对码与指引） */
    void show(String tab) { show(tab, null); }

    void show(String tab, Runnable onBack) {
        dismiss();
        TvStyle style = new TvStyle(activity);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(style.dp(28), style.dp(26), style.dp(28), style.dp(26));

        // 左侧：纯白圆角二维码托盘
        LinearLayout leftCol = new LinearLayout(activity);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout qrTray = new LinearLayout(activity);
        qrTray.setGravity(Gravity.CENTER);
        qrTray.setBackground(style.surface(0xffffffff, 18, Color.TRANSPARENT));
        qrTray.setPadding(style.dp(12), style.dp(12), style.dp(12), style.dp(12));
        ImageView qrImage = new ImageView(activity);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int qrSize = style.dp(196);
        qrTray.addView(qrImage, new LinearLayout.LayoutParams(qrSize, qrSize));
        leftCol.addView(qrTray);

        TextView qrCaption = style.text(12, TvStyle.MUTED, false);
        qrCaption.setText(R.string.phone_qr_caption);
        qrCaption.setPadding(0, style.dp(10), 0, 0);
        leftCol.addView(qrCaption);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(-2, -2);
        leftLp.rightMargin = style.dp(28);
        root.addView(leftCol, leftLp);

        // 右侧：标题、目标页标签、网址卡片、超大配对码、使用说明与关闭按钮
        LinearLayout rightCol = new LinearLayout(activity);
        rightCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout headRow = new LinearLayout(activity);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = style.text(22, TvStyle.TEXT, true);
        heading.setText(R.string.phone_settings);
        headRow.addView(heading);

        String targetLabel = tabLabel(tab);
        if (!targetLabel.isEmpty()) {
            TextView tag = TvComponents.glassChip(activity, style, targetLabel);
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(-2, -2);
            tagLp.leftMargin = style.dp(10);
            headRow.addView(tag, tagLp);
        }
        rightCol.addView(headRow);

        TextView subtitle = style.text(13, TvStyle.MUTED, false);
        subtitle.setVisibility(View.GONE);
        OtvLoading preparing = OtvLoading.inline(activity, style, activity.getString(R.string.ip_preparing));
        preparing.setPadding(0, style.dp(6), 0, style.dp(14));
        rightCol.addView(preparing);
        subtitle.setLineSpacing(style.dp(3), 1f);
        subtitle.setPadding(0, style.dp(6), 0, style.dp(14));
        rightCol.addView(subtitle);

        // 局域网网址 + 配对码信息双框
        LinearLayout infoBox = new LinearLayout(activity);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.setBackground(style.surface(0x1affffff, 14, 0x26ffffff));
        infoBox.setPadding(style.dp(16), style.dp(12), style.dp(16), style.dp(12));

        TextView urlTitle = style.text(11, TvStyle.MUTED, false);
        urlTitle.setText(R.string.phone_browser_url_label);
        infoBox.addView(urlTitle);

        TextView urlValue = style.text(16, TvStyle.ACCENT, true);
        urlValue.setFontFeatureSettings("tnum");
        urlValue.setText("…");
        urlValue.setPadding(0, style.dp(3), 0, style.dp(10));
        infoBox.addView(urlValue);

        View sep = new View(activity);
        sep.setBackgroundColor(0x1fffffff);
        infoBox.addView(sep, new LinearLayout.LayoutParams(-1, style.dp(1)));

        LinearLayout codeRow = new LinearLayout(activity);
        codeRow.setOrientation(LinearLayout.HORIZONTAL);
        codeRow.setGravity(Gravity.CENTER_VERTICAL);
        codeRow.setPadding(0, style.dp(10), 0, 0);

        TextView codeLabel = style.text(12, TvStyle.MUTED, false);
        codeLabel.setText(R.string.phone_pair_code_label);
        codeRow.addView(codeLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView codeValue = style.text(24, TvStyle.TEXT, true);
        codeValue.setFontFeatureSettings("tnum");
        codeValue.setLetterSpacing(0.14f);
        codeValue.setText("------");
        codeRow.addView(codeValue);
        infoBox.addView(codeRow);

        rightCol.addView(infoBox, new LinearLayout.LayoutParams(-1, -2));

        TextView shortcutTip = style.text(12, 0xb8d0d8ea, false);
        shortcutTip.setText(R.string.phone_desktop_tip);
        shortcutTip.setLineSpacing(style.dp(3), 1f);
        shortcutTip.setPadding(0, style.dp(12), 0, style.dp(16));
        rightCol.addView(shortcutTip);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        Button closeBtn = style.capsuleButton(activity.getString(R.string.action_close), this::dismiss);
        closeBtn.setPadding(style.dp(22), style.dp(8), style.dp(22), style.dp(8));
        btnRow.addView(closeBtn);
        rightCol.addView(btnRow, new LinearLayout.LayoutParams(-1, -2));

        root.addView(rightCol, new LinearLayout.LayoutParams(0, -2, 1f));

        Dialog prompt = TvComponents.ModalCard.show(activity, style, root, 680);
        dialog = prompt;
        if (onBack != null) {
            closeBtn.setOnClickListener(v -> prompt.cancel());
            prompt.setOnCancelListener(d -> {
                if (!closed && dialog == prompt) onBack.run();
            });
        }
        prompt.setOnDismissListener(d -> { if (dialog == prompt) dismiss(); });
        root.post(closeBtn::requestFocus);

        worker.execute(() -> {
            try {
                refreshListener();
                if (server == null) throw new IOException();
                String url = origin();
                String token = secret();
                String code = access.offer(token);
                Bitmap qr = qrCode(url + "/#" + token + "/" + tab);
                main.post(() -> {
                    if (closed || dialog != prompt) return;
                    qrImage.setImageBitmap(qr);
                    urlValue.setText(url);
                    codeValue.setText(formatCode(code));
                    preparing.setVisibility(View.GONE);
                    subtitle.setVisibility(View.VISIBLE);
                    subtitle.setText(connected()
                            ? R.string.phone_pair_sub_connected
                            : R.string.phone_pair_sub_new);
                    main.postDelayed(expire, 180000);
                });
            } catch (Exception unavailable) {
                main.post(() -> {
                    if (!closed && dialog == prompt) {
                        preparing.setVisibility(View.GONE);
                        subtitle.setVisibility(View.VISIBLE);
                        subtitle.setText(R.string.ip_pair_error);
                        urlValue.setText("—");
                        codeValue.setText("------");
                    }
                });
            }
        });
    }

    /** 已配对时展示精致的 tvOS 手机管理状态卡片（直接展示网址，支持重新扫码或断开） */
    void showConnectedStatus() {
        if (!connected()) {
            show("home");
            return;
        }
        dismiss();
        TvStyle style = new TvStyle(activity);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(style.dp(28), style.dp(24), style.dp(28), style.dp(24));

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = style.text(21, TvStyle.TEXT, true);
        title.setText(R.string.phone_settings);
        head.addView(title);
        TextView badge = TvComponents.liveBadge(activity, style, activity.getString(R.string.phone_active), false);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
        bLp.leftMargin = style.dp(10);
        head.addView(badge, bLp);
        root.addView(head);

        String url = address();
        TextView desc = style.text(14, TvStyle.MUTED, false);
        desc.setLineSpacing(style.dp(4), 1f);
        desc.setText(url != null
                ? activity.getString(R.string.phone_connected, url)
                : activity.getString(R.string.phone_connected_no_ip));
        desc.setPadding(0, style.dp(10), 0, style.dp(14));
        root.addView(desc);

        if (url != null) {
            LinearLayout urlCard = new LinearLayout(activity);
            urlCard.setOrientation(LinearLayout.VERTICAL);
            urlCard.setBackground(style.surface(0x1affffff, 14, 0x26ffffff));
            urlCard.setPadding(style.dp(16), style.dp(12), style.dp(16), style.dp(12));
            TextView lbl = style.text(11, TvStyle.MUTED, false);
            lbl.setText(R.string.phone_browser_url_label);
            TextView val = style.text(17, TvStyle.ACCENT, true);
            val.setFontFeatureSettings("tnum");
            val.setText(url);
            val.setPadding(0, style.dp(4), 0, 0);
            urlCard.addView(lbl);
            urlCard.addView(val);
            LinearLayout.LayoutParams ucLp = new LinearLayout.LayoutParams(-1, -2);
            ucLp.bottomMargin = style.dp(14);
            root.addView(urlCard, ucLp);
        }

        TextView tip = style.text(12, 0xb0d0d8ea, false);
        tip.setText(R.string.phone_desktop_tip);
        tip.setLineSpacing(style.dp(3), 1f);
        tip.setPadding(0, 0, 0, style.dp(18));
        root.addView(tip);

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);

        Button rescanBtn = style.capsuleButton(activity.getString(R.string.phone_scan_again), () -> show("home"));
        Button disconnectBtn = style.capsuleButton(activity.getString(R.string.phone_disconnect), () -> {
            disconnect();
            dismiss();
        });
        Button closeBtn = style.capsuleButton(activity.getString(R.string.action_close), this::dismiss);

        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.rightMargin = style.dp(10);
        actions.addView(disconnectBtn, gap);
        actions.addView(rescanBtn, gap);
        actions.addView(closeBtn);
        root.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        Dialog prompt = TvComponents.ModalCard.show(activity, style, root, 560);
        dialog = prompt;
        prompt.setOnDismissListener(d -> { if (dialog == prompt) dismiss(); });
        root.post(closeBtn::requestFocus);
    }

    private String tabLabel(String tab) {
        if (tab == null) return "";
        return switch (tab) {
            case "youtube" -> "YouTube";
            case "feeds", "add" -> activity.getString(R.string.ip_feeds);
            case "proxy", "clash" -> activity.getString(R.string.ip_proxy);
            case "manage" -> activity.getString(R.string.option_channel_manager);
            case "groups" -> activity.getString(R.string.ip_manage_groups);
            case "guide-sources" -> activity.getString(R.string.option_import_xmltv);
            default -> "";
        };
    }

    private static String formatCode(String code) {
        if (code != null && code.length() == 6) {
            return code.substring(0, 3) + " " + code.substring(3);
        }
        return code == null ? "------" : code;
    }

    static Bitmap qrCode(String url) throws Exception {
        var code = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 420, 420);
        int[] pixels = new int[420 * 420];
        for (int i = 0; i < pixels.length; i++)
            pixels[i] = code.get(i % 420, i / 420) ? 0xff000000 : 0xffffffff;
        return Bitmap.createBitmap(pixels, 420, 420, Bitmap.Config.RGB_565);
    }

    private void pairingChanged() {
        if (closed) return;
        dismiss();
        if (connected()) Toast.makeText(activity, R.string.phone_connected_no_ip, Toast.LENGTH_LONG).show();
        changed.run();
    }

    private void dismiss() {
        main.removeCallbacks(expire);
        access.cancel();
        if (dialog != null) {
            Dialog previous = dialog;
            dialog = null;
            previous.dismiss();
        }
    }

    void disconnect() { access.revoke(null); }

    void close() {
        closed = true;
        access.close();
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        PhoneServer listener = server;
        if (listener != null) listener.close();
        settings.close();
        dismiss();
    }

    private InetAddress localAddress() throws Exception {
        InetAddress best = null;
        int bestPriority = Integer.MAX_VALUE;
        var interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces != null) {
            for (NetworkInterface net : Collections.list(interfaces)) {
                if (!net.isUp() || net.isLoopback() || net.isVirtual()) continue;
                int priority = interfacePriority(net.getName());
                for (InetAddress ip : Collections.list(net.getInetAddresses())) {
                    if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) {
                        if (priority < bestPriority) {
                            best = ip;
                            bestPriority = priority;
                        }
                        break;
                    }
                }
            }
        }
        if (best != null) return best;
        throw new IOException();
    }

    /**
     * 按局域网可达性对电视网卡排序：有线以太网 > Wi-Fi > 普通网卡 > 虚拟/VPN/Wi-Fi Direct 兜底。
     */
    static int interfacePriority(String rawName) {
        if (rawName == null || rawName.isEmpty()) return 2;
        String name = rawName.toLowerCase(Locale.ROOT);
        if (name.startsWith("eth") || name.startsWith("en")) return 0;
        if (name.startsWith("wlan") || name.startsWith("wifi") || name.startsWith("wl")) return 1;
        if (name.startsWith("p2p") || name.startsWith("tun") || name.startsWith("tap")
                || name.startsWith("ppp") || name.startsWith("rmnet") || name.startsWith("ccmni")
                || name.startsWith("v4-") || name.startsWith("dummy") || name.startsWith("docker")
                || name.startsWith("br-") || name.startsWith("virbr") || name.startsWith("vmnet")
                || name.startsWith("awdl") || name.startsWith("utun") || name.equals("lo")) {
            return 3;
        }
        return 2;
    }

    static String secret() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}

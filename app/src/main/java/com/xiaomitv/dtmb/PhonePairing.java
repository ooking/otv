package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/** Foreground-only LAN listener. Opening the dialog grants a one-time pairing opportunity. */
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
    private AlertDialog dialog;
    private final Runnable expire = this::dismiss;

    PhonePairing(Activity activity, PhoneSettings settings, Runnable changed) {
        this.activity = activity;
        this.settings = settings;
        this.changed = changed;
        access = new PhoneAccess(activity.getSharedPreferences("phone_access",Activity.MODE_PRIVATE),
                () -> main.post(this::pairingChanged));
    }

    boolean connected() { return access.paired(); }

    /** 返回当前可用的局域网访问地址，未监听时返回 null。 */
    String address() {
        InetAddress ip = bound;
        return server != null && ip != null ? "http://" + ip.getHostAddress() + ":" + PORT : null;
    }

    void start() {
        worker.scheduleWithFixedDelay(this::refreshListener,0,10,TimeUnit.SECONDS);
    }

    // Retry after offline startup and rebind when Ethernet or Wi-Fi changes.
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
                socket.bind(new InetSocketAddress(ip,PORT),6);
            } catch (IOException failure) {
                socket.close();
                throw failure;
            }
            bound = ip;
            PhoneServer listener = new PhoneServer(socket,activity.getResources(),settings,origin(),access);
            server = listener;
            if (closed) { listener.close(); return; }
            new Thread(() -> {
                try { listener.listen(); }
                catch (IOException ignored) { /* Closed or network lost. */ }
                finally { listener.close(); }
            },"otv-phone").start();
        } catch (IOException ignored) { /* The next refresh retries the fixed port. */ }
    }

    private String origin() { return "http://" + bound.getHostAddress() + ":" + PORT; }

    void show(String tab) {
        dismiss();
        ImageView image = new ImageView(activity);
        image.setAdjustViewBounds(true);
        image.setMaxHeight(new TvStyle(activity).dp(235));
        AlertDialog prompt = new AlertDialog.Builder(activity).setTitle(R.string.phone_settings)
                .setMessage(R.string.ip_preparing).setView(image)
                .setNegativeButton(R.string.action_cancel, null).show();
        dialog = prompt;
        prompt.setOnDismissListener(d -> { if (dialog == prompt) dismiss(); });
        worker.execute(() -> {
            try {
                refreshListener();
                if (server == null) throw new IOException();
                String url = origin();
                String token = secret();
                Bitmap qr = qrCode(url + "/#" + token + "/" + tab);
                main.post(() -> {
                    if (closed || dialog != prompt) return;
                    image.setImageBitmap(qr);
                    int hintRes = connected() ? R.string.ip_pair_hint_connected : R.string.ip_pair_hint;
                    prompt.setMessage(activity.getString(hintRes, url, access.offer(token)));
                    main.postDelayed(expire, 180000);
                });
            } catch (Exception unavailable) {
                main.post(() -> {
                    if (!closed && dialog == prompt) prompt.setMessage(activity.getString(R.string.ip_pair_error));
                });
            }
        });
    }

    private static Bitmap qrCode(String url) throws Exception {
        var code = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 420, 420);
        int[] pixels = new int[420*420];
        for (int i = 0; i < pixels.length; i++)
            pixels[i] = code.get(i%420,i/420) ? 0xff000000 : 0xffffffff;
        return Bitmap.createBitmap(pixels,420,420,Bitmap.Config.RGB_565);
    }

    private void pairingChanged() {
        if (closed) return;
        dismiss();
        if (connected()) Toast.makeText(activity,R.string.phone_connected_no_ip,Toast.LENGTH_LONG).show();
        changed.run();
    }

    private void dismiss() {
        main.removeCallbacks(expire);
        access.cancel();
        if (dialog != null) {
            AlertDialog previous = dialog;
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

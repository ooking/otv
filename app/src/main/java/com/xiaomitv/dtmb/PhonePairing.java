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
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLServerSocket;

/** QR grants one browser a temporary session while the viewer stays in OTV. */
final class PhonePairing {
    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PhoneSettings settings;
    private final Runnable changed;
    private volatile PhoneServer server;
    private volatile boolean closed;
    private AlertDialog dialog;
    private boolean connected;
    private final Runnable expire = this::close;

    PhonePairing(Activity activity, PhoneSettings settings, Runnable changed) {
        this.activity = activity;
        this.settings = settings;
        this.changed = changed;
    }

    boolean connected() { return connected && !closed; }

    void start(String tab) {
        ImageView image = new ImageView(activity);
        image.setAdjustViewBounds(true);
        image.setMaxHeight(new TvStyle(activity).dp(235));
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.phone_settings)
                .setMessage(R.string.ip_preparing).setView(image)
                .setNegativeButton(R.string.action_cancel, null).show();
        dialog.setOnDismissListener(d -> { if (!connected) close(); });
        main.postDelayed(expire, 180000);
        new Thread(() -> {
            try { serve(image,tab); }
            catch (Exception unavailable) {
                main.post(() -> {
                    if (connected) close();
                    else if (!closed) dialog.setMessage(activity.getString(R.string.ip_pair_error));
                });
            }
        }, "otv-pair").start();
    }

    private void touch() {
        main.post(() -> {
            if (closed) return;
            main.removeCallbacks(expire);
            main.postDelayed(expire, 15 * 60000L);
            if (!connected) {
                connected = true;
                dialog.dismiss();
                Toast.makeText(activity,R.string.phone_connected,Toast.LENGTH_LONG).show();
                changed.run();
            }
        });
    }

    void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        if (server != null) server.close();
        settings.close();
        if (dialog != null) dialog.dismiss();
        if (connected) changed.run();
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

    private void serve(ImageView image, String tab) throws Exception {
        InetAddress ip = localAddress();
        String host = ip.getHostAddress();
        HeldCertificate cert = new HeldCertificate.Builder().commonName("OTV")
                .addSubjectAlternativeName(host).duration(24, TimeUnit.HOURS).build();
        StringBuilder fingerprint = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(cert.certificate().getEncoded()))
            fingerprint.append(String.format(Locale.ROOT, "%02X", b & 255));
        var tls = new HandshakeCertificates.Builder().heldCertificate(cert).build();
        try (SSLServerSocket listener = (SSLServerSocket) tls.sslContext().getServerSocketFactory()
                .createServerSocket(0, 6, ip)) {
            String origin = "https://" + host + ":" + listener.getLocalPort();
            String token = secret();
            server = new PhoneServer(listener,activity.getAssets(),settings,origin,token,this::touch,
                    () -> main.post(this::close));
            if (closed) { server.close(); return; }
            var code = new QRCodeWriter().encode(origin + "/#" + token + "/" + tab, BarcodeFormat.QR_CODE, 420, 420);
            int[] pixels = new int[420*420];
            for (int i = 0; i < pixels.length; i++)
                pixels[i] = code.get(i%420,i/420) ? 0xff000000 : 0xffffffff;
            Bitmap qr = Bitmap.createBitmap(pixels,420,420,Bitmap.Config.RGB_565);
            main.post(() -> {
                if (closed) return;
                image.setImageBitmap(qr);
                dialog.setMessage(activity.getString(R.string.ip_pair_hint,fingerprint));
            });
            server.listen();
        }
    }
}

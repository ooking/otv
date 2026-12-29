package com.xiaomitv.dtmb;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import java.nio.charset.StandardCharsets;

public final class MihomoService extends Service {
    private boolean loaded;
    private static native byte[] invoke(byte[] config, byte[] node, boolean probe);
    private static native void shutdown();

    private final IMihomo.Stub binder = new IMihomo.Stub() {
        @Override public byte[] nodes(byte[] config) {
            return loaded ? invoke(config, null, false) : null;
        }

        @Override public byte[] open(byte[] config, String node, boolean probe) {
            return loaded ? invoke(config, node.getBytes(StandardCharsets.UTF_8), probe) : null;
        }
    };

    @Override public IBinder onBind(Intent intent) {
        try {
            System.loadLibrary("otv");
            loaded = true;
        } catch (UnsatisfiedLinkError unavailable) {
            loaded = false;
        }
        return binder;
    }

    @Override public void onDestroy() {
        if (loaded) shutdown();
        super.onDestroy();
    }
}

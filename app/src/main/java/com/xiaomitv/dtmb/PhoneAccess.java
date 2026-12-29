package com.xiaomitv.dtmb;

import android.content.SharedPreferences;
import android.os.SystemClock;

import java.security.SecureRandom;
import java.util.Locale;

/** One remembered browser. Pairing codes exist only while the TV dialog is open. */
final class PhoneAccess {
    private final SharedPreferences store;
    private final Runnable changed;
    private String session, ticket, pin;
    private long deadline;
    private int attempts;
    private boolean closed;

    PhoneAccess(SharedPreferences store, Runnable changed) {
        this.store = store;
        this.changed = changed;
        session = store.getString("session", null);
    }

    synchronized boolean paired() { return !closed && session != null; }

    synchronized boolean accepts(String key) { return paired() && session.equals(key); }

    synchronized String offer(String token) {
        ticket = token;
        pin = String.format(Locale.ROOT,"%06d",new SecureRandom().nextInt(1000000));
        deadline = SystemClock.elapsedRealtime() + 180000;
        attempts = 5;
        return pin;
    }

    synchronized void cancel() { ticket = pin = null; }

    synchronized String claim(String key) {
        if (closed || ticket == null || SystemClock.elapsedRealtime() >= deadline) return null;
        if (!ticket.equals(key) && (attempts <= 0 || !pin.equals(key))) {
            if (attempts > 0) attempts--;
            return null;
        }
        cancel();
        session = PhonePairing.secret();
        store.edit().putString("session",session).apply();
        changed.run();
        return session;
    }

    synchronized void revoke(String key) {
        if (key != null && !accepts(key)) return;
        cancel();
        session = null;
        store.edit().remove("session").apply();
        changed.run();
    }

    synchronized void close() { closed = true; cancel(); }
}

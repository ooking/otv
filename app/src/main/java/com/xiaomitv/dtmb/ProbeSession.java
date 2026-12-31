package com.xiaomitv.dtmb;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** One cancellable diagnostic at a time per TV panel or paired phone. State belongs to the UI thread. */
final class ProbeSession {
    private final IptvNetwork network;
    private final Executor worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private IptvProbe active;
    private Consumer<JSONObject> pending;

    ProbeSession(IptvNetwork network, Executor worker) {
        this.network = network;
        this.worker = worker;
    }

    boolean busy() { return active != null; }

    void cancel(long ticket) {
        if (active != null && active.ticket == ticket) cancel();
    }

    void cancel() {
        if (active == null) return;
        active.cancel();
        active = null;
        var previous = pending;
        pending = null;
        previous.accept(error("stopped"));
    }

    void run(IptvProbe job, Consumer<JSONObject> result) {
        if (busy()) throw new IllegalStateException();
        active = job;
        pending = result;
        worker.execute(() -> {
            JSONObject answer;
            try { answer = job.run(); }
            catch (Exception ignored) { answer = error("network"); }
            JSONObject response = answer;
            main.post(() -> {
                if (active != job) return;
                active = null;
                pending = null;
                result.accept(response);
            });
        });
    }

    // Schedule the next node only after the previous request has finished. Never enqueue
    // a whole subscription on a worker or allow a previous revision to select a new endpoint.
    void nodes(IptvStore.Feed profile, List<String> names, long ticket,
               BiConsumer<String, JSONObject> receive) {
        if (busy() || profile == null || names.isEmpty()) throw new IllegalStateException();
        measure(profile, new ArrayList<>(names), 0, ticket, receive);
    }

    private void measure(IptvStore.Feed profile, List<String> names, int index, long ticket,
                         BiConsumer<String, JSONObject> receive) {
        String name = names.get(index);
        var current = network.activeProfile();
        if (!IptvNetwork.sameProfile(profile, current) || !current.nodes().contains(name)) {
            receive.accept(name, error("changed"));
            return;
        }
        run(IptvProbe.node(network, current, name, ticket), answer -> {
            if ("stopped".equals(answer.optString("error"))) {
                receive.accept(name, answer);
                return;
            }
            if ("changed".equals(answer.optString("error"))
                    || !IptvNetwork.sameProfile(profile, network.activeProfile())) {
                receive.accept(name, error("changed"));
                return;
            }
            if (index + 1 < names.size()) measure(profile, names, index + 1, ticket, receive);
            receive.accept(name, answer);
        });
    }

    private static JSONObject error(String reason) {
        return new JSONObject(Collections.singletonMap("error", reason));
    }
}

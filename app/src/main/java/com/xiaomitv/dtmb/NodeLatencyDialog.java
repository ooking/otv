package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Run a bounded sequence on the TV. No playback preferences are changed by measuring. */
final class NodeLatencyDialog {
    private final Activity activity;
    private final IptvNetwork network;
    private final IptvStore.Feed profile;
    private final AtomicReference<IptvProbe> current = new AtomicReference<>();
    private volatile boolean stopped;

    NodeLatencyDialog(Activity activity, IptvNetwork network, IptvStore.Feed profile) {
        this.activity = activity;
        this.network = network;
        this.profile = profile;
    }

    private record Result(String name, long ms, String status) {}

    AlertDialog show(List<String> nodes) {
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.ip_latency)
                .setMessage("").setNegativeButton(R.string.action_back,null).show();
        dialog.setOnDismissListener(d -> {
            stopped = true;
            IptvProbe job = current.get();
            if (job != null) job.cancel();
        });
        new Thread(() -> measure(dialog,nodes),"otv-node-latency").start();
        return dialog;
    }

    private void measure(AlertDialog dialog,List<String> nodes) {
        List<Result> results = new ArrayList<>();
        for (String node : nodes) {
            if (stopped || profile != network.activeProfile()) break;
            IptvProbe job = IptvProbe.node(network,profile,node,0);
            current.set(job);
            if (stopped) return;
            String progress = (results.size()+1)+" / "+nodes.size()+" · "+node;
            activity.runOnUiThread(() -> { if (!stopped) dialog.setMessage(progress); });
            try {
                var answer = job.run();
                if (answer.optBoolean("ok")) {
                    long ms = answer.getLong("ms");
                    results.add(new Result(node,ms,ms+" ms"));
                } else {
                    int reason = switch (answer.optString("error")) {
                        case "nodeDns","nodeBlocked","dns" -> R.string.ip_latency_dns;
                        case "nodeTls","tls" -> R.string.ip_latency_tls;
                        case "nodeConfig" -> R.string.ip_latency_config;
                        case "timeout" -> R.string.ip_timeout;
                        default -> R.string.ip_node_error;
                    };
                    String status = answer.has("code") ? "HTTP "+answer.optInt("code") : activity.getString(reason);
                    results.add(new Result(node,Long.MAX_VALUE,status));
                }
            } catch (Exception unavailable) {
                results.add(new Result(node,Long.MAX_VALUE,activity.getString(R.string.ip_node_error)));
            } finally { current.set(null); }
        }
        if (stopped) return;
        results.sort(Comparator.comparingLong(Result::ms));
        StringBuilder text = new StringBuilder(activity.getString(R.string.ip_latency_hint));
        for (Result result : results) text.append("\n\n").append(result.name()).append(" · ").append(result.status());
        activity.runOnUiThread(() -> {
            if (!stopped && dialog.isShowing()) dialog.setMessage(text.toString());
        });
    }
}

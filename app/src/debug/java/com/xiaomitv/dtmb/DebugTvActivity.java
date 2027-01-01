package com.xiaomitv.dtmb;

import android.os.Bundle;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Separate entry point for dev.sh. No imported playlists, accounts or stored channel settings are needed. */
public final class DebugTvActivity extends MainActivity implements LocalTv {
    private static final String[] NAMES = {"城市新闻", "环球视野", "自然探索", "电影频道", "体育现场", "音乐频道", "生活频道", "科教频道"};
    private static final String[] TITLES = {"早间速递", "世界一小时", "走进山海", "光影故事", "赛场直击", "乐器工坊", "城市漫步", "科学实验室"};
    private final List<TvListings.Channel> lineup = new ArrayList<>();
    private String destination;

    @Override public void onCreate(Bundle state) {
        for (int i = 0; i < NAMES.length; i++) {
            String media = "asset:///signal" + (i % 2) + ".mp4";
            lineup.add(new TvListings.Channel(900001L + i, Integer.toString(i + 1), NAMES[i],
                    -100, "OTV Debug", "", "", "", java.util.Collections.singletonList(media)));
        }
        destination = state == null ? getIntent().getStringExtra("page") : null;
        super.onCreate(state);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (event.hasNoModifiers() && !(getCurrentFocus() instanceof android.widget.EditText)
                && (key == KeyEvent.KEYCODE_M || key == KeyEvent.KEYCODE_G)) {
            int mapped = key == KeyEvent.KEYCODE_M ? KeyEvent.KEYCODE_MENU : KeyEvent.KEYCODE_GUIDE;
            return super.dispatchKeyEvent(new KeyEvent(event.getDownTime(), event.getEventTime(),
                    event.getAction(), mapped, event.getRepeatCount()));
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public List<TvListings.Channel> channels() { return lineup; }

    @Override public String asset(long id) {
        for (var channel : lineup) if (channel.id() == id) return channel.streams().get(0);
        return null;
    }

    @Override public Map<String, List<TvListings.Program>> schedule() {
        Map<String, List<TvListings.Program>> result = new HashMap<>();
        long slot = 30 * 60_000L;
        long now = System.currentTimeMillis() / slot * slot;
        for (int i = 0; i < lineup.size(); i++) {
            var channel = lineup.get(i);
            List<TvListings.Program> programs = new ArrayList<>();
            for (int j = -12; j < 48; j++) {
                long start = now + j * slot;
                String title = TITLES[Math.floorMod(i + j, TITLES.length)];
                programs.add(new TvListings.Program(title, start, start + slot, channel.name() + " · 本地模拟节目"));
            }
            result.put(channel.guideKey(), programs);
        }
        return result;
    }

    @Override public void ready() {
        String page = destination;
        destination = null;
        if (page == null) return;
        TubeController tube = youtubeController();
        switch (page) {
            case "channels" -> openChannels();
            case "guide" -> openGuide();
            case "quick" -> youtube();
            case "youtube" -> tube.quick(true);
            case "player" -> {
                String id = getIntent().getStringExtra("video");
                if (TubeLibrary.valid(id)) tube.play(TubeLibrary.Video.link(id));
                else tube.play(new TubeLibrary.Video(SAMPLE, "本地播放器演示", "OTV Debug", "", "1:00", false));
            }
        }
    }
}

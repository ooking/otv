package com.xiaomitv.dtmb;

import com.xiaomitv.dtmb.TubeLibrary.Video;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Load four channels at a time. Never reorder cards already under the remote focus. */
final class TubeQuickSubscriptions implements TubeRowPager {
    private final TubeCatalog catalog;
    private final List<TubeSync.Channel> channels;
    private final Set<String> seen = new HashSet<>();
    final List<Video> items = new ArrayList<>();
    private int offset, pending;

    TubeQuickSubscriptions(TubeCatalog catalog, List<TubeSync.Channel> channels) {
        this.catalog = catalog;
        this.channels = channels;
    }

    public boolean hasMore() { return offset < channels.size(); }
    public boolean ready() { return pending == 0 && hasMore(); }

    public void next(Consumer<Boolean> done) {
        if (!ready()) return;
        int start = offset;
        int end = Math.min(start + 4, channels.size());
        pending = end - start;
        List<Video> batch = new ArrayList<>();
        int[] failures = {0};
        for (int i = start; i < end; i++) {
            TubeSync.Channel channel = channels.get(i);
            catalog.preview(channel.id(), channel.title(), page -> {
                if (page == null) failures[0]++;
                else batch.addAll(page.videos());
                if (--pending != 0) return;
                if (failures[0] == end - start) {
                    done.accept(false);
                    return;
                }
                offset = end;
                batch.sort(Comparator.comparingLong(Video::published).reversed());
                for (Video video : batch) if (seen.add(video.id())) items.add(video);
                done.accept(true);
            });
        }
    }
}

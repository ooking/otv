package com.xiaomitv.dtmb;

import com.xiaomitv.dtmb.TubeLibrary.Video;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One TV feed. All mutations and callbacks run on the UI thread. */
final class TubeFeedPager implements TubeRowPager {
    private final TubeCatalog catalog;
    private final TubeCatalog.Query query;
    private final BooleanSupplier active;
    private final Set<String> ids = new HashSet<>();
    private TubeCatalog.Cursor cursor;
    private boolean started;
    private boolean busy;
    final List<Video> items = new ArrayList<>();

    TubeFeedPager(TubeCatalog catalog, TubeCatalog.Query query, String exclude, BooleanSupplier active) {
        this.catalog = catalog;
        this.query = query;
        this.active = active;
        ids.add(exclude);
    }

    public boolean hasMore() { return !started || cursor != null; }
    public boolean ready() { return hasMore() && !busy && active.getAsBoolean(); }

    public void next(Consumer<Boolean> done) {
        if (!ready()) return;
        busy = true;
        fetch(0, done);
    }

    private void fetch(int skipped, Consumer<Boolean> done) {
        catalog.page(query, cursor, page -> {
            if (!active.getAsBoolean()) return;
            if (page != null) {
                started = true;
                cursor = page.cursor();
                int before = items.size();
                for (Video item : page.videos()) {
                    if (ids.add(item.id())) items.add(item);
                }
                // Some pages contain only channels, filtered streams or repeated videos.
                if (items.size() == before && cursor != null) {
                    if (skipped < 2) {
                        fetch(skipped + 1, done);
                        return;
                    }
                    cursor = null;
                }
            }
            busy = false;
            done.accept(page != null);
        });
    }
}

package com.xiaomitv.dtmb;

import java.util.function.Consumer;

/** Pagination shared by video feeds and the compact subscription row. */
interface TubeRowPager {
    boolean hasMore();
    boolean ready();
    void next(Consumer<Boolean> done);
}

package com.xiaomitv.dtmb;

import java.util.List;
import java.util.Map;

/** Only the debug source set supplies a local TV input. */
interface LocalTv {
    String SAMPLE = "OTV_Demo_01";
    List<TvListings.Channel> channels();
    Map<String, List<TvListings.Program>> schedule();
    String asset(long channelId);
    void ready();
}

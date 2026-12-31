package com.xiaomitv.dtmb;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.services.youtube.extractors.kiosk.YoutubeTrendingExtractor;

public final class TubeDiscoveryTest {
    private static void expect(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected+" != "+actual);
    }

    public static void main(String[] args) throws Exception {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long now = TubeDates.parse("2026-12-30T16:01:00Z");
        expect("今天", TubeDates.label(now,now,zone,Locale.CHINA));
        expect("1 天前", TubeDates.label(now-120000,now,zone,Locale.TAIWAN));
        expect("29 days ago", TubeDates.label(now-29*86400000L,now,zone,Locale.US));
        expect("2026-12-01", TubeDates.label(now-30*86400000L,now,zone,Locale.CHINA));
        expect("", TubeDates.label(TubeDates.parse(""),now,zone,Locale.CHINA));
        expect(100, TubeLibrary.HISTORY_LIMIT);
        var remote = new ArrayList<TubeSync.Channel>();
        for (int i=0;i<1200;i++) remote.add(new TubeSync.Channel("UC"+String.format(Locale.ROOT,"%022d",i),"name","sub",""));
        var existing = new TubeLibrary.Video("abcdefghijk","title","name",remote.get(0).id(),"",false);
        var extra = new TubeLibrary.Video("abcdefghijk","title","name","UCabcdefghijklmnopqrstuv","",false);
        expect(0, TubeSync.following(List.of(),List.of()).size());
        expect(1, TubeSync.following(List.of(),List.of(extra)).size());
        var all = TubeSync.following(remote,List.of(existing,extra));
        expect(1201,all.size());
        expect("sub",all.get(0).subscription());
        expect(extra.owner(),all.get(1200).id());

        NewPipe.init(new TubeNetwork());
        var youtube=ServiceList.YouTube;
        var search=youtube.getSearchExtractor("travel");
        var popular=youtube.getKioskList().getExtractorById(YoutubeTrendingExtractor.KIOSK_ID,null);
        var original=NewPipe.getPreferredContentCountry();
        search.forceContentCountry(new ContentCountry("JP"));
        popular.forceContentCountry(new ContentCountry("SG"));
        expect("JP",search.getExtractorContentCountry().getCountryCode());
        expect("SG",popular.getExtractorContentCountry().getCountryCode());
        expect(original,NewPipe.getPreferredContentCountry());
        System.out.println("TubeDiscoveryTest passed");
    }
}

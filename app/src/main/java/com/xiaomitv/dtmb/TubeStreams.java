package com.xiaomitv.dtmb;

import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.datasource.DataSource;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.exoplayer.dash.manifest.*;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;

import com.xiaomitv.dtmb.TubeLibrary.Video;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.services.youtube.ItagItem;
import org.schabi.newpipe.extractor.stream.*;

import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import okhttp3.HttpUrl;

/** Resolved on a worker. CDN URLs only live for the duration of a single route attempt. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class TubeStreams {
    private final List<AdaptationSet> sets=new ArrayList<>();
    private final List<MediaItem.SubtitleConfiguration> captions=new ArrayList<>();
    private DashManifest dash;
    private String hls,combined;
    Video details;
    List<Video> related=Collections.emptyList();

    static TubeStreams resolve(Video video) throws Exception {
        StreamExtractor extractor=ServiceList.YouTube.getStreamExtractor(
                "https://www.youtube.com/watch?v="+video.id());
        extractor.fetchPage();
        TubeStreams result=new TubeStreams();
        boolean live=extractor.getStreamType()==StreamType.LIVE_STREAM;
        long seconds=extractor.getLength();
        result.details=video;
        try {
            result.details=new Video(video.id(),extractor.getName(),extractor.getUploaderName(),
                    TubeCatalog.owner(extractor.getUploaderUrl()),TubeCatalog.duration(seconds),live);
        }catch(Exception ignored){ }
        try {
            String url=extractor.getHlsUrl();
            if(valid(url))result.hls=url;
        }catch(Exception ignored){ }
        if(!live) {
            try { result.addCaptions(extractor.getSubtitles(MediaFormat.VTT)); }
            catch(Exception ignored){ }
            try { result.adaptive(extractor.getVideoOnlyStreams(),extractor.getAudioStreams(),seconds); }
            catch(Exception ignored){ }
            try {
                int best=-1;
                for(VideoStream stream:extractor.getVideoStreams()){
                    if(!usable(stream) || stream.getHeight()<=best)continue;
                    result.combined=stream.getContent();
                    best=stream.getHeight();
                }
            }catch(Exception ignored){ }
        }
        if(result.dash==null && result.hls==null && result.combined==null)
            throw new ContentNotSupportedException("No playable formats");
        try { result.related=TubeCatalog.videos(extractor.getRelatedItems().getItems(),"",false); }
        catch(Exception ignored){ }
        return result;
    }

    private static boolean valid(String url){
        return url!=null && TubeNetwork.allowed(HttpUrl.parse(url));
    }
    private static boolean usable(Stream stream){
        return stream.isUrl() && stream.getDeliveryMethod()==DeliveryMethod.PROGRESSIVE_HTTP
                && valid(stream.getContent());
    }

    private void addCaptions(List<SubtitlesStream> subtitles){
        for(SubtitlesStream sub:subtitles){
            if(!sub.isUrl() || !valid(sub.getContent()))continue;
            captions.add(new MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.getContent()))
                    .setLanguage(sub.getLanguageTag()).setLabel(sub.getDisplayLanguageName())
                    .setMimeType(MimeTypes.TEXT_VTT).build());
        }
    }

    // Separate SegmentBase representations let Media3 adapt quality, seek and sync the audio clock.
    private void adaptive(List<VideoStream> videos,List<AudioStream> audio,long seconds){
        Map<String,List<Representation>> groups=new LinkedHashMap<>();
        for(VideoStream stream:videos){
            if(!usable(stream))continue;
            ItagItem itag=stream.getItagItem();
            if(!indexed(itag))continue;
            String mime=MimeTypes.getMediaMimeType(itag.getCodec());
            if(!MimeTypes.isVideo(mime))continue;
            Format format=base(itag,mime).setWidth(itag.getWidth()).setHeight(itag.getHeight())
                    .setFrameRate(itag.getFps()).build();
            groups.computeIfAbsent(mime,k->new ArrayList<>()).add(representation(stream,format));
        }
        if(groups.isEmpty())return;
        for(List<Representation> group:groups.values())add(C.TRACK_TYPE_VIDEO,group);
        groups.clear();
        for(AudioStream stream:audio){
            if(!usable(stream))continue;
            ItagItem itag=stream.getItagItem();
            if(!indexed(itag))continue;
            String mime=MimeTypes.getMediaMimeType(itag.getCodec());
            if(!MimeTypes.isAudio(mime))continue;
            String language=stream.getAudioLocale()==null?"und":stream.getAudioLocale().toLanguageTag();
            Format format=base(itag,mime).setLanguage(language).setLabel(stream.getAudioTrackName())
                    .setSelectionFlags(stream.getAudioTrackType()==AudioTrackType.ORIGINAL?C.SELECTION_FLAG_DEFAULT:0)
                    .setSampleRate(itag.getSampleRate()).setChannelCount(itag.getAudioChannels()).build();
            String key=mime+":"+language+":"+stream.getAudioTrackId();
            groups.computeIfAbsent(key,k->new ArrayList<>()).add(representation(stream,format));
        }
        if(groups.isEmpty() || seconds<=0)return;
        for(List<Representation> group:groups.values())add(C.TRACK_TYPE_AUDIO,group);
        for(MediaItem.SubtitleConfiguration cc:captions){
            Format format=new Format.Builder().setId("cc-"+sets.size()).setLanguage(cc.language)
                    .setLabel(cc.label).setSampleMimeType(MimeTypes.TEXT_VTT)
                    .setContainerMimeType(MimeTypes.TEXT_VTT).build();
            Representation rep=Representation.newInstance(0,format,
                    Collections.singletonList(new BaseUrl(cc.uri.toString())),new SegmentBase.SingleSegmentBase());
            add(C.TRACK_TYPE_TEXT,new ArrayList<>(Collections.singletonList(rep)));
        }
        Period period=new Period("vod",0,sets);
        dash=new DashManifest(C.TIME_UNSET,seconds*1000,1500,false,C.TIME_UNSET,C.TIME_UNSET,
                C.TIME_UNSET,C.TIME_UNSET,null,null,null,null,Collections.singletonList(period));
    }

    private static boolean indexed(ItagItem item){
        return item!=null && item.getInitStart()>=0 && item.getInitEnd()>=item.getInitStart()
                && item.getIndexStart()>item.getInitEnd() && item.getIndexEnd()>=item.getIndexStart()
                && item.getMediaFormat()!=null && item.getCodec()!=null && item.getBitrate()>0;
    }

    private static Format.Builder base(ItagItem item,String mime){
        return new Format.Builder().setId(Integer.toString(item.id)).setCodecs(item.getCodec())
                .setContainerMimeType(item.getMediaFormat().getMimeType())
                .setSampleMimeType(mime).setAverageBitrate(item.getBitrate());
    }

    private static Representation representation(Stream stream,Format format){
        ItagItem item=stream.getItagItem();
        RangedUri init=new RangedUri(null,item.getInitStart(),item.getInitEnd()-item.getInitStart()+1L);
        SegmentBase base=new SegmentBase.SingleSegmentBase(init,1,0,item.getIndexStart(),
                item.getIndexEnd()-item.getIndexStart()+1L);
        return Representation.newInstance(0,format,Collections.singletonList(new BaseUrl(stream.getContent())),base);
    }

    private void add(int type,List<Representation> group){
        group.sort(Comparator.comparingInt(r->r.format.bitrate));
        sets.add(new AdaptationSet(sets.size(),type,group,Collections.emptyList(),
                Collections.emptyList(),Collections.emptyList()));
    }

    List<MediaSource> sources(DataSource.Factory data){
        List<MediaSource> sources=new ArrayList<>();
        if(dash!=null)sources.add(new DashMediaSource.Factory(data).createMediaSource(dash));
        DefaultMediaSourceFactory factory=new DefaultMediaSourceFactory(data);
        if(hls!=null)sources.add(factory.createMediaSource(new MediaItem.Builder().setUri(hls)
                .setMimeType(MimeTypes.APPLICATION_M3U8).setSubtitleConfigurations(captions).build()));
        if(combined!=null)sources.add(factory.createMediaSource(new MediaItem.Builder().setUri(combined)
                .setSubtitleConfigurations(captions).build()));
        return sources;
    }
}

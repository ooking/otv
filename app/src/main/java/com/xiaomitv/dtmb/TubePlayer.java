package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.PlayerView;

import com.xiaomitv.dtmb.TubeLibrary.Video;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class TubePlayer {
    interface Listener {
        void firstFrame();
        void state(Video video, boolean playing, int seconds, int duration);
        void failed(Video video,int message,int code);
        void ended(Video video);
        void resolved(Video video,List<Video> related);
    }

    private static final String PREF_SUB_PRIMARY="yt_sub_primary";
    private static final String PREF_SUB_SECONDARY="yt_sub_secondary";
    private static final String PREF_SUB_SCALE="yt_sub_scale";
    private static final String PREF_SUB_BOTTOM="yt_sub_bottom";
    private static final long SECONDARY_SYNC_MS=120L;

    private final Activity activity;
    private final Handler main;
    private final FrameLayout host;
    private final Listener listener;
    private final IptvNetwork network;
    private final SharedPreferences prefs;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService subtitleWorker=Executors.newSingleThreadExecutor();
    private final Runnable tick=this::report;
    private final Runnable secondaryTick=this::syncSecondarySubtitle;
    private final Runnable timeout=()->retry(PlaybackException.ERROR_CODE_TIMEOUT);
    private PlayerView view;
    private TubeSubtitles subtitleOverlay;
    private OtvLoading loadingBox;
    private ExoPlayer player;
    private Video current;
    private androidx.media3.datasource.DataSource.Factory dataSource;
    private OkHttpClient mediaClient;
    private List<MediaSource> sources=Collections.emptyList();
    private List<TubeDualSubtitles.Track> captionTracks=Collections.emptyList();
    private List<String> routes=Collections.emptyList();
    private String route;
    private int routeIndex, sourceIndex;
    private long started, resumeMs;
    private volatile int generation;
    private Future<?> pending;
    private Future<?> secondaryPending;
    private volatile int secondaryGeneration;
    private volatile OkHttpClient client;
    private boolean firstFrame, autoplay, refreshed, dualSubtitlesRestored;
    private float speed=1;
    private String secondaryTrackId="";
    private String secondaryTrackLabel="";
    private TubeWebVtt secondaryVtt=TubeWebVtt.EMPTY;

    TubePlayer(Activity activity, Handler main, FrameLayout host, Listener listener, IptvNetwork network){
        this.activity=activity;
        this.main=main;
        this.host=host;
        this.listener=listener;
        this.network=network;
        prefs=activity.getSharedPreferences("live_tv",Activity.MODE_PRIVATE);
    }

    void open(Video video,int start){
        stop();
        current=video;
        autoplay=true;
        speed=1;
        resumeMs=Math.max(0,start)*1000L;
        view=new PlayerView(activity);
        view.setUseController(false);
        view.setFocusable(false);
        view.setDescendantFocusability(PlayerView.FOCUS_BLOCK_DESCENDANTS);
        // 隐藏 PlayerView 默认 SubtitleView（会照搬 YouTube VTT 的左下角定位坐标）
        if(view.getSubtitleView()!=null)view.getSubtitleView().setVisibility(View.GONE);
        host.addView(view,new FrameLayout.LayoutParams(-1,-1));

        subtitleOverlay=new TubeSubtitles(activity);
        applySubtitleStyle();
        host.addView(subtitleOverlay,new FrameLayout.LayoutParams(-1,-1));
        TvStyle style=new TvStyle(activity);
        // 居中加载浮层：展示视频标题与当前解析/线路/缓冲状态，避免黑屏盲等
        loadingBox=OtvLoading.player(activity,style);
        host.addView(loadingBox,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        host.setVisibility(View.VISIBLE);
        resolve();
    }

    private void showLoading(String status,boolean showTitle){
        if(loadingBox==null)return;
        loadingBox.setTitle(showTitle && current!=null ? current.title() : "");
        loadingBox.setMessage(status);
        loadingBox.setVisibility(View.VISIBLE);
    }

    private void hideLoading(){
        if(loadingBox!=null)loadingBox.setVisibility(View.GONE);
    }

    private void resolve(){
        if (activity instanceof LocalTv && LocalTv.SAMPLE.equals(current.id())) {
            releaseAttempt();
            route = IptvNetwork.DIRECT;
            routes = Collections.emptyList();
            dataSource = () -> new androidx.media3.datasource.AssetDataSource(activity);
            sources = Collections.singletonList(new DefaultMediaSourceFactory(dataSource)
                    .createMediaSource(androidx.media3.common.MediaItem.fromUri("asset:///signal0.mp4")));
            prepare();
            return;
        }
        routes=network.tubeRoutes();
        routeIndex=0;
        refreshed=false;
        attempt(R.string.yt_no_proxy,0);
    }

    // One client per attempt. Re-resolve on a different exit IP instead of recycling expiring URLs.
    private void attempt(int message,int lastError){
        releaseAttempt();
        int token=generation;
        Video video=current;
        if(routeIndex>=routes.size()){
            hideLoading();
            main.post(()->{if(token==generation)listener.failed(video,message,lastError);});
            return;
        }
        route=routes.get(routeIndex++);
        String selected=route;
        started=SystemClock.elapsedRealtime();
        String statusText=routes.size()>1 && !IptvNetwork.DIRECT.equals(selected)
                ? activity.getString(R.string.yt_trying_route,IptvNetwork.label(selected),routeIndex,routes.size())
                : activity.getString(R.string.yt_resolving);
        showLoading(statusText,true);
        main.postDelayed(timeout,35000);
        pending=worker.submit(()->{
            OkHttpClient session=null;
            try {
                session=network.tubeClient(selected).newBuilder().callTimeout(30,TimeUnit.SECONDS).build();
                if(token!=generation){cancel(session);return;}
                client=session;
                if(token!=generation){cancel(session);return;}
                OkHttpClient transport=session;
                TubeStreams streams=TubeNetwork.extract(transport,()->TubeStreams.resolve(video));
                if(token!=generation)return;
                main.post(()->{
                    if(token!=generation)return;
                    try {
                        // Do not time-limit a long media download. Connection and read timeouts remain in force.
                        OkHttpClient media=transport.newBuilder().callTimeout(0,TimeUnit.SECONDS)
                                .addInterceptor(streams.captionCache(activity.getCacheDir()))
                                .build();
                        mediaClient=media;
                        dataSource=new OkHttpDataSource.Factory(media).setUserAgent(TubeNetwork.AGENT);
                        sources=streams.sources(dataSource);
                        captionTracks=Collections.unmodifiableList(streams.subtitleTracks);
                        current=streams.details;
                        listener.resolved(current,streams.related);
                        sourceIndex=0;
                        prepare();
                    }catch(RuntimeException | LinkageError error){attempt(R.string.yt_formats,0);}
                });
            }catch(Exception | LinkageError error){
                if(session!=null)cancel(session);
                int reason=error instanceof SignInConfirmNotBotException || error instanceof ReCaptchaException
                        ? R.string.yt_verification : error instanceof ContentNotAvailableException
                        ? R.string.yt_restricted : error instanceof ContentNotSupportedException
                        ? R.string.yt_formats : R.string.yt_resolve_failed;
                main.post(()->{
                    if(token!=generation)return;
                    if(reason==R.string.yt_verification || reason==R.string.yt_restricted || error instanceof LinkageError)
                        routeIndex=routes.size();
                    if(error instanceof java.io.IOException && !IptvNetwork.DIRECT.equals(selected))
                        network.history.failure(selected);
                    attempt(reason,0);
                });
            }
        });
    }

    private void prepare(){
        releasePlayer();
        firstFrame=false;
        showLoading(activity.getString(R.string.yt_buffering),true);
        main.removeCallbacks(timeout);
        main.postDelayed(timeout,25000);
        ExoPlayer exo=new ExoPlayer.Builder(activity,
                new DefaultRenderersFactory(activity).setEnableDecoderFallback(true))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSource)).build();
        player=exo;
        view.setPlayer(exo);
        exo.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),true);
        int limit=prefs.getInt("video_limit",0);
        String audio=prefs.getString("audio_pref","");
        TubeDualSubtitles.Preference primaryPref=loadPrimaryPreference();
        boolean hasExternalCaptions=!captionTracks.isEmpty();
        // 点播双字幕在 onTracksChanged 时按偏好精确恢复；无外部 VTT 的直播流沿用单字幕语言偏好
        boolean disableInitialText=hasExternalCaptions || primaryPref==null || primaryPref.disabled();
        String initialTextLang=!disableInitialText && !primaryPref.language().isEmpty()
                ? primaryPref.language() : null;
        dualSubtitlesRestored=false;
        exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
                .setPreferredAudioLanguage(audio.isEmpty()?null:audio)
                .setPreferredTextLanguage(initialTextLang)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,disableInitialText)
                .setMaxVideoSize(Integer.MAX_VALUE,limit==0?Integer.MAX_VALUE:limit).build());
        exo.addListener(new Player.Listener(){
            @Override public void onRenderedFirstFrame(){
                if(exo!=player || firstFrame)return;
                firstFrame=true;
                listener.firstFrame();
                hideLoading();
                if(!IptvNetwork.DIRECT.equals(route))
                    network.history.success(TubeLibrary.FEED,route,(int)(SystemClock.elapsedRealtime()-started));
            }
            @Override public void onTracksChanged(Tracks tracks){
                if(exo!=player || dualSubtitlesRestored || captionTracks.isEmpty())return;
                boolean hasText=false;
                for(Tracks.Group group:tracks.getGroups()){
                    if(group.getType()==C.TRACK_TYPE_TEXT && group.length>0){hasText=true;break;}
                }
                if(!hasText)return;
                dualSubtitlesRestored=true;
                restoreDualSubtitles(exo,tracks);
            }
            @Override public void onPlaybackStateChanged(int state){
                if(exo!=player)return;
                main.removeCallbacks(timeout);
                if(state==Player.STATE_BUFFERING){
                    showLoading(activity.getString(R.string.yt_buffering),!firstFrame);
                    main.postDelayed(timeout,25000);
                }else if(state==Player.STATE_READY){
                    hideLoading();
                    report();
                    syncSecondarySubtitle();
                }else if(state==Player.STATE_ENDED){
                    hideLoading();
                    main.removeCallbacks(tick);
                    main.removeCallbacks(secondaryTick);
                    main.post(()->{if(exo==player)listener.ended(current);});
                }
            }
            @Override public void onCues(CueGroup cueGroup){
                if(exo!=player || subtitleOverlay==null)return;
                subtitleOverlay.setCues(cueGroup.cues);
            }
            @Override public void onIsPlayingChanged(boolean playing){
                if(exo==player && exo.getPlaybackState()!=Player.STATE_ENDED){
                    report();
                    syncSecondarySubtitle();
                }
            }
            @Override public void onPlayerError(PlaybackException error){
                main.post(()->{if(player==exo)retry(error.errorCode);});
            }
        });
        exo.setMediaSource(sources.get(sourceIndex));
        if(!current.live() && resumeMs>0)exo.seekTo(resumeMs);
        if(!current.live())exo.setPlaybackSpeed(speed);
        exo.setPlayWhenReady(autoplay);
        exo.prepare();
    }

    private void retry(int error){
        if(current==null)return;
        savePosition();
        // Signed media URLs can expire during a long pause. Refresh once, even on direct/fixed routes.
        if(firstFrame && player!=null && !refreshed && error==PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS){
            refreshed=true;
            routeIndex--;
            attempt(R.string.yt_failed,error);
            return;
        }
        if(++sourceIndex<sources.size()){
            try {prepare();return;}catch(RuntimeException ignored){ }
        }
        if(route!=null && !IptvNetwork.DIRECT.equals(route))network.history.failure(route);
        attempt(R.string.yt_failed,error);
    }

    private void report(){
        main.removeCallbacks(tick);
        if(player==null || current==null)return;
        savePosition();
        listener.state(current,player.isPlaying(),(int)(resumeMs/1000),
                (int)(Math.max(0,player.getDuration())/1000));
        if(player!=null && player.isPlaying())main.postDelayed(tick,1000);
    }

    private void savePosition(){
        if(player!=null && !current.live() && (firstFrame || player.getCurrentPosition()>0))
            resumeMs=player.getCurrentPosition();
    }

    void reconnect(){
        if(current==null)return;
        savePosition();
        resolve();
    }

    void subtitleClearance(int panelHeight){
        if(subtitleOverlay!=null)subtitleOverlay.setPanelHeight(panelHeight);
    }

    boolean usingBridge(){return current!=null && route!=null && !IptvNetwork.DIRECT.equals(route);}
    String route(){return route;}
    boolean playing(){return player!=null && player.isPlaying();}
    boolean paused(){return !autoplay;}
    boolean available(){return player!=null;}
    float speed(){return speed;}
    /** 返回当前生效的视频分辨率标签（如 1080p），未就绪时返回空串。 */
    String qualityLabel(){
        if(player==null)return "";
        androidx.media3.common.Format f=player.getVideoFormat();
        if(f==null || f.height<=0)return "";
        return f.height+"p"+(f.frameRate>35?" "+Math.round(f.frameRate)+"fps":"");
    }
    void toggle(){if(autoplay)pause();else play();}
    void play(){autoplay=true;if(player!=null){if(player.getPlaybackState()==Player.STATE_ENDED)player.seekTo(0);player.play();}}
    void pause(){autoplay=false;if(player!=null)player.pause();}
    void rate(float rate){speed=rate;if(player!=null)player.setPlaybackSpeed(rate);}
    void seek(int delta){
        if(current==null || current.live())return;
        savePosition();
        resumeMs=Math.max(0,resumeMs+delta*1000L);
        if(player!=null){
            long length=player.getDuration();
            if(length>0)resumeMs=Math.min(length,resumeMs);
            player.seekTo(resumeMs);
            report();
            syncSecondarySubtitle();
        }
    }

    ExoPlayer activePlayer(){return player;}
    List<TubeDualSubtitles.Track> captionTracks(){return captionTracks;}
    String secondaryTrackId(){return secondaryTrackId;}

    /** 返回当前生效主字幕轨道对应的元数据 ID（无主字幕或直播内嵌字幕时返回空串）。 */
    String primaryTrackId(){
        if(player==null)return "";
        for(Tracks.Group group:player.getCurrentTracks().getGroups()){
            if(group.getType()!=C.TRACK_TYPE_TEXT)continue;
            for(int i=0;i<group.length;i++){
                if(!group.isTrackSelected(i))continue;
                TubeDualSubtitles.Track matched=findCaptionTrack(group.getTrackFormat(i));
                if(matched!=null)return matched.id();
                Format f=group.getTrackFormat(i);
                return f.id!=null?f.id:"";
            }
        }
        return "";
    }

    /** 返回当前主字幕显示名称，关闭时返回空串。 */
    String primarySubtitleLabel(){
        if(player==null)return "";
        if(player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))return "";
        for(Tracks.Group group:player.getCurrentTracks().getGroups()){
            if(group.getType()!=C.TRACK_TYPE_TEXT)continue;
            for(int i=0;i<group.length;i++){
                if(!group.isTrackSelected(i))continue;
                Format f=group.getTrackFormat(i);
                if(f.label!=null && !f.label.isEmpty())return f.label;
                if(f.language!=null && !f.language.isEmpty())return f.language;
                return activity.getString(R.string.ip_auto);
            }
        }
        return "";
    }

    /** 返回当前次字幕显示名称，关闭时返回空串。 */
    String secondarySubtitleLabel(){
        return secondaryTrackLabel;
    }

    /** 返回右侧播放设置面板上的双字幕摘要文案。 */
    String subtitleSummary(){
        String primary=primarySubtitleLabel();
        String secondary=secondarySubtitleLabel();
        if(!primary.isEmpty() && !secondary.isEmpty())return primary+" + "+secondary;
        if(!primary.isEmpty())return primary;
        if(!secondary.isEmpty())return activity.getString(R.string.yt_sub_secondary_only,secondary);
        return activity.getString(R.string.subtitle_off);
    }

    /** 手动选中主字幕；若与当前次字幕相同，自动关闭次字幕避免重复显示。 */
    void selectPrimarySubtitle(Tracks.Group group,int trackIndex){
        if(player==null)return;
        Format format=group.getTrackFormat(trackIndex);
        TrackSelectionOverride override=new TrackSelectionOverride(group.getMediaTrackGroup(),trackIndex);
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,false)
                .setOverrideForType(override).build());
        TubeDualSubtitles.Track meta=findCaptionTrack(format);
        if(meta!=null){
            savePrimaryPreference(TubeDualSubtitles.Preference.fromTrack(meta));
            if(meta.id().equals(secondaryTrackId)){
                clearSecondarySubtitle(true);
            }
        }else{
            String lang=format.language==null?"":format.language;
            savePrimaryPreference(lang.isEmpty()
                    ? TubeDualSubtitles.Preference.off()
                    : new TubeDualSubtitles.Preference(false,lang,false,false));
        }
    }

    /** 手动关闭主字幕并持久化偏好。 */
    void disablePrimarySubtitle(){
        if(player!=null){
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true).build());
        }
        if(subtitleOverlay!=null)subtitleOverlay.setCues(Collections.emptyList());
        savePrimaryPreference(TubeDualSubtitles.Preference.off());
    }

    /** 手动选中次字幕；若与当前主字幕相同，自动关闭主字幕避免重复显示。 */
    void selectSecondarySubtitle(TubeDualSubtitles.Track track){
        if(player==null || track==null)return;
        if(track.id().equals(primaryTrackId())){
            disablePrimarySubtitle();
        }
        saveSecondaryPreference(TubeDualSubtitles.Preference.fromTrack(track));
        loadSecondaryTrack(track,true);
    }

    /** 手动关闭次字幕并持久化偏好。 */
    void disableSecondarySubtitle(){
        clearSecondarySubtitle(true);
    }

    /** 一键关闭主字幕和次字幕。 */
    void disableAllSubtitles(){
        disablePrimarySubtitle();
        clearSecondarySubtitle(true);
    }

    int subtitleScalePercent(){
        return TubeSubtitles.clampScale(prefs.getInt(PREF_SUB_SCALE,TubeSubtitles.DEFAULT_SCALE_PERCENT));
    }

    void setSubtitleScalePercent(int percent){
        int clamped=TubeSubtitles.clampScale(percent);
        prefs.edit().putInt(PREF_SUB_SCALE,clamped).apply();
        if(subtitleOverlay!=null)subtitleOverlay.setScalePercent(clamped);
    }

    int subtitleBottomPercent(){
        return TubeSubtitles.clampBottom(prefs.getInt(PREF_SUB_BOTTOM,TubeSubtitles.DEFAULT_BOTTOM_PERCENT));
    }

    void setSubtitleBottomPercent(int percent){
        int clamped=TubeSubtitles.clampBottom(percent);
        prefs.edit().putInt(PREF_SUB_BOTTOM,clamped).apply();
        if(subtitleOverlay!=null)subtitleOverlay.setBottomPercent(clamped);
    }

    void setSubtitlePreview(boolean enabled){
        if(subtitleOverlay==null)return;
        subtitleOverlay.setPreview(
                enabled,
                activity.getString(R.string.yt_sub_preview_primary),
                activity.getString(R.string.yt_sub_preview_secondary)
        );
    }

    private void applySubtitleStyle(){
        if(subtitleOverlay==null)return;
        subtitleOverlay.setScalePercent(subtitleScalePercent());
        subtitleOverlay.setBottomPercent(subtitleBottomPercent());
    }

    private TubeDualSubtitles.Preference loadPrimaryPreference(){
        String raw=prefs.getString(PREF_SUB_PRIMARY,null);
        if(raw!=null)return TubeDualSubtitles.decode(raw);
        // 兼容升级前保存在 text_pref 的单字幕语言设置
        String legacy=prefs.getString("text_pref","");
        return TubeDualSubtitles.decode(legacy);
    }

    private TubeDualSubtitles.Preference loadSecondaryPreference(){
        return TubeDualSubtitles.decode(prefs.getString(PREF_SUB_SECONDARY,"off"));
    }

    private void savePrimaryPreference(TubeDualSubtitles.Preference pref){
        prefs.edit().putString(PREF_SUB_PRIMARY,TubeDualSubtitles.encode(pref)).apply();
    }

    private void saveSecondaryPreference(TubeDualSubtitles.Preference pref){
        prefs.edit().putString(PREF_SUB_SECONDARY,TubeDualSubtitles.encode(pref)).apply();
    }

    private void restoreDualSubtitles(ExoPlayer exo,Tracks tracks){
        TubeDualSubtitles.Preference primaryPref=loadPrimaryPreference();
        TubeDualSubtitles.Track primaryMatch=TubeDualSubtitles.match(primaryPref,captionTracks,"");
        String appliedPrimaryId="";
        if(primaryMatch!=null){
            TrackSelectionOverride override=findTextOverride(tracks,primaryMatch);
            if(override!=null){
                appliedPrimaryId=primaryMatch.id();
                exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,false)
                        .setOverrideForType(override).build());
            }
        }
        TubeDualSubtitles.Preference secondaryPref=loadSecondaryPreference();
        TubeDualSubtitles.Track secondaryMatch=TubeDualSubtitles.match(
                secondaryPref,captionTracks,appliedPrimaryId);
        if(secondaryMatch!=null){
            loadSecondaryTrack(secondaryMatch,false);
        }
    }

    private TubeDualSubtitles.Track findCaptionTrack(Format format){
        if(format==null || captionTracks.isEmpty())return null;
        if(format.id!=null && !format.id.isEmpty()){
            for(TubeDualSubtitles.Track track:captionTracks){
                if(format.id.equals(track.id()))return track;
            }
        }
        String normLang=TubeDualSubtitles.normalizeLanguage(format.language);
        for(TubeDualSubtitles.Track track:captionTracks){
            if(format.label!=null && format.label.equals(track.label())
                    && normLang.equals(TubeDualSubtitles.normalizeLanguage(track.language()))){
                return track;
            }
        }
        return null;
    }

    private static TrackSelectionOverride findTextOverride(Tracks tracks,TubeDualSubtitles.Track target){
        String normLang=TubeDualSubtitles.normalizeLanguage(target.language());
        TrackSelectionOverride fallback=null;
        for(Tracks.Group group:tracks.getGroups()){
            if(group.getType()!=C.TRACK_TYPE_TEXT)continue;
            for(int i=0;i<group.length;i++){
                if(!group.isTrackSupported(i))continue;
                Format f=group.getTrackFormat(i);
                if(target.id().equals(f.id)){
                    return new TrackSelectionOverride(group.getMediaTrackGroup(),i);
                }
                if(fallback==null && target.label().equals(f.label)
                        && normLang.equals(TubeDualSubtitles.normalizeLanguage(f.language))){
                    fallback=new TrackSelectionOverride(group.getMediaTrackGroup(),i);
                }
            }
        }
        return fallback;
    }

    private void loadSecondaryTrack(TubeDualSubtitles.Track track,boolean notifyOnError){
        clearSecondarySubtitle(false);
        if(track==null || track.url().isEmpty() || mediaClient==null)return;
        HttpUrl parsedUrl=HttpUrl.parse(track.url());
        if(parsedUrl==null || !TubeNetwork.allowed(parsedUrl))return;

        int token=generation;
        int secToken=secondaryGeneration;
        secondaryTrackId=track.id();
        secondaryTrackLabel=track.label();
        // 预留足够时间给 TubeCaptionCache 内部退避重试（最多 4 次尝试）
        OkHttpClient fetchClient=mediaClient.newBuilder().callTimeout(25,TimeUnit.SECONDS).build();

        secondaryPending=subtitleWorker.submit(()->{
            TubeWebVtt parsed=TubeWebVtt.EMPTY;
            boolean ok=false;
            Request req=new Request.Builder()
                    .url(parsedUrl)
                    .header("User-Agent",TubeNetwork.AGENT)
                    .build();
            try(Response resp=fetchClient.newCall(req).execute()){
                if(resp.isSuccessful() && TubeNetwork.allowed(resp.request().url())){
                    ResponseBody body=resp.body();
                    if(body!=null){
                        String text=body.string();
                        String trimmed=text.startsWith("\uFEFF")?text.substring(1):text;
                        if(trimmed.startsWith("WEBVTT")){
                            parsed=TubeWebVtt.parse(text);
                            ok=true;
                        }
                    }
                }
            }catch(IOException | RuntimeException ignored){ }

            TubeWebVtt finalVtt=parsed;
            boolean succeeded=ok;
            main.post(()->{
                if(token!=generation || secToken!=secondaryGeneration || player==null)return;
                if(!succeeded){
                    secondaryTrackId="";
                    secondaryTrackLabel="";
                    secondaryVtt=TubeWebVtt.EMPTY;
                    if(subtitleOverlay!=null)subtitleOverlay.setSecondaryText("");
                    if(notifyOnError){
                        android.widget.Toast.makeText(activity,R.string.yt_sub_secondary_failed,
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                    return;
                }
                secondaryVtt=finalVtt;
                syncSecondarySubtitle();
            });
        });
    }

    private void clearSecondarySubtitle(boolean saveOff){
        main.removeCallbacks(secondaryTick);
        secondaryGeneration++;
        if(secondaryPending!=null){
            secondaryPending.cancel(true);
            secondaryPending=null;
        }
        secondaryTrackId="";
        secondaryTrackLabel="";
        secondaryVtt=TubeWebVtt.EMPTY;
        if(subtitleOverlay!=null)subtitleOverlay.setSecondaryText("");
        if(saveOff)saveSecondaryPreference(TubeDualSubtitles.Preference.off());
    }

    private void syncSecondarySubtitle(){
        main.removeCallbacks(secondaryTick);
        if(player==null || subtitleOverlay==null || secondaryVtt.isEmpty()){
            if(subtitleOverlay!=null)subtitleOverlay.setSecondaryText("");
            return;
        }
        long pos=Math.max(0L,player.getCurrentPosition());
        subtitleOverlay.setSecondaryText(secondaryVtt.textAt(pos));
        if(player.isPlaying()){
            main.postDelayed(secondaryTick,SECONDARY_SYNC_MS);
        }
    }

    String trackSummary(int type){
        if(type==C.TRACK_TYPE_TEXT)return subtitleSummary();
        if(player==null)return "";
        for(var group:player.getCurrentTracks().getGroups()){
            if(group.getType()!=type)continue;
            for(int i=0;i<group.length;i++){
                if(!group.isTrackSelected(i))continue;
                var format=group.getTrackFormat(i);
                if(format.label!=null && !format.label.isEmpty())return format.label;
                if(format.language!=null)return format.language;
                return activity.getString(R.string.ip_auto);
            }
        }
        return activity.getString(R.string.ip_auto);
    }

    Dialog tracks(int type,int title,Runnable onBack){
        if(player==null)return null;
        return TubeTracks.show(activity,player,type,title,()->player,onBack);
    }

    Dialog subtitleMenu(Consumer<Dialog> onDialogChanged,Runnable onBack){
        if(player==null)return null;
        return TubeTracks.showSubtitles(activity,this,onDialogChanged,onBack);
    }

    private void releasePlayer(){
        main.removeCallbacks(tick);
        main.removeCallbacks(secondaryTick);
        main.removeCallbacks(timeout);
        clearSecondarySubtitle(false);
        ExoPlayer old=player;
        player=null;
        if(subtitleOverlay!=null)subtitleOverlay.clear();
        if(old!=null){view.setPlayer(null);old.release();}
    }
    private static void cancel(OkHttpClient session){
        session.dispatcher().cancelAll();
        // 关闭 HTTPS 连接会发送 TLS close_notify，必须在后台线程执行避免 NetworkOnMainThreadException
        session.dispatcher().executorService().execute(() -> {
            try { session.connectionPool().evictAll(); } catch (Throwable ignored) {}
        });
    }
    private void releaseAttempt(){
        generation++;
        if(pending!=null)pending.cancel(true);
        OkHttpClient old=client;
        client=null;
        if(old!=null)cancel(old);
        releasePlayer();
        mediaClient=null;
        dataSource=null;
        sources=Collections.emptyList();
        captionTracks=Collections.emptyList();
        sourceIndex=0;
        route=null;
    }
    void stop(){
        releaseAttempt();
        host.removeAllViews();
        host.setVisibility(View.GONE);
        view=null;
        subtitleOverlay=null;
        loadingBox=null;
        current=null;
    }
    void destroy(){stop();worker.shutdownNow();subtitleWorker.shutdownNow();}
}

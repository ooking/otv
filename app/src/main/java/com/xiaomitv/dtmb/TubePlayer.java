package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.SystemClock;
import android.text.Layout;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;

import com.xiaomitv.dtmb.TubeLibrary.Video;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class TubePlayer {
    interface Listener {
        void firstFrame();
        void state(Video video, boolean playing, int seconds, int duration);
        void failed(Video video,int message,int code);
        void ended(Video video);
        void resolved(Video video,List<Video> related);
    }

    private final Activity activity;
    private final Handler main;
    private final FrameLayout host;
    private final Listener listener;
    private final IptvNetwork network;
    private final SharedPreferences prefs;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Runnable tick=this::report;
    private final Runnable timeout=()->retry(PlaybackException.ERROR_CODE_TIMEOUT);
    private PlayerView view;
    private SubtitleView subtitleOverlay;
    private OtvLoading loadingBox;
    private ExoPlayer player;
    private Video current;
    private OkHttpDataSource.Factory dataSource;
    private List<MediaSource> sources=Collections.emptyList();
    private List<String> routes=Collections.emptyList();
    private String route;
    private int routeIndex, sourceIndex;
    private long started, resumeMs;
    private volatile int generation;
    private Future<?> pending;
    private volatile OkHttpClient client;
    private boolean firstFrame, autoplay, refreshed;
    private float speed=1;
    private static final float SUBTITLE_BOTTOM = 0.075f;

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

        // 独立影院字幕层：通过 onCues 清洗坐标后强制底部居中并保留安全边距
        subtitleOverlay=new SubtitleView(activity);
        subtitleOverlay.setFocusable(false);
        subtitleOverlay.setApplyEmbeddedStyles(false);
        subtitleOverlay.setApplyEmbeddedFontSizes(false);
        subtitleOverlay.setStyle(new CaptionStyleCompat(
                Color.WHITE,
                0xa8080a10,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                Color.BLACK,
                Typeface.create("sans-serif-medium",Typeface.NORMAL)));
        subtitleOverlay.setFractionalTextSize(0.044f);
        subtitleOverlay.setBottomPaddingFraction(SUBTITLE_BOTTOM);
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
                        OkHttpClient media=transport.newBuilder().callTimeout(0,TimeUnit.SECONDS).build();
                        dataSource=new OkHttpDataSource.Factory(media).setUserAgent(TubeNetwork.AGENT);
                        sources=streams.sources(dataSource);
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
        String text=prefs.getString("text_pref","");
        exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
                .setPreferredAudioLanguage(audio.isEmpty()?null:audio)
                .setPreferredTextLanguage(text.isEmpty() || text.equals("off")?null:text)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,text.equals("off"))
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
            @Override public void onPlaybackStateChanged(int state){
                if(exo!=player)return;
                main.removeCallbacks(timeout);
                if(state==Player.STATE_BUFFERING){
                    showLoading(activity.getString(R.string.yt_buffering),!firstFrame);
                    main.postDelayed(timeout,25000);
                }else if(state==Player.STATE_READY){
                    hideLoading();
                    report();
                }else if(state==Player.STATE_ENDED){
                    hideLoading();
                    main.removeCallbacks(tick);
                    main.post(()->{if(exo==player)listener.ended(current);});
                }
            }
            @Override public void onCues(CueGroup cueGroup){
                if(exo!=player || subtitleOverlay==null)return;
                subtitleOverlay.setCues(cleanCues(cueGroup.cues));
            }
            @Override public void onIsPlayingChanged(boolean playing){
                if(exo==player && exo.getPlaybackState()!=Player.STATE_ENDED)report();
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

    /** 剥离 YouTube VTT 字幕自带的左下角偏移与左对齐属性，合并去重后重建为正下方居中 Cue。 */
    private static List<Cue> cleanCues(List<Cue> raw){
        if(raw==null || raw.isEmpty())return Collections.emptyList();
        java.util.LinkedHashSet<String> lines=new java.util.LinkedHashSet<>();
        for(Cue cue:raw){
            if(cue==null || cue.text==null)continue;
            for(String part:cue.text.toString().split("\\r?\\n")){
                String trimmed=part.trim();
                if(!trimmed.isEmpty())lines.add(trimmed);
            }
        }
        if(lines.isEmpty())return Collections.emptyList();
        String joined=String.join("\n",lines);
        return Collections.singletonList(new Cue.Builder()
                .setText(joined)
                .setTextAlignment(Layout.Alignment.ALIGN_CENTER)
                .build());
    }

    // 仅移动字幕基线，保持视频表面和字幕字号不变。
    void subtitleClearance(int panelHeight){
        if(subtitleOverlay==null)return;
        int height=host.getHeight();
        if(height<=0)height=activity.getResources().getDisplayMetrics().heightPixels;
        float fraction=panelHeight>0 && height>0
                ?Math.min(0.75f,panelHeight/(float)height+0.025f)
                :SUBTITLE_BOTTOM;
        subtitleOverlay.setBottomPaddingFraction(fraction);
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
        }
    }
    String trackSummary(int type){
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
        return activity.getString(type==C.TRACK_TYPE_TEXT?R.string.subtitle_off:R.string.ip_auto);
    }

    Dialog tracks(int type,int title,Runnable onBack){
        if(player==null)return null;
        return TubeTracks.show(activity,player,type,title,()->player,onBack);
    }

    private void releasePlayer(){
        main.removeCallbacks(tick);
        main.removeCallbacks(timeout);
        ExoPlayer old=player;
        player=null;
        if(subtitleOverlay!=null)subtitleOverlay.setCues(Collections.emptyList());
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
        dataSource=null;
        sources=Collections.emptyList();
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
    void destroy(){stop();worker.shutdownNow();}
}

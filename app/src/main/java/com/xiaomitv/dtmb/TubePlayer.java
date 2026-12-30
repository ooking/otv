package com.xiaomitv.dtmb;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ProgressBar;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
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
    private ProgressBar spinner;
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
    private int bottom;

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
        host.addView(view,new FrameLayout.LayoutParams(-1,-1));
        spinner=new ProgressBar(activity);
        host.addView(spinner,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        host.setVisibility(View.VISIBLE);
        resolve();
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
            spinner.setVisibility(View.GONE);
            main.post(()->{if(token==generation)listener.failed(video,message,lastError);});
            return;
        }
        route=routes.get(routeIndex++);
        String selected=route;
        started=SystemClock.elapsedRealtime();
        spinner.setVisibility(View.VISIBLE);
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
        spinner.setVisibility(View.VISIBLE);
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
                spinner.setVisibility(View.GONE);
                if(!IptvNetwork.DIRECT.equals(route))
                    network.history.success(TubeLibrary.FEED,route,(int)(SystemClock.elapsedRealtime()-started));
            }
            @Override public void onPlaybackStateChanged(int state){
                if(exo!=player)return;
                main.removeCallbacks(timeout);
                if(state==Player.STATE_BUFFERING){
                    spinner.setVisibility(View.VISIBLE);
                    main.postDelayed(timeout,25000);
                }else if(state==Player.STATE_READY){
                    spinner.setVisibility(View.GONE);
                    report();
                }else if(state==Player.STATE_ENDED){
                    main.removeCallbacks(tick);
                    main.post(()->{if(exo==player)listener.ended(current);});
                }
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

    void inset(int pixels){
        bottom=pixels;
        if(view==null)return;
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER_HORIZONTAL|Gravity.TOP);
        lp.bottomMargin=bottom;
        view.setLayoutParams(lp);
    }

    boolean usingBridge(){return current!=null && route!=null && !IptvNetwork.DIRECT.equals(route);}
    String route(){return route;}
    boolean playing(){return player!=null && player.isPlaying();}
    boolean available(){return player!=null;}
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
    void tracks(int type,int title){
        if(player!=null)TubeTracks.show(activity,player,type,title,()->player);
    }

    private void releasePlayer(){
        main.removeCallbacks(tick);
        main.removeCallbacks(timeout);
        ExoPlayer old=player;
        player=null;
        if(old!=null){view.setPlayer(null);old.release();}
    }
    private static void cancel(OkHttpClient session){
        session.dispatcher().cancelAll();
        session.connectionPool().evictAll();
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
        spinner=null;
        current=null;
    }
    void destroy(){stop();worker.shutdownNow();}
}

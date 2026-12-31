package com.xiaomitv.dtmb;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.xiaomitv.dtmb.TubeLibrary.Video;
import java.util.Locale;

/** 电视端播放控制栏与轻量级操作反馈 HUD（底部半透明渐变叠加，不挤压视频画面）。 */
final class TubeControls {
    private final Activity activity;
    private final TvStyle style;
    private final FrameLayout host;
    private final TubePlayer player;
    private final Runnable dismissStrip=this::hide;
    private final Runnable dismissHud=this::hideHud;
    private LinearLayout strip;
    private ImageButton toggle;
    private TextView caption;
    private ProgressBar progress;
    private TextView time, meta;
    private boolean playingNow=true;
    private int toggleLabel;
    private Video shownVideo;

    // 轻量级快进/暂停即时反馈浮层（不抢占焦点，2.2 秒自动消失）
    private LinearLayout hud;
    private TextView hudBadge, hudTime;
    private ProgressBar hudBar;

    TubeControls(Activity activity,TvScreen screen,TubePlayer player){
        this.activity=activity;
        this.style=screen.style;
        this.host=screen.tubeOverlay;
        this.player=player;
    }

    boolean visible(){return strip!=null;}

    void show(Video video,Runnable previous,Runnable next,Runnable more,Runnable options){
        hideHud();
        shownVideo=video;
        if(visible()){
            resetTimer();
            return;
        }
        strip=new LinearLayout(activity);
        strip.setOrientation(LinearLayout.VERTICAL);
        strip.setBackground(style.bottomScrim());
        strip.setPadding(style.insetX(),style.dp(28),style.insetX(),style.dp(14));

        // 顶部标题与时间行
        LinearLayout head=new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=style.text(17,TvStyle.TEXT,true);
        title.setText(video.title());
        style.trim(title,1);
        head.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        time=style.text(14,TvStyle.TEXT,true);
        time.setFontFeatureSettings("tnum");
        time.setPadding(style.dp(12),0,0,0);
        head.addView(time);
        strip.addView(head);

        // 作者与当前状态摘要行（画质 / 倍速 / 暂停态）
        meta=style.text(12,TvStyle.MUTED,false);
        style.trim(meta,1);
        LinearLayout.LayoutParams metaLp=new LinearLayout.LayoutParams(-1,-2);
        metaLp.topMargin=style.dp(3);
        metaLp.bottomMargin=style.dp(6);
        strip.addView(meta,metaLp);

        // 播放进度条
        progress=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(Color.rgb(252,30,66)));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x44ffffff));
        progress.setVisibility(video.live()?View.INVISIBLE:View.VISIBLE);
        strip.addView(progress,new LinearLayout.LayoutParams(-1,style.dp(10)));

        // 左右两组等宽，队列首尾和直播都让播放键保持在画面中线。
        LinearLayout buttons=row(Gravity.CENTER);
        LinearLayout left=row(Gravity.END);
        LinearLayout right=row(Gravity.START);
        buttons.addView(left,new LinearLayout.LayoutParams(0,-2,1));
        left.addView(action(R.string.yt_options,R.drawable.ic_yt_more,more));
        if(previous!=null)left.addView(action(R.string.yt_prev,R.drawable.ic_yt_prev,previous));
        if(!video.live())left.addView(action(R.string.yt_rewind,R.drawable.ic_yt_rewind,()->player.seek(-10)));
        toggle=action(R.string.yt_toggle,R.drawable.ic_yt_play,()->{
            player.toggle();
            // 缓冲时切换暂停状态不一定触发 onIsPlayingChanged。
            updateToggle();
            resetTimer();
        });
        buttons.addView(toggle);
        if(!video.live())right.addView(action(R.string.yt_forward,R.drawable.ic_yt_forward,()->player.seek(10)));
        if(next!=null)right.addView(action(R.string.yt_next,R.drawable.ic_yt_next,next));
        right.addView(action(R.string.options_title,R.drawable.ic_settings,options));
        buttons.addView(right,new LinearLayout.LayoutParams(0,-2,1));
        strip.addView(buttons,new LinearLayout.LayoutParams(-1,style.dp(72)));

        caption=style.text(13,TvStyle.TEXT,true);
        caption.setGravity(Gravity.CENTER);
        strip.addView(caption,new LinearLayout.LayoutParams(-1,style.dp(22)));
        TextView hint=style.text(11,TvStyle.MUTED,false);
        hint.setGravity(Gravity.CENTER);
        hint.setText(R.string.yt_hint_player);
        strip.addView(hint);

        host.addView(strip,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        toggle.requestFocus();
        resetTimer();
    }

    private LinearLayout row(int gravity){
        LinearLayout row=new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL|gravity);
        row.setClipChildren(false);
        return row;
    }

    private ImageButton action(int label,int icon,Runnable task){
        ImageButton button=new ImageButton(activity);
        boolean primary=label==R.string.yt_toggle;
        int size=style.dp(primary?58:44);
        int padding=style.dp(primary?13:10);
        style.capsuleSurface(button);
        button.setPadding(padding,padding,padding,padding);
        button.setImageResource(icon);
        button.setImageTintList(style.focusText(TvStyle.TEXT));
        button.setContentDescription(activity.getString(label));
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setOnClickListener(v->task.run());
        button.setOnFocusChangeListener((v,focused)->{
            if(focused)caption.setText(v.getContentDescription());
        });
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(size,size);
        lp.leftMargin=lp.rightMargin=style.dp(5);
        button.setLayoutParams(lp);
        return button;
    }

    static String time(int seconds){
        int safe=Math.max(0,seconds);
        int h=safe/3600, m=(safe%3600)/60, s=safe%60;
        if(h>0)return String.format(Locale.ROOT,"%d:%02d:%02d",h,m,s);
        return String.format(Locale.ROOT,"%d:%02d",m,s);
    }

    void update(boolean playing,int elapsed,int length,boolean live){
        boolean changed=playingNow!=playing;
        playingNow=playing;
        if(!visible())return;
        if(updateToggle())changed=true;
        time.setText(live?activity.getString(R.string.yt_live):time(elapsed)+" / "+time(length));
        progress.setMax(Math.max(length,1));
        progress.setProgress(elapsed);
        if(meta!=null){
            StringBuilder sb=new StringBuilder();
            if(shownVideo!=null && !shownVideo.author().isEmpty())sb.append(shownVideo.author());
            String quality=player.qualityLabel();
            if(!quality.isEmpty()){
                if(sb.length()>0)sb.append("  ·  ");
                sb.append(quality);
            }
            if(!live && Math.abs(player.speed()-1f)>0.01f){
                if(sb.length()>0)sb.append("  ·  ");
                sb.append(formatSpeed(player.speed()));
            }
            if(!playing && player.paused()){
                if(sb.length()>0)sb.append("  ·  ");
                sb.append(activity.getString(R.string.yt_paused));
            }
            meta.setText(sb.toString());
        }
        // 暂停态保持控制栏常驻，恢复播放后重新计时自动隐藏
        if(!playing && player.paused())host.removeCallbacks(dismissStrip);
        else if(changed)resetTimer();
    }

    private boolean updateToggle(){
        boolean paused=player.paused();
        int label=paused?R.string.yt_play:R.string.yt_pause;
        if(toggleLabel==label)return false;
        toggleLabel=label;
        toggle.setImageResource(paused?R.drawable.ic_yt_play:R.drawable.ic_yt_pause);
        toggle.setContentDescription(activity.getString(label));
        if(toggle.hasFocus())caption.setText(toggle.getContentDescription());
        return true;
    }

    static String formatSpeed(float rate){
        return rate==Math.floor(rate)?((int)rate)+"×":rate+"×";
    }

    /** 盲操快进/快退时的轻量 HUD：展示步进秒数、当前/总时长与迷你进度条。 */
    void flashSeek(int delta,int elapsed,int length){
        if(visible()){
            update(playingNow,elapsed,length,false);
            resetTimer();
            return;
        }
        ensureHud();
        hudBadge.setText((delta>0?"+":"−")+Math.abs(delta)+"s");
        hudTime.setText(time(elapsed)+" / "+time(length));
        hudTime.setVisibility(View.VISIBLE);
        hudBar.setVisibility(View.VISIBLE);
        hudBar.setMax(Math.max(length,1));
        hudBar.setProgress(elapsed);
        scheduleHudHide(2200);
    }

    /** 盲操状态胶囊提示（如“继续播放”、“直播不支持快进或快退”）。 */
    void flashMessage(String text){
        if(visible())return;
        ensureHud();
        hudBadge.setText(text);
        hudTime.setVisibility(View.GONE);
        hudBar.setVisibility(View.GONE);
        scheduleHudHide(1800);
    }

    private void ensureHud(){
        if(hud!=null)return;
        hud=new LinearLayout(activity);
        hud.setOrientation(LinearLayout.VERTICAL);
        hud.setGravity(Gravity.CENTER_HORIZONTAL);
        hud.setBackground(style.glassSurface());
        hud.setPadding(style.dp(20),style.dp(12),style.dp(20),style.dp(12));
        hud.setFocusable(false);

        LinearLayout top=new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        hudBadge=style.text(16,TvStyle.TEXT,true);
        hudBadge.setFontFeatureSettings("tnum");
        top.addView(hudBadge);
        hudTime=style.text(14,TvStyle.MUTED,true);
        hudTime.setFontFeatureSettings("tnum");
        hudTime.setPadding(style.dp(12),0,0,0);
        top.addView(hudTime);
        hud.addView(top);

        hudBar=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        hudBar.setProgressTintList(ColorStateList.valueOf(Color.rgb(252,30,66)));
        hudBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x44ffffff));
        LinearLayout.LayoutParams barLp=new LinearLayout.LayoutParams(style.dp(260),style.dp(6));
        barLp.topMargin=style.dp(8);
        hud.addView(hudBar,barLp);

        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin=style.dp(42);
        host.addView(hud,lp);
    }

    private void scheduleHudHide(long delayMs){
        host.removeCallbacks(dismissHud);
        host.postDelayed(dismissHud,delayMs);
    }

    void hideHud(){
        host.removeCallbacks(dismissHud);
        if(hud!=null){
            host.removeView(hud);
            hud=null;
            hudBadge=null;
            hudTime=null;
            hudBar=null;
        }
    }

    void resetTimer(){
        if(!visible())return;
        host.removeCallbacks(dismissStrip);
        // 暂停态不自动收起，避免用户误以为卡死
        if(player.paused())return;
        host.postDelayed(dismissStrip,5500);
    }

    void hide(){
        hideHud();
        if(!visible())return;
        host.removeCallbacks(dismissStrip);
        host.removeView(strip);
        strip=null;
        toggle=null;
        toggleLabel=0;
        caption=null;
        progress=null;
        time=null;
        meta=null;
    }
}

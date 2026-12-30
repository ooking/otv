package com.xiaomitv.dtmb;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.xiaomitv.dtmb.TubeLibrary.Video;
import java.util.Locale;

/** Remote transport strip below the Media3 playback surface. */
final class TubeControls {
    private final Activity activity;
    private final TvStyle style;
    private final FrameLayout host;
    private final TubePlayer player;
    private final Runnable dismiss=this::hide;
    private LinearLayout strip;
    private Button toggle;
    private ProgressBar progress;
    private TextView time;

    TubeControls(Activity activity,TvScreen screen,TubePlayer player){
        this.activity=activity;
        this.style=screen.style;
        this.host=screen.tubeOverlay;
        this.player=player;
    }

    boolean visible(){return strip!=null;}

    void show(Video video,Runnable previous,Runnable next,Runnable options){
        if(visible()){resetTimer();return;}
        strip=new LinearLayout(activity);
        strip.setOrientation(LinearLayout.VERTICAL);
        strip.setBackgroundColor(TvStyle.BG_DARK);
        strip.setPadding(style.insetX(),style.dp(9),style.insetX(),style.dp(10));
        LinearLayout head=new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=style.text(15,TvStyle.TEXT,true);
        title.setText(video.title());
        style.trim(title,1);
        head.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        time=style.text(13,TvStyle.MUTED,false);
        head.addView(time);
        strip.addView(head);
        progress=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.rgb(252,30,66)));
        progress.setVisibility(video.live()?View.INVISIBLE:View.VISIBLE);
        strip.addView(progress,new LinearLayout.LayoutParams(-1,style.dp(14)));
        LinearLayout buttons=new LinearLayout(activity);
        buttons.setGravity(Gravity.CENTER);
        if(previous!=null)buttons.addView(action(R.string.yt_prev,previous));
        if(!video.live())buttons.addView(action(R.string.yt_rewind,()->player.seek(-10)));
        toggle=action(R.string.yt_toggle,player::toggle);
        buttons.addView(toggle);
        if(!video.live())buttons.addView(action(R.string.yt_forward,()->player.seek(10)));
        if(next!=null)buttons.addView(action(R.string.yt_next,next));
        buttons.addView(action(R.string.yt_options,options));
        strip.addView(buttons);
        int height=style.dp(100);
        host.addView(strip,new FrameLayout.LayoutParams(-1,height,Gravity.BOTTOM));
        player.inset(height);
        toggle.requestFocus();
        resetTimer();
    }

    private Button action(int label,Runnable task){
        Button b=style.capsuleButton(activity.getString(label),task);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.leftMargin=style.dp(5);
        lp.rightMargin=lp.leftMargin;
        b.setLayoutParams(lp);
        return b;
    }

    private static String time(int seconds){
        return String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60);
    }
    void update(boolean playing,int elapsed,int length,boolean live){
        if(!visible())return;
        toggle.setText(playing?R.string.yt_pause:R.string.yt_play);
        time.setText(live?activity.getString(R.string.yt_live):time(elapsed)+" / "+time(length));
        progress.setMax(Math.max(length,1));
        progress.setProgress(elapsed);
    }

    void resetTimer(){
        if(!visible())return;
        host.removeCallbacks(dismiss);
        host.postDelayed(dismiss,5500);
    }

    void hide(){
        if(!visible())return;
        host.removeCallbacks(dismiss);
        host.removeView(strip);
        strip=null;
        player.inset(0);
    }
}

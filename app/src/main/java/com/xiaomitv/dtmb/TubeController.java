package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import androidx.media3.common.C;
import android.os.Handler;
import android.view.KeyEvent;
import android.view.ViewConfiguration;
import android.widget.Toast;

import com.xiaomitv.dtmb.TubeLibrary.Shelf;
import com.xiaomitv.dtmb.TubeLibrary.Video;
import com.xiaomitv.dtmb.TvComponents.ChoiceSheet;
import com.xiaomitv.dtmb.TvComponents.ChoiceSheet.Option;
import java.util.ArrayList;
import java.util.List;

final class TubeController implements TubeBrowser.Actions,TubePlayer.Listener {
    private final MainActivity activity;
    private final TvScreen screen;
    private final Handler handler;
    final TubeLibrary library;
    final TubeCatalog catalog;
    private TubePlayer player;
    private TubeAccountPanel accounts;
    private TubeControls strip;
    private List<Video> playlist=java.util.Collections.emptyList();
    private int index;
    private final IptvNetwork network;
    private record NetworkState(boolean enabled,long profile,long revision,String route){}
    private NetworkState lastNetwork;
    private TubeBrowser browser, related;
    private final TubeBrowser.QuickSession quickSession = new TubeBrowser.QuickSession();
    private Video current;
    private long station=-1;
    private int position, duration;
    private boolean recorded,backHeld,okHeld,rightPending;
    private Dialog dialog;
    private Runnable routeFailure;
    private final Runnable longBack=()->{backHeld=true;television();};
    private final Runnable longOk=()->{okHeld=true;controls();};

    TubeController(MainActivity activity,TvScreen screen,IptvNetwork network,Handler handler){
        this.activity=activity;
        this.network=network;
        lastNetwork=networkState();
        this.screen=screen;
        this.handler=handler;
        library=new TubeLibrary(activity);
        catalog=new TubeCatalog(network,handler,activity.getCacheDir());
    }

    private TubeAccountPanel accounts(){
        if(accounts==null)accounts=new TubeAccountPanel(activity,screen.style,network,handler,()->browser,this::accountPhone);
        return accounts;
    }

    private void ensurePlayer(){
        if(player!=null)return;
        player=new TubePlayer(activity,handler,screen.tubePlayer,this,network);
        strip=new TubeControls(activity,screen,player);
    }

    boolean watching(){return current!=null && station==-1;}
    boolean holdsTelevision(){return watching() || browser!=null && browser.full();}
    @Override public void fullscreen(){activity.suspendTelevision();}
    boolean browsing(){return browser!=null && !watching() || related!=null;}
    boolean active(){return watching() || browsing();}
    boolean playing(){return player!=null && player.playing();}
    void mediaPlay(){if(watching()){player.play();strip.flashMessage(str(R.string.yt_resumed));}}
    void mediaPause(){if(watching()){player.pause();transport();}}
    long station(){return station;}
    Video current(){return current;}

    void quick(boolean home){
        if(active())return;
        screen.cancelBackConfirmation();
        screen.hidePanels();
        screen.clearBanner();
        accounts().account.refreshIfNeeded();
        browser=new TubeBrowser(activity,screen.style,library,catalog,this,null,quickSession);
        browser.mount(screen.tubeOverlay,home);
    }

    @Override public void account(){accounts().open();}
    @Override public TubeSync snapshot(){return accounts().account.snapshot();}
    private void accountPhone(){
        phone(()->{if(browser!=null && !watching())accounts().open();});
    }
    @Override public void phone(Runnable onBack){activity.tubePhone(onBack);}
    boolean oauthConfigured(){return accounts().account.configured();}
    boolean oauthSignedIn(){return accounts().account.signedIn();}
    void configureOAuth(String id,String secret,Runnable done,Runnable fail){
        accounts().account.configure(id,secret,()->{
            accounts.onConfiguredFromPhone();
            if(done!=null)done.run();
        },fail);
    }
    @Override public void fromRow(List<Video> row,int selected){
        playlist=row;
        index=selected;
        Video v=row.get(selected);
        play(v,library.position(v));
    }

    @Override public void play(Video v){
        playlist=java.util.Collections.emptyList();
        index=0;
        play(v,library.position(v));
    }
    private void play(Video video,int start){
        ensurePlayer();
        if(accounts!=null)accounts.close();
        closeDialog();
        strip.hide();
        closeRelated();
        if(!watching() && browser!=null)browser.hide();
        stop();
        activity.suspendTelevision();
        open(video,start,-1);
    }

    void tune(TvListings.Channel c){
        ensurePlayer();
        stop();
        for(Video v:library.list(Shelf.LIVE)){
            if(v.id().equals(c.alias())){open(v,0,c.id());return;}
        }
    }

    private void open(Video video,int start,long id){
        routeFailure=null;
        current=video;
        station=id;
        recorded=false;
        duration=0;
        position=start;
        screen.clock.suppress(true);
        player.open(video,start);
    }

    private void closeSettings(){
        if(watching() && screen.optionsOpen())screen.back();
    }

    private void stop(){
        closeSettings();
        rightPending=false;
        routeFailure=null;
        strip.hide();
        handler.removeCallbacks(longOk);
        if(current!=null && recorded)library.position(current,position);
        current=null;
        station=-1;
        player.stop();
        screen.clock.suppress(false);
        activity.tubeState(false,-1);
    }

    void stopStation(){if(station!=-1)stop();}

    private void closeRelated(){
        if(related!=null){related.remove();related=null;player.subtitleClearance(0);}
    }

    private void transport(){
        if(!watching() || screen.optionsOpen() || related!=null)return;
        screen.cancelBackConfirmation();
        Runnable previous=index>0?()->fromRow(playlist,index-1):null;
        Runnable next=index+1<playlist.size()?()->fromRow(playlist,index+1):null;
        strip.show(current,previous,next,()->{
            strip.hide();
            more(current,this::transport);
        },this::controls);
        strip.update(player.playing(),position,duration,current.live());
    }

    private void recommendations(){
        strip.hide();
        if(!watching() || related!=null)return;
        screen.cancelBackConfirmation();
        related=new TubeBrowser(activity,screen.style,library,catalog,this,current,null);
        related.mount(screen.tubeOverlay,false);
        player.subtitleClearance(related.compactHeight());
    }

    void mediaStop(){navigateBack();}
    @Override public void back(){navigateBack();}

    private void navigateBack(){
        if(watching() && screen.optionsOpen()){screen.back();return;}
        if(strip!=null && strip.visible()){strip.hide();return;}
        if(related!=null){closeRelated();return;}
        boolean fromPlayer=watching();
        if(!fromPlayer){
            if(browser==null)return;
            boolean wasFull=browser.full();
            if(browser.back()){
                if(wasFull && !browser.full())activity.resumeTelevision();
                return;
            }
        }

        if(fromPlayer){
            stop();
            if(!holdsTelevision())activity.resumeTelevision();
            if(browser!=null)browser.restore();
            return;
        }
        if(browser.full()){
            television();
        }else{
            browser.remove();
            browser=null;
            activity.restoreChannelBar();
        }
    }

    @Override public void television(){
        activity.closeTubeProxy();
        boolean resume=holdsTelevision();
        if(resume)leave();
        else if(browser!=null){browser.remove();browser=null;}
        if(resume)activity.resumeTelevision();
    }

    void leave(){
        activity.closeTubeProxy();
        screen.cancelBackConfirmation();
        if(accounts!=null){
            accounts.close();
            accounts.account.cancel();
        }
        handler.removeCallbacks(longBack);
        handler.removeCallbacks(longOk);
        closeDialog();
        closeRelated();
        if(browser!=null){browser.remove();browser=null;}
        if(current!=null)stop();
    }

    void refreshLists(){
        if(browser!=null && !watching())browser.refreshLocal();
        if(related!=null)related.refreshLocal();
    }

    void destroy(){
        leave();
        if(accounts!=null)accounts.account.destroy();
        if(player!=null)player.destroy();
        quickSession.clearFeeds();
        catalog.close();
    }

    @Override public void firstFrame(){
        if(station!=-1)activity.onFirstFrame();
    }

    @Override public void state(Video v,boolean playing,int seconds,int length){
        if(v!=current)return;
        if (activity instanceof LocalTv && LocalTv.SAMPLE.equals(v.id())) {
            position=seconds;
            duration=length;
            strip.update(playing,seconds,length,false);
            activity.tubeState(playing,station);
            return;
        }
        boolean first=playing && !recorded;
        if(first){
            recorded=true;
            library.set(Shelf.HISTORY,v,true);
            catalog.rememberCover(v);
            if(station!=-1)activity.onTuneReady(station,"");
        }
        if(recorded && (Math.abs(position-seconds)>=5 || !playing || seconds/10!=position/10))
            library.position(v,seconds);
        position=seconds;
        duration=length;
        strip.update(playing,seconds,length,v.live());
        activity.tubeState(playing,station);
    }

    @Override public void failed(Video v,int message,int code){
        if(v!=current)return;
        closeSettings();
        if(station!=-1)activity.onTuneFailed();
        screen.cancelBackConfirmation();
        strip.hide();
        activity.tubeState(false,-1);
        // A refresh may remove the pinned node. Keep the picker usable while playback reconnects.
        routeFailure=()->showFailure(v,message,code);
        if(!activity.tubeProxyOpen())routeFailure.run();
    }

    private void showFailure(Video v,int message,int code){
        if(v!=current)return;
        List<Option> items=new ArrayList<>();
        long id=station;
        items.add(new Option(str(R.string.empty_action_retry),false,()->open(v,position,id)));
        items.add(new Option(str(R.string.action_back),false,this::mediaStop));
        items.add(new Option(str(R.string.yt_route),routeLabel(),false,()->routes(null)));
        choose(v.title(),code==0?str(message):activity.getString(message,code),items);
        dialog.setOnCancelListener(d->{dialog=null;if(watching())mediaStop();else screen.status(str(R.string.yt_unavailable));});
    }

    @Override public void ended(Video v){
        if(v!=current)return;
        closeSettings();
        position=0;
        if (activity instanceof LocalTv && LocalTv.SAMPLE.equals(v.id())) {
            player.play();
            return;
        }
        library.position(v,0);
        activity.tubeState(false,-1);
        if(station!=-1){screen.status(str(R.string.yt_finished));return;}
        List<Video> queue=library.list(Shelf.QUEUE);
        if(!queue.isEmpty()){
            if(library.has(Shelf.QUEUE,v))library.set(Shelf.QUEUE,v,false);
            queue=library.list(Shelf.QUEUE);
            if(!queue.isEmpty()){play(queue.get(0));return;}
        }
        recommendations();
        Toast.makeText(activity,R.string.yt_ended_next,Toast.LENGTH_SHORT).show();
    }

    private String str(int id){return activity.getString(id);}
    private void notifyUser(int id){Toast.makeText(activity,id,Toast.LENGTH_SHORT).show();}

    private void choose(String title,String sub,List<Option> options){
        choose(title,sub,options,null);
    }
    private void choose(String title,String sub,List<Option> options,Runnable onBack){
        choose(title,sub,options,onBack,0);
    }
    private void choose(String title,String sub,List<Option> options,Runnable onBack,int focusLabel){
        closeDialog();
        dialog=ChoiceSheet.show(activity,screen.style,title,sub,options,
                ChoiceSheet.indexOf(activity,options,focusLabel));
        if(onBack!=null)dialog.setOnCancelListener(d->{
            if(dialog==d)dialog=null;
            onBack.run();
        });
    }
    private void closeDialog(){
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }

    private Option toggle(Video v,Shelf shelf,int label){
        boolean selected=library.has(shelf,v);
        return new Option(str(label),selected,()->{
            try{
                library.set(shelf,v,!selected);
                if(shelf==Shelf.LIVE)activity.tubeChannelsChanged();
                if(browser!=null && !watching())browser.refreshLocal(shelf);
                if(related!=null)related.refreshLocal(shelf);
                notifyUser(selected?R.string.yt_removed:R.string.yt_added);
            }catch(IllegalStateException full){notifyUser(R.string.yt_full);}
        });
    }

    @Override public void more(Video v){more(v,null);}

    private void more(Video v,Runnable onBack){
        List<Option> items=new ArrayList<>();
        if(!v.live())items.add(new Option(str(R.string.yt_restart),false,()->play(v,0)));
        accounts().options(items,v,()->more(v,onBack));
        items.add(toggle(v,Shelf.QUEUE,R.string.yt_queue));
        items.add(toggle(v,Shelf.LATER,R.string.yt_later));
        items.add(toggle(v,Shelf.SAVED,R.string.yt_saved));
        if(!v.owner().isEmpty()){
            items.add(toggle(v,Shelf.FOLLOWING,R.string.yt_follow));
            items.add(new Option(str(R.string.yt_author),false,()->{
                if(watching()){closeRelated();mediaStop();}
                if(browser==null)quick(true);
                browser.author(v);
            }));
        }
        if(v.live())items.add(toggle(v,Shelf.LIVE,R.string.yt_channel));
        if(library.has(Shelf.HISTORY,v) && !watching())items.add(new Option(str(R.string.yt_remove_history),false,()->{
            library.set(Shelf.HISTORY,v,false);
            if(browser!=null)browser.refreshLocal(Shelf.HISTORY);
        }));
        choose(v.title(),v.author(),items,onBack);
    }

    boolean usingBridge(){
        return (player!=null && player.usingBridge()) || (accounts!=null && accounts.account.busy() && network.tubeProxyEnabled());
    }

    private NetworkState networkState(){
        var profile=network.activeProfile();
        if(!network.tubeProxyEnabled())return new NetworkState(false,0,0,"");
        return new NetworkState(true,profile==null?0:profile.id(),
                profile==null?0:profile.updated(),network.tubePolicy());
    }

    void networkChanged(){
        NetworkState next=networkState();
        if(next.equals(lastNetwork))return;
        lastNetwork=next;
        routeFailure=null;
        quickSession.clearFeeds();
        catalog.networkChanged();
        if(accounts!=null)accounts.account.networkChanged();
        if(current!=null){
            closeDialog();
            closeRelated();
            strip.hide();
            activity.tubeState(false,-1);
            player.reconnect();
        }
        if(browser!=null && !watching())browser.reload();
    }

    String routeLabel(){
        if(!network.tubeProxyEnabled())return str(R.string.ip_direct);
        String route=player==null ? null : player.route();
        if(route!=null && network.tubeAllowed(route))return "Mihomo · "+IptvNetwork.label(route);
        return IptvNetwork.PROXY.equals(network.tubePolicy())?str(R.string.yt_auto)
                :"Mihomo · "+IptvNetwork.label(network.tubePolicy());
    }

    @Override public void routes(Runnable onBack){
        closeDialog();
        activity.showProxyPanel(this::selectRoute, ()->{
            if(routeFailure!=null)routeFailure.run();
            else if(onBack!=null)onBack.run();
        });
    }

    private void selectRoute(String route){
        if(routeFailure!=null && route.equals(network.tubePolicy())){
            routeFailure=null;
            player.reconnect();
            return;
        }
        activity.getSharedPreferences("live_tv",Activity.MODE_PRIVATE).edit()
                .putString(IptvNetwork.TUBE_ROUTE,route).apply();
        networkChanged();
        Toast.makeText(activity,routeLabel(),Toast.LENGTH_SHORT).show();
    }

    @Override public void resolved(Video video,List<Video> relatedItems){
        current=video;
        catalog.suggestions(video,relatedItems);
    }

    void controls(){controls(0);}

    private void controls(int focusLabel){
        if(current==null)return;
        strip.hide();
        closeRelated();
        Video v=current;
        List<TvScreen.Option> items=new ArrayList<>();
        if(player.available()){
            items.add(trackOption(C.TRACK_TYPE_VIDEO,R.string.ip_quality,R.drawable.ic_picture));
            items.add(trackOption(C.TRACK_TYPE_AUDIO,R.string.option_audio_tracks,R.drawable.ic_audio));
            items.add(trackOption(C.TRACK_TYPE_TEXT,R.string.yt_cc,R.drawable.ic_subtitles));
        }else{
            long id=station;
            items.add(setting(R.string.empty_action_retry,R.drawable.ic_refresh,"",()->open(v,position,id)));
        }
        if(!v.live())items.add(setting(R.string.yt_rate,R.drawable.ic_clock,
                TubeControls.formatSpeed(player.speed()),this::chooseSpeed));
        items.add(setting(R.string.yt_route,R.drawable.ic_settings,routeLabel(),
                ()->routes(()->controls(R.string.yt_route))));
        if(watching()){
            items.add(setting(R.string.yt_tv,R.drawable.ic_channels,"",this::television));
            int focus=0;
            for(int i=0;focusLabel!=0 && i<items.size();i++){
                if(items.get(i).label().equals(str(focusLabel)))focus=i;
            }
            screen.showOptions(items,focus,v.title());
        }else{
            // 已加入电视频道的直播从 TV 设置进入，保留底层电视菜单。
            if(player.available()){
                int label=player.paused()?R.string.yt_play:R.string.yt_pause;
                items.add(0,setting(label,player.paused()?R.drawable.ic_yt_play:R.drawable.ic_yt_pause,"",this::toggleWithFeedback));
            }
            items.add(setting(R.string.yt_options,R.drawable.ic_browse,"",()->more(v,()->controls(R.string.yt_options))));
            List<Option> choices=new ArrayList<>();
            for(var item:items)choices.add(new Option(item.label(),item.summary(),false,item.action()));
            choose(v.title(),v.author(),choices,null,focusLabel);
        }
    }

    private TvScreen.Option setting(int label,int icon,String summary,Runnable action){
        return new TvScreen.Option(str(label),icon,summary,()->{
            closeSettings();
            action.run();
        });
    }

    private TvScreen.Option trackOption(int type,int label,int icon){
        String summary=type==C.TRACK_TYPE_VIDEO?player.qualityLabel():player.trackSummary(type);
        return setting(label,icon,summary,()->{
            closeDialog();
            if(type==C.TRACK_TYPE_TEXT){
                dialog=player.subtitleMenu(d->dialog=d,()->controls(label));
            }else{
                dialog=player.tracks(type,label,()->controls(label));
            }
        });
    }

    private void chooseSpeed(){
        List<Option> rates=new ArrayList<>();
        float activeRate=player.speed();
        for(float rate:new float[]{.5f,.75f,1,1.25f,1.5f,2}){
            String label=TubeControls.formatSpeed(rate);
            rates.add(new Option(label,Math.abs(activeRate-rate)<0.01f,()->{
                player.rate(rate);
                Toast.makeText(activity,activity.getString(R.string.yt_switched,label),Toast.LENGTH_SHORT).show();
            }));
        }
        choose(str(R.string.yt_rate),TubeControls.formatSpeed(activeRate),rates,()->controls(R.string.yt_rate));
    }

    /** 切换播放/暂停并给出明确大屏视觉反馈：暂停唤起常驻控制栏，继续播放给出轻量提示。 */
    private void toggleWithFeedback(){
        boolean willPause=!player.paused();
        player.toggle();
        if(willPause){
            transport();
        }else if(strip!=null && strip.visible()){
            strip.update(true,position,duration,current!=null && current.live());
        }else{
            strip.flashMessage(str(R.string.yt_resumed));
        }
    }

    boolean key(KeyEvent e){
        int k=e.getKeyCode();
        boolean down=e.getAction()==KeyEvent.ACTION_DOWN;
        boolean first=down && e.getRepeatCount()==0;
        if(k==KeyEvent.KEYCODE_BACK || k==KeyEvent.KEYCODE_ESCAPE){
            rightPending=false;
            if(first){
                backHeld=false;
                handler.postDelayed(longBack,650);
            }else if(!down){
                handler.removeCallbacks(longBack);
                if(!backHeld && !e.isCanceled())back();
            }
            return true;
        }
        if(first){
            screen.cancelBackConfirmation();
            rightPending=false;
        }
        if(!first && okHeld && (k==KeyEvent.KEYCODE_DPAD_CENTER || k==KeyEvent.KEYCODE_ENTER
                || k==KeyEvent.KEYCODE_NUMPAD_ENTER)){
            if(!down)okHeld=false;
            return true;
        }
        if(first)okHeld=false;
        if(watching() && screen.optionsOpen()){
            if(k==KeyEvent.KEYCODE_MENU || k==KeyEvent.KEYCODE_SETTINGS){
                if(first)closeSettings();
                return true;
            }
            return false;
        }
        if(strip!=null && strip.visible()){
            strip.resetTimer();
            if(k==KeyEvent.KEYCODE_MENU || k==KeyEvent.KEYCODE_SETTINGS || k==KeyEvent.KEYCODE_DPAD_DOWN){
                if(first){
                    if(k!=KeyEvent.KEYCODE_DPAD_DOWN)controls();
                    else recommendations();
                }
                return true;
            }
            return false;
        }
        if(browsing()){
            if(related==null && browser!=null && browser.quickKey(e))return true;
            if(first && (KeyEvent.isGamepadButton(k) || k==KeyEvent.KEYCODE_DPAD_CENTER
                    || k==KeyEvent.KEYCODE_ENTER || k==KeyEvent.KEYCODE_NUMPAD_ENTER
                    || k==KeyEvent.KEYCODE_DPAD_LEFT || k==KeyEvent.KEYCODE_DPAD_RIGHT
                    || k==KeyEvent.KEYCODE_DPAD_UP || k==KeyEvent.KEYCODE_DPAD_DOWN
                    || k==KeyEvent.KEYCODE_MENU)){
                (related!=null?related:browser).navigating();
            }
            if(k==KeyEvent.KEYCODE_MENU && first){
                android.view.View focused=activity.getCurrentFocus();
                if(focused!=null)focused.performLongClick();
                return true;
            }
            return false;
        }
        switch(k){
            case KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if(first){
                    handler.postDelayed(longOk,ViewConfiguration.getLongPressTimeout());
                }else if(!down){
                    handler.removeCallbacks(longOk);
                    if(!okHeld && !e.isCanceled())toggleWithFeedback();
                }
            }
            case KeyEvent.KEYCODE_DPAD_LEFT -> {
                if(current.live()){
                    if(first)strip.flashMessage(str(R.string.yt_live_no_seek));
                }else if(down && e.getRepeatCount()%3==0){
                    int delta=e.getRepeatCount()>8?30:10;
                    player.seek(-delta);
                    strip.flashSeek(-delta,position,duration);
                }
            }
            case KeyEvent.KEYCODE_DPAD_DOWN -> {if(first)recommendations();}
            case KeyEvent.KEYCODE_DPAD_UP -> {if(first)transport();}
            case KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // 短按松开才打开设置，连续按键事件只用于快进。
                if(first)rightPending=true;
                else if(down && !current.live()){
                    if(rightPending || e.getRepeatCount()%3==0){
                        int delta=e.getRepeatCount()>8?30:10;
                        player.seek(delta);
                        strip.flashSeek(delta,position,duration);
                    }
                    rightPending=false;
                }else if(!down){
                    boolean open=rightPending && !e.isCanceled();
                    rightPending=false;
                    if(open)controls();
                }
            }
            case KeyEvent.KEYCODE_MENU,KeyEvent.KEYCODE_SETTINGS -> {if(first)controls();}
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {if(first)toggleWithFeedback();}
            case KeyEvent.KEYCODE_MEDIA_PLAY -> {if(first){player.play();strip.flashMessage(str(R.string.yt_resumed));}}
            case KeyEvent.KEYCODE_MEDIA_PAUSE -> {if(first){player.pause();transport();}}
            default -> {return false;}
        }
        return true;
    }
}

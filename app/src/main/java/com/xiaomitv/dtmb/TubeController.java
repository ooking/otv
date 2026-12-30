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
    private final TubePlayer player;
    private final TubeAccountPanel accounts;
    private final TubeControls strip;
    private List<Video> playlist=java.util.Collections.emptyList();
    private int index;
    private final IptvNetwork network;
    private record NetworkState(boolean enabled,long profile,long revision,String route){}
    private NetworkState lastNetwork;
    private TubeBrowser browser, related;
    private Video current;
    private long station=-1;
    private int position, duration;
    private boolean recorded,backHeld,okHeld;
    private Dialog dialog;
    private final Runnable longBack=()->{backHeld=true;television();};
    private final Runnable longOk=()->{okHeld=true;controls();};

    TubeController(MainActivity activity,TvScreen screen,IptvNetwork network,Handler handler){
        this.activity=activity;
        this.network=network;
        lastNetwork=networkState();
        this.screen=screen;
        this.handler=handler;
        library=new TubeLibrary(activity);
        catalog=new TubeCatalog(network,handler);
        accounts=new TubeAccountPanel(activity,screen.style,network,handler,()->browser);
        player=new TubePlayer(activity,handler,screen.tubePlayer,this,network);
        strip=new TubeControls(activity,screen,player);
    }

    boolean watching(){return current!=null && station==-1;}
    boolean holdsTelevision(){return watching() || browser!=null && browser.full();}
    @Override public void fullscreen(){activity.suspendTelevision();}
    boolean browsing(){return browser!=null && !watching() || related!=null;}
    boolean active(){return watching() || browsing();}
    boolean playing(){return player.playing();}
    long station(){return station;}
    Video current(){return current;}

    void quick(boolean home){
        if(active())return;
        screen.hidePanels();
        screen.clearBanner();
        accounts.account.refreshIfNeeded();
        browser=new TubeBrowser(activity,screen.style,library,catalog,this,null);
        browser.mount(screen.tubeOverlay,home);
    }

    @Override public void account(){accounts.open();}
    @Override public TubeSync snapshot(){return accounts.account.snapshot();}
    @Override public void phone(){activity.tubePhone();}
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
        accounts.close();
        closeDialog();
        strip.hide();
        closeRelated();
        if(!watching() && browser!=null)browser.hide();
        stop();
        activity.suspendTelevision();
        open(video,start,-1);
    }

    void tune(TvListings.Channel c){
        stop();
        for(Video v:library.list(Shelf.LIVE)){
            if(v.id().equals(c.alias())){open(v,0,c.id());return;}
        }
    }

    private void open(Video video,int start,long id){
        current=video;
        station=id;
        recorded=false;
        duration=0;
        position=start;
        screen.clock.suppress(true);
        player.open(video,start);
    }

    private void stop(){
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
        if(related!=null){related.remove();related=null;player.inset(0);}
    }

    private void transport(){
        if(!watching())return;
        Runnable previous=index>0?()->fromRow(playlist,index-1):null;
        Runnable next=index+1<playlist.size()?()->fromRow(playlist,index+1):null;
        strip.show(current,previous,next,this::controls);
        strip.update(player.playing(),position,duration,current.live());
    }

    private void recommendations(){
        strip.hide();
        if(!watching() || related!=null)return;
        related=new TubeBrowser(activity,screen.style,library,catalog,this,current);
        player.inset(related.height());
        related.mount(screen.tubeOverlay,false);
    }

    @Override public void back(){
        if(strip.visible()){strip.hide();return;}
        if(related!=null){closeRelated();return;}
        if(watching()){
            stop();
            if(!holdsTelevision())activity.resumeTelevision();
            if(browser!=null)browser.restore();
            return;
        }
        if(browser==null || browser.back())return;
        boolean channels=!browser.full();
        browser.remove();
        browser=null;
        if(channels)activity.restoreChannelBar();
        else activity.resumeTelevision();
    }

    @Override public void television(){
        boolean resume=holdsTelevision();
        if(resume)leave();
        else if(browser!=null){browser.remove();browser=null;}
        if(resume)activity.resumeTelevision();
    }

    void leave(){
        accounts.close();
        accounts.account.cancel();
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

    void destroy(){leave();accounts.account.destroy();player.destroy();catalog.close();}

    @Override public void state(Video v,boolean playing,int seconds,int length){
        if(v!=current)return;
        boolean first=playing && !recorded;
        if(first){
            recorded=true;
            library.set(Shelf.HISTORY,v,true);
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
        strip.hide();
        activity.tubeState(false,-1);
        List<Option> items=new ArrayList<>();
        long id=station;
        items.add(new Option(str(R.string.empty_action_retry),false,()->open(v,position,id)));
        items.add(new Option(str(R.string.action_back),false,this::back));
        items.add(new Option(str(R.string.yt_route),routeLabel(),false,this::routes));
        choose(v.title(),code==0?str(message):activity.getString(message,code),items);
        dialog.setOnCancelListener(d->{if(watching())back();else screen.status(str(R.string.yt_unavailable));});
    }

    @Override public void ended(Video v){
        if(v!=current)return;
        position=0;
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
    }

    private String str(int id){return activity.getString(id);}
    private void notifyUser(int id){Toast.makeText(activity,id,Toast.LENGTH_SHORT).show();}

    private void choose(String title,String sub,List<Option> options){
        closeDialog();
        dialog=ChoiceSheet.show(activity,screen.style,title,sub,options);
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
                if(browser!=null && !watching())browser.refreshLocal();
                if(related!=null)related.refreshLocal();
                notifyUser(selected?R.string.yt_removed:R.string.yt_added);
            }catch(IllegalStateException full){notifyUser(R.string.yt_full);}
        });
    }

    @Override public void more(Video v){
        List<Option> items=new ArrayList<>();
        if(!v.live())items.add(new Option(str(R.string.yt_restart),false,()->play(v,0)));
        accounts.options(items,v);
        items.add(toggle(v,Shelf.QUEUE,R.string.yt_queue));
        items.add(toggle(v,Shelf.LATER,R.string.yt_later));
        items.add(toggle(v,Shelf.SAVED,R.string.yt_saved));
        if(!v.owner().isEmpty()){
            items.add(toggle(v,Shelf.FOLLOWING,R.string.yt_follow));
            items.add(new Option(str(R.string.yt_author),false,()->{
                if(watching()){closeRelated();back();}
                if(browser==null)quick(true);
                browser.author(v);
            }));
        }
        if(v.live())items.add(toggle(v,Shelf.LIVE,R.string.yt_channel));
        if(library.has(Shelf.HISTORY,v) && !watching())items.add(new Option(str(R.string.yt_remove_history),false,()->{
            library.set(Shelf.HISTORY,v,false);
            if(browser!=null)browser.refreshLocal();
        }));
        choose(v.title(),v.author(),items);
    }

    boolean usingBridge(){
        return player.usingBridge() || accounts.account.busy() && network.tubeProxyEnabled();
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
        catalog.networkChanged();
        accounts.account.networkChanged();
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
        String route=player.route();
        if(route!=null && network.tubeAllowed(route))return "Mihomo · "+IptvNetwork.label(route);
        return IptvNetwork.PROXY.equals(network.tubePolicy())?str(R.string.yt_auto)
                :"Mihomo · "+IptvNetwork.label(network.tubePolicy());
    }

    @Override public void routes(){
        List<Option> items=new ArrayList<>();
        String selected=network.tubePolicy();
        if(network.tubeProxyEnabled())items.add(new Option(str(R.string.yt_auto),IptvNetwork.PROXY.equals(selected),
                ()->selectRoute(IptvNetwork.PROXY)));
        var profile=network.activeProfile();
        if(profile!=null && network.tubeProxyEnabled())for(String route:network.history.order(profile,TubeLibrary.FEED)){
            items.add(new Option(IptvNetwork.label(route),route.equals(selected),()->selectRoute(route)));
        }
        items.add(new Option(str(R.string.ip_proxy),false,activity::tubeProxySettings));
        choose(str(R.string.yt_route),routeLabel(),items);
    }

    private void selectRoute(String route){
        activity.getSharedPreferences("live_tv",Activity.MODE_PRIVATE).edit()
                .putString(IptvNetwork.TUBE_ROUTE,route).apply();
        networkChanged();
        Toast.makeText(activity,routeLabel(),Toast.LENGTH_SHORT).show();
    }

    @Override public void resolved(Video video,List<Video> relatedItems){
        current=video;
        catalog.suggestions(video,relatedItems);
    }

    private static String time(int seconds){
        return String.format(java.util.Locale.ROOT,"%d:%02d",seconds/60,seconds%60);
    }

    void controls(){
        if(current==null)return;
        strip.hide();
        Video v=current;
        List<Option> items=new ArrayList<>();
        if(!player.available()) {
            long id=station;
            items.add(new Option(str(R.string.empty_action_retry),false,()->open(v,position,id)));
        }else items.add(new Option(str(R.string.yt_toggle),false,player::toggle));
        if(!v.live()){
            items.add(new Option(str(R.string.yt_rate),false,()->{
                List<Option> rates=new ArrayList<>();
                for(float rate:new float[]{.5f,.75f,1,1.25f,1.5f,2})
                    rates.add(new Option(rate+"×",false,()->player.rate(rate)));
                choose(str(R.string.yt_rate),"",rates);
            }));
            items.add(new Option(str(R.string.yt_restart),false,()->play(v,0)));
        }
        if(player.available()){
            items.add(new Option(str(R.string.ip_quality),false,
                    ()->player.tracks(C.TRACK_TYPE_VIDEO,R.string.ip_quality)));
            items.add(new Option(str(R.string.option_audio_tracks),false,
                    ()->player.tracks(C.TRACK_TYPE_AUDIO,R.string.option_audio_tracks)));
            items.add(new Option(str(R.string.yt_cc),false,
                    ()->player.tracks(C.TRACK_TYPE_TEXT,R.string.yt_cc)));
        }
        items.add(new Option(str(R.string.yt_route),routeLabel(),false,this::routes));
        items.add(new Option(str(R.string.yt_options),false,()->more(v)));
        if(watching())items.add(new Option(str(R.string.yt_tv),false,this::television));
        choose(v.title(),v.live()?v.author():time(position)+" / "+time(duration),items);
    }

    boolean key(KeyEvent e){
        int k=e.getKeyCode();
        boolean down=e.getAction()==KeyEvent.ACTION_DOWN;
        boolean first=down && e.getRepeatCount()==0;
        if(k==KeyEvent.KEYCODE_BACK || k==KeyEvent.KEYCODE_ESCAPE){
            if(first){
                backHeld=false;
                handler.postDelayed(longBack,650);
            }else if(!down){
                handler.removeCallbacks(longBack);
                if(!backHeld && !e.isCanceled())back();
            }
            return true;
        }
        if(strip.visible()){
            strip.resetTimer();
            if(k==KeyEvent.KEYCODE_MENU || k==KeyEvent.KEYCODE_DPAD_DOWN){
                if(first){
                    if(k==KeyEvent.KEYCODE_MENU)controls();
                    else recommendations();
                }
                return true;
            }
            return false;
        }
        if(browsing()){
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
                    okHeld=false;
                    handler.postDelayed(longOk,ViewConfiguration.getLongPressTimeout());
                }else if(!down){
                    handler.removeCallbacks(longOk);
                    if(!okHeld && !e.isCanceled())player.toggle();
                }
            }
            case KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if(down && !current.live() && e.getRepeatCount()%3==0){
                    int delta=e.getRepeatCount()>8?30:10;
                    player.seek(k==KeyEvent.KEYCODE_DPAD_LEFT?-delta:delta);
                }
            }
            case KeyEvent.KEYCODE_DPAD_DOWN -> {if(first)recommendations();}
            case KeyEvent.KEYCODE_DPAD_UP -> {if(first)transport();}
            case KeyEvent.KEYCODE_MENU,KeyEvent.KEYCODE_SETTINGS -> {if(first)controls();}
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {if(first)player.toggle();}
            case KeyEvent.KEYCODE_MEDIA_PLAY -> {if(first)player.play();}
            case KeyEvent.KEYCODE_MEDIA_PAUSE -> {if(first)player.pause();}
            default -> {return false;}
        }
        return true;
    }
}

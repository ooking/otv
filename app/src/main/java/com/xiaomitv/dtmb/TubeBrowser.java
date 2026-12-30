package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

import com.xiaomitv.dtmb.TubeCatalog.Feed;
import com.xiaomitv.dtmb.TubeLibrary.Shelf;
import com.xiaomitv.dtmb.TubeLibrary.Video;
import java.util.ArrayList;
import java.util.List;

/** One retained browsing surface per origin. Keep the focused card attached during playback. */
final class TubeBrowser {
    interface Actions {
        void play(Video video);
        void fromRow(List<Video> row,int index);
        void more(Video video);
        void phone();
        void account();
        TubeSync snapshot();
        void routes();
        void fullscreen();
        void back();
        void television();
    }
    private enum Tab {
        ACCOUNT(R.string.yt_account), CLOUD(R.string.yt_playlists), HOME(R.string.yt_home), SEARCH(R.string.yt_search), UPDATES(R.string.yt_subs),
        LIVE(R.string.yt_live), POPULAR(R.string.yt_popular), HISTORY(R.string.yt_history),
        SAVED(R.string.yt_saved), LATER(R.string.yt_later), QUEUE(R.string.yt_queue),
        ROUTE(R.string.yt_route), PHONE(R.string.yt_phone), TV(R.string.yt_tv), CONTINUE(R.string.yt_continue),
        DISCOVER(R.string.yt_discover), RELATED(R.string.yt_related), AUTHOR(R.string.yt_author);
        final int label;
        Tab(int label){this.label=label;}
    }
    private static final Tab[] HOME={Tab.SEARCH,Tab.HOME,Tab.ACCOUNT,Tab.UPDATES,Tab.LIVE,Tab.POPULAR,
            Tab.HISTORY,Tab.SAVED,Tab.LATER,Tab.QUEUE,Tab.ROUTE,Tab.PHONE,Tab.TV};
    private static final Tab[] QUICK={Tab.CONTINUE,Tab.UPDATES,Tab.DISCOVER,Tab.SEARCH,Tab.HOME};
    private static final Tab[] RELATED={Tab.RELATED,Tab.AUTHOR,Tab.QUEUE};
    private final Activity activity;
    private final TvStyle style;
    private final TubeLibrary library;
    private final TubeCatalog catalog;
    private final Actions actions;
    private final Video related;
    private final LinearLayout container;
    private LinearLayout body;
    private Button active;
    private Tab tab;
    private String query="";
    private String authorName="",authorId="",cloudTitle="";
    private boolean likes;
    private List<Video> cloudVideos=java.util.Collections.emptyList();
    private boolean full, televisionSuspended;
    private int revision;
    private View savedFocus;
    private int cardWidth;
    private final List<View> rows=new ArrayList<>();
    private final List<Runnable> redraw=new ArrayList<>();

    TubeBrowser(Activity activity,TvStyle style,TubeLibrary library,TubeCatalog catalog,Actions actions,Video related){
        this.activity=activity;
        this.style=style;
        this.library=library;
        this.catalog=catalog;
        this.actions=actions;
        this.related=related;
        container=box(false);
    }

    private LinearLayout box(boolean vertical){
        LinearLayout layout=new LinearLayout(activity);
        layout.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        layout.setClipToPadding(false);
        layout.setClipChildren(false);
        return layout;
    }
    private int dp(float size){return style.dp(size);}
    private String label(Tab t){return activity.getString(t.label);}
    private TextView text(String value,int size,int color){
        TextView v=style.text(size,color,true);
        style.trim(v,1);
        v.setText(value);
        return v;
    }

    int height(){
        int width=activity.getResources().getDisplayMetrics().widthPixels;
        return Math.min(activity.getResources().getDisplayMetrics().heightPixels/2,
                (width-2*style.insetX())*9/64+dp(122));
    }

    void mount(FrameLayout parent,boolean home){
        parent.addView(container,new FrameLayout.LayoutParams(-1,-1));
        full=home;
        show(related!=null?Tab.RELATED:home?Tab.HOME:
                continuing().isEmpty()?Tab.DISCOVER:Tab.CONTINUE);
        if(android.animation.ValueAnimator.areAnimatorsEnabled()){
            container.setTranslationY(dp(18));
            container.setAlpha(0);
            container.animate().translationY(0).alpha(1).setDuration(180).start();
        }
    }

    void hide(){
        savedFocus=container.findFocus();
        container.setVisibility(View.GONE);
    }

    void restore(){
        container.setVisibility(View.VISIBLE);
        for(Runnable draw:redraw)draw.run();
        if(savedFocus==null || !savedFocus.requestFocus())focusFirst();
        savedFocus=null;
    }

    void remove(){
        revision++;
        if(container.getParent() instanceof FrameLayout parent)parent.removeView(container);
    }

    int revision(){return revision;}
    boolean visibleAt(int version){return version==revision && container.isShown();}
    boolean full(){return full;}
    void home(){full=true;show(Tab.HOME);}
    void author(Video video){author(video.author(),video.owner());}
    void author(String name,String id){authorName=name;authorId=id;full=true;show(Tab.AUTHOR);}
    void cloud(String title,List<Video> videos){
        likes=actions.snapshot()!=null && videos==actions.snapshot().likes;
        cloudTitle=title;
        cloudVideos=videos;
        full=true;
        show(Tab.CLOUD);
    }
    void accountChanged(){
        if(actions.snapshot()==null){
            cloudVideos=java.util.Collections.emptyList();
            cloudTitle="";
            if(tab==Tab.CLOUD){home();return;}
        }
        if(tab==Tab.CLOUD && likes && actions.snapshot()!=null && cloudVideos!=actions.snapshot().likes){
            cloudVideos=actions.snapshot().likes;
            show(tab);
        }else if(tab==Tab.UPDATES && container.isShown())show(tab);
    }
    void reload(){show(tab);}
    void refreshLocal(){
        if(tab==Tab.QUEUE || tab==Tab.SAVED || tab==Tab.LATER || tab==Tab.HISTORY || tab==Tab.CONTINUE)
            show(tab);
    }
    boolean back(){
        if(full && tab!=Tab.HOME){home();return true;}
        return false;
    }

    private void select(Tab next){
        switch(next){
            case SEARCH -> search();
            case PHONE -> actions.phone();
            case ACCOUNT -> actions.account();
            case ROUTE -> actions.routes();
            case TV -> actions.television();
            case HOME -> home();
            default -> show(next);
        }
    }

    private void show(Tab next){
        if(full && !televisionSuspended){
            televisionSuspended=true;
            actions.fullscreen();
        }
        int request=++revision;
        tab=next;
        rows.clear();
        redraw.clear();
        catalog.clearCovers();
        container.removeAllViews();
        container.setOrientation(full?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        container.setGravity(full?Gravity.TOP:Gravity.BOTTOM);
        container.setBackground(full?new android.graphics.drawable.ColorDrawable(TvStyle.BG_DARK):
                related==null?style.bottomScrim():null);
        int edge=style.insetX();
        int width=activity.getResources().getDisplayMetrics().widthPixels;
        int menuWidth=dp(155);
        cardWidth=(width-2*edge-(full?menuWidth:0))/4;
        container.setPadding(edge,full?dp(14):0,edge,full?dp(8):dp(10));
        LinearLayout controls=box(full);
        controls.setGravity(full?Gravity.CENTER_HORIZONTAL:Gravity.CENTER_VERTICAL);
        TextView brand=text("▶  YouTube",17,Color.WHITE);
        brand.setBackground(style.surface(0xffd91931,8,Color.TRANSPARENT));
        brand.setPadding(dp(9),dp(4),dp(9),dp(4));
        controls.addView(brand);
        active=null;
        for(Tab item:full?HOME:related==null?QUICK:RELATED){
            Button b=style.capsuleButton(label(item),()->select(item));
            b.setTextSize(13);
            b.setPadding(dp(9),dp(5),dp(9),dp(5));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(full?-1:-2,dp(33));
            if(full)lp.topMargin=dp(3);else lp.leftMargin=dp(8);
            controls.addView(b,lp);
            if(item==tab || (item==Tab.HOME && tab==Tab.AUTHOR) || (item==Tab.ACCOUNT && tab==Tab.CLOUD)){
                active=b;
                b.setText(activity.getString(R.string.yt_selected,label(item)));
            }
            b.setOnKeyListener((v,k,e)->{
                if(e.getAction()!=KeyEvent.ACTION_DOWN)return false;
                if(k==(full?KeyEvent.KEYCODE_DPAD_RIGHT:KeyEvent.KEYCODE_DPAD_DOWN)){focusFirst();return true;}
                if(!full && k==KeyEvent.KEYCODE_DPAD_UP){actions.back();return true;}
                return false;
            });
        }
        if(full){
            ScrollView rail=new ScrollView(activity);
            rail.setVerticalScrollBarEnabled(false);
            rail.addView(controls);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(menuWidth-dp(18),-1);
            lp.rightMargin=dp(18);
            container.addView(rail,lp);
        } else container.addView(controls,new LinearLayout.LayoutParams(-1,dp(40)));
        body=box(true);
        if(full){
            ScrollView vertical=new ScrollView(activity);
            vertical.setVerticalScrollBarEnabled(false);
            vertical.addView(body);
            container.addView(vertical,new LinearLayout.LayoutParams(0,-1,1));
        }else container.addView(body,new LinearLayout.LayoutParams(-1,cardWidth*9/16+dp(65)));
        if(active!=null)active.requestFocus();
        switch(tab){
            case HISTORY -> local(Shelf.HISTORY);
            case CONTINUE -> {
                List<Video> videos=continuing();
                if(videos.isEmpty())message(R.string.yt_empty);
                else row(label(Tab.CONTINUE),videos);
            }
            case SAVED -> local(Shelf.SAVED);
            case LATER -> local(Shelf.LATER);
            case QUEUE -> local(Shelf.QUEUE);
            case UPDATES -> subscriptions(request);
            case HOME -> {
                List<Video> videos=continuing();
                if(!videos.isEmpty())row(label(Tab.CONTINUE),videos);
                load(request,label(Tab.DISCOVER),defaultQuery(),"",Feed.SEARCH);
                load(request,label(Tab.POPULAR),"","",Feed.POPULAR);
            }
            case LIVE -> load(request,label(tab),"","",Feed.LIVE);
            case POPULAR -> load(request,label(tab),"","",Feed.POPULAR);
            case SEARCH -> load(request,query,query,"",Feed.SEARCH);
            case RELATED -> {
                List<Video> items=catalog.related(related);
                if(items.isEmpty())load(request,label(tab),related.title(),"",Feed.SEARCH);
                else row(label(tab),items);
            }
            case AUTHOR -> {
                String name=related==null?authorName:related.author();
                load(request,name,name,related==null?authorId:related.owner(),Feed.SEARCH);
            }
            case CLOUD -> {
                if(cloudVideos.isEmpty())message(R.string.yt_cloud_empty);
                else row(cloudTitle,cloudVideos);
            }
            default -> load(request,label(tab),defaultQuery(),"",Feed.SEARCH);
        }
    }

    private List<Video> continuing(){
        List<Video> entries=new ArrayList<>();
        for(Video v:library.list(Shelf.HISTORY))if(library.position(v)>0)entries.add(v);
        return entries;
    }

    private String defaultQuery(){return activity.getString(R.string.yt_default_query);}

    private void local(Shelf shelf){
        List<Video> list=library.list(shelf);
        if(list.isEmpty())message(R.string.yt_empty);else row(label(tab),list);
    }

    private void subscriptions(int request){
        List<TubeSync.Channel> following=new ArrayList<>();
        TubeSync synced=actions.snapshot();
        if(synced!=null)following.addAll(synced.channels);
        for(Video v:library.list(Shelf.FOLLOWING)){
            if(synced==null || synced.subscription(v.owner()).isEmpty())
                following.add(new TubeSync.Channel(v.owner(),v.author(),""));
        }
        if(following.isEmpty()){message(R.string.yt_no_subs);return;}

        if(full){
            HorizontalScrollView scroll=new HorizontalScrollView(activity);
            LinearLayout authors=box(false);
            if(synced!=null && synced.channels.size()>12)
                authors.addView(style.capsuleButton(label(Tab.ACCOUNT),actions::account));
            for(int i=0;i<following.size();i++){
                TubeSync.Channel c=following.get(i);
                if(i<12 || c.subscription().isEmpty())
                    authors.addView(style.capsuleButton(c.title(),()->author(c.title(),c.id())));
            }
            scroll.addView(authors);
            body.addView(scroll);
        }
        // Limit background work to three recent subscriptions. Other authors load on demand.
        View pending=message(R.string.usage_loading);
        int count=Math.min(3,following.size());
        List<List<Video>> groups=new ArrayList<>(java.util.Collections.nCopies(count,null));
        int[] remaining={count};
        for(int i=0;i<count;i++){
            int slot=i;
            TubeSync.Channel channel=following.get(i);
            catalog.load(channel.title(),channel.id(),Feed.SEARCH,found->{
                if(request!=revision)return;
                groups.set(slot,found);
                if(--remaining[0]!=0)return;
                body.removeView(pending);
                List<Video> mix=new ArrayList<>();
                for(int j=0;j<8;j++)for(List<Video> entries:groups)
                    if(entries!=null && j<entries.size())mix.add(entries.get(j));
                if(mix.isEmpty())retry();
                else row(label(Tab.UPDATES),mix);
            });
        }
    }

    private void load(int request,String title,String keywords,String owner,Feed feed){
        View pending=message(R.string.usage_loading);
        catalog.load(keywords,owner,feed,result->{
            if(request!=revision)return;
            body.removeView(pending);
            if(feed==Feed.POPULAR && (result==null || result.isEmpty())){
                if(tab!=Tab.HOME)load(request,title,activity.getString(R.string.yt_trend_query),"",Feed.SEARCH);
                return;
            }
            if(result==null){retry();return;}
            if(related!=null)result.removeIf(v->v.id().equals(related.id()));
            if(!result.isEmpty())row(title,result);
            else message(R.string.yt_empty);
        });
    }

    private void retry(){
        boolean configured=catalog.configured();
        Button retry=style.capsuleButton(activity.getString(configured?R.string.yt_offline:R.string.yt_no_proxy),
                configured?()->show(tab):actions::routes);
        body.addView(retry);
        if(rows.isEmpty() && container.isShown() && active!=null && active.hasFocus())retry.requestFocus();
        retry.setOnKeyListener((v,k,e)->{
            if(k==KeyEvent.KEYCODE_DPAD_UP && e.getAction()==KeyEvent.ACTION_DOWN && active!=null)
                return active.requestFocus();
            return false;
        });
    }

    private View message(int id){
        TextView note=text(activity.getString(id),15,TvStyle.MUTED);
        note.setGravity(Gravity.CENTER);
        body.addView(note,new LinearLayout.LayoutParams(-1,dp(76)));
        return note;
    }

    private void focusFirst(){
        if(!rows.isEmpty())rows.get(0).requestFocus();
        else if(active!=null)active.requestFocus();
    }

    private void row(String title,List<Video> items){
        if(full){
            TextView heading=text(title,18,TvStyle.TEXT);
            heading.setPadding(dp(6),dp(8),0,dp(5));
            body.addView(heading);
        }
        // Only inflate covers for the visible four cards. Move the window at its edges.
        int rowIndex=rows.size();
        LinearLayout cards=box(false);
        cards.setFocusable(true);
        cards.setDescendantFocusability(LinearLayout.FOCUS_BLOCK_DESCENDANTS);
        body.addView(cards,new LinearLayout.LayoutParams(-1,-2));
        rows.add(cards);
        class Belt {
            int index,offset;
            void draw(){
                cards.removeAllViews();
                for(int i=offset;i<Math.min(items.size(),offset+4);i++){
                    Video v=items.get(i);
                    LinearLayout tile=box(true);
                    tile.setPadding(dp(5),dp(6),dp(5),dp(4));
                    FrameLayout cover=new FrameLayout(activity);
                    cover.setPadding(dp(3),dp(3),dp(3),dp(3));
                    cover.setBackground(style.surface(TvStyle.GRAPHITE,style.itemRadius(),
                            Color.TRANSPARENT,2));
                    ImageView image=new ImageView(activity);
                    image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    image.setBackground(style.surface(TvStyle.TILE,style.itemRadius()-2,0));
                    image.setClipToOutline(true);
                    cover.addView(image,new FrameLayout.LayoutParams(-1,-1));
                    catalog.cover(image,v);
                    int seconds=library.position(v);
                    String badge=v.live()?label(Tab.LIVE):v.duration();
                    if(seconds>0)badge=String.format(java.util.Locale.ROOT,"%d:%02d",seconds/60,seconds%60)
                            +(badge.isEmpty()?"":" / "+badge);
                    if(!badge.isEmpty()){
                        TextView stamp=text(badge,11,Color.WHITE);
                        stamp.setBackground(style.surface(v.live()?0xffda1938:0xcc050609,5,0));
                        stamp.setPadding(dp(5),dp(1),dp(5),dp(1));
                        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END);
                        lp.setMargins(0,0,dp(6),dp(6));
                        cover.addView(stamp,lp);
                    }
                    if(seconds>0 && !v.duration().isEmpty()){
                        int total=0;
                        try {
                            for(String n:v.duration().split(":"))total=total*60+Integer.parseInt(n);
                        }catch(NumberFormatException ignored){total=0;}
                        if(total>0){
                            View progress=new View(activity);
                            progress.setBackgroundColor(0xffff2145);
                            int length=(int)((cardWidth-dp(16))*Math.min(1f,(float)seconds/total));
                            cover.addView(progress,new FrameLayout.LayoutParams(length,dp(3),Gravity.BOTTOM|Gravity.START));
                        }
                    }
                    tile.addView(cover,new LinearLayout.LayoutParams(-1,(cardWidth-dp(10))*9/16));
                    TextView name=text(v.title(),14,TvStyle.TEXT);
                    name.setPadding(dp(3),dp(4),dp(3),0);
                    tile.addView(name);
                    TextView by=text(v.author(),12,TvStyle.MUTED);
                    by.setPadding(dp(3),0,0,0);
                    tile.addView(by);
                    cards.addView(tile,new LinearLayout.LayoutParams(cardWidth,-2));
                }
                highlight();
            }
            void highlight(){
                cards.setContentDescription(items.get(index).title());
                for(int i=0;i<cards.getChildCount();i++){
                    View cover=((LinearLayout)cards.getChildAt(i)).getChildAt(0);
                    ((GradientDrawable)cover.getBackground()).setStroke(dp(2),
                            cards.hasFocus() && i+offset==index?Color.WHITE:Color.TRANSPARENT);
                }
            }
            boolean move(int k){
                if(k==KeyEvent.KEYCODE_DPAD_LEFT || k==KeyEvent.KEYCODE_DPAD_RIGHT){
                    if(index==0 && full && k==KeyEvent.KEYCODE_DPAD_LEFT)return active!=null && active.requestFocus();
                    index=Math.max(0,Math.min(items.size()-1,index+(k==KeyEvent.KEYCODE_DPAD_LEFT?-1:1)));
                    int old=offset;
                    offset=Math.max(index-3,Math.min(offset,index));
                    if(offset!=old)draw();else highlight();
                    return true;
                }
                if(k==KeyEvent.KEYCODE_DPAD_UP){
                    if(rowIndex>0)return rows.get(rowIndex-1).requestFocus();
                    if(tab==Tab.UPDATES && full)return false;
                    return active!=null && active.requestFocus();
                }
                if(k==KeyEvent.KEYCODE_DPAD_DOWN){
                    if(rowIndex+1<rows.size())return rows.get(rowIndex+1).requestFocus();
                    if(!full && related==null)home();
                    return true;
                }
                return false;
            }
        }
        Belt belt=new Belt();
        redraw.add(belt::draw);
        belt.draw();
        cards.setOnFocusChangeListener((v,focus)->belt.highlight());
        cards.setOnKeyListener((v,k,e)->e.getAction()==KeyEvent.ACTION_DOWN && belt.move(k));
        cards.setOnClickListener(v->actions.fromRow(items,belt.index));
        cards.setOnLongClickListener(v->{actions.more(items.get(belt.index));return true;});
        if(rowIndex==0 && active!=null && active.hasFocus())cards.requestFocus();
    }

    private void search(){
        EditText input=new EditText(activity);
        input.setSingleLine();
        input.setHint(R.string.yt_input);
        input.setText(query);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(2048)});
        AlertDialog d=new AlertDialog.Builder(activity).setTitle(R.string.yt_search).setView(input)
                .setNegativeButton(R.string.action_back,null)
                .setNeutralButton(R.string.yt_phone,(dialog,which)->actions.phone())
                .setPositiveButton(R.string.yt_search,null).create();
        d.show();
        Button ok=d.getButton(AlertDialog.BUTTON_POSITIVE);
        ok.setOnClickListener(v->{
            String value=input.getText().toString().trim();
            if(value.isEmpty())return;
            if(value.contains("://")){
                try{
                    Video link=Video.link(value);
                    d.dismiss();
                    actions.play(link);
                }catch(IllegalArgumentException bad){input.setError(activity.getString(R.string.yt_invalid));}
            }else{
                query=value.substring(0,Math.min(value.length(),120));
                full=true;
                d.dismiss();
                show(Tab.SEARCH);
            }
        });
        input.setOnEditorActionListener((v,action,event)->{
            if(action!=EditorInfo.IME_ACTION_SEARCH)return false;
            ok.performClick();
            return true;
        });
    }
}

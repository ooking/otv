package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.os.Handler;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.xiaomitv.dtmb.TubeLibrary.Video;
import com.xiaomitv.dtmb.TvComponents.ChoiceSheet;
import com.xiaomitv.dtmb.TvComponents.ChoiceSheet.Option;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Account controls stay on the TV, including the device code and every confirmation for a remote write. */
final class TubeAccountPanel implements TubeAccount.Listener {
    final TubeAccount account;
    private final Activity activity;
    private final TvStyle style;
    private final Supplier<TubeBrowser> browser;
    private Dialog dialog;
    private boolean menu,login;

    TubeAccountPanel(Activity activity,TvStyle style,IptvNetwork network,Handler main,Supplier<TubeBrowser> browser){
        this.activity=activity;
        this.style=style;
        this.browser=browser;
        account=new TubeAccount(activity,network,main,this);
    }

    private String text(int id){return activity.getString(id);}
    private void toast(int id){Toast.makeText(activity,id,Toast.LENGTH_LONG).show();}
    private Option option(int id,Runnable click){return new Option(text(id),false,click);}
    private void dismiss(){
        menu=false;
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }
    void close(){
        dismiss();
        if(login)account.cancel();
        login=false;
    }
    private void show(String title,String subtitle,List<Option> options){
        dismiss();
        dialog=ChoiceSheet.show(activity,style,title,subtitle,options);
        dialog.setOnCancelListener(d->menu=false);
    }

    void open(){
        if(!account.signedIn()){
            List<Option> choices=new ArrayList<>();
            if(account.configured()){
                choices.add(option(R.string.yt_sign_in,()->signIn(false)));
                choices.add(option(R.string.yt_sign_in_edit,()->signIn(true)));
            }
            choices.add(option(R.string.yt_config, this::configure));
            show(text(R.string.yt_account),text(account.configured()?R.string.yt_scope:R.string.yt_setup),choices);
            return;
        }
        account.refreshIfNeeded();
        display();
    }

    private void display(){
        TubeSync data=account.snapshot();
        List<Option> choices=new ArrayList<>();
        if(data!=null){
            choices.add(option(R.string.yt_cloud_channels,()->pages(R.string.yt_cloud_channels,data.channels,
                    TubeSync.Channel::title,c->browser.get().author(c.title(),c.id()),0)));
            choices.add(option(R.string.yt_likes,()->browser.get().cloud(text(R.string.yt_likes),data.likes)));
            choices.add(option(R.string.yt_playlists,()->pages(R.string.yt_playlists,data.playlists,
                    TubeSync.Playlist::title,p->{
                        if(account.busy()){toast(R.string.yt_syncing);return;}
                        TubeBrowser origin=browser.get();
                        int version=origin.revision();
                        account.playlist(p,videos->{
                            if(origin==browser.get() && origin.visibleAt(version))origin.cloud(p.title(),videos);
                        });
                        toast(R.string.usage_loading);
                    },0)));
        }
        choices.add(option(account.busy()?R.string.yt_syncing:R.string.yt_sync,()->{
            account.sync();
            display();
        }));
        choices.add(option(R.string.yt_logout,()->confirm(text(R.string.yt_logout),text(R.string.yt_logout_help),()->{
            account.logout();
            toast(R.string.yt_signed_out);
        })));
        String sub=data==null?text(account.busy()?R.string.yt_syncing:R.string.yt_sync_error)
                :activity.getString(R.string.yt_counts,data.channels.size(),data.likes.size(),data.playlists.size());
        show(data==null?text(R.string.yt_account):data.name,sub,choices);
        menu=true;
        dialog.setOnDismissListener(d->{if(dialog==d)menu=false;});
    }

    private <T> void pages(int label,List<T> values,Function<T,String> name,Consumer<T> open,int start){
        if(values.isEmpty()){toast(R.string.yt_cloud_empty);return;}
        List<Option> options=new ArrayList<>();
        int end=Math.min(values.size(),start+15);
        if(start>0)options.add(option(R.string.yt_page_prev,()->pages(label,values,name,open,start-15)));
        for(T value:values.subList(start,end))
            options.add(new Option(name.apply(value),false,()->open.accept(value)));
        if(end<values.size())options.add(option(R.string.yt_page_next,()->pages(label,values,name,open,end)));
        show(text(label),(start+1)+"–"+end+" / "+values.size(),options);
    }

    private void confirm(String title,String sub,Runnable action){
        List<Option> choices=new ArrayList<>();
        choices.add(option(R.string.action_back,null));
        choices.add(new Option(title,false,action));
        show(title,sub,choices);
    }

    void options(List<Option> choices,Video video){
        TubeSync data=account.snapshot();
        if(data==null || !account.editable())return;
        boolean liked=data.likes.stream().anyMatch(v->v.id().equals(video.id()));
        int rating=liked?R.string.yt_unlike:R.string.yt_like;
        choices.add(option(rating,()->confirm(text(rating),data.name+" · "+video.title(),
                ()->account.write(api->api.like(video.id(),!liked),()->toast(R.string.yt_updated)))));
        if(video.owner().isEmpty())return;
        String id=data.subscription(video.owner());
        int follow=id.isEmpty()?R.string.yt_subscribe:R.string.yt_unsubscribe;
        choices.add(option(follow,()->confirm(text(follow),data.name+" · "+video.author(),
                ()->account.write(api->api.subscribe(video.owner(),id),()->toast(R.string.yt_updated)))));
    }

    private void configure(){
        LinearLayout form=new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad=style.dp(20);
        form.setPadding(pad,pad,pad,pad);
        EditText id=new EditText(activity),secret=new EditText(activity);
        id.setHint("Client ID");
        secret.setHint("Client secret");
        secret.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        for(EditText field:new EditText[]{id,secret}){
            field.setSingleLine();
            field.setSaveEnabled(false);
            field.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
            field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(512)});
            form.addView(field);
        }
        AlertDialog setup=new AlertDialog.Builder(activity).setTitle(R.string.yt_config).setMessage(R.string.yt_setup)
                .setView(form).setNegativeButton(R.string.action_back,null)
                .setPositiveButton(android.R.string.ok,null).create();
        dismiss();
        dialog=setup;
        setup.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setup.show();
        setup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String key=id.getText().toString().trim(),value=secret.getText().toString().trim();
            if(!TubeAccount.valid(key,value)){secret.setError(text(R.string.yt_client_error));return;}
            secret.setText("");
            dismiss();
            account.configure(key,value,this::open);
        });
    }

    private void signIn(boolean edit){
        if(account.busy()){toast(R.string.yt_syncing);return;}
        login=true;
        deviceCode("","");
        account.login(edit);
    }

    @Override public void deviceCode(String url,String code){
        dismiss();
        LinearLayout card=new LinearLayout(activity);
        int pad=style.dp(22);
        card.setPadding(pad,pad,pad,pad);
        card.setGravity(Gravity.CENTER_VERTICAL);
        if(!url.isEmpty()){
            try{
                ImageView qr=new ImageView(activity);
                qr.setImageBitmap(PhonePairing.qrCode(url));
                card.addView(qr,new LinearLayout.LayoutParams(style.dp(164),style.dp(164)));
            }catch(Exception ignored){ /* The visible verification URL also works without a camera. */ }
        }
        LinearLayout body=new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(pad,0,0,0);
        card.addView(body,new LinearLayout.LayoutParams(0,-2,1));
        TextView heading=style.text(20,TvStyle.TEXT,true);
        heading.setText(R.string.yt_sign_in_title);
        body.addView(heading);
        TextView help=style.text(14,TvStyle.MUTED,false);
        help.setText(url.isEmpty()?text(R.string.usage_loading):text(R.string.yt_code_help)+"\n"+url);
        body.addView(help);
        TextView number=style.text(27,TvStyle.TEXT,true);
        number.setText(code);
        number.setPadding(0,style.dp(6),0,style.dp(10));
        body.addView(number);
        Button cancel=style.capsuleButton(text(R.string.action_back),this::close);
        body.addView(cancel);
        dialog=TvComponents.ModalCard.show(activity,style,card,660);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnCancelListener(d->close());
        cancel.requestFocus();
    }

    @Override public void connected(){
        login=false;
        dismiss();
        if(browser.get()!=null)display();
    }
    @Override public void failed(int message){
        if(login || message==R.string.yt_expired)close();
        toast(message);
    }
    @Override public void changed(){
        if(browser.get()!=null)browser.get().accountChanged();
        if(menu && account.signedIn())display();
    }
}

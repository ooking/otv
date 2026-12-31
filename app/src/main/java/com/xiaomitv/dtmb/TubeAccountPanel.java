package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.SystemClock;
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

/** 电视端账号管理与设备码授权面板：保留完整本机安全边界，优化扫码、倒计时、重试与菜单回退体验。 */
final class TubeAccountPanel implements TubeAccount.Listener {
    final TubeAccount account;
    private final Activity activity;
    private final TvStyle style;
    private final Handler main;
    private final Supplier<TubeBrowser> browser;
    private final Runnable openPhone;
    private Dialog dialog;
    private boolean menu, login, pendingEdit;
    private long codeDeadlineMs;
    private TextView countdownView;
    private final Runnable tickCountdown=new Runnable(){
        @Override public void run(){
            if(!login || countdownView==null || dialog==null || !dialog.isShowing())return;
            long leftSec=(codeDeadlineMs-SystemClock.elapsedRealtime())/1000L;
            if(leftSec<=0){
                showLoginError(R.string.yt_code_expired);
                return;
            }
            countdownView.setText(activity.getString(R.string.yt_code_expires,TubeControls.time((int)leftSec)));
            main.postDelayed(this,1000L);
        }
    };

    TubeAccountPanel(Activity activity,TvStyle style,IptvNetwork network,Handler main,
                     Supplier<TubeBrowser> browser,Runnable openPhone){
        this.activity=activity;
        this.style=style;
        this.main=main;
        this.browser=browser;
        this.openPhone=openPhone;
        account=new TubeAccount(activity,network,main,this);
    }

    /** 手机管理页保存 OAuth 凭据成功后，电视端立即给出提示并刷新已打开的面板。 */
    void onConfiguredFromPhone(){
        toast(R.string.yt_config_saved);
        if(dialog!=null && dialog.isShowing() && !account.signedIn())open();
    }

    private String text(int id){return activity.getString(id);}
    private void toast(int id){
        if(id==R.string.yt_syncing && account.busy() && browser.get()!=null){
            browser.get().showAccountLoading(id);
            return;
        }
        Toast.makeText(activity,id,Toast.LENGTH_LONG).show();
    }
    private Option option(int id,Runnable click){return new Option(text(id),false,click);}
    private void stopCountdown(){
        main.removeCallbacks(tickCountdown);
        countdownView=null;
    }
    private void dismiss(){
        stopCountdown();
        menu=false;
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }
    void close(){
        dismiss();
        if(login)account.cancel();
        login=false;
    }
    private void show(String title,String subtitle,List<Option> options,Runnable onBack){
        show(title,subtitle,options,onBack,0);
    }
    private void show(String title,String subtitle,List<Option> options,Runnable onBack,int focusLabel){
        dismiss();
        dialog=ChoiceSheet.show(activity,style,title,subtitle,options,
                ChoiceSheet.indexOf(activity,options,focusLabel));
        dialog.setOnCancelListener(d->{
            if(dialog==d)dialog=null;
            menu=false;
            if(onBack!=null)onBack.run();
        });
    }

    void open(){
        if(!account.signedIn()){
            List<Option> choices=new ArrayList<>();
            if(account.configured()){
                choices.add(new Option(text(R.string.yt_sign_in),text(R.string.yt_recommended),false,()->signIn(false)));
                choices.add(option(R.string.yt_sign_in_edit,()->signIn(true)));
            }
            if(openPhone!=null){
                choices.add(new Option(text(R.string.yt_config_phone),text(R.string.yt_config_phone_sub),false,()->{
                    dismiss();
                    openPhone.run();
                }));
            }
            choices.add(option(R.string.yt_config,this::configure));
            show(text(R.string.yt_account),text(account.configured()?R.string.yt_scope:R.string.yt_setup),choices,null);
            return;
        }
        account.refreshIfNeeded();
        display();
    }

    private void display(){display(0);}

    private void display(int focusLabel){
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
                        if(origin==null || !account.signedIn())return;
                        int version=origin.interaction();
                        account.playlist(p,videos->{
                            if(origin==browser.get() && origin.visibleAt(version))origin.cloud(p.title(),videos);
                        });
                        origin.showAccountLoading(R.string.usage_loading);
                    },0)));
        }
        boolean syncing=account.busy();
        choices.add(new Option(text(syncing?R.string.yt_syncing:R.string.yt_sync),"",false,()->{
            account.sync();
            display();
        },syncing));
        choices.add(option(R.string.yt_logout,()->confirm(text(R.string.yt_logout),text(R.string.yt_logout_help),()->{
            account.logout();
            toast(R.string.yt_signed_out);
        },()->display(R.string.yt_logout))));
        String mode=text(account.editable()?R.string.yt_mode_edit:R.string.yt_mode_read);
        String detail=data==null?(syncing?"":text(R.string.yt_sync_error))
                :activity.getString(R.string.yt_counts,data.channels.size(),data.likes.size(),data.playlists.size());
        show(data==null?text(R.string.yt_account):data.name,detail.isEmpty()?mode:mode+"\n"+detail,choices,null,focusLabel);
        menu=true;
        dialog.setOnDismissListener(d->{if(dialog==d)menu=false;});
    }

    private <T> void pages(int label,List<T> values,Function<T,String> name,Consumer<T> open,int start){
        if(values.isEmpty()){
            toast(R.string.yt_cloud_empty);
            display(label);
            return;
        }
        List<Option> options=new ArrayList<>();
        int end=Math.min(values.size(),start+15);
        if(start>0)options.add(option(R.string.yt_page_prev,()->pages(label,values,name,open,start-15)));
        for(T value:values.subList(start,end))
            options.add(new Option(name.apply(value),false,()->open.accept(value)));
        if(end<values.size())options.add(option(R.string.yt_page_next,()->pages(label,values,name,open,end)));
        // 分页列表按返回键回到账号主面板，而不是直接关闭
        show(text(label),(start+1)+"–"+end+" / "+values.size(),options,()->display(label));
    }

    private void confirm(String title,String sub,Runnable action,Runnable onBack){
        List<Option> choices=new ArrayList<>();
        choices.add(option(R.string.action_back,onBack));
        choices.add(new Option(title,false,action));
        show(title,sub,choices,onBack);
    }

    void options(List<Option> choices,Video video,Runnable onBack){
        TubeSync data=account.snapshot();
        if(data==null || !account.editable())return;
        boolean liked=data.likes.stream().anyMatch(v->v.id().equals(video.id()));
        int rating=liked?R.string.yt_unlike:R.string.yt_like;
        choices.add(option(rating,()->confirm(text(rating),data.name+" · "+video.title(),
                ()->account.write(api->api.like(video.id(),!liked),()->toast(R.string.yt_updated)),onBack)));
        if(video.owner().isEmpty())return;
        String id=data.subscription(video.owner());
        int follow=id.isEmpty()?R.string.yt_subscribe:R.string.yt_unsubscribe;
        choices.add(option(follow,()->confirm(text(follow),data.name+" · "+video.author(),
                ()->account.write(api->api.subscribe(video.owner(),id),()->toast(R.string.yt_updated)),onBack)));
    }

    /** tvOS 毛玻璃风格 OAuth 客户端配置弹窗，支持分项校验定位与返回上一级菜单。 */
    private void configure(){
        dismiss();
        LinearLayout card=new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad=style.dp(24);
        card.setPadding(pad,pad,pad,pad);

        TextView heading=style.text(20,TvStyle.TEXT,true);
        heading.setText(R.string.yt_config);
        card.addView(heading);

        TextView help=style.text(13,TvStyle.MUTED,false);
        help.setText(R.string.yt_setup);
        help.setPadding(0,style.dp(6),0,style.dp(14));
        card.addView(help);

        EditText id=new EditText(activity), secret=new EditText(activity);
        id.setHint("Client ID (xxx.apps.googleusercontent.com)");
        secret.setHint("Client secret");
        secret.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        for(EditText field:new EditText[]{id,secret}){
            field.setSingleLine();
            field.setSaveEnabled(false);
            field.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
            field.setTextColor(TvStyle.TEXT);
            field.setHintTextColor(TvStyle.MUTED);
            field.setBackground(style.surface(TvStyle.TILE,10,TvStyle.GLASS_STROKE));
            field.setPadding(style.dp(14),style.dp(10),style.dp(14),style.dp(10));
            field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(512)});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
            lp.bottomMargin=style.dp(10);
            card.addView(field,lp);
        }

        LinearLayout buttons=new LinearLayout(activity);
        buttons.setGravity(Gravity.END);
        LinearLayout.LayoutParams btnRowLp=new LinearLayout.LayoutParams(-1,-2);
        btnRowLp.topMargin=style.dp(6);

        Button cancel=style.capsuleButton(text(R.string.action_back),()->{dismiss();open();});
        Button save=style.capsuleButton(text(android.R.string.ok),()->{
            String key=id.getText().toString().trim(), value=secret.getText().toString().trim();
            if(!TubeAccount.validId(key)){
                id.setError(text(R.string.yt_client_id_error));
                id.requestFocus();
                return;
            }
            if(!TubeAccount.validSecret(value)){
                secret.setError(text(R.string.yt_client_secret_error));
                secret.requestFocus();
                return;
            }
            secret.setText("");
            dismiss();
            account.configure(key,value,this::open);
        });
        LinearLayout.LayoutParams saveLp=new LinearLayout.LayoutParams(-2,-2);
        saveLp.leftMargin=style.dp(10);
        buttons.addView(cancel);
        buttons.addView(save,saveLp);
        card.addView(buttons,btnRowLp);

        dialog=TvComponents.ModalCard.show(activity,style,card,600);
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnCancelListener(d->{
            if(dialog==d)dialog=null;
            open();
        });
        id.requestFocus();
    }

    private void signIn(boolean edit){
        if(account.busy()){toast(R.string.yt_syncing);return;}
        pendingEdit=edit;
        login=true;
        deviceCode("","",0);
        account.login(edit);
    }

    @Override public void deviceCode(String url,String code,long expiresAtMs){
        dismiss();
        LinearLayout card=new LinearLayout(activity);
        int pad=style.dp(24);
        card.setPadding(pad,pad,pad,pad);
        card.setGravity(Gravity.CENTER_VERTICAL);

        boolean loading=url.isEmpty();
        if(!loading){
            // 纯白圆角二维码托盘，提升电视暗室环境下的手机扫码识别率
            try{
                LinearLayout tray=new LinearLayout(activity);
                tray.setGravity(Gravity.CENTER);
                tray.setBackground(style.surface(Color.WHITE,14,Color.TRANSPARENT));
                int trayPad=style.dp(10);
                tray.setPadding(trayPad,trayPad,trayPad,trayPad);
                ImageView qr=new ImageView(activity);
                qr.setImageBitmap(PhonePairing.qrCode(url));
                tray.addView(qr,new LinearLayout.LayoutParams(style.dp(164),style.dp(164)));
                LinearLayout.LayoutParams trayLp=new LinearLayout.LayoutParams(-2,-2);
                trayLp.rightMargin=style.dp(22);
                card.addView(tray,trayLp);
            }catch(Exception ignored){ /* 扫码框失败时仍可通过下方网址手动输入 */ }
        }

        LinearLayout body=new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        card.addView(body,new LinearLayout.LayoutParams(0,-2,1));

        TextView heading=style.text(20,TvStyle.TEXT,true);
        heading.setText(R.string.yt_sign_in_title);
        body.addView(heading);

        if(loading){
            OtvLoading pending=OtvLoading.inline(activity,style,text(R.string.usage_loading));
            pending.setPadding(0,style.dp(10),0,style.dp(10));
            body.addView(pending);
        }else{
            TextView help=style.text(14,TvStyle.MUTED,false);
            help.setText(text(R.string.yt_code_help)+"\n"+url);
            help.setPadding(0,style.dp(6),0,style.dp(6));
            body.addView(help);

            TextView number=style.text(30,Color.WHITE,true);
            number.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
            number.setLetterSpacing(0.14f);
            number.setText(code);
            number.setPadding(0,style.dp(4),0,style.dp(6));
            body.addView(number);

            countdownView=style.text(13,style.accentColor(),true);
            countdownView.setFontFeatureSettings("tnum");
            countdownView.setPadding(0,0,0,style.dp(12));
            body.addView(countdownView);
            codeDeadlineMs=expiresAtMs;
            main.post(tickCountdown);
        }

        Button cancel=style.capsuleButton(text(R.string.action_back),this::close);
        LinearLayout.LayoutParams cancelLp=new LinearLayout.LayoutParams(-2,-2);
        cancelLp.topMargin=style.dp(4);
        body.addView(cancel,cancelLp);

        dialog=TvComponents.ModalCard.show(activity,style,card,680);
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnCancelListener(d->close());
        cancel.requestFocus();
    }

    /** 设备码过期或授权失败时在弹窗内直接提供一键重刷，无需退回侧栏重走流程。 */
    private void showLoginError(int message){
        stopCountdown();
        account.cancel();
        login=false;
        dismiss();
        LinearLayout card=new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad=style.dp(24);
        card.setPadding(pad,pad,pad,pad);

        TextView heading=style.text(20,TvStyle.TEXT,true);
        heading.setText(R.string.yt_sign_in_title);
        card.addView(heading);

        TextView err=style.text(14,TvStyle.MUTED,false);
        err.setText(message);
        err.setPadding(0,style.dp(8),0,style.dp(18));
        card.addView(err);

        LinearLayout actions=new LinearLayout(activity);
        actions.setGravity(Gravity.END);
        Button backBtn=style.capsuleButton(text(R.string.action_back),this::close);
        Button retryBtn=style.capsuleButton(text(R.string.yt_retry_code),()->signIn(pendingEdit));
        LinearLayout.LayoutParams retryLp=new LinearLayout.LayoutParams(-2,-2);
        retryLp.leftMargin=style.dp(10);
        actions.addView(backBtn);
        actions.addView(retryBtn,retryLp);
        card.addView(actions);

        dialog=TvComponents.ModalCard.show(activity,style,card,540);
        dialog.setOnCancelListener(d->close());
        retryBtn.requestFocus();
    }

    @Override public void connected(){
        login=false;
        dismiss();
        TubeSync data=account.snapshot();
        Toast.makeText(activity,activity.getString(R.string.yt_signed_in,
                data!=null && !data.name.isEmpty()?data.name:text(R.string.yt_account)),Toast.LENGTH_SHORT).show();
        if(browser.get()!=null)display();
    }
    @Override public void failed(int message){
        if(login){
            showLoginError(message);
            return;
        }
        if(message==R.string.yt_expired)close();
        toast(message);
    }
    @Override public void changed(){
        if(browser.get()!=null)browser.get().accountChanged();
        if(menu && account.signedIn())display();
    }
}

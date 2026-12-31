package com.xiaomitv.dtmb;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import okhttp3.HttpUrl;
import org.json.JSONObject;

/** One TV identity. UI state lives on the main thread, OAuth and Keystore work on one worker. */
final class TubeAccount {
    interface Listener {
        void changed();
        void failed(int message);
        void deviceCode(String url,String code,long expiresAtMs);
        void connected();
    }
    interface Action {void run(TubeApi api)throws Exception;}
    private interface Task {Runnable run(TubeApi api)throws Exception;}
    private final DeviceCipher cipher=new DeviceCipher("otv.youtube.v1");
    private final SharedPreferences prefs;
    private final Handler main;
    private final Listener listener;
    private final IptvNetwork network;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private TubeApi job;
    private Future<?> future;
    private String access;
    private long expires;
    private TubeSync data;
    private boolean signingIn;
    private boolean writing;

    TubeAccount(Context context,IptvNetwork network,Handler main,Listener listener){
        prefs=context.getSharedPreferences("youtube_oauth",Context.MODE_PRIVATE);
        this.main=main;
        this.network=network;
        this.listener=listener;
    }

    boolean configured(){
        return prefs.contains("client") || valid(BuildConfig.YOUTUBE_TV_CLIENT_ID,BuildConfig.YOUTUBE_TV_CLIENT_SECRET);
    }
    static boolean validId(String id){
        return id!=null && id.matches("[A-Za-z0-9_-]{3,256}\\.apps\\.googleusercontent\\.com");
    }
    static boolean validSecret(String secret){
        return secret!=null && secret.matches("[A-Za-z0-9._-]{3,512}");
    }
    static boolean valid(String id,String secret){
        return validId(id) && validSecret(secret);
    }
    boolean signedIn(){return prefs.contains("session");}
    boolean editable(){return signedIn() && prefs.getBoolean("edit",false);}
    boolean busy(){return job!=null;}
    TubeSync snapshot(){return data;}

    private String encrypt(JSONObject value)throws Exception{
        return Base64.encodeToString(cipher.seal(value.toString().getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
    }
    private JSONObject read(String key)throws Exception{
        try{
            byte[] encrypted=Base64.decode(prefs.getString(key,""),Base64.NO_WRAP);
            return new JSONObject(new String(cipher.unseal(encrypted),StandardCharsets.UTF_8));
        }catch(Exception invalid){
            throw new TubeApi.Failure(key.equals("client")?R.string.yt_client_error:R.string.yt_expired);
        }
    }
    private JSONObject client()throws Exception{
        if(prefs.contains("client"))return read("client");
        return new JSONObject().put("id",BuildConfig.YOUTUBE_TV_CLIENT_ID)
                .put("secret",BuildConfig.YOUTUBE_TV_CLIENT_SECRET);
    }

    private void start(Task task){
        if(busy()){listener.failed(R.string.yt_syncing);return;}
        TubeApi operation=new TubeApi(network);
        job=operation;
        future=worker.submit(()->{
            try{
                Runnable publish=task.run(operation);
                main.post(()->finish(operation,publish));
            }catch(Exception failure){
                int reason=failure instanceof TubeApi.Failure f?f.message:R.string.yt_sync_error;
                main.post(()->finish(operation,()->{
                    if(reason==R.string.yt_expired)clear();
                    listener.failed(reason);
                }));
            }finally{operation.close();}
        });
    }

    private void finish(TubeApi operation,Runnable result){
        if(job!=operation)return;
        job=null;
        signingIn=false;
        writing=false;
        result.run();
        listener.changed();
    }

    void configure(String id,String secret,Runnable done){
        configure(id,secret,done,null);
    }

    void configure(String id,String secret,Runnable done,Runnable onError){
        if(signedIn() || !valid(id,secret)){
            if(onError!=null)onError.run();
            else listener.failed(R.string.yt_client_error);
            return;
        }
        if(busy()){
            if(onError!=null)onError.run();
            else listener.failed(R.string.yt_syncing);
            return;
        }
        start(api->{
            String encrypted=encrypt(new JSONObject().put("id",id).put("secret",secret));
            return ()->{prefs.edit().putString("client",encrypted).apply();if(done!=null)done.run();};
        });
    }

    void login(boolean edit){
        if(busy() || signedIn() || !configured())return;
        signingIn=true;
        start(api->{
            JSONObject config=client();
            String id=config.getString("id");
            String scope=edit?TubeApi.EDIT:TubeApi.READ;
            JSONObject device=api.oauth("device/code","client_id",id,"scope",scope);
            String url=device.getString("verification_url");
            HttpUrl verify=HttpUrl.get(url);
            if(!verify.isHttps() || verify.port()!=443 || !verify.username().isEmpty()
                    || !verify.password().isEmpty() || !(verify.host().equals("google.com")
                    || verify.host().endsWith(".google.com")))throw new TubeApi.Failure(R.string.yt_client_error);
            String code=device.getString("user_code");
            long end=SystemClock.elapsedRealtime()+Math.min(3600,device.getInt("expires_in"))*1000L;
            long delay=Math.max(5,device.optInt("interval",5))*1000L;
            main.post(()->{if(job==api)listener.deviceCode(url,code,end);});
            while(SystemClock.elapsedRealtime()+delay<end){
                Thread.sleep(delay);
                if(SystemClock.elapsedRealtime()>=end)break;
                JSONObject tokens=api.oauth("token","client_id",id,"client_secret",config.getString("secret"),
                        "device_code",device.getString("device_code"),"grant_type","urn:ietf:params:oauth:grant-type:device_code");
                String error=tokens.optString("error");
                if(error.equals("slow_down")){delay+=5000;continue;}
                if(error.equals("authorization_pending"))continue;
                List<String> scopes=Arrays.asList(tokens.optString("scope",scope).split(" "));
                if(!scopes.contains(TubeApi.READ) && !scopes.contains(TubeApi.EDIT))
                    throw new TubeApi.Failure(R.string.yt_forbidden);
                String encrypted=encrypt(new JSONObject().put("id",id).put("refresh",tokens.getString("refresh_token")));
                String token=tokens.getString("access_token");
                long until=expiry(tokens);
                return ()->{
                    prefs.edit().putString("session",encrypted).putBoolean("edit",edit && scopes.contains(TubeApi.EDIT)).apply();
                    access=token;
                    expires=until;
                    sync();
                    listener.connected();
                };
            }
            throw new TubeApi.Failure(R.string.yt_expired);
        });
    }

    private static long expiry(JSONObject tokens){
        return SystemClock.elapsedRealtime()+Math.max(0,tokens.optInt("expires_in",3600)-90)*1000L;
    }

    private void authorized(Task task){
        if(!signedIn() || busy())return;
        String cached=access;
        long until=expires;
        start(api->{
            if(cached!=null && SystemClock.elapsedRealtime()<until){
                api.authorize(cached);
                return task.run(api);
            }
            JSONObject config=client(),session=read("session");
            if(!session.getString("id").equals(config.getString("id")))throw new TubeApi.Failure(R.string.yt_expired);
            JSONObject tokens=api.oauth("token","grant_type","refresh_token","client_id",config.getString("id"),
                    "client_secret",config.getString("secret"),"refresh_token",session.getString("refresh"));
            String token=tokens.getString("access_token");
            long fresh=expiry(tokens);
            api.authorize(token);
            Runnable publish=task.run(api);
            return ()->{access=token;expires=fresh;publish.run();};
        });
    }

    void refreshIfNeeded(){
        if(data==null || SystemClock.elapsedRealtime()-data.fetched>15*60*1000L)sync();
    }
    void sync(){
        authorized(api->{
            TubeSync updated=TubeSync.load(api);
            return ()->data=updated;
        });
    }
    void playlist(TubeSync.Playlist playlist,Consumer<List<TubeLibrary.Video>> done){
        if(busy()){listener.failed(R.string.yt_syncing);return;}
        authorized(api->{
            List<TubeLibrary.Video> videos=TubeSync.items(api,playlist);
            return ()->done.accept(videos);
        });
    }
    void write(Action action,Runnable done){
        if(!editable() || data==null || busy()){listener.failed(R.string.yt_syncing);return;}
        writing=true;
        authorized(api->{
            action.run(api);
            return ()->{done.run();sync();};
        });
    }

    private void clear(){
        prefs.edit().remove("session").remove("edit").apply();
        access=null;
        expires=0;
        data=null;
    }
    void logout(){
        cancel();
        clear();
        listener.changed();
    }

    void cancel(){
        if(job!=null){
            job.close();
            job=null;
            future.cancel(true);
        }
        signingIn=false;
        writing=false;
    }
    void networkChanged(){
        if(!busy())return;
        boolean pending=signingIn || writing;
        cancel();
        if(pending)listener.failed(R.string.yt_sync_error);
        if(signedIn())sync();
    }
    void destroy(){cancel();worker.shutdownNow();}
}

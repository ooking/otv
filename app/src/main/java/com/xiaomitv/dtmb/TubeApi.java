package com.xiaomitv.dtmb;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** One cancelable operation. No cookies, OAuth redirects, third-party hosts or automatic write retries. */
final class TubeApi {
    static final String READ="https://www.googleapis.com/auth/youtube.readonly";
    static final String EDIT="https://www.googleapis.com/auth/youtube";
    private static final String AUTH="https://oauth2.googleapis.com/";
    private static final String DATA="https://youtube.googleapis.com/youtube/v3/";
    private final IptvNetwork network;
    private volatile boolean stopped;
    private volatile OkHttpClient client;
    private String selected;
    private String bearer;

    static final class Failure extends Exception {
        final int message;
        Failure(int message){this.message=message;}
    }

    TubeApi(IptvNetwork network){this.network=network;}

    static boolean allowed(HttpUrl url){
        return url.isHttps() && url.port()==443 && url.username().isEmpty() && url.password().isEmpty()
                && (url.host().equals("oauth2.googleapis.com") || url.host().equals("youtube.googleapis.com"));
    }

    void close(){
        stopped=true;
        OkHttpClient active=client;
        if(active!=null){
            active.dispatcher().cancelAll();
            active.dispatcher().executorService().execute(() -> {
                try { active.connectionPool().evictAll(); } catch (Throwable ignored) {}
            });
        }
    }

    private JSONObject exchange(Request request,boolean oauth)throws Exception{
        boolean read=request.method().equals("GET");
        List<String> routes=new ArrayList<>(network.tubeRoutes());
        if(selected!=null && routes.remove(selected))routes.add(0,selected);
        if(routes.isEmpty())throw new Failure(R.string.yt_no_proxy);
        for(String route:routes){
            if(stopped || Thread.currentThread().isInterrupted())throw new InterruptedException();
            if(!route.equals(selected)){
                try {
                    client=network.accountClient(route).newBuilder().retryOnConnectionFailure(false)
                            .callTimeout(18,TimeUnit.SECONDS).build();
                    selected=route;
                }catch(InterruptedException stop){throw stop;}
                catch(Exception unavailable){continue;}
            }
            if(stopped)throw new InterruptedException();
            try(Response response=client.newCall(request).execute()){
                if(response.code()==204)return new JSONObject();
                if(response.code()==401)throw new Failure(oauth?R.string.yt_client_error:R.string.yt_expired);
                if(response.code()==429)throw new Failure(R.string.yt_quota);
                if(response.code()>=500 && read)continue;
                // Google returns HTTP 428 while the user is entering the device code.
                boolean oauthStatus=oauth && (response.code()==400 || response.code()==403 || response.code()==428);
                if(!response.isSuccessful() && !oauthStatus)
                    throw new Failure(response.code()==403?R.string.yt_forbidden:R.string.yt_sync_error);
                byte[] bytes=IptvNetwork.bytes(response.body().byteStream(),2*1024*1024);
                JSONObject json=bytes.length==0?new JSONObject():new JSONObject(new String(bytes,StandardCharsets.UTF_8));
                if(!response.isSuccessful() && !json.has("error"))throw new Failure(R.string.yt_sync_error);
                return json;
            }catch(IOException failure){
                if(!read && !oauth)throw failure;
                selected=null;
            }
        }
        throw new Failure(R.string.yt_sync_error);
    }

    JSONObject oauth(String endpoint,String... fields)throws Exception{
        FormBody.Builder body=new FormBody.Builder();
        for(int i=0;i<fields.length;i+=2)body.add(fields[i],fields[i+1]);
        JSONObject result=exchange(new Request.Builder().url(AUTH+endpoint).post(body.build()).build(),true);
        switch(result.optString("error")){
            case "", "authorization_pending", "slow_down" -> {return result;}
            case "invalid_client","unauthorized_client","invalid_scope" -> throw new Failure(R.string.yt_client_error);
            case "invalid_grant","expired_token","access_denied" -> throw new Failure(R.string.yt_expired);
            default -> throw new Failure(R.string.yt_sync_error);
        }
    }

    void authorize(String access){bearer=access;}

    private Request.Builder data(String endpoint,String... params){
        HttpUrl.Builder url=HttpUrl.get(DATA+endpoint).newBuilder();
        for(int i=0;i<params.length;i+=2)url.addQueryParameter(params[i],params[i+1]);
        if(bearer==null || bearer.isEmpty())throw new IllegalStateException();
        return new Request.Builder().url(url.build()).header("Authorization","Bearer "+bearer);
    }

    List<JSONObject> list(String endpoint,int pages,String fields,String... params)throws Exception{
        List<JSONObject> result=new ArrayList<>();
        String token="";
        java.util.Set<String> seen=new java.util.HashSet<>();
        for(int page=0;page<pages;page++){
            Request.Builder request=data(endpoint,params);
            HttpUrl.Builder url=request.build().url().newBuilder().addQueryParameter("part",endpoint.equals("playlistItems")?"snippet,contentDetails":"snippet")
                    .addQueryParameter("maxResults","50").addQueryParameter("fields","nextPageToken,items("+fields+")");
            if(!token.isEmpty())url.addQueryParameter("pageToken",token);
            JSONObject response=exchange(request.url(url.build()).build(),false);
            JSONArray items=response.optJSONArray("items");
            if(items!=null)for(int i=0;i<items.length();i++)result.add(items.getJSONObject(i));
            token=response.optString("nextPageToken");
            if(token.isEmpty())break;
            if(!seen.add(token))throw new IOException("Repeated YouTube page token");
        }
        return result;
    }

    void subscribe(String channel,String subscription)throws Exception{
        if(!TubeLibrary.AUTHOR.matcher(channel).matches())throw new IllegalArgumentException();
        if(!subscription.isEmpty()){
            exchange(data("subscriptions","id",subscription).delete().build(),false);
            return;
        }
        JSONObject resource=new JSONObject().put("kind","youtube#channel").put("channelId",channel);
        String json=new JSONObject().put("snippet",new JSONObject().put("resourceId",resource)).toString();
        exchange(data("subscriptions","part","snippet").post(RequestBody.create(json,MediaType.get("application/json")))
                .build(),false);
    }

    void like(String id,boolean like)throws Exception{
        if(!TubeLibrary.valid(id))throw new IllegalArgumentException();
        exchange(data("videos/rate","id",id,"rating",like?"like":"none")
                .post(RequestBody.create(new byte[0],null)).build(),false);
    }
}

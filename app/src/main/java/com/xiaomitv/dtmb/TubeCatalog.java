package com.xiaomitv.dtmb;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.SystemClock;
import android.util.LruCache;
import android.widget.ImageView;

import com.xiaomitv.dtmb.TubeLibrary.Video;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs;
import org.schabi.newpipe.extractor.kiosk.KioskExtractor;
import org.schabi.newpipe.extractor.services.youtube.extractors.kiosk.YoutubeTrendingExtractor;
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeLiveLinkHandlerFactory;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Keep catalog and image work separate from player I/O. Each job uses a single node at a time. */
final class TubeCatalog {
    private final IptvNetwork network;
    private final Handler main;
    private final ThreadPoolExecutor pages=pool(2,8), images=pool(3,256);
    private final ThreadPoolExecutor localImages=pool(1,256), watchedImages=pool(1,8);
    private final TubeCoverCache<Bitmap> covers;
    // Reuse the HTTP/2 pool for adjacent rows. Keep the lifetime below the bridge idle timeout.
    private static final class Session {
        final okhttp3.Dispatcher dispatcher=new okhttp3.Dispatcher();
        final okhttp3.ConnectionPool pool=new okhttp3.ConnectionPool(5,20,TimeUnit.SECONDS);
        private final java.util.Map<String,OkHttpClient> clients=new java.util.HashMap<>();
        private long expires;
        volatile boolean stopped;

        synchronized OkHttpClient client(IptvNetwork network,String route)throws Exception {
            if(stopped)throw new IOException();
            long now=SystemClock.elapsedRealtime();
            if(now>=expires || clients.size()>=6){
                clients.clear();
                expires=now+30000;
            }
            OkHttpClient client=clients.get(route);
            if(client==null){
                client=network.tubeClient(route).newBuilder().dispatcher(dispatcher).connectionPool(pool)
                        .callTimeout(15,TimeUnit.SECONDS).build();
                clients.put(route,client);
            }
            return client;
        }

        void cancel(){
            stopped=true;
            dispatcher.cancelAll();
            // 异步清理连接池，避免在主线程关闭 TLS Socket 触发 NetworkOnMainThreadException
            dispatcher.executorService().execute(() -> {
                try { pool.evictAll(); } catch (Throwable ignored) {}
            });
        }
    }
    private Session session;

    private synchronized Session session() throws IOException {
        if(closed)throw new IOException();
        if(session==null)session=new Session();
        return session;
    }
    private volatile boolean closed;
    private String relatedId="";
    private List<Video> suggestions=java.util.Collections.emptyList();

    void suggestions(Video video,List<Video> videos){
        relatedId=video.id();
        suggestions=videos;
    }
    List<Video> related(Video video){
        return video.id().equals(relatedId)?suggestions:java.util.Collections.emptyList();
    }
    private final LruCache<String,Bitmap> cache=new LruCache<>(4096) {
        @Override protected int sizeOf(String id,Bitmap bitmap){return Math.max(1,bitmap.getByteCount()/1024);}
    };

    private static ThreadPoolExecutor pool(int size,int capacity) {
        ThreadPoolExecutor pool=new ThreadPoolExecutor(size,size,20,TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity),new ThreadPoolExecutor.DiscardOldestPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    TubeCatalog(IptvNetwork network, Handler main, File cacheDir) {
        covers=new TubeCoverCache<>(cacheDir,TubeLibrary.HISTORY_LIMIT,TubeCatalog::decodeCover,this::downloadCover);
        this.network=network;
        this.main=main;
        // A paired phone waits for a reply, so never silently evict a queued search.
        pages.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
    }

    private interface Job<T> { T run(OkHttpClient client) throws Exception; }

    private <T> T fetch(Job<T> job) throws IOException {
        Session current=session();
        for(String route:network.tubeRoutes()) {
            if(closed || current.stopped || Thread.currentThread().isInterrupted())break;
            try {
                OkHttpClient client=current.client(network,route);
                if(!current.stopped)return job.run(client);
            }catch(InterruptedException interrupted){
                Thread.currentThread().interrupt();
                break;
            }catch(Exception failed){ /* Continue on another proxy only. */ }
        }
        throw new IOException("YouTube unavailable");
    }

    boolean configured(){return !network.tubeRoutes().isEmpty();}

    enum Feed { SEARCH, LIVE, POPULAR }

    void load(String query,String owner,Feed feed,Consumer<List<Video>> done) {
        Runnable task=()->{
            List<Video> found=null;
            try {
                found=fetch(client->TubeNetwork.extract(client,()->{
                    ListExtractor<? extends InfoItem> extractor;
                    if(TubeLibrary.AUTHOR.matcher(owner).matches())
                        extractor=ServiceList.YouTube.getChannelTabExtractorFromId(owner,ChannelTabs.VIDEOS);
                    else if(feed!=Feed.SEARCH) {
                        String id=feed==Feed.LIVE?YoutubeLiveLinkHandlerFactory.KIOSK_ID:YoutubeTrendingExtractor.KIOSK_ID;
                        extractor=(KioskExtractor<?>)ServiceList.YouTube.getKioskList().getExtractorById(id,null);
                    }else extractor=ServiceList.YouTube.getSearchExtractor(query);
                    extractor.fetchPage();
                    return videos(extractor.getInitialPage().getItems(),owner,feed==Feed.LIVE);
                }));
            }catch(IOException | LinkageError ignored){ }
            List<Video> result=found;
            main.post(()->{if(!closed)done.accept(result);});
        };
        try { pages.execute(task); }
        catch(java.util.concurrent.RejectedExecutionException busy){done.accept(null);}
    }

    static String owner(String url) {
        HttpUrl u=url==null?null:HttpUrl.parse(url);
        if(u==null || u.pathSegments().size()<2)return "";
        return u.pathSegments().get(1);
    }

    static String duration(long seconds) {
        return seconds<=0?"":String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60);
    }

    static List<Video> videos(List<? extends InfoItem> items,String owner,boolean onlyLive) {
        LinkedHashMap<String,Video> results=new LinkedHashMap<>();
        for(InfoItem item:items) {
            if(!(item instanceof StreamInfoItem info))continue;
            boolean live=info.getStreamType()==StreamType.LIVE_STREAM;
            if(onlyLive && !live)continue;
            try {
                String id=Video.link(info.getUrl()).id();
                String author=info.getUploaderName();
                String channel=owner.isEmpty()?owner(info.getUploaderUrl()):owner;
                results.putIfAbsent(id,new Video(id,info.getName(),author==null?"YouTube":author,
                        channel,duration(info.getDuration()),live));
            } catch(IllegalArgumentException ignored){ }
            if(results.size()>=32)break;
        }
        return new ArrayList<>(results.values());
    }

    byte[] coverBytes(String id)throws IOException{
        if(!TubeLibrary.valid(id))throw new IOException();
        return covers.load(id).bytes();
    }

    void rememberCover(Video video){
        watchedImages.execute(()->{
            try { covers.remember(video.id()); }
            catch(IOException ignored){ /* Optional artwork. */ }
        });
    }

    private static Bitmap decodeCover(byte[] bytes){
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
        if(options.outWidth<=0 || options.outHeight<=0 || options.outWidth>640 || options.outHeight>480)return null;
        options.inJustDecodeBounds=false;
        options.inPreferredConfig=Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
    }

    private byte[] downloadCover(String id)throws IOException{
        return fetch(client->{
            Request req=new Request.Builder().url("https://i.ytimg.com/vi/"+id+"/mqdefault.jpg").build();
            try(Response response=client.newCall(req).execute()){
                if(!response.isSuccessful() || response.body()==null)throw new IOException();
                return IptvNetwork.bytes(response.body().byteStream(),TubeCoverCache.MAX_IMAGE);
            }
        });
    }

    synchronized void networkChanged(){
        if(session!=null)session.cancel();
        session=null;
        clearCovers();
    }

    void cover(ImageView view,Video video,boolean inHistory) {
        String id=video.id();
        Bitmap existing=cache.get(id);
        if(existing!=null){
            view.setImageBitmap(existing);
            if(inHistory)localImages.execute(()->covers.promoteLocal(id));
            return;
        }
        int generation=coverGeneration;
        localImages.execute(()->{
            Bitmap bitmap=cache.get(id);
            if(bitmap==null){
                TubeCoverCache.Cover<Bitmap> local=inHistory?covers.promoteLocal(id):covers.local(id);
                if(local!=null)bitmap=local.image();
            }
            if(closed || generation!=coverGeneration)return;
            if(bitmap!=null)showCover(view,id,bitmap,generation);
            else images.execute(()->{
                if(closed || generation!=coverGeneration)return;
                try {
                    TubeCoverCache.Cover<Bitmap> cover=inHistory?covers.remember(id):covers.load(id);
                    showCover(view,id,cover.image(),generation);
                }
                catch(IOException ignored){ /* Optional artwork. */ }
            });
        });
    }

    private volatile int coverGeneration;

    private void showCover(ImageView view,String id,Bitmap bitmap,int generation){
        if(closed || generation!=coverGeneration)return;
        cache.put(id,bitmap);
        main.post(()->{
            if(!closed && generation==coverGeneration && view.isAttachedToWindow())view.setImageBitmap(bitmap);
        });
    }

    void clearCovers(){
        coverGeneration++;
        localImages.getQueue().clear();
        images.getQueue().clear();
    }
    synchronized void close(){
        closed=true;
        if(session!=null)session.cancel();
        pages.shutdownNow();
        localImages.shutdownNow();
        watchedImages.shutdownNow();
        images.shutdownNow();
        cache.evictAll();
    }
}

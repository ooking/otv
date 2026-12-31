package com.xiaomitv.dtmb;

import android.os.SystemClock;
import com.xiaomitv.dtmb.TubeLibrary.Video;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Publish only complete account snapshots. Remote subscriptions have no synthetic video IDs. */
final class TubeSync {
    record Channel(String id,String title,String subscription,String avatar){}
    record Playlist(String id,String title){}
    final String name;
    final List<Channel> channels;
    final List<Playlist> playlists;
    final List<Video> likes;
    final long fetched=SystemClock.elapsedRealtime();

    private TubeSync(String name,List<Channel> channels,List<Playlist> playlists,List<Video> likes){
        this.name=name;
        this.channels=Collections.unmodifiableList(channels);
        this.playlists=Collections.unmodifiableList(playlists);
        this.likes=likes;
    }

    static TubeSync load(TubeApi api)throws Exception{
        List<JSONObject> mine=api.list("channels",1,"id,snippet/title","mine","true");
        if(mine.isEmpty())throw new TubeApi.Failure(R.string.yt_channel_required);
        String name=mine.get(0).getJSONObject("snippet").getString("title");
        List<Channel> channels=new ArrayList<>();
        for(JSONObject item:api.list("subscriptions",Integer.MAX_VALUE,"id,snippet(title,resourceId/channelId,thumbnails/default/url)",
                "mine","true","order","alphabetical")){
            JSONObject info=item.getJSONObject("snippet");
            String id=info.getJSONObject("resourceId").getString("channelId");
            JSONObject thumbs=info.optJSONObject("thumbnails");
            JSONObject avatar=thumbs==null?null:thumbs.optJSONObject("default");
            if(TubeLibrary.AUTHOR.matcher(id).matches())
                channels.add(new Channel(id,info.getString("title"),item.getString("id"),
                        avatar==null?"":avatar.optString("url")));
        }
        List<Playlist> playlists=new ArrayList<>();
        for(JSONObject item:api.list("playlists",4,"id,snippet/title","mine","true"))
            playlists.add(new Playlist(item.getString("id"),item.getJSONObject("snippet").getString("title")));
        List<Video> likes=videos(api.list("videos",4,
                "id,snippet(title,channelId,channelTitle,publishedAt,liveBroadcastContent)","myRating","like"),false);
        return new TubeSync(name,channels,playlists,likes);
    }

    static List<Video> items(TubeApi api,Playlist playlist)throws Exception{
        return videos(api.list("playlistItems",10,
                "contentDetails/videoPublishedAt,snippet(title,videoOwnerChannelId,videoOwnerChannelTitle,resourceId/videoId)",
                "playlistId",playlist.id()),true);
    }

    static List<Channel> following(List<Channel> synced,List<Video> local){
        java.util.LinkedHashMap<String,Channel> channels=new java.util.LinkedHashMap<>();
        for(Channel channel:synced)channels.putIfAbsent(channel.id(),channel);
        for(Video video:local)if(!video.owner().isEmpty())
            channels.putIfAbsent(video.owner(),new Channel(video.owner(),video.author(),"",video.avatar()));
        return new ArrayList<>(channels.values());
    }

    String subscription(String owner){
        for(Channel c:channels)if(c.id().equals(owner))return c.subscription();
        return "";
    }

    private static List<Video> videos(List<JSONObject> items,boolean playlist)throws Exception{
        List<Video> videos=new ArrayList<>();
        for(JSONObject item:items){
            JSONObject info=item.getJSONObject("snippet");
            String id=playlist?info.getJSONObject("resourceId").optString("videoId"):item.optString("id");
            if(!TubeLibrary.valid(id))continue;
            String owner=info.optString(playlist?"videoOwnerChannelId":"channelId");
            String author=info.optString(playlist?"videoOwnerChannelTitle":"channelTitle");
            if(playlist && owner.isEmpty())continue;
            JSONObject details=item.optJSONObject("contentDetails");
            String date=playlist ? (details==null?"":details.optString("videoPublishedAt")) : info.optString("publishedAt");
            videos.add(new Video(id,info.optString("title"),author,owner,"",
                    "live".equals(info.optString("liveBroadcastContent")),TubeDates.parse(date),""));
        }
        return Collections.unmodifiableList(videos);
    }
}

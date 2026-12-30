package com.xiaomitv.dtmb;

import android.os.SystemClock;
import com.xiaomitv.dtmb.TubeLibrary.Video;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Publish only complete account snapshots. Remote subscriptions have no synthetic video IDs. */
final class TubeSync {
    record Channel(String id,String title,String subscription){}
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
        for(JSONObject item:api.list("subscriptions",20,"id,snippet(title,resourceId/channelId)",
                "mine","true","order","unread")){
            JSONObject info=item.getJSONObject("snippet");
            String id=info.getJSONObject("resourceId").getString("channelId");
            if(TubeLibrary.AUTHOR.matcher(id).matches())
                channels.add(new Channel(id,info.getString("title"),item.getString("id")));
        }
        List<Playlist> playlists=new ArrayList<>();
        for(JSONObject item:api.list("playlists",4,"id,snippet/title","mine","true"))
            playlists.add(new Playlist(item.getString("id"),item.getJSONObject("snippet").getString("title")));
        List<Video> likes=videos(api.list("videos",4,
                "id,snippet(title,channelId,channelTitle,liveBroadcastContent)","myRating","like"),false);
        return new TubeSync(name,channels,playlists,likes);
    }

    static List<Video> items(TubeApi api,Playlist playlist)throws Exception{
        return videos(api.list("playlistItems",10,
                "snippet(title,videoOwnerChannelId,videoOwnerChannelTitle,resourceId/videoId)",
                "playlistId",playlist.id()),true);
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
            videos.add(new Video(id,info.optString("title"),author,owner,"",
                    "live".equals(info.optString("liveBroadcastContent"))));
        }
        return Collections.unmodifiableList(videos);
    }
}

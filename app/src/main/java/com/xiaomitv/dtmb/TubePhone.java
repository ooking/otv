package com.xiaomitv.dtmb;

import com.xiaomitv.dtmb.TubeLibrary.Shelf;
import com.xiaomitv.dtmb.TubeLibrary.Video;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Commands run on the main thread, after the existing PhoneServer session check. */
final class TubePhone {
    private final TubeController tube;
    private List<Video> results=Collections.emptyList();

    TubePhone(TubeController tube){this.tube=tube;}

    private Video resolve(String input){
        Video link=Video.link(input);
        for(Video v:results)if(v.id().equals(link.id()))return v;
        for(Shelf shelf:Shelf.values())for(Video v:tube.library.list(shelf))
            if(v.id().equals(link.id()))return v;
        return link;
    }

    void execute(JSONObject cmd,CompletableFuture<JSONObject> reply)throws Exception{
        String op=cmd.getString("op");
        if(op.equals("search")){
            String query=cmd.getString("query").trim();
            if(query.isEmpty() || query.length()>120)throw new IllegalArgumentException();
            tube.library.recordSearch(query);
            tube.catalog.load(query,"",TubeCatalog.Feed.SEARCH,found->{
                if(found==null){reply.completeExceptionally(new IllegalStateException());return;}
                results=found;
                try{reply.complete(items(found));}
                catch(Exception invalid){reply.completeExceptionally(invalid);}
            });
            return;
        }
        switch(op){
            case "list" -> {reply.complete(items(tube.library.list(Shelf.valueOf(cmd.getString("shelf")))));return;}
            case "oauth_status" -> {
                reply.complete(new JSONObject()
                        .put("configured",tube.oauthConfigured())
                        .put("signedIn",tube.oauthSignedIn()));
                return;
            }
            case "oauth_config" -> {
                String clientId=cmd.optString("clientId","").trim();
                String clientSecret=cmd.optString("clientSecret","").trim();
                if(tube.oauthSignedIn() || !TubeAccount.valid(clientId,clientSecret))
                    throw new IllegalArgumentException();
                tube.configureOAuth(clientId,clientSecret,
                        ()->{
                            try{reply.complete(new JSONObject().put("configured",true));}
                            catch(Exception invalid){reply.completeExceptionally(invalid);}
                        },
                        ()->reply.completeExceptionally(new IllegalStateException()));
                return;
            }
            case "play" -> tube.play(resolve(cmd.getString("video")));
            case "tv" -> tube.television();
            case "add","remove" -> {
                Shelf shelf=Shelf.valueOf(cmd.getString("shelf"));
                Video v=resolve(cmd.getString("video"));
                if(shelf==Shelf.LIVE || (shelf==Shelf.HISTORY && op.equals("add")))throw new IllegalArgumentException();
                tube.library.set(shelf,v,op.equals("add"));
                tube.refreshLists();
            }
            default -> throw new IllegalArgumentException();
        }
        reply.complete(new JSONObject());
    }

    private JSONObject items(List<Video> list)throws Exception{
        JSONArray rows=new JSONArray();
        long now=System.currentTimeMillis();
        for(Video v:list)rows.put(v.json().put("seconds",tube.library.position(v))
                .put("dateLabel",TubeDates.label(v.published(),now,java.time.ZoneId.systemDefault(),java.util.Locale.CHINA)));
        return new JSONObject().put("items",rows);
    }
}

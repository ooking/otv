package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.widget.Toast;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import com.xiaomitv.dtmb.TvComponents.ChoiceSheet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class TubeTracks {
    private TubeTracks(){}

    static Dialog show(Activity activity,ExoPlayer exo,int type,int title,Supplier<ExoPlayer> active,Runnable onBack){
        List<ChoiceSheet.Option> choices=new ArrayList<>();
        boolean subtitle=type==C.TRACK_TYPE_TEXT;
        var current=exo.getTrackSelectionParameters();
        boolean automatic=subtitle?current.disabledTrackTypes.contains(type)
                :current.overrides.values().stream().noneMatch(o->o.getType()==type);
        String defaultLabel=activity.getString(subtitle?R.string.subtitle_off:R.string.ip_auto);
        choices.add(new ChoiceSheet.Option(defaultLabel,
                automatic,()->{
            if(exo==active.get()){
                exo.setTrackSelectionParameters(exo.getTrackSelectionParameters()
                        .buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type,subtitle).build());
                Toast.makeText(activity,activity.getString(R.string.yt_switched,defaultLabel),Toast.LENGTH_SHORT).show();
            }
        }));
        for(Tracks.Group group:exo.getCurrentTracks().getGroups()){
            if(group.getType()!=type)continue;
            for(int i=0;i<group.length;i++){
                if(!group.isTrackSupported(i))continue;
                Format f=group.getTrackFormat(i);
                String label=f.label!=null?f.label:f.language!=null?f.language:"#"+choices.size();
                if(type==C.TRACK_TYPE_VIDEO && f.height>0)
                    label=f.height+"p"+(f.frameRate>35?" · "+Math.round(f.frameRate)+" fps":"");
                String info=f.codecs==null?"":f.codecs;
                if(f.bitrate>0)info+=String.format(Locale.ROOT,"  %d kbps",f.bitrate/1000);
                TrackSelectionOverride override=new TrackSelectionOverride(group.getMediaTrackGroup(),i);
                String chosen=label;
                choices.add(new ChoiceSheet.Option(label,info,group.isTrackSelected(i),()->{
                    if(exo!=active.get())return;
                    exo.setTrackSelectionParameters(exo.getTrackSelectionParameters().buildUpon()
                            .setTrackTypeDisabled(type,false).setOverrideForType(override).build());
                    Toast.makeText(activity,activity.getString(R.string.yt_switched,chosen),Toast.LENGTH_SHORT).show();
                }));
            }
        }
        if(choices.size()==1){
            Toast.makeText(activity,R.string.ip_no_data,Toast.LENGTH_SHORT).show();
            if(onBack!=null)onBack.run();
            return null;
        }
        Dialog dialog=ChoiceSheet.show(activity,new TvStyle(activity),activity.getString(title),"",choices);
        if(onBack!=null)dialog.setOnCancelListener(d->onBack.run());
        return dialog;
    }
}

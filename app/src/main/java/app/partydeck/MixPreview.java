package app.partydeck;

import android.view.View;
import android.widget.TextView;
import java.util.List;
import static app.partydeck.Board.*;
import static app.partydeck.Visuals.*;

/** Read-only, paged TV preview. An explicit confirmation is needed to enqueue. */
final class MixPreview {
    private static final int PER_PAGE=6;

    static void draw(Board b,List<SmartMix.Track> mix,int start,Runnable back,Runnable shuffle,
                     Runnable add,Runnable previous,Runnable next) {
        int old=0, unknown=0;
        long now=System.currentTimeMillis()/1000;
        for(SmartMix.Track t:mix) {
            if(t.lastPlayed==0) unknown++;
            else if(!SmartMix.isRecent(t.lastPlayed,now)) old++;
        }
        b.brand("Smart Mix");
        b.title("Rediscover",64,98,670,67,49);
        b.text(mix.size()+" songs   /   "+old+" last heard "+SmartMix.REPEAT_DAYS+"+ days ago   /   "+unknown+" with unknown dates",
                67,172,1140,38,21,MINT,true);
        TextView close=b.button("Back",1060,106,150,50,back);
        if(mix.isEmpty()) {
            b.copy("No songs left for this mix. Smart Mix skips songs played in the last "+SmartMix.REPEAT_DAYS+
                    " days, queued songs and recent mix selections. Try adding a playlist.",
                    68,277,980,122,26,WHITE);
            close.requestFocus();
            return;
        }
        b.text("TRACK",112,220,440,33,15,MUTED,true);
        b.text("ARTIST",565,220,245,33,15,MUTED,true);
        b.text("SOURCE",841,220,168,33,15,MUTED,true);
        b.text("LAST PLAY",1047,220,170,33,15,MUTED,true);
        int end=Math.min(mix.size(),start+PER_PAGE);
        for(int i=start;i<end;i++) {
            SmartMix.Track t=mix.get(i);
            int y=256+(i-start)*49;
            b.panel(65,y,1147,1,0,0x23ffffff,0);
            b.text(""+(i+1),67,y,41,48,17,MUTED,false);
            b.text(t.title,112,y,425,48,21,WHITE,true);
            b.text(t.artist,565,y,257,48,19,WHITE,false);
            b.text(t.source,841,y,191,48,18,MUTED,false);
            b.text(t.lastPlayed==0?"Unknown":(now-t.lastPlayed)/86400+" days ago",1047,y,166,48,
                    18,t.lastPlayed==0?MUTED:MINT,false);
        }
        TextView more=b.button("New mix",641,596,185,54,shuffle);
        TextView queue=b.button("Add to queue",844,596,224,54,add);
        row(more,queue);
        b.center((start+1)+" – "+end+" / "+mix.size(),240,596,170,54,18,MUTED,true);
        View left=start>0?b.button("Previous",66,596,174,54,previous):null;
        View right=end<mix.size()?b.button("Next",410,596,160,54,next):null;
        if(right!=null) row(right,more);
        if(left!=null) row(left,right!=null?right:more);
        View first=right!=null?right:left!=null?left:more;
        for(View v:new View[]{left,right,more,queue}) if(v!=null) v.setNextFocusUpId(close.getId());
        close.setNextFocusDownId(first.getId());
        first.requestFocus();
    }
}

package app.partydeck;

import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;

import static app.partydeck.Board.*;
import static app.partydeck.MainActivity.PAGE_SIZE;
import static app.partydeck.MusicApi.value;
import static app.partydeck.Visuals.*;

/** Playlist choices remain fixed until confirmation, separate from the live queue. */
final class PlaylistView {
    interface Current { boolean active(); }

    static void show(MainActivity host, Board b, MusicApi connection, boolean rack, int offset,
                     ExecutorService worker, Handler ui, Current current) {
        TextView back,message;
        if(rack) {
            b.title("Add a playlist",120,301,182,46,28);
            b.text("Page "+(1+offset/PAGE_SIZE),313,304,304,41,18,MUTED,false);
            b.panel(120,357,1040,1,0,0x28ffffff,0);
            back=b.button("Back to party",offset==0?821:646,304,164,40,host::home);
            message=b.copy("Loading…",121,390,1038,125,21,MUTED);
        } else {
            b.brand("Playlists");
            b.title("Add a playlist",64,112,820,67,45);
            b.text("Choose a playlist. Music Assistant manages the song order in an Endless Mix.",
                    66,182,1134,39,20,MUTED,false);
            back=b.button("Back to party",1007,126,207,51,host::home);
            message=b.text("Loading…",67,261,1130,44,22,MUTED,false);
        }
        back.requestFocus();
        TextView prev=offset==0?null:b.button("Previous page",rack?821:65,rack?304:615,
                rack?164:208,rack?40:52,()->host.playlists(offset-PAGE_SIZE));
        if(rack && prev!=null) row(back,prev);
        worker.execute(()->{
            try {
                JSONArray entries=connection.playlists(offset,PAGE_SIZE+1);
                ui.post(()->{
                    if(!current.active()) return;
                    if(entries==null || entries.length()==0) {
                        message.setText("No saved playlists in this Music Assistant library.");
                        return;
                    }
                    message.setVisibility(View.GONE);
                    TextView next=entries.length()>PAGE_SIZE?b.button("Next page",rack?996:1030,rack?304:615,
                            rack?164:182,rack?40:52,()->host.playlists(offset+PAGE_SIZE)):null;
                    if(next!=null && (rack || prev!=null)) row(prev==null?back:prev,next);
                    int n=Math.min(entries.length(),PAGE_SIZE);
                    if(!rack) b.center((offset+1)+" – "+(offset+n),446,615,385,52,19,MUTED,true);
                    View last=back;
                    int rows=PAGE_SIZE/2;
                    View[] left=new View[rows];
                    for(int i=0;i<n;i++) {
                        JSONObject item=entries.optJSONObject(i);
                        if(item==null) continue;
                        String title=value(item,"name");
                        boolean dynamic=item.optBoolean("is_dynamic");
                        int x=rack?(i<rows?120:664):65, y=rack?365+i%rows*66:242+i*59;
                        if(rack) {
                            if(i%rows!=0) b.panel(x,y,496,1,0,0x1affffff,0);
                            b.text(String.valueOf(offset+i+1),x,y,40,66,16,MUTED,false)
                                    .setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
                            host.artwork(b.picture(x+52,y+9,48,5,false),item,false);
                            b.text(title,x+113,y+7,336,28,20,WHITE,true);
                            b.text(dynamic?"Endless Mix":"Playlist",x+113,y+35,336,24,16,MUTED,false);
                            b.glyph("plus",x+458,y+22,22,MINT);
                        } else {
                            b.panel(65,y,1147,1,0,0x23ffffff,0);
                            b.text(String.valueOf(offset+i+1),83,y+1,67,56,18,MUTED,false);
                            b.text(title,159,y+1,905,56,21,WHITE,true);
                            b.glyph("plus",1156,y+17,24,MINT);
                        }
                        View select=b.target("Add "+title,rack?x-4:x,rack?y+1:y,rack?504:1147,rack?64:58,rack?9:10,()->{
                            String uri=value(item,"uri"), id=value(item,"item_id");
                            if(uri.isEmpty() && id.isEmpty()) { host.notice("No playlist identifier was returned."); return; }
                            host.confirm(title,uri.isEmpty()?"library://playlist/"+id:uri,dynamic);
                        });
                        if(rack) {
                            if(i<rows) left[i]=select;
                            else if(left[i-rows]!=null) row(left[i-rows],select);
                        }
                        column(last,select);
                        if(last==back) select.requestFocus();
                        last=select;
                    }
                    View pager=next!=null?next:prev;
                    if(pager!=null) column(last,pager);
                    if(prev!=null) prev.setNextFocusUpId(last.getId());
                });
            } catch(Exception e) {
                ui.post(()->{ if(current.active()) message.setText(host.describe(e)); });
            }
        });
    }
}

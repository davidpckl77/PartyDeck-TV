package app.partydeck;

import android.os.Handler;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import static app.partydeck.MainActivity.PAGE_SIZE;
import static app.partydeck.Visuals.*;

/** One reusable six-song page. Navigation never writes to Music Assistant. */
final class QueueView extends Board {
    private final MainActivity host;
    private final boolean rack;
    private final Handler ui;
    private final ExecutorService reader;
    private final TextView room,range,message,back,prev,next;
    private final Row[] rows=new Row[PAGE_SIZE];
    private MusicApi connection;
    private MusicApi.Snapshot shown,rendered;
    private Future<?> read;
    private int offset,version;
    private long loadedAt;
    private boolean selectPager;
    private int restoreFocus;

    QueueView(MainActivity host,float scale,boolean rack,ExecutorService reader,Handler ui) {
        super(host,scale);
        this.host=host;
        this.rack=rack;
        this.reader=reader;
        this.ui=ui;
        if(rack) {
            RackDisplay.panel(this);
            title("Party queue",120,301,182,46,28);
            panel(120,357,1040,1,0,0x28ffffff,0);
            room=null;
            range=text("",313,304,304,41,18,MUTED,false);
            back=button("Back to party",646,304,164,40,host::home);
            prev=button("Previous page",821,304,164,40,()->move(-PAGE_SIZE));
            next=button("Next page",996,304,164,40,()->move(PAGE_SIZE));
            message=copy("",121,390,1038,125,21,MUTED);
        } else {
            brand("Queue");
            title("Party queue",64,112,820,67,45);
            room=text("",66,182,1134,39,20,MUTED,false);
            range=center("",446,615,385,52,19,MUTED,true);
            back=button("Back to party",1007,126,207,51,host::home);
            prev=button("Previous page",65,615,208,52,()->move(-PAGE_SIZE));
            next=button("Next page",1030,615,182,52,()->move(PAGE_SIZE));
            message=text("",67,261,1130,44,22,MUTED,false);
        }
        for(int i=0;i<PAGE_SIZE;i++) rows[i]=new Row(i);
    }

    private static int currentPage(MusicApi.Snapshot d) {
        return Math.max(d.index,0)/PAGE_SIZE*PAGE_SIZE;
    }

    void open(MusicApi api,MusicApi.Snapshot data) {
        load(api,data,currentPage(data),true);
    }

    static final class Position {
        final int offset,focus;
        Position(int offset,int focus) { this.offset=offset; this.focus=focus; }
    }

    Position position(MusicApi.Snapshot data) {
        if(shown==null || !shown.player.equals(data.player) || !shown.queueId.equals(data.queueId)
                || offset>=data.count) return null;
        return new Position(offset,back.hasFocus()?1:prev.hasFocus()?2:next.hasFocus()?3:0);
    }

    void restore(MusicApi api,MusicApi.Snapshot data,Position saved) {
        if(saved==null) { open(api,data); return; }
        load(api,data,saved.offset,true);
        restoreFocus=saved.focus;
    }

    void refresh(MusicApi api,MusicApi.Snapshot data) {
        boolean switched=connection!=api || !data.player.equals(shown.player) || !data.queueId.equals(shown.queueId);
        // Follow playback if we were viewing the playing page. Never pull a
        // guest browsing a different page back to the front on every poll.
        int page=switched || offset==currentPage(shown) || offset>=data.count ? currentPage(data):offset;
        load(api,data,page,false);
    }

    private void move(int amount) {
        if(isShown() && rendered!=null && offset+amount>=0) load(connection,shown,offset+amount,true);
    }

    void cancel() {
        restoreFocus=0;
        version++;
        if(read!=null) read.cancel(true);
        read=null;
    }

    void offline(String error) {
        cancel();
        rendered=null;
        for(Row row:rows) row.hide();
        setTextIfChanged(message,error);
        setTextIfChanged(range,"");
        pagers(false,false);
    }

    private void load(MusicApi api,MusicApi.Snapshot data,int page,boolean opening) {
        boolean samePage=connection==api && offset==page && data.queueId.equals(shown.queueId)
                && data.player.equals(shown.player);
        boolean same=samePage && data.sameTrack(shown) && data.count==shown.count;
        if(!opening && same && read!=null) return;
        cancel();
        connection=api;
        shown=data;
        offset=page;
        if(room!=null) setTextIfChanged(room,data.room);
        // A warm page can be painted immediately. Always verify it, even
        // when the only change is a guest boost and the count is identical.
        // During a live update leave the existing page and focus in place until
        // its replacement is ready. A cold visit must not show a previous queue.
        // Back can cancel a read after shown has advanced but before the rows have.
        boolean reuse=rendered!=null && samePage && (!opening || (data.sameTrack(rendered)
                && data.count==rendered.count && SystemClock.elapsedRealtime()-loadedAt<10000));
        selectPager=opening || (!reuse && (next.hasFocus() || prev.hasFocus()));
        if(!reuse) {
            rendered=null;
            for(Row row:rows) row.hide();
            setTextIfChanged(range,"");
            setTextIfChanged(message,"Loading…");
            pagers(false,false);
        } else if(opening) {
            pagers(page>0,next.getVisibility()==VISIBLE);
            selectPager=false;
        }
        int request=version;
        read=reader.submit(()->{
            try {
                JSONArray entries=api.items(data.queueId,page,PAGE_SIZE+1);
                ui.post(()->{
                    if(version!=request || host.isDestroyed()) return;
                    read=null;
                    render(entries);
                });
            } catch(Exception failure) {
                ui.post(()->{
                    if(version==request && !host.isDestroyed()) offline(host.describe(failure));
                });
            }
        });
    }

    private void render(JSONArray entries) {
        int size=entries==null?0:entries.length();
        int n=Math.min(PAGE_SIZE,size);
        rendered=shown;
        loadedAt=SystemClock.elapsedRealtime();
        setTextIfChanged(message,n==0?(offset==0?"No songs in this queue.":"No songs on this page."):"");
        if(rack) {
            String count=shown.count>offset?" of "+(1+(shown.count-1)/PAGE_SIZE):"";
            setTextIfChanged(range,"Page "+(1+offset/PAGE_SIZE)+count);
        } else setTextIfChanged(range,n==0?"":(offset+1)+" – "+(offset+n));
        for(int i=0;i<rows.length;i++) {
            JSONObject entry=i<n?entries.optJSONObject(i):null;
            if(entry==null) rows[i].hide();
            else rows[i].bind(entry,offset+i);
        }
        pagers(offset>0,size>PAGE_SIZE);
        if(restoreFocus!=0) {
            View target=restoreFocus==1?back:restoreFocus==2?prev:next;
            if(target.getVisibility()==VISIBLE) target.requestFocus();
            restoreFocus=0;
        }
        selectPager=false;
    }

    private void pagers(boolean earlier,boolean later) {
        boolean lost=(!earlier && prev.hasFocus()) || (!later && next.hasFocus());
        prev.setVisibility(earlier?VISIBLE:INVISIBLE);
        next.setVisibility(later?VISIBLE:INVISIBLE);
        View pager=later?next:earlier?prev:back;
        prev.setNextFocusUpId(back.getId());
        next.setNextFocusUpId(back.getId());
        back.setNextFocusDownId(pager.getId());
        prev.setNextFocusRightId(later?next.getId():prev.getId());
        next.setNextFocusLeftId(earlier?prev.getId():back.getId());
        if(rack) {
            prev.setNextFocusLeftId(back.getId());
            back.setNextFocusRightId(earlier?prev.getId():pager.getId());
        }
        if(selectPager || lost || !hasFocus()) pager.requestFocus();
    }

    private final class Row {
        final TextView number,title,artist,tag,length;
        final ImageView cover;
        final int start,end;

        Row(int i) {
            start=getChildCount();
            if(rack) {
                int x=i<3?120:664, y=365+i%3*66;
                if(i%3!=0) panel(x,y,496,1,0,0x1affffff,0);
                number=text("",x,y,40,66,16,MUTED,false);
                number.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
                cover=picture(x+52,y+9,48,5,false);
                title=text("",x+113,y+7,306,28,20,WHITE,true);
                artist=text("",x+113,y+35,306,24,16,MUTED,false);
                tag=center("",x+339,y+35,80,24,16,MINT,true);
                length=text("",x+421,y,75,66,16,MUTED,false);
                length.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            } else {
                int y=242+i*59;
                panel(65,y,1147,1,0,0x23ffffff,0);
                number=text("",83,y+1,67,56,18,MUTED,false);
                cover=null;
                title=text("",159,y+1,477,56,21,WHITE,true);
                artist=text("",652,y+1,324,56,19,MUTED,false);
                tag=text("",995,y+1,119,56,18,MINT,true);
                length=text("",1118,y+1,95,56,18,MUTED,false);
            }
            end=getChildCount();
        }

        void hide() { visible(false); }

        void visible(boolean show) {
            int visibility=show?VISIBLE:INVISIBLE;
            if(number.getVisibility()!=visibility)
                for(int i=start;i<end;i++) getChildAt(i).setVisibility(visibility);
        }

        void bind(JSONObject item,int index) {
            boolean current=index==shown.index;
            JSONObject extra=item.optJSONObject("extra_attributes");
            Boolean copy=shown.recovered.get(MusicApi.value(item,"queue_item_id"));
            boolean boost=Boolean.TRUE.equals(copy) || (extra!=null && extra.optBoolean("party_boosted"));
            boolean guest=copy!=null || (extra!=null && extra.optBoolean("party_guest"));
            String label=current?"Current":boost?"Boosted":guest?"Request":"";
            setTextIfChanged(number,String.valueOf(index+1));
            setTextIfChanged(title,PartyView.titleOf(item));
            int color=current?MINT:WHITE;
            if(title.getCurrentTextColor()!=color) title.setTextColor(color);
            setTextIfChanged(artist,PartyView.artistOf(item));
            if(setTextIfChanged(tag,label)) {
                tag.setTextColor(boost&&!current?PEACH:MINT);
                if(rack) {
                    artist.getLayoutParams().width=px(label.isEmpty()?306:222);
                    artist.requestLayout();
                }
            }
            setTextIfChanged(length,duration(PartyView.durationOf(item)));
            if(cover!=null) host.artwork(cover,item,false);
            visible(true);
        }
    }
}

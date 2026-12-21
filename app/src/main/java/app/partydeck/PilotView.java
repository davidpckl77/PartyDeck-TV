package app.partydeck;

import android.view.View;
import android.widget.TextView;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import static app.partydeck.Board.*;
import static app.partydeck.Visuals.*;

/** D-pad controls for choosing a soundtrack or handing it back to Music Assistant. */
final class PilotView {
    interface Choose { void mode(int next); }
    private static final String[] DETAIL={"A little of everything","Familiar & mellow","Guest favorites & dance","Deep cuts & discoveries"};
    private static final String[] CATEGORY={"Forgotten favorites",SmartMix.REPEAT_DAYS+"+ days ago","YouTube Music","Past requests","Unknown dates"};
    private static final int[] COLOR={MINT,0xff8bcafc,0xffc6adff,PEACH,0xfff4d793};
    private final Board b;
    private final AutoPilot pilot;
    private final TextView status, source, live, handoff, description;
    private final TextView[] legend=new TextView[5];
    private final View[] bars=new View[5];
    private final View[] cards=new View[4];
    private final TextView[] names=new TextView[4];
    private int selected;

    PilotView(Board board,AutoPilot auto,MusicApi.Snapshot data,Choose choose,Choose fresh,Runnable history,Runnable back) {
        b=board;
        pilot=auto;
        b.brand("Music selection");
        b.title("AutoPilot",64,92,450,72,50);
        live=b.text("",544,102,665,54,22,MINT,true);
        live.setGravity(android.view.Gravity.END|android.view.Gravity.CENTER_VERTICAL);
        status=b.text("",67,161,1144,36,20,MUTED,false);
        TextView start=b.button(pilot.mode()>=0 && pilot.mode()<AutoPilot.HISTORY?"Apply mode":"Start AutoPilot",
                66,561,201,56,()->choose.mode(selected));
        handoff=b.button("",281,561,188,56,()->choose.mode(AutoPilot.HISTORY));
        TextView view=b.button("View history",483,561,177,56,history);
        TextView reset=b.button("Start fresh",674,561,178,56,()->fresh.mode(selected));
        TextView off=pilot.mode()==AutoPilot.OFF?null:
                b.button("Turn off",866,561,155,56,()->choose.mode(AutoPilot.OFF));
        TextView close=b.button("Back",1062,561,151,56,back);
        if (off==null) row(start,handoff,view,reset,close);
        else row(start,handoff,view,reset,off,close);
        for (int i=0;i<5;i++) {
            bars[i]=b.panel(67,366,1,7,3,COLOR[i],0);
            legend[i]=b.text("",67+i*232,383,226,35,17,COLOR[i],true);
        }
        for (int i=0;i<cards.length;i++) {
            int x=66+i*291, slot=i;
            b.panel(x,216,274,110,18,0x1cffffff,0x23ffffff);
            names[i]=b.title(AutoPilot.MODES[i],x+19,228,238,43,27);
            b.text(DETAIL[i],x+20,270,242,38,18,MUTED,false);
            cards[i]=b.target(AutoPilot.MODES[i],x,216,274,110,18,()->{
                select(slot);
                start.requestFocus();
            });
            View.OnFocusChangeListener base=cards[i].getOnFocusChangeListener();
            cards[i].setOnFocusChangeListener((v,focus)->{
                base.onFocusChange(v,focus);
                if (focus) select(slot);
            });
            cards[i].setNextFocusDownId(start.getId());
        }
        row(cards);
        start.setNextFocusUpId(cards[0].getId());
        handoff.setNextFocusUpId(cards[1].getId());
        view.setNextFocusUpId(cards[2].getId());
        reset.setNextFocusUpId(cards[2].getId());
        if (off!=null) off.setNextFocusUpId(cards[3].getId());
        close.setNextFocusUpId(cards[3].getId());
        description=b.text("",67,442,1147,39,21,WHITE,false);
        source=b.text("",67,483,1147,38,19,MUTED,false);
        b.text("Deep Search skips songs played in the last "+SmartMix.REPEAT_DAYS+" days. This TV remembers plays and early skips.",
                67,632,1146,36,18,MUTED,false);
        refresh(data);
        select(0);
        cards[0].requestFocus();
    }

    void refresh(MusicApi.Snapshot s) {
        boolean dynamic=s.gate.dynamic;
        int mode=pilot.mode();
        String owner=dynamic?"Endless Mix":"History only";
        setTextIfChanged(live,(mode==AutoPilot.OFF?"Off":mode==AutoPilot.HISTORY?owner:AutoPilot.MODES[mode])
                +"   /   "+s.room);
        setTextIfChanged(status,mode==AutoPilot.OFF?"Choose a mix. Guest requests and boosts always come first.":pilot.status());
        setTextIfChanged(handoff,owner);
        describeIfChanged(handoff,owner);
        setTextIfChanged(description,dynamic?"AutoPilot lines up one song at a time after guests and buffered audio.":
                "AutoPilot adds up to 10 songs when four or fewer remain. Guest requests still come first.");
        setTextIfChanged(source,dynamic?"Choose Endless Mix to let Music Assistant take over after any songs already lined up.":
                "History only leaves the queue alone. To use Endless Mix, load your saved mix from + Playlist.");
    }

    private void select(int slot) {
        selected=slot;
        for (int i=0;i<4;i++) names[i].setTextColor(i==slot?MINT:WHITE);
        int left=0;
        for (int i=0;i<5;i++) {
            int percent=PilotSelector.target(slot,i), end=left+percent;
            legend[i].setText(percent+"%  "+CATEGORY[i]);
            android.widget.FrameLayout.LayoutParams p=(android.widget.FrameLayout.LayoutParams)bars[i].getLayoutParams();
            p.leftMargin=b.px(67+left*11.46f);
            p.width=b.px((end-left)*11.46f-3);
            bars[i].setLayoutParams(p);
            left=end;
        }
    }

    static void history(Board b,List<SmartMix.Track> plays,int at,Runnable back,
                        Runnable prev,Runnable next,Runnable clear) {
        b.brand("AutoPilot");
        b.title("Listening history",64,98,764,67,48);
        TextView close=b.button("Back",1058,106,154,50,back);
        int total=plays.size();
        b.text(total+(total==1?" play":" plays")+"   /   Recorded on this TV   /   Most recent first",
                67,172,1144,38,21,MINT,true);
        if (total==0) {
            b.copy("No plays yet. A song counts after 30 seconds of listening or half the track if it’s shorter.",
                    67,264,970,131,26,WHITE);
            close.requestFocus();
            return;
        }
        b.text("TRACK",69,224,415,33,15,MUTED,true);
        b.text("ARTIST",484,224,245,33,15,MUTED,true);
        b.text("SOURCE",781,224,168,33,15,MUTED,true);
        b.text("HEARD",968,224,230,33,15,MUTED,true);
        DateFormat stamp=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT);
        int end=Math.min(total,at+6);
        for (int i=at;i<end;i++) {
            SmartMix.Track t=plays.get(total-1-i);
            int y=259+(i-at)*49;
            b.panel(65,y,1147,1,0,0x23ffffff,0);
            b.text(t.title,68,y,394,48,21,WHITE,true);
            b.text(t.artist,484,y,273,48,19,WHITE,false);
            b.text(t.source,781,y,170,48,18,MINT,true);
            b.text(stamp.format(new Date(t.lastPlayed*1000L)),968,y,246,48,18,MUTED,false);
        }
        List<View> controls=new ArrayList<>();
        if (at>0) controls.add(b.button("Previous",67,594,171,54,prev));
        b.center((at+1)+" – "+end+" / "+total,247,594,169,54,19,MUTED,true);
        if (end<total) controls.add(b.button("Next",423,594,148,54,next));
        controls.add(b.button("Clear history",994,594,218,54,clear));
        row(controls.toArray(new View[0]));
        for (View v:controls) v.setNextFocusUpId(close.getId());
        close.setNextFocusDownId(controls.get(0).getId());
        close.requestFocus();
    }
}

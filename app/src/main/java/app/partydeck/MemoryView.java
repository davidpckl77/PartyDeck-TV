package app.partydeck;

import android.view.View;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

import static app.partydeck.Board.*;
import static app.partydeck.Visuals.*;
import app.partydeck.PartyMemory.Party;

/** Recaps are snapshots. A new listen cannot move the focused row or change a save confirmation. */
final class MemoryView {
    interface Open { void party(Party party); }
    static final int PARTIES=4, TRACKS=6;

    static String stamp(Party party) {
        DateFormat format=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT);
        format.setTimeZone(TimeZone.getTimeZone(party.zone));
        return format.format(new Date(party.start*1000L));
    }

    static String count(int n,String label) {
        return n+" "+label+(n==1?"":"s");
    }

    static void list(Board b,List<Party> parties,int at,int skips,boolean off,Open open,
                     Runnable back,Runnable prev,Runnable next,Runnable reset,Runnable enable) {
        b.brand("Settings");
        b.title("Party memory",64,92,755,68,47);
        TextView close=b.button("Back",1059,101,154,51,back);
        b.text(off?"Recording is off. Choose a mode or History only in AutoPilot.":
                "This TV groups plays by room. A two-hour break starts a new party.",
                67,163,1146,37,20,MUTED,false);
        int total=parties.size(), end=Math.min(total,at+PARTIES);
        List<View> links=new ArrayList<>();
        links.add(close);
        if (total==0) {
            b.title("No parties yet",66,261,1080,60,34);
            b.copy("A play counts after 30 seconds or half a short song. Keep PartyDeck open to remember what you hear.",
                    67,338,926,100,23,WHITE);
        }
        for (int i=at;i<end;i++) {
            Party p=parties.get(i);
            int y=220+(i-at)*76;
            b.panel(66,y,1147,67,14,0x18ffffff,0);
            b.text(stamp(p),88,y,322,66,22,WHITE,true);
            b.text(p.room,420,y,228,66,20,MUTED,false);
            b.text(count(p.plays.size(),"play"),668,y,136,66,20,WHITE,true);
            b.text(count(p.guests,"request"),830,y,169,66,20,MUTED,false);
            b.text(p.active?"In progress":"View recap",1032,y,165,66,20,MINT,true);
            links.add(b.target("Open "+stamp(p),66,y,1147,67,14,()->open.party(p)));
        }
        List<View> controls=new ArrayList<>();
        if (at>0) controls.add(b.button("Newer",67,548,153,51,prev));
        if (end<total) controls.add(b.button("Older",239,548,153,51,next));
        if (off) controls.add(b.button("AutoPilot",424,548,181,51,enable));
        b.text(count(skips,"song")+" on hold",667,548,296,51,21,skips>0?PEACH:MUTED,true);
        controls.add(b.button("Reset skips",1001,548,212,51,reset));
        b.text("Early skips put AutoPilot picks on hold for 7, 30 or 60 days. A counted play clears the hold.",
                67,623,1146,40,19,MUTED,false);
        row(controls.toArray(new View[0]));
        for (View v:controls) v.setNextFocusUpId(links.get(links.size()-1).getId());
        links.add(controls.get(0));
        column(links.toArray(new View[0]));
        (total>0 || off?links.get(1):close).requestFocus();
    }

    static void detail(Board b,Party p,int at,String result,Runnable back,Runnable prev,
                       Runnable next,Runnable save,Runnable endParty,Runnable forget) {
        b.brand("Party memory");
        b.title(stamp(p),64,91,848,63,43);
        b.text(p.room+(p.active?"   /   In progress":""),68,155,1120,37,21,MUTED,false);
        TextView close=b.button("Back",1058,101,154,51,back);
        int total=p.plays.size(), end=Math.min(total,at+TRACKS);
        String guests=count(p.guests,"request")+" ("+count(p.boosts,"boost")+")";
        b.fit(b.text("",67,193,1145,46,21,MINT,true),count(total,"play")+"    /    "+guests
                +"    /    "+p.local+" Local    /    "+p.youtube+" YouTube Music    /    "+p.library+" Library",21,16);
        DateFormat clock=DateFormat.getTimeInstance(DateFormat.SHORT);
        clock.setTimeZone(TimeZone.getTimeZone(p.zone));
        for (int i=at;i<end;i++) {
            SmartMix.Track t=p.plays.get(i);
            int y=252+(i-at)*48;
            b.panel(65,y,1147,1,0,0x23ffffff,0);
            b.text(String.valueOf(i+1),68,y,61,48,17,MUTED,true);
            b.text(t.title,132,y,336,48,21,WHITE,true);
            b.text(t.artist,485,y,247,48,19,WHITE,false);
            if (p.requested(i)) b.text(p.boosted(i)?"Boosted":"Request",748,y,101,48,17,PEACH,true);
            b.text(t.source,867,y,181,48,18,MINT,true);
            b.text(clock.format(new Date(t.lastPlayed*1000L)),1061,y,150,48,18,MUTED,false);
        }
        List<View> controls=new ArrayList<>();
        controls.add(b.button("Save playlist",67,563,211,53,save));
        if (p.active) controls.add(b.button("End party",296,563,177,53,endParty));
        if (at>0) controls.add(b.button("Previous",496,563,162,53,prev));
        if (end<total) controls.add(b.button("Next",675,563,136,53,next));
        controls.add(b.button("Forget party",1002,563,211,53,forget));
        b.text(result.isEmpty()?"Songs appear in play order. Save a playlist to play them again from + Playlist.":result,
                67,630,1146,36,19,result.isEmpty()?MUTED:MINT,false);
        row(controls.toArray(new View[0]));
        for (View v:controls) v.setNextFocusUpId(close.getId());
        close.setNextFocusDownId(controls.get(0).getId());
        close.requestFocus();
    }
}

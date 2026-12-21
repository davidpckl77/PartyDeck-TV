package app.partydeck;

import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import static app.partydeck.MusicApi.value;
import static app.partydeck.Visuals.*;

/** Update the existing views so a poll never steals remote focus. */
final class PartyView extends PlaybackBoard {
    static final int INVITE_SIZE=286;
    private final TextView party,room,song,artist,count,prompt,help,empty;
    private final ImageView invite;
    private final View enlarge;

    void focusInvite() { enlarge.requestFocus(); }
    private final View[] rows = new View[3];
    private final TextView[] titles = new TextView[3], artists = new TextView[3],
            durations = new TextView[3], tags = new TextView[3];
    private final ImageView[] covers = new ImageView[3];
    private String lastLink;
    private Bitmap lastCode;
    private int remaining=-1;
    private final int[] rowLengths={Integer.MIN_VALUE,Integer.MIN_VALUE,Integer.MIN_VALUE};
    private final TextView pilot;

    PartyView(MainActivity host, float scale) {
        super(host,scale);
        brand("");
        panel(277,45,1,28,0,0x48ffffff,0);
        party = text("",300,38,390,40,20,MUTED,false);
        room = text("",680,39,458,40,19,WHITE,true);
        room.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        Glyph settings=round("gear","Settings",1168,34,50,false,host::settings);
        notification=text("",64,82,768,33,19,MINT,true);
        pilot=text("",849,82,369,33,18,MINT,true);
        pilot.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        notification.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        art=picture(62,125,264,20,false);
        glyph("mark",364,128,19,MINT);
        state=text("",392,122,405,30,15,MINT,true);
        state.setLetterSpacing(.13f);
        song=title("",362,155,445,59,44);
        artist=text("",364,213,441,36,24,MUTED,false);
        bar=add(new Progress(this),364,270,440,35);
        // The strip and its one-unit inset round separately at 1080p.
        bar.getLayoutParams().width=px(365)-px(364)+px(439);
        length=text("",651,279,153,26,16,MUTED,false);
        length.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        Glyph prev=round("prev","Previous track",365,324,56,false,()->host.control("previous"));
        toggle=round("pause","Pause",445,316,72,true,()->host.control("play_pause"));
        Glyph next=round("next","Next track",541,324,56,false,()->host.control("next"));
        TextView library=button("+  Playlist",658,326,146,51,()->host.playlists(0));
        panel(62,424,742,1,0,0x2affffff,0);
        title("Up next",62,441,118,40,27);
        count=text("",182,445,325,34,17,MUTED,false);
        TextView view=button("View queue",648,441,156,43,host::openQueue);
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,px(17));
        empty=copy("",63,520,715,110,22,MUTED);
        for(int i=0;i<3;i++) {
            int y=497+i*59;
            rows[i]=panel(62,y,742,1,0,0x14ffffff,0);
            covers[i]=picture(63,y+9,43,6,false);
            titles[i]=text("",123,y+4,288,50,20,WHITE,true);
            artists[i]=text("",420,y+4,193,50,18,MUTED,false);
            tags[i]=center("",627,y+15,98,28,14,MINT,true);
            durations[i]=text("",726,y+4,78,50,17,MUTED,false);
            durations[i].setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        }

        panel(854,121,364,548,26,0x991b1c2d,0x3cffffff);
        center("Join the party",869,150,334,54,32,WHITE,true).setLetterSpacing(-.025f);
        prompt=center("Scan to add a song",870,205,332,33,20,MUTED,false);
        invite=picture(893,262,INVITE_SIZE,15,true);
        help=copy("",893,295,286,190,20,MUTED);
        help.setGravity(Gravity.CENTER);
        glyph("zoom",963,591,22,MINT);
        zoom=text("Enlarge QR",995,581,195,42,18,MINT,true);
        enlarge=target("Enlarge guest QR code",854,121,364,548,26,host::enlarge);
        row(prev,toggle,next,library,enlarge);
        column(settings,enlarge);
        column(library,view);
        for (View v : new View[]{prev,toggle,next}) {
            v.setNextFocusUpId(settings.getId());
            v.setNextFocusDownId(view.getId());
        }
        library.setNextFocusUpId(settings.getId());
        view.setNextFocusLeftId(toggle.getId());
        view.setNextFocusRightId(enlarge.getId());
        settings.setNextFocusLeftId(library.getId());
        toggle.setFocusableInTouchMode(true);
        toggle.requestFocus();
    }

    @Override void update(MusicApi.Snapshot d) {
        updatePlayback(d);
        setTextIfChanged(pilot,host.pilotLabel());
        int pilotColor=host.pilotNeedsReview()?PEACH:MINT;
        if (pilot.getCurrentTextColor()!=pilotColor) pilot.setTextColor(pilotColor);
        setTextIfChanged(party,d.party.isEmpty() ? "Music Assistant" : d.party);
        setTextIfChanged(room,d.room.isEmpty() ? "Party player" : d.room);
        fit(song,d.current==null?"Ready for music":titleOf(d.current),44,25);
        boolean canRequest=d.requests && !d.join.isEmpty();
        String idle = d.count>0 ? "Press play to start the queue" :
                canRequest ? "Add a playlist or request a song" : "Add a playlist to start";
        fit(artist,d.current==null?idle:artistOf(d.current),24,17);
        int ahead=Math.max(0,d.count-d.index-1);
        if (remaining!=ahead) {
            remaining=ahead;
            count.setText(ahead+" "+(ahead==1?"song":"songs"));
        }
        setTextIfChanged(empty,d.upcoming.length()==0?"No songs lined up yet. Add a playlist to keep the party going.":"");
        for(int i=0;i<3;i++) {
            JSONObject item=d.upcoming.optJSONObject(i);
            int visible=item==null?GONE:VISIBLE;
            if (rows[i].getVisibility()!=visible) {
                rows[i].setVisibility(visible);
                covers[i].setVisibility(visible);
                titles[i].setVisibility(visible);
                artists[i].setVisibility(visible);
                tags[i].setVisibility(visible);
                durations[i].setVisibility(visible);
            }
            if(item==null) continue;
            host.artwork(covers[i],item,false);
            setTextIfChanged(titles[i],titleOf(item));
            setTextIfChanged(artists[i],artistOf(item));
            int rowLength=durationOf(item);
            if (rowLengths[i]!=rowLength) {
                rowLengths[i]=rowLength;
                setTextIfChanged(durations[i],duration(rowLength));
            }
            JSONObject extra=item.optJSONObject("extra_attributes");
            boolean boost=extra!=null && extra.optBoolean("party_boosted");
            boolean guest=extra!=null && extra.optBoolean("party_guest");
            if (setTextIfChanged(tags[i],boost?"Boosted":guest?"Request":"")) {
                tags[i].setTextColor(boost?PEACH:MINT);
                tags[i].setBackground(boost||guest?box(boost?0x22ffb878:0x2065f5c5,px(15),0,0):null);
            }
        }
        setTextIfChanged(prompt,d.join.isEmpty()?"Guest link unavailable":d.requests?"Scan to add a song":"Scan to see the queue");
        Bitmap code=host.inviteFor(d.join);
        if(!d.join.equals(lastLink) || lastCode!=code) {
            lastLink=d.join;
            lastCode=code;
            invite.setImageBitmap(code);
            invite.setVisibility(code==null?GONE:VISIBLE);
            setTextIfChanged(help,code!=null?"":d.join.isEmpty()?
                    "Enable guest access via QR code in Music Assistant’s Party plugin.":"Unable to display this invite. Check the Party settings.");
        }
        setTextIfChanged(zoom,code!=null?"Enlarge QR":"Refresh code");
    }

    static String titleOf(JSONObject item) {
        String title=value(item.optJSONObject("media_item"),"name");
        if(!title.isEmpty()) return title;
        String name=value(item,"name");
        int split=name.indexOf(" - ");
        return split<0 ? name : name.substring(split+3);
    }

    static String artistOf(JSONObject item) {
        JSONObject media=item.optJSONObject("media_item");
        JSONArray list=media==null?null:media.optJSONArray("artists");
        StringBuilder names = new StringBuilder();
        if(list!=null) for(int i=0;i<list.length();i++) {
            String name=value(list.optJSONObject(i),"name");
            if(!name.isEmpty()) {
                if(names.length()>0) names.append(", ");
                names.append(name);
            }
        }
        if(names.length()>0) return names.toString();
        String name=value(item,"name");
        int split=name.indexOf(" - ");
        return split<0 ? value(media,"artist") : name.substring(0,split);
    }

    static int durationOf(JSONObject item) {
        if(item==null) return -1;
        JSONObject media=item.optJSONObject("media_item");
        return item.optInt("duration",media==null?-1:media.optInt("duration",-1));
    }
}

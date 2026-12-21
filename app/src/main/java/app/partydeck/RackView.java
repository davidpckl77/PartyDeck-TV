package app.partydeck;

import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import org.json.JSONObject;
import static app.partydeck.Visuals.*;
import static app.partydeck.PartyView.*;

/** Standalone music board that fits between Final Rack's scorecards and ball rail. */
final class RackView extends PlaybackBoard {
    static final int CODE=136;
    private final TextView song,artist,count,empty,prompt,player,pilot,inviteHelp;
    private final TextView[] titles=new TextView[4],artists=new TextView[4],tags=new TextView[4];
    private final ImageView[] covers=new ImageView[4];
    private final View[] lines=new View[4];
    private final int[] lengths={-2,-2,-2,-2};
    private final ImageView invite;
    private final View enlarge,queue;
    boolean inviteFocused() { return enlarge.hasFocus(); }
    private final TextView shortcuts,queueHint;
    private final View[] controls;
    private Bitmap code;
    private int ahead=-1;

    RackView(MainActivity host,float scale) {
        super(host,scale);
        RackDisplay.panel(this);
        art=picture(112,306,258,10,false);
        glyph("mark",390,312,22,MINT);
        title("PartyDeck",418,303,109,39,20);
        state=text("",527,307,129,32,14,MINT,true);
        state.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        song=title("",389,358,267,55,37);
        artist=text("",390,415,266,34,22,MUTED,false);
        bar=add(new Progress(this),390,470,266,35);
        length=text("",535,479,121,26,16,MUTED,false);
        length.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        shortcuts=text("← Controls     ↑ Display",390,526,266,32,17,WHITE,true);

        panel(670,306,1,258,0,0x28ffffff,0);
        title("Up next",686,300,119,37,21);
        count=text("",806,302,188,33,16,MUTED,false);
        count.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        empty=copy("",688,386,296,145,19,MUTED);
        for(int i=0;i<4;i++) {
            int y=340+56*i;
            lines[i]=panel(686,y,308,1,0,0x1affffff,0);
            covers[i]=picture(686,y+6,44,6,false);
            titles[i]=text("",741,y+5,252,24,18,WHITE,true);
            artists[i]=text("",741,y+29,168,22,15,MUTED,false);
            tags[i]=text("",909,y+29,85,22,14,MUTED,true);
            tags[i].setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        }
        queue=target("View queue",678,294,324,279,11,host::openQueue);
        queue.setFocusable(false);
        // The queue and QR remain touch targets. D-pad navigation also has explicit shortcuts.
        panel(1009,306,1,258,0,0x28ffffff,0);
        prompt=center("",1014,307,170,35,17,WHITE,true);
        invite=picture(1032,357,CODE,6,true);
        inviteHelp=copy("",1031,359,138,132,16,MUTED);
        inviteHelp.setGravity(Gravity.CENTER);
        zoom=center("",1014,509,170,33,16,MINT,true);
        enlarge=target("Enlarge guest QR code",1023,348,154,154,11,host::enlarge);
        enlarge.setFocusableInTouchMode(true);
        queueHint=center("↓ Queue",1018,539,164,28,15,MUTED,false);

        // Left reveals a control tray in place of the queue, keeping the track and clock visible.
        int first=getChildCount();
        panel(675,293,332,284,13,0xff161e2b,0x38ffffff);
        player=center("",688,304,306,34,18,WHITE,true);
        Glyph prev=round("prev","Previous track",703,354,52,false,()->host.control("previous"));
        toggle=round("pause","Pause",808,347,66,true,()->host.control("play_pause"));
        Glyph next=round("next","Next track",927,354,52,false,()->host.control("next"));
        TextView playlist=button("+ Playlist",693,435,143,46,()->host.playlists(0));
        TextView settings=button("Settings",849,435,140,46,host::settings);
        pilot=center("",687,492,308,36,16,MUTED,false);
        center("Back to close",687,528,308,31,15,MINT,false);
        controls=new View[getChildCount()-first];
        for(int i=0;i<controls.length;i++) controls[i]=getChildAt(first+i);
        row(prev,toggle,next,enlarge);
        row(playlist,settings,enlarge);
        column(prev,playlist);
        column(next,settings);
        toggle.setNextFocusDownId(playlist.getId());
        playlist.setNextFocusUpId(toggle.getId());
        enlarge.setOnFocusChangeListener((v,focus)->{
            v.setBackground(box(0,px(11),MINT,focus?px(3):0));
            if(focus && trayOpen()) hideTray();
        });
        enlarge.setOnKeyListener((v,key,event)->{
            if(event.getAction()!=KeyEvent.ACTION_DOWN) return false;
            if(key==KeyEvent.KEYCODE_DPAD_LEFT) {
                queue.setVisibility(GONE);
                shortcuts.setVisibility(INVISIBLE);
                queueHint.setVisibility(INVISIBLE);
                for(View control:controls) control.setVisibility(VISIBLE);
                toggle.requestFocus();
            } else if(key==KeyEvent.KEYCODE_DPAD_UP) host.display();
            else if(key==KeyEvent.KEYCODE_DPAD_DOWN) host.openQueue();
            else return false;
            return true;
        });
        notification=center("",116,494,250,64,16,INK,true);
        notification.setSingleLine(false);
        notification.setMaxLines(2);
        notification.setPadding(px(6),0,px(6),0);
        notification.setBackground(box(MINT,px(8),0,0));
        notification.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        notification.setVisibility(GONE);
        hideTray();
        enlarge.requestFocus();
    }

    private boolean trayOpen() { return toggle.getVisibility()==VISIBLE; }

    @Override void focusHome() {
        hideTray();
        enlarge.requestFocus();
    }

    boolean hideTray() {
        if(!trayOpen()) return false;
        for(View control:controls) control.setVisibility(GONE);
        queue.setVisibility(VISIBLE);
        shortcuts.setVisibility(VISIBLE);
        queueHint.setVisibility(VISIBLE);
        enlarge.requestFocus();
        return true;
    }

    @Override void update(MusicApi.Snapshot d) {
        updatePlayback(d);
        fit(song,d.current==null?"Ready for music":titleOf(d.current),37,21);
        fit(artist,d.current==null?(d.requests&&!d.join.isEmpty()?"Scan to request a song":"Add a playlist"):artistOf(d.current),22,16);
        setTextIfChanged(player,d.room.isEmpty()?"Party player":d.room);
        setTextIfChanged(pilot,host.pilotLabel());
        int remaining=Math.max(0,d.count-d.index-1);
        if(ahead!=remaining) {
            ahead=remaining;
            count.setText(ahead+" "+(ahead==1?"song":"songs"));
        }
        setTextIfChanged(empty,d.preview.length()==0?"No songs lined up yet. Press Left to add a playlist.":"");
        for(int i=0;i<4;i++) {
            JSONObject item=d.preview.optJSONObject(i);
            int visibility=item==null?GONE:VISIBLE;
            if(lines[i].getVisibility()!=visibility) {
                lines[i].setVisibility(visibility);
                covers[i].setVisibility(visibility);
                titles[i].setVisibility(visibility);
                artists[i].setVisibility(visibility);
                tags[i].setVisibility(visibility);
            }
            if(item==null) continue;
            host.artwork(covers[i],item,false);
            setTextIfChanged(titles[i],titleOf(item));
            setTextIfChanged(artists[i],artistOf(item));
            JSONObject extra=item.optJSONObject("extra_attributes");
            boolean boosted=extra!=null && extra.optBoolean("party_boosted");
            boolean guest=extra!=null && extra.optBoolean("party_guest");
            int display=boosted?-4:guest?-3:durationOf(item);
            if(lengths[i]!=display) {
                lengths[i]=display;
                tags[i].setText(boosted?"Boosted":guest?"Request":duration(display));
                tags[i].setTextColor(boosted?PEACH:guest?MINT:MUTED);
            }
        }
        Bitmap next=host.inviteFor(d.join);
        if(next!=code) { code=next; invite.setImageBitmap(code); }
        int visible=code==null?GONE:VISIBLE;
        if(invite.getVisibility()!=visible) invite.setVisibility(visible);
        setTextIfChanged(inviteHelp,code!=null?"":d.join.isEmpty()?
                "Enable guest access in Music Assistant’s Party settings.":"Press OK for a larger code.");
        describeIfChanged(enlarge,d.join.isEmpty()?"Refresh guest QR code":"Enlarge guest QR code");
        setTextIfChanged(prompt,d.join.isEmpty()?"Guest link off":d.requests?"Scan to add":"Scan for queue");
        setTextIfChanged(zoom,d.join.isEmpty()?"Refresh code":"OK to enlarge");
    }
}

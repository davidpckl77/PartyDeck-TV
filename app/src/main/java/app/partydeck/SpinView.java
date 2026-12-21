package app.partydeck;

import android.widget.TextView;
import static app.partydeck.Board.*;
import static app.partydeck.Visuals.*;

/** An opt-in receiver is independent of which Party queue the MA administrator selects. */
final class SpinView {
    private final MainActivity host;
    private TextView state,room;
    private final Runnable update=this::refresh;

    SpinView(MainActivity activity) { host=activity; }

    void attach(Board b,String active) {
        boolean enabled=SpinSettings.enabled(host);
        boolean limited=SpinSettings.limit(host)==2;
        b.brand("TV audio");
        b.title("Play music on this TV",64,99,1145,75,48);
        b.text(SpinSettings.name(host),67,187,1120,48,28,MINT,true);
        state=b.text("",67,244,1130,42,22,WHITE,true);
        room=b.text("",67,290,1130,41,21,MUTED,false);
        room(active);
        b.copy(enabled
                ?"In Music Assistant, choose this TV under Settings → Plugins → Party → Party Player. Allow this player for the TV account. Your previous queue stays with its player."
                :"Use Sendspin on a trusted home network. It connects to your Music Assistant host on port 8927 and reconnects after a restart. Open PartyDeck before playing music.",
                67,357,1120,116,22,WHITE);
        b.text(enabled
                ?(limited?"TV audio is limited to 2%. The receiver has its own volume control."
                         :"Music Assistant controls the player level. The receiver has its own volume control.")
                :"Starts with a 2% limit. Your current party player stays selected.",
                67,484,1130,44,20,PEACH,false);
        TextView back=b.button("Back",67,565,148,55,host::settings);
        TextView toggle=b.button(enabled?"Turn off player":"Enable player",234,565,222,55,()->{
            if(enabled) SpinSettings.disable(host);
            else SpinSettings.enable(host);
            host.tvAudio();
        });
        if(enabled) {
            TextView level=b.button(limited?"Volume limit":"Limit to 2%",475,565,223,55,()->{
                if(limited) host.audioLimit();
                else { SpinSettings.setLimit(host,2); host.tvAudio(); }
            });
            row(back,toggle,level);
        } else if(SpinSettings.canSave(host)) row(back,toggle);
        else { toggle.setEnabled(false); toggle.setFocusable(false); }
        back.requestFocus();
        resume();
    }

    void confirmLimit(Board b) {
        b.brand("TV audio");
        b.title("Allow full player volume?",65,135,1140,78,49);
        b.copy("Music Assistant could raise this TV’s audio from 2% to 100%. Turn down the receiver before continuing. This takes effect immediately, including during a song.",
                68,270,1098,156,25,WHITE);
        TextView cancel=b.button("Keep 2% limit",67,518,227,56,host::tvAudio);
        TextView allow=b.button("Allow up to 100%",313,518,253,56,()->{
            if(SpinSettings.enabled(host)) SpinSettings.setLimit(host,100);
            host.tvAudio();
        });
        row(cancel,allow);
        cancel.requestFocus();
    }

    void room(String active) {
        if(room!=null) setTextIfChanged(room,"Party player  ·  "+(active.isEmpty()?"Unavailable":active));
    }
    private void refresh() {
        if(state==null) return;
        if(!SpinSettings.canSave(host)) {
            setTextIfChanged(state,"A saved TV sign-in is required to reconnect.");
        } else if(!SpinSettings.enabled(host)) {
            setTextIfChanged(state,"Player off");
        } else {
            String level=SpinSettings.muted(host)?"Muted":Math.min(SpinSettings.volume(host),SpinSettings.limit(host))+"%";
            setTextIfChanged(state,SpinSettings.status+"  ·  "+level+"  ·  Reconnect after restart");
            state.postDelayed(update,1000);
        }
    }
    void resume() { pause(); refresh(); }
    void pause() { if(state!=null) state.removeCallbacks(update); }
    void detach() { pause(); room=null; state=null; }
}

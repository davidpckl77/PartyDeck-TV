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
                ?"Use 100% in Music Assistant to control loudness on the TV or receiver."
                :"Starts "+(SpinSettings.muted(host)?"muted":"at "+SpinSettings.volume(host)+"%")
                        +". Turn down the TV or receiver before playback.",
                67,484,1130,44,20,PEACH,false);
        TextView back=b.button("Back",67,565,148,55,host::settings);
        TextView toggle=b.button(enabled?"Turn off player":"Enable player",234,565,222,55,()->{
            if(enabled) SpinSettings.disable(host);
            else SpinSettings.enable(host);
            host.tvAudio();
        });
        if(enabled || SpinSettings.canSave(host)) row(back,toggle);
        else { toggle.setEnabled(false); toggle.setFocusable(false); }
        back.requestFocus();
        resume();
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
            String level=SpinSettings.muted(host)?"Muted":SpinSettings.volume(host)+"%";
            setTextIfChanged(state,SpinSettings.status+"  ·  "+level+"  ·  Reconnect after restart");
            state.postDelayed(update,1000);
        }
    }
    void resume() { pause(); refresh(); }
    void pause() { if(state!=null) state.removeCallbacks(update); }
    void detach() { pause(); room=null; state=null; }
}

package app.partydeck;

import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.TextView;

import static app.partydeck.Visuals.*;

/** Local presentation preference. No IPC, scorer dependency, or second player. */
final class RackDisplay {
    // Pilot.4's 1920x1080 cards end by y=401, and the 8-ball rail starts at y=904.
    // Round the 134,425 .. 1786,880 content region inward on the 1280x720 canvas.
    static final int X=90, Y=284, WIDTH=1100, HEIGHT=302;
    private RackDisplay() {}

    static void panel(Board b) {
        GradientDrawable bg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff22333b,0xff161d2a,0xff201e30});
        bg.setCornerRadius(b.px(18));
        bg.setStroke(Math.max(1,b.px(1)),0x40ffffff);
        b.add(new View(b.getContext()),X,Y,WIDTH,HEIGHT).setBackground(bg);
    }

    static final int AUTO=0,FULL=1,COMPACT=2;

    static void choose(MainActivity host,Board b,int selected) {
        b.glyph("mark",126,322,26,MINT);
        b.text("PartyDeck",163,314,277,42,23,WHITE,true);
        b.title("Display",125,363,350,62,46);
        b.copy("Automatic fills the TV until Final Rack shows a score. The other choices stay fixed.",
                128,432,360,122,20,MUTED);
        TextView auto=b.button("Automatic",503,354,205,65,()->host.setDisplay(AUTO));
        TextView full=b.button("Full screen",725,354,205,65,()->host.setDisplay(FULL));
        TextView scores=b.button("Final Rack",947,354,205,65,()->host.setDisplay(COMPACT));
        Board.row(auto,full,scores);
        b.text("OK to apply    ·    Back to cancel",503,435,649,41,19,WHITE,false)
                .setGravity(android.view.Gravity.CENTER);
        TextView choice=selected==COMPACT?scores:selected==FULL?full:auto;
        b.center("This TV  ·  "+choice.getText(),503,478,649,39,17,MUTED,false);
        choice.requestFocus();
    }
}

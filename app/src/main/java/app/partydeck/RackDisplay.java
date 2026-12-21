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

    static void choose(MainActivity host,Board b,boolean rack) {
        b.glyph("mark",126,322,26,MINT);
        b.text("PartyDeck",163,314,277,42,23,WHITE,true);
        b.title("Display",125,371,440,62,46);
        b.copy("Full screen uses the whole TV. Final Rack leaves room for the scores above and the balls below.",
                128,447,490,102,20,MUTED);
        TextView full=b.button("Full screen",660,347,216,65,()->host.setDisplay(false));
        TextView scores=b.button("Final Rack",893,347,248,65,()->host.setDisplay(true));
        Board.row(full,scores);
        Board.column(full,scores);
        b.text("OK to apply    ·    Back to cancel",660,435,487,41,19,WHITE,false)
                .setGravity(android.view.Gravity.CENTER);
        b.center("This TV  ·  "+(rack?"Final Rack":"Full screen"),660,478,487,39,17,MUTED,false);
        (rack?scores:full).requestFocus();
    }
}

package app.partydeck;

import android.graphics.Bitmap;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import static app.partydeck.Visuals.*;

/** One enlarged code, bound to the exact invite and permissions for this layout. */
final class InviteView extends Board {
    final String link;
    private final boolean requests,boosts;
    private final ImageView qr;
    private final TextView back;

    InviteView(MainActivity host,float scale,boolean rack,MusicApi.Snapshot data) {
        super(host,scale);
        link=data.join;
        requests=data.requests;
        boosts=data.boosts;
        String label=requests?"Scan to add a song":"Scan to see the queue";
        if(rack) {
            RackDisplay.panel(this);
            glyph("mark",150,328,27,MINT);
            title("PartyDeck",191,318,295,48,26);
            title(label,149,379,657,66,43);
            text(boosts?"Choose an upcoming song to boost it.":"Join from your phone.",
                    151,449,656,37,21,MUTED,false);
            qr=picture(863,315,240,9,true);
            back=button("Back to party",151,502,211,48,host::home);
        } else {
            center(label,90,34,1100,55,34,WHITE,true);
            qr=picture(380,104,520,20,true);
            if(boosts) {
                text("Already queued?",64,263,294,48,28,MINT,true);
                copy("Tap the song in the upcoming queue and choose Boost to move it up.",
                        64,323,275,180,23,WHITE);
                text("Already played?",945,263,286,48,28,PEACH,true);
                copy("Once a song starts, it’s too late to boost it. Choose an upcoming song instead.",
                        945,323,272,180,23,WHITE);
            }
            back=button("Back to party",523,639,234,46,host::home);
        }
        qr.setVisibility(View.INVISIBLE);
    }

    boolean matches(MusicApi.Snapshot data) {
        return link.equals(data.join) && requests==data.requests && boosts==data.boosts;
    }

    int pixels() { return qr.getLayoutParams().width; }
    void focusBack() { back.requestFocus(); }
    void ready(Bitmap bitmap) {
        qr.setImageBitmap(bitmap);
        qr.setVisibility(View.VISIBLE);
    }
}

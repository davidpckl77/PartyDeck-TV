package app.partydeck;

import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import static app.partydeck.PartyView.durationOf;
import static app.partydeck.Visuals.*;

/** The two TV layouts share one playback clock, player state and pending-command handling. */
abstract class PlaybackBoard extends Board {
    final MainActivity host;
    ImageView art;
    TextView notification, state, length, zoom;
    Progress bar;
    Glyph toggle;
    private MusicApi.Snapshot current;
    private int seconds=Integer.MIN_VALUE;
    private long hideNotice;

    PlaybackBoard(MainActivity host,float scale) {
        super(host,scale);
        this.host=host;
    }

    abstract void update(MusicApi.Snapshot d);

    void focusHome() { toggle.requestFocus(); }

    void defaultCoverReady(Bitmap sleeve) {
        if(art.getDrawable()==null) art.setImageBitmap(sleeve);
    }

    final void updatePlayback(MusicApi.Snapshot d) {
        if(d!=current && !d.notice.isEmpty()) {
            setTextIfChanged(notification,d.notice);
            notification.setVisibility(View.VISIBLE);
            hideNotice=SystemClock.elapsedRealtime()+6500;
        }
        current=d;
        updateStatus();
        host.artwork(art,d.current,true);
        int total=durationOf(d.current);
        if(total!=seconds) {
            seconds=total;
            setTextIfChanged(length,duration(total));
        }
        toggle.set(d.playing?"pause":"play",toggle.tint);
        describeIfChanged(toggle,d.playing?"Pause":"Play");
    }

    final void updateStatus() {
        if(current==null) return;
        setTextIfChanged(state,!current.available ? "PLAYER OFFLINE" :
                host.awaitingPlayback(current) ? (current.playing ? "PAUSING…" : "STARTING…") :
                current.playing ? "NOW PLAYING" : current.paused ? "PAUSED" :
                current.current==null ? "PARTY MODE" : "READY TO PLAY");
    }

    // Coalesce elapsed time, progress and transient notices onto the next visible change.
    final long tick() {
        if(current==null) return 0;
        long now=SystemClock.elapsedRealtime();
        if(hideNotice!=0 && now>=hideNotice) {
            notification.setText("");
            notification.setVisibility(View.INVISIBLE);
            hideNotice=0;
        }
        double position=current.current==null?0:current.positionAt(now);
        int pos=(int)position;
        bar.set(pos,seconds);
        long delay=hideNotice==0 ? 0 : hideNotice-now;
        if(current.current!=null && current.speed>0 && (seconds<=0 || pos<seconds)) {
            long next=Math.max(16,(long)Math.ceil((pos+1.0-position)*1000/current.speed));
            if(delay==0 || next<delay) delay=next;
        }
        return delay;
    }
}

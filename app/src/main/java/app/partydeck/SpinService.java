package app.partydeck;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

import java.io.IOException;

/** Maintains the TV's LAN receiver independently of the QR board and its authenticated polls. */
public final class SpinService extends Service {
    private static final String CHANNEL="partydeck_player";
    private volatile boolean closed;
    private Thread worker;
    private boolean playing;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (!SpinSettings.enabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker!=null) return START_STICKY;
        if (!playback(false)) {
            SpinSettings.status="Android blocked the player. Reopen PartyDeck to retry.";
            stopSelf();
            return START_NOT_STICKY;
        }
        SpinSettings.running=true;
        worker=new Thread(this::listen,"PartyDeck-Sendspin");
        worker.start();
        return START_STICKY;
    }

    // At boot only connect the network device. Android 15 forbids boot receivers
    // starting media playback. Add that type only for an incoming stream.
    synchronized boolean playback(boolean active) {
        if(closed || !SpinSettings.enabled(this)) return false;
        if(worker!=null && playing==active) return true;
        try {
            Notification.Builder n;
            if(Build.VERSION.SDK_INT>=26) {
                NotificationManager mgr=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
                mgr.createNotificationChannel(new NotificationChannel(CHANNEL,"TV player",NotificationManager.IMPORTANCE_LOW));
                n=new Notification.Builder(this,CHANNEL);
            } else n=new Notification.Builder(this);
            Intent open=new Intent(this,MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent action=PendingIntent.getActivity(this,0,open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification note=n.setContentTitle(SpinSettings.name(this))
                    .setContentText(active?"Receiving audio from Music Assistant":"Sendspin enabled · Open PartyDeck to show the board")
                    .setContentIntent(action).setSmallIcon(R.drawable.icon)
                    .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).build();
            if(Build.VERSION.SDK_INT>=29) {
                int type=ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
                if(active) type|=ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
                startForeground(17,note,type);
            } else startForeground(17,note);
            playing=active;
            return true;
        } catch(RuntimeException e) {
            android.util.Log.w("PartyDeckAudio","Foreground type unavailable, playback="+active+
                    ", reason="+e.getClass().getSimpleName());
            return false;
        }
    }

    private void status(String message) {
        if(!closed && SpinSettings.enabled(this)) SpinSettings.status=message;
    }

    private void listen() {
        int delay=1;
        while(!closed && SpinSettings.enabled(this)) {
            SpinLink link=null;
            boolean audioFailure=false;
            try {
                status("Connecting…");
                long start=SystemClock.elapsedRealtime();
                link=new SpinLink(this);
                link.connect();
                boolean ready=false;
                int limit=SpinSettings.limit(this);
                while(!closed && !link.failed() && SpinSettings.enabled(this)) {
                    if(limit!=SpinSettings.limit(this)) {
                        limit=SpinSettings.limit(this);
                        link.applyLimit();
                    }
                    if(link.tickReady()) {
                        if(!ready) status("Connected");
                        ready=true;
                    }
                    long elapsed=SystemClock.elapsedRealtime()-start;
                    if(!ready && elapsed>23000) break;
                    if(ready && elapsed>15000) delay=1;
                    Thread.sleep(150);
                }
            } catch(InterruptedException stopped) {
                return;
            } catch(IOException | RuntimeException failure) {
                // Do not log credentials, server messages or local addresses.
            } finally {
                if(link!=null) {
                    audioFailure=link.audioFailure();
                    link.shutdown();
                }
            }
            if(closed || !SpinSettings.enabled(this)) return;
            if(audioFailure) delay=Math.max(10,delay);
            status(audioFailure?"Audio interrupted · Retrying":"Offline · Retrying on the local network");
            try { Thread.sleep(delay*1000L); }
            catch(InterruptedException stopped) { return; }
            delay=Math.min(30,delay*2);
        }
    }

    @Override public void onDestroy() {
        synchronized(this) { closed=true; }
        SpinSettings.running=false;
        if(worker!=null) worker.interrupt();
        stopForeground(true);
        super.onDestroy();
    }
}

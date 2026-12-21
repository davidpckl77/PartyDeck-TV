package app.partydeck;

import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground-only, optional score overlay. No playback or score data crosses this boundary. */
final class OverlayWatch {
    interface Listener { void overlayChanged(boolean visible); }
    private static final String[] PACKAGES={"com.finalrack.tv.practice","com.finalrack.tv"};
    private final Context context;
    private final Listener listener;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Runnable scan=this::read;
    private int generation;
    private boolean watching, reading, again;
    private final ContentObserver events=new ContentObserver(ui) {
        @Override public void onChange(boolean self) { if(watching) read(); }
    };

    OverlayWatch(Context context,Listener listener) {
        this.context=context.getApplicationContext();
        this.listener=listener;
    }

    private Uri endpoint(String name) {
        return Uri.parse("content://"+name+".partydeck/overlay");
    }

    void start() {
        if(watching) return;
        watching=true;
        for(String name:PACKAGES) {
            try {
                context.getContentResolver().registerContentObserver(endpoint(name),false,events);
            } catch(RuntimeException unavailable) { /* Optional app, possibly absent. */ }
        }
        read();
    }

    void stop() {
        if(!watching) return;
        watching=false;
        ++generation;
        ui.removeCallbacks(scan);
        reading=again=false;
        try { context.getContentResolver().unregisterContentObserver(events); }
        catch(RuntimeException ignored) { }
    }

    void close() {
        stop();
        io.shutdownNow();
    }

    private boolean active(String name) {
        Uri uri=endpoint(name);
        try {
            ProviderInfo info=context.getPackageManager().resolveContentProvider(uri.getAuthority(),0);
            if(info==null || !name.equals(info.packageName)) return false;
            try(Cursor c=context.getContentResolver().query(uri,new String[]{"active"},null,null,null)) {
                return c!=null && c.moveToFirst() && c.getColumnCount()==1
                        && c.getColumnIndex("active")==0 && c.getInt(0)==1;
            }
        } catch(RuntimeException absent) { return false; }
    }

    private void read() {
        if(!watching) return;
        ui.removeCallbacks(scan);
        if(reading) { again=true; return; }
        reading=true;
        int ticket=generation;
        io.execute(()->{
            boolean visible=active(PACKAGES[0]) || active(PACKAGES[1]);
            ui.post(()->{
                if(ticket!=generation || !watching) return;
                reading=false;
                if(again) { again=false; read(); return; }
                listener.overlayChanged(visible);
                // Process death may bypass the scorer's last notification. No polling while idle.
                if(visible && watching) ui.postDelayed(scan,2000);
            });
        });
    }
}

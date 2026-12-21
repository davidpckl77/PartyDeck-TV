package app.partydeck;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import java.util.UUID;

/** Membership is explicit per TV. Never hand the Music Assistant token to the audio endpoint. */
final class SpinSettings {
    private static final String ENABLED = "spin.enabled";
    private static final String ID = "spin.id";
    private static final String LIMIT = "spin.limit";
    private static final String VOLUME = "spin.volume";
    private static final String MUTED = "spin.muted";
    static volatile String status = "Waiting for service";
    static volatile boolean running;

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("connection", Context.MODE_PRIVATE);
    }
    static boolean canSave(Context context) {
        return prefs(context).contains("secret") && !server(context).isEmpty();
    }
    static String server(Context context) { return prefs(context).getString("server", ""); }
    static boolean enabled(Context context) {
        return prefs(context).getBoolean(ENABLED,false) && canSave(context);
    }
    static String id(Context context) {
        SharedPreferences p = prefs(context);
        String id = p.getString(ID, "");
        if (id.isEmpty()) {
            id = UUID.randomUUID().toString();
            p.edit().putString(ID, id).apply();
        }
        return id;
    }
    static String name(Context context) {
        return "PartyDeck TV " + id(context).substring(0, 6).toUpperCase(java.util.Locale.US);
    }
    static int limit(Context context) { return prefs(context).getInt(LIMIT,2); }
    static int volume(Context context) { return prefs(context).getInt(VOLUME,2); }
    static boolean muted(Context context) { return prefs(context).getBoolean(MUTED,false); }
    static void volume(Context context, int value, boolean mute) {
        if(enabled(context)) prefs(context).edit().putInt(VOLUME,value).putBoolean(MUTED,mute).apply();
    }
    static void setLimit(Context context, int limit) {
        if(limit!=2 && limit!=100) return;
        prefs(context).edit().putInt(LIMIT,limit).apply();
    }
    static void enable(Context context) {
        if(!canSave(context)) return;
        prefs(context).edit().putBoolean(ENABLED,true).apply();
        connect(context);
    }
    static void connect(Context context) {
        if(!enabled(context) || running) return;
        Intent service = new Intent(context, SpinService.class);
        status = "Connecting…";
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(service);
            else context.startService(service);
        } catch (RuntimeException restricted) {
            status = "Background start blocked. Open PartyDeck and retry.";
        }
    }
    static void disable(Context context) {
        if (!prefs(context).getBoolean(ENABLED,false) && !running) return;
        prefs(context).edit().remove(ENABLED).remove(LIMIT).remove(VOLUME).remove(MUTED).apply();
        running = false;
        context.stopService(new Intent(context, SpinService.class));
        status = "Off";
    }
}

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
    private static final String LEVEL = "spin.level";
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
    static synchronized int volume(Context context) {
        SharedPreferences p = prefs(context);
        if (p.contains(LEVEL)) return p.getInt(LEVEL, 0);
        if (!p.getBoolean(ENABLED, false)) return 100;

        // Through 1.9.0 the server's requested level could be much louder
        // than the actual output. Carry the audible level forward once,
        // even when the first launch after upgrade is a boot reconnect.
        int requested = p.getInt("spin.volume", 2);
        int previous = p.getInt("spin.limit", 2) == 100 ? 100 : 2;
        int level = requested < 0 || requested > 100 ? 0 : Math.min(requested, previous);
        p.edit().putInt(LEVEL, level).remove("spin.limit").remove("spin.volume").apply();
        return level;
    }
    static boolean muted(Context context) { return prefs(context).getBoolean(MUTED,false); }
    static synchronized void volume(Context context, int value, boolean mute) {
        if(enabled(context)) prefs(context).edit().putInt(LEVEL,value).putBoolean(MUTED,mute).apply();
    }
    static synchronized void enable(Context context) {
        if(!canSave(context)) return;
        prefs(context).edit().putInt(LEVEL, volume(context)).putBoolean(ENABLED,true).apply();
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
    static synchronized void disable(Context context) {
        if (!prefs(context).getBoolean(ENABLED,false) && !running) return;
        // Volume and mute belong to this local player, like its ID. Expired
        // credentials or a new sign-in must not reset a quiet player to full.
        prefs(context).edit().putInt(LEVEL, volume(context)).remove(ENABLED).apply();
        running = false;
        context.stopService(new Intent(context, SpinService.class));
        status = "Off";
    }
}

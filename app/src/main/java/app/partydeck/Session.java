package app.partydeck;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Bind the encrypted token and the TV's request badges to a single sign-in. */
final class Session implements GuestProtection.Badges {
    private static final String KEY = "partydeck.session";
    private final SharedPreferences prefs;
    private final SharedPreferences pilotStore;
    private final Context app;

    Session(Context context) {
        app = context.getApplicationContext();
        prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE);
        pilotStore = context.getSharedPreferences("autopilot", Context.MODE_PRIVATE);
    }

    String address() { return prefs.getString("server", ""); }

    // Only confirmed appends count toward the next mix. This also works
    // when a streaming source doesn't provide a last-played timestamp.
    List<SmartMix.Track> mixHistory() {
        List<SmartMix.Track> tracks=new ArrayList<>();
        try {
            JSONArray saved=new JSONArray(prefs.getString("mixHistory","[]"));
            for(int i=0;i<saved.length();i++) {
                JSONArray t=saved.getJSONArray(i);
                tracks.add(new SmartMix.Track(t.getString(0),t.getString(1),t.getString(2),"",0));
            }
        } catch(org.json.JSONException ignored) { tracks.clear(); }
        return tracks;
    }

    void rememberMix(List<SmartMix.Track> added) {
        if(!prefs.contains("secret")) return;
        List<SmartMix.Track> tracks=mixHistory();
        tracks.addAll(added);
        JSONArray saved=new JSONArray();
        for(int i=Math.max(0,tracks.size()-300);i<tracks.size();i++) {
            SmartMix.Track t=tracks.get(i);
            saved.put(new JSONArray().put(t.uri).put(t.title).put(t.artist));
        }
        prefs.edit().putString("mixHistory",saved.toString()).apply();
    }
    synchronized void clear() {
        // Includes expired sessions and unreadable keys after a device reset.
        SpinSettings.disable(app);
        pilotStore.edit().clear().apply();
        SharedPreferences.Editor clear=prefs.edit();
        for (String key : prefs.getAll().keySet()) if (key.startsWith("guestPending:")) clear.remove(key);
        clear.remove("iv").remove("secret").remove("login").remove("badges")
                .remove("tvExpiry").remove(RequestArchive.PREF).remove("mixHistory").apply();
    }

    private static String pendingKey(String player, String queue) {
        return "guestPending:" + new JSONArray().put(player).put(queue);
    }

    @Override public synchronized String pending(String player, String queue) {
        return prefs.getString(pendingKey(player,queue), null);
    }

    @Override public synchronized boolean rememberPending(String player, String queue, String until) {
        if (!prefs.contains("secret")) return false;
        // commit waits for an earlier badge save on these same preferences.
        // A null value clears this specific queue's marker.
        return prefs.edit().putString(pendingKey(player,queue),until).commit();
    }

    // A server-generated copy has no guest flags. Only remember its opaque
    // queue item ID and priority for the saved session. Never persist songs.
    @Override public synchronized void save(String player, String queue, Map<String, Boolean> copies) {
        if (!prefs.contains("secret")) return;
        JSONArray rows = new JSONArray().put(player).put(queue);
        for (Map.Entry<String, Boolean> pair : copies.entrySet())
            rows.put(pair.getKey()).put(pair.getValue().booleanValue());
        prefs.edit().putString("badges", rows.toString()).apply();
    }

    @Override public void restore(String player, String queue, Map<String, Boolean> copies) {
        String encoded = prefs.getString("badges", "");
        if (encoded.isEmpty()) return;
        try {
            JSONArray rows = new JSONArray(encoded);
            if (!player.equals(rows.getString(0)) || !queue.equals(rows.getString(1))
                    || rows.length() > 514) return;
            for (int i = 2; i < rows.length(); i += 2)
                copies.put(rows.getString(i), rows.getBoolean(i + 1));
        } catch (org.json.JSONException malformed) {
            copies.clear();
        }
    }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY)) return (SecretKey)store.getKey(KEY, null);
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    boolean save(MusicApi api) {
        clear();
        prefs.edit().putString("server", api.server).apply();
        return store(api, false);
    }

    // Run on the API worker. Retain the password session until the new token
    // has been durably saved and read back through Android Keystore.
    synchronized boolean replace(MusicApi current, MusicApi next) {
        MusicApi previous = restore(false);
        if (previous == null || !previous.loginSession || !previous.token.equals(current.token)
                || !next.server.equals(previous.server) || next.tvExpiry.isEmpty()) return false;
        SharedPreferences.Editor rollback = prefs.edit().putString("iv", prefs.getString("iv", ""))
                .putString("secret", prefs.getString("secret", "")).putBoolean("login", true)
                .remove("tvExpiry");
        if (store(next, true)) {
            MusicApi saved = restore(false);
            if (saved != null && !saved.loginSession && saved.token.equals(next.token)
                    && saved.tvExpiry.equals(next.tvExpiry)) return true;
        }
        rollback.commit();
        return false;
    }

    private boolean store(MusicApi api, boolean durable) {
        if (Build.VERSION.SDK_INT < 23) return false;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            cipher.updateAAD(api.server.getBytes(StandardCharsets.UTF_8));
            byte[] secret = cipher.doFinal(api.token.getBytes(StandardCharsets.UTF_8));
            SharedPreferences.Editor change = prefs.edit().putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                    .putString("secret", Base64.encodeToString(secret, Base64.NO_WRAP))
                    .putString("tvExpiry", api.tvExpiry).putBoolean("login", api.loginSession);
            if (durable) {
                if (!change.commit()) return false;
            } else change.apply();
            api.protection.badges = this;
            api.archive.restore(prefs);
            api.pilot.attach(pilotStore);
            return true;
        } catch (Exception unavailable) { return false; }
    }

    MusicApi restore() { return restore(true); }
    MusicApi checkedSession() { return restore(false); }

    private MusicApi restore(boolean clearInvalid) {
        if (Build.VERSION.SDK_INT < 23 || !prefs.contains("secret")) return null;
        try {
            String server = MusicApi.address(address());
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(),
                    new GCMParameterSpec(128, Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)));
            cipher.updateAAD(server.getBytes(StandardCharsets.UTF_8));
            String token = new String(cipher.doFinal(Base64.decode(prefs.getString("secret", ""),
                    Base64.NO_WRAP)), StandardCharsets.UTF_8);
            if (!token.isEmpty()) {
                MusicApi api = new MusicApi(server, token, prefs.getBoolean("login", false));
                api.tvExpiry = prefs.getString("tvExpiry", "");
                api.protection.badges = this;
                api.archive.restore(prefs);
                api.pilot.attach(pilotStore);
                return api;
            }
        } catch (Exception unavailable) { if(clearInvalid) clear(); }
        return null;
    }
}

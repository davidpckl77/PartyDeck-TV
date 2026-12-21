package app.partydeck;

import android.content.SharedPreferences;
import android.util.Base64;

import java.io.IOException;
import java.util.List;

/** One private preference, tied to the signed-in TV account by AutoPilot. */
final class MemoryStore {
    private static final String KEY = "partyMemory";
    private SharedPreferences prefs;
    private PartyMemory memory;

    synchronized void attach(SharedPreferences store) {
        prefs = store;
        memory = null;
    }

    synchronized void detach() {
        attach(null);
    }

    private PartyMemory load() {
        if (memory != null) return memory;
        if (prefs != null) {
            try {
                String stored = prefs.getString(KEY, "");
                if (!stored.isEmpty()) memory = PartyMemory.decode(Base64.decode(stored, Base64.NO_WRAP));
            } catch (IOException | IllegalArgumentException | ClassCastException invalid) {
                // Discard unreadable recaps without touching playback or history.
                prefs.edit().remove(KEY).apply();
            }
        }
        if (memory == null) memory = new PartyMemory();
        return memory;
    }

    private void save() {
        if (prefs != null)
            prefs.edit().putString(KEY, Base64.encodeToString(memory.encode(), Base64.NO_WRAP)).apply();
    }

    synchronized void record(String player, String queue, String room, SmartMix.Track play,
                             boolean guest, boolean boost) {
        if (load().record(player, queue, room, play, guest, boost)) save();
    }

    synchronized List<PartyMemory.Party> parties() {
        return load().parties(System.currentTimeMillis() / 1000L);
    }

    synchronized boolean end(String id) {
        if (!load().end(id)) return false;
        save();
        return true;
    }

    synchronized boolean forget(String id) {
        if (!load().forget(id)) return false;
        save();
        return true;
    }

    synchronized void clear() {
        memory = new PartyMemory();
        if (prefs != null) prefs.edit().remove(KEY).apply();
    }
}

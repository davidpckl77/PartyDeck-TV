package app.partydeck;

import android.content.SharedPreferences;
import app.partydeck.SmartMix.Track;
import org.json.JSONArray;
import org.json.JSONException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Stored alongside the signed-in TV's private play history. No outstanding actions are saved. */
final class SkipStore extends SkipLearning {
    private static final String KEY = "skips.v1";
    private SharedPreferences prefs;

    synchronized void attach(SharedPreferences store) {
        detach();
        prefs = store;
        if (store == null || !store.contains(KEY)) return;
        try {
            JSONArray data = new JSONArray(store.getString(KEY, ""));
            JSONArray savedIds = data.getJSONArray(2), rows = data.getJSONArray(3);
            List<String> ids = new ArrayList<>();
            List<Entry> entries = new ArrayList<>();
            for (int i = Math.max(0, savedIds.length() - LIMIT); i < savedIds.length(); i++)
                ids.add(savedIds.getString(i));
            for (int i = Math.max(0, rows.length() - LIMIT); i < rows.length(); i++) {
                JSONArray row = rows.getJSONArray(i);
                Track t = new Track(row.getString(0), row.getString(1), row.getString(2), "", 0);
                entries.add(new Entry(t, row.getInt(3), row.getLong(4)));
            }
            restore(data.getString(0), data.getString(1), ids, entries);
        } catch (JSONException | ClassCastException invalid) {
            // Ignore damaged state. Never infer ownership from the current queue.
            clear();
        }
    }

    synchronized void detach() {
        prefs = null;
        clear();
    }

    @Override void persist(String player, String queue, Set<String> ids, List<Entry> entries) {
        if (prefs == null) return;
        if (ids.isEmpty() && entries.isEmpty()) {
            prefs.edit().remove(KEY).apply();
            return;
        }
        JSONArray rows = new JSONArray();
        for (Entry e : entries)
            rows.put(new JSONArray().put(e.track.uri).put(e.track.title).put(e.track.artist)
                    .put(e.count).put(e.at));
        JSONArray data = new JSONArray().put(player).put(queue).put(new JSONArray(ids)).put(rows);
        prefs.edit().putString(KEY, data.toString()).apply();
    }
}

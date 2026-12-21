package app.partydeck;

import app.partydeck.PartyMemory.Party;
import app.partydeck.SmartMix.Track;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/** Explicit, additive save of one recap. The caller serializes saves on the TV. */
final class PartyExport {
    private static final String CHECK = "Could not confirm the save. Check the playlist in Music Assistant.";

    static String name(Party party) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone(party.zone));
        return "PartyDeck " + format.format(new Date(party.start * 1000L)) + " " + party.id.substring(0, 8);
    }

    static List<Track> songs(Party party) {
        return missing(party, Collections.emptySet());
    }

    private static int first(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    // A corrected title can link a library URI to a YouTube copy later in the party.
    // Merge both aliases before picking the first playable URI in each group.
    private static List<Track> missing(Party party, Set<String> saved) {
        List<Track> tracks = new ArrayList<>();
        Map<String,Integer> aliases = new HashMap<>();
        int[] parent = new int[party.plays.size()];
        for (Track t : party.plays) {
            if (!SmartMix.TRACK_URI.matcher(t.uri).matches()) continue;
            int i = tracks.size();
            tracks.add(t);
            parent[i] = i;
            for (String alias : new String[]{t.uri, SmartMix.key(t)}) {
                Integer previous = aliases.put(alias, i);
                if (previous == null) continue;
                int a = first(parent, previous), b = first(parent, i);
                parent[Math.max(a, b)] = Math.min(a, b);
            }
        }
        boolean[] present = new boolean[tracks.size()];
        for (Map.Entry<String,Integer> alias : aliases.entrySet())
            if (saved.contains(alias.getKey())) present[first(parent, alias.getValue())] = true;
        List<Track> result = new ArrayList<>();
        for (int i = 0; i < tracks.size(); i++)
            if (parent[i] == i && !present[i]) result.add(tracks.get(i));
        return result;
    }

    private static void check(MusicApi.Watch watch) throws MusicApi.Problem {
        if (!watch.enabled() || Thread.currentThread().isInterrupted())
            throw new MusicApi.Problem(0, "Playlist save cancelled.");
    }

    private static boolean uncertain(IOException failure) {
        if (!(failure instanceof MusicApi.Problem)) return true;
        int status = ((MusicApi.Problem)failure).status;
        return status >= 500 || status == 408;
    }

    // A lost response can hide a completed write. Retry only reads.
    private static String destination(MusicApi api, String name, MusicApi.Watch watch) throws Exception {
        String id = RequestArchive.find(api, name);
        if (!id.isEmpty()) return id;
        check(watch);
        try {
            id = RequestArchive.create(api, name, watch);
        } catch (IOException failure) {
            if (!uncertain(failure)) throw failure;
        }
        if (id.isEmpty()) {
            for (int i = 0; i <= 5; i++) {
                if (i > 0) Thread.sleep(i * 250L);
                check(watch);
                id = RequestArchive.find(api, name);
                if (!id.isEmpty()) return id;
            }
            throw new MusicApi.Problem(0, CHECK);
        }
        return id;
    }

    static void save(MusicApi api, Party party, MusicApi.Watch watch) throws MusicApi.Problem {
        try {
            check(watch);
            if (songs(party).isEmpty())
                throw new MusicApi.Problem(0, "This party has no songs with a Music Assistant track ID.");
            String name = name(party);
            String id = destination(api, name, watch);
            List<Track> additions = missing(party, RequestArchive.saved(api, id, watch));
            if (additions.isEmpty()) return;
            JSONArray uris = new JSONArray();
            for (Track t : additions) uris.put(t.uri);
            // The library may have changed during the paged read.
            if (!id.equals(RequestArchive.find(api, name)))
                throw new MusicApi.Problem(0, "Playlist changed. No tracks were added.");
            check(watch);
            try {
                api.call("music/playlists/add_playlist_tracks",
                        new JSONObject().put("db_playlist_id", id).put("uris", uris));
            } catch (IOException failure) {
                if (!uncertain(failure)) throw failure;
            }
            // Music Assistant acknowledges a background task before its tracks appear.
            for (int i = 0; i <= 5; i++) {
                if (i > 0) Thread.sleep(i * 250L);
                check(watch);
                if (missing(party, RequestArchive.saved(api, id, watch)).isEmpty()) return;
            }
            throw new MusicApi.Problem(0, CHECK);
        } catch (MusicApi.Problem failure) {
            if (failure.status == 403) throw new MusicApi.Problem(403,
                    "This TV account needs library write access to save a party.");
            throw failure;
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new MusicApi.Problem(0, "Playlist save cancelled.");
        } catch (Exception invalid) {
            throw new MusicApi.Problem(0, CHECK);
        }
    }
}

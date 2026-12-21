package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;

/** Picks background songs for AutoPilot. Only the catalog can supply playable tracks. */
final class PilotSelector {
    static final int SOCIAL = 0, CHILL = 1, PARTY = 2, SURPRISE = 3;
    private static final long DAY = 86400L;
    static final int GAP = 10;
    private static final int FORGOTTEN = 0, OLD = 1, YOUTUBE = 2, REQUEST = 3, UNKNOWN = 4;
    private static final int[][] ROTATION = {
            schedule(7, 5, 3, 3, 2), // Social
            schedule(9, 6, 2, 2, 1), // Chill
            schedule(4, 3, 4, 8, 1), // Party
            schedule(3, 7, 3, 1, 6)  // Surprise
    };
    private static final Pattern CALM = Pattern.compile(
            "(?i)\\b(?:ambient|downtempo|chill(?:out|hop)?|lounge|lo[- ]?fi|soft rock|smooth jazz|bossa nova|acoustic)\\b");
    private static final Pattern DANCE = Pattern.compile(
            "(?i)\\b(?:dance(?:hall)?|disco|edm|house|techno|trance|funk|reggaeton|eurodance|drum (?:and|&) bass)\\b");
    private static final Pattern YT_URI = Pattern.compile(
            "(?i)^(?:ytmusic|youtube(?:_music)?)(?:--[^:]*)?://");

    static int target(int mode, int category) {
        int percent=0;
        for (int slot:ROTATION[mode]) if (slot==category) percent+=5;
        return percent;
    }

    // Interleave each 20-song rotation, so even one-song refills share the same targets.
    private static int[] schedule(int... weights) {
        int[] slots = new int[20], debt = new int[weights.length];
        for (int i = 0; i < slots.length; i++) {
            int next = 0;
            for (int j = 0; j < weights.length; j++) {
                debt[j] += weights[j];
                if (debt[j] > debt[next]) next = j;
            }
            slots[i] = next;
            debt[next] -= slots.length;
        }
        return slots;
    }

    private static final class Song {
        Song parent;
        Track track;
        int source, plays, category;
        boolean favorite, excluded, fitsMode;
        long latest;
        double rank;

        Song root() {
            Song r = this;
            while (r.parent != null) r = r.parent;
            if (r != this) parent = r;
            return r;
        }

        void candidate(Track t, int priority) {
            if (track == null || priority > source) {
                track = t;
                source = priority;
            }
        }

        void merge(Song other) {
            if (other == null) return;
            Song r = other.root();
            if (r == this) return;
            r.parent = this;
            if (r.track != null) candidate(r.track, r.source);
            plays += r.plays;
            latest = Math.max(latest, r.latest);
            favorite |= r.favorite;
            excluded |= r.excluded;
            fitsMode |= r.fitsMode;
        }
    }

    private final List<Song> songs = new ArrayList<>();
    private final Map<String, Song> aliases = new HashMap<>();

    // An observed play can bridge a provider URI and a different library spelling.
    // Join every alias before testing the newest date or the queue exclusions.
    private Song link(Track t) {
        Song s = new Song();
        s.latest = t.lastPlayed;
        if (!t.uri.isEmpty()) s.merge(aliases.put("u:" + t.uri, s));
        if (!SmartMix.key(t).isEmpty()) s.merge(aliases.put("s:" + SmartMix.key(t), s));
        songs.add(s);
        return s;
    }

    private void omit(List<Track> rows) {
        for (Track t : rows) if (t != null) link(t).excluded = true;
    }

    static boolean youtube(Track t) {
        return "Liked Music".equals(t.source) || "My Supermix".equals(t.source)
                || YT_URI.matcher(t.uri).find();
    }

    private void add(Track t, int mode) {
        if (t == null || t.uri.isEmpty() || t.title.isEmpty()) return;
        Song s = link(t);
        // A request that also appears on YouTube counts toward just one target.
        s.candidate(t, "PartyDeck Requests".equals(t.source) ? REQUEST : youtube(t) ? YOUTUBE : OLD);
        s.favorite |= "Favorites".equals(t.source);
        s.fitsMode |= (mode == CHILL && CALM.matcher(t.genres).find())
                || (mode == PARTY && DANCE.matcher(t.genres).find());
    }

    private List<Song> ranked(long now, long seed) {
        List<Song> pool = new ArrayList<>();
        Random random = new Random(seed);
        for (Song s : songs) {
            if (s.parent != null || s.track == null || s.excluded) continue;
            if (SmartMix.isRecent(s.latest, now)) continue;
            long age = s.latest == 0 ? 0 : now - s.latest;
            if (s.source == REQUEST || s.source == YOUTUBE) s.category = s.source;
            else if (s.latest == 0) s.category = UNKNOWN;
            else if (age >= 180 * DAY && (s.favorite || s.plays >= 2)) s.category = FORGOTTEN;
            else s.category = OLD;
            int weight = age >= 180 * DAY ? 3 : age >= 90 * DAY ? 2 : 1;
            if (s.fitsMode) weight *= 3;
            s.rank = -Math.log(1.0 - random.nextDouble()) / weight;
            pool.add(s);
        }
        Collections.sort(pool, (a, b) -> Double.compare(a.rank, b.rank));
        return pool;
    }

    static List<Track> select(List<Track> candidates, List<Track> omit, List<Track> tail,
                              List<Track> history, int limit, long nowSeconds, long seed,
                              int mode, int offset) {
        List<Track> result = new ArrayList<>();
        if (limit <= 0 || candidates.isEmpty()) return result;
        if (mode < SOCIAL || mode > SURPRISE) mode = SOCIAL;
        PilotSelector catalog = new PilotSelector();
        for (Track t : candidates) catalog.add(t, mode);
        for (Track t : history) if (t != null && t.lastPlayed > 0) catalog.link(t).plays++;
        catalog.omit(omit);
        catalog.omit(tail);
        List<Song> pool = catalog.ranked(nowSeconds, seed);
        int[] slots = ROTATION[mode];
        int start = Math.max(0, offset) % slots.length;
        Map<String, Integer> lastArtist = new HashMap<>();
        for (int i = Math.max(0, tail.size() - GAP); i < tail.size(); i++) {
            Track t = tail.get(i);
            if (t != null && !SmartMix.artistKey(t).isEmpty())
                lastArtist.put(SmartMix.artistKey(t), i - tail.size());
        }
        while (!pool.isEmpty() && result.size() < limit) {
            int pos = result.size(), desired = slots[(start + pos) % slots.length];
            int best = -1, score = -1;
            for (int i = 0; i < pool.size(); i++) {
                Song s = pool.get(i);
                Integer previous = lastArtist.get(SmartMix.artistKey(s.track));
                int gap = previous == null ? GAP : Math.min(GAP, pos - previous - 1);
                // Prefer a full artist gap, then the target, then dated library picks.
                int priority = s.category == desired ? 3 : s.category <= OLD ? 2 : 1;
                int value = gap * 4 + priority;
                if (value > score) {
                    best = i;
                    score = value;
                    if (score == GAP * 4 + 3) break;
                }
            }
            Track t = pool.remove(best).track;
            result.add(t);
            if (!SmartMix.artistKey(t).isEmpty()) lastArtist.put(SmartMix.artistKey(t), pos);
        }
        return result;
    }
}

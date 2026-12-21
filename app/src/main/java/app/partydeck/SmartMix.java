package app.partydeck;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/** Select background music only. Guest requests bypass the history rules. */
final class SmartMix {
    static final Pattern TRACK_URI = Pattern.compile(
            "(?i)(?!(?:https?|file|content|ftp|url|data|javascript|rtsp|smb)(?:--[^:]*)?://)"
                    + "[a-z0-9][a-z0-9_.-]*://track/(?!\\.{1,2}$)[a-z0-9_.~%+-]+");
    private static final long DAY = 86400L;
    static final int REPEAT_DAYS = 14;
    static final long REPEAT_SECONDS = REPEAT_DAYS * DAY;
    private static final int GAP = 10;
    private static final Pattern PUNCTUATION = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern FEATURE = Pattern.compile("(?i)\\s+(?:feat(?:uring)?|ft)\\.?\\s+.*");
    // Strip release labels but keep ordinary parenthetical parts of song titles.
    private static final Pattern EDITION = Pattern.compile(
            "(?i)(?:\\s*[(\\[]|\\s+[-–—]\\s+)(?:\\d{4}\\s+)?"
                    + "(?:remaster(?:ed)?|live|remix|radio edit|album version|single version|"
                    + "acoustic|mono|stereo|official|lyrics?|feat(?:uring)?|ft)\\b.*$");

    static final class Track {
        final String uri, title, artist, source, genres;
        final long lastPlayed; // Unix seconds, zero when no play date is known.
        private final String artistKey, songKey;

        Track(String uri, String title, String artist, String source, long lastPlayed) {
            this(uri, title, artist, source, lastPlayed, "");
        }

        Track(String uri, String title, String artist, String source, long lastPlayed, String genres) {
            this.uri = clean(uri);
            this.genres = clean(genres);
            this.title = clean(title);
            this.artist = clean(artist);
            this.source = clean(source);
            this.lastPlayed = Math.max(0, lastPlayed);
            artistKey = normalize(this.artist);
            String name = normalize(this.title);
            songKey = name.isEmpty() || artistKey.isEmpty() ? this.uri : artistKey + "|" + name;
        }
    }

    private static String clean(String s) { return s == null ? "" : s.trim(); }

    private static String normalize(String s) {
        String base = FEATURE.matcher(EDITION.matcher(s).replaceFirst("")).replaceFirst("");
        return PUNCTUATION.matcher(Normalizer.normalize(base.toLowerCase(Locale.ROOT),
                Normalizer.Form.NFD)).replaceAll("");
    }

    static String key(Track track) { return track.songKey; }
    static String artistKey(Track track) { return track.artistKey; }

    static boolean isRecent(long lastPlayed, long nowSeconds) {
        return lastPlayed > 0 && nowSeconds - lastPlayed < REPEAT_SECONDS;
    }

    // Join aliases transitively. An excluded URI or recent play disqualifies
    // every version, even if e.g. only the library copy has a play date.
    private static final class Song {
        Track track;
        Song parent;
        boolean excluded;
        double rank;

        Song(Track t) { track = t; }
        Song root() {
            Song r = this;
            while (r.parent != null) r = r.parent;
            if (r != this) parent = r;
            return r;
        }

        void merge(Song other) {
            if (other == null || other.root() == this) return;
            Song r = other.root();
            r.parent = this;
            excluded |= r.excluded;
            if (r.track.lastPlayed > track.lastPlayed) track = r.track;
        }
    }

    private static void collect(List<Track> tracks, boolean exclude, List<Song> songs,
                                Map<String, Song> aliases) {
        for (Track t : tracks) {
            if (t == null || (!exclude && (t.uri.isEmpty() || t.title.isEmpty()))) continue;
            Song song = new Song(t);
            song.excluded = exclude;
            if (!t.uri.isEmpty()) song.merge(aliases.put("u:" + t.uri, song));
            if (!key(t).isEmpty()) song.merge(aliases.put("s:" + key(t), song));
            songs.add(song);
        }
    }

    // Only diagnose an empty search as all recent when we can account for
    // every candidate. A queued track or a skip hold alone is not a listen.
    static boolean allRecentlyPlayed(List<Track> candidates, List<Track> plays,
                                     Set<String> recentUris, long nowSeconds) {
        if (candidates.isEmpty()) return false;
        List<Song> songs = new ArrayList<>();
        Map<String, Song> aliases = new HashMap<>();
        collect(candidates, false, songs, aliases);
        collect(plays, true, songs, aliases);
        Set<Song> undatedPlays = new HashSet<>();
        for (String uri : recentUris) {
            Song match = aliases.get("u:" + uri);
            if (match != null) undatedPlays.add(match.root());
        }
        for (Track t : candidates) {
            Song match = aliases.get("u:" + t.uri);
            if (match == null) return false;
            Song root = match.root();
            if (!isRecent(root.track.lastPlayed, nowSeconds) && !undatedPlays.contains(root)) return false;
        }
        return true;
    }

    static List<Track> select(List<Track> candidates, List<Track> exclude, int limit,
                              long nowSeconds, long seed) {
        List<Track> result = new ArrayList<>();
        if (limit <= 0) return result;
        List<Song> songs = new ArrayList<>(), pool = new ArrayList<>();
        Map<String, Song> aliases = new HashMap<>();
        collect(candidates, false, songs, aliases);
        collect(exclude, true, songs, aliases);
        Random random = new Random(seed);
        for (Song s : songs) {
            if (s.parent != null || s.excluded) continue;
            long played = s.track.lastPlayed;
            if (isRecent(played, nowSeconds)) continue;
            long age = played == 0 ? 0 : nowSeconds - played;
            // A 90-day absence gets twice the weight, six months gets three times the weight.
            int weight = age >= 180 * DAY ? 3 : age >= 90 * DAY ? 2 : 1;
            s.rank = -Math.log(1.0 - random.nextDouble()) / weight;
            pool.add(s);
        }
        Collections.sort(pool, (a, b) -> Double.compare(a.rank, b.rank));
        int dated = 0;
        Map<String, Integer> last = new HashMap<>();
        while (result.size() < limit && !pool.isEmpty()) {
            int pos = result.size();
            // Keep the 15% target for unknown dates. All eligible dated songs
            // share the remaining 85%, with artist spacing taking priority.
            boolean wantDated = dated < (85 * (pos + 1) + 50) / 100;
            int best = -1, score = -1;
            for (int i = 0; i < pool.size(); i++) {
                Song s = pool.get(i);
                Integer prev = last.get(s.track.artistKey);
                int gap = prev == null ? GAP : Math.min(GAP, pos - prev - 1);
                int priority = (s.track.lastPlayed > 0) == wantDated ? 1 : 0;
                int value = 2 * gap + priority;
                if (value > score) {
                    best = i;
                    score = value;
                    if (value == 2 * GAP + 1) break;
                }
            }
            Song next = pool.remove(best);
            result.add(next.track);
            if (next.track.lastPlayed > 0) dated++;
            if (!next.track.artistKey.isEmpty()) last.put(next.track.artistKey, pos);
        }
        return result;
    }
}

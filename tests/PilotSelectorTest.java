package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static app.partydeck.PilotSelector.*;

/** Synthetic catalog, queue and observed play events. No Android or Music Assistant needed. */
public final class PilotSelectorTest {
    private static final long NOW = 1_800_000_000L, DAY = 86400L;
    private static final List<Track> NONE = Collections.emptyList();

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static Track song(String id, String artist, String source, int days) {
        return new Track("library://track/" + id, "Song " + id, artist, source,
                days < 0 ? 0 : NOW - days * DAY);
    }

    private static Track play(Track track, int days) {
        return new Track("ytmusic://track/" + track.title.hashCode(), track.title + " (Live)",
                track.artist + " feat. Guest", "Observed", NOW - days * DAY);
    }

    private static void history() {
        Track a = song("1", "Beyoncé", "Favorites", 360);
        Track b = new Track("ytmusic://track/video", "Song 1 (Remastered)", "BEYONCE", "Liked Music", 0);
        Track bridge = new Track(b.uri, "Radio", "Guest", "History", NOW - 300 * DAY);
        Track recent = new Track("library://track/2", "Radio", "Guest", "History", NOW - DAY);
        Track other = new Track("library://track/1b", "Song 1", "Another", "Library", NOW - 14 * DAY);
        Track request = song("3", "Artist", "PartyDeck Requests", -1);
        Track future = new Track("x", "Future", "Future", "Library", NOW + 1);
        Track almost = new Track("y", "Almost", "Almost", "Library", NOW - 14 * DAY + 1);
        Track old = song("4", "Singer", "Library", 60);
        List<Track> pool = Arrays.asList(a, b, request, future, almost, null, other, old);
        List<Track> events = Arrays.asList(bridge, recent, play(request, 3), play(old, 40),
                song("history-only", "History", "Observed", 400));
        List<Track> kept = select(pool, NONE, NONE, events, 99, NOW, 1, SOCIAL, 0);
        check(kept.size() == 2 && kept.containsAll(Arrays.asList(old, other)),
                "Recent plays and future dates blocked transitively. Only candidates returned");
        check(select(Arrays.asList(a, b), NONE, NONE, NONE, 5, NOW, 1, SOCIAL, 0).size() == 1,
                "Duplicate local / YouTube candidate");
        check(select(Collections.singletonList(b), NONE, NONE, Arrays.asList(song("1", "Beyoncé", "Local", 1)),
                5, NOW, 1, SOCIAL, 0).isEmpty(), "Recent local song blocks YouTube copy");
        check(select(Arrays.asList(a, b), Arrays.asList(recent), NONE, Arrays.asList(bridge),
                5, NOW, 1, SOCIAL, 0).isEmpty(), "Omissions follow alias chain through play history");
        check(select(Arrays.asList(a), NONE, Arrays.asList(b), NONE, 5, NOW, 1, SOCIAL, 0).isEmpty(),
                "Queue tail also blocks alternate providers");
        Track forgotten = song("5", "Old", "Library", -1);
        List<Track> twoPlays = Arrays.asList(play(forgotten, 180), play(forgotten, 250));
        for (int i = 0; i < 32; i++)
            check(select(Arrays.asList(forgotten, old), NONE, NONE, twoPlays, 1, NOW, i, SOCIAL, 0)
                    .get(0) == forgotten, "Two old plays earn a forgotten slot even without a library date");
        check(select(Arrays.asList(forgotten, old), NONE, NONE, Arrays.asList(play(forgotten, 1)),
                1, NOW, 7, SOCIAL, 0).get(0) == old, "Recent observation overrides missing date");
        List<Track> observed = Arrays.asList(play(forgotten, 14));
        check(select(Arrays.asList(forgotten), NONE, NONE, observed, 1, NOW - 1, 7, SOCIAL, 0).isEmpty(),
                "A TV observation blocks an alias until the full two weeks have elapsed");
        check(select(Arrays.asList(forgotten), NONE, NONE, observed, 1, NOW, 7, SOCIAL, 0).size() == 1,
                "Exactly fourteen days is eligible");
    }

    private static void largeHistory() {
        List<Track> pool = new ArrayList<>(), queued = new ArrayList<>(), plays = new ArrayList<>();
        for (int i = 0; i < 1010; i++) {
            Track t = song("local" + i, "Artist " + i, "Library", 360);
            pool.add(t);
            if (i < 900) queued.add(t);
            // Some songs last played months ago were recently heard on another service.
            if (i >= 900 && i < 1000) {
                for (int j = 30; j > 0; j--) plays.add(play(t, j));
            }
        }
        List<Track> batch = select(pool, queued, queued.subList(890, 900), plays, 10, NOW, 17, SOCIAL, 0);
        check(batch.size() == 10 && batch.containsAll(pool.subList(1000, 1010)),
                "3,000 plays and 900 queue rows leave exactly ten eligible tracks");
    }

    private static void rotations() {
        int[][] targets = {{35,25,15,15,10}, {45,30,10,10,5}, {20,15,20,40,5}, {15,35,15,5,30}};
        String[] sources = {"Favorites", "Library", "My Supermix", "PartyDeck Requests", "Library"};
        int[] days = {190, 14, -1, -1, -1};
        List<Track> pool = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            int group = i % 5;
            Track t = song(Integer.toString(i), "Artist " + i, sources[group], days[group]);
            if (group == 2) {
                if (i % 3 == 0) t = new Track("ytmusic--abc://track/" + i, t.title, t.artist, "Library", 0);
                if (i % 3 == 1) t = new Track(t.uri, t.title, t.artist, "Liked Music", 0);
            }
            pool.add(t);
        }
        for (int mode = SOCIAL; mode <= SURPRISE; mode++) {
            List<Track> all = select(pool, NONE, NONE, NONE, 100, NOW, 33, mode, 0);
            check(all.equals(select(pool, NONE, NONE, NONE, 100, NOW, 33, mode, 0)), "Stable seed");
            check(!all.equals(select(pool, NONE, NONE, NONE, 100, NOW, 54, mode, 0)), "Fresh shuffle");
            List<Track> queued = new ArrayList<>();
            int[] counts = new int[5];
            Set<String> unique = new HashSet<>();
            for (int size : new int[]{1, 4, 2, 10, 3, 12, 5, 8, 1, 11, 4, 15, 5, 10, 9}) {
                int offset = queued.size();
                List<Track> batch = select(pool, queued, NONE, NONE, size, NOW, 90 + offset, mode, offset);
                check(batch.size() == size, "Refill size");
                for (Track t : batch) {
                    check(unique.add(SmartMix.key(t)), "Repeated song across refills");
                    int group = pool.indexOf(t) % 5;
                    check(group == pool.indexOf(all.get(queued.size())) % 5, "Rotation continues across refills");
                    counts[group]++;
                    queued.add(t);
                }
            }
            check(Arrays.equals(counts, targets[mode]), "Bad proportions for mode " + mode + Arrays.toString(counts));
        }
    }

    private static void spacing() {
        List<Track> tail = new ArrayList<>(), pool = new ArrayList<>();
        for (int i = 0; i < 10; i++) tail.add(song("q" + i, "Artíst " + i, "Queue", 0));
        for (int i = 0; i < 320; i++)
            pool.add(song("p" + i, "ARTIST " + (i % 16) + " feat. Guest", "Library", 91));
        List<Track> batch = select(pool, NONE, tail, NONE, 80, NOW, 42, SOCIAL, 0);
        check(batch.size() == 80, "Artist cooldown still fills queue");
        for (Track t : batch) {
            for (int j = tail.size() - 10; j < tail.size(); j++)
                check(!SmartMix.artistKey(t).equals(SmartMix.artistKey(tail.get(j))), "Artist gap across tail");
            tail.add(t);
        }
        Track a = song("a", "One", "Library", 14), b = song("b", "One", "Library", 75);
        Track c = song("c", "One", "Library", 13);
        List<Track> few = select(Arrays.asList(a, b, c), NONE, NONE, NONE, 100, NOW, 2, PARTY, 0);
        check(few.size() == 2 && few.containsAll(Arrays.asList(b, a)),
                "Relax spacing without breaking recency");
        check(select(NONE, NONE, NONE, pool, 10, NOW, 1, PARTY, 0).isEmpty(), "No history-only refills");
        check(select(pool, NONE, NONE, NONE, 0, NOW, 1, PARTY, 0).isEmpty(), "Zero limit");
    }

    private static void genreHints() {
        List<Track> pool = new ArrayList<>();
        for (int i = 0; i < 1000; i++)
            pool.add(new Track("library://track/" + i, "Song " + i, "Artist " + i, "Library",
                    NOW - 75 * DAY, i % 2 == 0 ? "Ambient, Smooth Jazz" : "EDM, Dance"));
        for (int mode : new int[]{CHILL, PARTY}) {
            int matches = 0;
            for (Track t : select(pool, NONE, NONE, NONE, 100, NOW, 377, mode, 0))
                if (t.genres.contains(mode == PARTY ? "EDM" : "Ambient")) matches++;
            check(matches > 60 && matches < 100, "Genre is a soft preference, mode " + mode);
        }
    }

    public static void main(String[] args) {
        history();
        largeHistory();
        rotations();
        spacing();
        genreHints();
        System.out.println("PASS AutoPilot selector: cross-source history, four rotations over 60 refills, artist spacing, genre hints");
    }
}

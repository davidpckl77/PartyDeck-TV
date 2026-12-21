package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Synthetic pages on the calling thread. No Android, server, credentials or queue writes. */
public final class DeepSearchTest {
    private static final long NOW = 1_800_000_000L, DAY = 86400L;
    private static final List<Track> NONE = Collections.emptyList();

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private static Track song(int id, boolean youtube, int days) {
        return new Track((youtube ? "ytmusic" : "library") + "://track/" + id,
                "Song " + id + (youtube ? " (Remastered)" : ""),
                (youtube ? "BAND " : "Bánd ") + id % 97 + (youtube ? " feat. Guest" : ""),
                youtube ? "Liked Music" : "Library", days == 0 ? 0 : NOW - days * DAY);
    }

    private static List<Track> picks(DeepSearch search, List<Track> pool, List<Track> blocked,
                                     List<Track> history, int count) throws Exception {
        return search.select(pool, blocked, NONE, history, count, NOW, 77, PilotSelector.PARTY, 8);
    }

    private static void ages() throws Exception {
        Track library = song(1, false, 15), youtube = song(1, true, 0);
        Track saved = new Track("library://track/2", "Song 2", "Band 2", "PartyDeck Requests", 0);
        Track edge = song(3, false, 14), unknown = song(4, true, 0), oldest = song(5, false, 360);
        Track eligible = song(6, true, 14);
        Track almost = new Track("library://track/7", "Song 7", "Band 7", "Library", NOW - 14 * DAY + 1);
        Track alias = song(7, true, 0), observed = song(9, true, 0);
        List<Track> pool = Arrays.asList(library, youtube, saved, edge, unknown, oldest, eligible,
                almost, alias, song(8, false, 0), observed);
        // TV observations and server dates can both override missing or older dates.
        List<Track> history = Arrays.asList(song(2, true, 14), song(8, true, 13), song(9, false, 25));
        for (int mode = 0; mode <= 3; mode++) {
            List<Track> result = new DeepSearch().select(pool, NONE, NONE, history, 10, NOW, 47, mode, 0);
            check(result.size() == 7 && result.containsAll(Arrays.asList(edge, unknown, oldest,
                    youtube, saved, eligible, observed)), "14-day cutoff across all sources and aliases");
            check(new DeepSearch().select(pool, NONE, NONE, history, 10, NOW + 1, 47, mode, 0)
                    .contains(alias), "The newer library date unblocks its YouTube alias at 14 days");
        }
    }

    private static void sparse() throws Exception {
        List<Track> queue = new ArrayList<>(), pool = new ArrayList<>(), history = new ArrayList<>();
        for (int i = 0; i < 814; i++) {
            queue.add(song(i, false, 0));
            pool.add(song(i, true, 0));
        }
        for (int i = 0; i < 3000; i++) history.add(song(900 + i % 100, false, 8));
        for (int i = 900; i < 1000; i++) pool.add(song(i, true, 0));
        for (int i = 1000; i < 1010; i++) pool.add(song(i, false, 13));
        Track activeSkip = song(1010, false, 0);
        List<Track> blocked = new ArrayList<>(queue);
        blocked.add(activeSkip);
        pool.add(song(1010, true, 0));
        pool.add(song(1011, true, 0));
        List<Integer> pages = new ArrayList<>();
        DeepSearch search = new DeepSearch();
        search.continueAfter(150, true, offset -> {
            pages.add(offset);
            if (offset == 150) {
                pool.add(song(1011, false, 1)); // invalidate an earlier undated pick
                for (int i = 0; i < 149; i++) pool.add(song(i, true, 0));
                return 150;
            }
            for (int i = 1012; i < 1022; i++) pool.add(song(i, true, 14));
            return 10;
        });
        List<Track> result = search.select(pool, blocked, queue.subList(804, 814), history,
                10, NOW, 29, PilotSelector.SOCIAL, 18);
        check(pages.equals(Arrays.asList(150, 300)), "Duplicate-only pages advance, short pages stop");
        check(result.size() == 10 && result.containsAll(pool.subList(pool.size() - 10, pool.size())),
                "Find all ten eligible picks across 814 queue rows and 3,000 plays");
    }

    private static void bounds() throws Exception {
        List<Track> pool = new ArrayList<>(Arrays.asList(song(1, true, 14), song(2, false, 20)));
        DeepSearch search = new DeepSearch();
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < 3; i++) search.continueAfter(150, i > 0, offset -> {
            offsets.add(offset);
            return 150; // exhausted eligibility, even though the server returned full pages
        });
        check(picks(search, pool, NONE, NONE, 10).size() == 2, "Return a partial batch when exhausted");
        check(offsets.equals(Arrays.asList(150,150,150,300,300,300,450,450,450)), "Bound three sources");

        DeepSearch shortPage = new DeepSearch();
        shortPage.continueAfter(149, false, offset -> { throw new AssertionError("Already exhausted"); });
        shortPage.continueAfter(150, true, offset -> {
            check(offset == 150, "An unavailable source is retired immediately");
            return 0;
        });
        shortPage.continueAfter(150, true, offset -> {
            if (offset == 300) pool.add(song(3, true, 0));
            return offset == 150 ? 150 : 1;
        });
        check(picks(shortPage, pool, new ArrayList<>(pool), NONE, 1).get(0) == pool.get(2),
                "Single dynamic pick can come from a surviving source");
    }

    private static void diversity() throws Exception {
        List<Track> pool = new ArrayList<>();
        for (int i = 0; i < 50; i++) pool.add(song(i * 97, false, 14));
        DeepSearch search = new DeepSearch();
        search.continueAfter(150, true, offset -> {
            check(offset == 150, "Stop early when the rotation has enough variety");
            for (int i = 1; i <= 150; i++) pool.add(song(i, true, 0));
            return 150;
        });
        Set<String> artists = new HashSet<>();
        for (Track t : picks(search, pool, NONE, NONE, 10)) artists.add(SmartMix.artistKey(t));
        check(artists.size() == 10, "A large one-artist catalog still needs expansion");
        DeepSearch varied = new DeepSearch();
        varied.continueAfter(150, true, offset -> { throw new AssertionError("Unnecessary extra read"); });
        check(picks(varied, pool, NONE, NONE, 1).size() == 1, "No extra pages for a diverse catalog");

        Track fresh = song(10, false, 80), same = song(107, false, 15), other = song(11, true, 14);
        List<Track> spaced = picks(new DeepSearch(), Arrays.asList(fresh, same, other), NONE, NONE, 3);
        check(spaced.size() == 3 && spaced.get(1) == other, "Keep artist spacing for two-week-old picks");
    }

    private static void youtubeGap() throws Exception {
        List<Track> pool = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            pool.add(song(i, false, 180));
            pool.add(song(i + 150, true, 12));
        }
        DeepSearch search = new DeepSearch();
        search.continueAfter(150, false, offset -> { throw new AssertionError("Healthy library"); });
        search.continueAfter(150, true, offset -> {
            check(offset == 150, "A fresh page restored the YouTube share");
            for (int i = 300; i < 450; i++) pool.add(song(i, true, 0));
            return 150;
        });
        int count = 0;
        for (Track t : picks(search, pool, NONE, NONE, 20)) if (t.uri.startsWith("ytmusic:")) count++;
        check(count == 4, "Party mode recovers its four YouTube slots despite a full library");
    }

    private static void cancel() throws Exception {
        DeepSearch search = new DeepSearch();
        search.continueAfter(150, false, offset -> {
            Thread.currentThread().interrupt();
            return 0;
        });
        search.continueAfter(150, true, offset -> { throw new AssertionError("Read after cancellation"); });
        try {
            picks(search, Collections.singletonList(song(1, false, 40)), NONE, NONE, 1);
            throw new AssertionError("Cancelled plan returned a song");
        } catch (InterruptedException expected) {
            check(Thread.interrupted(), "Preserve cancellation flag");
        }
    }

    // Exercise a constrained catalog that must use extra pages, alongside a
    // larger one that can sustain the same party schedule on its own.
    private static int tenWeeks(int size, boolean morePages) throws Exception {
        List<Track> base = new ArrayList<>(), history = new ArrayList<>();
        Map<String, Long> heard = new HashMap<>();
        Random guests = new Random(741);
        for (int id = 0; id < size; id++) {
            base.add(song(id, id % 4 == 1, id % 3 == 0 ? 0 : 200));
            if (id % 4 == 0) base.add(song(id, true, 0));
        }
        int repeats = 0;
        for (int week = 0; week < 10; week++) {
            long now = NOW + week * 7 * DAY;
            List<Track> queue = new ArrayList<>();
            for (int batch = 0; batch < 8; batch++) {
                Track guest = song(guests.nextInt(size), true, 0);
                queue.add(guest);
                heard.put(SmartMix.key(guest), now);
                history.add(new Track(guest.uri, guest.title, guest.artist, "Guest", now));
                List<Track> pool = new ArrayList<>(base);
                DeepSearch search = new DeepSearch();
                if (morePages) search.continueAfter(150, true, offset -> {
                    int page = offset / 150 - 1;
                    for (int i = 0; i < 150; i++) {
                        int id = i < 45 ? page * 45 + i : size + page * 105 + i - 45;
                        pool.add(song(id, true, 0));
                    }
                    return 150;
                });
                long seed = 1234 + 8 * week + batch;
                List<Track> picks = search.select(pool, queue, queue, history, 10, now, seed, week % 4, batch * 10);
                check(picks.size() == 10, "Underfilled simulated party");
                for (Track t : picks) {
                    Long previous = heard.put(SmartMix.key(t), now);
                    check(previous == null || now - previous >= 14 * DAY, "Repeated within 14 days");
                    if (previous != null && now - previous == 14 * DAY) repeats++;
                    history.add(new Track(t.uri, t.title, t.artist, t.source, now));
                    queue.add(t);
                }
            }
        }
        return repeats;
    }

    public static void main(String[] args) throws Exception {
        ages();
        sparse();
        bounds();
        diversity();
        youtubeGap();
        cancel();
        int baseline = tenWeeks(500, false), expanded = tenWeeks(150, true);
        System.out.println("10 weekly parties, 800 picks, 80 guest plays. Returns at exactly 14 days: "
                + baseline + " with 500 songs, " + expanded + " with 150 songs and extra pages");
        check(baseline > 0 && expanded > 0, "Simulations must exercise the two-week boundary");
        System.out.println("PASS Deep Search: 4 modes, 814 queue rows, 3,000 plays, cross-service skips, "
                + "14-day boundary, 3 extra pages per source, partial sources and cancellation");
    }
}

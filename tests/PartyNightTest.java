package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Offline endurance test. Simulate the queue and clock, use the real selector and play observer. */
public final class PartyNightTest {
    private static final long DAY = 86400L, START = 1800000000L;
    private static final String REQUESTS = "PartyDeck Requests", GUEST = "Guest";
    private static final List<Track> NONE = Collections.emptyList();
    private final Random random = new Random(826194);
    private final List<Track> catalog = new ArrayList<>();
    private final Set<Integer> saved = new HashSet<>();
    private final Set<Integer> uniquePicks = new HashSet<>();
    private final Map<Integer, Long> heard = new HashMap<>();
    private ListenHistory history = new ListenHistory();
    private long now, seconds;
    private int queued, plays, skipped, guests, guestRepeats, requests, youtube, refills, lateArtistClashes;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    // Use numeric recording and artist IDs as an independent oracle. The two providers
    // have different URIs, title suffixes, accents and artist credits for the same song.
    private static Track song(int id, boolean yt, String source, int ageDays) {
        return new Track((yt ? "ytmusic://track/" : "library://track/") + id,
                "Cut " + id + (yt ? " (Remastered)" : ""),
                (yt ? "BAND " : "Bánd ") + (id % 97) + (yt ? " feat. Guest" : ""),
                source, ageDays == 0 ? 0 : START - ageDays * DAY,
                id % 2 == 0 ? "Acoustic" : "Dance");
    }

    private static int id(Track t) {
        return Integer.parseInt(t.uri.substring(t.uri.lastIndexOf('/') + 1));
    }

    private static boolean artistClash(List<Track> queue, int at, Track t) {
        for (int i = Math.max(0, at - 10); i < at; i++)
            if (id(queue.get(i)) % 97 == id(t) % 97) return true;
        return false;
    }

    private boolean recent(int id) {
        Long date = heard.get(id);
        return date != null && now - date < 14 * DAY;
    }

    private void refill(List<Track> queue, int mode, int offset) {
        List<Track> tail = queue.subList(Math.max(0, queue.size() - 10), queue.size());
        List<Track> fresh = PilotSelector.select(catalog, queue, tail, history.entries(),
                10, now, random.nextLong(), mode, offset);
        check(fresh.size() == 10, "Well-stocked catalog ran dry");
        Set<Integer> present = new HashSet<>();
        for (Track t : queue) present.add(id(t));
        for (Track t : fresh) {
            check(present.add(id(t)), "Queued two copies of a song");
            check(!recent(id(t)), "AutoPilot replayed a recent song across nights or providers");
            check(!artistClash(queue, queue.size(), t), "Artist repeated within ten intervening songs");
            check(t.lastPlayed == 0 || now - t.lastPlayed >= 14 * DAY, "Recent server play");
            if (REQUESTS.equals(t.source)) check(saved.contains(id(t)), "Unknown saved request");
            queue.add(t);
        }
        refills++;
    }

    private void play(Track t, boolean skip) {
        int duration = 160 + 4 * random.nextInt(31);
        int length = skip ? 12 : duration;
        boolean yt = t.uri.startsWith("ytmusic:");
        Track observed = new Track(t.uri, t.title, t.artist, yt ? "YouTube Music" : "Local", 0);
        String item = "item-" + (++queued);
        for (int p = 0; p < length; p += 4) {
            boolean credited = history.observe("room", "queue", item, observed, true, p, duration,
                    (now + p - START) * 1000L, now + p);
            check(credited == (p == 32), "Wrong play threshold or multiple credits for " + item);
        }
        if (skip) skipped++;
        else {
            if (GUEST.equals(t.source)) {
                guests++;
                if (recent(id(t))) guestRepeats++;
            } else {
                check(!recent(id(t)), "Background song repeated at playback");
                uniquePicks.add(id(t));
                if (REQUESTS.equals(t.source)) requests++;
            }
            if (yt) youtube++;
            Track entry = history.entries().get(plays++);
            check(entry.uri.equals(t.uri) && entry.source.equals(observed.source)
                    && entry.lastPlayed == now + 32, "Wrong source, URI or play date");
            heard.put(id(t), entry.lastPlayed);
        }
        now += length;
        seconds += length;
    }

    private void night(int week) {
        now = START + week * 7 * DAY;
        long finish = now + (week == 0 ? 8 : 6) * 3600L;
        ListenHistory reopened = new ListenHistory();
        reopened.restore(history.entries(), history.lastItemKey());
        history = reopened;
        List<Track> queue = new ArrayList<>();
        int offset = 0;
        for (int i = 0; now < finish; i++) {
            if (queue.size() - i <= 4) {
                refill(queue, week % 4, offset);
                offset += 10;
            }
            // Guests bypass AutoPilot. Insert after the buffered song, sometimes
            // requesting an earlier play on the other service. Save it for future nights.
            if (i % 6 == 2) {
                Track previous = queue.get(i - 2);
                int pick = i % 18 == 2 ? id(previous) : 2000 + queued;
                boolean yt = !previous.uri.startsWith("ytmusic:");
                queue.add(i + 2, song(pick, yt, GUEST, 0));
                if (saved.add(pick)) catalog.add(song(pick, yt, REQUESTS, 0));
            }
            Track t = queue.get(i);
            // A guest arriving after a batch was selected may change its artist spacing.
            if (!GUEST.equals(t.source) && artistClash(queue, i, t)) lateArtistClashes++;
            play(t, i % 23 == 10 && !GUEST.equals(t.source));
        }
        check(history.entries().size() == plays, "Only qualifying listens belong in history");
    }

    private void sparse() {
        // The last six plays are available only from the opposite service in this sample.
        List<Track> pool = new ArrayList<>();
        Set<Integer> ids = new HashSet<>();
        List<Track> events = history.entries();
        for (int i = events.size() - 1; ids.size() < 6; i--) {
            Track t = events.get(i);
            if (ids.add(id(t))) pool.add(song(id(t), !t.uri.startsWith("ytmusic:"), REQUESTS, 0));
        }
        for (int i = 0; i < 4; i++) {
            pool.add(song(5000 + i * 97, false, "Library", 130));
            pool.add(song(5000 + i * 97, true, "Liked Music", 0));
        }
        List<Track> fresh = PilotSelector.select(pool, NONE, NONE, events, 10, now, 37, PilotSelector.PARTY, 0);
        check(fresh.size() == 4, "Sparse catalog should relax artist spacing but respect recency");
        Set<Integer> unique = new HashSet<>();
        for (Track t : fresh) check(!recent(id(t)) && unique.add(id(t)), "Sparse repeat");
        check(PilotSelector.select(pool, fresh, fresh, events, 10, now, 42, PilotSelector.PARTY, 4)
                .isEmpty(), "Exhausted catalog should stop");
        List<Track> older = PilotSelector.select(pool, fresh, fresh, events, 10, now + 14 * DAY,
                42, PilotSelector.PARTY, 4);
        for (Track t : older) check(ids.remove(id(t)) && REQUESTS.equals(t.source), "Unexpected return");
        check(ids.isEmpty(), "A prior request should be eligible again after 14 days");
    }

    private void run() {
        for (int i = 0; i < 1000; i++) {
            int age = i % 19 == 0 ? 3 : i % 4 == 0 ? 250 : i % 4 == 1 ? 90 : 0;
            if (i % 4 != 2) catalog.add(song(i, false, i % 4 == 0 ? "Favorites" : "Library", age));
            if (i % 4 == 2 || i % 9 == 0) catalog.add(song(i, true, "My Supermix", 0));
            if (i % 11 == 0 && saved.add(i)) catalog.add(song(i, i % 2 == 0, REQUESTS, 0));
        }
        for (int week = 0; week < 8; week++) night(week);
        check(guestRepeats > 0 && requests > 0 && youtube > 0 && plays > youtube, "Missing source coverage");
        sparse();
        System.out.println("PASS 8 parties, " + seconds / 3600 + " simulated hours, " + refills
                + " refills, " + plays + " listens (" + (plays - youtube) + " local, " + youtube
                + " YouTube), " + skipped + " quick skips excluded");
        System.out.println(guests + " guest plays including " + guestRepeats + " recent repeats, "
                + requests + " prior requests selected by AutoPilot, 0 recent AutoPilot repeats, 0 artist"
                + " gaps broken at selection, " + lateArtistClashes + " after guest insertions");
        System.out.println(uniquePicks.size() + " distinct AutoPilot songs across " + (plays-guests)
                + " counted picks, " + (plays-guests-uniquePicks.size()) + " repeated outside the 14-day window");
        System.out.println("Sparse catalog: 4 fresh songs from one artist, then 0, then 6 requests after 14 days");
    }

    public static void main(String[] args) { new PartyNightTest().run(); }
}

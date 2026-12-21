package app.partydeck;

import app.partydeck.GuestProtection.Row;
import app.partydeck.GuestProtection.State;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Run the production protection logic against an in-memory Music Assistant queue. */
public final class GuestProtectionTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static String track(String name) { return "ytmusic--demo://track/" + name; }

    private static final class Queue implements GuestProtection.Port {
        final GuestProtection guard = new GuestProtection();
        final List<Row> rows = new ArrayList<>();
        String room = "demo", player = room;
        int index, buffered, sequence, batches, moves;
        boolean enabled = true, eligible = true, timeout, partial;
        boolean insertDuringRead, loseMove, boostDuringNext;
        Row replaceOnCheck;

        Queue(int count, int current) {
            index = current;
            for (int i = 0; i < count; i++) {
                rows.add(new Row("id-" + i, "library://track/" + i, "Song " + i, false, false));
            }
        }

        Row request(String title, boolean boost) {
            return new Row("guest-" + sequence++, track(title), title, true, boost);
        }

        void insert(Row row) {
            // Each new request lands at #501. The player continues the same song.
            rows.add(500, row);
            if (index >= 500) index++;
        }

        String poll() throws Exception { return guard.poll(this, state()); }

        @Override public boolean enabled() { return enabled; }

        @Override public State state() {
            return new State(player, room, rows.size(), index, index + buffered,
                    rows.get(index).id, eligible);
        }

        @Override public List<Row> read(int offset, int limit) {
            if (replaceOnCheck != null && offset > index && limit == 1) {
                rows.set(offset, replaceOnCheck);
                replaceOnCheck = null;
            }
            int end = Math.min(rows.size(), offset + limit);
            List<Row> result = new ArrayList<>(rows.subList(Math.min(offset, end), end));
            if (insertDuringRead && offset == index) {
                insertDuringRead = false;
                insert(request("Second", false));
            }
            return result;
        }

        @Override public void next(List<String> uris) throws IOException {
            check(enabled && eligible && !uris.isEmpty(), "Unexpected Play next");
            batches++;
            int at = index + buffered + 1;
            for (String uri : uris) {
                // Music Assistant makes new entries without the original guest tags.
                rows.add(at++, new Row("copy-" + sequence++, uri, "Copy", false, false));
                if (partial) return; // One media URI failed to resolve on the server.
            }
            if (timeout) throw new IOException("Reply lost after successful insert");
            if (boostDuringNext) {
                Row changed = rows.get(at);
                rows.set(at, new Row(changed.id, changed.uri, changed.title, true, true));
            }
        }

        @Override public void move(String id, int shift) throws IOException {
            check(id.startsWith("copy-") || (id.equals("ordinary") || id.startsWith("guest-")) && shift < 0
                    && Boolean.TRUE.equals(guard.badge(id)), "Moved an unverified queue item");
            int from = 0;
            while (from < rows.size() && !id.equals(rows.get(from).id)) from++;
            int first = index + buffered + 1;
            int to = shift == 0 ? first : from + shift;
            check(from >= first && from < rows.size() && to >= first && to < rows.size(),
                    "Move crossed the playback boundary");
            Row copy = rows.remove(from);
            rows.add(to, copy);
            moves++;
            if (loseMove) throw new IOException("Reply lost after successful promotion");
        }

        void upcoming(String... titles) {
            for (int i = 0; i < titles.length; i++) {
                String actual = rows.get(index + buffered + 1 + i).uri;
                check(actual.equals(track(titles[i])), "Expected " + titles[i] + ", got " + actual);
            }
        }

        void untouched(String scenario) {
            check(batches == 0 && moves == 0, "Unexpected write: " + scenario);
        }
    }

    private static void longQueue() throws Exception {
        Queue q = new Queue(812, 500);
        q.rows.set(499, q.request("PlayedBoost", true));
        q.rows.set(500, q.request("Historical", false));
        q.poll();
        q.untouched("initial history");
        q.insert(q.request("First", false));
        Row playing = q.rows.get(++q.index); // Track changed between observations.
        q.insert(q.request("Second", false));
        check(q.rows.size() == 814 && q.index == 503, "Expected 814 items with #504 playing");
        check(q.rows.get(500).title.equals("Second") && q.rows.get(501).title.equals("First"),
                "Expected both requests in reverse order behind playback");
        List<Row> originals = new ArrayList<>(q.rows);
        check(!q.poll().isEmpty(), "No recovery notice");
        check(q.poll().isEmpty(), "Repeated recovery notice");
        check(q.batches == 1 && q.rows.size() == 816, "Expected one batch of two copies");
        check(q.rows.get(q.index) == playing, "Playing item changed");
        q.upcoming("First", "Second");
        List<Row> preserved = new ArrayList<>(q.rows);
        preserved.removeIf(row -> row.id.startsWith("copy-"));
        check(originals.equals(preserved), "History or playlist changed");
        new GuestProtection().poll(q, q.state());
        check(q.batches == 1, "Restart replayed a historical request");
    }

    private static void priorityAndBuffer() throws Exception {
        Queue q = new Queue(1000, 500); // The #501 anchor is the song playing.
        q.buffered = 1;
        Row buffered = q.rows.get(501);
        q.rows.set(502, q.request("OldBoost", true));
        q.rows.set(503, q.request("OldRequest", false));
        q.poll();
        q.insert(q.request("A", false));
        q.insert(q.request("B", true));
        q.insert(q.request("C", false));
        q.insert(q.request("D", true));
        q.poll();
        q.upcoming("OldBoost", "B", "D", "OldRequest", "A", "C");
        q.insert(q.request("E", false));
        q.insert(q.request("F", true));
        q.poll();
        q.upcoming("OldBoost", "B", "D", "F", "OldRequest", "A", "C", "E");
        check(q.rows.get(q.index + 1) == buffered, "Replaced buffered audio");
        check(q.rows.size() == 1012 && q.batches == 2, "Unexpected copy count");
    }

    private static void onceOnly() throws Exception {
        Queue q = new Queue(814, 606);
        q.poll();
        q.insert(q.request("Same", false));
        q.insert(q.request("Same", false));
        q.poll();
        q.upcoming("Same");
        q.insert(q.request("Same", false));
        q.poll();
        check(q.batches == 1 && q.rows.size() == 818, "Repeated an upcoming request");

        q = new Queue(814, 503);
        q.poll();
        q.insert(q.request("Timeout", false));
        q.timeout = true;
        try { q.poll(); } catch (IOException expected) { /* The insert already happened. */ }
        q.timeout = false;
        q.poll();
        q.poll();
        check(q.batches == 1 && q.rows.size() == 816, "Retried an uncertain write");

        q = new Queue(814, 503);
        q.rows.set(504, q.request("AlreadyWaiting", false));
        q.poll();
        q.insert(q.request("Available", false));
        q.insert(q.request("Unavailable", false));
        q.partial = true;
        check(q.poll().equals(GuestProtection.CHECK), "Claimed success on a partial write");
        q.partial = false;
        q.poll();
        check(q.batches == 1 && q.moves == 0, "Modified an unverified batch");
    }

    private static void existingSong() throws Exception {
        Queue q = new Queue(814, 503);
        q.buffered = 1;
        Row upcoming = new Row("ordinary", track("Waiting"), "Waiting", false, false);
        q.rows.set(505, upcoming);
        q.poll();
        q.insert(q.request("Waiting", false));
        q.poll();
        q.untouched("already next in the playlist");
        q.guard.snapshotBadges().clear();
        check(Boolean.FALSE.equals(q.guard.badge(upcoming.id)), "An existing upcoming song gained a request");
        q.insert(q.request("Later", false));
        q.poll();
        q.upcoming("Waiting", "Later");
        check(!q.guard.uncertainCopies(), "All copies confirmed");

        q = new Queue(814, 503);
        q.rows.set(504, upcoming);
        Map<String, Boolean> stored = new LinkedHashMap<>();
        q.guard.badges = new GuestProtection.Badges() {
            @Override public void restore(String player, String queue, Map<String, Boolean> copies) {
                copies.putAll(stored);
            }
            @Override public void save(String player, String queue, Map<String, Boolean> copies) {
                stored.clear();
                stored.putAll(copies);
            }
        };
        q.poll();
        q.insert(q.request("Waiting", false));
        q.insert(q.request("Waiting", true));
        q.poll();
        q.untouched("already next and boosted");
        check(Boolean.TRUE.equals(q.guard.badge(upcoming.id)), "Boost wins over a matching request");
        GuestProtection reopened = new GuestProtection();
        reopened.badges = q.guard.badges;
        reopened.poll(q, q.state());
        check(Boolean.TRUE.equals(reopened.snapshotBadges().get(upcoming.id)),
                "Confirmed request survives a saved session restart");
        q.untouched("no recovery replay upon restart");

        q = new Queue(814, 503);
        q.rows.set(504, upcoming);
        q.poll();
        q.insert(q.request("Before", false));
        q.insert(q.request("Waiting", false));
        q.insert(q.request("Urgent", true));
        q.insert(q.request("After", false));
        q.poll();
        q.upcoming("Urgent", "Before", "Waiting", "After");
        check(q.rows.get(q.index + 3) == upcoming, "Keep the original matching row in a burst");

        q = new Queue(814, 503);
        q.rows.set(504, upcoming);
        q.poll();
        q.insert(q.request("First", true));
        q.insert(q.request("Waiting", true));
        q.insert(q.request("After", false));
        q.insert(q.request("Later", true));
        q.poll();
        q.upcoming("First", "Waiting", "Later", "After");

        q = new Queue(814, 503);
        q.rows.set(504, upcoming);
        q.poll();
        q.insert(q.request("Normal", false));
        q.poll();
        q.insert(q.request("Waiting", true));
        q.poll();
        q.upcoming("Waiting", "Normal");
        check(q.rows.get(q.index + 1) == upcoming && q.batches == 1 && q.moves == 1,
                "A later boost promotes the verified original without adding a duplicate");

        q = new Queue(814, 503);
        q.rows.set(504, q.request("OldBoost", true));
        q.rows.set(505, q.request("OldRequest", false));
        q.rows.set(506, upcoming);
        q.poll();
        q.insert(q.request("Earlier", true));
        q.insert(q.request("Waiting", true));
        q.insert(q.request("Later", true));
        q.insert(q.request("NewRequest", false));
        q.poll();
        q.upcoming("OldBoost", "Earlier", "Waiting", "Later", "OldRequest", "NewRequest");
        check(q.rows.get(q.index + 3) == upcoming && q.batches == 1 && q.rows.size() == 821,
                "A matched boost keeps its original ID and order within a mixed burst");

        q = new Queue(814, 503);
        q.rows.set(504, upcoming);
        q.poll();
        q.insert(q.request("Waiting", true));
        q.replaceOnCheck = new Row("replacement", track("Unrelated"), "Unrelated", false, false);
        q.poll();
        q.untouched("replaced during validation");
        check(q.guard.badge("ordinary") == null && q.guard.badge("replacement") == null,
                "No badge on a stale item or its replacement");
        q.poll();
        q.upcoming("Waiting");
        check(q.batches == 1, "Recheck the arrival against the new queue");

        q = new Queue(814, 503);
        q.buffered = 1;
        q.rows.set(504, new Row("locked", track("Waiting"), "Waiting", false, false));
        q.rows.set(505, upcoming);
        q.poll();
        q.insert(q.request("Waiting", false));
        q.poll();
        q.untouched("already buffered");
        check(q.guard.badge("ordinary") == null, "Do not claim a second upcoming copy");
    }

    private static void uncertainCopies() throws Exception {
        Queue q = new Queue(814, 503);
        q.poll();
        q.insert(q.request("Timeout", true));
        q.timeout = true;
        try { q.poll(); } catch (IOException expected) { }
        q.timeout = false;
        check(q.guard.uncertainCopies(), "Suspend fresh picks over unverified copies");
        q.guard.pause();
        q.poll();
        check(q.guard.uncertainCopies(), "A pause is not confirmation");
        q.insert(q.request("Verified", false));
        q.poll();
        q.upcoming("Verified", "Timeout");
        check(q.guard.uncertainCopies(), "Newer successful writes cannot verify the first batch");
        q.index += 2;
        q.poll();
        check(q.guard.uncertainCopies(), "Previous unverified item is playing");
        q.index++;
        q.poll();
        check(!q.guard.uncertainCopies() && q.batches == 2, "Reached original next song without a retry");

        q = new Queue(814, 503);
        q.poll();
        q.insert(q.request("One", true));
        q.insert(q.request("Two", false));
        q.partial = true;
        check(GuestProtection.CHECK.equals(q.poll()) && q.guard.uncertainCopies(),
                "A partial batch leaves priority uncertain");
        q.room = "different";
        q.poll();
        check(!q.guard.uncertainCopies(), "Uncertainty does not follow a new queue");
    }

    private static void durableRecovery() throws Exception {
        class Store implements GuestProtection.Badges {
            final Map<String,String> markers = new LinkedHashMap<>();
            boolean writable;
            @Override public void restore(String p, String q, Map<String,Boolean> copies) { }
            @Override public void save(String p, String q, Map<String,Boolean> copies) { }
            @Override public String pending(String p, String q) { return markers.get(q); }
            @Override public boolean rememberPending(String p, String q, String until) {
                if (!writable) return false;
                if (until == null) markers.remove(q);
                else markers.put(q, until);
                return true;
            }
        }
        Store store = new Store();
        Queue q = new Queue(814, 503);
        q.guard.badges = store;
        q.poll();
        q.insert(q.request("CannotSave", true));
        check(GuestProtection.CHECK.equals(q.poll()), "Warn on marker persistence failure");
        q.untouched("durable marker failed");
        store.writable = true;
        q.insert(q.request("Unconfirmed", true));
        q.timeout = true;
        try { q.poll(); } catch (IOException expected) { }
        String successor = store.pending(q.player, q.room);
        check(q.rows.get(q.index + 2).id.equals(successor), "Original next ID saved before NEXT");
        q.timeout = false;
        GuestProtection restarted = new GuestProtection();
        restarted.badges = store;
        restarted.poll(q, q.state());
        check(restarted.uncertainCopies(), "Guard restored on restart");
        q.room = "other";
        restarted.poll(q, q.state());
        check(!restarted.uncertainCopies(), "No stale guard in another room");
        q.room = "demo";
        restarted.poll(q, q.state());
        check(restarted.uncertainCopies(), "Returning restores the correct pending marker");
        q.insert(q.request("Newer", false));
        restarted.poll(q, q.state());
        check(successor.equals(store.pending(q.player,q.room)), "Later success preserves older marker");
        q.index += 3;
        restarted.poll(q, q.state());
        check(!restarted.uncertainCopies() && store.markers.isEmpty() && q.batches == 2,
                "Only clear after playback reaches the original successor");
    }

    private static void laterBoost() throws Exception {
        Queue q = new Queue(814, 503);
        q.poll();
        q.insert(q.request("A", false));
        q.insert(q.request("B", false));
        q.poll();
        Row b = q.rows.get(q.index + 2);
        q.insert(q.request("B", true));
        q.poll();
        q.upcoming("B", "A");
        check(q.rows.get(q.index + 1) == b && Boolean.TRUE.equals(q.guard.badge(b.id)),
                "Boost a recovered request in place");
        q.insert(q.request("B", true));
        q.poll();
        check(q.batches == 1 && q.moves == 1, "A repeated boost must not add or move the track again");
    }

    private static void randomizedBursts() throws Exception {
        Random random = new Random(18265);
        for (int run = 0; run < 64; run++) {
            Queue q = new Queue(814, 503);
            q.buffered = 1;
            q.rows.set(503, new Row("current", track("S0"), "S0", false, false));
            q.rows.set(504, new Row("buffer", track("S1"), "S1", false, false));
            q.rows.set(505, q.request("S2", true));
            q.rows.set(506, q.request("S3", false));
            q.rows.set(507, q.request("S4", false));
            q.rows.set(508, new Row("ordinary", track("S5"), "S5", false, false));
            List<Row> tail = new ArrayList<>(q.rows.subList(509, q.rows.size()));
            Map<String, Row> identities = new LinkedHashMap<>();
            for (Row r : q.rows.subList(503, 509)) identities.put(r.title, r);
            Set<String> boosts = new LinkedHashSet<>(), requests = new LinkedHashSet<>();
            boosts.add("S2");
            requests.add("S3");
            requests.add("S4");
            q.poll();
            for (int burst = 1; burst <= 10; burst++) {
                // Reference model independent of the app's move calculations.
                for (int i = 0; i < 12; i++) {
                    int n = random.nextInt(32);
                    String song = "S" + n;
                    boolean boost = random.nextInt(4) == 0;
                    q.insert(q.request(song, boost));
                    if (n < 2) continue;
                    if (boost) {
                        requests.remove(song);
                        boosts.add(song);
                    } else if (!boosts.contains(song)) requests.add(song);
                }
                check(!GuestProtection.CHECK.equals(q.poll()), "Unexpected failure in a stable burst");
                check(q.rows.get(q.index) == identities.get("S0") && q.rows.get(q.index + 1) == identities.get("S1"),
                        "Current and buffered entries must remain unchanged");
                int at = q.index + 2;
                List<String> order = new ArrayList<>(boosts);
                order.addAll(requests);
                if (!order.contains("S5")) order.add("S5");
                for (String song : order) {
                    Row row = q.rows.get(at++);
                    check(track(song).equals(row.uri), "Incorrect order at run " + run + ", burst " + burst);
                    if (!identities.containsKey(song)) identities.put(song, row);
                    check(identities.get(song) == row, "Original occurrence replaced");
                    Boolean badge = q.guard.badge(row.id);
                    check((row.boosted || Boolean.TRUE.equals(badge)) == boosts.contains(song), "Incorrect boost");
                    check((row.guest || badge != null) == (requests.contains(song) || boosts.contains(song)),
                            "Incorrect request badge");
                }
                check(tail.equals(q.rows.subList(at, q.rows.size())), "Duplicate copy or changed background");
            }
        }
    }

    private static void failedPromotion() throws Exception {
        Queue q = new Queue(814, 503);
        q.rows.set(504, q.request("A", false));
        q.rows.set(505, q.request("B", false));
        q.poll();
        q.insert(q.request("B", true));
        q.loseMove = true;
        try { q.poll(); } catch (IOException expected) { }
        q.loseMove = false;
        q.poll();
        q.upcoming("B", "A");
        check(q.moves == 1 && q.batches == 0, "Retried a promotion after a lost reply");

        q = new Queue(814, 503);
        q.rows.set(504, q.request("A", false));
        q.poll();
        q.insert(q.request("B", false));
        q.boostDuringNext = true;
        check(GuestProtection.CHECK.equals(q.poll()) && q.guard.uncertainCopies(),
                "An in-place boost invalidates the stale order even when every ID still matches");
        q.poll();
        check(q.moves == 0 && q.batches == 1, "Reordered a changing queue or resent a batch");
    }

    private static void concurrentRequest() throws Exception {
        Queue q = new Queue(814, 503);
        q.poll();
        q.rows.set(500, new Row("new-anchor", track("Past"), "Past", true, true));
        q.rows.set(503, new Row("new-current", track("Now"), "Now", false, false));
        q.poll();
        q.untouched("replacement at the same queue length and index");
        q.insert(q.request("NewArrival", true));
        q.poll();
        q.upcoming("NewArrival");
        check(q.batches == 1 && q.rows.size() == 816, "Only recover arrivals after replacement");

        q = new Queue(814, 503);
        q.poll();
        q.insert(q.request("First", false));
        q.insertDuringRead = true;
        q.poll();
        q.untouched("preflight changed while reading");
        q.poll();
        q.upcoming("First", "Second");
        check(q.batches == 1, "Should coalesce concurrent requests");
        q.guard.pause();
        q.insert(q.request("WhileAway", false));
        q.poll();
        check(q.batches == 1, "Replayed history on resume");
        q.insert(q.request("Third", false));
        q.poll();
        q.upcoming("First", "Second", "Third");
        check(q.batches == 2, "Resume lost the existing request order");
    }

    private static void continuingPlaylist() throws Exception {
        Queue q = new Queue(1200, 700);
        q.poll();
        for (int round = 0; round < 100; round++) {
            String first = "A" + round, second = "B" + round, boost = "Boost" + round;
            Row playing = q.rows.get(q.index);
            Row originalNext = q.rows.get(q.index + 1);
            q.insert(q.request(first, false));
            q.poll();
            q.insert(q.request(second, false));
            q.insert(q.request(boost, true));
            q.poll();
            check(q.rows.get(q.index) == playing, "Playback was displaced");
            for (String song : new String[]{boost, first, second}) {
                q.index++;
                q.poll();
                check(q.rows.get(q.index).uri.equals(track(song)), "Incorrect play order");
            }
            q.index++;
            check(q.rows.get(q.index) == originalNext, "Skipped the next playlist entry");
            q.poll();
        }
        check(q.batches == 200 && q.rows.size() == 1800, "Unexpected duplicate recovery");
    }

    private static void noWriteCases() throws Exception {
        Queue small = new Queue(40, 12);
        small.poll();
        small.rows.add(13, small.request("Valid", false));
        small.poll();
        small.untouched("short queue");

        Queue early = new Queue(814, 499);
        early.poll();
        early.insert(early.request("CorrectlyPlaced", false));
        early.poll();
        early.untouched("request is already next");

        for (String test : new String[]{"disabled", "ended", "player", "queue", "replaced",
                "not growing", "mixed", "invalid URI", "external URL", "stale player", "stale position", "last track"}) {
            Queue q = new Queue(814, 730);
            q.poll();
            q.insert(q.request("New", false));
            State seen = q.state();
            switch (test) {
                case "disabled": q.enabled = false; break;
                case "ended": q.eligible = false; break;
                case "player": q.player = "different"; break;
                case "queue": q.room = "different"; break;
                case "replaced": q.rows.set(501, q.rows.get(30)); break;
                case "not growing": q.rows.remove(q.rows.size() - 1); break;
                case "mixed": q.rows.add(501, new Row("plain", track("Plain"), "Plain", false, false));
                              q.index++; break;
                case "invalid URI": q.rows.set(500, new Row("bad", "library://playlist/3", "List", true, false)); break;
                case "external URL": q.rows.set(500, new Row("url", "https://track/1", "URL", true, false)); break;
                case "stale player": q.player = "changed during poll"; break;
                case "stale position": q.index++; break;
                case "last track": q.index = q.rows.size() - 1; break;
            }
            if (test.startsWith("stale")) q.guard.poll(q, seen);
            else q.poll();
            q.untouched(test);
        }
    }

    public static void main(String[] args) throws Exception {
        longQueue();
        priorityAndBuffer();
        onceOnly();
        existingSong();
        uncertainCopies();
        durableRecovery();
        laterBoost();
        randomizedBursts();
        failedPromotion();
        concurrentRequest();
        continuingPlaylist();
        noWriteCases();
        System.out.println("PASS guest protection: 814 and 1000 items, boosts, buffering, "
                + "matched existing songs, saved badges, uncertain copies, "
                + "7,680 randomized arrivals in 640 bursts, 300 requests across 100 playlist transitions");
    }
}

package app.partydeck;

import app.partydeck.FreshQueue.Row;
import app.partydeck.SmartMix.Track;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static app.partydeck.FreshQueue.*;

/** Exercise every queue occurrence, including the rows past the default 500-item page. */
public final class FreshQueueTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Track song(int i) {
        return new Track("library://track/" + i, "Song " + i, "Artist " + i, "Local", 0);
    }

    private static List<Row> rows(String prefix, int count) {
        List<Row> result = new ArrayList<>();
        for (int i = 0; i < count; i++) result.add(new Row(prefix + i, song(i), MUSIC));
        return result;
    }

    private static PilotGate gate(List<Row> rows, int at, int locked) {
        return new PilotGate("room", "queue", rows.get(at).id, at, rows.size(),
                true, false, false, locked);
    }

    private static List<Track> tracks(List<Row> rows) {
        List<Track> result = new ArrayList<>();
        for (Row r : rows) result.add(r.track);
        return result;
    }

    private static Set<String> ids(List<Row> rows) {
        Set<String> ids = new HashSet<>();
        for (Row r : rows) check(ids.add(r.id), "Duplicate occurrence " + r.id);
        return ids;
    }

    private static void tag(List<Row> rows, int index, int tier) {
        // A boosted or recovered copy may share a URI with a regular request
        // and several background rows. The caller supplies its effective tier.
        rows.set(index, new Row(rows.get(index).id, song(7), tier));
    }

    private static List<Row> arrange(FreshQueue plan, List<Row> picks, List<Row> expected) throws Exception {
        List<Row> remote = new ArrayList<>(plan.rows);
        remote.addAll(picks);
        Set<String> originalIds = ids(remote);
        int at = plan.gate.index, locked = plan.gate.locked;
        FreshQueue after = new FreshQueue(gate(remote, at, locked), remote, plan.standby);
        check(plan.appended(after, tracks(picks)), "Verify entire appended batch");
        check(plan.arrange(picks, null).equals(expected), "Preview the exact order before any writes");
        Set<String> moved = new HashSet<>();
        List<Row> result = plan.arrange(picks, (target, from, anchor, to) -> {
            check(from > to && to > locked, "Only promote unlocked rows");
            check(remote.get(from).id.equals(target.id) && remote.get(to).id.equals(anchor.id),
                    "Both endpoints must match the live order after earlier moves");
            check(!plan.standby.contains(target.id) && moved.add(target.id), "No standby moves or retries");
            remote.add(to, remote.remove(from));
        });
        check(remote.equals(expected) && result.equals(remote), "Exact occurrence order, tags and metadata");
        check(ids(result).equals(originalIds), "No lost, copied or replaced queue entries");
        check(result.subList(0, locked + 1).equals(plan.rows.subList(0, locked + 1)), "Locked prefix");
        return result;
    }

    private static void scattered(int size, int at, int locked) throws Exception {
        List<Row> input = rows("old", size);
        tag(input, 0, BOOST);
        tag(input, at, REQUEST);
        tag(input, locked, BOOST);
        tag(input, locked + 2, REQUEST);
        tag(input, locked + 40, BOOST);
        input.set(size - 150, new Row("recovered-copy", song(7), BOOST));
        tag(input, size - 1, REQUEST);
        FreshQueue q = new FreshQueue(gate(input, at, locked), input, null);
        List<Row> guests = Arrays.asList(input.get(locked + 40), input.get(size - 150),
                input.get(locked + 2), input.get(size - 1));
        check(q.boosts == 2 && q.requests == 2 && q.front.equals(guests), "Stable order within both tiers");
        List<Row> standby = new ArrayList<>(input.subList(locked + 1, size));
        standby.removeAll(guests);
        check(q.standby.equals(ids(standby)), "Only upcoming ordinary items wait");
        List<Row> picks = rows("new", 10);
        List<Row> expected = new ArrayList<>(input.subList(0, locked + 1));
        expected.addAll(guests);
        expected.addAll(picks);
        expected.addAll(standby);
        arrange(q, picks, expected);
    }

    private static void refills() throws Exception {
        Random random = new Random(20261220);
        for (int run = 0; run < 50; run++) {
            int size = 501 + random.nextInt(2350);
            int at = random.nextInt(size - 90), locked = at + random.nextInt(3);
            List<Row> input = rows("base", size);
            for (int i = 0; i < 24; i++)
                tag(input, locked + 1 + random.nextInt(size - locked - 1), random.nextBoolean() ? BOOST : REQUEST);
            FreshQueue plan = new FreshQueue(gate(input, at, locked), input, null);
            List<Row> priority = new ArrayList<>(), standby = new ArrayList<>();
            for (Row row : input.subList(locked + 1, size)) {
                if (row.tier == MUSIC) standby.add(row);
                else priority.add(row);
            }
            priority.sort((a, b) -> Integer.compare(a.tier, b.tier));
            check(plan.standby.equals(ids(standby)), "Initial standby IDs");
            Set<String> original = new HashSet<>(plan.standby);
            for (int batch = 0; batch < 5; batch++) {
                List<Row> picks = rows("batch" + batch + "-", 10);
                List<Row> expected = new ArrayList<>(input.subList(0, locked + 1));
                expected.addAll(priority);
                expected.addAll(picks);
                int boundary = expected.size();
                expected.addAll(standby);
                input = arrange(plan, picks, expected);
                if (batch == 4) break;
                // Simulate another device's manual play-next plus a late boost.
                // A song it appended after standby must keep its relative place.
                int left = random.nextInt(5);
                at = locked = boundary - left - 1;
                Row manual = new Row("manual" + batch, song(42), MUSIC);
                Row late = new Row("boost" + batch, song(42), BOOST);
                Row end = new Row("end" + batch, song(42), MUSIC);
                input.add(locked + 1, manual);
                input.add(input.size() - 1, late);
                input.add(end);
                standby.add(end);
                priority.clear();
                priority.add(late);
                priority.add(manual);
                priority.addAll(picks.subList(10 - left, 10));
                plan = new FreshQueue(gate(input, at, locked), input, original);
                check(plan.standby.equals(original), "Never classify new songs as old background");
                check(plan.front.equals(priority), "Keep manual and remaining picks after the late boost");
            }
        }
    }

    private static void standbyPromotions() throws Exception {
        List<Row> input = rows("base", 814);
        PilotGate g = gate(input, 503, 504);
        // One active pick before standby. The phone changes only the tags on
        // five existing standby entries, including the last row of the queue.
        Set<String> prior = ids(input.subList(506, input.size()));
        FreshQueue preview = new FreshQueue(g, input, prior);
        List<Row> guests = new ArrayList<>(), standby = new ArrayList<>(input.subList(506, input.size()));
        for (int i : new int[]{509, 599, 600, 750, 813}) {
            Row old = input.get(i);
            Row guest = new Row(old.id, old.track, i % 2 == 0 ? REQUEST : BOOST);
            input.set(i, guest);
            guests.add(guest);
            standby.remove(old);
        }
        FreshQueue updated = new FreshQueue(g, input, prior);
        check(!preview.matches(updated), "In-place standby boosts invalidate a previous refill plan");
        check(updated.boosts == 3 && updated.requests == 2, "Retagged rows outrank standby");
        check(updated.nearStandby(), "Five distant promotions cannot stall their own refill");
        check(new FreshQueue(gate(input, 501, 501), input, prior).nearStandby(),
                "Four active songs still allow a refill");
        check(!new FreshQueue(gate(input, 500, 500), input, prior).nearStandby(),
                "Five active songs delay the next refill");
        check(updated.standby.equals(ids(standby)), "Retire only the five promoted standby IDs");
        guests.sort((a, b) -> Integer.compare(a.tier, b.tier));
        List<Row> expected = new ArrayList<>(input.subList(0, 505));
        expected.addAll(guests);
        expected.add(input.get(505));
        List<Row> picks = rows("next", PilotGate.BATCH);
        expected.addAll(picks);
        expected.addAll(standby);
        arrange(updated, picks, expected);
        check(prior.equals(preview.standby), "A later plan must not mutate the saved standby IDs");
    }

    private static void rejected(PilotGate g, List<Row> input) {
        try {
            new FreshQueue(g, input, null);
            throw new AssertionError("Accepted an invalid queue");
        } catch (IllegalArgumentException expected) {
            check(!expected.getMessage().isEmpty(), "Explain why Start fresh stopped");
        }
    }

    private static void invalidSnapshots() {
        List<Row> input = rows("row", 814);
        PilotGate g = gate(input, 503, 504);
        FreshQueue q = new FreshQueue(g, input, null);
        rejected(g, input.subList(0, 813));
        rejected(gate(input, 503, 502), input);
        rejected(gate(input, 503, 814), input);
        rejected(new PilotGate("room", "queue", g.item, 503, 814, true, true), input);
        rejected(new PilotGate("room", "queue", g.item, 503, 814, true, false, true, 504, 1), input);
        rejected(new PilotGate("room", "queue", g.item, 503, 814, false, false, false, 504, 0, false), input);
        rejected(new PilotGate("room", "queue", "", 503, 814, true, false), input);
        rejected(new PilotGate("room", "queue", "wrong", 503, 814, true, false), input);
        List<Row> huge = rows("huge", 3001);
        rejected(gate(huge, 5, 6), huge);
        List<Row> changed = new ArrayList<>(input);
        changed.set(800, new Row("", song(800), MUSIC));
        rejected(g, changed);
        changed.set(800, input.get(1));
        rejected(g, changed);
        changed.set(800, new Row(input.get(800).id, input.get(800).track, BOOST));
        check(!q.matches(new FreshQueue(g, changed, null)), "A late boost invalidates confirmation");
        changed.set(800, new Row(input.get(800).id, song(801), MUSIC));
        check(!q.matches(new FreshQueue(g, changed, null)), "URI changed under a stable ID");
        check(q.matches(new FreshQueue(g, rows("row", 814), null)), "Same values from another read");
        check(!sameGate(g, gate(input, 503, 505)) && !sameGate(g, gate(input, 504, 504)),
                "Playback and buffer transitions");
        check(!sameGate(g, new PilotGate("other", "queue", g.item, 503, 814, true, false, false, 504)),
                "Player changed");
        check(!sameGate(g, new PilotGate("room", "queue", g.item, 503, 814, false, false, false, 504)),
                "Playback paused");
    }

    private static void wrongAppend() {
        List<Row> input = rows("old", 814), picks = rows("batch", 10);
        FreshQueue q = new FreshQueue(gate(input, 503, 504), input, null);
        List<Track> expected = tracks(picks);
        List<Row> all = new ArrayList<>(input);
        all.addAll(picks);
        PilotGate g = gate(all, 503, 504);
        check(!q.appended(q, expected), "Missing batch");
        for (int n = 1; n < picks.size(); n++) {
            List<Row> partial = all.subList(0, input.size() + n);
            FreshQueue after = new FreshQueue(gate(partial, 503, 504), partial, null);
            check(!q.appended(after, expected), "A partial append must not permit moves");
            check(q.appended(after, expected.subList(0, n)), "An intentionally smaller batch is valid");
        }
        Row old = all.get(813);
        all.set(813, new Row(old.id, old.track, BOOST));
        check(!q.appended(new FreshQueue(g, all, null), expected), "Boost during append blocks moves");
        all.set(813, old);
        check(!q.appended(new FreshQueue(gate(all, 503, 505), all, null), expected), "New buffer");
        Collections.swap(all, 600, 601);
        check(!q.appended(new FreshQueue(g, all, null), expected), "Changed prefix");
        Collections.swap(all, 600, 601);
        Row first = picks.get(0);
        all.set(814, new Row(first.id, first.track, REQUEST));
        check(!q.appended(new FreshQueue(g, all, null), expected), "Guest song mistaken for a new pick");
        all.set(814, new Row(first.id, null, MUSIC));
        check(!q.appended(new FreshQueue(g, all, null), expected), "Missing media");
        all.set(814, new Row(first.id, song(9999), MUSIC));
        check(!q.appended(new FreshQueue(g, all, null), expected), "Wrong recording");
        Track alias = new Track("ytmusic://track/y", "Song 0 (Remastered)", "Artist 0", "YouTube Music", 0);
        all.set(814, new Row(first.id, alias, MUSIC));
        check(q.appended(new FreshQueue(g, all, null), expected), "Recognize a cross-provider match");
        Collections.swap(all, 821, 822);
        check(!q.appended(new FreshQueue(g, all, null), expected), "Wrong batch order");
    }

    private static void interrupted() throws Exception {
        List<Row> input = rows("old", 814), picks = rows("new", 10);
        // Put the first ordinary song ahead of all guests so that each
        // guest and each new pick requires exactly one move.
        int guests = MAX_MOVES - picks.size();
        for (int i = 0; i < guests; i++) tag(input, 510 + i, i % 2 == 0 ? REQUEST : BOOST);
        FreshQueue q = new FreshQueue(gate(input, 503, 504), input, null);
        List<Row> initial = new ArrayList<>(input);
        initial.addAll(picks);
        List<Row> expected = q.arrange(picks, null);
        Set<String> original = ids(initial);
        for (int move = 1; move <= MAX_MOVES; move++) {
            final int stop = move;
            for (boolean committed : new boolean[]{false, true}) {
                List<Row> remote = new ArrayList<>(initial);
                int[] calls = {0};
                try {
                    q.arrange(picks, (row, from, anchor, to) -> {
                        if (++calls[0] == stop && !committed) throw new IOException("Rejected move");
                        remote.add(to, remote.remove(from));
                        if (calls[0] == stop) throw new IOException("Lost move reply");
                    });
                    throw new AssertionError("Ignored a failed move or missed the move limit");
                } catch (IOException failure) {
                    int end = q.gate.locked + 1 + (committed ? stop : stop - 1);
                    check(calls[0] == stop && ids(remote).equals(original), "Stop once with all IDs intact");
                    check(remote.subList(0, end).equals(expected.subList(0, end)), "Verified move prefix");
                    check(remote.get(end) == input.get(505), "No unexpected follow-up move");
                }
            }
        }
        tag(input, 510 + guests, REQUEST);
        FreshQueue crowded = new FreshQueue(q.gate, input, null);
        try {
            crowded.arrange(picks, null);
            throw new AssertionError("Accepted an oversized move plan");
        } catch (IllegalArgumentException oversized) {
            check(oversized.getMessage().contains("Too many"), "Bound the move count in preview");
        }
    }

    public static void main(String[] args) throws Exception {
        scattered(501, 2, 4);
        scattered(814, 503, 504);
        scattered(2990, 500, 502);
        refills();
        standbyPromotions();
        invalidSnapshots();
        wrongAppend();
        interrupted();
        System.out.println("PASS Start fresh: 501, 814 and 2990 + 10 rows, 50 randomized queues, "
                + "250 batches, standby boosts, partial appends, stale confirmation, "
                + "rejected and lost replies at all 64 move positions");
    }
}

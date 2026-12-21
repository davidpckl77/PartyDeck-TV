package app.partydeck;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Music Assistant 2.11's Party plugin scans the first 500 entries. New requests
 * can consequently be prepended at offset 500 even when it is in the past.
 * One instance per sign-in, called serially on the API worker.
 */
final class GuestProtection {
    private static final int OFFSET = 500;
    private static final int MAX_BURST = 32;
    private static final int MAX_PRIORITY = 64;
    static final String CHECK = "Check the queue. A guest request could not be verified.";

    static final class Row {
        final String id, uri, title;
        final boolean guest, boosted;

        Row(String id, String uri, String title, boolean guest, boolean boosted) {
            this.id = id;
            this.uri = uri;
            this.title = title;
            this.guest = guest;
            this.boosted = boosted;
        }
    }

    static final class State {
        final String player, queue, currentId;
        final int count, index, locked;
        final boolean eligible;

        State(String player, String queue, int count, int index, int locked, String currentId,
              boolean eligible) {
            this.player = player;
            this.queue = queue;
            this.count = count;
            this.index = index;
            this.locked = locked;
            this.currentId = currentId;
            this.eligible = eligible;
        }

        boolean watchable() {
            return eligible && !player.isEmpty() && !queue.isEmpty() && !currentId.isEmpty()
                    && index >= OFFSET && index < count - 1 && locked >= index
                    && locked < count && locked - index <= MAX_PRIORITY;
        }

        boolean sameQueue(State other) {
            return other != null && player.equals(other.player) && queue.equals(other.queue);
        }

        boolean matches(State other, int added) {
            return sameQueue(other) && other.eligible && other.index == index
                    && other.locked == locked && other.count == count + added
                    && currentId.equals(other.currentId);
        }
    }

    interface Port {
        boolean enabled();
        State state() throws Exception;
        List<Row> read(int offset, int limit) throws Exception;
        void next(List<String> uris) throws Exception;
        void move(String itemId, int shift) throws Exception;
    }

    interface Badges {
        void restore(String player, String queue, Map<String, Boolean> copies);
        void save(String player, String queue, Map<String, Boolean> copies);
        default String pending(String player, String queue) { return null; }
        default boolean rememberPending(String player, String queue, String until) { return true; }
    }

    Badges badges;

    // Play next assigns a new ID and drops the Party tags. Remember only verified
    // copies, so successive requests keep their position and their TV badges.
    private final LinkedHashMap<String, Boolean> copies = new LinkedHashMap<>();
    private State previous;
    private String anchor;
    // An unconfirmed NEXT may have inserted untagged requests in front of this ID.
    // Do not let a fresh AutoPilot batch overtake them. Empty means no successor.
    private String uncertainUntil;

    Boolean badge(String id) { return copies.get(id); }
    Map<String,Boolean> snapshotBadges() { return new LinkedHashMap<>(copies); }
    boolean uncertainCopies() { return uncertainUntil != null; }

    private void mark(String id, boolean boosted) {
        copies.put(id, boosted);
        if (copies.size() > 256) copies.remove(copies.keySet().iterator().next());
    }

    void pause() { anchor = null; }

    private String remember(State now, String id) {
        previous = now;
        anchor = id;
        return "";
    }

    String poll(Port port, State now) throws Exception {
        if (!now.sameQueue(previous)) {
            copies.clear();
            uncertainUntil = badges == null ? null : badges.pending(now.player, now.queue);
            if (badges != null) badges.restore(now.player, now.queue, copies);
            pause();
        }
        if (uncertainUntil != null && now.eligible && !now.currentId.isEmpty()
                && (now.currentId.equals(uncertainUntil) || now.index >= 0 && now.index == now.count - 1)) {
            uncertainUntil = null;
            if (badges != null) badges.rememberPending(now.player, now.queue, null);
        }
        if (!port.enabled() || !now.watchable()) return remember(now, null);
        State old = previous;
        String oldAnchor = anchor;
        // A normal tick costs no extra requests. Baseline once, never replay
        // historical requests on startup, queue replacement or a rewind.
        // A new queue can have the same length and cursor as the previous
        // one. Its first 500 rows are no longer a valid baseline.
        if (oldAnchor != null && now.count == old.count && (now.index > old.index
                || now.index == old.index && now.currentId.equals(old.currentId))) {
            previous = now;
            return "";
        }
        boolean grew = oldAnchor != null && now.count > old.count && now.index > old.index;
        List<Row> head = port.read(OFFSET, grew ? MAX_BURST + 1 : 1);
        if (head.isEmpty() || head.get(0).id.isEmpty()) {
            anchor = null;
            return "";
        }
        if (!now.matches(port.state(), 0)) return ""; // changed between reads, poll again
        String first = head.get(0).id;
        if (!grew || first.equals(oldAnchor)) return remember(now, first);

        int added = 0;
        while (added < head.size() && !oldAnchor.equals(head.get(added).id)) added++;
        if (added == head.size() || added > now.count - old.count
                || added > now.index - old.index || OFFSET + added > now.index) return remember(now, first);
        if (old.index + added == now.index) {
            if (!old.currentId.equals(now.currentId)) return remember(now, first);
        } else {
            // A track advanced in the same interval. Confirm the old playing
            // item moved by exactly the size of the prefix, too.
            List<Row> prior = port.read(old.index + added, 1);
            if (prior.size() != 1 || !old.currentId.equals(prior.get(0).id)) {
                if (!now.matches(port.state(), 0)) return "";
                return remember(now, first);
            }
        }
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < added; i++) {
            Row row = head.get(i);
            if (!row.guest || row.id.isEmpty() || !ids.add(row.id)
                    || row.id.equals(now.currentId) || copies.containsKey(row.id)) return remember(now, first);
        }
        return recover(port, now, head.subList(0, added));
    }

    private String recover(Port port, State now, List<Row> newestFirst) throws Exception {
        int start = now.locked + 1;
        int held = start - now.index;
        int size = Math.min(now.count - now.index, held + MAX_PRIORITY + 1);
        List<Row> window = port.read(now.index, size);
        if (window.size() != size || !window.get(0).id.equals(now.currentId)) {
            if (!now.matches(port.state(), 0)) return "";
            remember(now, newestFirst.get(0).id);
            return CHECK;
        }
        int priority = 0, boosts = 0;
        for (int i = held; i < size; i++) {
            Row r = window.get(i);
            Boolean copy = badge(r.id);
            if (copy == null && !r.guest && !r.boosted) break;
            if (Boolean.TRUE.equals(copy) || r.boosted) boosts++;
            priority++;
        }
        if (priority > MAX_PRIORITY) {
            remember(now, newestFirst.get(0).id);
            return CHECK;
        }

        // Reversing each tier undoes the server's repeated insert-at-500.
        // Do not create a second copy of a current, buffered or pending request.
        Set<String> present = new HashSet<>();
        Set<String> existing = new HashSet<>();
        Map<String, Row> pending = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            Row row = window.get(i);
            if (row.id.isEmpty() || !existing.add(row.id)) return remember(now, newestFirst.get(0).id);
            if (i < held || row.boosted || Boolean.TRUE.equals(badge(row.id))) {
                present.add(row.uri);
                pending.remove(row.uri);
            } else if (i < held + priority) {
                // A later boost can upgrade the first pending occurrence. Never
                // claim a second occurrence of a locked or already boosted URI.
                if (present.add(row.uri)) pending.put(row.uri, row);
            } else if (row.guest || copies.containsKey(row.id)) present.add(row.uri);
        }
        // A request can match the first ordinary song after the buffer and guests.
        // Keep the existing ID, but protect it just like a recovered request.
        int ordinary = held + priority;
        Row waiting = ordinary < size ? window.get(ordinary) : null;
        boolean claimed = false;
        List<Row> promotions = new ArrayList<>();
        List<Row> batch = new ArrayList<>();
        List<String> uris = new ArrayList<>();
        List<Integer> shifts = new ArrayList<>();
        for (boolean boosted : new boolean[]{true, false}) {
            for (int i = newestFirst.size() - 1; i >= 0; i--) {
                Row row = newestFirst.get(i);
                if (existing.contains(row.id)) return remember(now, newestFirst.get(0).id);
                if (row.boosted != boosted || !row.uri.matches(
                        "(?i)(?!(?:https?|file|content|ftp|url):)[a-z0-9_.-]+://track/[^\\s?#]+")) continue;
                Row upgrade = boosted ? pending.remove(row.uri) : null;
                if (upgrade != null) {
                    promotions.add(upgrade);
                    continue;
                }
                if (!present.add(row.uri)) continue;
                if (waiting != null && waiting.uri.equals(row.uri)) {
                    claimed = true;
                    if (boosted) promotions.add(waiting);
                    continue;
                }
                // Count older entries ahead of this copy, including only
                // promotions already encountered in this FIFO burst.
                shifts.add(boosted ? boosts + promotions.size() : priority + (claimed ? 1 : 0));
                batch.add(row);
                uris.add(row.uri);
            }
        }
        // If another guest arrived during these reads, keep the old baseline
        // to consider both arrivals together on the next poll.
        List<Row> oldFront = new ArrayList<>(window.subList(held, Math.min(size, ordinary + 1)));
        if ((claimed || !promotions.isEmpty()) && !sameRows(oldFront, port.read(start, oldFront.size()))) return "";
        if (!now.matches(port.state(), 0) || !port.enabled()) return "";
        // Only consume this prefix once the reads are complete, but *before*
        // the write. A dropped reply may mean the server already committed it.
        remember(now, newestFirst.get(0).id);
        if (claimed || !promotions.isEmpty()) {
            if (claimed) mark(waiting.id, promotions.contains(waiting));
            for (Row row : promotions) if (row != waiting) mark(row.id, true);
            if (badges != null) badges.save(now.player, now.queue, copies);
            for (int i = 0; i < promotions.size(); i++) {
                Row row = promotions.get(i);
                int target = boosts + i;
                int from = oldFront.indexOf(row);
                if (from < target) return CHECK;
                if (from == target) continue;
                port.move(row.id, target - from);
                oldFront.add(target, oldFront.remove(from));
                if (!sameRows(oldFront, port.read(start, oldFront.size()))
                        || !now.matches(port.state(), 0) || !port.enabled()) return CHECK;
            }
        }
        if (batch.isEmpty()) return "";
        // Past rows are locked. NEXT is the non-replacing insertion after
        // already-buffered audio, including for a dynamic mix.
        int n = batch.size();
        String earlier = uncertainUntil;
        if (earlier == null) {
            String successor = oldFront.isEmpty() ? "" : oldFront.get(0).id;
            // NEXT drops the server guest flags. Record the boundary durably
            // before it can succeed, even if Android terminates the process.
            if (badges != null && !badges.rememberPending(now.player, now.queue, successor)) return CHECK;
            uncertainUntil = successor;
        }
        if (!port.enabled()) return CHECK;
        port.next(uris);
        List<Row> front = port.read(start, n + oldFront.size());
        if (front.size() != n + oldFront.size()
                || !sameRows(oldFront, front.subList(n, front.size()))
                || !now.matches(port.state(), n)) return CHECK;
        for (int i = 0; i < n; i++) {
            Row r = front.get(i);
            if (!r.uri.equals(uris.get(i)) || r.id.isEmpty() || !existing.add(r.id)
                    || r.guest || r.boosted || copies.containsKey(r.id)) return CHECK;
        }
        for (int i = 0; i < n; i++) mark(front.get(i).id, batch.get(i).boosted);
        if (badges != null) {
            badges.save(now.player, now.queue, copies);
            // Never clear the marker ahead of the verified badges, or
            // accidentally acknowledge a previous interrupted batch.
            if (earlier == null && !badges.rememberPending(now.player, now.queue, null)) return CHECK;
        }
        uncertainUntil = earlier;
        // NEXT prepends the batch. Move our verified copies from
        // right to left, past older requests of equal or higher priority.
        List<Row> expected = new ArrayList<>(front);
        for (int i = n - 1; i >= 0; i--) {
            int shift = shifts.get(i);
            if (shift == 0) continue;
            if (!sameRows(expected, port.read(start, expected.size()))
                    || !now.matches(port.state(), n) || !port.enabled()) return CHECK;
            Row copy = expected.remove(i);
            port.move(copy.id, shift);
            expected.add(i + shift, copy);
        }
        if ((priority > 0 || claimed) && !sameRows(expected, port.read(start, expected.size()))) return CHECK;
        return n == 1 ? "Guest request recovered · " + batch.get(0).title
                : n + " guest requests recovered";
    }

    private static boolean sameIds(List<Row> a, List<Row> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).id.equals(b.get(i).id)) return false;
        return true;
    }

    private static boolean sameRows(List<Row> a, List<Row> b) {
        if (!sameIds(a,b)) return false;
        for (int i = 0; i < a.size(); i++) {
            Row x = a.get(i), y = b.get(i);
            if (!x.uri.equals(y.uri) || x.guest != y.guest || x.boosted != y.boosted) return false;
        }
        return true;
    }
}

package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Negative feedback comes only from an acknowledged Next on a verified AutoPilot pick. */
class SkipLearning {
    static final int LIMIT = 256;
    private static final long DAY = 86400L;
    private static final long CONFIRM_MS = 12000L;

    static final class Entry {
        final Track track;
        final int count;
        final long at;

        Entry(Track track, int count, long at) {
            this.track = track;
            this.count = count;
            this.at = at;
        }

        boolean matches(Track other) {
            return track.uri.equals(other.uri) || SmartMix.key(track).equals(SmartMix.key(other));
        }

        boolean recent(long now, int days) {
            return now >= at && now - at < days * DAY;
        }
    }

    private final List<Entry> learned = new ArrayList<>();
    private final Set<String> verified = new LinkedHashSet<>();
    private String player = "", queue = "";
    // Never restore an outstanding Next after leaving the app or losing contact.
    private String pending;
    private Track skipped;
    private long sentMs, remainingMs;

    private static boolean valid(String id) {
        return id != null && !id.trim().isEmpty();
    }

    private static boolean valid(Track t) {
        return t != null && !t.uri.isEmpty() && !t.title.isEmpty();
    }

    private boolean bound(String player, String queue) {
        return this.player.equals(player) && this.queue.equals(queue);
    }

    private void remember(String player, String queue, List<String> ids) {
        if (!bound(player, queue)) {
            pause();
            verified.clear();
            this.player = player;
            this.queue = queue;
        }
        for (String id : ids) {
            if (!valid(id)) continue;
            verified.add(id);
            if (verified.size() > LIMIT) verified.remove(verified.iterator().next());
        }
    }

    synchronized void registerBatch(String player, String queue, List<String> ids) {
        if (!valid(player) || !valid(queue) || ids == null || ids.isEmpty()) return;
        remember(player, queue, ids);
        persist(player, queue, verified, learned);
    }

    /** Caller checks active playback and passes the pre-command sample after Next succeeds. */
    synchronized boolean arm(String player, String queue, String item, Track track,
                             int positionSec, int durationSec, boolean guest, long monotonicMs) {
        pause();
        if (guest || !bound(player, queue) || !verified.contains(item) || !valid(track)
                || monotonicMs < 0 || positionSec < 0 || positionSec >= 30
                || positionSec * 2 >= durationSec) return false;
        pending = item;
        skipped = track;
        sentMs = monotonicMs;
        remainingMs = (durationSec - positionSec) * 1000L;
        return true;
    }

    synchronized boolean observe(String player, String queue, String item, boolean playing,
                                 long monotonicMs, long nowSeconds) {
        if (pending == null) return false;
        long elapsed = monotonicMs - sentMs;
        if (!playing || !bound(player, queue) || !valid(item) || nowSeconds <= 0
                || monotonicMs < sentMs || elapsed > CONFIRM_MS || elapsed >= remainingMs) {
            pause();
            return false;
        }
        if (pending.equals(item)) return false;
        Track track = skipped;
        boolean confirmed = verified.remove(pending);
        pause();
        if (!confirmed) return false;
        int count = 1;
        for (int i = learned.size() - 1; i >= 0; i--) {
            Entry e = learned.get(i);
            if (!e.recent(nowSeconds, 90)) learned.remove(i);
            else if (e.matches(track)) {
                count = Math.max(count, Math.min(3, e.count + 1));
                learned.remove(i);
            }
        }
        if (learned.size() == LIMIT) learned.remove(0);
        learned.add(new Entry(track, count, nowSeconds));
        persist(player, queue, verified, learned);
        return true;
    }

    /** A later qualified listen from any provider or a guest request forgives the song. */
    synchronized void listened(Track track) {
        if (!valid(track)) return;
        boolean changed = false;
        for (int i = learned.size() - 1; i >= 0; i--) {
            if (learned.get(i).matches(track)) {
                learned.remove(i);
                changed = true;
            }
        }
        if (changed) persist(player, queue, verified, learned);
    }

    synchronized List<Track> avoided(long nowSeconds) {
        List<Track> result = new ArrayList<>();
        for (Entry e : learned) {
            int days = e.count == 1 ? 7 : e.count == 2 ? 30 : 60;
            if (e.recent(nowSeconds, days)) result.add(e.track);
        }
        return result;
    }

    synchronized void pause() {
        pending = null;
        skipped = null;
    }

    synchronized void resetFeedback() {
        pause();
        learned.clear();
        persist(player, queue, verified, learned);
    }

    synchronized void clear() {
        verified.clear();
        player = queue = "";
        resetFeedback();
    }

    synchronized void restore(String player, String queue, List<String> ids, List<Entry> rows) {
        pause();
        verified.clear();
        learned.clear();
        this.player = this.queue = "";
        if (valid(player) && valid(queue) && ids != null) remember(player, queue, ids);
        if (rows == null) return;
        for (Entry e : rows) {
            if (e == null || !valid(e.track) || e.count < 1 || e.count > 3 || e.at <= 0) continue;
            if (learned.size() == LIMIT) learned.remove(0);
            learned.add(e);
        }
    }

    /** Store implementations consume the collections while holding this instance's lock. */
    void persist(String player, String queue, Set<String> ids, List<Entry> rows) {}
}

package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Actual foreground plays, oldest first. One entry per listen, including repeat plays. */
final class ListenHistory {
    static final int LIMIT = 3000;
    private static final long MAX_GAP_MS = 12000; // Three normal polls.
    private static final long TOLERANCE_MS = 1500; // Whole-second positions and network jitter.
    private final ArrayDeque<Track> plays = new ArrayDeque<>();
    private String lastKey = "", currentKey = "";
    private boolean counted;
    private int position, duration;
    private long sampledAt = -1, heardMs;
    private long runElapsedMs, runAdvanceMs;

    synchronized List<Track> entries() { return new ArrayList<>(plays); }
    synchronized Track latest() { return plays.peekLast(); }
    synchronized String lastItemKey() { return lastKey; }

    private static String key(String player, String queueId, String itemId) {
        return player.length() + ":" + player + queueId.length() + ":" + queueId + itemId;
    }

    synchronized boolean alreadyCounted(String player, String queueId, String itemId) {
        String item = key(player, queueId, itemId);
        return item.equals(currentKey) ? counted : item.equals(lastKey);
    }

    synchronized void restore(List<Track> entries, String lastItemKey) {
        plays.clear();
        if (entries != null) {
            for (Track t : entries) {
                if (valid(t) && t.lastPlayed > 0) add(t);
            }
        }
        lastKey = plays.isEmpty() || lastItemKey == null ? "" : lastItemKey;
        currentKey = "";
        pause();
    }

    private void add(Track t) {
        if (plays.size() == LIMIT) plays.removeFirst();
        plays.addLast(t);
    }

    private static boolean valid(Track t) {
        return t != null && !t.uri.isEmpty() && !t.title.isEmpty();
    }

    /** Never interpolate across a pause, a failed poll or time away from the app. */
    synchronized void pause() {
        sampledAt = -1;
        endRun();
    }

    private void endRun() { runElapsedMs = runAdvanceMs = 0; }

    // Positions are rounded to whole seconds. Two 4.5 s polls can show 4 s
    // then 5 s of movement. Cap the uninterrupted run, so together they earn
    // 9 s. Only the increase in that cap is new listening time.
    private long progress(long elapsed, long advance) {
        if (elapsed - advance > TOLERANCE_MS) {
            endRun(); // Partial stall. Only credit movement in this interval.
            return advance;
        }
        long previous = Math.min(runElapsedMs, runAdvanceMs);
        runElapsedMs += elapsed;
        runAdvanceMs += advance;
        long delta = Math.min(runElapsedMs, runAdvanceMs) - previous;
        if (Math.abs(runElapsedMs - runAdvanceMs) > TOLERANCE_MS) endRun();
        return delta;
    }

    /**
     * Credit at most the smaller of real elapsed time and forward playhead movement.
     * Count after 30 seconds, or half the duration for a known shorter track.
     * A seek, stall or long gap earns no time. A pause preserves time already heard.
     */
    synchronized boolean observe(String player, String queueId, String itemId, Track track,
                                 boolean playing, int positionSec, int durationSec,
                                 long monotonicMs, long nowSeconds) {
        if (!playing || !valid(track) || player == null || player.isEmpty()
                || queueId == null || queueId.isEmpty() || itemId == null || itemId.isEmpty()
                || positionSec < 0 || (durationSec > 0 && positionSec > durationSec)
                || monotonicMs < 0 || nowSeconds <= 0) {
            pause();
            return false;
        }
        // Queue item identity survives a changed title, source mapping or queue index.
        String key = key(player, queueId, itemId);
        long elapsed = monotonicMs - sampledAt;
        long advance = (positionSec - position) * 1000L;
        long credit = 0;
        if (!key.equals(currentKey)) {
            currentKey = key;
            counted = key.equals(lastKey);
            heardMs = 0;
        } else if (sampledAt >= 0 && elapsed > 0 && elapsed <= MAX_GAP_MS) {
            if (advance < 0 && duration == durationSec && duration > 0
                    && position > duration / 2 && positionSec <= duration / 2
                    && Math.abs(duration * 1000L + advance - elapsed) <= TOLERANCE_MS) {
                // Repeat-one can reuse the queue item. Require an observed end-to-start
                // transition at normal speed, then measure the new play from scratch.
                counted = false;
                heardMs = 0;
            } else if (!counted && advance > 0 && advance <= elapsed + TOLERANCE_MS) {
                credit = progress(elapsed, advance);
            }
        }
        sampledAt = monotonicMs;
        position = positionSec;
        duration = durationSec;
        if (credit == 0) {
            endRun();
            return false;
        }
        heardMs += credit;
        long targetMs = duration > 0 ? Math.min(30000L, duration * 500L) : 30000L;
        if (heardMs < targetMs) return false;
        add(new Track(track.uri, track.title, track.artist, track.source, nowSeconds));
        lastKey = key;
        counted = true;
        return true;
    }
}

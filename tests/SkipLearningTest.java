package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Exercise the acknowledged command and the confirming playback poll separately. */
public final class SkipLearningTest {
    private static final long NOW = 1800000000L, DAY = 86400L;
    private static final Track LOCAL = new Track("library://track/1", "Déjà Vu", "Artist", "Local", 0);
    private static final Track YT = new Track("ytmusic://track/2", "Deja Vu (Official Audio)",
            "Artist", "YouTube Music", 0);
    private static final Track COVER = new Track("library://track/3", "Deja Vu", "Other", "Local", 0);

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static boolean next(SkipLearning skips, String item, Track t, int pos, int duration) {
        return skips.arm("room", "queue", item, t, pos, duration, false, 5000);
    }

    private static boolean poll(SkipLearning skips, String item, long ms) {
        return skips.observe("room", "queue", item, true, ms, NOW);
    }

    private static void skip(SkipLearning skips, String id, Track track, long now) {
        skips.registerBatch("room", "queue", Collections.singletonList(id));
        check(next(skips, id, track, 12, 180), "Eligible early Next");
        check(skips.observe("room", "queue", "after-" + id, true, 7000, now),
                "Confirmed new playing item");
    }

    private static void eligibility() {
        SkipLearning s = new SkipLearning();
        check(!next(s, "a", LOCAL, 1, 200), "Unverified item");
        s.registerBatch("room", "queue", Arrays.asList("a", "b", "", null));
        check(!poll(s, "a", 1000) && !poll(s, "b", 4500), "Natural advance");
        check(!s.arm("room", "queue", "a", LOCAL, 1, 200, true, 5000), "Guest request");
        check(!s.arm("other", "queue", "a", LOCAL, 1, 200, false, 5000), "Other player");
        check(!s.arm("room", "other", "a", LOCAL, 1, 200, false, 5000), "Other queue");
        check(!next(s, "", LOCAL, 1, 200) && !next(s, null, LOCAL, 1, 200), "Missing item");
        check(!next(s, "a", null, 1, 200), "No track");
        check(!next(s, "a", LOCAL, -1, 180) && !next(s, "a", LOCAL, 0, 0), "Unknown timing");
        check(!next(s, "a", LOCAL, 30, 200) && !next(s, "a", LOCAL, 15, 30), "Already heard");
        check(!poll(s, "b", 6000) && s.avoided(NOW).isEmpty(), "No false positives");
        check(next(s, "a", LOCAL, 15, 31), "Less than half of odd length");
        check(!poll(s, "a", 5500) && s.avoided(NOW).isEmpty(), "No playback change yet");
        check(poll(s, "b", 6000), "First transition");
        check(!poll(s, "c", 7000) && !next(s, "a", LOCAL, 4, 180), "Consume each skip once");
        check(next(s, "b", LOCAL, 29, 180), "Early by one second");
        s.registerBatch("room", "other", Collections.singletonList("b"));
        check(!poll(s, "c", 9000) && !next(s, "b", LOCAL, 1, 200), "Room change invalidates ID");
    }

    private static void interruptions() {
        SkipLearning s = new SkipLearning();
        s.registerBatch("room", "queue", Collections.singletonList("a"));
        for (int test = 0; test < 9; test++) {
            check(next(s, "a", LOCAL, 3, 180), "Arm before interruption");
            switch (test) {
                case 0: s.pause(); break; // Failed poll, seek command, or lost foreground.
                case 1: check(!poll(s, "b", 17001), "Expired"); break;
                case 2: check(!poll(s, "b", 4999), "Stale sample"); break;
                case 3: check(!poll(s, "", 7000), "Unknown item"); break;
                case 4: check(!s.observe("room","queue","b",false,7000,NOW), "Paused"); break;
                case 5: check(!s.observe("room","other","b",true,7000,NOW), "Queue change"); break;
                case 6: check(!s.observe("other","queue","b",true,7000,NOW), "Room change"); break;
                case 7: check(!next(s, "other", YT, 4, 180), "New unverified command"); break;
                case 8:
                    check(next(s, "a", LOCAL, 4, 10), "Short song");
                    check(!poll(s, "b", 11000), "May have finished naturally");
                    break;
                default: throw new AssertionError();
            }
            check(!poll(s, "b", 12000) && s.avoided(NOW).isEmpty(), "No late credit");
        }
    }

    private static void cooldowns() {
        SkipLearning s = new SkipLearning();
        int[] durations = {7, 30, 60, 60};
        long at = NOW;
        for (int i = 0; i < durations.length; i++) {
            skip(s, "item" + i, i % 2 == 0 ? LOCAL : YT, at);
            long end = at + durations[i] * DAY;
            List<Track> avoided = s.avoided(end - 1);
            check(avoided.size() == 1 && s.avoided(end).isEmpty(), "Cooldown boundary " + i);
            List<Track> picks = SmartMix.select(Arrays.asList(LOCAL, YT, COVER), avoided, 3, at, 11);
            check(picks.size() == 1 && picks.get(0) == COVER, "Exclude both versions, keep cover");
            at = end;
        }
        skip(s, "old", LOCAL, at + 90 * DAY);
        check(s.avoided(at + 97 * DAY).isEmpty(), "Long gap resets escalation");
        s.listened(COVER);
        check(s.avoided(at + 91 * DAY).size() == 1, "Another artist keeps cooldown");
        s.listened(YT);
        check(s.avoided(at + 91 * DAY).isEmpty(), "YouTube listen forgives local copy");
        skip(s, "again", LOCAL, at + 92 * DAY);
        check(s.avoided(at + 99 * DAY).isEmpty(), "Start again at one strike");
        s.listened(new Track(LOCAL.uri, "Corrected title", "Artist", "Library", 0));
        check(s.avoided(at + 93 * DAY).isEmpty(), "Matching URI forgives metadata changes");
    }

    private static final class Saved extends SkipLearning {
        String room, queue;
        List<String> ids;
        List<Entry> rows;

        @Override void persist(String room, String queue, Set<String> ids, List<Entry> rows) {
            this.room = room;
            this.queue = queue;
            this.ids = new ArrayList<>(ids);
            this.rows = new ArrayList<>(rows);
        }

        Saved restart() {
            Saved fresh = new Saved();
            fresh.restore(room, queue, ids, rows);
            return fresh;
        }
    }

    private static void persistence() {
        Saved s = new Saved();
        skip(s, "first", LOCAL, NOW);
        s.registerBatch("room", "queue", Arrays.asList("second", "third"));
        check(next(s, "second", YT, 4, 180), "Acknowledged before restart");
        s = s.restart();
        check(!poll(s, "third", 7000) && s.avoided(NOW).size() == 1, "Drop pending, retain skips");
        check(next(s, "second", YT, 4, 180) && poll(s, "third", 7000), "Restore verified IDs");
        check(s.restart().avoided(NOW + 29 * DAY).size() == 1, "Restore repeat count");
        s.listened(LOCAL);
        check(s.restart().avoided(NOW).isEmpty(), "Persist forgiveness");
        skip(s, "fourth", YT, NOW);
        check(next(s, "third", LOCAL, 1, 180), "Still verified");
        s.resetFeedback();
        check(!poll(s, "fourth", 6500), "Reset cancels the pending skip");
        s = s.restart();
        check(s.avoided(NOW).isEmpty() && next(s, "third", LOCAL, 1, 180), "Reset retains IDs");
        skip(s, "fifth", YT, NOW);
        s.clear();
        s = s.restart();
        check(s.avoided(NOW).isEmpty() && !next(s, "third", LOCAL, 1, 180), "Forget all");
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 750; i++) ids.add("song" + i);
        s.registerBatch("room", "queue", ids);
        check(s.ids.size() == SkipLearning.LIMIT && !next(s, "song0", LOCAL, 1, 180),
                "Bound remembered IDs");
        for (int i = 0; i < 750; i++)
            skip(s, "auto" + i, new Track("library://track/" + i, "Song " + i, "Artist", "", 0), NOW);
        List<Track> kept = s.restart().avoided(NOW);
        check(kept.size() == SkipLearning.LIMIT && kept.get(0).title.equals("Song 494"),
                "Retain the most recent songs");
    }

    public static void main(String[] args) {
        eligibility();
        interruptions();
        cooldowns();
        persistence();
        System.out.println("SkipLearning passed eligibility, interruptions, cooldowns and persistence.");
    }
}

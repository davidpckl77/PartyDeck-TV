package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Playback snapshots use synthetic positions and independent monotonic and UTC clocks. */
public final class ListenHistoryTest {
    private static final long NOW = 1800000000L;
    private static final Track LOCAL = new Track("library://track/25", "Blue", "Folk", "Local", 100);
    private static final Track YT = new Track("ytmusic://track/b", "Blue (Remastered)", "Folk", "YouTube Music", 0);

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static boolean poll(ListenHistory h, int time, int pos) {
        return sample(h, time * 1000, pos);
    }

    private static boolean sample(ListenHistory h, int timeMs, int pos) {
        return h.observe("room", "queue", "item", LOCAL, true, pos, 180, timeMs, NOW + timeMs / 1000);
    }

    private static void actualPlays() {
        ListenHistory h = new ListenHistory();
        for (int t = 0; t <= 80; t += 4)
            check(poll(h, t, 71 + t) == (t == 32), "Joined mid-song, credited at 32 seconds only");
        check(h.entries().size() == 1 && h.entries().get(0).lastPlayed == NOW + 32,
                "Use the observation date, not the previous library play date");
        check(h.latest().lastPlayed == NOW + 32 && h.alreadyCounted("room", "queue", "item"),
                "The recap receives a dated listen and seeking back cannot create a skip");
        check(!h.alreadyCounted("room", "other", "item") && !h.alreadyCounted("room", "queue", "other"),
                "Only the same queue item has been counted");
        for (int t = 0; t <= 15; t += 5) {
            boolean recorded = h.observe("room", "queue", "request", YT, true, t, 21,
                    (84 + t) * 1000L, NOW + 84 + t);
            check(recorded == (t == 15), "Require at least half of an odd-duration track");
        }
        List<Track> events = h.entries();
        check(events.size() == 2 && events.get(0).uri.equals(LOCAL.uri)
                && events.get(1).uri.equals(YT.uri) && events.get(1).source.equals(YT.source)
                && SmartMix.key(events.get(0)).equals(SmartMix.key(events.get(1))),
                "Preserve source and both plays with one cross-provider song identity");
        events.clear();
        check(h.entries().size() == 2, "Snapshots cannot mutate the stored list");
        for (int t = 0; t <= 30; t += 5)
            check(h.observe("room", "queue", "third", YT, true, t, 0, (100 + t) * 1000L,
                    NOW + t + 100) == (t == 30), "Unknown duration needs 30 seconds");
    }

    private static void interruptions() {
        ListenHistory h = new ListenHistory();
        for (int t = 0; t <= 16; t += 4) check(!poll(h, t, t), "Short listen");
        check(!poll(h, 20, 90), "Seeking ahead");
        check(!poll(h, 24, 4), "Seeking back");
        for (int t = 28; t <= 100; t += 4) check(!poll(h, t, 4), "Stalled player");
        h.observe("room", "queue", "item", LOCAL, false, 8, 180, 104000, NOW + 104);
        check(!poll(h, 108, 12), "Paused player");
        h.pause();
        check(!poll(h, 112, 16), "First poll after reconnect");
        check(!poll(h, 172, 76), "Unobserved offline gap");
        check(!poll(h, 172, 77) && !poll(h, 168, 78), "Duplicate and nonmonotonic time");
        for (int t = 1; t <= 14; t++)
            check(poll(h, 168 + t, 78 + t) == (t == 14), "Only observed movements count");

        h = new ListenHistory();
        for (int t = 0; t <= 30; t++)
            check(poll(h, t, t * 2) == (t == 30), "Never credit more than actual elapsed time");
        h = new ListenHistory();
        for (int t = 0; t <= 30; t++)
            check(poll(h, t * 2, t) == (t == 30), "Never credit more than playhead movement");
        h = new ListenHistory();
        for (int t = 0; t <= 20; t += 5) poll(h, t, t);
        check(!h.observe("room", "queue", "item", LOCAL, true, 20, 38, 25000, NOW + 25),
                "Changing metadata without movement is not playback");
    }

    private static void identityAndRestart() {
        ListenHistory h = new ListenHistory();
        String[][] identities = {{"one", "first", "row"}, {"two", "first", "row"},
                {"two", "next", "row"}, {"two", "next", "copy"}};
        int second = 0;
        for (String[] id : identities) {
            for (int t = 0; t <= 20; t += 5, second += 5)
                check(!h.observe(id[0], id[1], id[2], LOCAL, true, second, 180, second * 1000L,
                        NOW + second), "Different players, queues or items cannot share credit");
        }
        for (int t = 0; t <= 30; t += 5) poll(h, 400 + t, t);
        check(h.entries().size() == 1, "First qualified song");
        ListenHistory reopened = new ListenHistory();
        reopened.restore(h.entries(), h.lastItemKey());
        check(reopened.alreadyCounted("room","queue","item"), "Restore skip guard after restart");
        for (int t = 0; t <= 45; t += 5)
            check(!poll(reopened, 440 + t, 40 + t), "Restart while playing");
        for (int t = 0; t <= 40; t += 5)
            check(!poll(reopened, 490 + t, t), "Ordinary rewind cannot duplicate a play");
        for (int t = 0; t <= 30; t += 5)
            check(reopened.observe("room", "queue", "copy", LOCAL, true, t, 180,
                    540000 + t * 1000L, NOW + 540 + t) == (t == 30),
                    "New queue item with the same track can count again");
    }

    private static void repeats() {
        ListenHistory h = new ListenHistory();
        for (int t = 0; t <= 400; t += 4) {
            boolean recorded = poll(h, t, t % 180);
            check(recorded == (t % 180 == 32), "One play per natural repeat");
        }
        check(h.entries().size() == 3, "Repeat-one count");
        poll(h, 404, 176);
        h.pause();
        for (int t = 0; t <= 40; t += 4)
            check(!poll(h, 408 + t, t), "Do not infer a repeat across an outage");
    }

    // The TV schedules its next poll four seconds after the previous response.
    // Use millisecond clocks but give the observer only whole-second positions.
    private static int interval(Random random) { return 4000 + random.nextInt(801); }

    private static void roundingBoundaries() {
        for (int boundary = 0; boundary < 7; boundary++) {
            ListenHistory h = new ListenHistory();
            for (int t = 0; t <= 21; t += 7) check(!poll(h, t, t), "Pre-threshold");
            int ms = 25800, pos = 25;
            check(!sample(h, ms, pos), "25 s progress, 25.8 s elapsed");
            if (boundary == 0) {
                check(sample(h, ms + 4200, pos + 5), "Two polls advance exactly nine seconds");
                continue;
            }
            switch (boundary) {
                case 1: h.pause(); ms += 4000; pos += 4; break;
                case 2: ms += 4000; break; // Stalled
                case 3: ms += 17000; pos += 17; break; // Poll gap
                case 4: ms += 4000; pos += 45; break; // Seek forward
                case 5: ms += 4000; pos -= 15; break; // Seek back
                case 6: // Pause and resume
                    h.observe("room", "queue", "item", LOCAL, false, pos, 180, ms + 4000, NOW + 29);
                    ms += 8000;
                    break;
            }
            check(!sample(h, ms, pos), "Discontinuity at boundary " + boundary);
            check(!sample(h, ms + 4200, pos + 5), "Fractional time leaked across boundary " + boundary);
            check(sample(h, ms + 5200, pos + 6), "Lost earlier confirmed time at boundary " + boundary);
        }
    }

    private static void jitteredReplays() {
        Random r = new Random(0x5eed1234L);
        int expected = 0, missed = 0, duplicate = 0, early = 0, late = 0;
        for (int n = 0; n < 1000; n++) {
            ListenHistory h = new ListenHistory();
            Track t = n % 2 == 0 ? LOCAL : YT;
            int duration = 20 + r.nextInt(341);
            int threshold = Math.min(30000, duration * 500);
            int position = r.nextInt(interval(r)), clock = 0;
            int repeats = 1 + r.nextInt(3);
            for (int cycle = 0; cycle < repeats; cycle++) {
                int start = position, firstEligible = -1, count = 0;
                while (position < duration * 1000) {
                    // Ground truth is time heard since the first sample of this
                    // cycle. Don't assume we heard anything before that poll.
                    int playheadMs = (position / 1000 - start / 1000) * 1000;
                    if (Math.min(position - start, playheadMs) >= threshold && firstEligible < 0)
                        firstEligible = position;
                    if (h.observe("room", "queue", "same-id", t, true, position / 1000,
                            duration, clock, NOW + clock / 1000)) {
                        if (++count > 1) duplicate++;
                        if (firstEligible < 0) early++;
                        else if (position > firstEligible) late++;
                    }
                    int gap = interval(r);
                    position += gap;
                    clock += gap;
                }
                check(firstEligible >= 0, "Generated a song too short to measure");
                if (count == 0) missed++;
                expected++;
                position -= duration * 1000; // Continuous repeat-one, same ID.
            }
            check(h.entries().size() == repeats, "Incorrect repeat count on generated track " + n);
        }
        System.out.println("Jittered plays: " + expected + " expected, " + missed + " missed, "
                + duplicate + " duplicates, " + early + " early, " + late + " late.");
        check(missed + duplicate + early + late == 0, "Count each play on its first eligible poll");
    }

    private static void shortClips() {
        Random r = new Random(0x5eedcc32L);
        int observed = 0, unmeasurable = 0, missed = 0;
        for (int length = 8; length < 20; length++) {
            for (int n = 0; n < 100; n++) {
                ListenHistory h = new ListenHistory();
                int first = r.nextInt(interval(r)), last = first;
                for (int pos = first; pos < length * 1000; pos += interval(r)) {
                    h.observe("room", "queue", "clip", YT, true, pos / 1000, length, pos, NOW + pos / 1000);
                    last = pos;
                }
                int movement = (last / 1000 - first / 1000) * 1000;
                if (Math.min(last - first, movement) < length * 500) {
                    unmeasurable++;
                    check(h.entries().isEmpty(), "Do not guess when short clips span too few polls");
                } else {
                    observed++;
                    if (h.entries().size() != 1) missed++;
                }
            }
        }
        System.out.println("8-19 s clips: " + observed + " measurable, " + missed + " missed, "
                + unmeasurable + " without enough observations.");
        check(missed == 0, "Short clips with enough observed time should count");
    }

    private static void interruptedSessions() {
        Random r = new Random(0x5eedab12L);
        // Switch just one identifier at a time. Every clip has five genuine
        // playback intervals (20–24 s) mixed with seeks and interruptions.
        String[][] path = {{"A", "q", "i"}, {"B", "q", "i"}, {"B", "r", "i"}, {"B", "r", "k"}};
        int clips = 0, falsePositives = 0, resumed = 0;
        for (int n = 0; n < 500; n++) {
            ListenHistory h = new ListenHistory();
            Track t = r.nextBoolean() ? LOCAL : YT;
            int clock = 0, position = 0, duration = 0;
            for (String[] id : path) {
                duration = 180 + r.nextInt(181);
                position = r.nextInt(5000);
                int jump = 30000 + r.nextInt(30001);
                for (int step = 0; step < 13; step++) {
                    int gap = interval(r);
                    switch (step) {
                        case 0: break; // First sample on a new player, queue or item.
                        case 2: position += jump; break;
                        case 4: position -= jump; break;
                        case 5: break; // Stalled.
                        case 6: break; // Paused.
                        case 7: position += gap; break; // First sample after resume.
                        case 9: gap += 15000; position += gap; break; // Missed polls.
                        case 10: h.pause(); position += gap; break; // App left foreground.
                        default: position += gap;
                    }
                    clock += gap;
                    if (h.observe(id[0], id[1], id[2], t, step != 6, position / 1000,
                            duration, clock, NOW + clock / 1000)) falsePositives++;
                }
                clips++;
            }
            // Let the last item continue for 3 more polls. Eight actual
            // intervals exceed 30 s but the final three alone cannot qualify.
            for (int i = 0; i < 3; i++) {
                int gap = interval(r);
                clock += gap;
                position += gap;
                if (h.observe("B", "r", "k", t, true, position / 1000,
                        duration, clock, NOW + clock / 1000)) resumed++;
            }
        }
        System.out.println("Interrupted clips: " + clips + ", " + falsePositives
                + " false positives, " + resumed + " counted on resume.");
        check(falsePositives == 0 && resumed == 500, "Ignore seeks and keep only genuine playback");
    }

    private static void invalidAndBounded() {
        ListenHistory h = new ListenHistory();
        for (int t = 0; t <= 60; t += 5) {
            h.observe("room", "", "id", LOCAL, true, t, 100, t * 1000L, NOW);
            h.observe("room", "queue", "", LOCAL, true, t, 100, t * 1000L, NOW);
            h.observe("room", "queue", "id", null, true, t, 100, t * 1000L, NOW);
            h.observe("room", "queue", "id", LOCAL, true, 200 + t, 100, t * 1000L, NOW);
        }
        check(h.entries().isEmpty(), "Reject unidentified or invalid playback");
        h.restore(Arrays.asList(null, YT), "bad");
        check(h.entries().isEmpty() && h.lastItemKey().isEmpty(), "Reject missing play dates");
        List<Track> restored = new ArrayList<>();
        for (int i = 0; i < 3005; i++)
            restored.add(new Track(LOCAL.uri, LOCAL.title, LOCAL.artist, LOCAL.source, NOW - 3005 + i));
        h.restore(restored, "preceding");
        check(h.entries().size() == 3000 && h.entries().get(0).lastPlayed == NOW - 3000,
                "Bounded restore retains the newest plays");
        for (int t = 0; t <= 30; t += 5) poll(h, t, t);
        List<Track> after = h.entries();
        check(after.size() == 3000 && after.get(0).lastPlayed == NOW - 2999
                && after.get(2999).lastPlayed == NOW + 30, "Evict only the oldest event");
        h.restore(null, null);
        check(h.entries().isEmpty() && h.lastItemKey().isEmpty(), "Reset between accounts");
    }

    public static void main(String[] args) {
        actualPlays();
        interruptions();
        identityAndRestart();
        repeats();
        roundingBoundaries();
        jitteredReplays();
        shortClips();
        interruptedSessions();
        invalidAndBounded();
        System.out.println("PASS ListenHistory: local and YouTube, observed time, skips, repeats, restart, 3000 plays");
    }
}

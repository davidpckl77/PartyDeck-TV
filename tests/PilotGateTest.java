package app.partydeck;

/** Offline queue snapshots, including guest arrivals during an AutoPilot fetch. */
public final class PilotGateTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static PilotGate playing(int index, int count) {
        return new PilotGate("room", "queue", "song", index, count, true, false);
    }

    private static void blocked(PilotGate gate, String reason) {
        check(!gate.waiting().isEmpty(), reason + " needs a visible reason");
        check(!gate.matches(gate), reason + " must never authorize an append");
    }

    private static void thresholds() {
        check(PilotGate.LOW == 4 && PilotGate.BATCH == 10 && PilotGate.MAX_QUEUE == 3000,
                "Confirm the displayed refill policy");
        for (int index = 0; index < 814; index++) {
            PilotGate gate = playing(index, 814);
            int ahead = 813 - index;
            check(gate.waiting().isEmpty() == (ahead <= 4), "Boundary with " + ahead + " ahead");
            check(gate.matches(playing(index, 814)) == (ahead <= 4),
                    "Check again before appending at index " + index);
        }
        check(playing(503, 814).waiting().contains("310"), "Exclude current and previous tracks");
        check(playing(0, 1).waiting().isEmpty(), "One currently playing song can refill");
        check(playing(2985, 2990).matches(playing(2985, 2990)), "Exactly ten slots left");
        blocked(playing(2990, 2991), "Less than one full batch available");
        blocked(playing(2999, 3000), "Full queue");
        blocked(playing(3000, 3001), "Oversized queue");
        blocked(playing(-1, 0), "Empty queue");
        blocked(playing(-1, 4), "Missing current index");
        blocked(playing(4, 4), "Current index past the last song");
        blocked(new PilotGate("room", "queue", "", 810, 814, true, false), "Missing current ID");
        blocked(new PilotGate("room", "queue", "song", 810, 814, false, false), "Inactive playback");
        blocked(new PilotGate("room", "queue", "song", 810, 814, true, true), "Server-managed queue");
    }

    private static void revalidation() {
        PilotGate endless=new PilotGate("room","queue","song",503,814,true,false,true,504);
        check(endless.matches(endless), "Endless Mix can take one pick after the buffer");
        check(!endless.matches(playing(503,814)), "Mode change invalidates the plan");
        check(!endless.matches(new PilotGate("room","queue","song",503,814,true,false,true,504,12)),
                "New Endless Mix invalidates the plan");
        check(!endless.matches(new PilotGate("room","queue","song",503,814,true,false,true,503)),
                "Buffer changes invalidate the plan");
        PilotGate arrivals=new PilotGate("room","queue","song",503,817,true,false,true,504);
        check(endless.samePlayback(arrivals) && !endless.matches(arrivals),
                "Guest arrivals allow verification, never reuse of the original plan");
        check(!endless.samePlayback(new PilotGate("room","queue","song",503,817,true,false,true,505)),
                "Never reposition a pick after the player buffers more audio");
        check(!endless.sameMix(new PilotGate("room","queue","song",503,814,true,false,true,504,99)),
                "Reject playlist confirmation after a source change");
        check(!endless.sameMix(playing(503,814)), "Reject a stale linear playlist confirmation");
        check(endless.sameMix(new PilotGate("room","queue","next",504,814,false,false,true,504)),
                "Advancing playback is safe for a playlist on the same mix");
        blocked(new PilotGate("room","queue","song",503,814,true,false,true,-1), "Unknown buffer");
        blocked(new PilotGate("room","queue","song",503,814,true,false,true,507), "Unexpected buffer depth");
        PilotGate plan = playing(810, 814);
        check(plan.bound("room", "queue") && !plan.bound("other", "queue")
                && !plan.bound("room", "other"), "Bind to one player and queue");
        check(!new PilotGate("", "queue", "song", 810, 814, true, false).bound("", "queue"),
                "Empty player ID cannot bind");
        check(!new PilotGate("room", "", "song", 810, 814, true, false).bound("room", ""),
                "Empty queue ID cannot bind");
        check(!plan.matches(null), "Missing final snapshot");
        check(plan.matches(playing(810, 814)), "Unchanged plan");
        PilotGate[] changed = {
                new PilotGate("other", "queue", "song", 810, 814, true, false),
                new PilotGate("room", "other", "song", 810, 814, true, false),
                new PilotGate("room", "queue", "other", 810, 814, true, false),
                new PilotGate("room", "queue", "song", 810, 814, false, false),
                new PilotGate("room", "queue", "song", 810, 814, true, true),
                playing(811, 814), // Different position, still below the refill threshold.
                playing(810, 813), // A song was removed.
                playing(810, 815), // Guest request added after the current song.
                playing(811, 815), // Guest request inserted at 501 shifts the current index too.
                playing(810, 824)  // An earlier batch has arrived.
        };
        for (int i = 0; i < changed.length; i++) {
            check(!plan.matches(changed[i]) && !changed[i].matches(plan),
                    "Reject stale plan after change " + i);
        }
    }

    public static void main(String[] args) {
        thresholds();
        revalidation();
        System.out.println("PASS PilotGate: 814 queue positions, batch limits, playback, guest arrivals, stale plans");
    }
}

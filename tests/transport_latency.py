"""Exercise command acknowledgement before the player's reported state catches up."""
import time
from threading import Event


def verify(server, keys, wait_for, restart, capture):
    player = server.fixture.playback
    command = player.command

    def delayed(action, label, focus):
        before = command("get", {})
        previous = list(player.writes)
        accepted = None
        reads = []
        stale, duplicate, confirmed = Event(), Event(), Event()

        def observe(name, args):
            nonlocal accepted
            result = command(name, args)
            if name == action and accepted is None:
                accepted = time.monotonic()
            elif name == "get" and accepted is not None:
                reads.append(time.monotonic() - accepted)
                if len(reads) <= 2:
                    # Serve a stale report, without undoing the real command.
                    # Keep the second stale reply open if key injection is slow.
                    stale.set()
                    if len(reads) == 2:
                        duplicate.wait(5)
                    return before
                if result["state"] != before["state"]:
                    confirmed.set()
            return result

        player.command = observe
        try:
            keys("DPAD_CENTER")
            assert stale.wait(8), f"No queue read after {action}"
            keys("DPAD_CENTER")
            duplicate.set()
            # Measure on the server. UI hierarchy dumps can take several seconds.
            assert confirmed.wait(4) and reads[2] <= 2.8, (action, reads)
            exact = ()
            if action == "pause":
                minutes, seconds = divmod(int(player.elapsed), 60)
                exact = (f"Elapsed {minutes}:{seconds:02d}",)
            assert wait_for(label, "Midnight City", exact=exact) == focus
            assert player.writes == previous + [(action, {"queue_id": player.queue_id})], player.writes
            assert player.playing == (action == "play") and player.index == 2
            print(f"PASS {action} confirmed after two stale reads in {reads[2]:.3f}s / one write", flush=True)
        finally:
            duplicate.set()
            player.command = command

    assert wait_for("NOW PLAYING", "Midnight City") == "Pause"
    delayed("pause", "PAUSED", "Play")
    delayed("play", "NOW PLAYING", "Pause")

    # Queue a remote press behind a delayed poll. A phone switches tracks
    # before the TV's command reaches the worker, leaving the new song playing.
    reading, release, expired = Event(), Event(), Event()

    def blocked(name, args):
        if name == "get" and not reading.is_set():
            reading.set()
            if not release.wait(6):
                expired.set()
        return command(name, args)

    player.command = blocked
    try:
        assert reading.wait(10), "No periodic queue read"
        keys("DPAD_CENTER")
        player.jump(3, elapsed=22)
    finally:
        release.set()
        player.command = command
    assert wait_for("NOW PLAYING", "Levitating", exact=("8 songs",)) == "Pause"
    assert not expired.is_set() and player.playing and player.index == 3
    assert [name for name, _ in player.writes] == ["pause", "play"]
    print("PASS a queued pause cannot stop a different track", flush=True)

    # The server accepts Pause, but the player keeps playing indefinitely.
    # A second press must still be ignored after fast checks give way to
    # full queue snapshots, until the 12-second confirmation window expires.
    previous = list(player.writes)
    pause = ("pause", {"queue_id": player.queue_id})
    accepted = None
    reads = 0
    snapshots = []
    polling, resumed = Event(), Event()

    def ignored_pause(name, args):
        nonlocal accepted, reads
        if name == "pause":
            with player.lock:
                player.writes.append((name, dict(args)))
            if accepted is None:
                accepted = time.monotonic()
            return None
        result = command(name, args)
        if accepted is not None:
            if name == "get":
                reads += 1
            elif name == "items" and args.get("limit") == 4:
                # Only a full board snapshot requests the four display rows.
                snapshots.append((reads, time.monotonic() - accepted))
                polling.set()
                if snapshots[-1][1] >= 15.5:
                    resumed.set()
        return result

    player.command = ignored_pause
    try:
        keys("DPAD_CENTER")
        assert polling.wait(9), "No full queue poll after fast checks"
        assert wait_for("PAUSING", "Levitating", timeout=4) == "Pause"
        keys("DPAD_CENTER")
        assert time.monotonic() - accepted < 12, "Duplicate press missed the confirmation window"
        assert resumed.wait(max(0, accepted + 18 - time.monotonic())), (reads, snapshots)
        # Each full snapshot includes its own get after the fast checks.
        fast = snapshots[0][0] - 1
        assert 3 <= fast <= 7 and len(snapshots) >= 3, snapshots
        assert all(count == fast + i for i, (count, _) in enumerate(snapshots, 1)), snapshots
        assert snapshots[-1][1] - snapshots[-2][1] >= 3.5, snapshots
        assert wait_for("NOW PLAYING", "Levitating", exact=("8 songs",)) == "Pause"
        assert player.playing and player.index == 3
        assert player.writes == previous + [pause], player.writes
    finally:
        player.command = command

    keys("DPAD_CENTER")
    assert wait_for("PAUSED", "Levitating") == "Play"
    assert not player.playing and player.index == 3
    assert player.writes == previous + [pause, pause], player.writes
    print(f"PASS ignored pause timed out after {fast} checks / polling resumed / fresh pause worked", flush=True)

    # The stick took about ten seconds to start from idle. Model an accepted
    # Play with a lost reply and stale state extending past the fast checks.
    before = command("get", {})
    previous = list(player.writes)
    started, release, stale = Event(), Event(), Event()
    reported_at = None
    server.fixture.fail_after_play = True

    def slow_play(name, args):
        nonlocal reported_at
        result = command(name, args)
        if name == "play" and reported_at is None:
            started.set()
            release.wait(7)
            reported_at = time.monotonic() + 10
        if name == "get" and reported_at and time.monotonic() < reported_at:
            stale.set()
            return before
        return result

    player.command = slow_play
    try:
        keys("DPAD_CENTER")
        assert started.wait(6)
        assert wait_for("STARTING", "Levitating", timeout=5) == "Play"
        release.set()
        assert stale.wait(5) and not server.fixture.fail_after_play
        time.sleep(4)
        assert wait_for("STARTING", "Levitating", timeout=4) == "Play"
        keys("DPAD_CENTER")
        assert time.monotonic() < reported_at, "Missed the delayed startup"
        assert wait_for("NOW PLAYING", "Levitating", timeout=12) == "Pause"
        assert time.monotonic() >= reported_at and player.playing
        assert player.writes == previous + [("play", {"queue_id": player.queue_id})], player.writes
        print("PASS immediate feedback / lost Play reply / ten stale seconds / one write", flush=True)
    finally:
        release.set()
        player.command = command

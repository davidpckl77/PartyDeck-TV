"""Exercise the board's clock without changing tracks or sending transport commands."""
import subprocess
import time
from pathlib import Path
from threading import Event


def verify(server, keys, wait_for, restart, capture, *, java="java"):
    player = server.fixture.playback
    current = player.items[2]
    keys("DPAD_DOWN")
    shots = []

    def paused(name, elapsed, duration, clock, length=None, absent=()):
        with player.lock:
            player.playing = False
            player.elapsed = elapsed
            current["duration"] = duration
        labels = ("Elapsed " + clock,) + ((length,) if length else ())
        assert wait_for("PAUSED", "Midnight City", exact=labels, absent=absent,
                        timeout=20) == "View queue"
        shots.append(capture("clock-" + name))

    paused("before", 59, 120, "0:59", "2:00")
    paused("minute", 60, 120, "1:00", "2:00")
    time.sleep(2.1)
    shots.append(capture("clock-frozen"))
    paused("corrected", 60, 240, "1:00", "4:00")
    # Legacy uiautomator can replace the dashes of the unknown length with '?'.
    paused("unknown", 60, -1, "1:00", absent=("4:00",))
    paused("long", 3599, 7200, "59:59", "2:00:00")
    paused("hour", 3600, 7200, "1:00:00", "2:00:00")
    paused("back", 59, 120, "0:59", "2:00")

    player.jump(2, elapsed=12)
    assert wait_for("NOW PLAYING", "Midnight City", timeout=20) == "View queue"
    # Hold one refresh while taking two screenshots. Only the local clock
    # can advance the digits and fill during this interval.
    command = player.command
    waiting, release, expired = Event(), Event(), Event()

    def slow_poll(name, args):
        if name == "get":
            waiting.set()
            if not release.wait(6):  # Stay below the client's eight-second timeout.
                expired.set()
        return command(name, args)

    player.command = slow_poll
    try:
        assert waiting.wait(12), "No queue poll during playback"
        shots.append(capture("clock-playing"))
        time.sleep(2.1)
        shots.append(capture("clock-advanced"))
        assert not expired.is_set(), "Screenshots took longer than the held poll"
    finally:
        player.command = command
        release.set()

    assert wait_for("NOW PLAYING", "Midnight City") == "View queue"
    assert player.index == 2 and player.playing and not player.writes
    checker = Path(__file__).with_name("CheckClock.java")
    subprocess.run([java, str(checker), *map(str, shots)], check=True, timeout=35)
    print("PASS elapsed descriptions, focus and queue preserved across clock changes", flush=True)

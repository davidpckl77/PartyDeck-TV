"""Fault injection for the Android TV emulator, on the loopback fixture only."""
import time
from threading import Event

from mock_ma import Fixture, Handler


class Interruptions(Handler):
    """Schedule a competing action precisely at an API boundary."""

    def dispatch(self, body):
        f = self.server.fixture
        command = body.get("command")
        if self.path == "/api" and isinstance(f, Faults):
            if command == "party/player" and f.outage:
                return self.send_json({"error": "Service unavailable"}, 503)
            if command == "player_queues/get" and f.lock_next:
                f.lock_next = False
                with f.playback.lock:
                    f.playback.buffered = True
            if command == "music/tracks/library_items" and f.delay:
                f.delay = False
                f.reading.set()
                if not f.release.wait(timeout=7):
                    f.timeout = True
            if command == "player_queues/play_media" and f.before_enqueue:
                action, f.before_enqueue = f.before_enqueue, None
                action(body["args"])
        return super().dispatch(body)


class Faults(Fixture):
    def __init__(self):
        super().__init__("autopilot")
        self.reading, self.release = Event(), Event()
        self.outage = self.delay = self.timeout = False
        self.before_enqueue = None
        self.lock_next = False


def verify(server, keys, wait_for, restart, capture):
    def menu(*labels):
        keys("DPAD_UP", "DPAD_CENTER", "DPAD_UP", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
        assert wait_for("View history", *labels) == "Social"

    def eventual(predicate, description, timeout=25):
        deadline = time.monotonic() + timeout
        while not predicate():
            if time.monotonic() > deadline:
                raise AssertionError(description)
            time.sleep(.2)

    f = Faults()
    p = f.playback
    p.short_queue(dynamic=True, remaining=12, duration=240)
    p.buffered = True
    original = [r["queue_item_id"] for r in p.items]
    arrivals = []

    def race(args):
        assert args["option"] == "next" and len(args["media"]) == 1
        arrivals.append(p.inject_guest("Last moment request"))
        arrivals.append(p.inject_guest("Last moment boost", boosted=True))

    f.before_enqueue = race
    server.fixture = f
    wait_for("12 songs", "Catalog Song 184")
    menu("Endless Mix", "Start AutoPilot")
    keys("DPAD_CENTER", "DPAD_CENTER")
    wait_for("AutoPilot · Social", "15 songs", timeout=35)
    time.sleep(6)
    with p.lock:
        items = list(p.items)
        writes = list(p.writes)
    assert p.index == 0 and p.buffered
    assert len(arrivals) == 2 and writes[0][0] == "play_media"
    assert [r["queue_item_id"] for r in items[:2] + items[5:]] == original
    print("Observed after buffer:", [r["media_item"]["name"] for r in items[2:5]], flush=True)
    assert items[2:4] == arrivals[::-1], "An AutoPilot pick jumped ahead of guests during Next"
    assert items[4]["media_item"]["uri"] == writes[0][1]["media"][0]
    assert len(writes) == 2 and writes[1][0] == "move_item"
    assert writes[1][1]["queue_item_id"] == items[4]["queue_item_id"]
    wait_for("Last moment boost", "Last moment request", "15 songs")
    capture("guests-first")
    print("PASS concurrent boost and request / protected buffer / moved only the AutoPilot pick", flush=True)

    # Pause before resetting the fixture. Cancel while the catalog is loading.
    p.short_queue(dynamic=True, remaining=10, duration=240, playing=False, start=345)
    wait_for("PAUSED", "Catalog Song 346", "10 songs")
    menu("Endless Mix", "Apply mode")
    f.delay = True
    p.jump(0)
    try:
        assert f.reading.wait(timeout=18), "No catalog read to interrupt"
        keys("DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER")
    finally:
        f.release.set()
    wait_for("Endless Mix", "NOW PLAYING", "10 songs")
    time.sleep(6)
    assert not f.timeout and p.writes == writes, "Old mode refilled after handoff"
    print("PASS handoff to Endless Mix during a slow catalog read / no stale writes", flush=True)

    # Lose the connection, then recover without re-authentication or extra songs.
    f.outage = True
    wait_for("Waiting for the party", "HTTP 503", timeout=20)
    f.outage = False
    wait_for("Endless Mix", "10 songs", "Catalog Song 346", timeout=25)
    assert f.signed_in and p.writes == writes
    print("PASS 503 outage / automatic reconnect / mode and queue unchanged", flush=True)

    # A user can change queues from their phone with the confirmation still open.
    p.short_queue(remaining=7, duration=240, start=400)
    wait_for("History only", "7 songs", "Catalog Song 401")
    keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
    wait_for("Add a playlist", "After Hours")
    keys("DPAD_CENTER")
    assert wait_for("Add to the party queue?") == "Add playlist"
    p.short_queue(dynamic=True, remaining=7, duration=240, start=425)
    keys("DPAD_CENTER")
    wait_for("Catalog Song 426", "Endless Mix")
    assert p.writes == writes, "Stale playlist confirmation wrote to a different mix"
    print("PASS replacing the queue during confirmation invalidates the old action", flush=True)

    if restart is None:
        return
    # Terminate after a write succeeds but before its confirmation poll.
    p.short_queue(remaining=2, duration=240, start=600)
    wait_for("History only", "2 songs", "Catalog Song 601")
    menu("History only")
    keys("DPAD_CENTER", "DPAD_CENTER")
    eventual(lambda: len(p.writes) > len(writes), "Missing refill")
    restart()
    wait_for("AutoPilot · Check queue", "12 songs")
    capture("check-queue")
    assert len(p.writes) == len(writes)+1 and p.writes[-1][1]["option"] == "add"
    p.jump(len(p.items)-2)
    wait_for("AutoPilot · Check queue", exact=("1 song",))
    time.sleep(7)
    assert len(p.writes) == len(writes)+1
    menu("Apply mode")
    keys("DPAD_CENTER", "DPAD_CENTER")
    assert wait_for("Check the queue first", "Start again") == "Cancel"
    keys("DPAD_RIGHT", "DPAD_CENTER")
    wait_for("AutoPilot · Social", "11 songs", timeout=35)
    assert len(p.writes) == len(writes)+2
    assert set(p.writes[-1][1]["media"]).isdisjoint(p.writes[-2][1]["media"])
    print("PASS cold interruption / visible warning / no blind retry / fresh picks on restart", flush=True)

    # Move a request past the regular 64-row protection window. It still
    # counts when AutoPilot samples the entire queue before planning NEXT.
    before = len(p.writes)
    p.short_queue(dynamic=True, remaining=80, duration=240, start=290)
    with p.lock:
        p.items[75]["extra_attributes"]["party_guest"] = True
    wait_for("Endless Mix", "80 songs")
    menu("Start AutoPilot")
    keys("DPAD_CENTER", "DPAD_CENTER")
    wait_for("AutoPilot · Social", "80 songs")
    menu("Apply mode")
    wait_for("Guest requests play first", timeout=35)
    assert len(p.writes) == before
    print("PASS no background insertion over a guest 75 places away", flush=True)

    # Simulate a speaker locking the newly inserted track immediately.
    # The race is now impossible to fix safely. Never move locked audio.
    def buffered_race(args):
        assert args["option"] == "next"
        p.inject_guest("Buffer race", boosted=True)
        f.lock_next = True

    f.before_enqueue = buffered_race
    p.short_queue(dynamic=True, remaining=12, duration=240, start=380)
    keys("DPAD_CENTER", "DPAD_CENTER")
    wait_for("AutoPilot · Check queue", "Buffer race", "14 songs", timeout=35)
    time.sleep(6)
    assert p.buffered and p.last_locked_index == 1 and p.index == 0
    assert len(p.writes) == before + 1 and p.writes[-1][0] == "play_media"
    assert p.items[2]["media_item"]["name"] == "Buffer race"
    print("PASS locked track retained / guest next after buffer / automatic writes paused", flush=True)

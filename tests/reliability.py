"""Replay interrupted reads, late phone edits and delayed remotes on loopback."""
import time
from threading import Event

from mock_ma import Fixture, Handler

UP, DOWN, RIGHT, OK = "DPAD_UP", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER"


def menu(keys, wait_for):
    keys(UP, OK, UP, RIGHT, RIGHT, OK)
    assert wait_for("Start fresh", "View history") == "Social"


def identities(rows):
    return [row["queue_item_id"] for row in rows]


class Network(Handler):
    """Faults are armed for one test server and a precise command boundary."""

    def dispatch(self, body):
        self.command_name = body.get("command")
        self.args = body.get("args") or {}
        server = self.server
        if self.path == "/api" and self.command_name == "player_queues/items":
            # A four-row ordinary queue uses a five-row catalog sample, then
            # rechecks exactly four IDs immediately before the automatic write.
            if (getattr(server, "stall_tail", False) and self.args.get("offset") == 0
                    and self.args.get("limit") == 4):
                server.stall_tail = False
                server.reading.set()
                if not server.release.wait(7):
                    server.timed_out = True
            if self.args.get("offset") == 450 and getattr(server, "remaining_faults", 0):
                server.remaining_faults -= 1
                server.failures += 1
                print("INJECT HTTP 503 on page four after append", flush=True)
                return self.send_json({"error": "Temporary read failure"}, 503)
        if self.command_name == "party/player" and getattr(server, "stall", False):
            server.stall = False
            server.reading.set()
            if not server.release.wait(7):
                server.timed_out = True
        return super().dispatch(body)

    def send_json(self, obj, status=200):
        s = self.server
        if getattr(self, "command_name", None) == "player_queues/move_item" and status == 200:
            if getattr(s, "drop_move", False):
                s.drop_move = False
                return super().send_json({"error": "Lost move reply"}, 503)
        if getattr(self, "command_name", None) == "player_queues/play_media" and status == 200:
            if self.args.get("option") == "add" and getattr(s, "fail_after_append", 0):
                s.remaining_faults, s.fail_after_append = s.fail_after_append, 0
            if self.args.get("option") == "next" and getattr(s, "drop_next", False):
                s.drop_next = False
                return super().send_json({"error": "Lost guest reply"}, 503)
        return super().send_json(obj, status)


def refills(server, keys, wait_for, restart, capture):
    server.fixture = Fixture("fresh")
    p = server.fixture.playback
    original = identities(p.items)
    server.failures = 0
    wait_for("Long Track 504", "NOW PLAYING", exact=("310 songs",))
    menu(keys, wait_for)
    keys(DOWN, RIGHT, RIGHT, RIGHT, OK)
    assert wait_for("306 on standby", "2 requests", "2 boosts", timeout=40) == "Cancel"
    keys(RIGHT, OK)
    wait_for("AutoPilot · Social", "Long Track 504", exact=("320 songs",), timeout=55)
    assert identities(p.items[:504]) == original[:504]
    assert set(original).issubset(identities(p.items))
    initial = identities(p.items)
    before = len(p.writes)
    # Fail the fourth page in the verification scan of the second batch.
    server.fail_after_append = 1
    p.jump(516)
    wait_for("AutoPilot · Social", p.items[516]["media_item"]["name"], exact=("317 songs",), timeout=55)
    assert server.failures == 1 and not server.remaining_faults
    assert identities(p.items[:518] + p.items[528:]) == initial
    assert [a for a, _ in p.writes[before:]] == ["play_media"] + ["move_item"] * 10
    assert p.writes[before][1]["option"] == "add"
    print("PASS fourth page lost after refill / verified all IDs / exactly one append", flush=True)

    # Five old standby songs gain boosts, outside the normal three-row preview.
    # Even a large guest group must play before the first standby song.
    previous = identities(p.items)
    with p.lock:
        for row in p.items[-5:]:
            row["extra_attributes"].update(party_guest=True, party_boosted=True)
    p.jump(526)
    wait_for("AutoPilot · Social", p.items[526]["media_item"]["name"], "Boosted",
             exact=("317 songs",), timeout=55)
    assert identities(p.items[:533]) == previous[:527] + previous[-5:] + [previous[527]]
    assert identities(p.items[543:]) == previous[528:-5]
    assert len(set(identities(p.items))) == len(p.items)
    print("PASS five new boosts near the tail promoted before picks without lost IDs", flush=True)

    # Two consecutive failures must not retry forever or modify the order.
    server.fail_after_append = 2
    before = len(p.writes)
    saved = identities(p.items)
    p.jump(541)
    wait_for("AutoPilot · Check queue", exact=("312 songs",), timeout=55)
    if restart:
        restart()
        wait_for("AutoPilot · Check queue", exact=("312 songs",))
    time.sleep(6)
    assert server.failures == 3 and not server.remaining_faults
    assert identities(p.items[:len(saved)]) == saved
    assert len(p.writes) == before + 1 and p.writes[-1][1]["option"] == "add"
    print("PASS repeated read failure / bounded retry / no moves or duplicate batch after restart", flush=True)


def guests(server, keys, wait_for, restart, capture):
    p = server.fixture.playback

    def delayed_press(*presses, change):
        # Block the periodic poll ahead of the remote command. Change playback
        # on the phone while the TV still displays the old song and state.
        server.reading, server.release = Event(), Event()
        server.timed_out, server.stall = False, True
        assert server.reading.wait(12), "Waiting for the TV to poll"
        try:
            keys(*presses)
            change()
        finally:
            server.release.set()
        assert not server.timed_out

    delayed_press(OK, change=lambda: p.jump(2, elapsed=32, playing=False))
    wait_for("PAUSED", "Midnight City")
    assert not p.writes and not p.playing and p.elapsed == 32
    keys(OK)
    wait_for("NOW PLAYING", "Midnight City")
    assert [name for name, _ in p.writes] == ["play"]
    delayed_press(RIGHT, OK, change=lambda: p.jump(3))
    wait_for("NOW PLAYING", "Levitating", exact=("8 songs",))
    assert p.index == 3 and [name for name, _ in p.writes] == ["play"]
    keys(OK)
    wait_for("Blinding Lights", exact=("7 songs",))
    assert p.index == 4 and [name for name, _ in p.writes] == ["play", "next"]
    print("PASS delayed Pause and Next invalidated / manual Play and Next still work", flush=True)

    # Two phone requests land in the past. A later boost upgrades the existing
    # recovered copy of the second request without copying the song again.
    server.fixture = Fixture("long-queue")
    p = server.fixture.playback
    wait_for("Long Track 504", exact=("310 songs",))
    p.inject_guest("First guest")
    second = p.inject_guest("Second guest")
    wait_for("First guest", "Second guest", exact=("312 songs", "Request"), timeout=22)
    original = identities(p.items[p.index + 1:])
    before = len(p.writes)
    p.inject_guest("Boost for second", boosted=True, uri=second["media_item"]["uri"])
    wait_for("Second guest", "First guest", exact=("312 songs", "Boosted", "Request"), timeout=22)
    assert identities(p.items[p.index + 1:]) == original[1::-1] + original[2:]
    assert [name for name, _ in p.writes[before:]] == ["move_item"]
    if restart:
        restart()
        wait_for("Second guest", "First guest", exact=("312 songs", "Boosted", "Request"))
    print("PASS later boost promoted the original second guest / no duplicate / saved priority", flush=True)

    server.fixture = Fixture("fresh")
    p = server.fixture.playback
    wait_for("Long Track 504", exact=("310 songs",))
    successor = p.items[504]["queue_item_id"]
    server.drop_next = True
    p.inject_guest("Unconfirmed guest", boosted=True)
    wait_for("Unconfirmed guest", exact=("311 songs",), timeout=24)
    assert not server.drop_next and len(p.writes) == 1 and p.writes[0][1]["option"] == "next"
    original = identities(p.items)
    if restart:
        restart()
        wait_for("Unconfirmed guest", exact=("311 songs",))
    menu(keys, wait_for)
    keys(DOWN, RIGHT, RIGHT, RIGHT, OK)
    wait_for("A guest request is still unverified", timeout=26)
    keys("BACK", "BACK", "BACK")
    wait_for("Unconfirmed guest")
    # In dynamic mode an untagged copy could otherwise be overtaken by NEXT.
    with p.lock:
        p.is_dynamic = True
        for row in p.items[p.index + 2:]:
            row["extra_attributes"] = {}
    menu(keys, wait_for)
    wait_for("Endless Mix")
    keys(OK, OK)
    wait_for("AutoPilot · Social", "Unconfirmed guest")
    menu(keys, wait_for)
    wait_for("Waiting for an unverified guest request to play")
    keys("BACK", "BACK")
    p.jump(p.index + 1)
    wait_for("Unconfirmed guest", exact=("310 songs",))
    time.sleep(9)
    assert identities(p.items) == original and len(p.writes) == 1
    p.jump(p.index + 1)
    assert p.items[p.index]["queue_item_id"] == successor
    # The previous view also showed 310 remaining with Long Track 505 next.
    # Require the new catalog pick so that stale screen cannot satisfy this.
    wait_for("Long Track 505", "AutoPilot · Social", "Catalog Song", exact=("310 songs",), timeout=40)
    assert len(p.writes) == 2 and p.writes[-1][1]["option"] == "next"
    assert identities(p.items[:p.index + 1] + p.items[p.index + 2:]) == original
    print("PASS lost NEXT reply / priority after restart / dynamic selection resumes after guest", flush=True)


def previews(server, keys, wait_for, restart, capture):
    server.fixture = Fixture("autopilot")
    p = server.fixture.playback
    p.short_queue(remaining=3, duration=240, playing=False)
    wait_for("PAUSED", "Catalog Song 184", exact=("3 songs",))
    menu(keys, wait_for)
    keys(OK, OK)
    wait_for("AutoPilot · Social", "PAUSED")
    menu(keys, wait_for)
    keys(DOWN, RIGHT, RIGHT, RIGHT)
    server.reading, server.release = Event(), Event()
    server.stall_tail, server.timed_out = True, False
    p.jump(0)
    try:
        assert server.reading.wait(35), "Expected an automatic preflight read"
        keys(OK)
        wait_for("Start fresh with AutoPilot?", "Checking the whole queue", timeout=5)
    finally:
        server.release.set()
    assert wait_for("3 on standby", "10 fresh songs", timeout=40) == "Cancel"
    assert not server.timed_out and not p.writes and len(p.items) == 4
    p.jump(0, playing=False)
    keys(OK)
    wait_for("View history", "Apply mode")
    keys("BACK", "BACK")
    wait_for("Catalog Song 184", "PAUSED")
    assert not p.writes
    print("PASS opening Start fresh cancels an automatic refill during its final queue check", flush=True)

    server.fixture = Fixture("fresh")
    p = server.fixture.playback
    p.jump(503, elapsed=22, playing=False)
    original = identities(p.items)
    wait_for("Long Track 504", "PAUSED", exact=("310 songs",))
    menu(keys, wait_for)
    keys(DOWN, RIGHT, RIGHT, RIGHT, OK)
    wait_for("306 on standby", "10 fresh songs", timeout=35)
    server.drop_move = True
    keys(RIGHT, OK)
    wait_for("Check the queue", timeout=35)
    if restart:
        restart()
    else:
        keys("BACK", "BACK", "BACK")
    wait_for("AutoPilot · Check queue", "Long Track 504", "PAUSED", exact=("320 songs",))
    time.sleep(6)
    assert not server.drop_move and not p.playing and p.elapsed == 22
    assert [a for a, _ in p.writes] == ["play_media", "move_item"]
    assert identities(p.items[:814]) == original[:504] + [original[505], original[504]] + original[506:]
    assert len(set(identities(p.items))) == 824
    print("PASS lost first move reply / no retry on restart / all 814 IDs and paused position retained", flush=True)

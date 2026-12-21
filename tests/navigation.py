"""Exercise queue and QR reuse on both layouts via emulator.py --navigation."""
import re
import subprocess
from pathlib import Path
from threading import Event

from mock_ma import Fixture, Handler


class RecoveryNetwork(Handler):
    """Lose one verification read after a successful insertion, never a write."""

    def dispatch(self, body):
        server = self.server
        if getattr(server, "fault", "") == "armed" and body.get("command") == "player_queues/play_media":
            server.fault = "inserted"
        elif getattr(server, "fault", "") == "inserted" and body.get("command") == "party/player":
            server.fault = "fired"
            print("SIMULATED verification read unavailable after Play next", flush=True)
            return self.send_json({"error": "Temporary read failure"}, 503)
        return super().dispatch(body)


class Network(Handler):
    """Delay selected page reads while the remote closes and reopens the queue."""

    def dispatch(self, body):
        args = body.get("args") or {}
        s = self.server
        if (body.get("command") != "player_queues/items" or args.get("limit") != 7
                or not getattr(s, "stall", None) or args.get("offset") != s.stall):
            return super().dispatch(body)
        reading, release, expired, finished = s.reading, s.release, s.expired, s.finished
        reading.set()
        try:
            if not release.wait(7):
                expired.set()
            return super().dispatch(body)
        except (BrokenPipeError, ConnectionResetError):
            pass  # Cancelling an obsolete read is also valid.
        finally:
            finished.set()


def check_awake(shell, expected):
    """Check the foreground activity's actual window, independent of charger settings."""
    dump = shell("dumpsys", "window")
    assert re.search(r"mCurrentFocus=.*app\.partydeck/", dump), "PartyDeck lost focus"
    holders = re.findall(r"\bmHoldScreenWindow=(.*)", dump)
    if holders:
        held = any("app.partydeck/" in holder for holder in holders)
    else:
        # Older Android builds print the layout flags as a hex bitmask.
        window = next(part for part in re.split(r"(?m)^\s*Window #\d+ ", dump)
                      if "app.partydeck/" in part.split("\n", 1)[0])
        flags = re.search(r"\bfl=(?:#|0x)([0-9a-fA-F]+)", window)
        held = bool(int(flags[1], 16) & 0x80) if flags else "KEEP_SCREEN_ON" in window
    assert held == expected, f"Expected PartyDeck screen hold {expected}, got {held}"


def verify(server, keys, wait_for, restart, capture, *, shell, java="java"):
    up, down, left, right, ok = "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "DPAD_CENTER"
    images = []
    rotated = []
    first = server.fixture.playback
    for rack in (False, True):
        layout = "rack" if rack else "full"
        queue = (down,) if rack else (down, ok)
        qr = (ok,) if rack else (down, right, ok)
        invite = "Enlarge guest QR code"
        if rack:
            keys(up, ok)
            assert wait_for("Display", "Back to party") == "Back to party"
            keys(up, *([right] * 5), ok)
            assert wait_for("Automatic", "Full screen", "Final Rack") == "Automatic"
            keys(right, right, ok)
            assert wait_for("Up next", "Scan to add") == invite

        settings = (left, down, right, ok) if rack else (up, ok)
        keys(*settings)
        assert wait_for("Display", "Guest request protection") == "Back to party"
        check_awake(shell, False)
        fixture = Fixture("long-queue")
        player = fixture.playback
        player.jump(505, elapsed=17)
        original = [row["queue_item_id"] for row in player.items]
        server.fixture = fixture
        keys("BACK")
        assert wait_for("NOW PLAYING", "Long Track 506", "308 songs",
                        absent=("Boosted", "Request")) == (invite if rack else "Pause")
        check_awake(shell, True)

        labels = ("Party queue", "Previous page", "Next page")
        current = (*labels, "Long Track 505", "Long Track 510", "Current")
        keys(*queue)
        assert wait_for(*current, absent=("Long Track 511",)) == "Next page"
        check_awake(shell, True)
        server.reading, server.release, server.expired, server.finished = (Event() for _ in range(4))
        server.stall = 510
        try:
            keys(ok)
            assert server.reading.wait(10), "Expected a queue page read at offset 510"
            keys("BACK", *queue)
        finally:
            server.stall = None
            server.release.set()
        assert server.finished.wait(8) and not server.expired.is_set(), "Missed the delayed reply"
        assert wait_for(*current, absent=("Long Track 511",)) == "Next page"
        keys(ok)
        assert wait_for(*labels, "Long Track 511", "Long Track 516",
                        absent=("Long Track 510", "Current")) == "Next page"
        check_awake(shell, True)
        keys(left, ok)
        assert wait_for(*current, absent=("Long Track 511", "Boosted", "Request")) == "Next page"

        # Phone edits keep the same queue length, track IDs and page. A poll must
        # update badges in place without taking focus away from the Back button.
        keys(up)
        with player.lock:
            player.items[506]["extra_attributes"].update(party_guest=True, party_boosted=True)
            player.items[507]["extra_attributes"].update(party_guest=True)
        assert wait_for(*current, "Boosted", "Request", timeout=20) == "Back to party"
        check_awake(shell, True)
        keys("BACK")
        assert wait_for("Long Track 506", "Boosted", "Request") == (invite if rack else "Pause")
        keys(*queue, "BACK", *queue)
        assert wait_for(*current, "Boosted", "Request") == "Next page"
        # The track advances on the same page, but its updated rows are still
        # in flight. Back and reopen must not reuse the previous Current/Boosted.
        server.reading, server.release, server.expired, server.finished = (Event() for _ in range(4))
        server.stall = 504
        try:
            player.jump(506, elapsed=42, playing=False)
            assert server.reading.wait(12), "Expected a live read at offset 504"
            keys("BACK", *queue)
            assert wait_for("Party queue", "Loading", absent=("Boosted", "Current"),
                            timeout=4) == "Back to party"
        finally:
            server.stall = None
            server.release.set()
        assert server.finished.wait(8) and not server.expired.is_set(), "Missed delayed live read"
        assert wait_for(*current, "Request", absent=("Boosted",), timeout=20) == "Next page"
        keys("BACK")
        assert wait_for("Long Track 507", "PAUSED", "307 songs", "Request",
                        absent=("Long Track 506", "Boosted")) == (invite if rack else "Play")
        check_awake(shell, True)
        images.append(capture("navigation-" + layout + "-board"))

        keys(*qr, "BACK", *qr, "BACK", *qr)
        hints = ("Choose an upcoming song to boost it.",) if rack else ("Already queued?", "Already played?")
        assert wait_for("Back to party", "Scan to add a song", *hints, absent=("Up next",)) == "Back to party"
        check_awake(shell, True)
        images.append(capture("navigation-" + layout + "-qr"))
        keys("BACK")
        assert wait_for("Long Track 507", "PAUSED", "Request") == (invite if rack else "Play")
        check_awake(shell, True)
        # Revoke a previously enlarged invite, then issue a different URL
        # with read-only access. A cached code from the first visit must go.
        keys(*qr)
        assert wait_for("Back to party", "Scan to add a song") == "Back to party"
        fixture.scenario = "guest-disabled"
        keys("BACK")
        assert wait_for("Refresh code", absent=("Enlarge QR", "OK to enlarge")) == (
            "Refresh guest QR code" if rack else "Play")
        party = fixture.party

        def read_only(command):
            if command == "party/config":
                return dict(party(command), enable_add_queue=False, enable_boost=False)
            if command == "party/url":
                return "https://party.example.test/guest/?join=NEWCODE789&room=TV%20Lounge#/queue"
            return party(command)

        fixture.party = read_only
        keys(*qr)
        assert wait_for("Scan for queue" if rack else "Scan to see the queue",
                        absent=("Refresh code", "Checking…")) == invite
        keys(ok)
        assert wait_for("Scan to see the queue", "Back to party",
                        absent=("Choose an upcoming song to boost it.", "Already queued?")) == "Back to party"
        rotated.append(capture("navigation-" + layout + "-new-code"))
        fixture.party = party
        fixture.scenario = "long-queue"
        keys("BACK")
        assert wait_for("Long Track 507", "PAUSED", "Scan to add") == (invite if rack else "Play")
        assert not player.writes and not first.writes, (player.writes, first.writes)
        assert [row["queue_item_id"] for row in player.items] == original
        assert player.index == 506 and not player.playing
        print(f"PASS {layout} / screen hold, late read, 814-song paging, live badges and focus", flush=True)

    root = Path(__file__).resolve().parents[1]
    subprocess.run([java, "-cp", str(root / "app/libs/core-3.5.3.jar"),
                    str(root / "tests/CheckQr.java"), *map(str, images), "--rotated", *map(str, rotated)],
                   check=True, timeout=35)
    print("PASS rapid queue and QR reopen / six decoded guest codes / no playback writes", flush=True)

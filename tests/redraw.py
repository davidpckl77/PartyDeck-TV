"""Refresh the existing Android TV board without changing queue item IDs."""
import struct
import subprocess
import time
import zlib
from pathlib import Path
from threading import Event

from mock_ma import Handler, JOIN_URL


def solid_png(rgb):
    """Generate a tiny synthetic image for the fixture's local image proxy."""
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    header = struct.pack(">IIBBBBB", 8, 8, 8, 2, 0, 0, 0)
    scanlines = (b"\0" + bytes(rgb) * 8) * 8
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
            + chunk(b"IDAT", zlib.compress(scanlines)) + chunk(b"IEND", b""))


IMAGES = {key * 64: solid_png(color) for key, color in (
    ("a", (240, 50, 60)), ("b", (35, 65, 230)),
    ("c", (210, 230, 35)), ("d", (170, 40, 230)))}


class RedrawHandler(Handler):
    def do_GET(self):
        path = self.path.partition("?")[0]
        key = path.removeprefix("/imageproxy/")
        if not path.startswith("/imageproxy/") or key not in IMAGES:
            return super().do_GET()
        self.server.image_reads.append(key)
        self.send_response(200)
        self.send_header("Content-Type", "image/png")
        self.send_header("Content-Length", str(len(IMAGES[key])))
        self.end_headers()
        self.wfile.write(IMAGES[key])
        self.server.loaded[key].set()


def verify(server, keys, wait_for, restart, capture, *, java="java"):
    f = server.fixture
    p = f.playback
    server.loaded = {key: Event() for key in IMAGES}
    server.image_reads = []
    ids = [row["queue_item_id"] for row in p.items]
    current, first = p.items[2:4]

    def check_art(name, letters):
        for key in letters:
            assert server.loaded[key * 64].wait(15), "Missing artwork fetch"
        time.sleep(.4)  # Let the UI thread apply the decoded bitmaps.
        return capture(name)

    p.jump(2, elapsed=37, playing=False)
    with p.lock:
        current["image"] = {"proxy_id": "a" * 64}
        first["image"] = {"proxy_id": "b" * 64}
        for row in p.items[4:6]:
            row["extra_attributes"] = {}
    assert wait_for("PAUSED", "Midnight City", exact=("4:03", "Boosted")) == "Play"
    keys("DPAD_DOWN")
    assert wait_for("Levitating") == "View queue"
    old = check_art("redraw-before", "ab")

    # Metadata, duration and seek update in place. No new proxy IDs or song IDs.
    with p.lock:
        current["media_item"].update(name="Revised title", artists=[{"name": "Revised artist"}])
        current["duration"] = 240
        p.elapsed = 121
        first["media_item"].update(name="Revised row", artists=[{"name": "New row artist"}])
        first["duration"] = 123
    assert wait_for("Revised title", "Revised artist", "Revised row", "New row artist",
                    exact=("4:00", "Elapsed 2:01", "2:03", "Boosted"), absent=("Midnight City", "Levitating"),
                    timeout=20) == "View queue"
    print("PASS same IDs / metadata and duration refreshed / D-pad focus retained", flush=True)

    # Change only the images, then only the badge. A title-only cache would miss both.
    with p.lock:
        current["image"]["proxy_id"] = "c" * 64
        first["image"]["proxy_id"] = "d" * 64
    changed = check_art("redraw-after", "cd")
    # Correct only the duration while the elapsed label is unchanged. The
    # progress bar must move and the new denominator must be visible.
    with p.lock:
        current["duration"] = 605
    assert wait_for("Revised title", exact=("Elapsed 2:01", "10:05")) == "View queue"
    corrected = capture("redraw-duration")
    with p.lock:
        current["media_item"]["name"] = "An unusually long title that needs to shrink before it fits"
    assert wait_for("An unusually long title", absent=("Revised title",)) == "View queue"
    with p.lock:
        current["media_item"]["name"] = "Revised title"
    assert wait_for("Revised title", absent=("An unusually long title",)) == "View queue"
    restored = capture("redraw-restored")
    with p.lock:
        first["extra_attributes"]["party_boosted"] = False
    assert wait_for("Revised row", exact=("Request",), absent=("Boosted",)) == "View queue"
    with p.lock:
        first["extra_attributes"] = {}
    assert wait_for("Revised row", absent=("Boosted", "Request")) == "View queue"
    with p.lock:
        tail, p.items = p.items[3:], p.items[:3]
    assert wait_for("No songs lined up", exact=("0 songs",), absent=("Revised row",)) == "View queue"
    with p.lock:
        p.items.extend(tail)
    assert wait_for("Revised row", "Blinding Lights", "Get Lucky", exact=("9 songs",)) == "View queue"
    assert [row["queue_item_id"] for row in p.items] == ids
    assert sorted(server.image_reads) == sorted(IMAGES), "Repeated image fetch during stable polls"
    print("PASS badge-only changes / all rows hidden and restored / one fetch per image", flush=True)

    # Back from Settings forces a new invite. Selecting Refresh code from the
    # unavailable panel renews it on that same board without a minute-long wait.
    keys("DPAD_LEFT", "DPAD_UP", "DPAD_CENTER")
    wait_for("Sign out")
    f.scenario = "guest-disabled"
    keys("BACK")
    assert wait_for("Guest link unavailable", "Refresh code", absent=("Enlarge QR",)) == "Play"
    f.scenario = "rotating-link"
    keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
    assert wait_for("Scan to add a song", "Enlarge QR",
                    absent=("Refresh code",), timeout=20) == "Enlarge guest QR code"
    assert f.invite_number > 0
    refreshed = capture("redraw-invite")
    root = Path(__file__).resolve().parents[1]
    subprocess.run([java, "-cp", str(root / "app/libs/core-3.5.3.jar"),
                    str(root / "tests/CheckRedraw.java"), str(old), str(changed), str(refreshed),
                    JOIN_URL, JOIN_URL + str(f.invite_number), str(corrected), str(restored)],
                   check=True, timeout=35)

    p.jump(2, elapsed=45)
    wait_for("NOW PLAYING", "Revised title")
    p.inject_guest("Brand new guest")
    assert wait_for("Brand new guest", "Guest request", exact=("10 songs", "Request"),
                    timeout=20) == "Enlarge guest QR code"
    p.jump(2, elapsed=47, playing=False)
    assert wait_for("PAUSED", "Brand new guest", absent=("Guest request",),
                    timeout=20) == "Enlarge guest QR code"
    assert not p.writes
    print("PASS guest notice shown and cleared during pause / no queue writes or focus changes", flush=True)

"""Check PartyDeck's independent display modes with the disposable emulator runner."""
import re
import struct
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

from mock_ma import Fixture, TRACKS


def check_bounds(image, hierarchy):
    """Use the same centered 16:9 stage as Final Rack, including on wider emulators."""
    with image.open("rb") as stream:
        width, height = struct.unpack(">II", stream.read(24)[16:24])
    scale = min(width / 1280, height / 720)
    x, y = (width - 1280 * scale) / 2, (height - 720 * scale) / 2
    # Worst-case scorecards end at 401 and the 8-ball rail starts at 904
    # on a 1080p scorer. Leave an extra 24 physical pixels on that stage.
    # Android rounds view margins and sizes separately.
    area = (x + 90 * scale - 1, y + 284 * scale - 1,
            x + 1190 * scale + 1, y + 586 * scale + 1)
    checked = 0
    for node in ET.fromstring(hierarchy).iter("node"):
        if node.get("package") != "app.partydeck":
            continue
        label = node.get("text") or node.get("content-desc")
        if not label and node.get("clickable") != "true" and node.get("class") != "android.widget.ImageView":
            continue
        left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
        assert (area[0] <= left < right <= area[2] and area[1] <= top < bottom <= area[3]), (
            image.name, label or node.get("class"), node.get("bounds"), area)
        checked += 1
    assert checked, "No PartyDeck controls in the hierarchy"
    print(f"PASS {image.stem} / {checked} visible elements inside the scorer margins", flush=True)


def verify(server, keys, wait_for, restart, capture, *, adb, java="java"):
    up, down, left, right, ok = "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "DPAD_CENTER"
    invite = "Enlarge guest QR code"
    names = [row[0] for row in TRACKS]
    player = server.fixture.playback
    original = [item["queue_item_id"] for item in player.items]

    def full_screen():
        # The original 1280x720 board must still use its top and bottom regions.
        raw = adb("exec-out", "cat", "/data/local/tmp/partydeck-test.xml")
        path = capture("rack-full-screen")
        with path.open("rb") as stream:
            width, height = struct.unpack(">II", stream.read(24)[16:24])
        scale = min(width / 1280, height / 720)
        x0, y0 = (width - 1280 * scale) / 2, (height - 720 * scale) / 2
        expected = {"Settings": (1168, 34, 1218, 84),
                    invite: (854, 121, 1218, 669), "View queue": (648, 441, 804, 484)}
        for node in ET.fromstring(raw).iter("node"):
            if node.get("package") != "app.partydeck":
                continue
            label = node.get("content-desc")
            if label in expected:
                actual = list(map(int, re.findall(r"-?\d+", node.get("bounds"))))
                for index, val in enumerate(expected.pop(label)):
                    assert abs(actual[index] - (y0 if index % 2 else x0) - val * scale) <= 2, (label, actual)
        assert not expected, expected
        print("PASS original full-screen settings, QR and queue geometry", flush=True)
        return path

    def screen(name, *labels, focus=None, absent=()):
        selected = wait_for(*labels, absent=absent, timeout=20)
        if focus:
            assert selected == focus, (name, selected, focus)
        # Reuse the hierarchy that satisfied wait_for instead of taking another
        # potentially different UI sample while the queue is being polled.
        xml = adb("exec-out", "cat", "/data/local/tmp/partydeck-test.xml")
        path = capture("rack-" + name)
        check_bounds(path, xml)
        return path

    # Standard display has three upcoming tracks. Opting into the centered
    # board exposes one more without modifying the Music Assistant queue.
    assert wait_for("Up next", *names[2:6], absent=(names[6],)) == "Pause"
    full_screen()
    keys(up, ok)
    assert wait_for("Display", "Back to party") == "Back to party"
    keys(up, *([right] * 5))
    assert wait_for("Display") == "Display"
    keys(ok)
    assert wait_for("Automatic", "Full screen", "Final Rack") == "Automatic"
    keys(right, right, ok)
    small = screen("board", "Up next", *names[2:7], "Scan to add", focus=invite, absent=(names[7],))
    keys(ok)
    large = screen("enlarged", "Scan to add a song", "Back to party", focus="Back to party")
    keys("BACK")
    assert wait_for(*names[2:7]) == invite
    assert not player.writes

    keys(up, left, "BACK")
    assert wait_for("Scan to add", *names[2:7]) == invite
    keys(left, down, ok)
    screen("playlists", "Add a playlist", "After Hours", "Next page")
    keys(ok)
    screen("confirm", "Add to the party queue?", "After Hours", "Cancel")
    keys("BACK")
    wait_for("Add a playlist")
    keys("BACK")
    assert wait_for("Scan to add", *names[2:7]) == invite
    keys(left, down, right, ok)
    screen("settings", "Display", "Back to party", focus="Back to party")
    keys("BACK")
    assert wait_for("Scan to add") == invite
    assert not player.writes

    # Both the hardware media buttons and the D-pad must still work, even
    # when the compact board normally keeps the playback buttons hidden.
    keys("MEDIA_PAUSE")
    assert wait_for("PAUSED", names[2]) == invite
    keys(left)
    screen("controls", names[2], focus="Play")
    keys(right)
    assert wait_for(names[2]) == "Next track"
    keys(left, ok)
    assert wait_for("NOW PLAYING", names[2]) == "Pause"
    keys("BACK")
    assert wait_for(names[2]) == invite
    assert [name for name, _ in player.writes] == ["pause", "play"], player.writes
    assert [item["queue_item_id"] for item in player.items] == original

    keys(down)
    screen("queue", "Party queue", *names[:6], "Current", "Boosted", "Request", "Next page",
           focus="Next page", absent=(names[6],))
    keys(ok)
    screen("queue-last", *names[6:], "Previous page", focus="Previous page", absent=(names[5],))
    keys(ok)
    assert wait_for(names[0], names[5], "Next page") == "Next page"
    keys("BACK")
    assert wait_for(*names[2:7]) == invite
    if restart:
        restart()
        screen("restarted", *names[2:7], "Scan to add", focus=invite)
    assert [name for name, _ in player.writes] == ["pause", "play"]

    # A missing guest link must clear the previous QR, including after zoom.
    keys(ok)
    wait_for("Scan to add a song")
    server.fixture = Fixture("guest-disabled")
    keys("BACK")
    screen("guest-off", "Guest link off", "Enable guest access", "Refresh code",
           focus="Refresh guest QR code", absent=("OK to enlarge",))
    keys(up)
    wait_for("Full screen", "Final Rack")
    server.fixture = Fixture("empty-queue")
    keys("BACK")
    screen("empty", "Ready for music", "No songs lined up", "Scan to add", focus=invite)
    assert not server.fixture.playback.writes

    # Test three-digit row numbers and both pagination directions with the
    # current track on the last row of the 84th page.
    fixture = Fixture("long-queue")
    fixture.playback.jump(503, elapsed=12, playing=False)
    server.fixture = fixture
    assert wait_for("Long Track 504", "Long Track 508", timeout=20) == invite
    keys(down)
    screen("queue-814", "Long Track 499", "Long Track 504", "Current", "Previous page", "Next page",
           focus="Next page")
    keys(up)
    assert wait_for("Long Track 504") == "Back to party"
    keys("BACK", up)
    screen("display", "Full screen", "Final Rack", focus="Final Rack")
    keys(left, ok)
    assert wait_for("Up next", "Long Track 504", "Long Track 507", absent=("Long Track 508",)) == "Play"
    full = full_screen()
    if restart:
        restart()
        assert wait_for("Up next", "Long Track 507", absent=("Long Track 508",)) == "Play"
    assert not fixture.playback.writes
    root = Path(__file__).resolve().parents[1]
    subprocess.run([java, "-cp", str(root / "app/libs/core-3.5.3.jar"),
                    str(root / "tests/CheckQr.java"), str(small), str(large), str(full)],
                   check=True, timeout=35)
    print("PASS display modes / D-pad and media keys / 814-song queue / three decoded guest codes", flush=True)

"""End-to-end test of the APK with a local fake Music Assistant. Requires a clean emulator."""
import argparse
import functools
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from http.server import HTTPServer, ThreadingHTTPServer
from pathlib import Path
from threading import Thread

from mock_ma import Fixture, Handler
import interruptions
import features
import final_rack
import fresh
import reliability
import transport_latency
import render_profile
import redraw
import clock_display

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "app.partydeck"


def check_repeat_window(fixture, selected):
    # Allow for emulator clock skew and time spent in the preview. Look up
    # library dates by title so undated YouTube aliases cannot mask a repeat.
    cutoff = fixture.recent_after
    assert cutoff is not None and abs(time.time() - cutoff - 14 * 86400) < 300, cutoff
    dates = {t["name"]: t["last_played"] for t in fixture.library}
    played = [dates[t["name"]] for t in selected if dates.get(t["name"])]
    assert all(d <= cutoff for d in played)
    assert any(cutoff - 16 * 86400 < d <= cutoff for d in played), "No eligible 14–29 day songs"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial", help="Disposable emulator serial, for example emulator-5554")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--java", default="java")
    checks = parser.add_mutually_exclusive_group()
    checks.add_argument("--sendspin-only", action="store_true", help="Exercise the native player on loopback")
    checks.add_argument("--sendspin-upgrade", type=Path, metavar="APK",
                        help="Upgrade a muted, capped 1.8.1 or 1.9.0 receiver with a pending high level")
    checks.add_argument("--sendspin-unlimited-upgrade", type=Path, metavar="APK",
                        help="Upgrade a previously uncapped 1.8.1 or 1.9.0 receiver")
    parser.add_argument("--saved-level", type=int, choices=range(101), metavar="0-100",
                        help="Previous uncapped player volume for --sendspin-unlimited-upgrade (default 100)")
    checks.add_argument("--sendspin-signal", action="store_true",
                        help="Check a quiet nonzero test signal with a host-audio-disabled API 35 emulator")
    checks.add_argument("--sendspin-reference", action="store_true", help="Receive silent PCM from aiosendspin 14.0.0 on loopback")
    checks.add_argument("--sendspin-reboot", action="store_true", help="Also restart this disposable emulator and check boot reconnect")
    checks.add_argument("--render-profile", choices=("before", "after"), help="Measure rendering with Android gfxinfo")
    checks.add_argument("--focus-profile", type=Path, metavar="APK", help="Measure timed navigation on a local test build")
    checks.add_argument("--clock-profile", type=Path, metavar="APK", help="Measure per-frame playback timings on a local build")
    checks.add_argument("--startup-profile", type=Path, metavar="APK", help="Measure five cold process launches with a saved login")
    checks.add_argument("--clock-only", action="store_true", help="Check elapsed time and progress on screen")
    checks.add_argument("--redraw-only", action="store_true", help="Check visible changes and stable artwork on the TV board")
    checks.add_argument("--interruptions-only", action="store_true", help="Race a request, interrupt a refill and reconnect")
    checks.add_argument("--mix-only", action="store_true", help="Only check Smart Mix and the request playlist")
    checks.add_argument("--pilot-only", action="store_true", help="Only check AutoPilot and listening history")
    checks.add_argument("--features-only", action="store_true", help="Check Deep Search, skip learning and party memory")
    checks.add_argument("--final-rack", action="store_true", help="Check Final Rack spacing, queue, QR, remote and saved display mode")
    checks.add_argument("--navigation", action="store_true", help="Check live queue, QR, wake and stale reads")
    checks.add_argument("--protection-only", action="store_true", help="Check guest recovery while browsing other screens")
    checks.add_argument("--navigation-profile", type=Path, metavar="APK", help="Profile queue and QR transitions in both layouts")
    checks.add_argument("--fresh-only", action="store_true", help="Check Start fresh with an 814-song queue")
    checks.add_argument("--fresh-faults", action="store_true", help="Check a paused queue, buffering and lost write replies")
    checks.add_argument("--resilience", action="store_true", help="Interrupt queue reads and promote late boosts")
    checks.add_argument("--guest-restart", action="store_true", help="Check stale remote commands and lost guest replies")
    checks.add_argument("--transport-only", action="store_true", help="Check delayed player state with duplicate Play and Pause presses")
    checks.add_argument("--preview-races", action="store_true", help="Open a preview mid-refill and interrupt a guest move")
    checks.add_argument("--upgrade-from", type=Path, metavar="APK",
                        help="Check an in-place upgrade from a locally built, same-signature 1.3 or 1.5–1.8 APK")
    args = parser.parse_args()
    if args.saved_level is not None and not args.sendspin_unlimited_upgrade:
        parser.error("--saved-level requires --sendspin-unlimited-upgrade")
    audio_upgrade = args.sendspin_upgrade or args.sendspin_unlimited_upgrade
    audio_test = (args.sendspin_only or args.sendspin_reboot or args.sendspin_reference
                  or audio_upgrade or args.sendspin_signal)
    if not re.fullmatch(r"emulator-\d+", args.serial):
        raise SystemExit("Supply the serial number of a disposable local emulator.")

    def adb(*parts):
        return subprocess.check_output([args.adb, "-s", args.serial, *parts], timeout=35)

    def shell(*parts):
        return adb("shell", *parts).decode("utf-8", errors="replace").strip()

    if shell("getprop", "ro.kernel.qemu") != "1":
        raise SystemExit("Test requires an emulator.")
    if "package:" + PACKAGE in shell("pm", "list", "packages", PACKAGE).splitlines():
        raise SystemExit("PartyDeck is already installed. Use a clean, disposable emulator.")
    sdk = int(shell("getprop", "ro.build.version.sdk"))
    print("Testing", args.serial, "API", sdk, flush=True)
    output = ROOT / ".local" / args.serial
    output.mkdir(parents=True, exist_ok=True)

    def start():
        shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity")

    def keys(*names):
        for name in names:
            shell("input", "keyevent", "KEYCODE_" + name)

    def text(value):
        shell("input", "text", value)

    def capture(name):
        path = output / (name + ".png")
        path.write_bytes(adb("exec-out", "screencap", "-p"))
        return path

    def wait_for(*values, exact=(), absent=(), timeout=12):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            time.sleep(.35)
            report = shell("uiautomator", "dump", "/data/local/tmp/partydeck-test.xml")
            if "dumped to" not in report:
                continue
            try:
                ui = ET.fromstring(adb("exec-out", "cat", "/data/local/tmp/partydeck-test.xml"))
            except ET.ParseError:
                continue
            nodes = [n for n in ui.iter("node") if n.get("package") == PACKAGE]
            labels = [n.get("text", "") for n in nodes]
            # The clock exposes its latest time when accessibility queries it.
            labels.extend(n.get("content-desc") for n in nodes
                          if n.get("content-desc", "").startswith("Elapsed "))
            if sdk == 21:  # Legacy uiautomator replaces non-ASCII separators with '?'.
                labels = [label.replace("AutoPilot ? ", "AutoPilot · ") for label in labels]
            if (all(any(v in label for label in labels) for v in values)
                    and all(label in labels for label in exact)
                    and all(label not in labels for label in absent)):
                print("PASS", " / ".join(values), flush=True)
                return next((n.get("text") or n.get("content-desc") for n in ui.iter("node")
                             if n.get("package")==PACKAGE and n.get("focused")=="true"), None)
        capture("unexpected")
        raise AssertionError(f"Expected {values}, exact {exact}, absent {absent}. Inspect the local unexpected.png.")

    def sign_in(port):
        text("127.0.0.1:" + str(port))
        keys("DPAD_DOWN")
        text("demo")
        keys("DPAD_DOWN")
        text("demo")
        keys("DPAD_DOWN", "DPAD_CENTER")

    def add_playlist():
        keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Add a playlist", "After Hours")
        keys("DPAD_CENTER")
        wait_for("Add to the party queue?")
        keys("DPAD_CENTER")

    def verify_protection(server):
        keys("DPAD_UP", "DPAD_CENTER")
        wait_for("Guest request protection is always on", "Back to party")
        capture("protection-settings")
        fixture = Fixture("long-queue")
        player = fixture.playback
        server.fixture = fixture
        original = list(player.items)
        playing = original[503]
        keys("BACK")
        wait_for("Long Track 504", "310 songs")
        assert not player.writes
        first = player.inject_guest("First Request")
        wait_for("First Request", "Guest request recovered", "311 songs", exact=("Request",))
        assert player.items[500] is first
        assert player.items[player.index] is playing
        assert player.items[player.index + 1] is not first
        # A second arrival and a boost must respect the first recovery even
        # though Music Assistant stripped the copy's original guest flags.
        second = player.inject_guest("Second Request")
        boost = player.inject_guest("Priority Tune", boosted=True)
        wait_for("Priority Tune", "First Request", "Second Request", "313 songs",
                 "2 guest requests recovered", exact=("Boosted", "Request"))
        capture("protection-recovered")
        front = player.index + 1
        recovered = player.items[front:front + 3]
        assert [r["media_item"]["uri"] for r in recovered] == [
            r["media_item"]["uri"] for r in (boost, first, second)]
        assert player.items[500:503] == [boost, second, first]
        assert player.items[player.index] is playing
        assert player.items[front + 3:] == original[504:]
        assert len(player.items) == 820
        assert all(action in ("play_media", "move_item") for action, _ in player.writes)
        assert all(a["option"] == "next" for c, a in player.writes if c == "play_media")
        copies = {row["queue_item_id"] for row in recovered}
        assert all(a["queue_item_id"] in copies for c, a in player.writes if c == "move_item")
        assert any(c == "move_item" for c, _ in player.writes)
        count = len(player.writes)
        if sdk >= 23:
            shell("am", "force-stop", PACKAGE)
            start()
            wait_for("Long Track 504", "Priority Tune", "313 songs", exact=("Boosted", "Request"))
        # A further poll must leave both the originals and copies alone.
        time.sleep(5)
        assert len(player.writes) == count
        print("PASS 814-song queue / #501 bug / boost and request order / no replay", flush=True)
        def while_browsing(buttons, page, title, expected, boosted=False):
            labels = (page, "Back to party") if page == "Scan to add a song" else (page,)
            keys(*buttons, "DPAD_CENTER")
            wait_for(*labels)
            player.inject_guest(title, boosted=boosted)
            deadline = time.monotonic() + 20
            while time.monotonic() < deadline:
                with player.lock:
                    at = player.index + 1
                    names = [item["media_item"]["name"] for item in player.items[at:at + len(expected)]]
                    if names == expected:
                        break
                time.sleep(.2)
            else:
                raise AssertionError(f"Protection on {page}: expected {expected}, got {names}")
            wait_for(*labels)  # No forced navigation during recovery.
            keys("BACK")
            wait_for("Long Track 504", *expected[:3], f"{310 + len(expected)} songs")
            assert player.items[player.index] is playing
            assert player.items[player.index + 1 + len(expected):] == original[504:]
            print("PASS always-on recovery during", page, flush=True)

        order = ["Priority Tune", "First Request", "Second Request", "Third Request"]
        if args.protection_only:
            server.fault = "armed"
            prior_batches = sum(c == "play_media" for c, _ in player.writes)
        while_browsing(["DPAD_UP"], "Guest request protection is always on", "Third Request", order)
        if args.protection_only:
            assert server.fault == "fired"
            assert sum(c == "play_media" for c, _ in player.writes) == prior_batches + 1
            keys("DPAD_DOWN", "DPAD_CENTER")
            wait_for("Party queue", "Priority Tune", "First Request", exact=("Current", "Boosted", "Request"))
            keys("BACK")
            wait_for("Long Track 504", "Priority Tune")
            print("PASS failed verification read / single insert / restored queue badges", flush=True)
        order.insert(1, "Second Boost")
        while_browsing(["DPAD_RIGHT"] * 2, "Add a playlist", "Second Boost", order, True)
        order.append("Fourth Request")
        while_browsing(["DPAD_DOWN"], "Party queue", "Fourth Request", order)
        order.insert(2, "Third Boost")
        while_browsing(["DPAD_RIGHT"] * 3, "Scan to add a song", "Third Boost", order, True)
        assert len(player.items) == 814 + 2 * len(order)
        assert all(action in ("play_media", "move_item") for action, _ in player.writes)

    def switch_tv_token(server):
        # Confirm the existing saved session survived a full app restart.
        shell("am", "force-stop", PACKAGE)
        start()
        wait_for("Midnight City", "9 songs")
        keys("DPAD_UP", "DPAD_CENTER")
        wait_for("Use 365-day token")
        keys("DPAD_RIGHT", "DPAD_CENTER")
        assert wait_for("demo", "Create token") == "Cancel"
        keys("DPAD_CENTER")
        wait_for("Use 365-day token")
        assert not server.tokens and server.fixture.signed_in
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("demo", "Create token")
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("TV token expires", "Sign out")
        assert len(server.tokens) == server.token_creations == 1
        assert not server.fixture.signed_in and not server.fixture.playback.writes
        expiry = next(iter(server.tokens.values()))["expires_at"][:10]
        shell("am", "force-stop", PACKAGE)
        start()
        wait_for("Midnight City", "9 songs")
        keys("DPAD_UP", "DPAD_CENTER")
        wait_for("TV token expires " + expiry, "Back to party")
        assert len(server.tokens) == server.token_creations == 1
        capture("tv-token")
        keys("BACK")
        wait_for("Midnight City", "9 songs")
        print("PASS token confirmation / saved login replacement / old session ended / cold launch", flush=True)

    def verify_smart_mix(server):
        keys("DPAD_UP", "DPAD_CENTER")
        wait_for("Smart Mix", "Save requests")
        # A successful search where every song was played recently needs
        # different guidance from a failed library request or an empty queue.
        recent = server.fixture = Fixture()
        recent.library = [t for t in recent.library if t["last_played"] > time.time() - 13 * 86400]
        assert recent.library
        for number in (8, 9, 10):
            recent.playback.playlists[f"library://playlist/{number}"] = []
        keys("DPAD_UP", "DPAD_CENTER")
        wait_for("All matching songs played in the last 14 days", "playlist", absent=("Add to queue",))
        capture("recent-plays")
        assert not recent.playback.writes
        keys("BACK")
        wait_for("Smart Mix", "Save requests")
        fixture = server.fixture = Fixture("long-queue")
        player = fixture.playback
        original = list(player.items)
        fixture.allow_write = False
        keys("BACK")
        wait_for("Long Track 504", "310 songs")
        keys("DPAD_UP", "DPAD_CENTER", "DPAD_UP", "DPAD_RIGHT", "DPAD_CENTER")
        assert wait_for("PartyDeck Requests", "Start saving") == "Cancel"
        capture("save-requests")
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("needs library write access")
        assert not player.writes and not fixture.request_playlist
        fixture.allow_write = True
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Saving requests", "Smart Mix")
        assert fixture.request_playlist and not fixture.saved_requests
        keys("DPAD_UP", "DPAD_CENTER")
        wait_for("Rediscover", "100 songs", "New mix", "Add to queue")
        capture("rediscover")
        assert not player.writes and not fixture.saved_requests
        keys("DPAD_CENTER")
        wait_for("7 ", "/ 100", "Previous")
        keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
        assert wait_for("Add 100 songs?", "Add songs") == "Cancel"
        assert not player.writes
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Long Track 504", "410 songs")
        assert player.items[:814] == original and player.index == 503
        selected = [t["media_item"] for t in player.items[814:]]
        assert len(selected) == len({t["name"] for t in selected}) == 100
        replay = {t["name"] for t in player.playlists["library://playlist/10"]}
        assert not replay.intersection(t["name"] for t in selected)
        check_repeat_window(fixture, selected)
        assert sum(bool(t.get("last_played")) for t in selected) >= 80
        assert not fixture.saved_requests
        print("PASS 100 unique picks / 814-song queue / 14-day repeat window / explicit append", flush=True)

        player.inject_guest("Archive Test", uri="emby://track/local")
        player.inject_guest("Boost Test", boosted=True)
        wait_for("Boost Test", "Archive Test", "412 songs")
        assert [t["name"] for t in fixture.saved_requests] == ["Archive Test", "Boost Test"]
        if sdk >= 23:
            shell("am", "force-stop", PACKAGE)
            start()
            wait_for("Long Track 504", "412 songs")
        player.inject_guest("Archive Test (2019 Remaster)", uri="ytmusic://track/different")
        wait_for("413 songs")
        assert len(fixture.saved_requests) == 2, "Cross-provider request duplicated"
        fixture.fail_after_save = True
        player.inject_guest("After Restart")
        wait_for("414 songs")
        assert [t["name"] for t in fixture.saved_requests] == ["Archive Test", "Boost Test", "After Restart"]
        assert fixture.save_attempts == 2
        # The server accepted a write but returned an error. Confirm that a
        # later arrival survives the delay and the first write isn't repeated.
        player.inject_guest("Another Song")
        deadline = time.monotonic() + 30
        while len(fixture.saved_requests) < 4 and time.monotonic() < deadline:
            time.sleep(.25)
        assert fixture.save_attempts == 3
        assert [t["name"] for t in fixture.saved_requests][-1] == "Another Song"
        wait_for("415 songs")
        print("PASS lost save acknowledgement / no retry / later request retained", flush=True)
        keys("DPAD_UP", "DPAD_CENTER", "DPAD_UP", "DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Stop saving")
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Save requests", "Back to party")
        player.inject_guest("Opted Out", boosted=True)
        keys("BACK")
        wait_for("416 songs")
        assert len(fixture.saved_requests) == 4 and player.items[player.index] is original[503]
        print("PASS archive opt-in / denied access / boosts / cross-provider duplicate / opt-out", flush=True)
        keys("DPAD_UP", "DPAD_CENTER")
        wait_for("Sign out")
        server.fixture = Fixture()
        keys("BACK")
        wait_for("Midnight City", "9 songs")

    def verify_autopilot(server):
        def menu(*labels, absent=()):
            keys("DPAD_UP", "DPAD_CENTER", "DPAD_UP", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
            return wait_for("AutoPilot", "View history", exact=("Social", "Chill", "Party", "Surprise Me", *labels),
                            absent=absent)

        def lower_row(column):
            keys("DPAD_DOWN", *(["DPAD_RIGHT"] * column), "DPAD_CENTER")

        original = server.fixture
        fixture = Fixture("autopilot")
        p = fixture.playback
        p.short_queue(remaining=1, duration=16, playing=False)
        heard = [r["media_item"]["name"] for r in p.items]
        # Exactly ten tracks heard 15–24 days ago must be eligible. Two aliases
        # of songs heard on this TV must stay out, as must a recent server play.
        eligible = [p.catalog[f"library://track/{10000 + i}"] for i in range(1, 51, 5)]
        recent = p.catalog["library://track/10002"]
        alias = dict(p.catalog["library://track/10184"], favorite=True,
                     last_played=int(time.time()) - 240 * 86400)
        fixture.library = eligible + [alias, recent]
        p.playlists["library://playlist/8"] = [p.catalog["ytmusic://track/song-183"]]
        p.playlists["library://playlist/9"] = []
        fixture.saved_requests.clear()
        server.fixture = fixture
        wait_for("PAUSED", heard[0], exact=("1 song",))
        assert menu("Start AutoPilot", "History only", absent=("Turn off",)) == "Social"
        capture("pilot")
        lower_row(1)
        wait_for("History only", "PAUSED", heard[0])
        assert not p.writes

        # Two real playhead advances, not seeks or inserted history records.
        p.jump(0)
        wait_for("NOW PLAYING", heard[0], exact=("1 song",))
        wait_for("NOW PLAYING", heard[1], exact=("0 songs",), timeout=24)
        wait_for("READY TO PLAY", heard[1], timeout=24)
        assert p.ended and not p.writes
        if sdk >= 23:
            shell("am", "force-stop", PACKAGE)
            start()
            wait_for("History only", "READY TO PLAY", heard[1])
        menu("Turn off")
        lower_row(2)
        wait_for("2 plays", *heard, "Local", "YouTube Music", "Clear history")
        capture("listening-history")
        assert fixture.signed_in and not p.writes
        print("PASS local and YouTube playback / history only / no queue changes", flush=True)

        # A paused queue and a different venue are both ineligible, even at
        # four tracks remaining. Give each a second poll to catch a stray plan.
        p.short_queue(remaining=4, duration=160, start=415, playing=False)
        keys("BACK", "BACK", "BACK")
        wait_for("PAUSED", "Catalog Song 416", exact=("4 songs",))
        assert menu("Turn off") == "Social"
        keys("DPAD_CENTER", "DPAD_CENTER")
        wait_for("AutoPilot · Social", "PAUSED")
        time.sleep(5)
        assert not p.writes, "AutoPilot wrote to a paused queue"
        p.short_queue(remaining=4, duration=160, start=500, queue_id="different-room")
        wait_for("Catalog Song 501", "NOW PLAYING", exact=("4 songs",), timeout=22)
        time.sleep(5)
        assert not p.writes, "AutoPilot followed the server to another venue"

        fixture.fail_after_add = True
        p.short_queue(remaining=4, duration=160, start=415)
        before = list(p.items)
        wait_for("Catalog Song 416", "AutoPilot · Social", exact=("14 songs",), timeout=40)
        time.sleep(5)
        assert not fixture.fail_after_add and len(p.writes) == 1, "Accepted HTTP 503 batch was retried"
        action, request = p.writes[0]
        assert action == "play_media" and request["option"] == "add"
        assert p.index == 0 and p.items[:5] == before
        appended = [row["media_item"] for row in p.items[5:]]
        assert len(appended) == 10 and request["media"] == [t["uri"] for t in appended]
        check_repeat_window(fixture, appended)
        assert set(request["media"]) == {t["uri"] for t in eligible}
        assert not set(heard).intersection(t["name"] for t in appended)
        print("PASS paused / different player / ten fresh tracks / no duplicate after HTTP 503", flush=True)
        menu("Turn off")
        lower_row(4)
        wait_for("Up next", "14 songs", absent=("AutoPilot · Social",))

        # Swap to a full catalog only after stopping the previous mode. A
        # dynamic queue keeps its entire original tail behind one new pick.
        dynamic = Fixture("autopilot")
        p = dynamic.playback
        p.short_queue(dynamic=True, remaining=10, duration=160)
        original_ids = [r["queue_item_id"] for r in p.items]
        server.fixture = dynamic
        wait_for("NOW PLAYING", heard[0], exact=("10 songs",))
        assert menu("Start AutoPilot", "Endless Mix", absent=("Turn off",)) == "Social"
        capture("pilot-endless")
        keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER", "DPAD_CENTER")
        wait_for("AutoPilot · Party", exact=("11 songs",), timeout=35)
        time.sleep(5)
        assert p.index == 0 and len(p.writes) == 1
        action, request = p.writes[0]
        assert action == "play_media" and request["option"] == "next"
        picked = p.items[1]["media_item"]
        assert request["media"] in ([picked["uri"]], picked["uri"])
        assert [r["queue_item_id"] for r in p.items[:1] + p.items[2:]] == original_ids
        menu("Turn off", "Endless Mix")
        lower_row(1)
        wait_for("Endless Mix", "Up next", exact=("11 songs",))
        p.jump(1)
        wait_for("Endless Mix", picked["name"], exact=("10 songs",))
        time.sleep(6)
        assert len(p.writes) == 1, "PartyDeck kept choosing songs in Endless Mix"
        menu("Turn off")
        lower_row(4)
        wait_for("Up next", "10 songs", absent=("Endless Mix", "AutoPilot · Party"))
        # Switching to a saved Endless Mix on a phone also yields selection
        # to Music Assistant. Switch back mid-set with guest requests waiting.
        p.short_queue(remaining=9, duration=180, start=700)
        wait_for("Catalog Song 701", "NOW PLAYING", exact=("9 songs",))
        menu("Start AutoPilot", absent=("Turn off",))
        keys("DPAD_CENTER", "DPAD_CENTER")
        wait_for("AutoPilot · Social", exact=("9 songs",))
        p.short_queue(remaining=813, duration=180, dynamic=True, start=1000)
        p.jump(503)
        wait_for("Endless Mix", "Catalog Song 1504", "310 songs", timeout=25)
        assert len(p.writes)==1
        live = p.items[p.index]
        tail_ids = [r["queue_item_id"] for r in p.items[504:]]
        p.inject_guest("AutoPilot Request")
        p.inject_guest("AutoPilot Boost", boosted=True)
        wait_for("AutoPilot Request", "AutoPilot Boost", "312 songs", timeout=24)
        menu("Endless Mix", "Turn off")
        keys("DPAD_RIGHT", "DPAD_CENTER", "DPAD_CENTER")
        wait_for("AutoPilot · Chill", "312 songs")
        time.sleep(7)
        assert p.items[p.index] is live
        assert [r["media_item"]["name"] for r in p.items[p.index+1:p.index+3]] == [
            "AutoPilot Boost", "AutoPilot Request"]
        assert [r["queue_item_id"] for r in p.items[p.index+3:]] == tail_ids
        p.jump(p.index+2)
        wait_for("AutoPilot · Chill", "311 songs", timeout=40)
        assert p.items[p.index]["media_item"]["name"] == "AutoPilot Request"
        assert [r["queue_item_id"] for r in p.items[p.index+2:]] == tail_ids
        print("PASS 814-track Endless Mix / AutoPilot yields to boost and guest / resumes after both", flush=True)
        with p.lock:
            p.mix_id = "new-mix"
        wait_for("Endless Mix", "311 songs", timeout=20)
        print("PASS selecting another Endless Mix hands control back to Music Assistant", flush=True)
        menu("Turn off")
        lower_row(4)
        wait_for("Up next", "311 songs", absent=("AutoPilot · Chill", "Endless Mix"))
        writes = len(p.writes)
        p.short_queue(remaining=1, duration=160, start=700)
        wait_for("Catalog Song 701", "NOW PLAYING", exact=("1 song",))
        menu("Start AutoPilot", absent=("Turn off",))
        assert len(p.writes) == writes, "Queue changed after turning AutoPilot off"
        lower_row(2)
        wait_for("Listening history", "Clear history")
        keys("DPAD_DOWN", "DPAD_CENTER")
        assert wait_for("Clear listening history?", "Clear history") == "Cancel"
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("0 plays", "No plays yet")
        keys("BACK")
        wait_for("View history")
        original.playback.jump(2, elapsed=74)
        server.fixture = original
        keys("BACK", "BACK")
        assert wait_for("Midnight City", "9 songs", "NOW PLAYING") == "Pause"
        print("PASS one dynamic pick / original tail retained / Endless Mix / turned off", flush=True)

    def verify_upgrade(server):
        previous = shell("dumpsys", "package", PACKAGE)
        social = bool(re.search(r"versionName=1\.[5678]\b", previous))
        switch_tv_token(server)
        keys("DPAD_UP", "DPAD_CENTER")
        if social:
            wait_for("Save requests", "AutoPilot", "Party memory")
        else:
            wait_for("Save requests", absent=("AutoPilot", "Party memory"))
        keys("DPAD_UP", "DPAD_RIGHT", "DPAD_CENTER")
        assert wait_for("PartyDeck Requests", "Start saving") == "Cancel"
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Saving requests", "TV token expires")
        fixture = server.fixture
        destination = fixture.request_playlist["item_id"]
        token = next(iter(server.tokens))
        expiry = server.tokens[token]["expires_at"][:10]
        if social:
            fixture.playback.jump(2, elapsed=32, playing=False)
            keys("BACK")
            wait_for("Midnight City", "PAUSED")
            keys("DPAD_UP", "DPAD_CENTER", "DPAD_UP", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
            if "versionName=1.5-" in previous:
                assert wait_for("Start AutoPilot", absent=("Start fresh",)) == "Social"
            else:
                assert wait_for("Start AutoPilot", "Start fresh") == "Social"
            keys("DPAD_DOWN", "DPAD_CENTER")
            wait_for("AutoPilot · Social", "PAUSED")
        shell("am", "force-stop", PACKAGE)
        if b"Success" not in adb("install", "-r", str(apk)):
            raise AssertionError("Could not install the update with existing app data")
        start()
        wait_for("Midnight City", "9 songs")
        if social:
            wait_for("AutoPilot · Social", "PAUSED", exact=("Elapsed 0:32",))
            assert not fixture.playback.playing and fixture.playback.elapsed == 32
        keys("DPAD_UP", "DPAD_CENTER")
        wait_for("TV token expires " + expiry, "Saving requests", "AutoPilot", "Party memory")
        capture("upgraded")
        assert list(server.tokens) == [token] and server.token_creations == 1
        keys("DPAD_UP", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
        if social:
            wait_for("Deep Search", "Apply mode", "Start fresh", "Turn off")
            fixture.playback.jump(2, elapsed=32)
        else:
            wait_for("Deep Search", "Start AutoPilot", "Start fresh", absent=("Turn off",))
        keys("BACK", "BACK")
        wait_for("Midnight City", "9 songs")
        new = fixture.playback.inject_guest("After update", boosted=True)
        wait_for("After update", "10 songs", timeout=20)
        assert fixture.request_playlist["item_id"] == destination
        assert fixture.saved_requests == [new["media_item"]]
        assert not fixture.playback.writes and not fixture.memory_playlists
        result = "paused Social mode retained" if social else "AutoPilot off"
        print("PASS in-place upgrade / same TV token and playlist / new boost saved / " + result, flush=True)

    apk = ROOT / "build" / "PartyDeck.apk"
    if (args.upgrade_from or args.startup_profile) and sdk < 23:
        raise SystemExit("An upgrade or cold launch test requires saved sign-in on Android 6 or newer.")
    if args.sendspin_signal and sdk != 35:
        raise SystemExit("The signal test requires API 35 AudioFlinger diagnostics.")
    if audio_upgrade and sdk < 23:
        raise SystemExit("Saved player settings require Android 6 or later.")
    target = audio_upgrade or args.upgrade_from or args.focus_profile or args.clock_profile or args.startup_profile or args.navigation_profile or apk
    install = adb("install", str(target.resolve(strict=True)))
    if b"Success" not in install:
        raise RuntimeError(install.decode(errors="replace"))

    # Each dedicated scenario selects its own loopback handler. Custom
    # handlers can deliberately block one request while another completes.
    suites = (
        (args.final_rack, functools.partial(final_rack.verify, adb=adb, java=args.java), Handler),
        (args.transport_only, transport_latency.verify, Handler),
        (args.clock_only, functools.partial(clock_display.verify, java=args.java), Handler),
        (args.redraw_only, functools.partial(redraw.verify, java=args.java), redraw.RedrawHandler),
        (args.resilience, reliability.refills, reliability.Network),
        (args.guest_restart, reliability.guests, reliability.Network),
        (args.preview_races, reliability.previews, reliability.Network),
        (args.interruptions_only, interruptions.verify, interruptions.Interruptions),
        (args.fresh_faults, fresh.faults, Handler),
        (args.fresh_only, fresh.verify, Handler),
        (args.features_only, features.verify, Handler),
    )
    check, handler = next(((test, h) for enabled, test, h in suites if enabled), (None, Handler))
    if args.navigation:
        import navigation
        check = functools.partial(navigation.verify, shell=shell, java=args.java)
        handler = navigation.Network
    if args.protection_only:
        import navigation
        handler = navigation.RecoveryNetwork
    server_class = HTTPServer if handler is Handler else ThreadingHTTPServer
    with server_class(("127.0.0.1", 0), handler) as server:
        server.fixture = Fixture()
        port = server.server_port
        mapping = f"tcp:{port}"
        adb("reverse", "--no-rebind", mapping, mapping)
        Thread(target=server.serve_forever, daemon=True).start()
        try:
            start()
            focused = wait_for("Sign in to Music Assistant")
            capture("sign-in")
            # A touch-capable image can start with no selection. Its first
            # directional key only enters keypad mode. Check where focus went
            # before sending OK, otherwise we may open the soft keyboard.
            if not focused:
                keys("DPAD_RIGHT")
                focused = wait_for("Sign in to Music Assistant")
            if (audio_test or args.final_rack or args.navigation or args.navigation_profile
                    or args.upgrade_from or args.redraw_only or args.transport_only or args.protection_only):
                # These suites use only the loopback server.
                if focused == "Find servers":
                    keys("DPAD_LEFT")
                current = wait_for("Sign in to Music Assistant")
                assert current in ("Server IP or URL", "Local IP address or https://…"), current
            else:
                if focused != "Find servers":  # Touch-capable images can focus the first EditText.
                    keys("DPAD_RIGHT")
                keys("DPAD_CENTER")
                wait_for("Search again", "Enter IP or URL")
                keys("BACK")
            sign_in(port)
            wait_for("Midnight City", "Boosted", "Request", "9 songs")
            if audio_test:
                import sendspin_check
                sendspin_check.verify(server, adb, shell, keys, wait_for, start, capture, sdk,
                                      args.sendspin_reboot, mapping, args.sendspin_reference,
                                      upgrade=apk if audio_upgrade else None,
                                      uncapped_level=((100 if args.saved_level is None else args.saved_level)
                                                      if args.sendspin_unlimited_upgrade else None),
                                      signal=args.sendspin_signal)
                return
            if args.startup_profile:
                render_profile.startup_profile(server, wait_for, shell, PACKAGE, output)
                # Validate both images only after the timing window has closed.
                small = capture("startup-board")
                keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
                wait_for("Back to party", "Scan to add a song")
                large = capture("startup-enlarged")
                subprocess.run([args.java, "-cp", str(ROOT / "app/libs/core-3.5.3.jar"),
                                str(ROOT / "tests/CheckQr.java"), str(small), str(large)],
                               check=True, timeout=35)
                return
            if args.navigation_profile:
                import navigation_perf
                navigation_perf.verify(server, keys, wait_for, shell, PACKAGE, output)
                return
            if args.clock_profile:
                render_profile.clock_profile(server, wait_for, capture, shell, PACKAGE, output)
                return
            if args.render_profile or args.focus_profile:
                render_profile.profile(server, keys, wait_for, capture, shell, PACKAGE, output, args.render_profile)
                return
            if args.upgrade_from:
                verify_upgrade(server)
                return
            if args.protection_only:
                verify_protection(server)
                return
            if check is not None:
                def restart():
                    shell("am", "force-stop", PACKAGE)
                    start()
                check(server, keys, wait_for, restart if sdk >= 23 else None, capture)
                return
            if not args.pilot_only:
                verify_smart_mix(server)
                if args.mix_only:
                    return
            verify_autopilot(server)
            if args.pilot_only:
                return
            if sdk >= 23:
                switch_tv_token(server)
            small = capture("party")
            keys("DPAD_CENTER")
            wait_for("PAUSED")
            keys("DPAD_RIGHT", "DPAD_CENTER")
            wait_for("8 songs", "NOW PLAYING")
            # Music Assistant may restart first if the emulator was slow.
            keys("DPAD_LEFT", "DPAD_LEFT", "DPAD_CENTER")
            time.sleep(.5)
            if server.fixture.playback.index == 3:
                keys("DPAD_CENTER")
            wait_for("Midnight City", "9 songs")
            keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
            wait_for("Scan to add a song", "Back to party", "Already queued?", "Already played?")
            large = capture("enlarged")
            subprocess.run([args.java, "-cp", str(ROOT / "app/libs/core-3.5.3.jar"),
                            str(ROOT / "tests/CheckQr.java"), str(small), str(large)], check=True)
            keys("BACK")
            before = list(server.fixture.playback.items)
            add_playlist()
            wait_for("12 songs", "Midnight City")
            assert server.fixture.playback.items[:len(before)] == before
            keys("DPAD_DOWN", "DPAD_CENTER")
            wait_for("Party queue", "Current", "Next page")
            keys("DPAD_CENTER")
            wait_for("Previous page", "Next page")
            keys("BACK")
            wait_for("12 songs")
            verify_protection(server)
            # Change the fixture, then force a configuration refresh through the UI.
            for mode, expected in (("guest-disabled", "Guest link unavailable"),
                                   ("empty-queue", "Ready for music")):
                keys("DPAD_UP", "DPAD_CENTER")
                wait_for("Sign out")
                server.fixture = Fixture(mode)
                keys("BACK")
                wait_for(expected)
            add_playlist()
            wait_for("3 songs", "Press play")
            keys("DPAD_CENTER")
            wait_for("NOW PLAYING", "2 songs")
            if sdk >= 23:
                shell("am", "force-stop", PACKAGE)
                start()
                wait_for("NOW PLAYING", "2 songs")
            keys("DPAD_UP", "DPAD_CENTER")
            wait_for("Sign out")
            server.fixture = Fixture("no-player")
            keys("BACK")
            wait_for("Choose a Party player")
            server.fixture = Fixture("party-disabled")
            keys("DPAD_CENTER")
            wait_for("Enable Party")
            server.fixture = Fixture("unauthorized")
            keys("DPAD_CENTER")
            wait_for("Session expired")
            server.fixture = Fixture("normal")
            # Expiry opens the same login method. Only the legacy emulator
            # is still using a password here.
            if sdk < 23:
                keys("DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER")
            wait_for("Connect with a token")
            text("demo-token")
            keys("DPAD_DOWN", "DPAD_CENTER")
            wait_for("Midnight City", "9 songs")
            print("PASS all emulator checks on API", sdk, flush=True)
        finally:
            server.shutdown()
            adb("reverse", "--remove", mapping)
            shell("am", "force-stop", PACKAGE)


if __name__ == "__main__":
    main()

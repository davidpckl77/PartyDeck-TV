"""Measure queue and QR transitions with emulator.py --navigation-profile APK.

Only the disposable emulator harness installs an APK or sends keys. It signs in
to the loopback fixture before calling verify. Use the same emulator image and
resolution for both APKs. All times below are Android renderer times, measured
from the first new intended vsync, not host key injection or accessibility time.
"""
import json
import re
from statistics import median
import time

from mock_ma import Fixture
from render_profile import counter, frame_rows


def transition(before, after):
    assert counter(before, "Stats since") == counter(after, "Stats since"), "Renderer restarted"
    frames = counter(after, "Total frames rendered") - counter(before, "Total frames rendered")
    late = counter(after, "Janky frames") - counter(before, "Janky frames")
    assert 0 <= late <= frames and frames > 0, (frames, late)
    baseline = frame_rows(before)
    assert baseline, "No baseline frame records"
    cutoff = max(baseline)
    recent = [r for t, r in sorted(frame_rows(after).items()) if t > cutoff]
    rows = [r for r in recent if not r["Flags"]]
    assert rows, ("No new frame timestamps", cutoff, [r["Flags"] for r in recent])
    start = rows[0]["IntendedVsync"]
    end = max(r["FrameCompleted"] for r in rows)
    assert all(0 < r["IntendedVsync"] <= r["FrameCompleted"] < 2**63 - 1 for r in rows)
    return dict(frames=frames, late=late, timed=len(rows),
                first_ms=round((rows[0]["FrameCompleted"] - start) / 1e6, 2),
                last_ms=round((end - start) / 1e6, 2),
                draw_ms=round(sum(r["SyncQueued"] - r["DrawStart"] for r in rows) / 1e6, 2))


def verify(server, keys, wait_for, shell, package, output, rounds=4):
    """One first visit and three repeat visits per screen, with the clock paused."""
    if shell("getprop", "ro.kernel.qemu") != "1" or server.server_address[0] != "127.0.0.1":
        raise SystemExit("Navigation profiling requires the disposable loopback emulator harness.")
    sdk = int(shell("getprop", "ro.build.version.sdk"))
    if sdk < 23 or rounds < 2:
        raise SystemExit("Use Android API 23+ and at least two visits per screen.")
    version = re.search(r"versionName=([\w.-]+)", shell("dumpsys", "package", package))[1]
    result = dict(version=version, sdk=sdk, resolution=shell("wm", "size"), samples=[], summary={})
    fixture = Fixture("long-queue")
    player = fixture.playback
    player.jump(503, elapsed=45, playing=False)
    reads = []
    command = player.command

    def count_reads(name, args):
        if name == "items":
            reads.append(time.monotonic())
        return command(name, args)

    player.command = count_reads
    server.fixture = fixture
    home = ("Up next", "Long Track 504", "Long Track 507")
    invite = "Enlarge guest QR code"
    up, down, right, ok = "DPAD_UP", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER"
    assert wait_for(*home, "PAUSED", timeout=22) == "Play"

    def graphics():
        return shell("dumpsys", "gfxinfo", package, "framestats")

    def measure(action, key, expected_focus, *labels):
        before = graphics()
        initial = len(reads)
        keys(key)
        # Capture secondary frames (queue rows, QR bitmap, return-to-board)
        # in a bounded window. The synthetic paused clock adds no ticks.
        time.sleep(.55)
        sample = transition(before, graphics())
        sample.update(layout=layout, visit=visit, action=action, item_reads=len(reads) - initial)
        result["samples"].append(sample)
        # Check every path on first visit, then verify the end of every loop.
        # Never include a UI hierarchy query in a timing window.
        if visit == 1 or action == "qr_back":
            focused = wait_for(*labels)
            assert focused == expected_focus, (layout, visit, action, focused)
        assert not player.writes, "Unexpected player command during navigation"

    for layout in ("full", "rack"):
        rack = layout == "rack"
        if rack:
            keys(up, ok)
            assert wait_for("Display", "Back to party") == "Back to party"
            keys(up, *([right] * 5), ok)
            # Benchmark a 1.8 APK as well as the new three-choice display menu.
            selected = wait_for("Full screen", "Final Rack")
            assert selected in ("Automatic", "Full screen"), selected
            if selected == "Automatic":
                keys(right)
            keys(right, ok)
            assert wait_for(*home, "Long Track 508") == invite
        focus = invite if rack else "Play"
        for visit in range(1, rounds + 1):
            if not rack:
                keys(down)
                time.sleep(.25)  # Exclude the D-pad focus highlight.
            measure("queue", down if rack else ok, "Next page",
                    "Party queue", "Long Track 499", "Long Track 504", "Current")
            measure("queue_back", "BACK", focus, *home)
            if not rack:
                keys(down, right)
                time.sleep(.25)
            measure("qr", ok, "Back to party", "Scan to add a song")
            measure("qr_back", "BACK", focus, *home)

        for action in ("queue", "queue_back", "qr", "qr_back"):
            samples = [s for s in result["samples"] if s["layout"] == layout and s["action"] == action]
            repeats = samples[1:]
            totals = {k: sum(s[k] for s in samples) for k in ("frames", "late", "item_reads")}
            totals["first_visit_last_ms"] = samples[0]["last_ms"]
            for k in ("first_ms", "last_ms", "draw_ms", "frames"):
                totals["repeat_median_" + k] = round(median(s[k] for s in repeats), 2)
            result["summary"][layout + "_" + action] = totals
            print("NAV", version, layout, action, totals, flush=True)

    assert not player.writes and not player.playing and player.index == 503
    path = output / f"navigation-{version}-{time.time_ns()}.json"
    path.write_text(json.dumps(result, indent=2), encoding="utf-8")
    print("PASS both layouts, 814 tracks, no playback writes", path, flush=True)

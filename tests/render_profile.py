"""Compare actual Android frame counters on one disposable emulator."""
import json
import re
import statistics
import time


def counter(text, key):
    match = re.search("^" + re.escape(key) + r":\s*(\d+)", text, re.M)
    if not match:
        raise AssertionError(f"Missing Android graphics counter {key}")
    return int(match[1])


def profile(server, keys, wait_for, capture, shell, package, output, label):
    def counters():
        stats = shell("dumpsys", "gfxinfo", package)
        return (counter(stats, "Stats since"), counter(stats, "Total frames rendered"),
                counter(stats, "Janky frames"))

    p = server.fixture.playback
    version = re.search(r"versionName=([\w.-]+)", shell("dumpsys", "package", package)).group(1)
    timed = label is None
    if timed:
        label = "focus-" + version
    result = {"version": version, "sdk": shell("getprop", "ro.build.version.sdk"),
              "resolution": shell("wm", "size"), "windows": {}}
    polls = []
    command = p.command

    def observed(name, args):
        if name == "get":
            polls.append(time.monotonic())
        return command(name, args)

    def sample(name, activity):
        first = counters()
        at = time.monotonic()
        activity()
        end = time.monotonic()
        last = counters()
        assert first[0] == last[0], "Graphics counters reset mid-window"
        events = [t for t in polls if at <= t <= end]
        gaps = [b - a for a, b in zip(events, events[1:])]
        assert len(events) >= 2 and not p.writes, "Expected active reads and no queue writes"
        frames, late = last[1] - first[1], last[2] - first[2]
        assert 0 <= late <= frames and (name == "idle" or frames > 0), "Invalid renderer counters"
        result["windows"][name] = {
            "seconds": round(end - at, 2), "frames": frames, "late": late,
            "polls": len(events), "median_poll_seconds": round(statistics.median(gaps), 3),
            "max_poll_seconds": round(max(gaps), 3)}
        (output / f"render-{label}.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
        print("PROFILE", version, name, result["windows"][name], flush=True)

    def trips():
        for _ in range(10):
            keys("DPAD_DOWN")
            assert wait_for("NOW PLAYING") == "View queue"
            keys("DPAD_LEFT")
            assert wait_for("NOW PLAYING") == "Pause"

    def timed_trips():
        # UI hierarchy dumps can take different amounts of time between
        # builds. Keep these presses on a fixed schedule without dumping.
        start = time.monotonic()
        for i in range(20):
            due = start + 1 + 1.4 * i
            time.sleep(max(0, due - time.monotonic()))
            assert time.monotonic() - due < .2, "Host could not keep up with the remote"
            keys("DPAD_DOWN" if i % 2 == 0 else "DPAD_LEFT")
        time.sleep(max(0, start + 30 - time.monotonic()))

    p.command = observed
    p.jump(2, elapsed=16)
    time.sleep(5)
    assert wait_for("NOW PLAYING", "Midnight City") == "Pause"
    if timed:
        sample("timed_navigation", timed_trips)
        assert wait_for("NOW PLAYING", "Midnight City") == "Pause"
        print("PASS timed focus round trips with no transport commands", flush=True)
        return
    sample("playback", lambda: time.sleep(30))
    sample("navigation", trips)
    assert p.playing and p.index == 2
    p.jump(2, elapsed=45, playing=False)
    with p.lock:
        p.ended = True
    assert wait_for("READY TO PLAY", "Midnight City", exact=("Elapsed 0:45",)) == "Play"
    time.sleep(2)
    capture("render-" + label)
    sample("idle", lambda: time.sleep(60))
    assert wait_for("READY TO PLAY", "Midnight City", exact=("Elapsed 0:45",)) == "Play"
    assert not p.writes and p.index == 2
    print("PASS three rendering windows and ten remote focus round trips", flush=True)


def frame_rows(dump):
    """Read all windows, using field names because Android versions differ."""
    header = None
    rows = {}
    for line in dump.splitlines():
        fields = line.strip().rstrip(",").split(",")
        # Current Android images insert FrameTimelineVsyncId before IntendedVsync.
        if fields[0] == "Flags" and "IntendedVsync" in fields:
            header = fields
        elif header and len(fields) == len(header) and fields[0].isdigit():
            row = dict(zip(header, map(int, fields)))
            rows[row["IntendedVsync"]] = row
    return rows


def startup_profile(server, wait_for, shell, package, output):
    """Measure cold launches on the same paused fixture without a ticking clock."""
    version = re.search(r"versionName=([\w.-]+)", shell("dumpsys", "package", package))[1]
    player = server.fixture.playback
    player.jump(2, elapsed=45, playing=False)
    windows = []
    for _ in range(5):
        # Some images accumulate package counters across process restarts.
        # Keep only this process's frame records for the timing comparison.
        shell("dumpsys", "gfxinfo", package, "reset")
        shell("am", "force-stop", package)
        launched = shell("am", "start", "-W", "-n", package + "/.MainActivity")
        # Keep accessibility queries out of the measurement window.
        time.sleep(2)
        stats = shell("dumpsys", "gfxinfo", package, "framestats")
        rows = list(frame_rows(stats).values())
        assert len(rows) >= 2, "Expected loading screen and party board"
        assert wait_for("PAUSED", "Midnight City", "Enlarge QR", exact=("Elapsed 0:45",)) == "Play"
        assert not player.writes, "Launch changed playback"
        # am start times the initial window. The last completed frame includes
        # loading the board and any subsequent updates in this quiet window.
        window = {
            "launch_ms": counter(launched, "TotalTime"),
            "frames": len(rows),
            "max_frame_ms": round(max(r["FrameCompleted"] - r["IntendedVsync"] for r in rows) / 1e6, 2),
            "last_ms": round((max(r["FrameCompleted"] for r in rows) -
                              min(r["IntendedVsync"] for r in rows)) / 1e6, 2),
            "max_ui_ms": round(max(r["SyncQueued"] - r["HandleInputStart"] for r in rows) / 1e6, 2),
        }
        windows.append(window)
        (output / f"startup-{version}-{time.time_ns()}-frames.csv").write_text(
            ",".join(rows[0]) + "\n" + "".join(",".join(map(str, r.values())) + "\n" for r in rows),
            encoding="utf-8")
        print("PROFILE", version, window, flush=True)
    result = {"version": version, "sdk": shell("getprop", "ro.build.version.sdk"),
              "resolution": shell("wm", "size"), "windows": windows}
    path = output / f"startup-{version}-{time.time_ns()}.json"
    path.write_text(json.dumps(result, indent=2), encoding="utf-8")
    print("PASS five cold launches with saved session and stable focus", flush=True)


def clock_profile(server, wait_for, capture, shell, package, output):
    """Measure time spent drawing an unchanged board as its clock advances."""
    def snapshot():
        return shell("dumpsys", "gfxinfo", package, "framestats")

    def window(start, end):
        assert counter(start, "Stats since") == counter(end, "Stats since")
        def delta(label):
            return counter(end, label) - counter(start, label)
        return {"frames": delta("Total frames rendered"), "late": delta("Janky frames")}

    def summarize(a, b):
        values = sorted((r[b] - r[a]) / 1e6 for r in samples)
        # Nearest rank, in milliseconds.
        return {"median": round(statistics.median(values), 4),
                "p90": round(values[(9 * len(values) - 1) // 10], 4)}

    version = re.search(r"versionName=([\w.-]+)", shell("dumpsys", "package", package))[1]
    name = f"clock-{version}-{time.time_ns()}"
    p = server.fixture.playback
    polls = []
    command = p.command

    def observed(action, args):
        if action == "get":
            polls.append(time.monotonic())
        return command(action, args)

    p.command = observed
    p.jump(2, elapsed=49)
    time.sleep(5)
    assert wait_for("NOW PLAYING", "Midnight City") == "Pause"
    start = snapshot()
    at = time.monotonic()
    time.sleep(48)
    end = snapshot()
    until = time.monotonic()
    active = window(start, end)
    events = [v for v in polls if at <= v < until]
    assert len(events) >= 10 and 45 <= active["frames"] <= 52, active
    first = max(frame_rows(start))
    samples = [r for t, r in frame_rows(end).items() if t > first and r["Flags"] == 0
               and 0 < r["IntendedVsync"] <= r["DrawStart"] <= r["SyncQueued"]
               <= r["FrameCompleted"] < 2**63 - 1]
    assert len(samples) >= active["frames"] - 3, "Missing playback frame timestamps"
    active.update(seconds=round(until-at, 3), samples=len(samples), polls=len(events),
                  draw_ms=summarize("DrawStart", "SyncQueued"),
                  frame_ms=summarize("IntendedVsync", "FrameCompleted"))
    print("CLOCK", version, active, flush=True)
    assert wait_for("NOW PLAYING", "Midnight City") == "Pause"
    p.jump(2, elapsed=61, playing=False)
    assert wait_for("PAUSED", exact=("Elapsed 1:01",)) == "Play"
    capture(name)
    time.sleep(1)
    paused = snapshot()
    at = time.monotonic()
    time.sleep(12)
    idle = window(paused, snapshot())
    idle["polls"] = sum(v >= at for v in polls)
    assert not p.writes and idle["polls"] >= 2 and idle["frames"] == 0, idle
    result = {"version": version, "sdk": shell("getprop", "ro.build.version.sdk"),
              "resolution": shell("wm", "size"), "playback": active,
              "paused": idle, "frames": samples}
    (output / (name + ".json")).write_text(json.dumps(result, indent=2), encoding="utf-8")
    print("PASS playback timings / paused board / no queue writes", name, flush=True)

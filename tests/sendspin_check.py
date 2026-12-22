"""Loopback checks for opt-in TV audio. Only --sendspin-signal uses nonzero PCM."""
import re
import subprocess
import time
import sys
from pathlib import Path

from spin_fixture import SpinFixture

APP = "app.partydeck"


def until(condition, timeout=12):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(.25)
    raise AssertionError("Timed out waiting for " + condition.__name__)


def audio_active(shell):
    # Older emulators can return 255 from pidof briefly after boot. Do not
    # mistake a missing service or a transient ADB error for confirmed silence.
    for attempt in range(5):
        try:
            pid = shell("pidof", APP)
            break
        except subprocess.CalledProcessError:
            if attempt == 4:
                raise
            time.sleep(.4)
    if not pid.isdigit():
        raise AssertionError("Missing or ambiguous PartyDeck process")
    # AudioFlinger changed the columns between Active/Client and State in Android 8.
    return any(re.search(r"\byes\s+" + pid + r"\s+(?:\S+\s+){2,5}A\b", row, re.I)
               for row in shell("dumpsys", "media.audio_flinger").splitlines())


def reference(adb, shell, keys, wait_for):
    script = Path(__file__).with_name("spin_reference.py")
    child = subprocess.Popen([sys.executable, "-B", "-u", str(script), "--seconds", "8", "--timeout", "45"],
                             stdout=subprocess.PIPE, text=True)
    mapped = False
    try:
        line = child.stdout.readline().strip()
        assert re.fullmatch(r"PORT=[0-9]+", line), "Missing reference server dependencies or invalid port"
        adb("reverse", "--no-rebind", "tcp:8927", "tcp:" + line[5:])
        mapped = True
        keys("DPAD_RIGHT", "DPAD_CENTER")
        assert child.stdout.readline().startswith("READY ")
        assert child.stdout.readline().startswith("START ")
        until(lambda: audio_active(shell), 7)
        keys("BACK", "BACK")
        wait_for("Midnight City", "Enlarge QR")
        result = child.communicate(timeout=30)[0]
        assert child.returncode == 0 and "STOP 384000 silent frames" in result and "PASS" in result, result
        until(lambda: not audio_active(shell))
        print("PASS aiosendspin 14.0.0 / Android audio track / 384000 silent frames / stream end", flush=True)
    finally:
        if child.poll() is None:
            child.terminate()
            child.wait(timeout=10)
        if mapped:
            adb("reverse", "--remove", "tcp:8927")


def upgrade_player(spin, adb, keys, wait_for, start, audio_menu, apk, uncapped_level):
    unlimited = uncapped_level is not None
    expected = uncapped_level if unlimited else 2
    keys("DPAD_RIGHT", "DPAD_CENTER")
    assert spin.wait_ready(16) and spin.volume == 2
    wait_for("Connected", "TV audio is limited", "Volume limit")
    if unlimited:
        keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
        assert wait_for("Allow full player volume?") == "Keep 2% limit"
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Limit to 2%")
    requested = uncapped_level if unlimited else 100
    spin.set_volume(requested)
    until(lambda: spin.volume == requested)
    wait_for(f" {expected}%", "Connected")
    if not unlimited:
        spin.set_mute(True)
        until(lambda: spin.muted is True)
        wait_for("Muted")
    old_count = spin.connections
    assert b"Success" in adb("install", "-r", str(apk.resolve(strict=True)))
    # Package replacement should restore the player even before opening the board.
    until(lambda: spin.connections > old_count and spin.ready, 40)
    assert (spin.volume, spin.muted) == (expected, not unlimited)
    start()
    wait_for("Midnight City", "Enlarge QR")
    audio_menu()
    wait_for(spin.client_names[0], "Connected", f" {expected}%" if unlimited else "Muted",
             absent=("Volume limit", "Limit to 2%"))
    spin.set_mute(False)
    spin.set_volume(77)
    until(lambda: spin.volume == 77 and spin.muted is False)
    wait_for("77%", "Connected")
    spin.disconnect()
    assert spin.wait_ready(16) and spin.volume == 77 and spin.muted is False
    assert len(set(spin.client_ids)) == 1 and not spin.errors
    print("PASS saved login / package reconnect / previous effective level and mute / no residual cap",
          flush=True)


def verify(server, adb, shell, keys, wait_for, start, capture, sdk, reboot, mapping, official=False,
           upgrade=None, uncapped_level=None, signal=False):
    spin = SpinFixture().start()
    endpoint = "tcp:8927"
    mapped = False

    def bind():
        nonlocal mapped
        adb("reverse", "--no-rebind", endpoint, f"tcp:{spin.port}")
        mapped = True

    def audio_menu():
        keys("DPAD_UP", "DPAD_CENTER")
        assert wait_for("TV audio", "Guest request protection") == "Back to party"
        keys("DPAD_UP", *["DPAD_RIGHT"]*4, "DPAD_CENTER")

    def service():
        return shell("dumpsys", "activity", "services", APP)

    def active():
        return audio_active(shell)

    def silent():
        return not active()

    try:
        if not official:
            bind()
        audio_menu()
        wait_for("Play music on this TV", "Enable player")
        assert not spin.connections
        capture("audio-off")
        if sdk < 23:
            wait_for("A saved TV sign-in is required")
            return
        if upgrade:
            upgrade_player(spin, adb, keys, wait_for, start, audio_menu, upgrade, uncapped_level)
            assert silent() and not server.fixture.playback.writes
            return
        wait_for("Player off", "Starts at 100%")
        if official:
            reference(adb, shell, keys, wait_for)
            assert not server.fixture.playback.writes
            return
        keys("DPAD_RIGHT", "DPAD_CENTER")
        if not spin.wait_ready(16):
            raise AssertionError((spin.connections, spin.errors, service()[:1200]))
        assert spin.volume == 100 and spin.muted is False
        name = spin.client_names[0]
        wait_for("Connected", "100%", "Turn off player", name,
                 absent=("Volume limit", "Limit to 2%"))
        capture("audio-on")
        if signal:
            from spin_signal import check_signal
            check_signal(spin, shell, active, until)
            assert not server.fixture.playback.writes
            return
        spin.set_volume(80)
        until(lambda: spin.volume == 80)
        wait_for("Connected", "80%")
        spin.set_mute(True)
        until(lambda: spin.muted is True)
        wait_for("Muted")
        spin.set_volume(100)
        until(lambda: spin.volume == 100 and spin.muted is True)
        spin.set_mute(False)
        until(lambda: spin.volume == 100 and spin.muted is False)
        wait_for("Connected", "100%")
        keys("BACK", "BACK")
        wait_for("Midnight City", "Enlarge QR")
        spin.send_audio(60)
        until(active)
        wait_for("Midnight City", "Enlarge QR")
        capture("sendspin-board")
        from navigation import check_awake
        keys("DPAD_DOWN", "DPAD_CENTER")
        assert wait_for("Party queue", "Current", "Boosted", "Request") == "Next page"
        check_awake(shell, True)
        assert active(), "Lost audio on the queue"
        keys("BACK", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER")
        assert wait_for("Scan to add a song", "Back to party") == "Back to party"
        check_awake(shell, True)
        assert active(), "Lost audio on the enlarged invite"
        keys("BACK")
        wait_for("Midnight City", "Enlarge QR")
        assert active() and spin.connections == 1 and not server.fixture.playback.writes
        print("PASS active Sendspin track across queue, enlarged invite and Back", flush=True)
        assert "app.partydeck" in next(x for x in shell("dumpsys", "window").splitlines() if "mCurrentFocus=" in x)
        assert "isForeground=true" in service()
        # A deliberate 2% setting must survive reconnection, even though this
        # was the old default. The fixture forgets all levels on disconnect.
        spin.set_volume(2)
        until(lambda: spin.volume == 2)
        spin.set_mute(True)
        until(lambda: spin.volume == 2 and spin.muted is True)
        spin.disconnect()
        until(silent)
        assert spin.wait_ready(16), spin.errors
        assert silent(), "Reconnected with stale audio"
        assert spin.connections == 2 and len(set(spin.client_ids)) == 1
        assert spin.volume == 2 and spin.muted is True
        assert not spin.errors, spin.errors
        print("PASS 100% default / remote volume / saved level and mute / stable ID / no stale audio", flush=True)
        if reboot:
            previous = shell("cat", "/proc/sys/kernel/random/boot_id")
            assert previous and shell("getprop", "ro.kernel.qemu") == "1"
            adb("reboot")
            mapped = False

            def booted():
                try:
                    return (shell("getprop", "sys.boot_completed") == "1" and
                            shell("cat", "/proc/sys/kernel/random/boot_id") != previous)
                except subprocess.SubprocessError:
                    time.sleep(.75)
                    return False

            until(booted, 155)
            assert shell("getprop", "ro.kernel.qemu") == "1"
            if sdk >= 26:
                shell("wm", "dismiss-keyguard")
            else:
                keys("MENU")
            adb("reverse", "--no-rebind", mapping, mapping)
            until(lambda: "isForeground=true" in service(), 50)
            assert not spin.ready and not active()
            bind()
            assert spin.wait_ready(50), spin.errors
            assert not active() and len(set(spin.client_ids)) == 1
            assert spin.volume == 2 and spin.muted is True
            assert "app.partydeck" not in next(x for x in shell("dumpsys", "window").splitlines() if "mCurrentFocus=" in x)
            assert not server.fixture.playback.writes, "Receiver unexpectedly controlled the queue"
            print("PASS real emulator reboot / late network / same player / no autoplay or foreground takeover", flush=True)
            if sdk >= 35:
                # Some Android 15 images deny audio focus to a boot-started
                # service until the user opens the TV app. Keep registration
                # and playback separate, and verify a real board launch here.
                start()
                wait_for("Midnight City", "Enlarge QR")
                assert spin.ready and silent()
        spin.set_mute(False)
        until(lambda: spin.volume == 2 and spin.muted is False)
        spin.send_audio(24)
        try:
            until(active)
        except AssertionError:
            print("Transport", spin.connections, spin.ready, spin.frames_sent, spin.errors)
            print(shell("logcat", "-d", "-s", "PartyDeckAudio:W")[-750:])
            raise
        spin.end_audio()
        until(silent)
        if reboot and sdk < 35:
            start()
            wait_for("Midnight City", "Enlarge QR")
        audio_menu()
        wait_for(name, "Connected", "2%")
        spin.set_mute(True)
        until(lambda: spin.muted is True)
        wait_for("Muted")
        keys("DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Player off", "Enable player", "Starts muted")
        until(lambda: not spin.ready and "SpinService" not in service())
        assert not spin.errors and not server.fixture.playback.writes, spin.errors
        print("PASS subsequent audio / stream end / disable receiver / unchanged queue", flush=True)
        keys("DPAD_RIGHT", "DPAD_CENTER")
        assert spin.wait_ready(16)
        assert spin.volume == 2 and spin.muted is True
        wait_for(name, "Connected", "Muted")
        assert len(set(spin.client_ids)) == 1
        keys("BACK")
        assert wait_for("Use 365-day token", "Sign out") == "Back to party"
        keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER")
        wait_for("Sign in to Music Assistant")
        until(lambda: not spin.ready and "SpinService" not in service())
        assert not server.fixture.playback.writes
        print("PASS re-enable same player and disconnect on sign-out", flush=True)
    finally:
        spin.close()
        if mapped:
            adb("reverse", "--remove", endpoint)

"""Opt-in mixer test for an API 35 emulator started with -no-audio.

Exercise the real Sendspin -> PCM -> AudioTrack path. Android reports a
running track even when it is silent. This checks the per-channel gain and
the output mixer's measured signal. It cannot verify physical speakers.
"""
import math
import re
import statistics
import struct
import time


def tone():
    # 20 full cycles, -30 dBFS peak, stereo signed PCM at 48 kHz.
    return b"".join(struct.pack("<hh", sample, sample) for sample in
                    (round(1024 * math.sin(2 * math.pi * i / 48)) for i in range(960)))


def meter(dump, pid):
    for mixer in dump.split("Output thread ")[1:]:
        # API 35 columns after Active include Client, Session, Port, S,
        # Flags, Format, Chn mask, SRate, ST, Usg, CT, G dB, L dB and R dB.
        match = re.search(r"\byes\s+" + re.escape(pid) + r"\s+\d+\s+\d+\s+A\s+.*", mixer)
        if not match:
            continue
        row = match.group().split()
        assert row[8] == "48000" and int(row[7], 16) == 3, row
        assert "Master mute: off" in mixer
        channels = tuple(float(v) for v in row[13:15])
        history = mixer.split("Signal power history (resolution: 50.0 ms):")
        assert len(history) == 2, "Expected API 35 output power history"
        # A continuous signal spans multiple lines. Brackets mark a whole
        # run, so parsing only bracketed lines would select old keypad taps.
        rows = re.findall(r"(?m)^ +\d\d-\d\d (\d\d:\d\d:\d\d\.\d+): *\[? *([-0-9. ]+)", history[1])
        return channels, rows
    raise AssertionError("No active PartyDeck track")


def check_signal(spin, shell, active, until):
    assert shell("getprop", "ro.kernel.qemu") == "1"
    pid = shell("pidof", "app.partydeck")
    assert pid.isdigit() and spin.volume == 100 and spin.muted is False
    spin.send_audio(35, block=tone())
    try:
        until(active)
        readings = []
        _, baseline = meter(shell("dumpsys", "media.audio_flinger"), pid)
        seen = {t for t, _ in baseline}
        for step, level in enumerate((100, 2, 25, 100)):
            if step:
                spin.set_volume(level)
                until(lambda: spin.volume == level)
            time.sleep(2)  # Allow the mixer to replace a full rolling sample window.
            gain, rows = meter(shell("dumpsys", "media.audio_flinger"), pid)
            expected = 30 * math.log10(level / 100)
            assert all(abs(channel - expected) <= 1 for channel in gain)
            if level == 2:
                # AudioFlinger omits intervals below its meter floor.
                print("Output 2% L/R", gain, "dB", flush=True)
                continue
            samples = [float(v) for t, block in rows if t not in seen for v in block.split()]
            seen.update(t for t, _ in rows)
            assert len(samples) >= 10, "No sustained new signal in the mixer"
            power = statistics.median(samples[-10:])
            print("Output", level, "% L/R", gain, "dB, mixer", power, "dB", flush=True)
            readings.append(power)
        high, low, restored = readings
        assert high > -80 and abs(high - low - 18) < 3 and abs(restored - high) < 3, readings
        assert not spin.errors and spin.connections == 1
        print("PASS nonzero stereo mixer signal / attenuation / full-level recovery", flush=True)
    finally:
        spin.end_audio()
    until(lambda: not active())

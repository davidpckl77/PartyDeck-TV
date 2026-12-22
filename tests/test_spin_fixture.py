"""Local-only WebSocket checks for tests/spin_fixture.py, no emulator required."""

import json
import os
import socket
import struct
import time
import unittest
from http.client import HTTPConnection

from spin_fixture import SpinFixture


class SpinTests(unittest.TestCase):
    def setUp(self):
        self.server = SpinFixture().start()
        self.addCleanup(self.server.close)

    def send(self, kind, **payload):
        data = json.dumps({"type": kind, "payload": payload}).encode()
        key = os.urandom(4)
        size = len(data)
        header = bytes([128 | size]) if size < 126 else struct.pack(">BH", 254, size)
        self.sock.sendall(b"\x81" + header + key + bytes(v ^ key[i % 4] for i, v in enumerate(data)))

    def receive(self, kind, expected_pcm=bytes(3840)):
        opcode, length = self.reader.read(2)
        self.assertEqual(opcode, 130 if kind == "pcm" else 129)
        if length == 126:
            length, = struct.unpack(">H", self.reader.read(2))
        raw = self.reader.read(length)
        if kind == "pcm":
            self.assertEqual(raw[9:], expected_pcm)
            flag, ts = struct.unpack(">Bq", raw[:9])
            self.assertEqual(flag, 4)
            return ts
        message = json.loads(raw)
        self.assertEqual(message["type"], kind)
        return message["payload"]

    def connect(self):
        self.sock = socket.create_connection(("127.0.0.1", self.server.port), timeout=2)
        self.addCleanup(self.sock.close)
        self.reader = self.sock.makefile("rb")
        self.addCleanup(self.reader.close)
        self.sock.sendall(b"GET /sendspin HTTP/1.1\r\nHost: localhost\r\n"
                          b"Upgrade: websocket\r\nConnection: Upgrade\r\n"
                          b"Sec-WebSocket-Version: 13\r\n"
                          b"Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n")
        response = []
        while (line := self.reader.readline()) not in (b"", b"\r\n"):
            response.append(line)
        self.assertIn(b"101", response[0])
        self.assertIn(b"Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n", response)
        self.send("client/hello", name="Fixture TV", supported_roles=["player@v1"],
                  version=1, client_id="test-tv", **{"player@v1_support": {
                      "buffer_capacity": 1048576, "supported_formats": [
                          dict(codec="pcm", sample_rate=48000, channels=2, bit_depth=16)]}})
        self.assertEqual(self.receive("server/hello")["active_roles"], ["player@v1"])
        self.assertEqual(self.receive("group/update")["playback_state"], "stopped")
        self.send("client/state", available=False, player={"volume": 2, "muted": False})
        for i in range(8):
            self.send("client/time", client_transmitted=i)
            ack = self.receive("server/time")
            self.assertEqual(ack["client_transmitted"], i)
            self.assertGreaterEqual(ack["server_transmitted"], ack["server_received"])
        self.assertFalse(self.server.ready)
        self.send("client/state", available=True)
        self.assertTrue(self.server.wait_ready(timeout=1))

    def start_stream(self, duration):
        self.server.send_audio(duration)
        self.assertEqual(self.receive("group/update")["playback_state"], "playing")
        self.assertEqual(self.receive("stream/start")["player"]["codec"], "pcm")

    def test_silence_and_commands(self):
        self.connect()
        self.assertEqual(self.server.volume, 2)
        self.assertFalse(self.server.muted)
        self.server.set_volume(1)
        self.assertEqual(self.receive("server/command")["player"], {"command": "volume", "volume": 1})
        self.server.set_mute(True)
        self.assertEqual(self.receive("server/command")["player"], {"command": "mute", "mute": True})
        self.send("client/state", available=True, player={"volume": 1, "muted": True})
        self.start_stream(.06)
        times = [self.receive("pcm") for _ in range(3)]
        self.assertEqual(times, [times[0] + d for d in (0, 20000, 40000)])
        self.assertEqual(self.receive("stream/clear")["roles"], ["player"])
        self.assertEqual(self.receive("stream/end")["roles"], ["player"])
        self.assertEqual(self.receive("group/update")["playback_state"], "stopped")
        self.assertEqual((self.server.volume, self.server.muted), (1, True))
        self.assertEqual(self.server.frames_sent, 3)
        self.assertFalse(self.server.errors)

    def test_opt_in_signal_is_stereo_and_reaches_the_wire(self):
        from spin_signal import tone
        self.connect()
        with self.assertRaises(ValueError):
            self.server.send_audio(.02, block=b"\x01")
        block = tone()
        self.assertEqual(len(block), 3840)
        samples = list(struct.iter_unpack("<hh", block))
        self.assertTrue(all(left == right for left, right in samples))
        self.assertEqual(max(samples), (1024, 1024))
        self.assertEqual(min(samples), (-1024, -1024))
        self.server.send_audio(.02, block=block)
        self.receive("group/update")
        self.receive("stream/start")
        self.receive("pcm", block)
        self.server.end_audio()

    def test_disconnect_stops_stream_and_resets_clock(self):
        self.connect()
        self.start_stream(4)
        self.receive("pcm")
        self.server.disconnect()
        self.assertFalse(self.server.ready)
        with self.assertRaises(RuntimeError):
            self.server.send_audio()
        old_count = self.server.frames_sent
        self.connect()
        time.sleep(.06)
        self.assertEqual(self.server.frames_sent, old_count)
        self.assertEqual(self.server.connections, 2)
        self.assertEqual(self.server.client_ids, ["test-tv", "test-tv"])
        self.assertEqual(self.server.time_requests, 8)
        self.assertFalse(self.server.errors)

    def test_rejects_music_assistant_credentials(self):
        http = HTTPConnection("127.0.0.1", self.server.port, timeout=2)
        self.addCleanup(http.close)
        http.request("GET", "/sendspin", headers={
            "Upgrade": "websocket", "Connection": "Upgrade",
            "Sec-WebSocket-Version": "13", "Sec-WebSocket-Key": "dGhlIHNhbXBsZSBub25jZQ==",
            "Authorization": "Bearer demo-token",
        })
        self.assertEqual(http.getresponse().status, 400)
        self.assertEqual(self.server.connections, 0)
        self.assertEqual(self.server.errors, ["unexpected path, upgrade or credentials"])

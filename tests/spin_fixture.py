"""Loopback-only Sendspin player fixture for Music Assistant 2.11.1.

This models aiosendspin 14.0.0's legacy LAN transport, including the 9-byte
audio header used on that transport. It accepts one local player at a time.
Default PCM is silent. The optional mixer test supplies a quiet synthetic
stereo block. No outbound connections or login.
"""

import base64
import hashlib
import json
import socket
import struct
import time
from contextlib import suppress
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Event, RLock, Thread


def _us():
    return time.perf_counter_ns() // 1000


def _read(reader, n):
    data = reader.read(n)
    if len(data) != n:
        raise EOFError
    return data


def _read_frame(reader):
    header, size = _read(reader, 2)
    if not header & 0x80 or header & 0x70 or not size & 0x80:
        raise ValueError("expected a masked, unfragmented WebSocket frame")
    size &= 127
    if size == 126:
        size, = struct.unpack(">H", _read(reader, 2))
    elif size == 127:
        raise ValueError("oversize client frame")
    key = _read(reader, 4)
    data = _read(reader, size)
    return header & 15, bytes(b ^ key[i % 4] for i, b in enumerate(data))


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 30
    disable_nagle_algorithm = True

    def log_message(self, *args):
        pass

    def do_GET(self):
        self.close_connection = True
        fixture = self.server.fixture
        key = self.headers.get("Sec-WebSocket-Key", "")
        if (self.path != "/sendspin" or self.headers.get("Upgrade", "").lower() != "websocket"
                or self.headers.get("Sec-WebSocket-Version") != "13" or not key
                or self.headers.get("Authorization") or self.headers.get("Cookie")):
            fixture.errors.append("unexpected path, upgrade or credentials")
            self.send_error(400)
            return
        raw = (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode("ascii")
        self.send_response(101)
        self.send_header("Upgrade", "websocket")
        self.send_header("Connection", "Upgrade")
        self.send_header("Sec-WebSocket-Accept", base64.b64encode(hashlib.sha1(raw).digest()).decode())
        self.end_headers()
        self.close_connection = True
        with fixture._lock:
            if fixture._closed:
                return
            fixture.disconnect()
            fixture._peer = self
            fixture.connections += 1
            fixture.volume = fixture.muted = None
            fixture.time_requests = 0
            self.available = False
            self.audio_format = None
        try:
            while True:
                opcode, data = _read_frame(self.rfile)
                received = _us()
                with fixture._lock:
                    if fixture._peer is not self:
                        return
                    if opcode == 8:
                        self.frame(8, data)
                        return
                    if opcode == 9:
                        self.frame(10, data)
                    elif opcode == 1:
                        message = json.loads(data)
                        if message["type"] == "client/goodbye":
                            return
                        self.control(fixture, message["type"], message["payload"], received)
                    elif opcode != 10:
                        raise ValueError("unexpected frame")
        except (OSError, EOFError):
            pass
        except (LookupError, ValueError, TypeError, AttributeError, StopIteration) as exc:
            fixture.errors.append("invalid player message (%s)" % type(exc).__name__)
        finally:
            with fixture._lock:
                if fixture._peer is self:
                    fixture.disconnect()

    def frame(self, opcode, data):
        size = len(data)
        prefix = bytes([size]) if size < 126 else struct.pack(">BH", 126, size)
        self.connection.sendall(bytes([128 | opcode]) + prefix + data)

    def send(self, kind, **payload):
        self.frame(1, json.dumps({"type": kind, "payload": payload}).encode())

    def control(self, fixture, kind, payload, received):
        if self.audio_format is None:
            if (kind != "client/hello" or payload["version"] != 1 or not payload["client_id"]
                    or "player@v1" not in payload["supported_roles"]):
                raise ValueError("expected player hello")
            support = payload["player@v1_support"]
            self.audio_format = next(f for f in support["supported_formats"]
                                     if f["codec"] == "pcm" and f["channels"] == 2
                                     and f["bit_depth"] == 16 and f["sample_rate"] in (48000, 44100))
            fixture.client_ids.append(payload["client_id"])
            fixture.client_names.append(payload["name"])
            self.send("server/hello", server_id="A" * 43, name="Fixture", version=1,
                      connection_reason="discovery", active_roles=["player@v1"])
            self.send("group/update", group_id="B" * 43, group_name="Demo", playback_state="stopped")
        elif kind == "client/time":
            self.send("server/time", client_transmitted=payload["client_transmitted"],
                      server_received=received, server_transmitted=_us())
            fixture.time_requests += 1
        elif kind == "client/state":
            self.available = payload.get("available", self.available)
            player = payload.get("player", {})
            fixture.volume = player.get("volume", fixture.volume)
            fixture.muted = player.get("muted", fixture.muted)
        else:
            raise ValueError("unexpected client request")
        if self.available and fixture.time_requests >= 8 and fixture.volume is not None and fixture.muted is not None:
            fixture._ready.set()
        else:
            fixture._ready.clear()


class SpinFixture:
    def __init__(self):
        self.connections = self.time_requests = self.frames_sent = 0
        self.client_ids, self.client_names, self.errors = [], [], []
        self.volume = self.muted = None
        self._peer = self._stream = None
        self._lock, self._ready = RLock(), Event()
        self._closed = False
        self._server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        self._server.fixture = self
        self.port = self._server.server_port
        self._worker = Thread(target=self._server.serve_forever, args=(0.05,), daemon=True)

    def start(self):
        self._worker.start()
        return self

    @property
    def ready(self):
        return self._ready.is_set()

    def wait_ready(self, timeout=12):
        return self._ready.wait(timeout)

    def _player(self):
        if not self.ready:
            raise RuntimeError("no synchronized player")
        return self._peer

    def set_volume(self, percent):
        if not 0 <= percent <= 100:
            raise ValueError("expected volume 0 to 100")
        with self._lock:
            self._player().send("server/command", player={"command": "volume", "volume": percent})

    def set_mute(self, muted):
        with self._lock:
            self._player().send("server/command", player={"command": "mute", "mute": muted})

    def send_audio(self, seconds=4, *, block=None):
        """Schedule repeated 20 ms blocks with 350 ms of presentation lead."""
        if not 0 < seconds <= 600:
            raise ValueError("expected a positive duration up to ten minutes")
        with self._lock:
            peer = self._player()
            size = (peer.audio_format["sample_rate"] // 50) * 4
            if block is None:
                block = bytes(size)
            elif not isinstance(block, bytes) or len(block) != size:
                raise ValueError("expected one 20 ms stereo s16le block")
            self.end_audio()
            peer.send("group/update", playback_state="playing")
            peer.send("stream/start", server_transmitted=_us(), player=peer.audio_format)
            self._stream = Event()
            Thread(target=self._run, args=(peer, self._stream, seconds, block), daemon=True).start()

    def _run(self, peer, stop, seconds, block):
        start = _us()
        blocks = max(1, round(seconds * 50))
        try:
            for i in range(blocks):
                due = start + i * 20000
                if stop.wait(max(0, due - _us()) / 1e6):
                    return
                with self._lock:
                    if self._stream is not stop:
                        return
                    peer.frame(2, struct.pack(">Bq", 4, due + 350000) + block)
                    self.frames_sent += 1
            if not stop.wait(max(0, start + blocks * 20000 + 350000 - _us()) / 1e6):
                with self._lock:
                    if self._stream is stop:
                        self.end_audio()
        except OSError:
            with self._lock:
                if self._peer is peer:
                    self.disconnect()

    def end_audio(self):
        with self._lock:
            if self._stream:
                self._stream.set()
                self._stream = None
                self._peer.send("stream/clear", server_transmitted=_us(), roles=["player"])
                self._peer.send("stream/end", roles=["player"])
                self._peer.send("group/update", playback_state="stopped")

    def disconnect(self):
        """Drop the socket immediately, without carrying audio into a new session."""
        with self._lock:
            self._ready.clear()
            if self._stream:
                self._stream.set()
                self._stream = None
            if self._peer:
                with suppress(OSError):
                    self._peer.connection.shutdown(socket.SHUT_RDWR)
                self._peer = None

    def close(self):
        with self._lock:
            self._closed = True
            self.disconnect()
        if self._worker.is_alive():
            self._server.shutdown()
            self._worker.join()
        self._server.server_close()

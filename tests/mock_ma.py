"""Local Music Assistant 2.11 fixture. No music, actual accounts, or outbound requests.

Run python tests/mock_ma.py, then adb reverse tcp:18195 tcp:18195.
Use http://127.0.0.1:18195 on the emulator, demo / demo or token demo-token.
The guest URL intentionally uses a reserved .test domain. Stop with Ctrl+C.
Use --scenario to exercise setup and playback error paths without a live server.
"""

import argparse
import json
import random
import time
from copy import deepcopy
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Lock
from uuid import uuid4


QUEUE = "demo-room"
JOIN_URL = "http://party.example.test/?join=TVTEST123456"
SCENARIOS = ("normal", "party-disabled", "guest-disabled", "empty-queue",
             "no-player", "unauthorized", "rotating-link", "long-queue", "autopilot", "fresh")
USER = {"username": "demo", "user_id": "demo", "display_name": "Demo Host", "role": "user"}
PLAYLISTS = [
    {"name": name, "uri": f"library://playlist/{i}", "item_id": str(i), "media_type": "playlist"}
    for i, name in enumerate(("After Hours", "Basement Favorites", "Dance Floor", "Disco Classics",
                              "Friday Mix", "Late Night Drive", "Throwback Hits",
                              "Liked Music (YouTube Music)", "My Supermix (YouTube Music)",
                              "Replay Mix (YouTube Music)"), start=1)
]
TRACKS = [
    ("Music Sounds Better With You", "Stardust", 403),
    ("One More Time", "Daft Punk", 320),
    ("Midnight City", "M83", 243),
    ("Levitating", "Dua Lipa", 203),
    ("Blinding Lights", "The Weeknd", 200),
    ("Get Lucky", "Daft Punk", 369),
    ("September", "Earth, Wind & Fire", 215),
    ("Electric Feel", "MGMT", 229),
    ("I Wanna Dance with Somebody", "Whitney Houston", 291),
    ("Feel So Close", "Calvin Harris", 206),
    ("Dancing On My Own", "Robyn", 288),
    ("Don't Stop Me Now", "Queen", 209),
]


def make_item(i, title, artist, duration, *, guest=False, boosted=False):
    return {
        "queue_id": QUEUE, "queue_item_id": uuid4().hex, "index": i,
        "name": f"{artist} - {title}", "duration": duration, "available": True,
        "media_item": {
            "name": title, "artists": [{"name": artist}], "duration": duration,
            "media_type": "track", "uri": f"library://track/{i}", "item_id": str(i),
        },
        "extra_attributes": {"party_guest": guest, "party_boosted": boosted},
    }


PARTY = {"party_name": "House Party", "enable_add_queue": True, "enable_boost": True,
         "enable_skip_song": False, "mode": "venue", "show_progress_bar": True}


def page(items, args):
    offset, limit = int(args.get("offset", 0)), int(args.get("limit", 500))
    if min(offset, limit) < 0:
        raise ValueError
    return items[offset:offset + limit]


def catalog_track(i, provider="library", *, source=None):
    # A recording can appear as a library track and a YouTube track with different URIs.
    if source is None:
        source = "ytmusic" if provider == "ytmusic" or i % 2 == 0 else "emby"
    source_id = f"song-{i}"
    item_id = str(10000 + i) if provider == "library" else source_id
    return {
        "name": f"Catalog Song {i + 1:03}", "artists": [{"name": f"Artist {i % 61 + 1:02}"}],
        "item_id": item_id, "provider": provider, "uri": f"{provider}://track/{item_id}",
        "media_type": "track", "duration": 180 + i % 90, "available": True,
        "provider_mappings": [{"provider_domain": source, "provider_instance": source + "--demo",
                               "item_id": source_id, "available": True}],
    }


def library_tracks(autopilot=False):
    now = int(time.time())
    for i in range(750 if autopilot else 250):
        track = catalog_track(i)
        # Replay Mix includes every fifth song. Keep recent plays separate so
        # a missing history filter cannot be masked by the playlist exclusion.
        days = (62 + i % 25, 15 + (i // 5) % 15, 1 + i % 13, 95 + i % 49, 0)[i % 5]
        if autopilot:
            if days >= 95:
                days += 120
                track["favorite"] = True
            genre = ("Ambient", "Dance", "Rock", None)[i % 4]
            if genre:
                track["metadata"] = {"genres": [genre]}
        track["last_played"] = now - days * 86400 if days else 0
        track["play_count"] = 1 + i % 12 if days else 0
        yield track


def playlist_tracks(autopilot=False):
    tracks = {
        p["uri"]: [make_item(30000 + j, *TRACKS[j])["media_item"] for j in range(i, i + 3)]
        for i, p in enumerate(PLAYLISTS[:7])
    }
    # Replay Mix overlaps the library and both other YouTube playlists.
    selections = (range(180, 300), range(230, 340), [*range(0, 250, 5), *range(280, 310)])
    for playlist, indices in zip(PLAYLISTS[7:], selections):
        tracks[playlist["uri"]] = [catalog_track(i, "ytmusic") for i in indices]
    if autopilot:
        # Include tracks unique to each source as well as cross-provider aliases.
        for playlist, start in zip(PLAYLISTS[7:9], (800, 840)):
            tracks[playlist["uri"]].extend(catalog_track(i, "ytmusic") for i in range(start, start + 30))
    return tracks


def resolve_tracks(uris, catalog):
    if not isinstance(uris, list) or not uris or any(
            not isinstance(uri, str) or uri not in catalog for uri in uris):
        raise ValueError
    return [catalog[uri] for uri in uris]


class Playback:
    def __init__(self, empty=False, long_queue=False, *, library=None, autopilot=False):
        self.playlists = playlist_tracks(autopilot)
        self.catalog = {track["uri"]: track for track in library or []}
        self.catalog.update((t["uri"], t) for tracks in self.playlists.values() for t in tracks)
        if long_queue:
            self.items = [make_item(i, f"Long Track {i + 1}", "Demo Artist", 360)
                          for i in range(814)]
            self.index = 503
        elif empty:
            self.items, self.index = [], None
        else:
            self.items = [
                make_item(i, *track, guest=i in (2, 3, 4, 5), boosted=i == 3)
                for i, track in enumerate(TRACKS)
            ]
            self.index = 2
        self.elapsed, self.playing = (0.0, False) if empty else (74.0, True)
        self.updated = None
        self.buffered = False
        self.queue_id = QUEUE
        self.ended, self.shuffle_enabled, self.repeat_mode = False, False, "off"
        self.is_dynamic = False
        self.mix_id = "demo-mix"
        self.writes = []
        self.lock = Lock()
        if autopilot and not long_queue:
            self.short_queue()

    def short_queue(self, remaining=2, *, duration=24, playing=True, queue_id=QUEUE,
                    youtube=False, shuffle=False, repeat="off", start=183, dynamic=False):
        """Simulate a host loading alternating local and YouTube tracks, retaining the write log."""
        if remaining < 0 or duration <= 0 or repeat not in ("one", "all", "off"):
            raise ValueError
        rows = []
        for i in range(remaining + 1):
            is_youtube = youtube if i % 2 == 0 else not youtube
            track = (catalog_track(start + i, "ytmusic") if is_youtube
                     else catalog_track(start + i, source="emby"))
            track["duration"] = duration
            row = make_item(i, track["name"], track["artists"][0]["name"], duration)
            row.update(queue_id=queue_id, media_item=track)
            rows.append(row)
        with self.lock:
            self.items, self.queue_id = rows, queue_id
            self.index, self.elapsed, self.updated = 0, 0.0, time.time()
            self.playing, self.ended, self.buffered = playing, False, False
            self.is_dynamic = dynamic
            self.shuffle_enabled, self.repeat_mode = shuffle or dynamic, repeat

    def jump(self, index, *, elapsed=0, playing=True):
        """Seek from outside PartyDeck so the action doesn't appear in its write log."""
        with self.lock:
            if not 0 <= index < len(self.items) or not 0 <= elapsed < self.items[index]["duration"]:
                raise ValueError
            self.index, self.elapsed, self.updated = index, elapsed, time.time()
            self.playing, self.ended = playing, False

    @property
    def last_locked_index(self):
        if self.index is None:
            return None
        return min(self.index + int(self.buffered), len(self.items) - 1)

    def _reindex(self, start):
        for i in range(start, len(self.items)):
            self.items[i]["index"] = i

    def inject_guest(self, title, *, boosted=False, uri=None):
        """Simulate a QR request on a playing queue, including MA 2.11's 500-item bug."""
        with self.lock:
            if not self.playing:
                raise ValueError("Requires a playing queue")
            item = make_item(len(self.items), title, "Guest Artist", 180,
                             guest=True, boosted=boosted)
            item["queue_id"] = self.queue_id
            if uri:
                item["media_item"]["uri"] = uri
            # Party scans only the default page, then uses its length as the
            # insertion point when the playback boundary has passed that page.
            visible = page(self.items, {})
            pos = min(self.last_locked_index + 1, len(visible))
            flag = "party_boosted" if boosted else "party_guest"
            while pos < len(visible) and visible[pos]["extra_attributes"].get(flag):
                pos += 1
            self.items.insert(pos, item)
            if pos <= self.index:
                self.index += 1
            self._reindex(pos)
            return item

    def _enqueue_next(self, media):
        # Re-enqueued tracks get new queue IDs and lose the original guest tags.
        tracks = media if isinstance(media, list) else [media]
        sources = {row["media_item"]["uri"]: row for row in self.items}
        if not tracks:
            raise ValueError
        copies = []
        for uri in tracks:
            if not isinstance(uri, str):
                raise ValueError
            if uri in sources:
                copy = deepcopy(sources[uri])
            elif uri in self.catalog:
                track = self.catalog[uri]
                copy = make_item(len(self.items), track["name"], track["artists"][0]["name"],
                                 track["duration"])
                copy.update(queue_id=self.queue_id, media_item=deepcopy(track))
            else:
                raise ValueError
            copy.update(queue_item_id=uuid4().hex, extra_attributes={})
            copies.append(copy)
        pos = self.last_locked_index + 1 if self.index is not None else 0
        self.items[pos:pos] = copies
        self._reindex(pos)

    def _move(self, args):
        item_id = args.get("queue_item_id")
        source = next((i for i, row in enumerate(self.items) if row["queue_item_id"] == item_id), None)
        first = self.last_locked_index + 1 if self.index is not None else 0
        shift = args.get("pos_shift", 1)
        if source is None or source < first or not isinstance(shift, int):
            raise ValueError
        target = source + shift if shift else first
        if first <= target <= len(self.items):
            self.items.insert(target, self.items.pop(source))
            self._reindex(min(source, target))

    def command(self, name, args):
        # The emulator test can inject a phone request on another thread.
        with self.lock:
            if args.get("queue_id", self.queue_id) != self.queue_id:
                raise ValueError
            if name not in ("get", "items"):
                self.writes.append((name, deepcopy(args)))
            # Reindexing a later injection must not mutate an earlier reply.
            return deepcopy(self._command(name, args))

    def _command(self, name, args):
        now = time.time()
        if self.updated is not None and self.playing:
            self.elapsed += now - self.updated
            while self.elapsed >= self.items[self.index]["duration"]:
                self.elapsed -= self.items[self.index]["duration"]
                if self.repeat_mode == "one":
                    self.elapsed %= self.items[self.index]["duration"]
                    break
                if self.index == len(self.items) - 1 and self.repeat_mode == "off":
                    self.playing, self.ended, self.elapsed = False, True, 0.0
                    break
                self.index = (self.index + 1) % len(self.items)
        self.updated = now
        if name == "get":
            state = "idle" if self.index is None or self.ended else ("playing" if self.playing else "paused")
            return {
                "queue_id": self.queue_id, "display_name": "Game Room TV", "active": True,
                "is_dynamic": self.is_dynamic,
                "sources": [{"uri": "library://playlist/" + self.mix_id}] if self.is_dynamic else [],
                "shuffle_enabled": self.shuffle_enabled, "repeat_mode": self.repeat_mode,
                "available": True, "ended": self.ended, "items": len(self.items), "current_index": self.index,
                "last_locked_index": self.last_locked_index,
                "current_item": self.items[self.index] if self.index is not None else None,
                "elapsed_time": self.elapsed, "elapsed_time_last_updated": now, "state": state,
            }
        if name == "items":
            return page(self.items, args)
        if name == "move_item":
            return self._move(args)
        if name == "play_media":
            if args.get("option") == "next":
                return self._enqueue_next(args.get("media"))
            if args.get("option") != "add":
                raise ValueError
            media = args.get("media")
            if isinstance(media, str) and media in self.playlists:
                tracks = self.playlists[media]
            else:
                tracks = resolve_tracks(media, self.catalog)
            for track in tracks:
                item = make_item(len(self.items), track["name"], track["artists"][0]["name"],
                                 track["duration"])
                item.update(queue_id=self.queue_id, media_item=deepcopy(track))
                self.items.append(item)
            return
        if self.index is None:
            if not self.items or name not in ("play", "play_pause"):
                return
            self.index = 0
        if name == "play_pause":
            self.playing = not self.playing
        elif name in ("play", "pause"):
            self.playing = name == "play"
        elif name in ("next", "previous"):
            if name == "next":
                if self.index == len(self.items) - 1:
                    return
                self.index += 1
            elif self.elapsed < 5:  # MA restarts the song after the first five seconds.
                self.index = max(0, self.index - 1)
            self.playing, self.elapsed = True, 0.0
        if self.playing:
            self.ended = False


class Fixture:
    """State shared by requests to one fixture server only."""

    def __init__(self, scenario="normal"):
        self.scenario = scenario
        self.allow_write = True
        self.request_playlist = None
        self.saved_requests = []
        self.memory_playlists = {}  # Dated Party Memory export name -> saved tracks.
        self._memory_metadata = {}
        self.save_attempts = 0
        self.recent_after = None
        self.fail_after_save = False
        self.fail_after_add = False
        self.fail_after_play = False
        autopilot = scenario in ("autopilot", "fresh")
        self.library = list(library_tracks(autopilot))
        self.playback = Playback(empty=scenario == "empty-queue", long_queue=scenario in ("long-queue", "fresh"),
                                 library=self.library, autopilot=autopilot)
        if scenario == "fresh":
            # Scatter four tagged queue entries over three pages of upcoming
            # tracks. Both copies of the same recording must survive a refresh.
            rows = self.playback.items
            for i, title, boost in ((505, "First Boost", True), (655, "Repeat Request", False),
                                    (756, "Late Boost", True), (813, "Repeat Request", False)):
                rows[i] = make_item(i, title, "Guest Artist", 180, guest=True, boosted=boost)
            rows[813]["media_item"] = deepcopy(rows[655]["media_item"])
        if autopilot:
            self.playlist("create_playlist", {"name": "PartyDeck Requests"})
            self.saved_requests.extend(catalog_track(i) for i in range(900, 930))
            self.playback.catalog.update((t["uri"], t) for t in self.saved_requests)
        self.signed_in = scenario != "unauthorized"
        self.invite_number = 0

    def tracks(self, args):
        tracks = self.library
        if args.get("played_only"):
            tracks = [t for t in tracks if t["last_played"]]
        if args.get("sort_field") == "last_played":
            tracks = sorted(tracks, key=lambda t: t["last_played"],
                            reverse=args.get("sort_direction") == "desc")
        elif args.get("sort_field", args.get("order_by")) == "random":
            # Keep the same ordering across pages in one test.
            tracks = tracks.copy()
            random.Random(args.get("random_seed") or 0).shuffle(tracks)
        result = page(tracks, args)
        if args.get("summary", True):
            return [{k: v for k, v in t.items() if k not in ("last_played", "play_count")}
                    for t in result]
        return result

    def recent(self, args):
        if args.get("media_types") and "track" not in args["media_types"]:
            return []
        after = int(args.get("played_after_timestamp") or 0)
        self.recent_after = after
        tracks = sorted((t for t in self.library if t["last_played"] > max(0, after)),
                        key=lambda t: t["last_played"], reverse=True)
        fields = ("item_id", "provider", "uri", "media_type", "available", "name")
        return [{k: t[k] for k in fields} for t in page(tracks, {"limit": 10, **args})]

    def playlist(self, action, args):
        if action == "library_items":
            playlists = PLAYLISTS + ([self.request_playlist] if self.request_playlist else [])
            playlists.extend(self._memory_metadata.values())
            if args.get("search"):
                playlists = [p for p in playlists if args["search"].casefold() in p["name"].casefold()]
            return page(playlists, args)
        if action == "playlist_tracks":
            uri = "library://playlist/" + str(args.get("item_id"))
            if args.get("provider_instance_id_or_domain") != "library" or uri not in self.playback.playlists:
                raise ValueError
            return page(self.playback.playlists[uri], args)
        if action == "create_playlist":
            name = args.get("name")
            if not isinstance(name, str) or args.get("provider_instance_or_domain", "builtin") != "builtin":
                raise ValueError
            if name == "PartyDeck Requests" and not self.request_playlist:
                item_id, provider_id, tracks = "99", "requests", self.saved_requests
            elif name.startswith("PartyDeck 20") and name not in self.memory_playlists:
                item_id = str(100 + len(self.memory_playlists))
                provider_id, tracks = "memory-" + item_id, []
            else:
                raise ValueError
            playlist = {
                "name": name, "item_id": item_id, "uri": "library://playlist/" + item_id,
                "provider": "library", "media_type": "playlist", "is_editable": True,
                "is_dynamic": False, "access": {"owner": USER["user_id"], "sharing": "members"},
                "provider_mappings": [{"provider_domain": "builtin", "provider_instance": "builtin",
                                       "item_id": provider_id, "available": True}],
            }
            if name == "PartyDeck Requests":
                self.request_playlist = playlist
            else:
                self._memory_metadata[item_id] = playlist
                self.memory_playlists[name] = tracks
            self.playback.playlists[playlist["uri"]] = tracks
            return playlist
        if action == "add_playlist_tracks":
            item_id = str(args.get("db_playlist_id"))
            if self.request_playlist and item_id == self.request_playlist["item_id"]:
                saved = self.saved_requests
            elif item_id in self._memory_metadata:
                saved = self.memory_playlists[self._memory_metadata[item_id]["name"]]
            else:
                raise ValueError
            with self.playback.lock:
                sources = self.playback.catalog.copy()
                sources.update((r["media_item"]["uri"], r["media_item"]) for r in self.playback.items)
                tracks = resolve_tracks(args.get("uris"), sources)
                # Mirror the check against existing items. The client must
                # also deduplicate repeated requests inside one new batch.
                existing = {t["uri"] for t in saved}
                saved.extend(deepcopy(t) for t in tracks if t["uri"] not in existing)
                self.playback.catalog.update((t["uri"], t) for t in tracks)
            # Simulate completion before the next read, still returning a task.
            return {"task_id": uuid4().hex, "status": "success"}
        raise ValueError

    def party(self, command):
        if command == "party/config":
            return PARTY
        if command == "party/player":
            return None if self.scenario == "no-player" else self.playback.queue_id
        if self.scenario == "guest-disabled":
            return None
        if self.scenario == "rotating-link":
            self.invite_number += 1
            return JOIN_URL + str(self.invite_number)
        return JOIN_URL


class Handler(BaseHTTPRequestHandler):
    actions = {"get", "items", "next", "previous", "play_pause", "pause", "play",
               "play_media", "move_item"}

    def authorized(self):
        # Issued tokens belong to this server, even when a test swaps playback scenarios.
        if not hasattr(self.server, "tokens"):
            self.server.tokens = {}
            self.server.token_creations = 0
        header = self.headers.get("Authorization", "")
        if self.server.fixture.scenario == "unauthorized" or not header.startswith("Bearer "):
            return False
        self.token = header[7:]
        if self.token == "demo-token":
            return self.server.fixture.signed_in
        row = self.server.tokens.get(self.token)
        return row is not None and time.time() < datetime.fromisoformat(row["expires_at"]).timestamp()

    def tokens(self, command, args):
        if args.get("user_id") not in (None, USER["user_id"]):
            return self.send_json({"error": "Forbidden"}, 403)
        if command == "auth/tokens":
            return self.send_json(list(reversed(self.server.tokens.values())))
        name = args.get("name")
        if not isinstance(name, str) or not name.strip():
            raise ValueError
        created = datetime.fromtimestamp(time.time(), timezone.utc)
        token = "demo-tv-" + uuid4().hex
        self.server.token_creations += 1
        self.server.tokens[token] = {
            "token_id": uuid4().hex, "user_id": USER["user_id"], "name": name,
            "created_at": created.isoformat(), "expires_at": (created + timedelta(days=365)).isoformat(),
            "is_long_lived": True,
        }
        return self.send_json(token)

    def log_message(self, *args):
        pass  # Never log client-supplied headers, query strings, or payloads.

    def send_json(self, obj, status=200):
        data = json.dumps(obj).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/auth/me":
            print("auth/me", flush=True)
            if not self.authorized():
                return self.send_json({"error": "Unauthorized"}, 401)
            return self.send_json(USER)
        if self.path == "/info":
            return self.send_json({"server_version": "2.11.0", "schema_version": 133,
                                   "min_supported_schema_version": 28, "server_id": "test-only"})
        self.send_json({"error": "Unknown route"}, 404)

    def do_POST(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length == 0 and self.path == "/auth/logout":
                return self.dispatch({})
            if not 0 < length <= 65536:
                raise ValueError
            body = json.loads(self.rfile.read(length))
            if not isinstance(body, dict):
                raise ValueError
            return self.dispatch(body)
        except (ValueError, TypeError):
            self.send_json({"error": "Invalid request"}, 400)

    def dispatch(self, body):
        fixture = self.server.fixture
        if self.path == "/auth/login":
            print("auth/login", flush=True)
            if (fixture.scenario != "unauthorized" and body.get("provider_id") == "builtin"
                    and body.get("credentials") == {"username": "demo", "password": "demo"}):
                fixture.signed_in = True
                return self.send_json({"success": True, "token": "demo-token", "user": USER})
            return self.send_json({"success": False, "error": "Invalid credentials"}, 401)
        if not self.authorized():
            return self.send_json({"error": "Unauthorized"}, 401)
        if self.path == "/auth/logout":
            print("auth/logout", flush=True)
            if self.token == "demo-token":
                fixture.signed_in = False
            else:
                del self.server.tokens[self.token]
            return self.send_json({"success": True})
        if self.path != "/api":
            return self.send_json({"error": "Unknown route"}, 404)
        command, args = body.get("command"), body.get("args", {})
        if not isinstance(command, str) or not isinstance(args, dict):
            raise ValueError
        if command in ("auth/token/create", "auth/tokens"):
            print(command, flush=True)
            return self.tokens(command, args)
        if command in ("party/url", "party/player", "party/config"):
            print(command, flush=True)
            if fixture.scenario == "party-disabled":
                return self.send_json({"error": "Unknown command"}, 400)
            return self.send_json(fixture.party(command))
        if command == "music/tracks/library_items":
            print(command, flush=True)
            return self.send_json(fixture.tracks(args))
        if command == "music/recently_played_items":
            print(command, flush=True)
            return self.send_json(fixture.recent(args))
        if command.startswith("music/playlists/"):
            action = command.removeprefix("music/playlists/")
            if action not in ("library_items", "playlist_tracks", "create_playlist", "add_playlist_tracks"):
                raise ValueError
            print(command, flush=True)
            if action in ("create_playlist", "add_playlist_tracks") and not fixture.allow_write:
                return self.send_json({"error": "Forbidden"}, 403)
            result = fixture.playlist(action, args)
            if action == "add_playlist_tracks":
                fixture.save_attempts += 1
                if fixture.fail_after_save:
                    fixture.fail_after_save = False
                    return self.send_json({"error": "Lost acknowledgement"}, 503)
            return self.send_json(result)
        prefix, _, action = command.partition("/")
        if prefix == "player_queues" and action in self.actions:
            print(command, flush=True)
            if args.get("queue_id") != fixture.playback.queue_id:
                return self.send_json({"error": "Unknown queue"}, 404)
            result = fixture.playback.command(action, args)
            if action == "play" and fixture.fail_after_play:
                fixture.fail_after_play = False
                return self.send_json({"error": "Lost acknowledgement"}, 503)
            if action == "play_media" and args.get("option") == "add" and fixture.fail_after_add:
                fixture.fail_after_add = False
                return self.send_json({"error": "Lost acknowledgement"}, 503)
            return self.send_json(result)
        self.send_json({"error": "Unknown command"}, 400)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scenario", choices=SCENARIOS, default="normal")
    parser.add_argument("--port", type=int, default=18195)
    options = parser.parse_args()
    with HTTPServer(("127.0.0.1", options.port), Handler) as server:
        server.fixture = Fixture(options.scenario)
        print(f"Test fixture ({options.scenario}) listening on http://127.0.0.1:{server.server_port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass

"""Exercise the emulator fixture's HTTP protocol entirely in memory.

Run from the project root with python -B -m unittest discover -s tests -v.
These tests verify simulated server behavior. They do not launch the app.
"""

import io
import json
import unittest
from contextlib import redirect_stdout
from datetime import datetime, timedelta
from http.client import HTTPResponse
from types import SimpleNamespace
from unittest.mock import patch

import mock_ma as ma


class MemorySocket:
    """Minimal socket interface for BaseHTTPRequestHandler and HTTPResponse."""

    def __init__(self, request):
        self.data = io.BytesIO(request)
        self.out = io.BytesIO()

    def makefile(self, mode, *args):
        return self.data

    def sendall(self, data):
        self.out.write(data)


class FixtureTests(unittest.TestCase):
    def setUp(self):
        clock = patch.object(ma.time, "time", return_value=1700000000.0)
        self.now = clock.start()
        self.addCleanup(clock.stop)
        self.server = SimpleNamespace(fixture=ma.Fixture())
        self.logs = io.StringIO()

    def request(self, path, body=None, *, token="demo-token", status=200):
        method = "GET" if body is None else "POST"
        content = b"" if body is None else json.dumps(body).encode()
        headers = [f"{method} {path} HTTP/1.1", "Host: localhost",
                   "Content-Type: application/json", f"Content-Length: {len(content)}"]
        if token:
            headers.append(f"Authorization: Bearer {token}")
        sock = MemorySocket(("\r\n".join(headers) + "\r\n\r\n").encode() + content)
        with redirect_stdout(self.logs):
            ma.Handler(sock, ("127.0.0.1", 0), self.server)
        with HTTPResponse(MemorySocket(sock.out.getvalue())) as response:
            response.begin()
            self.assertEqual(status, response.status, path)
            self.assertEqual("application/json", response.getheader("Content-Type"))
            return json.loads(response.read())

    def api(self, command, *, status=200, token="demo-token", **args):
        if command.startswith("player_queues/"):
            args.setdefault("queue_id", ma.QUEUE)
        body = {"command": command, "args": args, "message_id": "test"}
        return self.request("/api", body, status=status, token=token)

    def login(self, password="demo", status=200):
        return self.request("/auth/login", {
            "provider_id": "builtin", "device_name": "PartyDeck TV",
            "credentials": {"username": "demo", "password": password},
        }, token=None, status=status)

    def test_login_and_revocation(self):
        self.assertEqual(self.request("/info", token=None)["server_version"], "2.11.0")
        self.request("/auth/me", token=None, status=401)
        self.request("/auth/me", token="wrong", status=401)
        self.login("bad-password", status=401)
        self.assertEqual(self.login()["token"], "demo-token")
        self.assertEqual(self.request("/auth/me")["username"], "demo")
        self.assertTrue(self.request("/auth/logout", {})["success"])
        self.request("/auth/me", status=401)
        self.api("party/player", status=401)
        self.login()
        self.assertEqual(self.api("party/player"), ma.QUEUE)

    def test_tv_token_survives_logout_and_scenario_changes(self):
        original = self.login()["token"]
        user = self.request("/auth/me", token=original)
        tv = self.api("auth/token/create", name="PartyDeck TV", token=original)
        self.assertNotEqual(tv, original)
        self.request("/auth/logout", {}, token=original)
        self.request("/auth/me", status=401, token=original)
        self.assertEqual(self.request("/auth/me", token=tv), user)
        self.server.fixture = ma.Fixture("long-queue")
        self.assertEqual(self.api("player_queues/get", token=tv)["items"], 814)
        row, = self.api("auth/tokens", token=tv)
        self.assertEqual((row["name"], row["user_id"]), ("PartyDeck TV", user["user_id"]))
        self.assertTrue(row["is_long_lived"])
        self.assertNotIn(tv, json.dumps(row))
        self.assertNotIn(tv, self.logs.getvalue())
        created, expires = map(datetime.fromisoformat, (row["created_at"], row["expires_at"]))
        self.assertEqual(expires - created, timedelta(days=365))
        self.server.fixture = ma.Fixture("unauthorized")
        self.request("/auth/me", token=tv, status=401)
        self.server.fixture = ma.Fixture()
        self.now.return_value = expires.timestamp() - 1
        self.assertEqual(self.request("/auth/me", token=tv), user)
        self.now.return_value += 1
        self.request("/auth/me", token=tv, status=401)

    def test_tokens_are_independent_and_limited_to_the_current_account(self):
        self.api("auth/token/create", name="TV", token=None, status=401)
        self.api("auth/token/create", name="TV", user_id="other", status=403)
        self.api("auth/tokens", user_id="other", status=403)
        self.api("auth/token/create", name="", status=400)
        self.assertEqual(self.server.token_creations, 0)
        first, second = (self.api("auth/token/create", name="TV") for _ in range(2))
        self.assertNotEqual(first, second)
        self.assertEqual(self.server.token_creations, 2)
        self.assertEqual(len({row["token_id"] for row in self.api("auth/tokens")}), 2)
        self.request("/auth/logout", {}, token=first)
        self.request("/auth/me", token=first, status=401)
        self.assertEqual(self.request("/auth/me", token=second), ma.USER)
        self.assertEqual(len(self.api("auth/tokens")), 1)

    def test_unauthorized_scenario(self):
        self.server.fixture = ma.Fixture("unauthorized")
        self.request("/auth/me", status=401)
        self.login(status=401)
        self.api("party/config", status=401)
        self.api("player_queues/next", status=401)
        self.assertEqual(self.server.fixture.playback.index, 2)

    def test_guest_link_and_logs(self):
        self.login("secret-example", status=401)
        self.assertTrue(self.api("party/config")["enable_add_queue"])
        self.assertEqual(self.api("party/url"), ma.JOIN_URL)
        self.assertEqual(self.api("party/url"), ma.JOIN_URL)
        self.assertNotIn("demo-token", ma.JOIN_URL)
        self.request("/invalid?private=value", status=404)
        self.assertEqual(self.logs.getvalue().splitlines(),
                         ["auth/login", "party/config", "party/url", "party/url"])

    def test_invite_rotation(self):
        self.server.fixture = ma.Fixture("rotating-link")
        first, second = self.api("party/url"), self.api("party/url")
        self.assertNotEqual(first, second)
        for url in (first, second):
            self.assertTrue(url.startswith("http://party.example.test/?join="))
            self.assertNotIn("demo-token", url)

    def test_guest_access_disabled(self):
        self.server.fixture = ma.Fixture("guest-disabled")
        self.assertIsNone(self.api("party/url"))
        self.assertEqual(self.api("party/player"), ma.QUEUE)
        self.assertEqual(self.api("player_queues/get")["items"], 12)

    def test_party_plugin_disabled(self):
        self.server.fixture = ma.Fixture("party-disabled")
        for cmd in ("party/player", "party/config", "party/url"):
            self.api(cmd, status=400)
        self.assertEqual(self.api("player_queues/get")["items"], 12)

    def test_no_player_selected(self):
        self.server.fixture = ma.Fixture("no-player")
        self.assertIsNone(self.api("party/player"))
        self.assertTrue(self.api("party/config")["enable_add_queue"])

    def test_queue_paging_and_guest_labels(self):
        current = self.api("player_queues/get")
        self.assertEqual(current["current_item"]["media_item"]["name"], "Midnight City")
        self.assertEqual(current["current_index"], 2)
        first = self.api("player_queues/items", offset=0, limit=6)
        second = self.api("player_queues/items", offset=6, limit=6)
        self.assertEqual([row["index"] for row in first + second], list(range(12)))
        self.assertEqual(self.api("player_queues/items", offset=12), [])
        upcoming = self.api("player_queues/items", offset=3, limit=3)
        self.assertEqual(upcoming, first[3:])
        self.assertTrue(all(row["extra_attributes"]["party_guest"] for row in upcoming))
        self.assertEqual([row["extra_attributes"]["party_boosted"] for row in upcoming],
                         [True, False, False])

    def test_reloaded_queue_does_not_reuse_recovered_request_ids(self):
        # The app retains recovered guest badges for this player across queue loads.
        first = ma.Fixture("long-queue").playback
        request = first.inject_guest("Earlier party")
        first.command("play_media", {"media": [request["media_item"]["uri"]], "option": "next"})
        prior = {row["queue_item_id"] for row in first.items}
        fresh = ma.Fixture("long-queue").playback
        fresh.inject_guest("Later party")
        fresh.inject_guest("Later boost", boosted=True)
        self.assertTrue(prior.isdisjoint(row["queue_item_id"] for row in fresh.items))

    def test_long_queue_reproduces_reversed_guest_insertions_behind_playback(self):
        self.server.fixture = ma.Fixture("long-queue")
        player = self.server.fixture.playback
        before = self.api("player_queues/get")
        self.assertEqual((before["items"], before["current_index"]), (814, 503))
        first = player.inject_guest("First")
        second = player.inject_guest("Second")
        after = self.api("player_queues/get")
        self.assertEqual((after["items"], after["current_index"]), (816, 505))
        self.assertEqual(after["last_locked_index"], 505)
        self.assertEqual(after["current_item"]["queue_item_id"], before["current_item"]["queue_item_id"])
        self.assertEqual(after["elapsed_time"], before["elapsed_time"])
        self.assertEqual(len(self.api("player_queues/items")), 500)
        window = self.api("player_queues/items", offset=500, limit=2)
        self.assertEqual(window, [second, first])
        self.assertTrue(all(row["extra_attributes"]["party_guest"] for row in window))
        self.assertEqual(player.writes, [])

    def test_request_priority_while_still_within_first_page(self):
        self.server.fixture = ma.Fixture("long-queue")
        player = self.server.fixture.playback
        player.index = 494
        normal = player.inject_guest("Normal")
        boost = player.inject_guest("Priority", boosted=True)
        later = player.inject_guest("Later")
        self.assertEqual(self.api("player_queues/items", offset=495, limit=3), [boost, normal, later])
        self.assertTrue(boost["extra_attributes"]["party_boosted"])
        self.assertEqual(player.index, 494)

    def test_play_next_batch_preserves_buffer_current_and_entire_tail(self):
        self.server.fixture = ma.Fixture("long-queue")
        player = self.server.fixture.playback
        player.buffered = True
        first = player.inject_guest("First")
        boost = player.inject_guest("Boost", boosted=True)
        before = self.api("player_queues/get")
        first_open = before["last_locked_index"] + 1
        self.assertEqual(first_open, before["current_index"] + 2)
        old_ids = [row["queue_item_id"] for row in player.items]
        uris = [row["media_item"]["uri"] for row in (boost, first)]
        self.api("player_queues/play_media", option="next", media=uris)
        after = self.api("player_queues/get")
        self.assertEqual(after, {**before, "items": before["items"] + 2})
        new_ids = [row["queue_item_id"] for row in player.items]
        self.assertEqual(new_ids[:first_open] + new_ids[first_open + 2:], old_ids)
        self.assertEqual(len(set(new_ids)), len(new_ids))
        copies = self.api("player_queues/items", offset=first_open, limit=2)
        self.assertEqual([c["media_item"]["uri"] for c in copies], uris)
        self.assertTrue(all(not c["extra_attributes"] for c in copies))
        self.assertEqual([row["index"] for row in player.items], list(range(after["items"])))
        self.assertEqual(player.writes, [("play_media", {"queue_id": ma.QUEUE,
                                                       "option": "next", "media": uris})])

    def test_play_next_resolves_the_entire_batch_before_insertion(self):
        self.server.fixture = ma.Fixture("long-queue")
        player = self.server.fixture.playback
        uri = player.inject_guest("Test track")["media_item"]["uri"]
        before = self.api("player_queues/get")
        for media in ([], [uri, "unknown"], ["unknown"], None):
            self.api("player_queues/play_media", option="next", media=media, status=400)
        self.assertEqual(self.api("player_queues/get"), before)
        self.api("player_queues/play_media", option="next", media=uri)
        self.api("player_queues/next")
        self.assertEqual(self.api("player_queues/get")["current_item"]["media_item"]["uri"], uri)

    def test_move_only_unlocked_upcoming_entries(self):
        self.server.fixture = ma.Fixture("long-queue")
        player = self.server.fixture.playback
        player.buffered = True
        guest = player.inject_guest("History")
        boundary = self.api("player_queues/get")["last_locked_index"]
        ids = [row["queue_item_id"] for row in player.items]
        for locked in (guest["queue_item_id"], ids[player.index], ids[boundary], "missing"):
            self.api("player_queues/move_item", queue_item_id=locked, pos_shift=0, status=400)
        movable = ids[boundary + 1]
        for shift in (-1, len(ids)):
            self.api("player_queues/move_item", queue_item_id=movable, pos_shift=shift)
        self.assertEqual([row["queue_item_id"] for row in player.items], ids)
        self.api("player_queues/move_item", queue_item_id=movable, pos_shift=2)
        self.assertEqual(player.items[boundary + 3]["queue_item_id"], movable)
        self.api("player_queues/move_item", queue_item_id=movable, pos_shift=0)
        self.assertEqual([row["queue_item_id"] for row in player.items], ids)

    def test_fresh_moves_distant_guests_by_id_preserving_repeats_and_standby(self):
        fixture = self.server.fixture = ma.Fixture("fresh")
        player = fixture.playback
        current = self.api("player_queues/get")
        self.assertEqual((current["items"], current["current_index"], current["last_locked_index"],
                          current["state"], current["is_dynamic"]), (814, 503, 503, "playing", False))
        self.assertEqual(len(fixture.library), 750)
        first = current["current_index"] + 1
        pages = [self.api("player_queues/items", offset=i, limit=150) for i in range(first, 814, 150)]
        guests = [[row for row in page if row["extra_attributes"]["party_guest"]] for page in pages]
        self.assertEqual([[row["index"] for row in group] for group in guests], [[505], [655, 756], [813]])
        ordered = [guests[0][0], guests[1][1], guests[1][0], guests[2][0]]
        self.assertEqual([row["extra_attributes"]["party_boosted"] for row in ordered],
                         [True, True, False, False])
        self.assertEqual(ordered[2]["media_item"], ordered[3]["media_item"])
        self.assertNotEqual(ordered[2]["queue_item_id"], ordered[3]["queue_item_id"])
        prefix = self.api("player_queues/items", limit=first)
        standby = [row for page in pages for row in page if not row["extra_attributes"]["party_guest"]]
        songs = ["library://track/10002", "ytmusic://track/song-815"]
        fixture.fail_after_add = True
        self.api("player_queues/play_media", media=songs, option="add", status=503)
        self.assertFalse(fixture.fail_after_add)
        picks = self.api("player_queues/items", offset=814)
        self.assertEqual([row["media_item"]["uri"] for row in picks], songs)
        # Shift every upcoming position after taking the snapshot, as a phone can.
        late = player.inject_guest("Another boost", boosted=True)
        self.assertEqual(late["index"], 500)
        prefix.insert(500, late)
        for row in reversed(ordered + picks):
            self.api("player_queues/move_item", queue_item_id=row["queue_item_id"], pos_shift=0)
        after = self.api("player_queues/get")
        self.assertEqual((after["current_index"], after["last_locked_index"], after["items"]), (504, 504, 817))
        self.assertEqual(after["current_item"]["queue_item_id"], current["current_item"]["queue_item_id"])
        self.assertEqual(after["elapsed_time"], current["elapsed_time"])
        expected = prefix + ordered + picks + standby
        self.assertEqual(self.api("player_queues/items", limit=1000),
                         [{**row, "index": i} for i, row in enumerate(expected)])

    def test_fresh_play_next_resolves_mixed_catalog_batch_in_order(self):
        self.server.fixture = ma.Fixture("fresh")
        self.server.fixture.playback.buffered = True
        before = self.api("player_queues/items", limit=1000)
        pos = self.api("player_queues/get")["last_locked_index"] + 1
        uris = ["library://track/10002", "ytmusic://track/song-815", before[655]["media_item"]["uri"]]
        self.api("player_queues/play_media", media=uris + ["unknown"], option="next", status=400)
        self.assertEqual(self.api("player_queues/items", limit=1000), before)
        self.api("player_queues/play_media", media=uris, option="next")
        after = self.api("player_queues/items", limit=1000)
        added = after[pos:pos + len(uris)]
        self.assertEqual([row["media_item"]["uri"] for row in added], uris)
        self.assertTrue(all(not row["extra_attributes"] for row in added))
        self.assertEqual(len({row["queue_item_id"] for row in after}), len(after))
        self.assertEqual(before[:pos], after[:pos])
        shifted = [{**row, "index": row["index"] + len(uris)} for row in before[pos:]]
        self.assertEqual(after[pos + len(uris):], shifted)

    def test_append_preserves_existing_requests_and_playback(self):
        first = self.api("music/playlists/library_items", offset=0, limit=6)
        last = self.api("music/playlists/library_items", offset=6, limit=6)
        self.assertEqual([len(first), len(last)], [6, 4])
        self.assertEqual(len({item["uri"] for item in first + last}), 10)
        before = self.api("player_queues/get")
        previous = self.api("player_queues/items")
        self.assertIsNone(self.api("player_queues/play_media", media=last[0]["uri"], option="add"))
        after = self.api("player_queues/get")
        self.assertEqual(after, {**before, "items": 15})
        self.assertEqual(self.api("player_queues/items", limit=12), previous)
        added = self.api("player_queues/items", offset=12)
        self.assertEqual([item["index"] for item in added], [12, 13, 14])
        self.assertTrue(all(not item["extra_attributes"]["party_guest"] for item in added))

    def test_library_history_and_summary_paging(self):
        command = "music/tracks/library_items"
        self.assertNotIn("last_played", self.api(command, limit=1)[0])
        tracks = self.api(command, summary=False)
        self.assertEqual(len(tracks), 250)
        self.assertGreater(len({t["artists"][0]["name"] for t in tracks}), 50)
        played = [t for t in tracks if t["last_played"]]
        self.assertEqual(len(played), 200)
        self.assertEqual(self.api(command, played_only=True, summary=False, offset=97, limit=9),
                         played[97:106])
        self.assertEqual(self.api(command, played_only=True, offset=200), [])
        for direction in ("asc", "desc"):
            ordered = self.api(command, played_only=True, summary=False, sort_field="last_played",
                               sort_direction=direction, offset=95, limit=12)
            expected = sorted(played, key=lambda t: t["last_played"], reverse=direction == "desc")
            self.assertEqual(ordered, expected[95:107])
        shuffled = self.api(command, summary=False, order_by="random")
        self.assertNotEqual(shuffled, tracks)
        self.assertEqual(self.api(command, summary=False, order_by="random", offset=50, limit=15),
                         shuffled[50:65])
        ages = [(self.now.return_value - t["last_played"]) / 86400 for t in played]
        for lower, upper in [(0, 14), (14, 30), (60, 90), (90, 365)]:
            self.assertEqual(sum(lower <= days < upper for days in ages), 50)
        self.assertTrue(all(t["play_count"] == 0 for t in tracks if not t["last_played"]))
        recent = self.api("music/recently_played_items", limit=100, media_types=["track"],
                          played_after_timestamp=int(self.now.return_value) - 14 * 86400)
        self.assertEqual(len(recent), 50)
        newest = sorted(played, key=lambda t: -t["last_played"])[:50]
        self.assertEqual([t["uri"] for t in recent], [t["uri"] for t in newest])
        self.assertNotIn("last_played", recent[0])
        self.assertNotIn("artists", recent[0])
        self.assertEqual(self.api("music/recently_played_items", media_types=["album"]), [])
        self.assertEqual(self.server.fixture.playback.writes, [])

    def test_recent_plays_exclude_the_exact_two_week_boundary(self):
        cutoff = int(self.now.return_value) - 14 * 86400
        fixture = self.server.fixture
        fixture.library = [dict(t, last_played=cutoff + delta)
                           for t, delta in zip(fixture.library, (-1, 0, 1))]
        recent = self.api("music/recently_played_items", media_types=["track"],
                          played_after_timestamp=cutoff)
        self.assertEqual(fixture.recent_after, cutoff)
        self.assertEqual([t["uri"] for t in recent], [fixture.library[2]["uri"]])

    def test_mixed_catalog_append_validates_all_and_preserves_order(self):
        playlists = self.api("music/playlists/library_items", search="YouTube Music")
        self.assertEqual([p["name"] for p in playlists], ["Liked Music (YouTube Music)",
                                                         "My Supermix (YouTube Music)",
                                                         "Replay Mix (YouTube Music)"])
        songs = "music/playlists/playlist_tracks"
        lists = [self.api(songs, item_id=p["item_id"], provider_instance_id_or_domain="library")
                 for p in playlists]
        self.assertEqual(self.api(songs, item_id="8", provider_instance_id_or_domain="library",
                                  offset=31, limit=5), lists[0][31:36])
        self.assertTrue(set(t["uri"] for t in lists[0]) & set(t["uri"] for t in lists[1]))
        library = self.api("music/tracks/library_items", summary=False)
        self.assertEqual(lists[0][0]["name"], library[180]["name"])
        self.assertNotEqual(lists[0][0]["uri"], library[180]["uri"])
        before = self.api("player_queues/items")
        chosen = [library[10], lists[0][114], lists[1][-1], lists[2][3]]
        uris = [t["uri"] for t in chosen]
        self.api("player_queues/play_media", option="add", media=uris + ["invalid"], status=400)
        self.assertEqual(self.api("player_queues/items"), before)
        self.api("player_queues/play_media", option="add", media=uris)
        after = self.api("player_queues/items")
        self.assertEqual(after[:len(before)], before)
        self.assertEqual([r["media_item"] for r in after[len(before):]], chosen)

    def test_autopilot_candidates_include_old_favorites_unknowns_youtube_and_requests(self):
        fixture = self.server.fixture = ma.Fixture("autopilot")
        library = self.api("music/tracks/library_items", summary=False, limit=1000)
        self.assertEqual(len(library), 750)
        old = self.now.return_value - 180 * 86400
        self.assertEqual(sum(t.get("favorite", False) and 0 < t["last_played"] <= old for t in library), 150)
        self.assertEqual(sum(not t["last_played"] for t in library), 150)
        self.assertEqual({tuple(t.get("metadata", {}).get("genres", [])) for t in library},
                         {("Ambient",), ("Dance",), ("Rock",), ()})
        playlists = self.api("music/playlists/library_items")
        candidates = []
        for name in ("Liked Music (YouTube Music)", "My Supermix (YouTube Music)", "PartyDeck Requests"):
            playlist = next(p for p in playlists if p["name"] == name)
            tracks = self.api("music/playlists/playlist_tracks", item_id=playlist["item_id"],
                              provider_instance_id_or_domain="library")
            candidates.append(tracks[-1]["uri"])
        self.assertTrue(all(uri.startswith("ytmusic://") for uri in candidates[:2]))
        self.assertEqual(len(fixture.saved_requests), 30)
        self.assertEqual(fixture.save_attempts, 0)
        self.api("player_queues/play_media", option="add", media=candidates)
        added = self.api("player_queues/items", offset=3)
        self.assertEqual([r["media_item"]["uri"] for r in added], candidates)

    def test_autopilot_clock_pause_seek_and_cross_source_reset(self):
        self.server.fixture = ma.Fixture("autopilot")
        p = self.server.fixture.playback
        first = self.api("player_queues/get")["current_item"]
        self.assertEqual(first["media_item"]["uri"], "library://track/10183")
        self.now.return_value += 27
        second = self.api("player_queues/get")
        self.assertEqual(second["current_item"]["media_item"]["uri"], "ytmusic://track/song-184")
        self.assertEqual(second["elapsed_time"], 3)
        p.jump(1, elapsed=12, playing=False)
        self.now.return_value += 50
        paused = self.api("player_queues/get")
        self.assertEqual((paused["elapsed_time"], paused["state"]), (12, "paused"))
        p.jump(2, elapsed=21)
        self.now.return_value += 3
        end = self.api("player_queues/get")
        self.assertEqual((end["ended"], end["state"], end["current_index"]), (True, "idle", 2))
        p.short_queue(remaining=1, youtube=True)
        other = self.api("player_queues/get")["current_item"]
        self.assertNotEqual(other["queue_item_id"], first["queue_item_id"])
        self.assertEqual(other["name"], first["name"])
        self.assertEqual(other["media_item"]["uri"], "ytmusic://track/song-183")
        self.assertFalse(p.writes)

    def test_autopilot_switched_queue_rejects_stale_append_and_reports_modes(self):
        self.server.fixture = ma.Fixture("autopilot")
        p = self.server.fixture.playback
        p.short_queue(remaining=1, duration=10, queue_id="other-room", shuffle=True, repeat="one")
        self.assertEqual(self.api("party/player"), "other-room")
        add = dict(option="add", media=["library://track/10003"])
        self.api("player_queues/play_media", **add, status=404)
        self.assertFalse(p.writes)
        self.now.return_value += 15
        queue = self.api("player_queues/get", queue_id="other-room")
        self.assertEqual((queue["current_index"], queue["elapsed_time"]), (0, 5))
        self.assertEqual((queue["shuffle_enabled"], queue["repeat_mode"]), (True, "one"))
        self.api("player_queues/play_media", queue_id="other-room", **add)
        p.inject_guest("First")
        rows = self.api("player_queues/items", queue_id="other-room")
        self.assertEqual([r["queue_id"] for r in rows], ["other-room"] * 4)
        self.assertEqual(rows[1]["media_item"]["name"], "First")
        p.short_queue(remaining=1, duration=10, repeat="all")
        self.now.return_value += 23
        wrapped = self.api("player_queues/get")
        self.assertEqual((wrapped["current_index"], wrapped["elapsed_time"]), (0, 3))
        self.assertEqual(len(p.writes), 1)

    def test_autopilot_endless_mix_keeps_buffer_tail_and_later_guest_priority(self):
        self.server.fixture = ma.Fixture("autopilot")
        p = self.server.fixture.playback
        self.assertFalse(self.api("player_queues/get")["is_dynamic"])
        p.short_queue(remaining=30, dynamic=True)
        p.buffered = True
        p.jump(5, elapsed=9)
        before = self.api("player_queues/get")
        self.assertTrue(before["is_dynamic"] and before["shuffle_enabled"])
        rows = self.api("player_queues/items")
        pos = before["last_locked_index"] + 1
        self.assertEqual(pos, 7)
        uri = "ytmusic://track/song-815"
        self.api("player_queues/play_media", option="next", media=[uri])
        self.assertEqual(self.api("player_queues/get"), {**before, "items": len(rows) + 1})
        pilot = self.api("player_queues/items", offset=pos, limit=1)[0]
        self.assertEqual(pilot["media_item"], p.catalog[uri])
        self.assertFalse(pilot["extra_attributes"])
        guest = p.inject_guest("Requested")
        boost = p.inject_guest("Boosted", boosted=True)
        after = self.api("player_queues/items")
        self.assertEqual(after[:pos], rows[:pos])
        self.assertEqual(after[pos:pos + 2], [boost, guest])
        self.assertEqual(after[pos + 2], {**pilot, "index": pos + 2})
        self.assertEqual(after[pos + 3:], [{**row, "index": row["index"] + 3} for row in rows[pos:]])
        self.assertEqual(self.api("player_queues/get"), {**before, "items": len(rows) + 3})

    def test_autopilot_lost_add_acknowledgement_keeps_one_batch(self):
        fixture = self.server.fixture = ma.Fixture("autopilot")
        fixture.fail_after_add = True
        songs = ["library://track/10002", "ytmusic://track/song-205"]
        guest = fixture.playback.inject_guest("Priority", boosted=True)
        self.api("player_queues/play_media", option="add", media=songs, status=503)
        self.assertFalse(fixture.fail_after_add)
        self.assertEqual(len(fixture.playback.writes), 1)
        self.api("player_queues/play_media", option="add", media=["library://track/10003"])
        rows = self.api("player_queues/items")
        self.assertEqual(rows[1], guest)
        self.assertEqual([r["media_item"]["uri"] for r in rows[4:]], songs + ["library://track/10003"])

    def test_guest_request_playlist_survives_duplicate_uris_and_replays(self):
        self.server.fixture = ma.Fixture("long-queue")
        fixture = self.server.fixture
        first = fixture.playback.inject_guest("First")
        boost = fixture.playback.inject_guest("Boost", boosted=True)
        original = self.api("player_queues/get")
        self.assertIsNone(fixture.request_playlist)
        self.assertEqual(fixture.saved_requests, [])
        playlist = self.api("music/playlists/create_playlist", name="PartyDeck Requests",
                            provider_instance_or_domain="builtin", media_types=["track"])
        self.assertEqual(playlist["provider_mappings"][0]["provider_domain"], "builtin")
        self.assertTrue(playlist["is_editable"])
        self.assertEqual(self.api("music/playlists/library_items", search="PartyDeck"), [playlist])
        args = {"item_id": playlist["item_id"], "provider_instance_id_or_domain": "library"}
        self.assertEqual(self.api("music/playlists/playlist_tracks", **args), [])
        uris = [item["media_item"]["uri"] for item in (first, boost)]
        for _ in range(2):
            task = self.api("music/playlists/add_playlist_tracks", db_playlist_id=playlist["item_id"],
                            uris=uris)
            self.assertIn("task_id", task)
        self.assertEqual(fixture.saved_requests, [first["media_item"], boost["media_item"]])
        self.assertEqual(self.api("music/playlists/playlist_tracks", **args, offset=1, limit=1),
                         [boost["media_item"]])
        self.assertEqual(self.api("player_queues/get"), original)
        self.assertEqual(fixture.playback.writes, [])
        self.api("player_queues/play_media", media=playlist["uri"], option="add")
        added = self.api("player_queues/items", offset=original["items"])
        self.assertEqual([row["media_item"]["uri"] for row in added], uris)
        self.assertFalse(any(row["extra_attributes"]["party_guest"] for row in added))

    def test_recap_exports_stay_separate_from_the_queue_and_requests(self):
        self.server.fixture = fixture = ma.Fixture("autopilot")
        requests = list(fixture.saved_requests)
        current = self.api("player_queues/get")
        before = list(fixture.playback.items)
        create = "music/playlists/create_playlist"
        title = "PartyDeck 2026-01-01 2100 abcd1234"
        fixture.allow_write = False
        self.api(create, name=title, status=403)
        self.assertFalse(fixture.memory_playlists)
        fixture.allow_write = True
        first = self.api(create, name=title, provider_instance_or_domain="builtin")
        self.api(create, name=title, status=400)
        second = self.api(create, name="PartyDeck 2026-01-01 2100 abcdef12")
        self.assertNotEqual(first["item_id"], second["item_id"])
        self.assertEqual(self.api("music/playlists/library_items", search=title), [first])
        tracks = list(fixture.library[:151])
        args = {"db_playlist_id": first["item_id"], "uris": [t["uri"] for t in tracks]}
        fixture.fail_after_save = True
        self.api("music/playlists/add_playlist_tracks", **args, status=503)
        self.assertEqual(self.api("music/playlists/playlist_tracks", item_id=first["item_id"],
                                  provider_instance_id_or_domain="library", offset=125, limit=125), tracks[125:])
        self.assertEqual(fixture.memory_playlists, {title: tracks, second["name"]: []})
        self.assertEqual(fixture.saved_requests, requests)
        self.assertEqual(fixture.playback.items, before)
        self.assertEqual(self.api("player_queues/get"), current)
        self.assertEqual(fixture.playback.writes, [])

    def test_request_playlist_write_scope_and_destination(self):
        fixture = self.server.fixture
        create = "music/playlists/create_playlist"
        add = "music/playlists/add_playlist_tracks"
        args = {"name": "PartyDeck Requests", "provider_instance_or_domain": "builtin"}
        fixture.allow_write = False
        self.api(create, **args, status=403)
        self.assertIsNone(fixture.request_playlist)
        fixture.allow_write = True
        self.api(create, name="Guest Requests", status=400)
        self.api(create, name=args["name"], provider_instance_or_domain="ytmusic", status=400)
        playlist_id = self.api(create, **args)["item_id"]
        self.api(create, **args, status=400)
        self.api(add, db_playlist_id="8", uris=["library://track/0"], status=400)
        self.api(add, db_playlist_id=playlist_id, uris=["library://track/0", "bad"], status=400)
        self.api(add, db_playlist_id=playlist_id, uris=[], status=400)
        fixture.allow_write = False
        self.api(add, db_playlist_id=playlist_id, uris=["library://track/0"], status=403)
        self.assertEqual(self.api("music/playlists/playlist_tracks", item_id=playlist_id,
                                  provider_instance_id_or_domain="library"), [])
        self.assertEqual(fixture.saved_requests, [])
        self.assertEqual(fixture.playback.writes, [])

    def test_empty_queue_then_append_and_play(self):
        self.server.fixture = ma.Fixture("empty-queue")
        for action in ("play", "next", "pause", "previous", "play_pause"):
            self.api("player_queues/" + action)
        empty = self.api("player_queues/get")
        self.assertEqual(empty["state"], "idle")
        self.assertIsNone(empty["current_index"])
        self.assertIsNone(empty["current_item"])
        self.assertEqual(self.api("player_queues/items"), [])
        self.api("player_queues/play_media", media=ma.PLAYLISTS[0]["uri"], option="add")
        self.assertEqual(self.api("player_queues/get")["items"], 3)
        self.api("player_queues/play_pause")
        current = self.api("player_queues/get")
        self.assertEqual((current["current_index"], current["state"]), (0, "playing"))
        self.assertFalse(any(row["extra_attributes"]["party_guest"]
                             for row in self.api("player_queues/items")))

    def test_transport_and_previous_five_second_boundary(self):
        self.api("player_queues/next")
        self.assertEqual(self.api("player_queues/get")["current_index"], 3)
        self.now.return_value += 5
        self.api("player_queues/previous")
        restarted = self.api("player_queues/get")
        self.assertEqual((restarted["current_index"], restarted["elapsed_time"]), (3, 0))
        self.now.return_value += 4.9
        self.api("player_queues/previous")
        self.assertEqual(self.api("player_queues/get")["current_index"], 2)
        self.api("player_queues/play_pause")
        self.now.return_value += 120
        paused = self.api("player_queues/get")
        self.assertEqual((paused["elapsed_time"], paused["state"]), (0, "paused"))
        self.api("player_queues/play")
        self.now.return_value += 244
        self.api("player_queues/pause")
        advanced = self.api("player_queues/get")
        self.assertEqual((advanced["current_index"], advanced["elapsed_time"]), (3, 1))

    def test_invalid_commands_do_not_mutate_session(self):
        before = self.api("player_queues/get")
        self.api("player_queues/next", queue_id="other-room", status=404)
        self.api("player_queues/play_media", media=ma.PLAYLISTS[0]["uri"], option="replace", status=400)
        self.api("player_queues/play_media", media="unknown", option="add", status=400)
        self.api("player_queues/items", offset=-1, status=400)
        self.api("player_queues/unknown", status=400)
        self.request("/api", {"command": "player_queues/next", "args": []}, status=400)
        self.assertEqual(self.api("player_queues/get"), before)


if __name__ == "__main__":
    unittest.main()

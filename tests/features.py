"""Exercise the installed APK through TV controls against a loopback-only fixture."""
import time
from mock_ma import Fixture, catalog_track


class SearchFixture(Fixture):
    def __init__(self):
        super().__init__("autopilot")
        self.pages = []

    def playlist(self, action, args):
        if action == "playlist_tracks" and str(args["item_id"]) == "8":
            self.pages.append((args.get("offset", 0), args["limit"], args.get("random_seed")))
        return super().playlist(action, args)


def verify(server, keys, wait_for, restart, capture):
    up, down, left, right, ok = "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "DPAD_CENTER"

    def settings(index):
        keys(up, ok, up, *([right] * index), ok)

    def next_song():
        keys(right, ok, left)

    def save():
        keys(down, ok)
        assert wait_for("Save playlist?", "2 unique songs") == "Cancel"
        keys(right, ok)

    fixture = SearchFixture()
    p = fixture.playback
    p.short_queue(remaining=4, duration=180, playing=False)
    fixture.library = [p.catalog["library://track/10001"]]
    fixture.saved_requests.clear()
    # The first page repeats one eligible song heard 15 days ago. Its library
    # and YouTube versions count once, leaving nine slots for page two.
    first = catalog_track(1, "ytmusic")
    fresh = [catalog_track(i, "ytmusic") for i in range(1100, 1109)]
    p.playlists["library://playlist/8"] = [first] * 150 + fresh
    p.playlists["library://playlist/9"] = []
    p.catalog.update((t["uri"], t) for t in [first, *fresh])
    server.fixture = fixture
    wait_for("PAUSED", "Catalog Song 184", exact=("4 songs",))
    settings(2)
    assert wait_for("Deep Search", "Start AutoPilot") == "Social"
    keys(down, ok)
    wait_for("AutoPilot · Social", "PAUSED")
    p.jump(0)
    wait_for("AutoPilot · Social", exact=("14 songs",), timeout=40)
    assert len(fixture.pages) == 2 and fixture.pages[0][2] is not None
    assert fixture.pages == [(i, 150, fixture.pages[0][2]) for i in (0, 150)], fixture.pages
    assert {t["uri"] for t in [first, *fresh]} == {r["media_item"]["uri"] for r in p.items[5:]}
    assert len(p.writes) == 1 and p.writes[0][0] == "play_media"
    print("PASS 15-day song plus nine more YouTube songs on page two, same seed, one append", flush=True)

    # Skip only an acknowledged AutoPilot pick. A guest can still request it later.
    p.jump(5)
    pick = p.items[5]["media_item"]
    wait_for(pick["name"], exact=("9 songs",))
    next_song()
    wait_for(p.items[6]["media_item"]["name"], exact=("8 songs",))
    assert p.index == 6 and p.writes[-1][0] == "next"
    if restart:
        restart()
        wait_for("AutoPilot · Social", exact=("8 songs",))
    settings(3)
    wait_for("Party memory", "1 song on hold", "Reset skips")
    capture("hold")
    keys("BACK", "BACK")
    wait_for("Up next")
    # Provide exactly ten previously unheard library songs. The only disallowed
    # one is a local copy of the skipped YouTube song with a different URI.
    number = int(pick["item_id"].split("-")[-1])
    choices = [catalog_track(i, source="emby") for i in [number, *range(1200, 1209)]]
    for t in choices:
        t["last_played"] = int(time.time()) - 100 * 86400
    fixture.library = choices
    p.catalog.update((t["uri"], t) for t in choices)
    p.playlists["library://playlist/8"] = []
    p.short_queue(remaining=1, duration=180, start=415)
    wait_for("Catalog Song 416", exact=("10 songs",), timeout=36)
    assert {r["media_item"]["uri"] for r in p.items[2:]} == {t["uri"] for t in choices[1:]}
    print("PASS early Next suppresses the local alias in a new refill", flush=True)

    # A guest boost on a verified pick protects it from skip learning as well.
    p.items[2]["extra_attributes"].update(party_guest=True, party_boosted=True)
    p.jump(2)
    wait_for(p.items[2]["media_item"]["name"], exact=("8 songs",))
    next_song()
    wait_for(p.items[3]["media_item"]["name"], exact=("7 songs",))
    p.short_queue(remaining=2, duration=20, playing=False)
    p.items[0]["extra_attributes"].update(party_guest=True, party_boosted=True)
    p.items[1]["extra_attributes"].update(party_guest=True)
    # The third listen is the local edition of the second recording.
    replay = catalog_track(184, source="emby")
    replay["duration"] = 20
    p.items[2]["media_item"] = replay
    p.items[2]["name"] = p.items[1]["name"]
    wait_for("Catalog Song 184", "PAUSED", exact=("2 songs",))
    settings(2)
    wait_for("History only", "Apply mode")
    keys(down, right, ok)
    wait_for("History only", "PAUSED")
    writes = list(p.writes)
    p.jump(0)
    wait_for("NOW PLAYING", "Catalog Song 184", exact=("2 songs",))
    wait_for("Catalog Song 185", exact=("1 song",), timeout=30)
    wait_for("Catalog Song 185", exact=("0 songs",), timeout=30)
    wait_for("READY TO PLAY", timeout=30)
    if restart:
        restart()
        wait_for("History only", "READY TO PLAY")
    settings(3)
    wait_for("3 plays", "1 song on hold", "In progress", "2 requests")
    capture("memory")
    keys(ok)
    assert wait_for("Save playlist", "End party", "2 requests (1 boost)", "2 Local",
                    "1 YouTube Music", "Catalog Song 184", "Catalog Song 185",
                    exact=("Boosted", "Request")) == "Back"
    capture("recap")
    print("PASS guest skip ignored, three counted listens, boost and source attribution", flush=True)

    fixture.allow_write = False
    save()
    wait_for("library write access")
    assert not fixture.memory_playlists and not fixture.save_attempts
    keys("BACK")
    wait_for("End party")
    fixture.allow_write = True
    fixture.fail_after_save = True
    save()
    wait_for("Saved to PartyDeck", "End party")
    capture("saved")
    save()
    wait_for("Saved to PartyDeck")
    assert len(fixture.memory_playlists) == 1 and fixture.save_attempts == 1
    assert not fixture.saved_requests
    saved = next(iter(fixture.memory_playlists.values()))
    assert [t["uri"] for t in saved] == [r["media_item"]["uri"] for r in p.items[:2]]
    # A matching title alone cannot authorize adding to someone else's playlist.
    next(iter(fixture._memory_metadata.values()))["access"]["owner"] = "someone-else"
    save()
    wait_for("different playlist")
    assert fixture.save_attempts == 1
    keys("BACK")
    wait_for("End party")
    print("PASS permission denial, lost save reply, deduplication, repeat save and owner conflict", flush=True)

    keys(down, right, ok)
    assert wait_for("End party?") == "Cancel"
    keys(right, ok)
    wait_for("View recap", "1 song on hold", absent=("In progress",))
    keys(down, ok)
    assert wait_for("Reset skips?") == "Cancel"
    keys(right, ok)
    wait_for("0 songs on hold", "3 plays")
    keys(ok)
    wait_for("Forget party", absent=("End party",))
    keys(down, right, ok)
    assert wait_for("Forget party?") == "Cancel"
    keys(right, ok)
    wait_for("No parties yet")
    keys("BACK", "BACK")
    wait_for("Up next")
    if restart:
        restart()
        wait_for("READY TO PLAY")
    settings(3)
    wait_for("No parties yet", "0 songs on hold")
    keys("BACK", "BACK")
    wait_for("Up next")
    settings(2)
    wait_for("View history")
    keys(down, right, right, ok)
    wait_for("Listening history", "3 plays")
    assert p.writes == writes and len(saved) == 2
    print("PASS end / reset / forget leave the queue, history and playlist intact", flush=True)

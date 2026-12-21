"""Exercise Start fresh using D-pad controls and a simulated 814-song queue."""
import time
from copy import deepcopy

from mock_ma import Fixture


def verify(server, keys, wait_for, restart, capture):
    up, down, right, ok = "DPAD_UP", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER"

    def menu():
        keys(up, ok, up, right, right, ok)
        assert wait_for("Start fresh", "History only", "View history") == "Social"

    def preview():
        keys(down, right, right, right, ok)
        assert wait_for("Start fresh with AutoPilot?", "Social", "2 boosts", "2 requests",
                        "306 on standby", "10 fresh songs", timeout=40) == "Cancel"

    def ids(rows):
        return [row["queue_item_id"] for row in rows]

    def unchanged(rows, expected):
        # Check every field including tags and queue IDs. Only the index can move.
        assert ids(rows) == ids(expected), "Original queue IDs lost, replaced or reordered"
        assert all(row == {**old, "index": row["index"]} for row, old in zip(rows, expected))

    def check_batch(picks, writes):
        assert all(action in ("play_media", "move_item") for action, _ in writes), writes
        append, = [args for action, args in writes if action == "play_media"]
        assert append["option"] == "add" and len(append["media"]) == 10
        assert [row["media_item"]["uri"] for row in picks] == append["media"]
        assert all(not row["extra_attributes"].get("party_guest") for row in picks)
        assert len(set(ids(p.items))) == len(p.items)
        assert [row["index"] for row in p.items] == list(range(len(p.items)))

    fixture = Fixture("fresh")
    p = fixture.playback
    original = deepcopy(p.items)
    guests = [original[i] for i in (505, 756, 655, 813)]
    standby = [row for row in original[504:] if not row["extra_attributes"]["party_guest"]]
    assert len(standby) == 306 and guests[2]["media_item"] == guests[3]["media_item"]
    server.fixture = fixture
    wait_for("NOW PLAYING", "Long Track 504", exact=("310 songs",))
    menu()
    preview()
    capture("fresh")
    keys(ok)
    assert wait_for("View history", "Start AutoPilot") == "Social"
    assert p.items == original and not p.writes
    print("PASS 814 rows / 3 upcoming pages / Cancel leaves the entire queue intact", flush=True)

    preview()
    keys(right, ok)
    wait_for("Long Track 504", "AutoPilot · Social", "First Boost", "Late Boost", "Repeat Request",
             exact=("320 songs", "Boosted", "Request"), timeout=55)
    capture("fresh-result")
    assert p.playing and p.index == 503 and p.items[:504] == original[:504]
    unchanged(p.items[504:508], guests)
    first = deepcopy(p.items[508:518])
    check_batch(first, p.writes)
    unchanged(p.items[518:], standby)
    print("PASS two boosts / two identical requests with distinct IDs / 10 picks / 306 on standby", flush=True)

    # A real phone insertion at row 501 is behind playback. Recovery inserts
    # a second, untagged queue entry and places it after both older boosts.
    phone = p.inject_guest("Phone boost", boosted=True)
    wait_for("Long Track 504", "First Boost", "Late Boost", "Phone boost", exact=("321 songs",), timeout=24)
    assert p.index == 504 and p.items[500] is phone
    recovered = p.items[507]
    assert recovered["media_item"] == phone["media_item"] and not recovered["extra_attributes"]
    assert recovered["queue_item_id"] != phone["queue_item_id"]
    unchanged(p.items[505:507] + p.items[508:510], guests)
    unchanged(p.items[510:], first + standby)
    # Only the recovered copy in the next three rows can supply the Boosted badge.
    p.jump(506)
    wait_for("Late Boost", "Phone boost", "Repeat Request", exact=("319 songs", "Boosted", "Request"))
    writes = list(p.writes)
    if restart:
        restart()
        wait_for("AutoPilot · Social", "Late Boost", "Phone boost", "Repeat Request",
                 exact=("319 songs", "Boosted", "Request"))
        assert p.writes == writes
    print("PASS late phone boost recovered with badge ahead of both identical requests", flush=True)

    # The next ordinary song is already a fresh pick. A boost for that URI
    # should move the existing entry ahead of both requests without a NEXT.
    target = first[0]
    matched = p.inject_guest("Already lined up", boosted=True, uri=target["media_item"]["uri"])
    wait_for("Late Boost", "Phone boost", target["media_item"]["name"], "Repeat Request",
             exact=("319 songs", "Boosted", "Request"), timeout=24)
    assert p.index == 507 and p.items[500] is matched and p.items[508] is recovered
    unchanged(p.items[509:], [target] + guests[2:] + first[1:] + standby)
    move, = p.writes[len(writes):]
    assert move[0] == "move_item" and move[1]["queue_item_id"] == target["queue_item_id"]
    assert move[1]["pos_shift"] == -2
    writes = list(p.writes)
    print("PASS boosted existing pick keeps its ID ahead of both requests without an extra copy", flush=True)

    # Three fresh picks still precede standby. The fourth row is for the
    # Final Rack display only and must not start an AutoPilot refill.
    p.jump(517)
    assert ids(p.items[518:522]) == ids(first[-3:] + standby[:1])
    wait_for("AutoPilot · Social", first[-4]["media_item"]["name"], exact=("309 songs",),
             absent=(standby[0]["media_item"]["name"],))
    menu()
    wait_for("Start fresh is active. AutoPilot picks play before standby songs.")
    assert p.writes == writes
    keys("BACK", "BACK")
    print("PASS fourth display row cannot trigger an early standby refill", flush=True)

    # Leave just one fresh pick ahead despite 307 total upcoming rows.
    p.jump(519)
    prefix = deepcopy(p.items[:521])
    wait_for("AutoPilot · Social", first[-2]["media_item"]["name"], exact=("317 songs",), timeout=55)
    assert p.playing and p.index == 519 and p.items[:521] == prefix
    second = deepcopy(p.items[521:531])
    check_batch(second, p.writes[len(writes):])
    assert len({row["media_item"]["uri"] for row in first + second}) == 20
    unchanged(p.items[531:], standby)
    print("PASS second AutoPilot refill stays ahead of the untouched standby tracks", flush=True)

    before = deepcopy(p.items)
    writes = list(p.writes)
    menu()
    keys(down, right, ok)
    wait_for("History only", "Up next")
    p.jump(530)
    wait_for("History only", second[-1]["media_item"]["name"], exact=("306 songs",))
    time.sleep(10)  # Cover another planning poll and its potential write.
    assert p.items == before and p.writes == writes
    print("PASS History only stops refills without modifying the queue", flush=True)

    server.fixture = changed = Fixture("fresh")
    wait_for("History only", "Long Track 504", exact=("310 songs",))
    menu()
    preview()
    with changed.playback.lock:
        changed.playback.items[800]["extra_attributes"].update(party_guest=True, party_boosted=True)
        before = deepcopy(changed.playback.items)
    keys(right, ok)
    wait_for("Queue changed", timeout=35)
    assert not changed.playback.writes and changed.playback.items == before
    print("PASS late guest tag beyond row 500 invalidates confirmation without a write", flush=True)

    # A phone can still arrive after the last preflight read. The server has
    # committed one move when this occurs. No reverse move or retry is safe.
    keys("BACK", "BACK", "BACK")
    wait_for("History only", "Long Track 504")
    live = Fixture("fresh")
    p = live.playback
    p.items[503]["media_item"]["name"] = "During a move"
    server.fixture = live
    wait_for("During a move", "History only", exact=("310 songs",))
    original = deepcopy(p.items)
    moves = []
    real = p.command

    def arrive(name, args):
        result = real(name, args)
        if name == "move_item" and not moves:
            moves.append(p.inject_guest("Concurrent boost", boosted=True))
        return result

    p.command = arrive
    menu()
    preview()
    keys(right, ok)
    wait_for("Check the queue", timeout=40)
    assert moves and p.items[500] is moves[0]
    assert set(ids(original)).issubset(set(ids(p.items)))
    assert sum(action == "play_media" and args["option"] == "add" for action, args in p.writes) == 1
    assert sum(action == "move_item" and args["queue_item_id"] in ids(original)
               for action, args in p.writes) == 1
    keys("BACK", "BACK", "BACK")
    wait_for("AutoPilot · Check queue", "During a move", "Concurrent boost", timeout=24)
    assert p.items[p.index]["queue_item_id"] == original[503]["queue_item_id"]
    assert len(p.items) == 826
    assert set(ids(original)).issubset(set(ids(p.items)))
    assert all(action in ("play_media", "move_item") for action, _ in p.writes)
    print("PASS simultaneous boost during move / old IDs preserved / stopped and recovered guest", flush=True)


def faults(server, keys, wait_for, restart, capture):
    """Use real TV controls and the local server. Never issue a playback command."""
    up, down, right, ok = "DPAD_UP", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER"

    def preview():
        keys(up, ok, up, right, right, ok)
        assert wait_for("Start fresh", "View history") == "Social"
        keys(down, right, right, right, ok)

    def frozen():
        fixture = Fixture("fresh")
        fixture.playback.jump(503, elapsed=32, playing=False)
        fixture.playback.buffered = True
        return fixture

    def identity(rows):
        return [row["queue_item_id"] for row in rows]

    paused = frozen()
    p = paused.playback
    server.fixture = paused
    wait_for("PAUSED", "Long Track 504", exact=("310 songs",))
    original = deepcopy(p.items)
    preview()
    assert wait_for("305 on standby", "2 boosts", "2 requests", "10 fresh songs", timeout=40) == "Cancel"
    # Change the buffered boundary with exactly the same songs and guest flags.
    p.buffered = False
    keys(right, ok)
    wait_for("Queue changed")
    assert not p.writes and p.items == original
    p.buffered = True
    keys("BACK", "BACK", "BACK")
    wait_for("PAUSED", "Long Track 504")
    preview()
    wait_for("305 on standby", "10 fresh songs", timeout=35)
    keys(right, ok)
    wait_for("PAUSED", "AutoPilot · Social", "Long Track 505", "First Boost", "Late Boost",
             exact=("320 songs",), timeout=45)
    capture("fresh-buffer")
    assert not p.playing and p.elapsed == 32 and p.index == 503 and p.items[:505] == original[:505]
    guests = [original[i] for i in (505, 756, 655, 813)]
    assert identity(p.items[505:509]) == identity(guests)
    assert identity(p.items[519:]) == identity([r for r in original[505:] if r not in guests])
    assert all(action in ("play_media", "move_item") for action, _ in p.writes)
    print("PASS locked row preserved / paused position retained / two boosts and both requests", flush=True)

    failed = frozen()
    failed.fail_after_add = True
    server.fixture = failed
    p = failed.playback
    original = deepcopy(p.items)
    wait_for("PAUSED", "Long Track 504", exact=("310 songs",))
    preview()
    wait_for("305 on standby", "10 fresh songs", timeout=40)
    keys(right, ok)
    wait_for("Check the queue", timeout=35)
    assert p.items[:814] == original and len(p.items) == 824 and len(p.writes) == 1
    assert p.writes[0][0] == "play_media" and p.writes[0][1]["option"] == "add"
    if restart:
        restart()
    else:
        keys("BACK", "BACK", "BACK")
    wait_for("AutoPilot · Check queue", "PAUSED", exact=("320 songs",))
    time.sleep(6)
    assert p.items[:814] == original and len(p.writes) == 1 and not p.playing
    print("PASS lost ADD reply / no duplicate batch, lost requests, moves or playback on restart", flush=True)

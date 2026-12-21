package app.partydeck;

import app.partydeck.RequestObserver.Item;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Guest history is driven by arrival of a raw tag, never by playback or a TV badge. */
public final class RequestObserverTest {
    private static Item song(String id, boolean guest) {
        return new Item(id, guest,
                new SmartMix.Track("ytmusic://track/" + id, id, "Artist", "YouTube Music", 0));
    }

    private static Item guest(String id) { return song(id, true); }
    private static List<Item> rows(Item... items) { return Arrays.asList(items); }

    private static void expect(List<SmartMix.Track> tracks, String... titles) {
        List<String> got = new ArrayList<>();
        for (SmartMix.Track track : tracks) got.add(track.title);
        if (!got.equals(Arrays.asList(titles)))
            throw new AssertionError("Expected " + Arrays.toString(titles) + ", got " + got);
    }

    private static void upcoming() {
        RequestObserver observer = new RequestObserver();
        Item current = song("current", false), existing = guest("before"), song = song("host", false);
        expect(observer.observe("a", rows(current, existing, song), rows()));
        Item first = guest("first"), second = guest("second");
        expect(observer.observe("a", rows(current, existing, first, second, song), rows()),
                "first", "second");
        Item boosted = guest("host");
        expect(observer.observe("a", rows(current, boosted, existing, first, second), rows()), "host");
        expect(observer.observe("a", rows(boosted, existing, second, first), rows()));
        // Moving an item in or out of view or changing its tags again is not an arrival.
        expect(observer.observe("a", rows(song), rows()));
        expect(observer.observe("a", rows(boosted, first, existing), rows()));
        expect(observer.observe("a", rows(boosted, guest(""), new Item("missing", true, null)), rows()));
    }

    private static void misplaced() {
        RequestObserver observer = new RequestObserver();
        Item current = song("504", false), anchor = song("501", false);
        List<Item> front = rows(current, song("505", false));
        Item old = guest("historical"), first = guest("first"), second = guest("second");
        expect(observer.observe("a", front, rows(anchor, old, song("503", false))));
        List<Item> history = rows(second, first, anchor, old, song("503", false));
        expect(observer.observe("a", front, history), "first", "second");
        Item copy = new Item("first-copy", false, first.track);
        expect(observer.observe("a", rows(current, copy), history));
        // A track transition extends the back of the history window.
        expect(observer.observe("a", rows(copy), rows(second, first, anchor, old, current)));
        expect(observer.observe("a", rows(copy), rows(guest("third"), second, first, anchor)), "third");
        // Missing anchors, non-guest prefixes and repeated IDs cannot prove a fresh request.
        expect(observer.observe("a", front, rows(guest("unrelated"), old)));
        expect(observer.observe("a", front, rows(guest("unknown"), anchor, guest("unrelated"))));
        expect(observer.observe("a", front, rows(guest("bad"), guest("bad"), guest("unknown"))));
        expect(observer.observe("a", front, rows()));
        expect(observer.observe("a", front, rows(guest("historical"), old)));
    }

    private static void boundaries() {
        RequestObserver observer = new RequestObserver();
        List<Item> active = rows(song("current", false));
        Item old = guest("old"), away = guest("away");
        expect(observer.observe("a", active, rows(old)));
        observer.pause();
        expect(observer.observe("a", rows(guest("absent")), rows(away, old)));
        expect(observer.observe("a", rows(guest("absent"), guest("back")), rows(away, old)), "back");
        expect(observer.observe("b", rows(guest("already")), rows(guest("another"), away)));
        expect(observer.observe("b", rows(guest("back"), guest("back")), rows()), "back");
        expect(observer.observe("", rows(guest("unknown")), rows()));
        expect(observer.observe("b", rows(guest("restart")), rows()));
    }

    private static void longParty() {
        RequestObserver observer = new RequestObserver();
        Item standing = guest("standing");
        List<Item> history = new ArrayList<>(rows(song("501", false)));
        expect(observer.observe("a", rows(standing), history));
        for (int burst = 0; burst < 40; burst++) {
            String[] titles = new String[32];
            for (int i = 0; i < titles.length; i++) {
                titles[i] = "guest-" + (burst * titles.length + i);
                history.add(0, guest(titles[i]));
            }
            history = new ArrayList<>(history.subList(0, 33));
            expect(observer.observe("a", rows(standing), history), titles);
            expect(observer.observe("a", rows(standing), history));
        }
    }

    public static void main(String[] args) {
        upcoming();
        misplaced();
        boundaries();
        longParty();
        System.out.println("PASS guest arrivals, boosts, history guards, pauses and 1,280 requests");
    }
}

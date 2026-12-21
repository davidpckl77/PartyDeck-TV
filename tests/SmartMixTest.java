package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Offline rediscovery tests. No Android, server credentials or listening data. */
public final class SmartMixTest {
    private static final long NOW = 1_800_000_000L, DAY = 86400L;
    private static final List<Track> NONE = Collections.emptyList();

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static Track song(String id, String title, String artist, int days) {
        return new Track("library://track/" + id, title, artist, "Library",
                days < 0 ? 0 : NOW - days * DAY);
    }

    private static List<Track> preview(List<Track> pool) {
        return SmartMix.select(pool, NONE, 100, NOW, 99);
    }

    private static void aliasesAndDates() {
        Track a = song("1", "Focus (2016 Remaster)", "Beyoncé", 200);
        Track b = new Track("ytmusic://track/x", "Focus - Live", "BEYONCE feat. Guest", "YT", 0);
        Track c = song("1", "Focus Radio", "Beyonce", 2);
        Track d = song("4", "Focus Radio", "Beyonce", 400);
        check(SmartMix.key(a).equals(SmartMix.key(b)), "Release names and credits");
        check(preview(Arrays.asList(b, a)).equals(Collections.singletonList(a)), "Keep known date");
        check(preview(Arrays.asList(b, a, d, c)).isEmpty(), "Recent copy joined by URI and title");
        check(SmartMix.allRecentlyPlayed(Arrays.asList(a,b), Arrays.asList(c), Collections.emptySet(), NOW),
                "A recent library play explains an undated copy through a shared URI");
        check(SmartMix.allRecentlyPlayed(Arrays.asList(a,b), NONE, Collections.singleton(b.uri), NOW),
                "A recent provider URI explains all copies");
        check(!SmartMix.allRecentlyPlayed(NONE, Arrays.asList(c), Collections.emptySet(), NOW),
                "No candidates is not the same as recently played");
        check(SmartMix.select(Arrays.asList(b, a, d), Arrays.asList(c), 100, NOW, 33).isEmpty(),
                "Exclusions follow both aliases");
        Track e = song("5", "Focus", "Another Artist", 14);
        Track f = song("6", "Focus (Part Two)", "Beyoncé", 15);
        Track g = song("7", "Unheard?", null, -1);
        Track h = song("8", "Unheard?", null, -1);
        Track future = new Track("x", "Future", "A", "", NOW + 1);
        Track recent = new Track("y", "Recent", "B", "", NOW - 14 * DAY + 1);
        check(!SmartMix.allRecentlyPlayed(Arrays.asList(e,recent), Arrays.asList(e), Collections.emptySet(), NOW),
                "Do not blame recent plays for a song at the exact cutoff");
        List<Track> few = preview(Arrays.asList(a, b, e, f, g, h, recent, future, null));
        check(few.size() == 5 && few.containsAll(Arrays.asList(a, e, f, g, h)),
                "Short pool, different artists, missing artist, 14-day boundary");
        check(SmartMix.select(Arrays.asList(recent), NONE, 1, NOW + 1, 99).contains(recent),
                "A song becomes eligible at the exact two-week mark");
        check(preview(NONE).isEmpty() && SmartMix.select(few, NONE, 0, NOW, 1).isEmpty(), "Empty inputs");
        check(preview(Arrays.asList(a, f, song("9", "Three", "Beyoncé", 31))).size() == 3,
                "Relax artist spacing if necessary");
    }

    private static void validate(List<Track> mix, Set<String> used) {
        Map<String, Integer> previous = new HashMap<>();
        int dated = 0, unknown = 0, veryOld = 0;
        check(mix.size() == 100, "100 tracks");
        for (int i = 0; i < mix.size(); i++) {
            Track t = mix.get(i);
            check(used.add(SmartMix.key(t)), "Duplicate across sessions");
            check(t.lastPlayed <= NOW - 14 * DAY, "Recent selection");
            Integer at = previous.put(t.artist, i);
            check(at == null || i - at > 10, "Artist too close");
            if (t.lastPlayed == 0) unknown++;
            else {
                dated++;
                if (t.lastPlayed <= NOW - 90 * DAY) veryOld++;
            }
        }
        check(dated == 85 && unknown == 15, "85 rediscoveries and 15 unknown");
        check(veryOld > 35, "Prefer longer absences");
        System.out.println("100 tracks: " + dated + " last heard 14+ days ago (" + veryOld
                + " at 90+ days), " + unknown + " unknown");
    }

    public static void main(String[] args) {
        aliasesAndDates();
        List<Track> pool = new ArrayList<>(), limited = new ArrayList<>();
        int[] dates = {14, 90, 28, -1, 13};
        for (int i = 0; i < 3000; i++) {
            Track t = song("t" + i, "Song " + i, "Artist " + (i % 97), dates[i % 5]);
            pool.add(t);
            if (dates[i % 5] == -1 || (dates[i % 5] == 14 && i < 50)) limited.add(t);
        }
        List<Track> first = preview(pool);
        check(first.equals(preview(pool)), "Same seed should preserve preview");
        check(!first.equals(SmartMix.select(pool, NONE, 100, NOW, 1)), "Vary with seed");
        Set<String> used = new HashSet<>();
        validate(first, used);
        validate(SmartMix.select(pool, first, 100, NOW, 99), used);
        int unknown = 0;
        for (Track t : preview(limited)) if (t.lastPlayed == 0) unknown++;
        check(unknown == 90, "Fill from unknown dates when only ten dated songs are eligible");
        System.out.println("PASS Smart Mix: 3,000 candidates, 2 previews, 200 distinct songs");
    }
}

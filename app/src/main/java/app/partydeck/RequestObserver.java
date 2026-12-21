package app.partydeck;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Watches raw Party tags before any recovered copies get TV-only badges. */
final class RequestObserver {
    static final class Item {
        final String id;
        final boolean guest;
        final SmartMix.Track track;

        Item(String id, boolean guest, SmartMix.Track track) {
            this.id = id == null ? "" : id;
            this.guest = guest;
            this.track = track;
        }
    }

    private static final int MAX_IDS = 512;
    private static final int MAX_PREFIX = 32;
    private final LinkedHashSet<String> seen = new LinkedHashSet<>();
    private String room = "", anchor = "";
    private boolean watching;

    void pause() {
        watching = false;
        anchor = "";
    }

    List<SmartMix.Track> observe(String queue, List<Item> upcoming, List<Item> misplaced) {
        List<SmartMix.Track> result = new ArrayList<>();
        if (queue == null || queue.isEmpty()) {
            pause();
            return result;
        }
        if (!room.equals(queue)) {
            pause();
            seen.clear();
            room = queue;
        }
        if (watching) {
            // A boost can turn an existing non-guest into a guest under the same ID.
            for (Item row : upcoming) collect(row, result);
            // Party inserts repeatedly at #501. Only a new, guest-only prefix
            // ending at the previous first ID establishes an arrival order.
            int added = prefixLength(misplaced);
            for (int i = added - 1; i >= 0; i--) collect(misplaced.get(i), result);
        }
        // Baseline both windows, including history exposed by a track change.
        // Refresh visible IDs so a long stay in the queue cannot evict them.
        remember(upcoming);
        remember(misplaced);
        while (seen.size() > MAX_IDS) seen.remove(seen.iterator().next());
        anchor = misplaced.isEmpty() ? "" : misplaced.get(0).id;
        watching = true;
        return result;
    }

    private int prefixLength(List<Item> rows) {
        if (anchor.isEmpty()) return 0;
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < rows.size() && i <= MAX_PREFIX; i++) {
            Item row = rows.get(i);
            if (anchor.equals(row.id)) return i;
            if (!row.guest || row.id.isEmpty() || !ids.add(row.id)) return 0;
        }
        return 0;
    }

    private void collect(Item row, List<SmartMix.Track> result) {
        if (row.guest && !row.id.isEmpty() && row.track != null && seen.add(row.id))
            result.add(row.track);
    }

    private void remember(List<Item> rows) {
        for (Item row : rows) {
            if (!row.guest || row.id.isEmpty()) continue;
            seen.remove(row.id);
            seen.add(row.id);
        }
    }
}

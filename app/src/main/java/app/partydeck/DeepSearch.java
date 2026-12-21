package app.partydeck;

import app.partydeck.SmartMix.Track;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** One read-only AutoPilot refill. Retain the same source order and seed across pages. */
final class DeepSearch {
    static final int PAGE = 150;
    private static final int EXTRA_PAGES = 3, ROTATION = 20;

    interface Source {
        // Add usable rows to the catalog. Return the raw page length, even when
        // all those rows were duplicates or unavailable, or zero if exhausted.
        int load(int offset) throws Exception;
    }

    private static final class Listing {
        final boolean youtube;
        final Source source;
        int offset;

        Listing(boolean youtube, Source source) {
            this.youtube = youtube;
            this.source = source;
        }
    }

    private final List<Listing> sources = new ArrayList<>();

    void continueAfter(int rows, boolean youtube, Source source) {
        if (rows == PAGE) sources.add(new Listing(youtube, source));
    }

    private static void checkActive() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private boolean expand(List<Track> rotation, int limit) throws Exception {
        if (sources.isEmpty()) return false;
        Set<String> artists = new HashSet<>();
        boolean youtube = false;
        for (Track t : rotation) {
            String artist = SmartMix.artistKey(t);
            if (!artist.isEmpty()) artists.add(artist);
            youtube |= PilotSelector.youtube(t);
        }
        boolean sparse = rotation.size() < Math.max(limit, ROTATION) || artists.size() <= PilotSelector.GAP;
        boolean changed = false;
        for (Iterator<Listing> it = sources.iterator(); it.hasNext(); ) {
            Listing listing = it.next();
            // Plenty of local picks can mask a depleted first page on YouTube.
            // In that case look only in playlists, without more library reads.
            if (!sparse && (youtube || !listing.youtube)) continue;
            checkActive();
            listing.offset += PAGE;
            int rows = listing.source.load(listing.offset);
            if (rows != PAGE || listing.offset >= EXTRA_PAGES * PAGE) it.remove();
            changed = true;
        }
        return changed;
    }

    List<Track> select(List<Track> pool, List<Track> omit, List<Track> tail, List<Track> history,
                       int limit, long now, long seed, int mode, int offset) throws Exception {
        if (limit <= 0) return new ArrayList<>();
        List<Track> fresh;
        do {
            checkActive();
            // Rebuild aliases each round. A later page can reveal a more recent
            // library date for an otherwise undated YouTube or saved track.
            fresh = PilotSelector.select(pool, omit, tail, history, Math.max(limit, ROTATION),
                    now, seed, mode, offset);
        } while (expand(fresh, limit));
        checkActive();
        return fresh.size() > limit ? new ArrayList<>(fresh.subList(0, limit)) : fresh;
    }
}

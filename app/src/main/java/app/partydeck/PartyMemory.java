package app.partydeck;

import app.partydeck.SmartMix.Track;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.regex.Pattern;

/** TV-local recaps of counted listens. Holds no queue item IDs or guest identities. */
final class PartyMemory {
    static final int MAX_PARTIES = 24, MAX_PLAYS = 3000;
    private static final long BREAK_SECONDS = 2 * 60 * 60;
    private static final int VERSION = 1;
    private static final Pattern PRIVATE_TEXT = Pattern.compile(
            "(?i)://|^(?:[a-z]:[\\\\/]|/|\\\\\\\\)|\\bbearer\\s|(?:token|signature|auth|password)=");
    private final ArrayDeque<Group> groups = new ArrayDeque<>();
    private UUID openScope;
    private int total;

    private static final class Entry {
        final Track track;
        final boolean guest, boost;

        Entry(Track track, boolean guest, boolean boost) {
            this.track = track;
            this.guest = guest || boost;
            this.boost = boost;
        }
    }

    private static final class Group {
        final UUID id;
        final String room, zone;
        final long start; // Keep the export name stable even if the oldest plays roll off.
        final ArrayDeque<Entry> entries = new ArrayDeque<>();

        Group(UUID id, String room, long start, String zone) {
            this.id = id;
            this.room = room;
            this.start = start;
            this.zone = zone;
        }

        boolean recent(long now) {
            long last = entries.getLast().track.lastPlayed;
            return now >= last && now - last < BREAK_SECONDS;
        }
    }

    /** Immutable snapshot. Dates are the first and last counted listens in Unix seconds. */
    static final class Party {
        final String id, room, zone;
        final long start, end;
        final boolean active;
        final List<Track> plays;
        private final byte[] flags;
        final int guests, boosts, local, youtube, library;

        boolean requested(int index) { return flags[index] != 0; }
        boolean boosted(int index) { return flags[index] == 2; }

        private Party(Group group, boolean active) {
            id = group.id.toString();
            room = group.room;
            zone = group.zone;
            start = group.start;
            end = group.entries.getLast().track.lastPlayed;
            this.active = active;
            List<Track> ordered = new ArrayList<>(group.entries.size());
            flags = new byte[group.entries.size()];
            int requests = 0, boosted = 0, files = 0, videos = 0;
            for (Entry e : group.entries) {
                flags[ordered.size()] = (byte)(e.boost ? 2 : e.guest ? 1 : 0);
                ordered.add(e.track);
                if (e.guest) requests++;
                if (e.boost) boosted++;
                if ("Local".equals(e.track.source)) files++;
                if ("YouTube Music".equals(e.track.source)) videos++;
            }
            plays = Collections.unmodifiableList(ordered);
            guests = requests;
            boosts = boosted;
            local = files;
            youtube = videos;
            library = plays.size() - local - youtube;
        }
    }

    private static String label(String value, String fallback) {
        String s = value == null ? "" : value.trim();
        if (s.isEmpty() || PRIVATE_TEXT.matcher(s).find()) return fallback;
        return s.length() <= 160 ? s : s.substring(0, 160);
    }

    private static Track safe(Track t) {
        String title = label(t.title, "Unknown track"), artist = label(t.artist, "");
        String source = "Local".equals(t.source) || "YouTube Music".equals(t.source)
                ? t.source : "Library";
        String uri = t.uri;
        if (uri.length() > 256 || !SmartMix.TRACK_URI.matcher(uri).matches()) {
            // Rebuild metadata-only keys so a raw path or signed URL cannot be persisted.
            uri = "song:" + SmartMix.key(new Track("", title, artist, source, 0));
        }
        return new Track(uri, title, artist, source, t.lastPlayed);
    }

    boolean record(String player, String queue, String room, Track play, boolean guest, boolean boost) {
        if (player == null || player.isEmpty() || queue == null || queue.isEmpty()
                || play == null || play.lastPlayed <= 0 || play.title.isEmpty() || play.uri.isEmpty())
            return false;
        // Stable across process restarts without saving raw player or queue identifiers.
        String scope = player.length() + ":" + player + queue.length() + ":" + queue + room;
        UUID key = UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8));
        if (!key.equals(openScope) || !groups.getLast().recent(play.lastPlayed)) {
            groups.addLast(new Group(UUID.randomUUID(), label(room, "Unknown room"), play.lastPlayed,
                    TimeZone.getDefault().getID()));
            openScope = key;
        }
        groups.getLast().entries.addLast(new Entry(safe(play), guest, boost));
        total++;
        // Retire complete old recaps first. A single very long party keeps its latest plays.
        while (groups.size() > MAX_PARTIES || total > MAX_PLAYS && groups.size() > 1)
            total -= groups.removeFirst().entries.size();
        if (total > MAX_PLAYS) {
            groups.getFirst().entries.removeFirst();
            total--;
        }
        return true;
    }

    List<Party> parties(long now) {
        List<Party> result = new ArrayList<>(groups.size());
        for (Group g : groups)
            result.add(new Party(g, openScope != null && g == groups.getLast() && g.recent(now)));
        Collections.reverse(result);
        return Collections.unmodifiableList(result);
    }

    boolean end(String id) {
        if (openScope == null || !groups.getLast().id.toString().equals(id)) return false;
        openScope = null;
        return true;
    }

    boolean forget(String id) {
        for (Group g : groups) {
            if (!g.id.toString().equals(id)) continue;
            if (g == groups.getLast()) openScope = null;
            total -= g.entries.size();
            groups.remove(g);
            return true;
        }
        return false;
    }

    private static void writeId(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    byte[] encode() {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeByte(VERSION);
            out.writeBoolean(openScope != null);
            if (openScope != null) writeId(out, openScope);
            out.writeInt(groups.size());
            for (Group g : groups) {
                writeId(out, g.id);
                out.writeUTF(g.room);
                out.writeLong(g.start);
                out.writeUTF(g.zone);
                out.writeInt(g.entries.size());
                for (Entry e : g.entries) {
                    out.writeUTF(e.track.uri);
                    out.writeUTF(e.track.title);
                    out.writeUTF(e.track.artist);
                    out.writeUTF(e.track.source);
                    out.writeLong(e.track.lastPlayed);
                    out.writeBoolean(e.guest);
                    out.writeBoolean(e.boost);
                }
            }
        } catch (IOException impossible) {
            throw new AssertionError(impossible); // Only bounded strings written to memory.
        }
        return buffer.toByteArray();
    }

    static PartyMemory decode(byte[] bytes) throws IOException {
        PartyMemory memory = new PartyMemory();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readUnsignedByte() != VERSION) throw new IOException("Unknown recap format");
            if (in.readBoolean()) memory.openScope = new UUID(in.readLong(), in.readLong());
            int count = in.readInt();
            if (count < 0 || count > MAX_PARTIES || count == 0 && memory.openScope != null)
                throw new IOException("Invalid party count");
            for (int i = 0; i < count; i++) {
                UUID id = new UUID(in.readLong(), in.readLong());
                Group g = new Group(id, label(in.readUTF(), "Unknown room"), in.readLong(), in.readUTF());
                int size = in.readInt();
                if (g.start <= 0 || size < 1 || size > MAX_PLAYS - memory.total)
                    throw new IOException("Invalid play count");
                for (int j = 0; j < size; j++) {
                    Track t = new Track(in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF(), in.readLong());
                    if (t.lastPlayed < g.start || t.title.isEmpty() || t.uri.isEmpty()
                            || j > 0 && !g.recent(t.lastPlayed)) throw new IOException("Invalid listen");
                    g.entries.addLast(new Entry(safe(t), in.readBoolean(), in.readBoolean()));
                }
                memory.total += size;
                memory.groups.addLast(g);
            }
            if (in.read() != -1) throw new IOException("Unexpected recap data");
        }
        return memory;
    }
}

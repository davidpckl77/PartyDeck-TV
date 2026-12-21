package app.partydeck;

import app.partydeck.PartyMemory.Party;
import app.partydeck.SmartMix.Track;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

public final class PartyMemoryTest {
    private static final long NOW = 1800000000L;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static Track local(long time) {
        return new Track("library://track/25", "Blue", "Folk", "Local", time);
    }

    private static void add(PartyMemory memory, long time) {
        check(memory.record("player", "queue", "Basement", local(time), false, false), "Count listen");
    }

    private static void recap() throws IOException {
        PartyMemory memory = new PartyMemory();
        check(!memory.record("player", "queue", "Basement", local(0), false, false)
                && !memory.record("player", "", "Basement", local(NOW), false, false)
                && !memory.record("player", "queue", "Basement", null, false, false)
                && memory.parties(NOW).isEmpty(), "Missing dates and incomplete samples cannot start a party");
        add(memory, NOW);
        List<Party> first = memory.parties(NOW);
        memory.record("player", "queue", "Basement",
                new Track("ytmusic://track/b", "Blue (Remastered)", "Folk", "YouTube Music", NOW + 120),
                true, false);
        memory.record("player", "queue", "Basement",
                new Track("library://track/111", "Été", "星", "Library", NOW + 240), false, true);
        add(memory, NOW + 360);
        memory = PartyMemory.decode(memory.encode());
        Party party = memory.parties(NOW + 365).get(0);
        check(first.get(0).plays.size() == 1 && first.get(0).id.equals(party.id), "Stable ID and snapshots");
        check(party.zone.equals(java.util.TimeZone.getDefault().getID()), "Remember the party time zone");
        check(!party.requested(0) && party.requested(1) && !party.boosted(1)
                && party.requested(2) && party.boosted(2) && !party.requested(3), "Preserve per-play badges");
        check(party.active && party.start == NOW && party.end == NOW + 360 && party.room.equals("Basement"),
                "Recap spans actual listens");
        check(party.plays.size() == 4 && party.local == 2 && party.youtube == 1 && party.library == 1
                && party.guests == 2 && party.boosts == 1, "Count each source and include boosts in requests");
        check(party.plays.get(0).uri.equals(party.plays.get(3).uri)
                && party.plays.get(1).lastPlayed == NOW + 120 && party.plays.get(2).artist.equals("星")
                && party.plays.get(2).title.equals("Été"), "Preserve repeats, order and Unicode across restart");
        try {
            first.clear();
            throw new AssertionError("Party list must be immutable");
        } catch (UnsupportedOperationException expected) { }
        try {
            party.plays.clear();
            throw new AssertionError("Recap must be immutable");
        } catch (UnsupportedOperationException expected) { }
    }

    private static void boundaries() throws IOException {
        PartyMemory memory = new PartyMemory();
        add(memory, NOW);
        memory = PartyMemory.decode(memory.encode());
        check(memory.parties(NOW + 7199).get(0).active && !memory.parties(NOW + 7200).get(0).active,
                "Inactive after exactly two hours");
        add(memory, NOW + 7199);
        check(memory.parties(NOW + 7199).size() == 1, "Resume current party on restart");
        long time = NOW + 7199 + 7200;
        add(memory, time);
        List<Party> parties = memory.parties(time);
        check(parties.size() == 2 && parties.get(0).start == time && !parties.get(1).active,
                "Two hours since the latest listen starts a new party");
        check(!memory.end(parties.get(1).id), "Stale confirmation cannot end a newer party");
        check(memory.end(parties.get(0).id) && !memory.end(parties.get(0).id), "Manual end is idempotent");
        memory = PartyMemory.decode(memory.encode());
        check(!memory.parties(time).get(0).active, "Manual end survives restart");
        add(memory, ++time);
        memory.record("player", "queue", "Den", local(++time), false, false);
        memory.record("player2", "queue", "Den", local(++time), false, false);
        memory.record("player2", "queue2", "Den", local(++time), false, false);
        parties = memory.parties(time);
        check(parties.size() == 6 && parties.get(0).active && parties.get(0).room.equals("Den"),
                "Separate manual restart, room, player and queue changes");
        for (int i = 1; i < parties.size(); i++) check(!parties.get(i).active, "Only latest can be active");
        check(memory.forget(parties.get(2).id) && !memory.forget(parties.get(2).id)
                && memory.parties(time).get(0).active, "Removing an old party leaves active party alone");
        check(memory.forget(parties.get(0).id), "Can remove open party");
        memory = PartyMemory.decode(memory.encode());
        check(memory.parties(time).size() == 4 && !memory.parties(time).get(0).active,
                "Deleting an active party never reopens an older party");
        memory.record("player2", "queue", "Den", local(++time), false, false);
        memory.record("player2", "queue", "Den", local(time - 1), false, false);
        check(memory.parties(time).size() == 6, "Clock rollback cannot produce negative recap duration");
    }

    private static void rejects(byte[] bytes) {
        try {
            PartyMemory.decode(bytes);
            throw new AssertionError("Invalid stored recaps accepted");
        } catch (IOException expected) { }
    }

    private static void privacy() throws IOException {
        PartyMemory memory = new PartyMemory();
        String url = "https://example.test/track/secret";
        memory.record("secret-player", "secret-queue", url, new Track(url, "Blue", "Folk", "Local", NOW),
                true, true);
        memory.record("secret-player", "secret-queue", url,
                new Track("library://track/25?token=secret", "Bearer secret", "/secret/file", "secret", NOW + 1),
                false, false);
        byte[] bytes = memory.encode();
        check(!new String(bytes, StandardCharsets.ISO_8859_1).contains("secret"), "No raw addresses or tokens");
        Party party = PartyMemory.decode(bytes).parties(NOW + 2).get(0);
        check(party.plays.get(0).uri.equals("song:folk|blue") && party.plays.get(1).uri.startsWith("song:"),
                "Unsafe tracks stay in recaps as metadata only");
        rejects(Arrays.copyOf(bytes, bytes.length - 1));
        rejects(Arrays.copyOf(bytes, bytes.length + 1));
        rejects(new byte[]{1, 0, 127, -1, -1, -1});
        bytes[0] = 99;
        rejects(bytes);
    }

    private static void retention() throws IOException {
        PartyMemory memory = new PartyMemory();
        for (int i = 0; i < 30; i++) {
            add(memory, NOW + i);
            memory.end(memory.parties(NOW + i).get(0).id);
        }
        List<Party> parties = memory.parties(NOW + 30);
        check(parties.size() == 24 && parties.get(23).start == NOW + 6, "Keep most recent 24 parties");
        for (int i = 0; i < 3005; i++) add(memory, NOW + 100 + i);
        parties = PartyMemory.decode(memory.encode()).parties(NOW + 3200);
        check(parties.size() == 1 && parties.get(0).plays.size() == 3000
                && parties.get(0).start == NOW + 100 && parties.get(0).plays.get(0).lastPlayed == NOW + 105
                && parties.get(0).end == NOW + 3104,
                "Keep the latest 3,000 plays even in a single very long party");
    }

    public static void main(String[] args) throws IOException {
        recap();
        boundaries();
        privacy();
        retention();
        System.out.println("PartyMemoryTest passed");
    }
}

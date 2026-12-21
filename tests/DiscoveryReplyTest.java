package app.partydeck;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.minidns.dnsmessage.DnsMessage;
import org.minidns.dnsmessage.Question;
import org.minidns.dnsname.DnsName;
import org.minidns.record.A;
import org.minidns.record.Data;
import org.minidns.record.PTR;
import org.minidns.record.Record;
import org.minidns.record.SRV;
import org.minidns.record.TXT;

/** Standalone offline test of PartyDeck's discovery reply parser. */
public final class DiscoveryReplyTest {
    private static final int ID = 0xB123;
    private static final String SERVICE = "_mass._tcp.local.";
    private static final String INSTANCE = "test." + SERVICE;
    private static final String HOST = "musicassistant.local.";
    private static final String ORIGIN = "http://192.168.1.12:8095";
    private static final byte[] ADDRESS = {(byte) 192, (byte) 168, 1, 12};

    private static <D extends Data> Record<D> record(String owner, long ttl, D data) {
        return new Record<>(owner, data.getType(), Record.CLASS.IN, ttl, data, false);
    }

    private static DnsMessage.Builder answer(String service, long ttl) throws IOException {
        // MiniDNS exposes a public parser for PTR but its constructors are package-private.
        byte[] bytes = DnsName.from("test." + service).getBytes();
        PTR ptr = PTR.parse(new DataInputStream(new ByteArrayInputStream(bytes)), bytes);
        return DnsMessage.builder().setId(ID).setQrFlag(true).setAuthoritativeAnswer(true)
                .setQuestion(new Question(service, Record.TYPE.PTR))
                .addAnswer(record(service, ttl, ptr));
    }

    private static Record<TXT> name() {
        byte[] text = "name=Demo Party".getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[1 + text.length];
        payload[0] = (byte) text.length;
        System.arraycopy(text, 0, payload, 1, text.length);
        return record(INSTANCE, 120, new TXT(payload));
    }

    private static OneShotDiscovery.Server parse(byte[] bytes, int expectedId) throws Exception {
        return OneShotDiscovery.parse(bytes, expectedId, InetAddress.getByAddress(ADDRESS));
    }

    private static void rejected(String scenario, byte[] bytes) throws Exception {
        if (parse(bytes, ID) != null) throw new AssertionError("Accepted " + scenario);
    }

    public static void main(String[] args) throws Exception {
        SRV target = new SRV(0, 0, 8095, HOST);
        Record<SRV> service = record(INSTANCE, 120, target);
        Record<A> address = record(HOST, 120, new A(ADDRESS));
        DnsMessage.Builder valid = answer(SERVICE, 120)
                .addAdditionalResourceRecord(service)
                .addAdditionalResourceRecord(address);
        OneShotDiscovery.Server withoutName = parse(valid.build().toArray(), ID);
        if (withoutName == null || !ORIGIN.equals(withoutName.origin))
            throw new AssertionError("A TXT record should be optional");

        byte[] packet = valid.addAdditionalResourceRecord(name()).build().toArray();
        OneShotDiscovery.Server server = parse(packet, ID);
        if (server == null || !ORIGIN.equals(server.origin) || !"Demo Party".equals(server.name))
            throw new AssertionError("Expected Demo Party at " + ORIGIN);
        // MA's response also has a type 47 record with a compressed owner and next name.
        // Ignore the optional record without rejecting the useful service information.
        byte[] nsec = {(byte)0xc0,12, 0,47, 0,1, 0,0,0,120, 0,6, (byte)0xc0,12, 0,2,0,8};
        byte[] withNsec = Arrays.copyOf(packet, packet.length+nsec.length);
        withNsec[11]++;
        System.arraycopy(nsec,0,withNsec,packet.length,nsec.length);
        OneShotDiscovery.Server extended = parse(withNsec, ID);
        if (extended == null || !ORIGIN.equals(extended.origin)) throw new AssertionError("Compressed NSEC");
        rejected("incomplete optional record", Arrays.copyOf(withNsec,withNsec.length-1));
        if (parse(packet, ID + 1) != null) throw new AssertionError("Accepted wrong transaction ID");

        String other = "_http._tcp.local.";
        rejected("another service", answer(other, 120)
                .addAdditionalResourceRecord(record("test." + other, 120, target))
                .addAdditionalResourceRecord(address).build().toArray());
        rejected("missing SRV", answer(SERVICE, 120)
                .addAdditionalResourceRecord(address).build().toArray());
        rejected("SRV for another instance", answer(SERVICE, 120)
                .addAdditionalResourceRecord(record("other." + SERVICE, 120, target))
                .addAdditionalResourceRecord(address).build().toArray());
        rejected("A for another host", answer(SERVICE, 120)
                .addAdditionalResourceRecord(service)
                .addAdditionalResourceRecord(record("other.local.", 120, new A(ADDRESS)))
                .build().toArray());
        rejected("A address different from sender", answer(SERVICE, 120)
                .addAdditionalResourceRecord(service)
                .addAdditionalResourceRecord(record(HOST, 120, new A(192, 168, 1, 13)))
                .build().toArray());
        rejected("expired PTR", answer(SERVICE, 0)
                .addAdditionalResourceRecord(service)
                .addAdditionalResourceRecord(address).build().toArray());
        rejected("query only", DnsMessage.builder().setId(ID)
                .setQuestion(new Question(SERVICE, Record.TYPE.PTR)).build().toArray());
        rejected("response flag unset", valid.setQrFlag(false).build().toArray());
        rejected("empty input", new byte[0]);
        rejected("incomplete header", Arrays.copyOf(packet, 9));
        rejected("truncated resource record", Arrays.copyOf(packet, packet.length - 1));
        System.out.println("Discovery reply checks passed (3 valid, 13 rejected).");
    }
}

package app.partydeck;

import org.minidns.dnsmessage.DnsMessage;
import org.minidns.dnsmessage.Question;
import org.minidns.dnsname.DnsName;
import org.minidns.record.A;
import org.minidns.record.Data;
import org.minidns.record.PTR;
import org.minidns.record.Record;
import org.minidns.record.SRV;
import org.minidns.record.TXT;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * RFC 6762 sections 5.1 and 6.7. The question is multicast, but the temporary
 * source port asks responders to return a normal unicast DNS response.
 * No group membership, inbound port 5353 listener, or subnet scan is needed.
 */
final class OneShotDiscovery {
    private static final DnsName SERVICE = DnsName.from("_mass._tcp.local");
    private static final int PORT = 5353;
    private volatile MulticastSocket socket;
    private volatile boolean stopped;

    static final class Server {
        final String name, origin;
        Server(String name, String origin) {
            this.name = name;
            this.origin = origin;
        }
    }

    interface Receiver { void found(Server server); }

    void stop() {
        stopped = true;
        MulticastSocket active = socket;
        if (active != null) active.close();
    }

    void search(NetworkInterface network, Receiver receiver) throws IOException {
        if (stopped) return;
        InetAddress group = InetAddress.getByName("224.0.0.251");
        try (MulticastSocket udp = new MulticastSocket(0)) {
            socket = udp;
            if (network != null) udp.setNetworkInterface(network);
            udp.setTimeToLive(255);
            udp.setSoTimeout(300);
            Random ids = new Random();
            byte[] buffer = new byte[4096];
            for (int attempt=0; attempt<2 && !stopped; attempt++) {
                int id = 1 + ids.nextInt(65535);
                byte[] query = DnsMessage.builder().setId(id).setRecursionDesired(false)
                        .addQuestion(new Question(SERVICE, Record.TYPE.PTR)).build().toArray();
                udp.send(new DatagramPacket(query,query.length,group,PORT));
                long start = System.nanoTime();
                while (!stopped && System.nanoTime()-start < 1800000000L) {
                    DatagramPacket reply = new DatagramPacket(buffer,buffer.length);
                    try { udp.receive(reply); }
                    catch (SocketTimeoutException timeout) { continue; }
                    if (reply.getPort()!=PORT || reply.getLength()==buffer.length) continue;
                    Server server = parse(Arrays.copyOf(buffer, reply.getLength()), id, reply.getAddress());
                    if (server!=null && !stopped) receiver.found(server);
                }
            }
        } finally { socket = null; }
    }

    static Server parse(byte[] data, int expectedId, InetAddress sender) {
        if (!(sender instanceof Inet4Address) || !sender.isSiteLocalAddress() || data.length < 12
                || data.length>4096 || u16(data,0)!=expectedId || u16(data,4)>1
                || u16(data,6)+u16(data,8)+u16(data,10)>64) return null;
        try {
            if ((u16(data,2) & 0xfa0f)!=0x8000) return null; // DNS response, no error or truncation
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            in.skipBytes(12);
            if (u16(data,4)==1) {
                Question question = new Question(in, data);
                if (!question.name.equals(SERVICE) || question.type!=Record.TYPE.PTR) return null;
            }
            List<Record<Data>> answers = new ArrayList<>();
            List<Record<Data>> records = new ArrayList<>();
            // MA includes an optional compressed NSEC at the end of an mDNS reply.
            // Only parse the four DNS-SD types we consume, using their wire lengths.
            int count=u16(data,6)+u16(data,8)+u16(data,10);
            for(int i=0; i<count; i++) {
                in.mark(data.length);
                DnsName.parse(in,data);
                int type=in.readUnsignedShort();
                in.readUnsignedShort(); // class
                in.readInt(); // TTL
                int length=in.readUnsignedShort();
                if(length>in.available()) return null;
                if(type!=1 && type!=12 && type!=16 && type!=33) {
                    in.skipBytes(length);
                    continue;
                }
                int remaining=in.available()-length;
                in.reset();
                Record<Data> record=Record.parse(in,data);
                if(in.available()!=remaining || record.clazz!=Record.CLASS.IN) return null;
                records.add(record);
                if(i<u16(data,6)) answers.add(record);
            }
            for (Record<?> ptr : answers) {
                if (!(ptr.payloadData instanceof PTR) || !ptr.name.equals(SERVICE) || ptr.ttl==0) continue;
                DnsName instance = ((PTR)ptr.payloadData).target;
                if (!instance.isDirectChildOf(SERVICE)) continue;
                SRV service = null;
                String name = "Music Assistant", https = null;
                for (Record<?> r : records) {
                    if (!r.name.equals(instance) || r.ttl==0) continue;
                    if (r.payloadData instanceof SRV) service = (SRV)r.payloadData;
                    if (r.payloadData instanceof TXT) {
                        for (String field : ((TXT)r.payloadData).getCharacterStrings()) {
                            if (field.startsWith("name=")) name = displayName(field.substring(5),name);
                            if (field.startsWith("base_url=https://")) https = field.substring(9);
                        }
                    }
                }
                if (service==null || service.port<1 || service.port>65535) continue;
                // Require the PTR, SRV and IPv4 address to agree with the reply's sender.
                for (Record<?> r : records) {
                    if (r.name.equals(service.target) && r.ttl>0 && r.payloadData instanceof A
                            && sender.equals(((A)r.payloadData).getInetAddress())) {
                        String origin = "http://" + sender.getHostAddress() + ":" + service.port;
                        if (https!=null) {
                            URI url = URI.create(https);
                            if (url.getHost()==null || url.getUserInfo()!=null || url.getQuery()!=null
                                    || url.getFragment()!=null || !url.getPath().matches("/?")) return null;
                            origin = "https://" + url.getRawAuthority();
                        }
                        return new Server(name, origin);
                    }
                }
            }
        } catch (IOException | RuntimeException malformed) {
            // A malformed or unrelated response must not stop the other discovery path.
        }
        return null;
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset]&255)*256 + (bytes[offset+1]&255);
    }

    static String displayName(String raw, String fallback) {
        String clean = raw.replaceAll("[\\p{Cntrl}\\p{Cf}]", "").trim();
        if (clean.isEmpty()) return fallback;
        return clean.substring(0, Math.min(72,clean.length()));
    }
}

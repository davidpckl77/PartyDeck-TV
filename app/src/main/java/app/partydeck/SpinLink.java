package app.partydeck;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.Collections;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;

/** One connection, one clock and one PCM queue. Never reuse a previous stream after a disconnect. */
final class SpinLink extends WebSocketClient implements SpinProtocol.Output {
    private final SpinService owner;
    private final SpinAudio audio;
    private final Object serial = new Object();
    private SpinProtocol protocol;
    private volatile boolean failed;
    private volatile boolean audioFailure;
    private boolean streaming;
    private int requested;
    private boolean muted;

    static URI endpoint(String server) throws IOException {
        try {
            URI source = URI.create(server);
            if (source.getHost()==null || source.getUserInfo()!=null) throw new IOException("Invalid host");
            return new URI("ws",null,source.getHost(),8927,"/sendspin",null,null);
        } catch (IllegalArgumentException | java.net.URISyntaxException bad) {
            throw new IOException("Invalid Sendspin endpoint",bad);
        }
    }

    // The MA compatibility transport is local, unencrypted and has no bearer token.
    // Resolve and connect using the same address. Never send a hello over a public route.
    static InetAddress localAddress(URI uri) throws UnknownHostException {
        for (InetAddress address:InetAddress.getAllByName(uri.getHost())) {
            byte[] b=address.getAddress();
            if (address.isSiteLocalAddress() || address.isLoopbackAddress() ||
                    address.isLinkLocalAddress() || (b.length==16 && (b[0]&0xfe)==0xfc)) return address;
        }
        throw new UnknownHostException("Sendspin requires a local address");
    }

    SpinLink(SpinService service) throws IOException {
        super(endpoint(SpinSettings.server(service)),
                new Draft_6455(Collections.emptyList(), 2*1024*1024),null,6000);
        owner=service;
        setDnsResolver(SpinLink::localAddress);
        setTcpNoDelay(true);
        setConnectionLostTimeout(12);
        audio=new SpinAudio(service,()->{
            android.util.Log.w("PartyDeckAudio","Audio output or focus lost");
            audioFailure=true;
            failed=true;
        });
    }

    @Override public void onOpen(ServerHandshake handshake) {
        synchronized(serial) {
            if(failed) { close(); return; }
            try {
                protocol=new SpinProtocol(SpinSettings.id(owner), SpinSettings.name(owner),
                        SpinSettings.volume(owner), SpinSettings.muted(owner), this);
                protocol.hello();
            } catch (IOException | RuntimeException invalid) { failed=true; }
        }
    }

    @Override public void onMessage(String message) {
        synchronized(serial) {
            if (failed) return;
            try {
                if(message.length()>65536) throw new IOException("Oversize control message");
                protocol.text(message);
            } catch(IOException | RuntimeException invalid) { failed=true; }
        }
    }
    @Override public void onMessage(ByteBuffer message) {
        synchronized(serial) {
            if(failed) return;
            try {
                byte[] bytes=new byte[message.remaining()];
                message.get(bytes);
                protocol.binary(bytes);
            } catch(IOException | RuntimeException invalid) { failed=true; }
        }
    }
    @Override public void onClose(int code,String reason,boolean remote) { failed=true; }
    @Override public void onError(Exception error) { failed=true; }

    boolean failed() { return failed; }
    boolean audioFailure() { return audioFailure; }
    boolean tickReady() throws IOException {
        synchronized(serial) {
            if(protocol==null || failed) return false;
            protocol.tick();
            return protocol.ready();
        }
    }
    void shutdown() {
        failed=true;
        synchronized(serial) {
            audio.close();
            if(streaming) owner.playback(false);
        }
        try { closeConnection(1001,""); } catch(RuntimeException ignored) {}
        try { if(getSocket()!=null) getSocket().close(); } catch(IOException ignored) {}
    }

    @Override public void text(String json) throws IOException {
        if(!isOpen() || failed) throw new IOException("Disconnected");
        send(json);
    }
    @Override public void format(int sampleRate,int channels) throws IOException {
        if(!owner.playback(true)) throw new IOException("Playback unavailable");
        streaming=true;
        audio.format(sampleRate,channels);
    }
    @Override public void pcm(byte[] data,int offset,int length,long localPresentationUs) throws IOException {
        if(!streaming) throw new IOException("No audio stream");
        audio.pcm(data,offset,length,localPresentationUs);
    }
    @Override public void clear() { audio.clear(); }
    @Override public void clearFrom(long us) { audio.clearFrom(us); }
    @Override public void stop() {
        audio.stop();
        if(streaming) owner.playback(false);
        streaming=false;
    }
    @Override public void volume(int percent, boolean mute) {
        requested=percent;
        muted=mute;
        applyLimit();
        SpinSettings.volume(owner,percent,mute);
    }
    void applyLimit() {
        synchronized(serial) {
            if(!failed) audio.volume(Math.min(SpinSettings.limit(owner),requested),muted);
        }
    }
}

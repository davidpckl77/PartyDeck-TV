package app.partydeck;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import org.json.JSONObject;

/**
 * Host test. Put an Android-compatible org.json implementation on javac and java's
 * classpath, e.g. Maven com.vaadin.external.google:android-json:0.0.20131108.vaadin1.
 * No WebSocket, Android framework, Music Assistant instance or audio output required.
 */
public final class SpinProtocolTest implements SpinProtocol.Output {
    private static final String START =
            "{\"type\":\"stream/start\",\"payload\":{\"player\":{\"sample_rate\":48000,"
            + "\"codec\":\"pcm\",\"channels\":2,\"bit_depth\":16}}}";
    private final ArrayDeque<String> sent = new ArrayDeque<>();
    private int rate, volume, changes, stopped, cleared, chunks;
    private boolean muted;
    private long time, cut;

    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }
    interface Invalid {
        void run() throws IOException;
    }
    private static void rejects(Invalid input) {
        try {
            input.run();
            throw new AssertionError("Invalid message passed");
        } catch (IOException expected) { }
    }

    @Override public void text(String json) { sent.add(json); }
    @Override public void format(int hz, int channels) { check(channels == 2); rate = hz; }
    @Override public void pcm(byte[] bytes, int offset, int length, long us) {
        check(rate == 48000 && offset == 9 && length == 4);
        check(bytes[9] == 1 && bytes[10] == 2 && bytes[11] == 3 && bytes[12] == 4);
        chunks++;
        time = us;
    }
    @Override public void clear() { cleared++; }
    @Override public void clearFrom(long t) { cut = t; }
    @Override public void stop() { stopped++; }
    @Override public void volume(int value, boolean mute) {
        changes++;
        volume = value;
        muted = mute;
    }
    private JSONObject read(String type) throws Exception {
        JSONObject m = new JSONObject(sent.remove());
        check(type.equals(m.getString("type")));
        return m.getJSONObject("payload");
    }
    private static String command(String fields) {
        return "{\"type\":\"server/command\",\"payload\":{\"player\":{" + fields + "}}}";
    }
    private void run() throws Exception {
        String id = "tv-fixture-123";
        String name = "PartyDeck \"Demo\"";
        SpinProtocol p = new SpinProtocol(id, name, 2, true, this);
        check(!p.ready());
        p.hello();
        JSONObject hello = read("client/hello");
        check(id.equals(hello.getString("client_id")) && name.equals(hello.getString("name")));
        check(hello.getInt("version") == 1);
        check("player@v1".equals(hello.getJSONArray("supported_roles").getString(0)));
        JSONObject support = hello.getJSONObject("player@v1_support");
        check(support.getInt("buffer_capacity") == 1048576);
        JSONObject format = support.getJSONArray("supported_formats").getJSONObject(0);
        check("pcm".equals(format.getString("codec")) && format.getInt("sample_rate") == 48000
                && format.getInt("channels") == 2 && format.getInt("bit_depth") == 16);
        rejects(() -> p.text(START));
        rejects(() -> p.text("invalid JSON"));
        String response = "{\"type\":\"server/hello\",\"payload\":{\"version\":1,"
                + "\"active_roles\":[\"player@v1\"],\"connection_reason\":\"discovery\","
                + "\"server_id\":\"demo\",\"name\":\"Mock\"}}";
        rejects(() -> p.text(response.replace("player@v1", "metadata@v1")));
        rejects(() -> p.text(response.replace("\"version\":1", "\"version\":2")));
        p.text(response);
        check(!p.ready() && volume == 2 && muted);
        check(!read("client/state").getBoolean("available"));
        p.text("{\"type\":\"group/update\",\"payload\":{}}");
        rejects(() -> p.text(START));
        final long serverOffset = 135_000_000L;
        for (int i = 0; i < 8; i++) {
            check(!p.ready());
            long stamp = read("client/time").getLong("client_transmitted");
            String reply = "{\"type\":\"server/time\",\"payload\":{\"client_transmitted\":"
                    + stamp + ",\"server_received\":" + (stamp + serverOffset)
                    + ",\"server_transmitted\":" + (stamp + serverOffset) + "}}";
            p.text(reply.replace("\"client_transmitted\":" + stamp, "\"client_transmitted\":0"));
            check(sent.isEmpty()); // stale clock replies are discarded
            p.text(reply);
        }
        check(p.ready());
        JSONObject state = read("client/state");
        check(state.getBoolean("available") && state.getJSONObject("player").getBoolean("muted"));
        check(state.getJSONObject("player").getInt("volume") == 2);
        p.text(command("\"command\":\"volume\",\"volume\":4"));
        check(volume == 4 && muted && read("client/state").getJSONObject("player").getInt("volume") == 4);
        p.text(command("\"command\":\"mute\",\"mute\":false"));
        check(volume == 4 && !muted && !read("client/state").getJSONObject("player").getBoolean("muted"));
        for (String bad : new String[]{"-1", "101", "4.5", "4294967300", "\"99\"", "true"})
            rejects(() -> p.text(command("\"command\":\"volume\",\"volume\":" + bad)));
        rejects(() -> p.text(command("\"command\":\"mute\",\"mute\":\"false\"")));
        check(changes == 3 && sent.isEmpty());

        long expected = System.nanoTime() / 1000L + 400_000;
        long stamp = expected + serverOffset;
        byte[] audio = ByteBuffer.allocate(13).put((byte)4).putLong(stamp).putInt(0x01020304).array();
        rejects(() -> p.binary(audio));
        rejects(() -> p.text(START.replace("48000", "44100")));
        rejects(() -> p.text(START.replace("pcm", "flac")));
        rejects(() -> p.text(START.replace("16", "24")));
        p.text(START);
        rejects(() -> p.binary(new byte[]{4, 0}));
        rejects(() -> p.binary(new byte[]{4, 0, 0, 0, 0, 0, 0, 0, 1, 2}));
        p.binary(new byte[]{8, 0});
        check(chunks == 0);
        p.binary(audio);
        check(chunks == 1 && Math.abs(time - expected) < 25_000);
        p.text("{\"type\":\"stream/clear\",\"payload\":{\"roles\":[\"player\"],\"from_timestamp\":" + stamp + "}}");
        check(cut == time && cleared == 0);
        p.text("{\"type\":\"stream/clear\",\"payload\":{\"roles\":[\"visualizer\"]}}");
        check(cleared == 0);
        p.text("{\"type\":\"stream/clear\",\"payload\":{}}");
        p.binary(audio);
        check(cleared == 1 && chunks == 2);
        p.text("{\"type\":\"stream/end\",\"payload\":{\"roles\":[\"player\"]}}");
        check(stopped == 1 && p.ready());
        rejects(() -> p.binary(audio));
        rejects(() -> p.text("{\"type\":\"server/goodbye\",\"payload\":{}}"));
    }

    public static void main(String[] args) throws Exception {
        new SpinProtocolTest().run();
        System.out.println("PASS Sendspin hello, clock gate, volume/mute, PCM, timed clear, end and invalid messages");
    }
}

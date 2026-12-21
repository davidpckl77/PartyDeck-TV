package app.partydeck;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * One Music Assistant 2.11.1 Sendspin LAN session, owned by the WebSocket reader.
 * aiosendspin 14 uses a legacy hello and 9-byte audio header for this transport.
 * Never send a Music Assistant login or token on this connection.
 */
final class SpinProtocol {
    interface Output {
        void text(String json) throws IOException;
        void format(int sampleRate, int channels) throws IOException;
        void pcm(byte[] data, int offset, int length, long localPresentationUs) throws IOException;
        void clear();
        void clearFrom(long localPresentationUs);
        void stop();
        void volume(int percent, boolean mute);
    }

    private static final int BUFFER_BYTES = 1024 * 1024, HEADER = 9;
    private static final long TIMEOUT_US = 1_000_000L;
    private static final String PLAYER = "player@v1";
    private final String id, name;
    private final Output out;
    private final SpinClock clock = new SpinClock();
    // Retain the exact presentation times handed to the output, even when a later
    // clock burst changes the mapping before a timestamped stream/clear.
    private final long[] serverTimes = new long[1024], localTimes = new long[1024];
    private int next, count;
    private int volume;
    private boolean muted, greeted, streaming, waiting;
    private long requested, due, expires;

    SpinProtocol(String id, String name, int volume, boolean muted, Output out) {
        this.id = id;
        this.name = name;
        this.volume = volume >= 0 && volume <= 100 ? volume : 0;
        this.muted = muted;
        this.out = out;
    }

    private static long now() { return System.nanoTime() / 1000L; }

    boolean ready() { return greeted && clock.synced(); }

    void hello() throws IOException {
        if (id.isEmpty() || name.isEmpty() || name.getBytes(StandardCharsets.UTF_8).length > 64)
            throw new IOException("Invalid Sendspin player identity");
        try {
            // One format avoids tearing down AudioTrack at a track transition.
            JSONObject format = new JSONObject().put("codec", "pcm").put("channels", 2)
                    .put("sample_rate", 48000).put("bit_depth", 16);
            JSONObject support = new JSONObject().put("buffer_capacity", BUFFER_BYTES)
                    .put("supported_formats", new JSONArray().put(format));
            send("client/hello", new JSONObject().put("client_id", id).put("name", name)
                    .put("version", 1).put("supported_roles", new JSONArray().put(PLAYER))
                    .put(PLAYER + "_support", support));
            expires = now() + 8_000_000L;
        } catch (JSONException e) {
            throw new IOException("Cannot describe Sendspin player", e);
        }
    }

    private void send(String type, JSONObject payload) throws JSONException, IOException {
        out.text(new JSONObject().put("type", type).put("payload", payload).toString());
    }

    private void state() throws JSONException, IOException {
        JSONObject player = new JSONObject().put("volume", volume).put("muted", muted)
                .put("output_delay_ms", 0).put("required_lead_time_ms", 100)
                .put("min_buffer_ms", 200)
                .put("supported_commands", new JSONArray().put("volume").put("mute"));
        send("client/state", new JSONObject().put("available", ready()).put("player", player));
    }

    void tick() throws IOException {
        long t = now();
        if (t >= expires) throw new IOException("Sendspin handshake or clock timed out");
        if (!greeted || (waiting ? t - requested < TIMEOUT_US : t < due)) return;
        clock.resetBurst();
        due = t + 5_000_000L;
        probe();
    }

    private void probe() throws IOException {
        waiting = true;
        requested = now();
        out.text("{\"type\":\"client/time\",\"payload\":{\"client_transmitted\":" + requested + "}}");
    }

    private void time(JSONObject p, long received) throws IOException, JSONException {
        if (!waiting || integer(p, "client_transmitted") != requested
                || received - requested >= TIMEOUT_US) return;
        long start = integer(p, "server_received"), end = integer(p, "server_transmitted");
        if (start < -Long.MAX_VALUE / 4 || end > Long.MAX_VALUE / 4 || end < start)
            throw new IOException("Invalid Sendspin clock response");
        boolean initial = !ready();
        if (!clock.observe(requested, start, end, received)) {
            probe();
            return;
        }
        waiting = false;
        expires = received + 15_000_000L;
        if (initial) state();
    }

    void text(String s) throws IOException {
        long received = now();
        try {
            JSONObject message = new JSONObject(s);
            String type = message.getString("type");
            if ("server/goodbye".equals(type)) throw new IOException("Sendspin disconnected");
            if (!greeted && !"server/hello".equals(type))
                throw new IOException("Expected Sendspin server hello");
            JSONObject p = message.optJSONObject("payload");
            switch (type) {
                case "server/hello":
                    if (greeted || p == null || integer(p, "version") != 1
                            || !has(p.getJSONArray("active_roles"), PLAYER))
                        throw new IOException("Sendspin player role unavailable");
                    greeted = true;
                    expires = received + 15_000_000L;
                    due = received;
                    out.volume(volume, muted);
                    state();
                    tick();
                    break;
                case "server/time":
                    time(message.getJSONObject("payload"), received);
                    break;
                case "server/command":
                    if (p != null && p.has("player")) command(p.getJSONObject("player"));
                    break;
                case "stream/start":
                    if (p != null && p.has("player")) start(p.getJSONObject("player"));
                    break;
                case "stream/clear":
                    if (streaming && targetsPlayer(message.getJSONObject("payload"))) {
                        if (p.has("from_timestamp")) {
                            out.clearFrom(presentation(integer(p, "from_timestamp")));
                        } else {
                            count = 0;
                            out.clear();
                        }
                    }
                    break;
                case "stream/end":
                    if (streaming && targetsPlayer(message.getJSONObject("payload"))) {
                        count = 0;
                        streaming = false;
                        out.stop();
                    }
                    break;
                default: // e.g. group/update; queue and transport use the Music Assistant API.
                    break;
            }
        } catch (JSONException e) {
            throw new IOException("Invalid Sendspin message");
        }
    }

    private static boolean targetsPlayer(JSONObject p) throws JSONException {
        return !p.has("roles") || has(p.getJSONArray("roles"), "player");
    }

    private static boolean has(JSONArray array, String key) throws JSONException {
        for (int i = 0; i < array.length(); i++) if (key.equals(array.get(i))) return true;
        return false;
    }

    // Avoid getInt's lossy string/float conversion and integer wraparound.
    private static long integer(JSONObject p, String key) throws JSONException, IOException {
        Object n = p.get(key);
        if (!(n instanceof Long || n instanceof Integer))
            throw new IOException("Invalid Sendspin number");
        return ((Number)n).longValue();
    }

    private void command(JSONObject player) throws IOException, JSONException {
        switch (player.getString("command")) {
            case "volume":
                long v = integer(player, "volume");
                if (v < 0 || v > 100) throw new IOException("Invalid Sendspin volume");
                volume = (int)v;
                break;
            case "mute":
                Object b = player.get("mute");
                if (!(b instanceof Boolean)) throw new IOException("Invalid Sendspin mute");
                muted = (Boolean)b;
                break;
            default: return;
        }
        out.volume(volume, muted);
        state();
    }

    private void start(JSONObject p) throws IOException, JSONException {
        if (!ready() || !"pcm".equals(p.getString("codec")) || integer(p, "channels") != 2
                || integer(p, "bit_depth") != 16 || integer(p, "sample_rate") != 48000)
            throw new IOException("Unsupported Sendspin stream");
        if (!streaming) {
            out.format(48000, 2);
            streaming = true;
        }
    }

    private long presentation(long serverUs) {
        for (int i = 1; i <= count; i++) {
            int slot = (next - i + serverTimes.length) % serverTimes.length;
            if (serverTimes[slot] == serverUs) return localTimes[slot];
        }
        return clock.localTime(serverUs);
    }

    void binary(byte[] data) throws IOException {
        if (data.length == 0) throw new IOException("Missing Sendspin type");
        if (data[0] != 4) return;
        int length = data.length - HEADER;
        if (!streaming || length <= 0 || length > BUFFER_BYTES || length % 4 != 0)
            throw new IOException("Invalid Sendspin audio chunk");
        long server = ByteBuffer.wrap(data).getLong(1);
        long local = clock.localTime(server);
        serverTimes[next] = server;
        localTimes[next] = local;
        next = (next + 1) % serverTimes.length;
        if (count < serverTimes.length) count++;
        out.pcm(data, HEADER, length, local);
    }
}

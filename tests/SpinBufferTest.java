package app.partydeck;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Deterministic fake output, no SDK, real network, device or speaker required. */
public final class SpinBufferTest {
    private static final byte[] FRAME = {1,2,3,4};
    private static long now() { return System.nanoTime() / 1000; }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    private static void until(BooleanSupplier condition) throws InterruptedException {
        long deadline = now() + 2_000_000;
        while (!condition.getAsBoolean()) {
            check(now() < deadline);
            Thread.sleep(2);
        }
    }

    private interface Request { void run() throws IOException; }
    private static void rejected(Request request) throws IOException {
        try { request.run(); throw new AssertionError("Should reject"); }
        catch (IOException expected) {}
    }

    private static final class Fake implements SpinBuffer.Output {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final AtomicInteger errors = new AtomicInteger();
        final SpinBuffer player = new SpinBuffer(this, errors::incrementAndGet);
        volatile int opened, started, released;
        volatile long firstPlay;
        volatile float gain = -1;
        volatile boolean block, fail;
        boolean active;

        public void open(int hz, int channels) {
            check(!active && hz == 48000 && channels == 2);
            active = true;
            opened++;
        }
        public void gain(float level) { check(active); gain = level; }
        public void play() {
            check(active && gain >= 0 && gain <= 1);
            if (started == 0) firstPlay = now();
            started++;
        }
        public void write(ByteBuffer b) throws IOException {
            check(active && b.remaining() % 4 == 0);
            if (fail) throw new IOException("Disconnected");
            if (!block) for (int n = 0; n < 4; n++) bytes.write(b.get());
        }
        public void release() {
            check(active);
            active = false;
            released++;
        }
    }

    private static void timingAndGain() throws Exception {
        Fake f = new Fake();
        SpinBuffer p = f.player;
        try {
            p.format(48000,2);
            byte[] reusable = {99,2,3,4,5,6,7,8,9,99};
            long t = now() + 300_000;
            p.pcm(reusable,1,8,t);
            Arrays.fill(reusable,(byte)0);
            p.format(48000,2); // In-place update must preserve buffered audio.
            p.pcm(FRAME,0,4,t + 150_000);
            p.pcm(FRAME,0,4,t + 170_000);
            p.clearFrom(t + 150_000);
            p.pcm(new byte[]{10,11,12,13},0,4,t + 150_000);
            until(() -> f.bytes.size() == 12 && f.started == 1);
            check(f.firstPlay >= t && f.gain == 0);
            check(Arrays.equals(f.bytes.toByteArray(),new byte[]{2,3,4,5,6,7,8,9,10,11,12,13}));
            p.volume(2,false);
            check(f.gain > .0028f && f.gain < .0029f);
            for (int i = 0; i <= 100; i++) {
                p.volume(i,false);
                check(f.gain >= 0 && f.gain <= i / 100f);
            }
            check(f.gain == 1f);
            p.volume(100,true);
            check(f.gain == 0);
            p.volume(100,false);
            check(f.gain == 1f);
            p.volume(0,false);
            check(f.gain == 0);
            p.volume(101,false);
            check(f.gain == 0);
            p.stop();
            p.stop();
            check(f.released == 1 && f.errors.get() == 0);
            rejected(() -> p.pcm(FRAME,0,4,now()));
        } finally { p.close(); }
    }

    private static void seekAndRestart() throws Exception {
        Fake f = new Fake();
        SpinBuffer p = f.player;
        try {
            p.format(48000,2);
            p.pcm(FRAME,0,4,now() + 5_000_000);
            p.clear();
            check(f.opened == 0);
            f.block = true;
            p.pcm(FRAME,0,4,now());
            until(() -> f.started == 1);
            p.clear();
            p.clear();
            f.block = false;
            p.pcm(new byte[]{4,3,2,1},0,4,now());
            until(() -> f.started == 2);
            check(f.released == 1 && Arrays.equals(f.bytes.toByteArray(),new byte[]{4,3,2,1}));
            p.clearFrom(now() - 100_000);
            until(() -> f.released == 2);
            p.stop();
            p.format(48000,2);
            f.fail = true;
            p.pcm(FRAME,0,4,now());
            until(() -> f.errors.get() == 1);
            check(f.released == 3 && f.started == 2);
            rejected(() -> p.format(48000,2));
        } finally { p.close(); }
    }

    private static void bounds() throws Exception {
        Fake f = new Fake();
        SpinBuffer p = f.player;
        try {
            rejected(() -> p.format(0,2));
            rejected(() -> p.format(48000,3));
            p.format(48000,2);
            rejected(() -> p.pcm(FRAME,Integer.MAX_VALUE,4,now()));
            p.format(48000,2);
            rejected(() -> p.pcm(FRAME,0,3,now()));
            p.format(48000,2);
            rejected(() -> p.pcm(FRAME,0,4,Long.MAX_VALUE));
            p.format(48000,2);
            long t = now() + 5_000_000;
            byte[] packet = new byte[8192];
            for (int i=0; i<256; i++) p.pcm(packet,0,packet.length,t);
            rejected(() -> p.pcm(FRAME,0,4,t));
            p.format(48000,2);
            for (int i=0; i<2048; i++) p.pcm(FRAME,0,4,t);
            rejected(() -> p.pcm(FRAME,0,4,t));
            check(f.opened == 0);
        } finally { p.close(); }
        rejected(() -> p.format(48000,2));
    }

    public static void main(String[] args) throws Exception {
        timingAndGain();
        seekAndRestart();
        bounds();
        System.out.println("PASS Sendspin PCM timing, partial writes, attenuation, seek, cutoff, failure and limits");
    }
}

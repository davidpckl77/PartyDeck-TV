package app.partydeck;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Iterator;

/** One writer owns the timed PCM queue. The network reader never sleeps for a timestamp. */
final class SpinBuffer {
    interface Output {
        void open(int rate, int channels) throws IOException;
        void gain(float gain) throws IOException;
        void play() throws IOException;
        /** Nonblocking, advances the buffer by the number of bytes accepted. */
        void write(ByteBuffer bytes) throws IOException;
        void release();
    }

    // Room for a full advertised MiB, plus in-flight data. Also bound tiny packet floods.
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PACKETS = 2048;
    private static final long PRIME_US = 120_000;
    private static final long STALL_US = 1_500_000;

    private static final class Packet {
        final long due;
        final ByteBuffer bytes;

        Packet(long due, byte[] src, int offset, int length) {
            this.due = due;
            bytes = ByteBuffer.wrap(Arrays.copyOfRange(src, offset, offset + length));
        }
    }

    private final ArrayDeque<Packet> queue = new ArrayDeque<>();
    private final Output output;
    private final Runnable onFatal;
    private int rate, channels, allocated;
    private boolean closed, open;
    private Thread writer;
    private long newestWrite = Long.MIN_VALUE, discardAt = Long.MAX_VALUE;
    private float gain; // Silent until the player explicitly sets a level.

    SpinBuffer(Output output, Runnable onFatal) {
        this.output = output;
        this.onFatal = onFatal;
    }

    synchronized void format(int sampleRate, int channelCount) throws IOException {
        if (rate != 0 && sampleRate == rate && channelCount == channels) return;
        stop();
        if (closed || sampleRate < 8000 || sampleRate > 192000 ||
                (channelCount != 1 && channelCount != 2)) throw new IOException("Unsupported PCM format");
        rate = sampleRate;
        channels = channelCount;
    }

    synchronized void pcm(byte[] data, int offset, int length, long due) throws IOException {
        if (closed || rate == 0 || data == null || offset < 0 || length <= 0 ||
                offset > data.length - length || length % (2 * channels) != 0 ||
                due > now() + 10_000_000L || length > MAX_BYTES - allocated ||
                queue.size() >= MAX_PACKETS) {
            stop();
            throw new IOException("Invalid or excessive Sendspin audio");
        }
        if (due < now() - STALL_US) return;
        queue.addLast(new Packet(due, data, offset, length));
        allocated += length;
        if (writer == null) {
            writer = new Thread(this::run, "PartyDeck PCM");
            writer.start();
        } else if (queue.size() == 1) notifyAll();
    }

    void volume(int percent, boolean muted) {
        synchronized (this) {
            if (closed) return;
            // Software attenuation only. At 100% the signal passes through unchanged.
            float x = muted || percent < 0 || percent > 100 ? 0 : percent / 100f;
            gain = x * (float)Math.sqrt(x);
            if (!open) return;
            try {
                output.gain(gain);
                return;
            } catch (IOException | RuntimeException failure) {
                close();
            }
        }
        onFatal.run();
    }

    synchronized void clear() {
        // A stale writer cannot reach a reopened track, even across a very quick seek.
        writer = null;
        queue.clear();
        allocated = 0;
        notifyAll();
        releaseOutput();
    }

    /** The cutoff is a chunk boundary. Preserve the prefix and all subsequent arrivals. */
    synchronized void clearFrom(long due) {
        for (Iterator<Packet> it = queue.iterator(); it.hasNext();) {
            Packet packet = it.next();
            if (packet.due >= due) {
                allocated -= packet.bytes.capacity();
                it.remove();
            }
        }
        // AudioTrack cannot trim its own tail on API 21. If part of that tail was
        // handed off, let the prefix play, then flush before writing replacements.
        if (open && newestWrite >= due) discardAt = Math.min(due, discardAt);
        notifyAll();
    }

    private void releaseOutput() {
        newestWrite = Long.MIN_VALUE;
        discardAt = Long.MAX_VALUE;
        if (open) {
            open = false;
            output.release();
        }
    }

    synchronized void stop() {
        clear();
        rate = channels = 0;
    }

    synchronized void close() {
        closed = true;
        stop();
    }

    private static long now() { return System.nanoTime() / 1000; }

    private void sleepUs(long us) throws InterruptedException {
        if (us > 0) wait(us / 1000, (int)(us % 1000) * 1000);
    }

    private void run() {
        synchronized (this) {
            try {
                pump();
                return;
            } catch (InterruptedException | IOException | RuntimeException failure) {
                if (writer != Thread.currentThread()) return;
                close();
            }
        }
        onFatal.run();
    }

    // Only wait() releases the lock here. Every wake-up rechecks writer ownership before
    // touching a packet or the track. PCM writes never block on Android's output buffer.
    private void pump() throws IOException, InterruptedException {
        long start = 0, lastProgress = 0;
        boolean playing = false, attempted = false;
        while (writer == Thread.currentThread()) {
            Packet packet = queue.peekFirst();
            long time = now();
            if (time >= discardAt || (!playing && start >= discardAt)) {
                releaseOutput();
                playing = attempted = false;
            }
            if (!open && packet == null) {
                writer = null;
                return;
            }
            if (open && !playing && attempted && time >= start) {
                output.play();
                playing = true;
                lastProgress = now();
                continue;
            }
            if (discardAt != Long.MAX_VALUE) {
                sleepUs((playing ? discardAt : start) - time);
                continue;
            }
            if (open && time - lastProgress > STALL_US) {
                if (packet != null && packet.due <= time) throw new IOException("Audio output stalled");
                releaseOutput(); // Release focus even if the server disappeared without a stop.
                playing = attempted = false;
                continue;
            }
            long delay = packet == null ? lastProgress + STALL_US - time :
                    packet.due - time - PRIME_US;
            if (delay > 0) {
                if (open) delay = Math.min(delay, (playing ? lastProgress + STALL_US : start) - time);
                sleepUs(delay);
                continue;
            }
            if (packet == null) continue;
            if (!open) {
                open = true;
                output.open(rate, channels);
                output.gain(gain);
                start = packet.due;
                lastProgress = now();
            }
            int before = packet.bytes.position();
            output.write(packet.bytes);
            attempted = true;
            if (packet.bytes.position() == before) {
                sleepUs(playing ? 5000 : start - now());
            } else {
                lastProgress = now();
                newestWrite = packet.due;
                if (!packet.bytes.hasRemaining()) {
                    allocated -= packet.bytes.capacity();
                    queue.removeFirst();
                }
            }
        }
    }
}

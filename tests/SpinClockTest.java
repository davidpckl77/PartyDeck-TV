package app.partydeck;

/** Deterministic exchanges in microseconds. No network, audio or Android runtime. */
public final class SpinClockTest {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    private static void exchange(SpinClock clock, long start, long offset) {
        // Only the fourth probe traverses a quiet link. Others have asymmetric delay.
        for (int i = 0; i < 8; i++) {
            long a = start + 20_000 * i, b = a + offset + 100;
            long returning = i == 3 ? 100 : 9_000;
            check(clock.observe(a, b, b + 50, a + 150 + returning) == (i == 7));
        }
    }

    public static void main(String[] args) {
        SpinClock clock = new SpinClock();
        for (int i = 0; i < 7; i++) {
            check(!clock.observe(10, 21, 22, 13));
        }
        check(!clock.synced());
        clock.resetBurst(); // Incomplete burst must not seed the next estimate.
        for (int i = 0; i < 8; i++) {
            check(!clock.observe(0, 10, 15, 5)); // zero usable delay
        }
        check(!clock.synced());

        long base = 830_000_000_000L;
        long offset = -600_000_000_000L;
        exchange(clock, base, offset);
        check(clock.synced());
        check(clock.localTime(base + offset + 123_456) == base + 123_456);

        // 100 ppm of rate mismatch, enough observations to use drift correction.
        for (int i = 1; i <= 120; i++)
            exchange(clock, base + i * 5_000_000L, offset + i * 500L);
        long local = base + 120 * 5_000_000L + 60_250;
        check(Math.abs(clock.localTime(local + offset + 60_000 + 500)
                - (local + 500)) <= 1);
        check(Math.abs(clock.localTime(local + offset + 60_000 + 5_000_500)
                - (local + 5_000_000)) <= 1);
        // Unusable near-zero half-round-trip observations must not poison the estimate.
        for (int i = 0; i < 8; i++)
            check(!clock.observe(local, local, local + 10, local + 9));
        check(Math.abs(clock.localTime(local + offset + 60_000) - local) <= 1);
        System.out.println("PASS Sendspin time bursts, jitter, offset, drift and timeout reset");
    }
}

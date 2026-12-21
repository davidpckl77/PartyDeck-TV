package app.partydeck;

/** The same digit buffer is reused for the lifetime of the playing screen. */
final class PlaybackTime {
    // Integer.MAX_VALUE seconds is 596523:14:07.
    final char[] digits = new char[12];
    int start = digits.length;
    private int last = -1;
    float fraction;

    boolean update(int elapsed, int duration) {
        int seconds = Math.max(0, duration > 0 ? Math.min(elapsed, duration) : elapsed);
        float next = duration > 0 ? (float) seconds / duration : 0;
        if (seconds == last && next == fraction) return false;
        fraction = next;
        if (seconds != last) {
            last = seconds;
            start = digits.length;
            pair(seconds % 60);
            digits[--start] = ':';
            int leading = seconds / 60;
            if (leading >= 60) {
                pair(leading % 60);
                digits[--start] = ':';
                leading /= 60;
            }
            do {
                digits[--start] = (char) ('0' + leading % 10);
                leading /= 10;
            } while (leading > 0);
        }
        return true;
    }

    private void pair(int value) {
        digits[--start] = (char) ('0' + value % 10);
        digits[--start] = (char) ('0' + value / 10);
    }

    @Override public String toString() {
        return new String(digits, start, digits.length - start);
    }
}

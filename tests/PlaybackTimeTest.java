package app.partydeck;

/** Compare the reusable clock against independent, zero-padded time strings. */
public final class PlaybackTimeTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static String two(int n) {
        return n < 10 ? "0" + n : Integer.toString(n);
    }

    public static void main(String[] args) {
        PlaybackTime time = new PlaybackTime();
        char[] original = time.digits;
        for (int s=0; s<=360000; s++) {
            check(time.update(s,0));
            String minutes = s < 3600 ? Integer.toString(s/60) : s/3600 + ":" + two(s/60%60);
            check(time.toString().equals(minutes + ":" + two(s%60)));
            check(time.fraction==0 && time.digits==original);
            check(!time.update(s,-1));
        }
        check(time.update(Integer.MAX_VALUE,0) && time.toString().equals("596523:14:07"));
        check(time.update(-1,120) && time.toString().equals("0:00"));
        check(!time.update(0,240));
        check(time.update(60,120) && time.fraction==.5f);
        check(!time.update(60,120));
        check(time.update(60,240) && time.fraction==.25f);
        check(time.update(60,-1) && time.toString().equals("1:00") && time.fraction==0);
        check(time.update(240,120) && time.toString().equals("2:00") && time.fraction==1);
        check(!time.update(121,120));
        check(time.update(1,120) && time.toString().equals("0:01"));
        System.out.println("PASS playback clock through 100 hours, corrected lengths, seeks and duplicate updates");
    }
}

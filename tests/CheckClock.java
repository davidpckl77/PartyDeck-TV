import java.awt.image.BufferedImage;
import java.io.File;
import java.util.BitSet;
import javax.imageio.ImageIO;

/** Verify the rendered clock independently of the accessibility descriptions. */
class CheckClock {
    final BitSet ink = new BitSet();
    final double fill, width;

    CheckClock(String path) throws Exception {
        BufferedImage screen = ImageIO.read(new File(path));
        int w = screen.getWidth(), h = screen.getHeight();
        double scale = Math.min(w / 1280.0, h / 720.0);
        double left = (w - 1280 * scale) / 2, top = (h - 720 * scale) / 2;
        int mint = 0, line = (int) (top + 272.5 * scale);
        for (int x = (int) (left + 365 * scale); x < left + 804 * scale; x++) {
            int color = screen.getRGB(x, line);
            if ((color >> 8 & 255) > 180 && (color >> 16 & 255) < 150) mint++;
        }
        fill = mint / scale;

        // Compare just the shapes of the bright digits, ignoring the dark
        // gradient and slight differences in antialiasing at the edges.
        int first = w, last = 0, pixel = 0;
        for (int y = (int) (top + 279 * scale); y < top + 305 * scale; y++) {
            for (int x = (int) (left + 362 * scale); x < left + 522 * scale; x++, pixel++) {
                if ((screen.getRGB(x, y) >> 8 & 255) < 100) continue;
                ink.set(pixel);
                first = Math.min(first, x);
                last = Math.max(last, x);
            }
        }
        width = (last - first + 1) / scale;
        if (width < 20 || ink.cardinality() < 25 * scale * scale)
            throw new AssertionError("Missing elapsed digits in " + path);
    }

    void checkFill(double fraction, String name) {
        if (Math.abs(fill - 439 * fraction) > 2.5)
            throw new AssertionError(name + " filled " + fill + " of 439, expected " + 439 * fraction);
    }

    void compareDigits(CheckClock other, boolean changed, String name) {
        BitSet difference = (BitSet) ink.clone();
        difference.xor(other.ink);
        if ((difference.cardinality() > ink.cardinality() * .05) != changed)
            throw new AssertionError("Unexpected elapsed pixels during " + name);
    }

    public static void main(String[] paths) throws Exception {
        CheckClock[] shots = new CheckClock[paths.length];
        for (int i = 0; i < paths.length; i++) shots[i] = new CheckClock(paths[i]);
        double[] fractions = {59.0/120, .5, .5, .25, 0, 3599.0/7200, .5, 59.0/120};
        for (int i = 0; i < fractions.length; i++) shots[i].checkFill(fractions[i], paths[i]);
        shots[0].compareDigits(shots[1], true, "minute rollover");
        shots[1].compareDigits(shots[2], false, "pause");
        shots[1].compareDigits(shots[3], false, "duration correction");
        shots[1].compareDigits(shots[4], false, "unknown duration");
        if (shots[6].width < shots[5].width + 5) throw new AssertionError("Missing hour digits");
        shots[0].compareDigits(shots[7], false, "backward seek from hour to seconds");
        shots[8].compareDigits(shots[9], true, "playback between polls");
        if (shots[9].fill <= shots[8].fill + 2) throw new AssertionError("No progress between polls");
        System.out.println("PASS clock and bar pixels during playback, pause, seeks, duration changes and rollover");
    }
}

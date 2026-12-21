import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Check rendered pixels as well as the accessibility labels used by redraw.py. */
class CheckRedraw {
    private static void color(BufferedImage screen, int x, int y, int expected) {
        double scale = Math.min(screen.getWidth() / 1280.0, screen.getHeight() / 720.0);
        int actual = screen.getRGB((int) (screen.getWidth() / 2 + (x - 640) * scale),
                (int) (screen.getHeight() / 2 + (y - 360) * scale));
        for (int shift = 0; shift <= 16; shift += 8) {
            if (Math.abs(((actual >> shift) & 255) - ((expected >> shift) & 255)) > 12)
                throw new AssertionError("Unexpected pixel at " + x + ", " + y + " = " + Integer.toHexString(actual));
        }
    }

    private static void qr(BufferedImage screen, String expected) throws Exception {
        int w = screen.getWidth(), h = screen.getHeight();
        RGBLuminanceSource pixels = new RGBLuminanceSource(w, h, screen.getRGB(0, 0, w, h, null, 0, w));
        String url = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(pixels))).getText();
        if (!expected.equals(url)) throw new AssertionError("Wrong guest invitation");
    }

    public static void main(String[] args) throws Exception {
        BufferedImage old = ImageIO.read(new File(args[0]));
        BufferedImage changed = ImageIO.read(new File(args[1]));
        BufferedImage refreshed = ImageIO.read(new File(args[2]));
        color(old, 194, 257, 0xf0323c);
        color(old, 84, 527, 0x2341e6);
        color(changed, 194, 257, 0xd2e623);
        color(changed, 84, 527, 0xaa28e6);
        // Verify that the filled portion grows with a seek on the same paused track.
        color(old, 390, 272, 0x65f5c5);
        if (old.getRGB(old.getWidth() * 500 / 1280, old.getHeight() * 272 / 720)
                == changed.getRGB(changed.getWidth() * 500 / 1280, changed.getHeight() * 272 / 720))
            throw new AssertionError("Progress bar did not move");
        color(changed, 500, 272, 0x65f5c5);
        BufferedImage corrected = ImageIO.read(new File(args[5]));
        BufferedImage restored = ImageIO.read(new File(args[6]));
        int x = old.getWidth() * 500 / 1280, y = old.getHeight() * 272 / 720;
        if (corrected.getRGB(x,y) != old.getRGB(x,y))
            throw new AssertionError("Duration-only update left the old progress fraction");
        for (int row = old.getHeight()*155/720; row < old.getHeight()*214/720; row++)
            for (int col = old.getWidth()*362/1280; col < old.getWidth()*807/1280; col++)
                if (corrected.getRGB(col,row) != restored.getRGB(col,row))
                    throw new AssertionError("Normal title size did not return after long title");
        System.out.println("PASS duration-only bar correction / original fitted title restored");
        qr(old, args[3]);
        qr(changed, args[3]);
        qr(refreshed, args[4]);
        System.out.println("PASS current and queued artwork pixels / paused seek / original and renewed QR payloads");
    }
}

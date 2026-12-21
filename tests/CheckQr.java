import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.ResultPoint;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

/** Decode an entire emulator screen and assert that only the fixture join URI was shared. */
class CheckQr {
    // Error correction can decode through a translucent Android toast. The
    // refreshed QR should be unobscured even on a fast Back/refresh/reopen.
    private static void checkContrast(BufferedImage image, Result result) {
        int left=image.getWidth(), top=image.getHeight(), right=0, bottom=0;
        for (ResultPoint point : result.getResultPoints()) {
            int x=Math.round(point.getX()), y=Math.round(point.getY());
            left=Math.min(left,x);
            top=Math.min(top,y);
            right=Math.max(right,x);
            bottom=Math.max(bottom,y);
        }
        int shaded=0;
        for (int y=top; y<bottom; y++) for (int x=left; x<right; x++) {
            int green=(image.getRGB(x,y) >>> 8) & 255;
            if (green>45 && green<230) shaded++;
        }
        if (shaded*200 > (right-left)*(bottom-top))
            throw new AssertionError("Replacement QR may be obscured, shaded pixels " + shaded);
    }

    public static void main(String[] paths) throws Exception {
        boolean rotated = false;
        String expected = "http://party.example.test/?join=TVTEST123456";
        for (String path : paths) {
            if (path.equals("--rotated")) {
                rotated = true;
                expected = "https://party.example.test/guest/?join=NEWCODE789&room=TV%20Lounge#/queue";
                continue;
            }
            BufferedImage image = ImageIO.read(new File(path));
            int w = image.getWidth(), h = image.getHeight();
            int[] data = image.getRGB(0, 0, w, h, null, 0, w);
            RGBLuminanceSource source = new RGBLuminanceSource(w, h, data);
            Result result = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)));
            if (!result.getText().equals(expected))
                throw new AssertionError("Unexpected QR content in " + path);
            if (rotated) checkContrast(image, result);
            System.out.println(path + " — guest URL matches");
        }
    }
}

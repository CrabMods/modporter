import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import javax.imageio.ImageIO;

/** Inspect the actual frame for the missing texture, including failures that never reach the log. */
public final class VerifyLegacyClientImage {
    private static final int MIN_HALF = 6;

    private static int classify(int rgb) {
        int red = rgb >>> 16 & 255, green = rgb >>> 8 & 255, blue = rgb & 255;
        if (red < 16 && green < 16 && blue < 16) return -1;
        if (red > 175 && blue > 175 && Math.abs(red - blue) <= 8 && green < 16) return 1;
        return 0;
    }

    private static boolean quadrant(byte[] mask, int w, int x, int y, int color) {
        for (int j = y; j < y + MIN_HALF; j++) {
            for (int i = x; i < x + MIN_HALF; i++) {
                if (mask[j * w + i] != color) return false;
            }
        }
        return true;
    }

    static void verify(File file) throws IOException {
        BufferedImage image = ImageIO.read(file);
        if (image == null || image.getWidth() < 176 || image.getHeight() < 166) {
            throw new IOException("Invalid inventory frame " + file);
        }
        int w = image.getWidth(), h = image.getHeight();
        byte[] mask = new byte[Math.multiplyExact(w, h)];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) mask[y * w + x] = (byte) classify(image.getRGB(x, y));
        }
        for (int y = MIN_HALF; y <= h - MIN_HALF; y++) {
            for (int x = MIN_HALF; x <= w - MIN_HALF; x++) {
                int index = y * w + x;
                int color = mask[index];
                if (color == 0 || mask[index - 1] != -color || mask[index - w] != -color ||
                    mask[index - w - 1] != color) continue;
                if (quadrant(mask, w, x, y, color) && quadrant(mask, w, x - MIN_HALF, y, -color) &&
                    quadrant(mask, w, x, y - MIN_HALF, -color) && quadrant(mask, w, x - MIN_HALF, y - MIN_HALF, color)) {
                    throw new IOException("Missing-texture checkerboard at " + x + "," + y + " in " + file);
                }
            }
        }
        System.out.println("PASS " + file);
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) throw new IllegalArgumentException("Supply at least one inventory screenshot");
        for (String arg : args) verify(new File(arg));
    }
}

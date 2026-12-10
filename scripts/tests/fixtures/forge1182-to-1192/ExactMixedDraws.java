import java.util.Random;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
public class ExactMixedDraws {
    public static void main(String[] args) {
        int ints = 0, longs = 0, gaussians = 0;
        int intDiffs = 0, longDiffs = 0, gaussianDiffs = 0;
        for (long seed : new long[]{0L, -1L, 17L, 1337L, Long.MIN_VALUE, Long.MAX_VALUE, 290977L}) {
            Random old = new Random(seed);
            RandomSource target = new LegacyRandomSource(seed);
            for (int i = 0; i < 10000; ++i) {
                ++ints;
                if (old.nextInt() != target.nextInt()) ++intDiffs;
                ++gaussians;
                if (Double.doubleToRawLongBits(old.nextGaussian()) != Double.doubleToRawLongBits(target.nextGaussian())) ++gaussianDiffs;
                ++longs;
                if (old.nextLong() != target.nextLong()) ++longDiffs;
                ++gaussians;
                if (Double.doubleToRawLongBits(old.nextGaussian()) != Double.doubleToRawLongBits(target.nextGaussian())) ++gaussianDiffs;
                ++gaussians;
                if (Double.doubleToRawLongBits(old.nextGaussian()) != Double.doubleToRawLongBits(target.nextGaussian())) ++gaussianDiffs;
                ++gaussians;
                if (Double.doubleToRawLongBits(old.nextGaussian()) != Double.doubleToRawLongBits(target.nextGaussian())) ++gaussianDiffs;
            }
        }
        System.out.printf("MIXED_DRAWS nextInt=%d/%d nextLong=%d/%d nextGaussian=%d/%d%n",
            ints-intDiffs, ints, longs-longDiffs, longs, gaussians-gaussianDiffs, gaussians);
        if (intDiffs + longDiffs != 0) throw new AssertionError("admitted seeded draw mismatch");
    }
}

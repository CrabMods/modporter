// Compile against the authentic 1.19.2 Forge named runtime.
// Primitive algorithm/evaluation probe only; no world, engine seed, or gameplay claim.
import java.util.Random;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;

final class ExactCropBoundedRng {
    public static void main(String[] args) {
        long[] seeds = {0, 1, -1, 41997, Long.MIN_VALUE, Long.MAX_VALUE};
        int[] bounds = {1, 2, 5, 17, 1024, 1_073_741_825, Integer.MAX_VALUE};
        long tested = 0;
        for (long seed : seeds) {
            Random old = new Random(seed);
            RandomSource current = RandomSource.create(seed);
            if (!(current instanceof LegacyRandomSource)) throw new AssertionError("exact native implementation");
            for (int i = 0; i < 20_000; ++i) {
                int bound = bounds[i % bounds.length];
                int a = old.nextInt(bound);
                int b = current.nextInt(bound);
                if (a != b || old.nextLong() != current.nextLong()) {
                    throw new AssertionError("draw or rejection/continuation differs, seed=" + seed + ", i=" + i);
                }
                ++tested;
            }
        }
        System.out.println("legacy native single positive bounded int + continuation parity: " + tested);
    }
}

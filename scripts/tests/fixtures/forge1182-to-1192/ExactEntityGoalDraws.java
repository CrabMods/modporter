import java.util.Random;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;

public final class ExactEntityGoalDraws {
    public static void main(String[] args) {
        long samples = 0;
        for (int index = 0; index < 100; ++index) {
            long seed = Long.rotateLeft(0x6d2b79f5a123c8e1L * (1L + index), index);
            Random source = new Random(seed);
            RandomSource target = RandomSource.create(seed);
            if (!(target instanceof LegacyRandomSource)) throw new AssertionError("unexpected native implementation");
            for (int step = 0; step < 1200; ++step) {
                if (source.nextInt(3) != target.nextInt(3) || source.nextInt(5) != target.nextInt(5))
                    throw new AssertionError("bounded draw or order");
                for (int axis = 0; axis < 3; ++axis) {
                    if (Double.doubleToRawLongBits(source.nextDouble()) != Double.doubleToRawLongBits(target.nextDouble()))
                        throw new AssertionError("coordinate draw or order");
                }
                float oldPitch = (source.nextFloat() - source.nextFloat()) * 0.2F + 1.0F;
                float newPitch = (target.nextFloat() - target.nextFloat()) * 0.2F + 1.0F;
                if (Float.floatToRawIntBits(oldPitch) != Float.floatToRawIntBits(newPitch))
                    throw new AssertionError("two-draw pitch arithmetic");
                if (source.nextInt() != target.nextInt()) throw new AssertionError("caller continuation");
                samples++;
            }
        }
        System.out.println("EXACT_ENTITY_GOAL_DRAWS sequences=" + samples + " equivalentSeed=true pitch=true worldSeedClaim=false");
    }
}

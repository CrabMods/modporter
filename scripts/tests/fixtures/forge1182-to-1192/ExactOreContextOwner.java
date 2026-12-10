import java.util.Optional;
import java.util.function.LongFunction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;

public final class ExactOreContextOwner {
    private static void check(LongFunction<RandomSource> factory) {
        for (long seed = 0; seed < 128; seed++) {
            RandomSource original = factory.apply(seed);
            RandomSource comparison = factory.apply(seed);
            var ctx = new FeaturePlaceContext<OreConfiguration>(Optional.empty(), null, null, original, null, null);
            if (ctx.random() != original || ctx.random() != ctx.random())
                throw new AssertionError("native context did not keep its original RNG");
            for (int i = 0; i < 25; i++) {
                if (Float.floatToRawIntBits(ctx.random().nextFloat()) != Float.floatToRawIntBits(comparison.nextFloat()) ||
                    ctx.random().nextInt(3) != comparison.nextInt(3) ||
                    Double.doubleToRawLongBits(ctx.random().nextDouble()) != Double.doubleToRawLongBits(comparison.nextDouble()))
                    throw new AssertionError("native getter advanced or replaced the context stream");
            }
        }
    }

    public static void main(String[] args) {
        check(RandomSource::create);
        check(XoroshiroRandomSource::new);
        System.out.println("ORE_CONTEXT_NATIVE_OWNER families=2 callTriples=6400 sameIdentity=true noWorldSeedClaim=true");
    }
}

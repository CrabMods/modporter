import java.util.Random;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.FlowerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.core.BlockPos;
public class ExactAnimationRandomProbe {
    private static final class TargetBlock extends Block {
        private TargetBlock(Properties properties) { super(properties); }
        @Override public void animateTick(BlockState state, Level level, BlockPos pos, RandomSource random) {
            if (random.nextBoolean()) random.nextDouble();
        }
    }
    public static void main(String[] args) throws Exception {
        for (Class<?> vanilla : new Class<?>[]{Block.class, BaseEntityBlock.class, FlowerBlock.class, TargetBlock.class}) {
            var signature = vanilla.getMethod("animateTick", BlockState.class, Level.class, BlockPos.class, RandomSource.class);
            if (signature.getReturnType() != void.class) throw new AssertionError(signature);
        }
        for (Class<?> producer : new Class<?>[]{Level.class, LootContext.class}) {
            if (producer.getMethod("getRandom").getReturnType() != RandomSource.class) throw new AssertionError(producer);
        }
        if (PlacementFilter.class.getDeclaredMethod("shouldPlace", PlacementContext.class, RandomSource.class, BlockPos.class)
                .getReturnType() != boolean.class) throw new AssertionError("placement filter descriptor");
        int draws = 0;
        for (long seed : new long[]{0L, -1L, 17L, 1337L, Long.MIN_VALUE, Long.MAX_VALUE}) {
            Random old = new Random(seed);
            RandomSource target = new LegacyRandomSource(seed);
            for (int i = 0; i < 80; ++i) {
                if (old.nextBoolean() != target.nextBoolean() ||
                    Double.doubleToLongBits(old.nextDouble()) != Double.doubleToLongBits(target.nextDouble()) ||
                    Float.floatToIntBits(old.nextFloat()) != Float.floatToIntBits(target.nextFloat()) ||
                    old.nextInt(5) != target.nextInt(5) ||
                    old.nextInt(10) != target.nextInt(10) ||
                    old.nextInt(1) != target.nextInt(1)) throw new AssertionError(seed + ":" + i);
                draws += 6;
            }
        }
        System.out.println("NATIVE_BLOCK_ANIMATE_TICK declared_and_inherited=4 native_producers=2 placement_descriptor=1 exact_legacy_draws=" + draws);
    }
}

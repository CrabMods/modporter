// This native-ABI fixture is compiled against the real mapped Forge target.
// It is not a substitute gameplay test; inspect its no-draw instruction body.
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;

final class ExactConstantBonemeal extends CropBlock {
    ExactConstantBonemeal(Properties settings) {
        super(settings);
    }

    @Override
    public boolean isBonemealSuccess(Level level, RandomSource entropy, BlockPos pos, BlockState state) {
        return false;
    }
}

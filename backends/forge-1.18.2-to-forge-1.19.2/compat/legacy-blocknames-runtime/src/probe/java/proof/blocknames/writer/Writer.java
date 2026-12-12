package proof.blocknames.writer;

import com.modporter.compat.forge1192.blocknames.BlockNames;
import java.util.Objects;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Material;
import net.minecraftforge.fml.common.Mod;

@Mod("mp_names_writer")
public final class Writer {
    private static boolean loaded;

    public Writer() {
        loaded = true;
    }

    public static Block provide(int shape) {
        if (!loaded) throw new AssertionError("Missing writer");
        Block input = new Block(Block.Properties.of(Material.STONE));
        Block assigned = switch (shape) {
            case 0 -> BlockNames.assign(input, "mp_names_reader:one");
            case 1 -> BlockNames.assign(input, "mp_names_reader", "two");
            case 2 -> BlockNames.assign(input, Objects.requireNonNull(ResourceLocation.tryParse("mp_names_reader:one")));
            default -> throw new AssertionError("Unknown fixture shape");
        };
        if (assigned != input) throw new AssertionError("Fluent assignment lost identity");
        return assigned;
    }
}

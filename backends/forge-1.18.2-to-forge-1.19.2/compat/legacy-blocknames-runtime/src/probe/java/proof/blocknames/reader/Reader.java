package proof.blocknames.reader;

import com.modporter.compat.forge1192.blocknames.BlockNames;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.data.event.GatherDataEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.IForgeRegistryModifiable;
import proof.blocknames.writer.Writer;

@Mod("mp_names_reader")
public final class Reader {
    private static int count;

    public Reader(FMLJavaModLoadingContext context) {
        context.getModEventBus().addListener(Reader::data);
        MinecraftForge.EVENT_BUS.addListener(Reader::server);
    }

    private static void data(GatherDataEvent event) {
        if (event.includeServer()) check("data");
    }

    private static void server(ServerStartedEvent event) {
        if (event.getServer().isDedicatedServer()) check("dedicated");
    }

    private static void check(String mode) {
        var mods = ModList.get();
        var host = mods.getModFileById("modporter_forge1192_legacy_blocknames_runtime");
        var writer = mods.getModFileById("mp_names_writer");
        var reader = mods.getModFileById("mp_names_reader");
        if (++count != 1 || host == null || writer == null || reader == null ||
            host == writer || host == reader || reader == writer) {
            throw new AssertionError("Three independent mod files required");
        }
        var registry = ForgeRegistries.BLOCKS;
        if (!(registry instanceof IForgeRegistryModifiable<?> check) || !check.isLocked()) {
            throw new AssertionError("Expected native registry freeze");
        }
        List<Block> inputs = List.of(Writer.provide(0), Writer.provide(1), Writer.provide(2));
        if (inputs.get(0) == inputs.get(1) || inputs.get(1) == inputs.get(2) || inputs.get(2) == inputs.get(0)) {
            throw new AssertionError("Unexpected object alias");
        }
        for (int i = 0; i < inputs.size(); i++) {
            Block value = inputs.get(i);
            String expected = i == 1 ? "mp_names_reader:two" : "mp_names_reader:one";
            if (registry.getHolder(value).filter(Holder::isBound).isPresent() ||
                !expected.equals(String.valueOf(BlockNames.read(value)))) {
                throw new AssertionError("Wrong cross-module pre-name: " + i);
            }
            System.out.println("BLOCK_NAMES_PAIR|" + mode + "|" + i + "|" + expected);
        }
    }
}

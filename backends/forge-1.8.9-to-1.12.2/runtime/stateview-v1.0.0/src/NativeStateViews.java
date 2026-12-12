package com.modporter.runtime.forge1122.stateview;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.block.BlockCommandBlock;
import net.minecraft.block.BlockTripWire;
import net.minecraft.block.properties.PropertyBool;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;

/**
 * Versioned data view. Never register these containers or supply their states to a world.
 * They hold real 2859 state implementations over the same block identities, with 2318 properties.
 */
public final class NativeStateViews {
    public static final String ABI = "forge1122-block-state-view/1";
    private NativeStateViews() {}

    public static void require(String abi) {
        if (!ABI.equals(abi)) throw new LinkageError("MODPORTER_ABI_MISMATCH: state view");
    }
    private static void check(boolean condition, String reason) {
        if (!condition) throw new LinkageError("MODPORTER_STATE_VIEW_HOLD: " + reason);
    }

    private static final class Tables {
        static final PropertyBool SUSPENDED = PropertyBool.create("suspended");
        static final PropertyBool TRIGGERED = PropertyBool.create("triggered");
        static final IBlockState[] wire = new IBlockState[16];
        static final IBlockState[] command = new IBlockState[2];
        static final Map<IBlockState,Integer> reverse = new IdentityHashMap<>();

        static {
            check(!FMLLaunchHandler.isDeobfuscatedEnvironment() &&
                  Loader.instance().hasReachedState(LoaderState.PREINITIALIZATION), "not an installed lifecycle");
            ForgeRegistry<Block> registry = (ForgeRegistry<Block>) ForgeRegistries.BLOCKS;
            ResourceLocation wireName = new ResourceLocation("minecraft:tripwire");
            ResourceLocation commandName = new ResourceLocation("minecraft:command_block");
            ForgeRegistry.Snapshot snapshot = registry.makeSnapshot();
            check(!snapshot.overrides.containsKey(wireName) && !snapshot.overrides.containsKey(commandName) &&
                registry.getValue(wireName) == Blocks.TRIPWIRE && registry.getValue(commandName) == Blocks.COMMAND_BLOCK &&
                Blocks.TRIPWIRE instanceof BlockTripWire && Blocks.COMMAND_BLOCK instanceof BlockCommandBlock,
                "overridden identity");
            BlockStateContainer lines = new BlockStateContainer(Blocks.TRIPWIRE,
                BlockTripWire.POWERED, SUSPENDED, BlockTripWire.ATTACHED, BlockTripWire.DISARMED,
                BlockTripWire.NORTH, BlockTripWire.EAST, BlockTripWire.WEST, BlockTripWire.SOUTH);
            BlockStateContainer commands = new BlockStateContainer(Blocks.COMMAND_BLOCK, TRIGGERED);
            for (IBlockState s : lines.getValidStates()) {
                int meta = (s.getValue(BlockTripWire.POWERED) ? 1 : 0) | (s.getValue(SUSPENDED) ? 2 : 0) |
                    (s.getValue(BlockTripWire.ATTACHED) ? 4 : 0) | (s.getValue(BlockTripWire.DISARMED) ? 8 : 0);
                reverse.put(s, meta);
                if (!s.getValue(BlockTripWire.NORTH) && !s.getValue(BlockTripWire.EAST) &&
                    !s.getValue(BlockTripWire.SOUTH) && !s.getValue(BlockTripWire.WEST)) {
                    check(wire[meta] == null, "ambiguous wire view");
                    wire[meta] = s;
                }
            }
            for (IBlockState s : commands.getValidStates()) {
                int meta = s.getValue(TRIGGERED) ? 1 : 0;
                reverse.put(s, meta);
                check(command[meta] == null, "ambiguous command view");
                command[meta] = s;
            }
            check(reverse.size() == 258, "unexpected state inventory");
            for (IBlockState s : wire) check(s != null, "missing wire view");
            for (IBlockState s : command) check(s != null, "missing command view");
        }
    }

    public static IBlockState initial(String abi, Block block) {
        require(abi);
        if (block == Blocks.TRIPWIRE) return Tables.wire[0];
        if (block == Blocks.COMMAND_BLOCK) return Tables.command[0];
        return block.getDefaultState();
    }
    @SuppressWarnings("deprecation")
    public static IBlockState from(String abi, Block block, int meta) {
        require(abi);
        if (block == Blocks.TRIPWIRE) return Tables.wire[meta & 15];
        if (block == Blocks.COMMAND_BLOCK) return Tables.command[meta & 1];
        return block.getStateFromMeta(meta);
    }
    public static int meta(String abi, Block block, IBlockState state) {
        require(abi);
        if (block != Blocks.TRIPWIRE && block != Blocks.COMMAND_BLOCK) return block.getMetaFromState(state);
        if (state == null) throw new NullPointerException();
        Integer result = Tables.reverse.get(state);
        check(result != null && state.getBlock() == block, "foreign state: no 2318 provenance");
        return result;
    }
}

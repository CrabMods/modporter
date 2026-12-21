package example;

import net.minecraft.init.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.DimensionType;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkPrimer;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;

/** Add to the smoke input only for a disposable paired world check. */
public final class DimensionProbe {
    private static DimensionType kind;
    private static final int FIRST = 37, SECOND = 38;
    public static void register() {
        kind = DimensionType.register("Gallery", "_gallery", 31, Gallery.class, false);
        DimensionManager.registerDimension(FIRST, kind);
        DimensionManager.registerDimension(SECOND, kind);
    }

    public static final class Gallery extends WorldProvider {
        @Override public DimensionType getDimensionType() { return kind; }
        @Override public IChunkGenerator createChunkGenerator() { return new Tiles(world, getDimension()); }
    }

    public static final class Tiles implements IChunkGenerator {
        private final World owner;
        private final int id;
        Tiles(World owner, int id) { this.owner = owner; this.id = id; }
        @Override public Chunk generateChunk(int cx, int cz) {
            ChunkPrimer primer = new ChunkPrimer();
            primer.setBlockState(3, 64, 7, (id == FIRST ? Blocks.GOLD_BLOCK : Blocks.DIAMOND_BLOCK).getDefaultState());
            return new Chunk(owner, primer, cx, cz);
        }
        @Override public void populate(int cx, int cz) {}
        @Override public boolean generateStructures(Chunk chunk, int cx, int cz) { return false; }
        @Override public java.util.List<net.minecraft.world.biome.Biome.SpawnListEntry> getPossibleCreatures(
                net.minecraft.entity.EnumCreatureType type, BlockPos pos) { return java.util.Collections.emptyList(); }
        @Override public BlockPos getNearestStructurePos(World w, String name, BlockPos pos, boolean fresh) { return null; }
        @Override public void recreateStructures(Chunk chunk, int cx, int cz) {}
        @Override public boolean isInsideStructure(World w, String name, BlockPos pos) { return false; }
    }

    public static void inspect(net.minecraft.server.MinecraftServer server) {
        WorldServer base = server.getWorld(0);
        BlockPos marker = new BlockPos(35, 64, -9);
        BlockPos persisted = marker.up();
        net.minecraft.block.state.IBlockState before = base.getBlockState(persisted);
        WorldServer first = server.getWorld(FIRST);
        WorldServer second = server.getWorld(SECOND);
        if (first == second || first == base || second == base || !(first.provider instanceof Gallery) ||
            !(second.provider instanceof Gallery) || first.provider == second.provider ||
            first.provider.getDimension() != FIRST || second.provider.getDimension() != SECOND)
            throw new IllegalStateException("Wrong world or provider");
        if (first.getBlockState(marker).getBlock() != Blocks.GOLD_BLOCK ||
            second.getBlockState(marker).getBlock() != Blocks.DIAMOND_BLOCK)
            throw new IllegalStateException("Wrong generated terrain");
        boolean fresh = first.isAirBlock(persisted) && second.isAirBlock(persisted);
        if (fresh) {
            first.setBlockState(persisted, Blocks.EMERALD_BLOCK.getDefaultState());
            second.setBlockState(persisted, Blocks.IRON_BLOCK.getDefaultState());
        }
        if (first.getBlockState(persisted).getBlock() != Blocks.EMERALD_BLOCK ||
            second.getBlockState(persisted).getBlock() != Blocks.IRON_BLOCK ||
            base.getBlockState(persisted) != before)
            throw new IllegalStateException("Cross-dimension save contamination");
        System.out.println(fresh ? "MODPORTER_DIMENSIONS_CREATED" : "MODPORTER_DIMENSIONS_REOPENED");
    }
}

package check.entry;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.profiler.Profiler;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.relauncher.Side;
import sample.Consumer;
public final class LoaderEntry {
    private static final class NoChunks extends World {
        NoChunks() { super(null, new WorldInfo(new NBTTagCompound()), new WorldProviderSurface(), new Profiler(), false); }
        @Override protected IChunkProvider createChunkProvider() { throw new AssertionError("chunk generation"); }
        @Override protected boolean isChunkLoaded(int x, int z, boolean allowEmpty) { throw new AssertionError("chunk access"); }
    }
    public static void main(String[] args) {
        if (FMLLaunchHandler.side() != Side.SERVER || FMLLaunchHandler.isDeobfuscatedEnvironment()) throw new AssertionError();
        java.io.PrintStream out = System.out;
        Bootstrap.register();
        Consumer.exercise(out, new NoChunks());
        out.println("IEEP:SRG-LIFECYCLE");
    }
}

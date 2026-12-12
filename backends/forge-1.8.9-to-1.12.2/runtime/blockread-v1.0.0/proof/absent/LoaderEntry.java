package check.entry;

import com.modporter.runtime.forge1122.blockread.NativeBlockRead;
import java.io.PrintStream;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.profiler.Profiler;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.storage.WorldInfo;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.relauncher.Side;

public final class LoaderEntry {
    private static final class Base extends World {
        Base() { super(null, new WorldInfo(new NBTTagCompound()), new WorldProviderSurface(), new Profiler(), false); }
        @Override protected IChunkProvider createChunkProvider() { throw new AssertionError("generation"); }
        @Override protected boolean isChunkLoaded(int x, int z, boolean empty) { throw new AssertionError("loading"); }
    }
    public static void main(String[] args) {
        if (FMLLaunchHandler.side() != Side.SERVER || FMLLaunchHandler.isDeobfuscatedEnvironment()) throw new AssertionError();
        PrintStream out = System.out;
        Bootstrap.register();
        try {
            NativeBlockRead.read(NativeBlockRead.ABI, new Base(), new BlockPos(0,0,0));
            throw new AssertionError("accepted missing plugin");
        } catch (LinkageError held) {
            if (!held.getMessage().startsWith("MODPORTER_BLOCKREAD_HOLD: missing World entry")) throw held;
        }
        out.println("BLOCK_PLUGIN_ABSENT_HELD");
    }
}

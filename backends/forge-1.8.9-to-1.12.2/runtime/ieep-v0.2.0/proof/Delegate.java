package check.boot;

import java.io.File;
import java.util.List;
import net.minecraft.launchwrapper.ITweaker;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraftforge.fml.common.launcher.FMLServerTweaker;

public final class Delegate implements ITweaker {
    private final FMLServerTweaker server = new FMLServerTweaker();
    public void acceptOptions(List<String> args, File gameDir, File assetsDir, String profile) {
        server.acceptOptions(args, gameDir, assetsDir, profile);
    }
    public void injectIntoClassLoader(LaunchClassLoader loader) {
        server.injectIntoClassLoader(loader);
    }
    public String[] getLaunchArguments() { return server.getLaunchArguments(); }
    public String getLaunchTarget() {
        if (!"net.minecraft.server.MinecraftServer".equals(server.getLaunchTarget())) {
            throw new AssertionError("server loader not selected");
        }
        return "check.entry.LoaderEntry";
    }
}

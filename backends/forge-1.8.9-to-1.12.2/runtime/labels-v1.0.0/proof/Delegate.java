package check.boot;

import java.io.File;
import java.util.List;
import net.minecraft.launchwrapper.ITweaker;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraftforge.fml.common.launcher.FMLTweaker;

public final class Delegate implements ITweaker {
    private final FMLTweaker server = new FMLTweaker();
    public void acceptOptions(List<String> args, File gameDir, File assetsDir, String profile) {
        server.acceptOptions(args, gameDir, assetsDir, profile);
    }
    public void injectIntoClassLoader(LaunchClassLoader loader) {
        server.injectIntoClassLoader(loader);
    }
    public String[] getLaunchArguments() { return server.getLaunchArguments(); }
    public String getLaunchTarget() {
        if (!"net.minecraft.client.main.Main".equals(server.getLaunchTarget())) {
            throw new AssertionError("client loader not selected");
        }
        return "check.entry.LoaderEntry";
    }
}

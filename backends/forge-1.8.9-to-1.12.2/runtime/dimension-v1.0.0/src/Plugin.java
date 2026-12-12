package com.modporter.runtime.forge1122.dimension.boot;

import java.util.Map;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;

@IFMLLoadingPlugin.Name("ModPorter legacy dimension slot")
@IFMLLoadingPlugin.MCVersion("1.12.2")
@IFMLLoadingPlugin.SortingIndex(1001)
@IFMLLoadingPlugin.TransformerExclusions({"com.modporter.runtime.forge1122.dimension.boot."})
public final class Plugin implements IFMLLoadingPlugin {
    public String[] getASMTransformerClass() {
        return new String[] {"com.modporter.runtime.forge1122.dimension.boot.Patch"};
    }
    public String getModContainerClass() { return null; }
    public String getSetupClass() { return null; }
    public void injectData(Map<String, Object> data) {}
    public String getAccessTransformerClass() { return null; }
}

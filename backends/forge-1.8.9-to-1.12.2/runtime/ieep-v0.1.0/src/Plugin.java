package proof.ieep.boot;
import java.util.Map;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;
@IFMLLoadingPlugin.Name("ModPorter IEEP test only")
@IFMLLoadingPlugin.MCVersion("1.12.2")
@IFMLLoadingPlugin.SortingIndex(1001)
@IFMLLoadingPlugin.TransformerExclusions({"proof.ieep.boot"})
public class Plugin implements IFMLLoadingPlugin {
 public String[] getASMTransformerClass(){return new String[]{"proof.ieep.boot.Patch"};}
 public String getModContainerClass(){return null;}
 public String getSetupClass(){return null;}
 public void injectData(Map<String,Object> data){}
 public String getAccessTransformerClass(){return null;}
}

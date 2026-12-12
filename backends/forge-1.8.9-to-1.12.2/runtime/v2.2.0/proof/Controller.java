package check.owner;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
@Mod(modid="decorationroute", name="Decoration lifecycle check",version="1")
public class Controller {
    @Mod.EventHandler public void init(FMLPreInitializationEvent event) {
        check.entry.LoaderEntry.registerDuringPreInit();
    }
}

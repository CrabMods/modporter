package probe;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.client.renderer.GameRenderer;
public final class Probe {
  public static final ResourceKey<Registry<Biome>> AUTHENTIC_SERVER_ROLE=Registry.BIOME_REGISTRY;
  public static Class<GameRenderer> AUTHENTIC_CLIENT_DECLARATION(){return GameRenderer.class;}
}

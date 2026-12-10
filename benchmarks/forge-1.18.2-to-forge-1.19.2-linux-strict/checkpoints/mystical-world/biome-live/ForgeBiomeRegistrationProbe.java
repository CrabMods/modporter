package portable.fixture;
import com.mojang.serialization.Codec;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.world.BiomeModifier;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.ForgeRegistries;

@Mod("nativebiomeprobe")
public final class ForgeBiomeRegistrationProbe {
  public ForgeBiomeRegistrationProbe() {
    var bus = FMLJavaModLoadingContext.get().getModEventBus();
    CompatibleFeatureModifier.register(bus, "nativebiomeprobe");
    bus.addListener(this::commonSetup);
  }
  private void commonSetup(FMLCommonSetupEvent evt) {
    evt.enqueueWork(() -> {
      var registry = ForgeRegistries.BIOME_MODIFIER_SERIALIZERS.get();
      ResourceLocation id = new ResourceLocation("nativebiomeprobe","legacy_membership_feature");
      Codec<? extends BiomeModifier> value = registry.getValue(id);
      if (value != CompatibleFeatureModifier.CODEC) throw new AssertionError("actual biome codec registry rejected "+id);
      if (registry.containsKey(new ResourceLocation("unrelated_fixture","legacy_membership_feature"))) throw new AssertionError("unexpected alias");
      NativeSelectionSmoke.main(new String[0]);
      System.out.println("NATIVE_BIOME_FIXTURE_ACTIVE: one real Forge codec registration, no unintended alias, two independent biome namespaces");
    });
  }
}

package modprobe.beta;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstapContext;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
public final class Fixture {
 private static final net.minecraft.resources.ResourceKey<ConfiguredFeature<?,?>> C =
    net.minecraft.resources.ResourceKey.create(Registries.CONFIGURED_FEATURE, new net.minecraft.resources.ResourceLocation("modporter_feature_probe_beta","probe"));
 private static final net.minecraft.resources.ResourceKey<PlacedFeature> P =
    net.minecraft.resources.ResourceKey.create(Registries.PLACED_FEATURE, new net.minecraft.resources.ResourceLocation("modporter_feature_probe_beta:probe"));
 private static final RegistrySetBuilder GRAPH=new RegistrySetBuilder().add(Registries.PLACED_FEATURE,Fixture::placed).add(Registries.CONFIGURED_FEATURE,Fixture::configured);
 private static void configured(BootstapContext<ConfiguredFeature<?,?>> c) {
  c.register(C, new ConfiguredFeature<>(net.minecraft.world.level.levelgen.feature.Feature.NO_OP,
    net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration.INSTANCE));
 }
 private static void placed(BootstapContext<PlacedFeature> p) {
  net.minecraft.core.HolderGetter<ConfiguredFeature<?,?>> handles = p.lookup(Registries.CONFIGURED_FEATURE);
  p.register(P, new PlacedFeature(handles.getOrThrow(C), java.util.List.of(net.minecraft.world.level.levelgen.placement.CountPlacement.of(8))), com.mojang.serialization.Lifecycle.stable());
 }
 private static net.minecraft.data.DataProvider provider(net.minecraft.data.DataGenerator generator) {
  return new net.minecraftforge.common.data.DatapackBuiltinEntriesProvider(generator.getPackOutput(),
   java.util.concurrent.CompletableFuture.completedFuture(net.minecraft.data.registries.VanillaRegistries.createLookup()),
   GRAPH, java.util.Set.of("modporter_feature_probe_beta"));
 }
}

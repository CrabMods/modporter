package com.modporter.compat.forge1192.worldgen;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/** Only the two authored biome inputs, sourced from their actual owned registry context. */
public final class ScopedBiomeLookup1192 {
    private ScopedBiomeLookup1192() {}

    public record Inputs(HolderLookup<PlacedFeature> placed,HolderLookup<ConfiguredWorldCarver<?>> carvers) {
        public ScopedBiomeSettings1192 builder(){return new ScopedBiomeSettings1192(placed,carvers);}
    }

    public static Inputs ordered(RegistryAccess context) {
        var placed=owned(context,Registry.PLACED_FEATURE_REGISTRY);
        var carvers=owned(context,Registry.CONFIGURED_CARVER_REGISTRY);
        return new Inputs(placed,carvers);
    }

    private static <T> HolderLookup<T> owned(RegistryAccess context,ResourceKey<? extends Registry<T>> role) {
        var registry=context.ownedRegistry(role).orElseThrow(
            ()->new IllegalStateException("Missing native biome lookup role "+role.location()));
        if(registry.key()!=role)throw new IllegalStateException("Native biome context returned a foreign typed owner");
        return HolderLookup.forRegistry(registry);
    }
}

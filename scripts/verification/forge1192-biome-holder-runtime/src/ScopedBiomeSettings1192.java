package com.modporter.compat.forge1192.worldgen;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/** Only the ordered holder lookup/accumulation overloads of the reviewed modern builder. */
public final class ScopedBiomeSettings1192 extends BiomeGenerationSettings.Builder {
    private final HolderLookup<PlacedFeature> features;
    private final HolderLookup<ConfiguredWorldCarver<?>> carvers;

    public ScopedBiomeSettings1192(HolderLookup<PlacedFeature> features,
            HolderLookup<ConfiguredWorldCarver<?>> carvers) {
        this.features=features;
        this.carvers=carvers;
    }

    public ScopedBiomeSettings1192 addFeature(GenerationStep.Decoration stage,ResourceKey<PlacedFeature> key) {
        // Modern target evaluation is ordinal first, followed by one typed getter.
        int ordinal=stage.ordinal();
        super.addFeature(ordinal, exact(features,key));
        return this;
    }

    public ScopedBiomeSettings1192 addCarver(GenerationStep.Carving stage,ResourceKey<ConfiguredWorldCarver<?>> key) {
        // In contrast to decoration, the actual getter occurs before native carving stage handling.
        super.addCarver(stage, exact(carvers,key));
        return this;
    }

    @SuppressWarnings("unchecked")
    private static <T> Holder.Reference<T> exact(HolderLookup<T> lookup,ResourceKey<T> key) {
        Holder<T> holder=lookup.get(key).orElseThrow(()->new IllegalStateException("Missing element "+key));
        if (!(holder instanceof Holder.Reference<?> reference))
            throw new IllegalArgumentException("Biome assembly requires the original registry Reference");
        return (Holder.Reference<T>)reference;
    }
}

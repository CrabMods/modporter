package com.modporter.compat.biomeoccurrence;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.world.BiomeGenerationSettingsBuilder;
import net.minecraftforge.common.world.MobSpawnSettingsBuilder;

/** One shared relocated event publisher and per-result historical metadata, not a modern biome modifier. */
final class NativeLegacyBiomePublisher {
    record Metadata(ResourceLocation originalName,LegacyBiomeCategory finalCategory){}
    private static final Map<Biome,Metadata> RESULTS=Collections.synchronizedMap(new WeakHashMap<>());
    private NativeLegacyBiomePublisher(){}

    // Only called after authentic origin verification at the native constructor application.
    static Biome publishThenBuild(PinnedLegacyBiomeIssuer.ReviewedEntry verified,NativeBiomeDecodeApplicative.Fields field){
        var category=Objects.requireNonNull(LegacyBiomeCategory.byName(verified.category()),"Unverified historical category");
        return publish(verified.originalName(),category,field);
    }
    /** Only a separate explicit old DIRECT-origin witness is allowed to enter this lane. */
    static Biome publishExplicitlyAnonymous(LegacyBiomeCategory verified,NativeBiomeDecodeApplicative.Fields field){
        return publish(null,Objects.requireNonNull(verified),field);
    }
    static Metadata readAuthenticatedMetadata(Biome nativeValue){
        var known=RESULTS.get(nativeValue);
        if(known==null)throw new IllegalStateException("No authenticated original Forge biome on this object");
        return known;
    }
    private static Biome publish(ResourceLocation oldName,LegacyBiomeCategory category,NativeBiomeDecodeApplicative.Fields field){
        var event=new LegacyBiomeLoadingEvent(oldName,field.climate(),category,field.effects(),
            new BiomeGenerationSettingsBuilder(field.generation()),new MobSpawnSettingsBuilder(field.spawn()));
        MinecraftForge.EVENT_BUS.post(event);
        // Original Forge builds the edited native settings and biome after publication,
        // before attempting setRegistryName. Keep that ordering for anonymous failures.
        var generation=event.getGeneration().build();
        var spawns=event.getSpawns().build();
        var climate=event.getClimate();
        var biome=new Biome.BiomeBuilder().precipitation(climate.precipitation()).temperature(climate.temperature())
            .temperatureAdjustment(climate.temperatureModifier()).downfall(climate.downfall())
            .specialEffects(event.getEffects()).generationSettings(generation)
            .mobSpawnSettings(spawns).build();
        Objects.requireNonNull(event.getName(),"legacy biome occurrence rejected after dispatch and construction");
        RESULTS.put(biome,new Metadata(event.getName(),event.getCategory()));
        return biome;
    }
}

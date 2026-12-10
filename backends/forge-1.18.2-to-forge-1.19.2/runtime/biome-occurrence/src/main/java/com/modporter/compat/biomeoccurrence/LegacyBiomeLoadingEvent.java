package com.modporter.compat.biomeoccurrence;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraftforge.common.world.BiomeGenerationSettingsBuilder;
import net.minecraftforge.common.world.MobSpawnSettingsBuilder;
import net.minecraftforge.eventbus.api.Event;

/**
 * Relocated source API for authenticated historical occurrences.
 * Never treat registration of a listener to this class as proof it will see arbitrary modern biomes.
 */
public class LegacyBiomeLoadingEvent extends Event {
    private final ResourceLocation name;
    private Biome.ClimateSettings climate;
    private LegacyBiomeCategory category;
    private BiomeSpecialEffects effects;
    private final BiomeGenerationSettingsBuilder gen;
    private final MobSpawnSettingsBuilder spawns;

    public LegacyBiomeLoadingEvent(ResourceLocation name,Biome.ClimateSettings climate,
        LegacyBiomeCategory category,BiomeSpecialEffects effects,
        BiomeGenerationSettingsBuilder gen,MobSpawnSettingsBuilder spawns) {
        this.name=name;this.climate=climate;this.category=category;this.effects=effects;this.gen=gen;this.spawns=spawns;
    }
    public ResourceLocation getName(){return name;}
    public Biome.ClimateSettings getClimate(){return climate;}
    public void setClimate(Biome.ClimateSettings climate){this.climate=climate;}
    public LegacyBiomeCategory getCategory(){return category;}
    public void setCategory(LegacyBiomeCategory category){this.category=category;}
    public BiomeSpecialEffects getEffects(){return effects;}
    public void setEffects(BiomeSpecialEffects effects){this.effects=effects;}
    public BiomeGenerationSettingsBuilder getGeneration(){return gen;}
    public MobSpawnSettingsBuilder getSpawns(){return spawns;}
}

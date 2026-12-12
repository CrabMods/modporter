package com.modporter.runtime.forge1122.biome;

import java.nio.charset.StandardCharsets;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;

/** Public registry facts from the two pinned loaders. Id 127 has no 2318 counterpart. */
final class StockBiomes {
    static final String ORDER = "HOT COLD SPARSE DENSE WET DRY SAVANNA CONIFEROUS JUNGLE SPOOKY DEAD LUSH NETHER END MUSHROOM MAGICAL OCEAN RIVER WATER MESA FOREST PLAINS MOUNTAIN HILLS SWAMP SANDY SNOWY WASTELAND BEACH DESERT FROZEN";
    static final String[] NAMES = new String[256];
    private static final String[] KEYS = new String[256];
    private static final String[] TAGS = new String[256];

    static {
        add(0, "minecraft:ocean", "Ocean", "OCEAN");
        add(1, "minecraft:plains", "Plains", "PLAINS");
        add(2, "minecraft:desert", "Desert", "HOT DRY SANDY");
        add(3, "minecraft:extreme_hills", "Extreme Hills", "MOUNTAIN HILLS");
        add(4, "minecraft:forest", "Forest", "FOREST");
        add(5, "minecraft:taiga", "Taiga", "COLD CONIFEROUS FOREST");
        add(6, "minecraft:swampland", "Swampland", "WET SWAMP");
        add(7, "minecraft:river", "River", "RIVER");
        add(8, "minecraft:hell", "Hell", "HOT DRY NETHER");
        add(9, "minecraft:sky", "The End", "COLD DRY END");
        add(10, "minecraft:frozen_ocean", "FrozenOcean", "COLD OCEAN SNOWY");
        add(11, "minecraft:frozen_river", "FrozenRiver", "COLD RIVER SNOWY");
        add(12, "minecraft:ice_flats", "Ice Plains", "COLD SNOWY WASTELAND");
        add(13, "minecraft:ice_mountains", "Ice Mountains", "COLD MOUNTAIN SNOWY");
        add(14, "minecraft:mushroom_island", "MushroomIsland", "MUSHROOM");
        add(15, "minecraft:mushroom_island_shore", "MushroomIslandShore", "MUSHROOM BEACH");
        add(16, "minecraft:beaches", "Beach", "BEACH");
        add(17, "minecraft:desert_hills", "DesertHills", "HOT DRY HILLS SANDY");
        add(18, "minecraft:forest_hills", "ForestHills", "FOREST HILLS");
        add(19, "minecraft:taiga_hills", "TaigaHills", "COLD CONIFEROUS FOREST HILLS");
        add(20, "minecraft:smaller_extreme_hills", "Extreme Hills Edge", "MOUNTAIN");
        add(21, "minecraft:jungle", "Jungle", "HOT DENSE WET JUNGLE");
        add(22, "minecraft:jungle_hills", "JungleHills", "HOT DENSE WET JUNGLE HILLS");
        add(23, "minecraft:jungle_edge", "JungleEdge", "HOT WET JUNGLE FOREST");
        add(24, "minecraft:deep_ocean", "Deep Ocean", "OCEAN");
        add(25, "minecraft:stone_beach", "Stone Beach", "BEACH");
        add(26, "minecraft:cold_beach", "Cold Beach", "COLD SNOWY BEACH");
        add(27, "minecraft:birch_forest", "Birch Forest", "FOREST");
        add(28, "minecraft:birch_forest_hills", "Birch Forest Hills", "FOREST HILLS");
        add(29, "minecraft:roofed_forest", "Roofed Forest", "DENSE SPOOKY FOREST");
        add(30, "minecraft:taiga_cold", "Cold Taiga", "COLD CONIFEROUS FOREST SNOWY");
        add(31, "minecraft:taiga_cold_hills", "Cold Taiga Hills", "COLD CONIFEROUS FOREST HILLS SNOWY");
        add(32, "minecraft:redwood_taiga", "Mega Taiga", "COLD CONIFEROUS FOREST");
        add(33, "minecraft:redwood_taiga_hills", "Mega Taiga Hills", "COLD CONIFEROUS FOREST HILLS");
        add(34, "minecraft:extreme_hills_with_trees", "Extreme Hills+", "SPARSE FOREST MOUNTAIN");
        add(35, "minecraft:savanna", "Savanna", "HOT SPARSE SAVANNA PLAINS");
        add(36, "minecraft:savanna_rock", "Savanna Plateau", "HOT SPARSE SAVANNA PLAINS");
        add(37, "minecraft:mesa", "Mesa", "MESA SANDY");
        add(38, "minecraft:mesa_rock", "Mesa Plateau F", "SPARSE MESA SANDY");
        add(39, "minecraft:mesa_clear_rock", "Mesa Plateau", "MESA SANDY");
        add(129, "minecraft:mutated_plains", "Sunflower Plains", "PLAINS");
        add(130, "minecraft:mutated_desert", "Desert M", "HOT DRY SAVANNA PLAINS");
        add(131, "minecraft:mutated_extreme_hills", "Extreme Hills M", "HILLS");
        add(132, "minecraft:mutated_forest", "Flower Forest", "FOREST HILLS");
        add(133, "minecraft:mutated_taiga", "Taiga M", "HILLS");
        add(134, "minecraft:mutated_swampland", "Swampland M", "WET SWAMP");
        add(140, "minecraft:mutated_ice_flats", "Ice Plains Spikes", "COLD HILLS SNOWY");
        add(149, "minecraft:mutated_jungle", "Jungle M", "HOT WET HILLS");
        add(151, "minecraft:mutated_jungle_edge", "JungleEdge M", "HOT HILLS");
        add(155, "minecraft:mutated_birch_forest", "Birch Forest M", "HILLS");
        add(156, "minecraft:mutated_birch_forest_hills", "Birch Forest Hills M", "HILLS");
        add(157, "minecraft:mutated_roofed_forest", "Roofed Forest M", "HILLS");
        add(158, "minecraft:mutated_taiga_cold", "Cold Taiga M", "COLD HILLS SNOWY");
        add(160, "minecraft:mutated_redwood_taiga", "Mega Spruce Taiga", "DENSE FOREST");
        add(161, "minecraft:mutated_redwood_taiga_hills", "Redwood Taiga Hills M", "DENSE FOREST");
        add(162, "minecraft:mutated_extreme_hills_with_trees", "Extreme Hills+ M", "HILLS");
        add(163, "minecraft:mutated_savanna", "Savanna M", "HOT SPARSE DRY SAVANNA HILLS");
        add(164, "minecraft:mutated_savanna_rock", "Savanna Plateau M", "HOT SPARSE DRY SAVANNA HILLS");
        add(165, "minecraft:mutated_mesa", "Mesa (Bryce)", "HOT DRY SAVANNA PLAINS");
        add(166, "minecraft:mutated_mesa_rock", "Mesa Plateau F M", "HOT DRY SAVANNA FOREST");
        add(167, "minecraft:mutated_mesa_clear_rock", "Mesa Plateau M", "HOT DRY SAVANNA PLAINS");
    }

    private StockBiomes() {}

    private static void add(int id, String key, String name, String tags) {
        KEYS[id] = key;
        NAMES[id] = name;
        TAGS[id] = tags;
    }

    static byte[] snapshot(boolean early) {
        StringBuilder data = new StringBuilder("types ").append(ORDER);
        StringBuilder text = new StringBuilder(data.toString().replace(' ', '\t')).append('\n');
        for (int id = 0; id < KEYS.length; id++) {
            if (KEYS[id] == null) continue;
            text.append(id).append('\t').append(NAMES[id]).append('\t');
            text.append(early && id >= 128 ? "?" : TAGS[id].replace(' ', '\t')).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }

    static int id(Biome biome) {
        if (biome == null) throw new NullPointerException();
        ForgeRegistry<Biome> registry = (ForgeRegistry<Biome>) ForgeRegistries.BIOMES;
        int id = registry.getID(biome);
        BiomeIndex.require(id >= 0 && id < KEYS.length && KEYS[id] != null &&
            registry.getValue(id) == biome && KEYS[id].equals(String.valueOf(registry.getKey(biome))),
            "not a source stock id/key pair");
        return id;
    }
}

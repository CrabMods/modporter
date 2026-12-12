package com.modporter.runtime.forge1122.biome;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderState;

/** Closed 2318 dictionary. Never call the target's mutating Type.getType or the client name getter. */
public final class NativeBiomeTags {
    public static final String ABI = "forge1122-native-biome-tags/1";
    private static final LegacyBiomeType[] TYPES = new LegacyBiomeType[31];
    private static final Map<String,BiomeIndex> TABLES = new HashMap<>();
    private static String lastVerified;

    static {
        String[] names = StockBiomes.ORDER.split(" ");
        if (names.length != TYPES.length) throw new AssertionError();
        for (int i = 0; i < names.length; i++) TYPES[i] = new LegacyBiomeType(names[i]);
    }

    private NativeBiomeTags() {}

    public static void require(String abi) {
        if (!ABI.equals(abi)) throw new LinkageError("MODPORTER_ABI_MISMATCH: biome dictionary");
    }

    static LegacyBiomeType at(int index) { return TYPES[index]; }

    static int ordinal(String name) {
        for (int i = 0; i < TYPES.length; i++) if (TYPES[i].name().equals(name)) return i;
        return -1;
    }

    public static LegacyBiomeType parse(String abi, String name) {
        require(abi);
        if (name == null) throw new NullPointerException("Name is null");
        int index = ordinal(name);
        if (index < 0)
            throw new IllegalArgumentException("No enum constant net.minecraftforge.common.BiomeDictionary.Type." + name);
        return TYPES[index];
    }

    public static int id(String abi, Biome biome) {
        require(abi);
        return StockBiomes.id(biome);
    }

    public static String name(String abi, Biome biome) {
        return StockBiomes.NAMES[id(abi, biome)];
    }

    private static synchronized BiomeIndex table(String phases) {
        if (phases == null || !phases.equals(lastVerified)) {
            BiomeIndex.require(phases != null && phases.matches("[0-9a-f]{64}(:[0-9a-f]{64}){3}"), "bad phase pins");
            lastVerified = phases;
        }
        LoaderState state = Loader.instance().getLoaderState();
        int slot;
        if (state == LoaderState.PREINITIALIZATION) slot = 0;
        else if (state == LoaderState.INITIALIZATION) slot = 1;
        else if (state == LoaderState.POSTINITIALIZATION) slot = 2;
        else {
            BiomeIndex.require(state == LoaderState.AVAILABLE || state == LoaderState.SERVER_ABOUT_TO_START ||
                state == LoaderState.SERVER_STARTING || state == LoaderState.SERVER_STARTED ||
                state == LoaderState.SERVER_STOPPING || state == LoaderState.SERVER_STOPPED,
                "no source inventory at this phase");
            slot = 3;
        }
        String pin = phases.substring(slot * 65, slot * 65 + 64);
        BiomeIndex index = TABLES.get(pin);
        if (index == null) {
            index = new BiomeIndex(pin);
            TABLES.put(pin, index);
        }
        return index;
    }

    public static LegacyBiomeType[] types(String abi, String phases, Biome biome) {
        int id = id(abi, biome);
        return table(phases).types(id);
    }
}

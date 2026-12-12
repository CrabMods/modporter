package com.modporter.capture.forge189;

import java.nio.charset.StandardCharsets;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.BiomeDictionary;
import net.minecraftforge.common.BiomeDictionary.Type;

/** Observe the actual source phase. Never trigger automatic type inference on an unregistered id. */
@SuppressWarnings("deprecation")
public final class LegacyBiomeIndex {
    private LegacyBiomeIndex() {}

    private static void require(boolean valid, String why) {
        if (!valid) throw new IllegalStateException("unrepresentable old biome dictionary: " + why);
    }

    public static byte[] capture() {
        StringBuilder text = new StringBuilder("types");
        for (Type t : Type.values()) {
            require(t.name().matches("[A-Z_]+"), "type name");
            text.append('\t').append(t.name());
        }
        text.append('\n');
        BiomeGenBase[] entries = BiomeGenBase.getBiomeGenArray();
        for (int id = 0; id < entries.length; id++) {
            BiomeGenBase b = entries[id];
            if (b == null) continue;
            require(b.biomeID == id, "ambiguous id");
            require(b.biomeName != null && b.biomeName.matches("[ -~]+"), "non-text name");
            text.append(id).append('\t').append(b.biomeName);
            if (!BiomeDictionary.isBiomeRegistered(id)) {
                text.append("\t?");
            } else {
                int last = -1;
                for (Type t : BiomeDictionary.getTypesForBiome(b)) {
                    require(t.ordinal() > last, "type order");
                    last = t.ordinal();
                    text.append('\t').append(t.name());
                }
            }
            text.append('\n');
        }
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }
}

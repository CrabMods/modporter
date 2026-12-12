package com.modporter.capture.forge189;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.block.Block;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.FMLControlledNamespacedRegistry;
import net.minecraftforge.fml.common.registry.GameData;

/** Call in the original loader at the read phase. Export bytes, not any SDK classes. */
@SuppressWarnings("deprecation")
public final class LegacyBlockIndex {
    private LegacyBlockIndex() {}
    private static void require(boolean valid, String what) {
        if (!valid) throw new IllegalStateException("unrepresentable old block registry: " + what);
    }

    public static byte[] capture() {
        FMLControlledNamespacedRegistry<Block> registry = GameData.getBlockRegistry();
        Map<ResourceLocation,Integer> ids = new HashMap<>();
        Map<ResourceLocation,ResourceLocation> aliases = new HashMap<>();
        Set<ResourceLocation> substitutions = new HashSet<>(), dummies = new HashSet<>();
        Set<Integer> blocked = new HashSet<>();
        registry.serializeIds(ids);
        registry.serializeAliases(aliases);
        registry.serializeSubstitutions(substitutions);
        registry.serializeDummied(dummies);
        registry.serializeBlockList(blocked);
        require(substitutions.isEmpty() && dummies.isEmpty() && blocked.isEmpty(),
                "substitution, dummy or blocked id");
        TreeMap<Integer,String> byId = new TreeMap<>();
        for (Map.Entry<ResourceLocation,Integer> row : ids.entrySet()) {
            ResourceLocation key = row.getKey();
            int id = row.getValue();
            Block block = registry.getObject(key);
            require(block != null && block == registry.getObjectById(id) && key.equals(registry.getNameForObject(block)),
                    "name/id linkage");
            require(byId.put(id, key.toString()) == null, "duplicate id");
        }
        require(registry.getObjectById(-1) == registry.getObjectById(0) &&
                "minecraft:air".equals(byId.get(0)), "wrong default block");
        StringBuilder text = new StringBuilder();
        for (Map.Entry<Integer,String> row : byId.entrySet())
            text.append(row.getKey()).append('\t').append(row.getValue()).append('\n');
        TreeMap<String,String> byName = new TreeMap<>();
        for (Map.Entry<ResourceLocation,ResourceLocation> row : aliases.entrySet()) {
            require(byName.put(row.getKey().toString(),row.getValue().toString()) == null, "duplicate alias");
        }
        for (Map.Entry<String,String> row : byName.entrySet())
            text.append("alias\t").append(row.getKey()).append('\t').append(row.getValue()).append('\n');
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }
}

package com.modporter.compat.forge1192.blocknames;

import com.google.common.collect.MapMaker;
import java.util.Objects;
import java.util.concurrent.ConcurrentMap;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.GameData;

/**
 * Single-domain Forge 1.19.2 compatibility surface for legacy block names. All pre-name calls in the domain
 * must resolve here. Normal registration always wins over an explicit name.
 */
public final class BlockNames {
    // Weak keys use identity comparison. Do not use WeakHashMap or the
    // registry inverse-key lookup: both can dispatch block equals/hashCode.
    private static final ConcurrentMap<Block, ResourceLocation> NAMES = new MapMaker().weakKeys().makeMap();

    private BlockNames() {}

    public static ResourceLocation read(Block value) {
        Objects.requireNonNull(value);
        var bound = ForgeRegistries.BLOCKS.getHolder(value)
                .filter(Holder::isBound)
                .flatMap(Holder::unwrapKey)
                .map(ResourceKey::location);
        return bound.isPresent() ? bound.get() : NAMES.get(value);
    }

    public static Block assign(Block value, String spelling) {
        Objects.requireNonNull(value);
        ResourceLocation prior = read(value);
        if (prior != null) throw duplicate(spelling, prior);
        ResourceLocation checked = GameData.checkPrefix(spelling, true);
        ResourceLocation raced = NAMES.putIfAbsent(value, checked);
        if (raced != null) throw duplicate(spelling, raced);
        return value;
    }

    public static Block assign(Block value, String namespace, String path) {
        Objects.requireNonNull(value);
        return assign(value, namespace + ":" + path);
    }

    public static Block assign(Block value, ResourceLocation key) {
        Objects.requireNonNull(value);
        return assign(value, key.toString());
    }

    private static IllegalStateException duplicate(String spelling, ResourceLocation prior) {
        return new IllegalStateException("Attempted to set registry name with existing registry name! New: "
                + spelling + " Old: " + prior);
    }
}

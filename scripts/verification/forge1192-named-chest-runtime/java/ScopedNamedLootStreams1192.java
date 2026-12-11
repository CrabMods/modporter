package com.modporter.compat.forge1192.loot;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;

import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.saveddata.SavedData;

/** Scoped 1.20.1 sequence state for the 1.19.2 server. No table/registry changes. */
public final class ScopedNamedLootStreams1192 extends SavedData {
    private final long worldSeed;
    private final Map<ResourceLocation, XoroshiroRandomSource> streams = new HashMap<>();

    public ScopedNamedLootStreams1192(long worldSeed) {
        this.worldSeed = worldSeed;
    }

    /** Matches the modern lookup-vs-draw dirty distinction. */
    public RandomSource borrowForNativeRoot(ResourceLocation key) {
        XoroshiroRandomSource stable = streams.computeIfAbsent(Objects.requireNonNull(key),
            k -> NamedLootSeed1192.initial(worldSeed, k));
        return new NamedLootPerDraw1192(this, stable);
    }

    /** Use on the server thread; callbacks must not retain or leak the native random source. */
    public <T> T use(ResourceLocation key, Function<? super RandomSource, T> operation) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(operation);
        XoroshiroRandomSource source = streams.computeIfAbsent(key, k -> NamedLootSeed1192.initial(worldSeed, k));
        setDirty();
        return operation.apply(source);
    }

    @Override public CompoundTag save(CompoundTag into) {
        streams.forEach((key, random) -> {
            CompoundTag entry = new CompoundTag();
            entry.putLongArray("source", ((NamedLootSeedState) random).modporter$namedLootSeedState());
            into.put(key.toString(), entry);
        });
        return into;
    }

    public static ScopedNamedLootStreams1192 load(long worldSeed, CompoundTag from) {
        ScopedNamedLootStreams1192 out = new ScopedNamedLootStreams1192(worldSeed);
        for (String name : from.getAllKeys()) {
            ResourceLocation key = new ResourceLocation(name);
            if (!key.toString().equals(name) || !from.contains(name, Tag.TAG_COMPOUND)) {
                throw new IllegalArgumentException("Invalid named loot stream entry " + name);
            }
            CompoundTag entry = from.getCompound(name);
            long[] pair = entry.getLongArray("source");
            if (!entry.contains("source", Tag.TAG_LONG_ARRAY) || pair.length != 2 || (pair[0] | pair[1]) == 0L) {
                throw new IllegalArgumentException("Invalid named loot seed state " + name);
            }
            var source = new XoroshiroRandomSource(pair[0], pair[1]);
            out.streams.put(key, source);
        }
        return out;
    }
}

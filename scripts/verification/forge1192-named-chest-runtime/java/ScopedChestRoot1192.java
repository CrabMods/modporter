package com.modporter.compat.forge1192.loot;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;

/** Only called from the verified RandomizableContainerBlockEntity native chest root. */
public final class ScopedChestRoot1192 {
    private static final String STEM = "modporter_named_loot_runtime_1192";
    private ScopedChestRoot1192() {}
    public static void select(LootContext.Builder builder, LootTable loadedObject,
            ServerLevel invocationLevel, boolean alreadyHasExplicitRandom) {
        if (alreadyHasExplicitRandom) return;
        if (!((Object) loadedObject instanceof NamedLootDecodedTable1192 nativeObject)) return;
        ResourceLocation key = nativeObject.modporter$namedLootKey();
        if (key == null) return;
        ServerLevel overworld = invocationLevel.getServer().overworld();
        long seed = overworld.getSeed();
        var data = overworld.getDataStorage().computeIfAbsent(
            from -> ScopedNamedLootStreams1192.load(seed, from),
            () -> new ScopedNamedLootStreams1192(seed), STEM);
        builder.withOptionalRandomSeed(0, data.borrowForNativeRoot(key));
    }
}

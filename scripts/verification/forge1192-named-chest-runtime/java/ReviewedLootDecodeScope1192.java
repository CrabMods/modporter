package com.modporter.compat.forge1192.loot;

import com.google.gson.JsonElement;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootTable;

/** Private lexical decode primitive. It does not grant admission on its own. */
public final class ReviewedLootDecodeScope1192 {
    private record Decode(ResourceLocation tableId, JsonElement original, ResourceLocation key) {}
    private static final ThreadLocal<Decode> active = new ThreadLocal<>();

    private ReviewedLootDecodeScope1192() {}

    public static LootTable decodeOnce(ResourceLocation reviewedTableId, JsonElement exactInput,
            Supplier<LootTable> forgeDecode) {
        Objects.requireNonNull(exactInput);
        Objects.requireNonNull(reviewedTableId);
        if (!exactInput.isJsonObject() || active.get() != null)
            throw new IllegalArgumentException("Unexpected nested or nonobject reviewed loot load");
        ResourceLocation key = NamedLootRootIngress1192.reviewedNamedKey(exactInput.getAsJsonObject());
        if (key == null) throw new IllegalArgumentException("Named admission requires an actual key");
        active.set(new Decode(reviewedTableId, exactInput, key));
        try {
            LootTable loaded = forgeDecode.get();
            if (active.get() != null) throw new IllegalStateException("Native decode did not attach reviewed source");
            return loaded;
        } finally {
            active.remove();
        }
    }

    public static ResourceLocation takeDecodedKey(ResourceLocation forgeId, JsonElement forgeSource) {
        Decode read = active.get();
        if (read == null || read.original != forgeSource || !read.tableId.equals(forgeId)) return null;
        active.remove();
        return read.key;
    }
}

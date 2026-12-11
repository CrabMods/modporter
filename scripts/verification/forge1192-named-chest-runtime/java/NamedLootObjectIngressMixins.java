package com.modporter.compat.forge1192.loot.mixin;

import java.util.Objects;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.modporter.compat.forge1192.loot.NamedLootDecodedTable1192;
import com.modporter.compat.forge1192.loot.ReviewedLootDecodeScope1192;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.LootTables;
import net.minecraftforge.common.ForgeHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = LootTable.class, remap = false)
abstract class NamedLootDecodedTableMixin implements NamedLootDecodedTable1192 {
    @Unique private ResourceLocation modporter$reviewedNamedLootKey;

    @Override public final ResourceLocation modporter$namedLootKey() {
        return this.modporter$reviewedNamedLootKey;
    }

    @Override public final void modporter$bindReviewedNamedLootKey(ResourceLocation key) {
        if (this.modporter$reviewedNamedLootKey != null)
            throw new IllegalStateException("Named key already set on decoded table");
        this.modporter$reviewedNamedLootKey = Objects.requireNonNull(key);
    }
}

@Mixin(value = ForgeHooks.class, remap = false)
abstract class NamedLootForgeObjectIngress {
    // Exact Forge 43.5.0 universal call. The subsequent load event can replace the object.
    @Redirect(method = "loadLootTable(Lcom/google/gson/Gson;Lnet/minecraft/resources/ResourceLocation;Lcom/google/gson/JsonElement;ZLnet/minecraft/world/level/storage/loot/LootTables;)Lnet/minecraft/world/level/storage/loot/LootTable;",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/LootTable;setLootTableId(Lnet/minecraft/resources/ResourceLocation;)V", remap = false),
        require = 1, expect = 1, remap = false)
    private static void modporter$bindDecodedObject(LootTable table, ResourceLocation setId,
            Gson gson, ResourceLocation forgeId, JsonElement source, boolean builtin, LootTables tables) {
        table.setLootTableId(setId);
        var key = ReviewedLootDecodeScope1192.takeDecodedKey(forgeId, source);
        if (key != null) ((NamedLootDecodedTable1192) (Object) table).modporter$bindReviewedNamedLootKey(key);
    }
}

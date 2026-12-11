package com.modporter.compat.forge1192.loot.mixin;

import com.modporter.compat.forge1192.loot.ScopedChestRoot1192;
import net.minecraft.world.entity.player.Player;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

@Mixin(value = LootContext.Builder.class, remap = false)
interface NamedLootChestBuilderAccessor {
    @Accessor(value = "f_78955_", remap = false)
    ServerLevel modporter$capturedLootLevel();
    @Accessor(value = "f_78958_", remap = false)
    RandomSource modporter$capturedExplicitLootRandom();
}

@Mixin(value = RandomizableContainerBlockEntity.class, remap = false)
abstract class ScopedChestRootMixin {
    @Inject(method = "m_59640_(Lnet/minecraft/world/entity/player/Player;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/LootContext$Builder;m_78975_(Lnet/minecraft/world/level/storage/loot/parameters/LootContextParamSet;)Lnet/minecraft/world/level/storage/loot/LootContext;",
            remap = false), locals = LocalCapture.CAPTURE_FAILHARD, require = 1, expect = 1, remap = false)
    private void modporter$reviewedRootOnly(Player player, CallbackInfo info, LootTable decoded, LootContext.Builder builder) {
        var captured = (NamedLootChestBuilderAccessor)(Object)builder;
        ScopedChestRoot1192.select(builder, decoded, captured.modporter$capturedLootLevel(),
            captured.modporter$capturedExplicitLootRandom() != null);
    }
}

package com.modporter.validation.mixin;

import java.util.LinkedHashMap;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.WorldLoader;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The vanilla GameTest server bakes the flat preset against an empty registry.
 * Merge the already decoded, condition-filtered level stems at that point instead of
 * decoding their JSON a second time before the noise settings have been bound. */
@Mixin(value = GameTestServer.class, remap = false)
abstract class GameTestDimensionsMixin {
    @Redirect(method = "lambda$create$1", require = 1, allow = 1,
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/WorldDimensions;bake(Lnet/minecraft/core/Registry;)Lnet/minecraft/world/level/levelgen/WorldDimensions$Complete;"))
    private static WorldDimensions.Complete modporter$includeNativeDimensions(WorldDimensions flat,
            Registry<LevelStem> base, LevelSettings settings, WorldLoader.DataLoadContext context) {
        var dimensions = new LinkedHashMap<>(flat.dimensions());
        var loaded = context.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM);
        for (var key : loaded.registryKeySet()) {
            if (!key.equals(LevelStem.OVERWORLD) && !key.equals(LevelStem.NETHER) && !key.equals(LevelStem.END)) {
                dimensions.put(key, loaded.getValueOrThrow(key));
            }
        }
        return new WorldDimensions(dimensions).bake(base);
    }
}

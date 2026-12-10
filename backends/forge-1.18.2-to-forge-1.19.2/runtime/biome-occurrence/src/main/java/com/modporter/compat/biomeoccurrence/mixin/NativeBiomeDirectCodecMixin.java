package com.modporter.compat.biomeoccurrence.mixin;

import com.modporter.compat.biomeoccurrence.NativeBiomeDirectOccurrenceGate;
import com.mojang.datafixers.kinds.App;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.function.Function;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Pinned to the true Forge 43.5.0 Biome initializer; do not broaden on warnings or mismatch. */
@Mixin(Biome.class)
public abstract class NativeBiomeDirectCodecMixin {
    @Redirect(method="<clinit>",at=@At(value="INVOKE",target="Lcom/mojang/serialization/codecs/RecordCodecBuilder;create(Ljava/util/function/Function;)Lcom/mojang/serialization/Codec;",ordinal=0,remap=false),
        require=1,expect=1,allow=1)
    private static Codec<Biome> modporter$wrapExactDirect(
        Function<RecordCodecBuilder.Instance<Biome>,? extends App<RecordCodecBuilder.Mu<Biome>,Biome>> original) {
        return NativeBiomeDirectOccurrenceGate.wrapNative(RecordCodecBuilder.mapCodec(original));
    }
}

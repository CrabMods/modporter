package com.modporter.compat.biomeoccurrence;

import com.google.gson.JsonElement;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Objects;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;

/**
 * Real 1.19.2 Forge native component applicative; never attaches to the global loader
 * or guesses a category. Occurrence authority must be authenticated before entering.
 */
public final class NativeBiomeDecodeApplicative {
    private NativeBiomeDecodeApplicative(){}
    public record Fields(Biome.ClimateSettings climate,BiomeSpecialEffects effects,
                         BiomeGenerationSettings generation,MobSpawnSettings spawn) {}
    private record Decoded<T>(Fields payload,T result) {}
    @FunctionalInterface public interface Constructor<T> {
        T publishAndConstruct(Fields decoded);
    }

    /**
     * This placement of the callback is intentional: native DataResult applicative calls
     * construction on partial component values if all required fields supply a value, but
     * preserves the resulting partial/error. Do not split parse/getOrThrow before this call.
     */
    public static <T> DataResult<T> decode(DynamicOps<JsonElement> ops,JsonElement originalTarget,
                                         Constructor<T> occurrenceCallback) {
        return applicative(occurrenceCallback).codec().parse(ops,originalTarget).map(Decoded::result);
    }

    static <A,T> DataResult<T> decodeFields(DynamicOps<A> ops,MapLike<A> rawNativeBiome,
                                           Constructor<T> occurrenceCallback) {
        return applicative(occurrenceCallback).decode(ops,rawNativeBiome).map(Decoded::result);
    }

    private static <T> MapCodec<Decoded<T>> applicative(Constructor<T> occurrenceCallback) {
        Objects.requireNonNull(occurrenceCallback);
        return RecordCodecBuilder.mapCodec(i->i.group(
            Biome.ClimateSettings.CODEC.forGetter(v->v.payload.climate),
            BiomeSpecialEffects.CODEC.fieldOf("effects").forGetter(v->v.payload.effects),
            BiomeGenerationSettings.CODEC.forGetter(v->v.payload.generation),
            MobSpawnSettings.CODEC.forGetter(v->v.payload.spawn)
        ).apply(i,(climate,effects,generation,spawn)->{
            var fields=new Fields(climate,effects,generation,spawn);
            return new Decoded<>(fields,occurrenceCallback.publishAndConstruct(fields));
        }));
    }
}

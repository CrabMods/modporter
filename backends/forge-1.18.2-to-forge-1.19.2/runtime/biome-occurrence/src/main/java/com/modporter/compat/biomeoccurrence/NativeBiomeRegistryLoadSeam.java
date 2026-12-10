package com.modporter.compat.biomeoccurrence;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.core.Registry;
import net.minecraft.resources.RegistryResourceAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;

/**
 * Native RegistryLoader entry seam. An authenticated enclosing loader may install a
 * per-operation issuer; policy absence leaves stock parsing untouched for all registries.
 * The canonical element key comes from RegistryLoader, never the Forge transport JSON field.
 */
public final class NativeBiomeRegistryLoadSeam {
    sealed interface Decision permits Reject, Admit {}
    record Reject(String reason) implements Decision {}
    record Admit(NativeBiomeDecodeApplicative.Constructor<Biome> publisher) implements Decision {}

    interface Authority {
        boolean owns(ResourceKey<Biome> actualElement);
        Decision authenticate(ResourceKey<Biome> actualElement,JsonObject targetPayload);
    }
    private static final ThreadLocal<Authority> AUTHORITY=new ThreadLocal<>();

    private NativeBiomeRegistryLoadSeam(){}

    // Only explicitly authenticated loader integration in this package may invoke this.
    // Its issuer must bind true old/new file contents and exact old category/name.
    static <T> T withAuthenticatedIssuer(Authority issuer,Supplier<T> nativeLoader) {
        var prior=AUTHORITY.get(); AUTHORITY.set(Objects.requireNonNull(issuer));
        try { return nativeLoader.get(); }
        finally {
            if(prior==null)AUTHORITY.remove();
            else AUTHORITY.set(prior);
        }
    }

    public static <E> DataResult<RegistryResourceAccess.ParsedEntry<E>> parse(
        RegistryResourceAccess.EntryThunk<E> nativeThunk,DynamicOps<JsonElement> ops,
        Decoder<E> rawDecoder, ResourceKey<? extends Registry<E>> realRegistry,
        ResourceKey<E> realElement) {
        var issuer=AUTHORITY.get();
        if(issuer==null||!realRegistry.equals(Registry.BIOME_REGISTRY)||!realElement.isFor(Registry.BIOME_REGISTRY))
            return nativeThunk.parseElement(ops,rawDecoder);
        @SuppressWarnings("unchecked") ResourceKey<Biome> biome=(ResourceKey<Biome>)(ResourceKey<?>)realElement;
        if(!issuer.owns(biome))return nativeThunk.parseElement(ops,rawDecoder);

        var guarded=new Decoder<E>(){
            @Override public <A> DataResult<Pair<E,A>> decode(DynamicOps<A> inlet,A input){
                if(inlet!=ops||!(input instanceof JsonObject object))
                    return DataResult.error("An authenticated biome registry entry did not reach the native JSON lane");
                // Make an isolated snapshot for the authenticating issuer so it cannot mutate the actual input.
                var decision=issuer.authenticate(biome,object.deepCopy());
                if(decision instanceof Reject denial)return DataResult.error(denial.reason());
                var authorized=(Admit)decision;
                return NativeBiomeDirectOccurrenceGate.afterAuthenticatedDecode(ops,object,replayed->{
                    // Java cannot express equality of DynamicOps<A> and DynamicOps<JsonElement>.
                    // It is checked by identity above, along with this original input being a JsonObject.
                    @SuppressWarnings("unchecked") A sound=(A)replayed;
                    return rawDecoder.decode(inlet,sound);
                },authorized.publisher());
            }
        };
        return nativeThunk.parseElement(ops,guarded);
    }
}

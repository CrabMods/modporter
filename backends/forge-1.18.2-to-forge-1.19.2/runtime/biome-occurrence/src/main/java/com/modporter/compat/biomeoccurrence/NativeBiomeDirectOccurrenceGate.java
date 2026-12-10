package com.modporter.compat.biomeoccurrence;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;
import net.minecraft.world.level.biome.Biome;

/**
 * One-shot exact native map codec decode seam. A separate pinned loader adapter must
 * verify old name/category and the real old/new registry payload before entering.
 * This class does not query any sidecars, infer categories or enable a global callback.
 */
public final class NativeBiomeDirectOccurrenceGate {
    private static final String SCOPE_KEY="modporter:internal_authenticated_biome_occurrence_1182";
    private static final ThreadLocal<Frame> ACTIVE=new ThreadLocal<>();

    private static final class Frame {
        final DynamicOps<JsonElement> ops;
        final JsonObject token=new JsonObject();
        final NativeBiomeDecodeApplicative.Constructor<Biome> publisher;
        boolean consumed;
        Frame(DynamicOps<JsonElement> ops,NativeBiomeDecodeApplicative.Constructor<Biome> publisher){
            this.ops=Objects.requireNonNull(ops);
            this.publisher=Objects.requireNonNull(publisher);
        }
    }
    private NativeBiomeDirectOccurrenceGate(){}

    // Package-private: only the runtime's authenticated old/new loader can issue this scope.
    // The marker is an empty private Gson object matched by identity; lexical source fields can
    // never impersonate it. It is added only to a local deep copy and is never encoded.
    static <T> DataResult<T> afterAuthenticatedOrigin(
        Decoder<T> nativeDecoder,DynamicOps<JsonElement> ops,JsonObject exactInput,
        NativeBiomeDecodeApplicative.Constructor<Biome> publisher) {
        return afterAuthenticatedDecode(ops,exactInput,local->nativeDecoder.parse(ops,local),publisher);
    }

    static <T> DataResult<T> afterAuthenticatedDecode(
        DynamicOps<JsonElement> ops,JsonObject exactInput,
        Function<JsonObject,DataResult<T>> decode,
        NativeBiomeDecodeApplicative.Constructor<Biome> publisher) {
        if(ops.compressMaps()||exactInput.has(SCOPE_KEY))
            return DataResult.error("Unsupported authenticated legacy biome map or reserved input field");
        var prior=ACTIVE.get();var own=new Frame(ops,publisher);var local=exactInput.deepCopy();
        local.add(SCOPE_KEY,own.token);ACTIVE.set(own);
        try{
            var out=decode.apply(local);
            // Claim before running the typed applicative: a legitimate undecodable field can
            // prevent the callback but is still the same authorized, consumed occurrence.
            return own.consumed?out:DataResult.error("Authenticated legacy biome did not reach the exact native DIRECT codec");
        }finally{
            if(prior==null)ACTIVE.remove();
            else ACTIVE.set(prior);
        }
    }

    /** Called by the pinned <clinit> injection at DIRECT construction, before registry aliases capture it. */
    public static Codec<Biome> wrapNative(MapCodec<Biome> originalTargetMapCodec) {
        Objects.requireNonNull(originalTargetMapCodec);
        return new MapCodec<Biome>(){
            @Override public <A> DataResult<Biome> decode(DynamicOps<A> ops,MapLike<A> in){
                var f=ACTIVE.get();
                if(f==null||f.ops!=ops||in.get(SCOPE_KEY)!=f.token)return originalTargetMapCodec.decode(ops,in);
                if(f.consumed)return DataResult.error("Reentrant legacy biome requires its own authenticated occurrence");
                f.consumed=true;
                return NativeBiomeDecodeApplicative.decodeFields(ops,in,f.publisher);
            }
            @Override public <A> RecordBuilder<A> encode(Biome biome,DynamicOps<A> ops,RecordBuilder<A> out){
                return originalTargetMapCodec.encode(biome,ops,out);
            }
            @Override public <A> Stream<A> keys(DynamicOps<A> ops){return originalTargetMapCodec.keys(ops);}
            @Override public String toString(){return "NativeBiomeDirectOccurrenceGate["+originalTargetMapCodec+"]";}
        }.codec();  // retain the native MapCodecCodec dispatch representation
    }
}

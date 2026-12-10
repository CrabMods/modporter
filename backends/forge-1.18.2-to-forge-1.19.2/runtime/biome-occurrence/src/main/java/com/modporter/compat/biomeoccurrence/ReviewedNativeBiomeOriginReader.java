package com.modporter.compat.biomeoccurrence;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Optional;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;

/**
 * Bounded package-local reader for a reviewed named legacy payload. No files are opened,
 * and no proof row is manufactured from the target alone. Stable native part IDs are
 * required here; a separate audited rule must prove any non-category field conversion.
 */
final class ReviewedNativeBiomeOriginReader {
    record TrustedOldLoaderReceipt(String rawOriginalSha256,ResourceKey<Biome> element,
                                  ResourceLocation emittedName,String originalCategory){}
    private static final int MAX=1_000_000;
    private static final String FORGE_NAME="forge:registry_name";
    private static final String RESERVED="modporter:internal_authenticated_biome_occurrence_1182";
    private ReviewedNativeBiomeOriginReader(){}

    /** Entry only for an authenticated issuer of native old loader receipts. */
    static Optional<PinnedLegacyBiomeIssuer.ReviewedEntry> verify(
        TrustedOldLoaderReceipt receipt,byte[] exactOldRawBytes,byte[] exactTargetRawBytes) {
        if(receipt==null||receipt.element()==null||!receipt.element().isFor(Registry.BIOME_REGISTRY)||
           receipt.emittedName()==null||!receipt.element().location().equals(receipt.emittedName())||
           exactOldRawBytes==null||exactTargetRawBytes==null||
           exactOldRawBytes.length>MAX||exactTargetRawBytes.length>MAX)return Optional.empty();
        try{
            var oldText=utf8(exactOldRawBytes);
            var targetText=utf8(exactTargetRawBytes);
            if(!PinnedLegacyBiomeIssuer.sha(oldText).equals(receipt.rawOriginalSha256()))return Optional.empty();
            var old=strictUniqueObject(oldText);var modern=strictUniqueObject(targetText);
            if(old.has(FORGE_NAME)||modern.has(FORGE_NAME)||old.has(RESERVED)||modern.has(RESERVED)||modern.has("category"))
                return Optional.empty();
            var category=old.remove("category");
            if(category==null||!category.isJsonPrimitive()||!category.getAsJsonPrimitive().isString()||
               LegacyBiomeCategory.byName(category.getAsString())==null||!category.getAsString().equals(receipt.originalCategory()))
                return Optional.empty();
            // Both were reparsed from strict bytes; require identical normalized serialization, not Gson double equality.
            if(!old.toString().equals(modern.toString()))return Optional.empty();
            return Optional.of(new PinnedLegacyBiomeIssuer.ReviewedEntry(receipt.element(),receipt.emittedName(),
                receipt.originalCategory(),receipt.rawOriginalSha256(),PinnedLegacyBiomeIssuer.sha(modern.toString())));
        }catch(IOException|RuntimeException malformed){return Optional.empty();}
    }

    private static String utf8(byte[] bits)throws IOException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bits)).toString();
    }

    private static JsonObject strictUniqueObject(String exact)throws IOException {
        try(var reader=new JsonReader(new StringReader(exact))){
            reader.setLenient(false);
            scan(reader,0);
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException("multiple legacy JSON values");
        }
        return JsonParser.parseString(exact).getAsJsonObject();
    }

    private static void safeUnicode(String text)throws IOException {
        for(int i=0;i<text.length();i++){
            var c=text.charAt(i);
            if(Character.isHighSurrogate(c)){
                if(++i==text.length()||!Character.isLowSurrogate(text.charAt(i)))
                    throw new IOException("Malformed UTF-16 escape in legacy JSON");
            }else if(Character.isLowSurrogate(c))throw new IOException("Malformed UTF-16 escape in legacy JSON");
        }
    }
    private static void scan(JsonReader reader,int depth)throws IOException {
        if(depth>64)throw new IOException("historical biome JSON beyond bounded proof");
        switch(reader.peek()){
            case BEGIN_OBJECT -> {
                reader.beginObject();
                var keys=new HashSet<String>();
                while(reader.hasNext()){
                    var key=reader.nextName();
                    safeUnicode(key);
                    if(!keys.add(key))throw new IOException("duplicate historical biome key");
                    scan(reader,depth+1);
                }
                reader.endObject();
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                while(reader.hasNext())scan(reader,depth+1);
                reader.endArray();
            }
            case STRING,NUMBER -> safeUnicode(reader.nextString());
            case BOOLEAN -> reader.nextBoolean();
            case NULL -> reader.nextNull();
            default -> throw new IOException("invalid historical biome JSON value");
        }
    }
}

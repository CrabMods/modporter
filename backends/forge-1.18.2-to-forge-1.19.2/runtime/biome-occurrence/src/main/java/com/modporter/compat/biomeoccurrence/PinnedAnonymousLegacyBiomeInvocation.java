package com.modporter.compat.biomeoccurrence;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.google.gson.JsonElement;
import java.util.Objects;
import net.minecraft.world.level.biome.Biome;

/**
 * Direct application-side historical codec lane. It is not registry load and must be
 * separately issued by the authenticated build/loader. This class neither installs a
 * global hook nor accepts an inferred source category or a modern fallback event.
 */
final class PinnedAnonymousLegacyBiomeInvocation {
    private PinnedAnonymousLegacyBiomeInvocation(){}

    record ReviewedDirectOrigin(String exactOldJsonSha256,String exactTargetJsonSha256) {
        ReviewedDirectOrigin {
            if(exactOldJsonSha256==null||!exactOldJsonSha256.matches("[0-9a-f]{64}")||
               exactTargetJsonSha256==null||!exactTargetJsonSha256.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid already-authenticated anonymous biome origin");
        }
    }

    // Old bytes must already have been authenticated and checked for duplicate keys by
    // the owning project issuer. Sha pins alone are not permission to invoke this route.
    static DataResult<Biome> parse(DynamicOps<JsonElement> ops,ReviewedDirectOrigin proof,
                                  String exactOldJson,String exactTargetJson) {
        Objects.requireNonNull(proof);
        if(exactOldJson.length()>1_000_000||exactTargetJson.length()>1_000_000||
           !PinnedLegacyBiomeIssuer.sha(exactOldJson).equals(proof.exactOldJsonSha256())||
           !PinnedLegacyBiomeIssuer.sha(exactTargetJson).equals(proof.exactTargetJsonSha256()))
            return DataResult.error("Anonymous historical biome codec payload does not match its authenticated origin");
        JsonObject old;
        JsonObject target;
        try{
            old=JsonParser.parseString(exactOldJson).getAsJsonObject();
            target=JsonParser.parseString(exactTargetJson).getAsJsonObject();
        }catch(RuntimeException invalid){return DataResult.error("Invalid authenticated historical biome codec map");}
        if(old.has("forge:registry_name")||target.has("forge:registry_name")||target.has("category"))
            return DataResult.error("Expected the original anonymous direct codec path, not a named registry entry");
        var kind=old.get("category");
        if(kind==null||!kind.isJsonPrimitive()||!kind.getAsJsonPrimitive().isString())
            return DataResult.error("Original anonymous direct codec has no valid historical category");
        var category=LegacyBiomeCategory.byName(kind.getAsString());
        if(category==null)return DataResult.error("Unknown original anonymous direct biome category");
        return NativeBiomeDirectOccurrenceGate.afterAuthenticatedOrigin(Biome.DIRECT_CODEC,ops,target,typed->
              NativeLegacyBiomePublisher.publishExplicitlyAnonymous(category,typed));
    }
}

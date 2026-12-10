package com.modporter.compat.biomeoccurrence;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;

/**
 * Internal binding for already-reviewed, named old registry pack entries.
 * The build-side issuer must authenticate the raw old/new packs and issue exactly the
 * owned registry set; a lexical digest or a category in target JSON alone is not authority.
 * Anonymous old application-side DIRECT calls are not registry entries and are not admitted here.
 */
final class PinnedLegacyBiomeIssuer implements NativeBiomeRegistryLoadSeam.Authority {
    private static final String FORGE_NAME="forge:registry_name"; // native transport only
    private static final String PRIVATE_SCOPE="modporter:internal_authenticated_biome_occurrence_1182";
    private static final Set<String> OLD_CATEGORY=Set.of("none","taiga","extreme_hills","jungle","mesa","plains",
        "savanna","icy","the_end","beach","forest","ocean","desert","river","swamp","mushroom","nether","underground","mountain");
    private final Map<ResourceKey<Biome>,ReviewedEntry> reviewed;
    private final Publisher publisher;

    record ReviewedEntry(ResourceKey<Biome> key, ResourceLocation originalName, String category,
                         String reviewedOldRawSha256, String reviewedTargetJsonSha256) {
        ReviewedEntry {
            Objects.requireNonNull(key);
            Objects.requireNonNull(originalName);
            Objects.requireNonNull(category);
            if (!key.isFor(Registry.BIOME_REGISTRY) || !key.location().equals(originalName) ||
                !OLD_CATEGORY.contains(category) || !exactSha(reviewedOldRawSha256) ||
                !exactSha(reviewedTargetJsonSha256))
                throw new IllegalArgumentException("Not an authenticated named historical biome registry row");
        }
    }
    @FunctionalInterface interface Publisher {
        Biome publishThenBuild(ReviewedEntry occurrence,NativeBiomeDecodeApplicative.Fields nativeParts);
    }

    PinnedLegacyBiomeIssuer(List<ReviewedEntry> authenticatedRows,Publisher publisher) {
        Objects.requireNonNull(authenticatedRows);
        this.publisher=Objects.requireNonNull(publisher);
        if (authenticatedRows.isEmpty() || authenticatedRows.size()>50_000)
            throw new IllegalArgumentException("A bounded complete reviewed origin set is required");
        var map=new HashMap<ResourceKey<Biome>,ReviewedEntry>();
        for(var row:List.copyOf(authenticatedRows))if(map.putIfAbsent(row.key(),row)!=null)
             throw new IllegalArgumentException("Duplicate old biome registry ownership");
        reviewed=Map.copyOf(map);
    }

    @Override public boolean owns(ResourceKey<Biome> key) {return reviewed.containsKey(key);}

    @Override public NativeBiomeRegistryLoadSeam.Decision authenticate(ResourceKey<Biome> key, JsonObject targetSnapshot) {
        var row=reviewed.get(key);
        if (row==null || targetSnapshot==null)
            return new NativeBiomeRegistryLoadSeam.Reject("Missing owned historical biome proof");
        if (targetSnapshot.has("category")||targetSnapshot.has(PRIVATE_SCOPE))
            return new NativeBiomeRegistryLoadSeam.Reject("Reserved old biome metadata is present in native target resource");
        // Bulk and one-at-a-time native paths fill this with different keys. It is never
        // trusted as the historical ID. The real canonical ResourceKey came from RegistryLoader.
        var clean=targetSnapshot.deepCopy();
        var transport=clean.remove(FORGE_NAME);
        if (transport==null||!transport.isJsonPrimitive()||!transport.getAsJsonPrimitive().isString())
            return new NativeBiomeRegistryLoadSeam.Reject("Not a verified Forge registry decode path");
        if (!sha(clean.toString()).equals(row.reviewedTargetJsonSha256()))
            return new NativeBiomeRegistryLoadSeam.Reject("Native target payload does not match reviewed old/new pairing");
        return new NativeBiomeRegistryLoadSeam.Admit(typed->publisher.publishThenBuild(row,typed));
    }

    static String sha(String exact) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(exact.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException missing){throw new IllegalStateException(missing);}
    }

    private static boolean exactSha(String digest){return digest!=null&&digest.matches("[0-9a-f]{64}");}
}

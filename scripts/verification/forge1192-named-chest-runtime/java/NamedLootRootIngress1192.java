package com.modporter.compat.forge1192.loot;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;

/** Closed ingestion and root-selection primitives, not a global loot-table hook. */
public final class NamedLootRootIngress1192 {
    private NamedLootRootIngress1192() {}

    /**
     * Parses only a certified owned JSON input. The caller must bind this value to the
     * newly deserialized object, not an ID lookup that would also reach replacement objects.
     */
    public static ResourceLocation reviewedNamedKey(JsonObject reviewed) {
        if (!reviewed.has("random_sequence")) return null;
        var field = reviewed.get("random_sequence");
        if (!field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) {
            throw new JsonParseException("Expected exact authored random_sequence string");
        }
        String spelling = field.getAsString();
        ResourceLocation key = ResourceLocation.tryParse(spelling);
        if (key == null || !key.toString().equals(spelling)) {
            throw new JsonParseException("Unauthenticated random_sequence spelling: " + spelling);
        }
        return key;
    }

    /**
     * Only a root may select a new random. In a nested call just use the context RNG
     * already supplied by the root. Explicit nonzero seeds never resolve named storage.
     * The no-key fallback is supplied by the admitted caller, not inferred from old Forge.
     */
    public static <T> T runRoot(long explicitSeed, ResourceLocation admittedNamedKey,
            Supplier<ScopedNamedLootStreams1192> worldState, Supplier<RandomSource> unkeyed,
            Function<? super RandomSource,T> body) {
        Objects.requireNonNull(body);
        if (explicitSeed != 0) return body.apply(RandomSource.create(explicitSeed));
        if (admittedNamedKey != null) return worldState.get().use(admittedNamedKey,body);
        return body.apply(unkeyed.get());
    }
}

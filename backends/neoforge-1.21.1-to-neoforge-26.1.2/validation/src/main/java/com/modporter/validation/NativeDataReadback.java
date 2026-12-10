package com.modporter.validation;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipFile;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.common.conditions.ConditionContext;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;

final class NativeDataReadback {
    private NativeDataReadback() {}

    static Map<String, Object> verify(MinecraftServer server, ValidationConfig config) throws Exception {
        var registries = server.reloadableRegistries().lookup();
        var loot = registries.lookupOrThrow(Registries.LOOT_TABLE);
        var context = new ConditionContext(List.of(), server.registryAccess(), registries,
            server.getWorldData().enabledFeatures());
        var ops = new ConditionalOps<>(registries.createSerializationContext(JsonOps.INSTANCE), context);
        Map<String, Map<String, Object>> files = new TreeMap<>();
        var failures = new ArrayList<String>();
        var sha256 = MessageDigest.getInstance("SHA-256");
        try (var jar = new ZipFile(config.expectedJarPath().toFile())) {
            for (var entry : jar.stream().toList()) {
                String name = entry.getName();
                String[] path = name.split("/", 4);
                if (entry.isDirectory() || path.length != 4 || !path[0].equals("data")
                    || !path[3].endsWith(".json")) {
                    continue;
                }
                String kind = path[2];
                String file = path[3];
                if (kind.equals("worldgen")) {
                    int separator = file.indexOf('/');
                    if (separator < 1) {
                        continue;
                    }
                    kind = file.substring(0, separator);
                    file = file.substring(separator + 1);
                }
                if (!List.of("recipe", "loot_table", "biome", "configured_feature", "placed_feature").contains(kind)) {
                    continue;
                }
                byte[] archived;
                try (var input = jar.getInputStream(entry)) {
                    archived = input.readAllBytes();
                }
                var resourceId = Identifier.fromNamespaceAndPath(path[1], path[2] + "/" + path[3]);
                var resource = server.getResourceManager().getResource(resourceId)
                    .orElseThrow(() -> new IOException("Packaged data resource is absent from the server packs: " + name));
                try (var input = resource.open()) {
                    if (!Arrays.equals(input.readAllBytes(), archived)) {
                        throw new IOException("Server selected different data resource bytes: " + name);
                    }
                }
                var id = Identifier.fromNamespaceAndPath(path[1], file.substring(0, file.length() - 5));
                var body = JsonParser.parseString(new String(archived, StandardCharsets.UTF_8));
                boolean enabled = ICondition.conditionsMatched(ops, body);
                boolean loaded = switch (kind) {
                    case "recipe" -> server.getRecipeManager().byKey(ResourceKey.create(Registries.RECIPE, id)).isPresent();
                    case "loot_table" -> loot.get(ResourceKey.create(Registries.LOOT_TABLE, id)).isPresent();
                    case "biome" -> registries.lookupOrThrow(Registries.BIOME).get(ResourceKey.create(Registries.BIOME, id)).isPresent();
                    case "configured_feature" -> registries.lookupOrThrow(Registries.CONFIGURED_FEATURE)
                        .get(ResourceKey.create(Registries.CONFIGURED_FEATURE, id)).isPresent();
                    case "placed_feature" -> registries.lookupOrThrow(Registries.PLACED_FEATURE)
                        .get(ResourceKey.create(Registries.PLACED_FEATURE, id)).isPresent();
                    default -> throw new IllegalStateException("Unrecognized data registry: " + kind);
                };
                if (enabled != loaded) {
                    failures.add(name
                        + " (enabled=" + enabled + ", loaded=" + loaded + ")");
                }
                var hash = HexFormat.of().formatHex(sha256.digest(archived));
                if (files.putIfAbsent(name, Map.of("sha256", hash, "conditionMatched", enabled, "loaded", loaded)) != null) {
                    throw new IOException("Duplicate packaged data resource: " + name);
                }
            }
        }
        var evidence = config.receiptPath().resolveSibling("native-data-readback.json");
        ReceiptSupport.writeImmutableJson(evidence, Map.of(
            "schema", "modporter.native-data-readback.v1", "candidateJarSha256", config.expectedJarSha256(),
            "files", files, "failures", failures));
        if (!failures.isEmpty()) {
            throw new IllegalStateException("Native data load differs from its NeoForge conditions (" + failures.size()
                + " resources): " + failures.stream().limit(20).toList());
        }
        return ReceiptSupport.artifact(evidence);
    }
}

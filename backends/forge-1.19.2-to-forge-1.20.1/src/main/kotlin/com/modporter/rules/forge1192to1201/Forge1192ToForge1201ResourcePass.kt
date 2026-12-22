package com.modporter.rules.forge1192to1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList

/**
 * Migrates Forge 1.19.2 resource/data JSON assets (`pack.mcmeta`, 1.19.2 smithing recipes)
 * cleanly to Forge 1.20.1 formats.
 */
internal class Forge1192ToForge1201ResourcePass(
    @Suppress("unused") private val sdkContext: Forge1192SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 -> 1.20.1 resource & datapack JSON migration"
    override val order = 20
    override val registeredRuleIds = setOf(
        RULE_PACK_MCMETA,
        RULE_SMITHING_RECIPES,
        RULE_SPAWNER_DATA_COUNTS,
        RULE_LOOT_ANY_OF,
        RULE_SEPARATE_TRANSFORMS,
        RULE_WEATHER_DURATION,
    )

    companion object {
        const val TARGET_RESOURCE_PACK_FORMAT = 15
        const val TARGET_DATA_PACK_FORMAT = 15
        const val RULE_PACK_MCMETA = "forge1192-1201.pack-mcmeta"
        const val RULE_SMITHING_RECIPES = "forge1192-1201.smithing-recipes"
        const val RULE_SPAWNER_DATA_COUNTS = "forge1192-1201.spawner-data-counts"
        const val RULE_LOOT_ANY_OF = "forge1192-1201.loot-any-of"
        const val RULE_SEPARATE_TRANSFORMS = "forge1192-1201.separate-transforms"
        const val RULE_WEATHER_DURATION = "forge1192-1201.weather-duration"
        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val accepted = mutableListOf<String>()
        val roots = Forge1192JavaLayout.resourceRoots(project)
        for (root in roots) {
            migratePackMcmeta(root, apply, changes, accepted)
            migrateSmithingRecipes(root, apply, changes)
            migrateSpawnerDataCounts(root, apply, changes)
            migratePackContents(root, apply, changes)
            // Embedded data packs have their own root and version.
            Files.walk(root).use { files ->
                files.filter { it.fileName.toString() == "pack.mcmeta" && it.parent != root &&
                    Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                    Files.isDirectory(it.parent.resolve("data"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                }.forEach {
                    migratePackMcmeta(it.parent, apply, changes, accepted)
                    migratePackContents(it.parent, apply, changes)
                }
            }
        }
        return PassResult(
            passName = name,
            changes = changes,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun rewriteConditions(value: JsonElement): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map(::rewriteConditions))
        is JsonObject -> JsonObject(value.mapValues { (key, child) ->
            if (key == "condition" && child == JsonPrimitive("minecraft:alternative") &&
                value["terms"] is JsonArray
            ) JsonPrimitive("minecraft:any_of") else rewriteConditions(child)
        })
        else -> value
    }

    private fun migratePackContents(pack: Path, apply: Boolean, changes: MutableList<Change>) {
        val loot = Regex("""data/[^/]+/(loot_tables|loot_modifiers|predicates)/.+\.json""")
        val model = Regex("""assets/[^/]+/models/.+\.json""")
        val function = Regex("""data/[^/]+/functions/.+\.mcfunction""")
        val weather = Regex("""(?m)^([ \t]*(?:minecraft:)?weather[ \t]+(?:clear|rain|thunder))[ \t]+([0-9]{1,7})[ \t]*(?=\r?$)""")
        Files.walk(pack).use { files ->
            files.filter { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }.forEach { file ->
                val path = pack.relativize(file).toString().replace('\\', '/')
                val rule = when {
                    loot.matches(path) -> RULE_LOOT_ANY_OF
                    model.matches(path) -> RULE_SEPARATE_TRANSFORMS
                    function.matches(path) -> RULE_WEATHER_DURATION
                    else -> return@forEach
                }
                val before = Files.readString(file, UTF_8)
                val after = if (rule == RULE_WEATHER_DURATION) {
                    // The old argument was in seconds. Zero let the weather cycle choose
                    // its next interval. The target accepts only positive explicit times.
                    weather.replace(before) { match ->
                        val (command, raw) = match.destructured
                        when (val seconds = raw.toInt()) {
                            0 -> command
                            in 1..1_000_000 -> "$command ${seconds}s"
                            else -> match.value
                        }
                    }
                } else {
                    if ("minecraft:alternative" !in before && "forge:separate-perspective" !in before) return@forEach
                    val parsed = runCatching { prettyJson.parseToJsonElement(before) }.getOrNull() ?: return@forEach
                    val updated = when {
                        rule == RULE_LOOT_ANY_OF -> rewriteConditions(parsed)
                        parsed is JsonObject && parsed["loader"] == JsonPrimitive("forge:separate-perspective") &&
                            parsed["base"] is JsonObject && parsed["perspectives"] is JsonObject ->
                            JsonObject(parsed + ("loader" to JsonPrimitive("forge:separate_transforms")))
                        else -> return@forEach
                    }
                    if (parsed == updated) return@forEach
                    prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
                }
                if (after == before) return@forEach
                if (apply) Files.writeString(file, after, UTF_8)
                changes += Change(file = file, line = 1, description = when (rule) {
                    RULE_LOOT_ANY_OF -> "Rename the alternative loot condition to any_of"
                    RULE_SEPARATE_TRANSFORMS -> "Use the Forge 1.20.1 perspective model loader"
                    else -> "Keep weather durations in seconds and use the target weather cycle for zero"
                }, before = before.trim(), after = after.trim(), confidence = Confidence.HIGH, ruleId = rule)
            }
        }
    }

    private fun migratePackMcmeta(
        root: Path,
        apply: Boolean,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val mcmeta = root.resolve("pack.mcmeta")
        if (!Files.isRegularFile(mcmeta)) return
        val before = Files.readString(mcmeta, UTF_8)
        val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: return
        val packObj = parsed["pack"] as? JsonObject ?: return

        val curPackFmt = (packObj["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val curResFmt = (packObj["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val curDataFmt = (packObj["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val curServerDataFmt = (packObj["forge:server_data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()

        var changed = false
        val newPackEntries = LinkedHashMap<String, JsonElement>(packObj)
        if (curPackFmt == null || curPackFmt < TARGET_RESOURCE_PACK_FORMAT) {
            newPackEntries["pack_format"] = JsonPrimitive(TARGET_RESOURCE_PACK_FORMAT)
            changed = true
        }
        if (curResFmt != null && curResFmt < TARGET_RESOURCE_PACK_FORMAT) {
            newPackEntries["forge:resource_pack_format"] = JsonPrimitive(TARGET_RESOURCE_PACK_FORMAT)
            changed = true
        }
        if (curDataFmt != null && curDataFmt < TARGET_DATA_PACK_FORMAT) {
            newPackEntries["forge:data_pack_format"] = JsonPrimitive(TARGET_DATA_PACK_FORMAT)
            changed = true
        }
        if (curServerDataFmt != null && curServerDataFmt < TARGET_DATA_PACK_FORMAT) {
            newPackEntries["forge:server_data_pack_format"] = JsonPrimitive(TARGET_DATA_PACK_FORMAT)
            changed = true
        }
        if (curDataFmt == null && curServerDataFmt == null) {
            newPackEntries["forge:server_data_pack_format"] = JsonPrimitive(TARGET_DATA_PACK_FORMAT)
            changed = true
        }

        if (!changed) {
            accepted += RULE_PACK_MCMETA
            return
        }

        val updatedRoot = buildJsonObject {
            for ((k, v) in parsed) {
                if (k == "pack") put("pack", JsonObject(newPackEntries)) else put(k, v)
            }
        }
        val after = prettyJson.encodeToString(JsonObject.serializer(), updatedRoot) + "\n"
        if (apply) {
            Files.writeString(mcmeta, after, UTF_8)
        }
        changes += Change(
            file = mcmeta,
            line = 1,
            description = "Update pack.mcmeta pack_format and server data pack format to $TARGET_RESOURCE_PACK_FORMAT for Forge 1.20.1",
            before = before.trim(),
            after = after.trim(),
            confidence = Confidence.HIGH,
            ruleId = RULE_PACK_MCMETA,
        )
    }

    private fun migrateSmithingRecipes(
        root: Path,
        apply: Boolean,
        changes: MutableList<Change>,
    ) {
        val dataDir = root.resolve("data")
        if (!Files.isDirectory(dataDir)) return
        val recipeFiles = Files.walk(dataDir).use { stream ->
            stream.filter { path ->
                Files.isRegularFile(path) &&
                    path.fileName.toString().endsWith(".json") &&
                    "/recipes/" in root.relativize(path).toString().replace('\\', '/')
            }.toList()
        }
        for (file in recipeFiles) {
            val before = Files.readString(file, UTF_8)
            val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: continue
            val typeStr = (parsed["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            if (typeStr != "minecraft:smithing" && typeStr != "smithing") continue

            val entries = LinkedHashMap<String, JsonElement>(parsed)
            entries["type"] = JsonPrimitive("minecraft:smithing_transform")
            if (!entries.containsKey("template")) {
                entries["template"] = buildJsonArray { }
            }
            val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(entries)) + "\n"
            if (after == before) continue
            if (apply) {
                Files.writeString(file, after, UTF_8)
            }
            changes += Change(
                file = file,
                line = 1,
                description = "Migrate 1.19.2 minecraft:smithing recipe to 1.20.1 minecraft:smithing_transform",
                before = before.trim(),
                after = after.trim(),
                confidence = Confidence.HIGH,
                ruleId = RULE_SMITHING_RECIPES,
            )
        }
    }

    /**
     * In Minecraft 1.20.1, `MobSpawnSettings$SpawnerData.CODEC` switched `minCount`/`maxCount`
     * from unconstrained `Codec.INT` to `ExtraCodecs.POSITIVE_INT` and enforces `minCount <= maxCount`.
     */
    private fun migrateSpawnerDataCounts(
        root: Path,
        apply: Boolean,
        changes: MutableList<Change>,
    ) {
        val targetIndex = sdkContext.targetIndex
        if (targetIndex != null && targetIndex.findField("net.minecraft.util.ExtraCodecs", "POSITIVE_INT") == null) {
            return
        }
        val dataDir = root.resolve("data")
        if (!Files.isDirectory(dataDir)) return
        val jsonFiles = Files.walk(dataDir).use { stream ->
            stream.filter { path ->
                if (!Files.isRegularFile(path) || !path.fileName.toString().endsWith(".json")) return@filter false
                val rel = root.relativize(path).toString().replace('\\', '/')
                "/forge/structure_modifier/" in rel ||
                    "/forge/biome_modifier/" in rel ||
                    "/worldgen/structure/" in rel ||
                    "/worldgen/biome/" in rel
            }.toList()
        }

        fun clampElement(el: JsonElement, modified: BooleanArray): JsonElement = when (el) {
            is JsonObject -> {
                val typeEl = (el["type"] as? JsonPrimitive)?.takeIf { it.isString }
                val weightEl = (el["weight"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
                val minEl = (el["minCount"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
                val maxEl = (el["maxCount"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
                val map = LinkedHashMap<String, JsonElement>()
                for ((k, v) in el) {
                    map[k] = clampElement(v, modified)
                }
                if (typeEl != null && weightEl != null && minEl != null && maxEl != null) {
                    val newMin = minEl.coerceAtLeast(1)
                    val newMax = maxEl.coerceAtLeast(newMin)
                    if (newMin != minEl) {
                        map["minCount"] = JsonPrimitive(newMin)
                        modified[0] = true
                    }
                    if (newMax != maxEl) {
                        map["maxCount"] = JsonPrimitive(newMax)
                        modified[0] = true
                    }
                }
                JsonObject(map)
            }
            is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(
                el.map { clampElement(it, modified) }
            )
            else -> el
        }

        for (file in jsonFiles) {
            val before = Files.readString(file, UTF_8)
            if ("minCount" !in before && "maxCount" !in before) continue
            val parsed = runCatching { prettyJson.parseToJsonElement(before) }.getOrNull() ?: continue
            val modified = booleanArrayOf(false)
            val updated = clampElement(parsed, modified)
            if (!modified[0]) continue
            val after = prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
            if (apply) {
                Files.writeString(file, after, UTF_8)
            }
            changes += Change(
                file = file,
                line = 1,
                description = "Clamp non-positive MobSpawnSettings.SpawnerData minCount/maxCount to satisfy 1.20.1 ExtraCodecs.POSITIVE_INT",
                before = before.trim(),
                after = after.trim(),
                confidence = Confidence.HIGH,
                ruleId = RULE_SPAWNER_DATA_COUNTS,
            )
        }
    }
}

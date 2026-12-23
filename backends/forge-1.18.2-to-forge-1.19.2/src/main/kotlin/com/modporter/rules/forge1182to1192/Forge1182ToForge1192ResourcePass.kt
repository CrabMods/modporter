package com.modporter.rules.forge1182to1192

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
import kotlinx.serialization.json.buildJsonObject
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList

/**
 * Migrates Forge 1.18.2 resource/data JSON assets (`pack.mcmeta`, global loot modifiers,
 * and 1.19.2 worldgen/tag layouts) cleanly to Forge 1.19.2 formats.
 */
internal class Forge1182ToForge1192ResourcePass(
    private val sdkContext: Forge1182SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.19.2 resource & datapack JSON migration"
    override val order = 20
    override val registeredRuleIds = setOf(
        RULE_PACK_MCMETA,
        RULE_LOOT_MODIFIERS,
        RULE_WORLDGEN_LAYOUT,
    )

    companion object {
        const val TARGET_RESOURCE_PACK_FORMAT = 9
        const val TARGET_DATA_PACK_FORMAT = 10
        const val RULE_PACK_MCMETA = "forge1182-1192.pack-mcmeta"
        const val RULE_LOOT_MODIFIERS = "forge1182-1192.loot-modifiers"
        const val RULE_WORLDGEN_LAYOUT = "forge1182-1192.worldgen-layout"
        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val accepted = mutableListOf<String>()
        val roots = Forge1182JavaLayout.resourceRoots(project)
        for (root in roots) {
            migratePackMcmeta(root, apply, changes, accepted)
            migrateGlobalLootModifiers(root, apply, changes)
            migrateWorldgenLayout(root, apply, changes)
        }
        return PassResult(
            passName = name,
            changes = changes,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun migratePackMcmeta(
        root: Path,
        apply: Boolean,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val mcmeta = root.resolve("pack.mcmeta")
        if (!Files.isRegularFile(mcmeta)) return
        val before = Forge1182JavaLayout.readUtf8(mcmeta)
        val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: return
        val packObj = parsed["pack"] as? JsonObject ?: return

        val curPackFmt = (packObj["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val curResFmt = (packObj["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val curDataFmt = (packObj["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()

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
        } else if (curDataFmt == null && !newPackEntries.containsKey("forge:data_pack_format")) {
            newPackEntries["forge:data_pack_format"] = JsonPrimitive(TARGET_DATA_PACK_FORMAT)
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
            description = "Update pack.mcmeta pack_format to $TARGET_RESOURCE_PACK_FORMAT and forge:data_pack_format to $TARGET_DATA_PACK_FORMAT for Forge 1.19.2",
            before = before.trim(),
            after = after.trim(),
            confidence = Confidence.HIGH,
            ruleId = RULE_PACK_MCMETA,
        )
    }

    private fun migrateGlobalLootModifiers(
        root: Path,
        apply: Boolean,
        changes: MutableList<Change>,
    ) {
        val glmIndex = root.resolve("data/forge/loot_modifiers/global_loot_modifiers.json")
        if (!Files.isRegularFile(glmIndex)) return
        val before = Forge1182JavaLayout.readUtf8(glmIndex)
        val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: return
        val hasReplace = parsed["replace"] is JsonPrimitive
        val entries = parsed["entries"] as? JsonArray ?: return
        if (hasReplace) return

        val updated = buildJsonObject {
            put("replace", JsonPrimitive(false))
            for ((k, v) in parsed) {
                if (k != "replace") put(k, v)
            }
        }
        val after = prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n"
        if (apply && entries.isNotEmpty()) {
            Files.writeString(glmIndex, after, UTF_8)
        }
        if (entries.isNotEmpty()) {
            changes += Change(
                file = glmIndex,
                line = 1,
                description = "Ensure explicit 'replace': false in global_loot_modifiers.json",
                before = before.trim(),
                after = after.trim(),
                confidence = Confidence.HIGH,
                ruleId = RULE_LOOT_MODIFIERS,
            )
        }
    }

    private fun migrateWorldgenLayout(
        root: Path,
        apply: Boolean,
        changes: MutableList<Change>,
    ) {
        val dataDir = root.resolve("data")
        if (!Files.isDirectory(dataDir)) return
        val jsonFiles = Files.walk(dataDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.toList()
        }
        for (file in jsonFiles) {
            val rel = root.relativize(file).toString().replace('\\', '/')
            if ("/tags/worldgen/configured_structure_feature/" in rel) {
                val targetRel = rel.replace("/tags/worldgen/configured_structure_feature/", "/tags/worldgen/structure/")
                val targetFile = root.resolve(targetRel)
                if (Files.exists(targetFile)) continue
                val content = Forge1182JavaLayout.readUtf8(file)
                if (apply) {
                    Files.createDirectories(targetFile.parent)
                    Files.writeString(targetFile, content, UTF_8)
                    Files.deleteIfExists(file)
                }
                changes += Change(
                    file = targetFile,
                    line = 1,
                    description = "Relocate configured_structure_feature biome/structure tag to 1.19.2 tags/worldgen/structure",
                    before = rel,
                    after = targetRel,
                    confidence = Confidence.HIGH,
                    ruleId = RULE_WORLDGEN_LAYOUT,
                )
            } else if ("/worldgen/configured_structure_feature/" in rel) {
                val targetRel = rel.replace("/worldgen/configured_structure_feature/", "/worldgen/structure/")
                val targetFile = root.resolve(targetRel)
                if (Files.exists(targetFile)) continue
                val content = Forge1182JavaLayout.readUtf8(file)
                val parsed = runCatching { prettyJson.parseToJsonElement(content) as? JsonObject }.getOrNull() ?: continue
                val entries = LinkedHashMap<String, JsonElement>()
                for ((k, v) in parsed) {
                    when (k) {
                        "config" -> if (v is JsonObject) {
                            for ((ck, cv) in v) {
                                entries[ck] = cv
                            }
                        }
                        "adapt_noise" -> {
                            val adapt = (v as? JsonPrimitive)?.content == "true"
                            entries["terrain_adaptation"] = JsonPrimitive(if (adapt) "beard_thin" else "none")
                        }
                        else -> entries[k] = v
                    }
                }
                if (!entries.containsKey("step")) {
                    entries["step"] = JsonPrimitive("surface_structures")
                }
                if (!entries.containsKey("terrain_adaptation")) {
                    entries["terrain_adaptation"] = JsonPrimitive("none")
                }
                entries.putIfAbsent("spawn_overrides", buildJsonObject {})
                if (entries.containsKey("start_pool")) {
                    entries.putIfAbsent("start_height", buildJsonObject { put("absolute", JsonPrimitive(0)) })
                    entries.putIfAbsent("project_start_to_heightmap", JsonPrimitive("WORLD_SURFACE_WG"))
                    entries.putIfAbsent("max_distance_from_center", JsonPrimitive(80))
                    entries.putIfAbsent("use_expansion_hack", JsonPrimitive(false))
                }
                val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(entries)) + "\n"
                if (apply) {
                    Files.createDirectories(targetFile.parent)
                    Files.writeString(targetFile, after, UTF_8)
                    Files.deleteIfExists(file)
                }
                changes += Change(
                    file = targetFile,
                    line = 1,
                    description = "Flatten and relocate 1.18.2 configured_structure_feature JSON to 1.19.2 worldgen/structure layout",
                    before = rel,
                    after = targetRel,
                    confidence = Confidence.HIGH,
                    ruleId = RULE_WORLDGEN_LAYOUT,
                )
            }
        }
    }
}

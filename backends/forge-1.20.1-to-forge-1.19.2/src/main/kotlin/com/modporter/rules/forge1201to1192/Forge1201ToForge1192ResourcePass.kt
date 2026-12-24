package com.modporter.rules.forge1201to1192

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
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.streams.toList

/**
 * Migrates Forge 1.20.1 resource/data JSON assets (`pack.mcmeta`, `minecraft:any_of` loot
 * conditions, empty-template `minecraft:smithing_transform` recipes, and `weather ... <N>s`
 * commands) cleanly to Forge 1.19.2 formats. Rejects malformed or lossy shapes explicitly.
 */
internal class Forge1201ToForge1192ResourcePass(
    @Suppress("unused") private val sdkContext: Forge1201BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.20.1 -> 1.19.2 resource & datapack JSON migration"
    override val order = 20
    override val registeredRuleIds = setOf(
        RULE_PACK_MCMETA,
        RULE_LOOT_ALTERNATIVE,
        RULE_SMITHING_RECIPES,
        RULE_WEATHER_DURATION,
        RULE_TARGET_REGISTRY_AVAILABILITY,
    )

    companion object {
        const val TARGET_RESOURCE_PACK_FORMAT = 9
        const val TARGET_DATA_PACK_FORMAT = 10
        const val RULE_PACK_MCMETA = "forge1201-1192.pack-mcmeta"
        const val RULE_LOOT_ALTERNATIVE = "forge1201-1192.loot-alternative"
        const val RULE_SMITHING_RECIPES = "forge1201-1192.smithing-recipes"
        const val RULE_WEATHER_DURATION = "forge1201-1192.weather-duration"
        const val RULE_TARGET_REGISTRY_AVAILABILITY = "forge1201-1192.target-registry-availability"
        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }
        private const val ITEMS_CLASS = "net.minecraft.world.item.Items"
        private const val ITEM_DESC = "Lnet/minecraft/world/item/Item;"
        private const val BLOCKS_CLASS = "net.minecraft.world.level.block.Blocks"
        private const val BLOCK_DESC = "Lnet/minecraft/world/level/block/Block;"
        private const val BIOMES_CLASS = "net.minecraft.world.level.biome.Biomes"
        private const val RESOURCE_KEY_DESC = "Lnet/minecraft/resources/ResourceKey;"
        private const val ENTITY_TYPE_CLASS = "net.minecraft.world.entity.EntityType"
        private const val ENTITY_TYPE_DESC = "Lnet/minecraft/world/entity/EntityType;"
        private val ENTITY_PREDICATE_KEYS = setOf("entity", "entity_present", "killer", "direct_killer", "vehicle", "targeted_entity")
    }

    private class MissingVanillaRegistries(
        val items: Set<String>,
        val blocks: Set<String>,
        val biomes: Set<String>,
        val entities: Set<String>,
    ) {
        val isEmpty: Boolean get() = items.isEmpty() && blocks.isEmpty() && biomes.isEmpty() && entities.isEmpty()
    }

    private fun computeMissingRegistries(): MissingVanillaRegistries? {
        val src = sdkContext.sourceIndex ?: return null
        val dst = sdkContext.targetIndex ?: return null
        fun diff(owner: String, desc: String): Set<String> {
            val s = src.vanillaFieldIds(owner, desc)
            val d = dst.vanillaFieldIds(owner, desc)
            return if (s.isNotEmpty() && d.isNotEmpty()) s - d else emptySet()
        }
        return MissingVanillaRegistries(
            items = diff(ITEMS_CLASS, ITEM_DESC),
            blocks = diff(BLOCKS_CLASS, BLOCK_DESC),
            biomes = diff(BIOMES_CLASS, RESOURCE_KEY_DESC),
            entities = diff(ENTITY_TYPE_CLASS, ENTITY_TYPE_DESC),
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val accepted = mutableListOf<String>()
        val roots = Forge1201BackportJavaLayout.resourceRoots(project)
        val genData = project.resolve("src/generated/resources")
        val allRoots = (roots + listOfNotNull(genData.takeIf { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) })).distinct()
        val missingRegistries = computeMissingRegistries()
        val checkedPacks = LinkedHashSet<Path>()

        for (root in allRoots) {
            if (checkedPacks.add(root.toAbsolutePath().normalize())) {
                migratePackMcmeta(root, apply, changes, accepted, errors)
                migrateSmithingRecipes(root, apply, changes, errors)
                migratePackContents(root, apply, changes, errors)
                if (missingRegistries != null && !missingRegistries.isEmpty) {
                    checkTargetRegistryAvailability(root, missingRegistries, accepted, errors)
                }
            }
            // Embedded data packs have their own root and pack.mcmeta
            Files.walk(root).use { files ->
                files.filter {
                    it.fileName.toString() == "pack.mcmeta" && it.parent != root &&
                        Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) &&
                        Files.isDirectory(it.parent.resolve("data"), LinkOption.NOFOLLOW_LINKS)
                }.sorted().forEach {
                    val packDir = it.parent
                    if (checkedPacks.add(packDir.toAbsolutePath().normalize())) {
                        migratePackMcmeta(packDir, apply, changes, accepted, errors)
                        migrateSmithingRecipes(packDir, apply, changes, errors)
                        migratePackContents(packDir, apply, changes, errors)
                        if (missingRegistries != null && !missingRegistries.isEmpty) {
                            checkTargetRegistryAvailability(packDir, missingRegistries, accepted, errors)
                        }
                    }
                }
            }
        }
        return PassResult(
            passName = name,
            changes = changes,
            errors = errors,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun rewriteConditions(value: JsonElement, fileLabel: String, errors: MutableList<String>): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map { rewriteConditions(it, fileLabel, errors) })
        is JsonObject -> {
            val cond = (value["condition"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (cond == "minecraft:any_of" || cond == "any_of") {
                val terms = value["terms"] as? JsonArray
                val validTerms = terms != null && terms.all { el ->
                    el is JsonObject && (el["condition"] as? JsonPrimitive)?.takeIf { it.isString }?.content != null
                }
                if (value.keys != setOf("condition", "terms") || !validTerms) {
                    errors += "$fileLabel: malformed $cond loot condition (expected exact {condition, terms[]} of typed conditions)"
                    value
                } else {
                    val targetCond = if (cond.startsWith("minecraft:")) "minecraft:alternative" else "alternative"
                    JsonObject(value.mapValues { (key, child) ->
                        if (key == "condition") JsonPrimitive(targetCond)
                        else rewriteConditions(child, fileLabel, errors)
                    })
                }
            } else {
                JsonObject(value.mapValues { (_, child) -> rewriteConditions(child, fileLabel, errors) })
            }
        }
        else -> value
    }

    private fun migratePackContents(
        pack: Path,
        apply: Boolean,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val loot = Regex("""data/[^/]+/(loot_tables|loot_modifiers|predicates)/.+\.json""")
        val function = Regex("""data/[^/]+/functions/.+\.mcfunction""")
        val weather = Regex("""(?m)^([ \t]*(?:minecraft:)?weather[ \t]+(?:clear|rain|thunder))[ \t]+([0-9]{1,7})s[ \t]*(?=\r?$)""")
        Files.walk(pack).use { files ->
            files.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.sorted().forEach { file ->
                val path = pack.relativize(file).toString().replace('\\', '/')
                val rule = when {
                    loot.matches(path) -> RULE_LOOT_ALTERNATIVE
                    function.matches(path) -> RULE_WEATHER_DURATION
                    else -> return@forEach
                }
                val before = Files.readString(file, UTF_8)
                val after = if (rule == RULE_WEATHER_DURATION) {
                    weather.replace(before) { match ->
                        val (command, raw) = match.destructured
                        val seconds = raw.toInt()
                        if (seconds in 1..1_000_000) "$command $seconds" else match.value
                    }
                } else {
                    if ("any_of" !in before && "\\u" !in before) return@forEach
                    val parsed = runCatching { prettyJson.parseToJsonElement(before) }.getOrNull()
                        ?: run {
                            errors += "$path: invalid JSON in loot resource"
                            return@forEach
                        }
                    val updated = rewriteConditions(parsed, path, errors)
                    if (parsed == updated) return@forEach
                    prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
                }
                if (after == before) return@forEach
                if (apply) Files.writeString(file, after, UTF_8)
                changes += Change(
                    file = file,
                    line = 1,
                    description = if (rule == RULE_LOOT_ALTERNATIVE) {
                        "Rename the any_of loot condition to alternative preserving term order"
                    } else {
                        "Drop 1.20.1 seconds suffix on weather command for Forge 1.19.2"
                    },
                    before = before.trim(),
                    after = after.trim(),
                    confidence = Confidence.HIGH,
                    ruleId = rule,
                )
            }
        }
    }

    private fun migratePackMcmeta(
        root: Path,
        apply: Boolean,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
        errors: MutableList<String>,
    ) {
        val mcmeta = root.resolve("pack.mcmeta")
        if (!Files.isRegularFile(mcmeta)) return
        val before = Files.readString(mcmeta, UTF_8)
        val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: run {
            if ("\${" in before) {
                // Gradle processResources template with unquoted ${...} placeholders; rewrite pack_format keys only when literal ints appear
                val replaced = before
                    .replace(Regex("""("pack_format"\s*:\s*)\d+"""), "${'$'}1$TARGET_RESOURCE_PACK_FORMAT")
                    .replace(Regex("""("forge:resource_pack_format"\s*:\s*)\d+"""), "${'$'}1$TARGET_RESOURCE_PACK_FORMAT")
                    .replace(Regex("""("forge:data_pack_format"\s*:\s*)\d+"""), "${'$'}1$TARGET_DATA_PACK_FORMAT")
                    .replace(Regex("""(?m)^[ \t]*"forge:server_data_pack_format"\s*:\s*[^,\r\n]+,?[ \t]*\r?\n?"""), "")
                if (replaced != before) {
                    if (apply) Files.writeString(mcmeta, replaced, UTF_8)
                    changes += Change(
                        file = mcmeta,
                        line = 1,
                        description = "Update templated pack.mcmeta format fields for Forge 1.19.2",
                        before = before.trim(),
                        after = replaced.trim(),
                        confidence = Confidence.HIGH,
                        ruleId = RULE_PACK_MCMETA,
                    )
                } else {
                    accepted += RULE_PACK_MCMETA
                }
                return
            }
            errors += "${mcmeta.fileName}: invalid pack.mcmeta JSON"
            return
        }
        val packObj = parsed["pack"] as? JsonObject ?: return

        val curPackFmt = (packObj["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val curResFmt = (packObj["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val curDataFmt = (packObj["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val curServerDataFmt = (packObj["forge:server_data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()

        var changed = false
        val newPackEntries = LinkedHashMap<String, JsonElement>(packObj)
        if (curPackFmt == null || curPackFmt != TARGET_RESOURCE_PACK_FORMAT) {
            newPackEntries["pack_format"] = JsonPrimitive(TARGET_RESOURCE_PACK_FORMAT)
            changed = true
        }
        if (curResFmt != null && curResFmt != TARGET_RESOURCE_PACK_FORMAT) {
            newPackEntries["forge:resource_pack_format"] = JsonPrimitive(TARGET_RESOURCE_PACK_FORMAT)
            changed = true
        }
        if (curDataFmt == null || curDataFmt != TARGET_DATA_PACK_FORMAT) {
            newPackEntries["forge:data_pack_format"] = JsonPrimitive(TARGET_DATA_PACK_FORMAT)
            changed = true
        }
        if (curServerDataFmt != null) {
            newPackEntries.remove("forge:server_data_pack_format")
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
            description = "Update pack.mcmeta pack_format=$TARGET_RESOURCE_PACK_FORMAT and forge:data_pack_format=$TARGET_DATA_PACK_FORMAT for Forge 1.19.2",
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
        errors: MutableList<String>,
    ) {
        val dataDir = root.resolve("data")
        if (!Files.isDirectory(dataDir)) return
        val recipeFiles = Files.walk(dataDir).use { stream ->
            stream.filter { path ->
                Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
                    path.fileName.toString().endsWith(".json") &&
                    "/recipes/" in root.relativize(path).toString().replace('\\', '/')
            }.sorted().toList()
        }
        for (file in recipeFiles) {
            val before = Files.readString(file, UTF_8)
            if ("smithing_transform" !in before && "smithing_trim" !in before) continue
            val parsed = runCatching { prettyJson.parseToJsonElement(before) as? JsonObject }.getOrNull() ?: continue
            val typeStr = (parsed["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            if (typeStr == "minecraft:smithing_trim" || typeStr == "smithing_trim") {
                errors += "${root.relativize(file)}: $typeStr has no lossless Forge 1.19.2 smithing equivalent"
                continue
            }
            if (typeStr != "minecraft:smithing_transform" && typeStr != "smithing_transform") continue

            val template = parsed["template"]
            val isEmptyTemplate = template == null || (template is JsonArray && template.isEmpty())
            if (!isEmptyTemplate) {
                // In 1.19.2 vanilla smithing recipes have only base + addition (no template slot).
                errors += "${root.relativize(file)}: non-empty template in minecraft:smithing_transform cannot be dropped losslessly for Forge 1.19.2"
                continue
            }

            val entries = LinkedHashMap<String, JsonElement>(parsed)
            entries["type"] = JsonPrimitive("minecraft:smithing")
            entries.remove("template")
            val after = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(entries)) + "\n"
            if (after == before) continue
            if (apply) {
                Files.writeString(file, after, UTF_8)
            }
            changes += Change(
                file = file,
                line = 1,
                description = "Migrate empty-template minecraft:smithing_transform recipe to 1.19.2 minecraft:smithing",
                before = before.trim(),
                after = after.trim(),
                confidence = Confidence.HIGH,
                ruleId = RULE_SMITHING_RECIPES,
            )
        }
    }

    private fun checkTargetRegistryAvailability(
        pack: Path,
        missing: MissingVanillaRegistries,
        accepted: MutableList<String>,
        errors: MutableList<String>,
    ) {
        val dataDir = pack.resolve("data")
        if (!Files.isDirectory(dataDir, LinkOption.NOFOLLOW_LINKS)) return
        val relevant = Regex("""data/[^/]+/(recipes|loot_tables|loot_modifiers|advancements|tags)/.+\.json""")
        val tagItemRe = Regex("""data/[^/]+/tags/items/.+\.json""")
        val tagBlockRe = Regex("""data/[^/]+/tags/blocks/.+\.json""")
        val tagBiomeRe = Regex("""data/[^/]+/tags/worldgen/biome/.+\.json""")
        val tagEntityRe = Regex("""data/[^/]+/tags/entity_types/.+\.json""")
        var foundError = false

        fun reportIfMissing(relPath: String, kind: String, raw: String, missingSet: Set<String>) {
            if (raw.startsWith("#") || missingSet.isEmpty()) return
            val norm = if (':' in raw) raw else "minecraft:$raw"
            val ns = norm.substringBefore(':')
            val path = norm.substringAfter(':')
            if (ns == "minecraft" && path in missingSet) {
                val msg = "$relPath: [$RULE_TARGET_REGISTRY_AVAILABILITY] references unavailable Forge 1.19.2 $kind '$norm' (present in 1.20.1 SDK, absent in 1.19.2 SDK); refusing without dropping or substituting"
                if (msg !in errors) errors += msg
                foundError = true
            }
        }

        fun checkTagValues(relPath: String, rootObj: JsonObject, kind: String, missingSet: Set<String>) {
            val values = rootObj["values"] as? JsonArray ?: return
            for (el in values) {
                when (el) {
                    is JsonPrimitive -> if (el.isString) reportIfMissing(relPath, kind, el.content, missingSet)
                    is JsonObject -> {
                        val required = (el["required"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: true
                        if (!required) continue
                        val id = (el["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                        reportIfMissing(relPath, kind, id, missingSet)
                    }
                    else -> Unit
                }
            }
        }

        fun walkJson(relPath: String, node: JsonElement, parentKey: String?, isRecipe: Boolean) {
            when (node) {
                is JsonArray -> node.forEach { walkJson(relPath, it, parentKey, isRecipe) }
                is JsonObject -> {
                    val objType = (node["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    for ((k, v) in node) {
                        when {
                            k == "item" && v is JsonPrimitive && v.isString ->
                                reportIfMissing(relPath, "item", v.content, missing.items)
                            k == "items" && v is JsonArray ->
                                v.forEach { el -> if (el is JsonPrimitive && el.isString) reportIfMissing(relPath, "item", el.content, missing.items) }
                            k == "result" && isRecipe && v is JsonPrimitive && v.isString ->
                                reportIfMissing(relPath, "item", v.content, missing.items)
                            k == "name" && v is JsonPrimitive && v.isString && (objType == "minecraft:item" || objType == "item") ->
                                reportIfMissing(relPath, "item", v.content, missing.items)
                            k == "name" && v is JsonPrimitive && v.isString && (objType == "minecraft:block" || objType == "block") ->
                                reportIfMissing(relPath, "block", v.content, missing.blocks)
                            k == "block" && v is JsonPrimitive && v.isString ->
                                reportIfMissing(relPath, "block", v.content, missing.blocks)
                            k == "blocks" && v is JsonArray ->
                                v.forEach { el -> if (el is JsonPrimitive && el.isString) reportIfMissing(relPath, "block", el.content, missing.blocks) }
                            k == "biome" && v is JsonPrimitive && v.isString ->
                                reportIfMissing(relPath, "biome", v.content, missing.biomes)
                            k == "biomes" && v is JsonArray ->
                                v.forEach { el -> if (el is JsonPrimitive && el.isString) reportIfMissing(relPath, "biome", el.content, missing.biomes) }
                            (k == "entity" || k == "entity_type") && v is JsonPrimitive && v.isString ->
                                reportIfMissing(relPath, "entity_type", v.content, missing.entities)
                            k == "type" && v is JsonPrimitive && v.isString && parentKey in ENTITY_PREDICATE_KEYS ->
                                reportIfMissing(relPath, "entity_type", v.content, missing.entities)
                            else -> walkJson(relPath, v, k, isRecipe)
                        }
                    }
                }
                else -> Unit
            }
        }

        Files.walk(dataDir).use { files ->
            files.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.sorted().forEach { file ->
                val rel = pack.relativize(file).toString().replace('\\', '/')
                if (!relevant.matches(rel)) return@forEach
                val text = Files.readString(file, UTF_8)
                val parsed = runCatching { prettyJson.parseToJsonElement(text) }.getOrNull() ?: return@forEach
                if (parsed !is JsonObject) return@forEach
                when {
                    tagItemRe.matches(rel) -> checkTagValues(rel, parsed, "item", missing.items)
                    tagBlockRe.matches(rel) -> checkTagValues(rel, parsed, "block", missing.blocks)
                    tagBiomeRe.matches(rel) -> checkTagValues(rel, parsed, "biome", missing.biomes)
                    tagEntityRe.matches(rel) -> checkTagValues(rel, parsed, "entity_type", missing.entities)
                    "/tags/" !in rel -> walkJson(rel, parsed, null, isRecipe = "/recipes/" in rel)
                }
            }
        }
        if (!foundError) accepted += RULE_TARGET_REGISTRY_AVAILABILITY
    }
}

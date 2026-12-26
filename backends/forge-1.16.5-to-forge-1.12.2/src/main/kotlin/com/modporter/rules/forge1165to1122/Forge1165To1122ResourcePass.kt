package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Backports Forge 1.16.5 resources & datapack assets to Forge 1.12.2:
 * - `pack.mcmeta`: `pack_format` `6` -> `3`
 * - `assets/<modid>/lang/<locale>.json` -> `<locale>.lang` (`block.<ns>.<id>` -> `tile.<ns>.<id>.name`, `item.<ns>.<id>` -> `item.<ns>.<id>.name`)
 * - `data/<modid>/recipes/<name>.json` -> `assets/<modid>/recipes/<name>.json` for verified 1.12.2 crafting recipes only
 * - Explicitly refuses 1.13+ datapack tags, loot tables, loot modifiers, custom dimensions, worldgen,
 *   non-crafting 1.16.5 recipe types (smelting/blasting/smoking/campfire/stonecutting/smithing), and tag ingredients.
 */
internal class Forge1165To1122ResourcePass(
    private val staging: Forge1165To1122StagedWorkspace? = null,
) : Pass {
    override val name = "Backport Forge 1.16.5 pack metadata, lang, and recipes to Forge 1.12.2"
    override val order = 30
    override val migratesBuildRoot = false
    override val registeredRuleIds = setOf(RULE_PACK_MCMETA, RULE_LANG, RULE_RECIPE, RULE_DATAPACK_REFUSAL)

    companion object {
        const val RULE_PACK_MCMETA = "forge1165-1122.pack-mcmeta"
        const val RULE_LANG = "forge1165-1122.lang-json-to-legacy"
        const val RULE_RECIPE = "forge1165-1122.recipe-move"
        const val RULE_DATAPACK_REFUSAL = "forge1165-1122.unsupported-datapack"

        private val prettyJson = Json { prettyPrint = true }
        private val allowedRecipeTypes = setOf(
            "minecraft:crafting_shaped",
            "minecraft:crafting_shapeless",
            "crafting_shaped",
            "crafting_shapeless",
        )
        private val unsupportedDataDirs = setOf(
            "tags",
            "loot_tables",
            "loot_modifiers",
            "dimension",
            "dimension_type",
            "worldgen",
        )
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val resourcesRoot = project.resolve("src/main/resources")
        if (!resourcesRoot.isDirectory(NOFOLLOW_LINKS)) {
            if (apply) staging?.commitIfClean()
            return PassResult(name, emptyList())
        }

        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val pendingWrites = mutableListOf<Pair<Path, String>>()
        val pendingDeletes = mutableListOf<Path>()

        // 1. pack.mcmeta pack_format 6 -> 3
        val packMcmeta = resourcesRoot.resolve("pack.mcmeta")
        if (packMcmeta.isRegularFile(NOFOLLOW_LINKS)) {
            try {
                val before = packMcmeta.readText(UTF_8)
                val rootObj = Json.parseToJsonElement(before).jsonObject
                val packObj = rootObj["pack"]?.jsonObject
                    ?: throw IllegalArgumentException("pack.mcmeta missing 'pack' object")
                val fmt = packObj["pack_format"]?.jsonPrimitive?.intOrNull
                    ?: throw IllegalArgumentException("pack.mcmeta missing integer 'pack_format'")
                require(fmt in 4..6) { "Expected Forge 1.16.x pack_format in 4..6 in pack.mcmeta (got $fmt)" }
                val updatedPack = buildJsonObject {
                    for ((k, v) in packObj) {
                        if (k == "pack_format") put("pack_format", 3) else put(k, v)
                    }
                }
                val updatedRoot = buildJsonObject {
                    for ((k, v) in rootObj) {
                        if (k == "pack") put("pack", updatedPack) else put(k, v)
                    }
                }
                val after = prettyJson.encodeToString(JsonObject.serializer(), updatedRoot) + "\n"
                pendingWrites += packMcmeta to after
                changes += Change(
                    packMcmeta,
                    1,
                    "Downgrade pack.mcmeta pack_format 6 -> 3 for Forge 1.12.2",
                    before,
                    after,
                    Confidence.HIGH,
                    RULE_PACK_MCMETA,
                )
            } catch (e: Exception) {
                errors += "src/main/resources/pack.mcmeta: ${e.message}"
            }
        }

        // 2. assets/<ns>/lang/*.json -> *.lang
        val convertedLangTargets = mutableSetOf<Path>()
        val assetsDir = resourcesRoot.resolve("assets")
        if (assetsDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.walk(assetsDir).use { stream ->
                stream.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".json") }
                    .sorted()
                    .forEach { file ->
                        val relParts = assetsDir.relativize(file).map { it.toString() }
                        if (relParts.size != 3 || relParts[1] != "lang") return@forEach
                        try {
                            val before = file.readText(UTF_8)
                            val obj = Json.parseToJsonElement(before).jsonObject
                            val lines = mutableListOf<String>()
                            for ((rawKey, value) in obj) {
                                val prim = value as? JsonPrimitive
                                if (prim == null || !prim.isString) {
                                    throw IllegalArgumentException("Non-string lang value for key '$rawKey'")
                                }
                                val mappedKey = translateLangKeyTo1122(rawKey)
                                lines += "$mappedKey=${prim.content}"
                            }
                            val after = lines.joinToString("\n") + if (lines.isNotEmpty()) "\n" else ""
                            val dst = file.resolveSibling(file.fileName.toString().removeSuffix(".json") + ".lang")
                            val dstExists = staging?.existsInOverlay(dst) ?: Files.exists(dst, NOFOLLOW_LINKS)
                            if (dstExists) {
                                errors += "${project.relativize(file)}: Target legacy lang file already exists: ${project.relativize(dst)}"
                                return@forEach
                            }
                            pendingWrites += dst to after
                            pendingDeletes.add(file)
                            convertedLangTargets.add(dst.normalize())
                            changes += Change(
                                dst,
                                1,
                                "Convert 1.16.5 JSON language file to 1.12.2 .lang format",
                                before,
                                after,
                                Confidence.HIGH,
                                RULE_LANG,
                            )
                        } catch (e: Exception) {
                            errors += "${project.relativize(file)}: ${e.message}"
                        }
                    }
            }
        }

        // 2b. Forge 1.12.2 FMLModContainer checks for assets/<modid>/lang/en_us.lang on every loaded mod.
        // When a proven Forge 1.16.5 mod had no en_us.json (valid on 1.16.5 for mods with zero custom lang keys),
        // create an empty en_us.lang descriptor so FML loads cleanly without inventing any translation keys.
        val provenModId = resolveProvenModIdForLang(project, resourcesRoot)
        if (provenModId != null) {
            val enUsLang = resourcesRoot.resolve("assets/$provenModId/lang/en_us.lang").normalize()
            val enUsExists = staging?.existsInOverlay(enUsLang) ?: Files.exists(enUsLang, NOFOLLOW_LINKS)
            if (enUsLang !in convertedLangTargets && !enUsExists) {
                val stub = "# Empty Forge 1.12.2 language descriptor (source 1.16.5 mod had no en_us.json)\n"
                pendingWrites += enUsLang to stub
                changes += Change(
                    enUsLang,
                    1,
                    "Create empty assets/$provenModId/lang/en_us.lang descriptor required by Forge 1.12.2 FML",
                    "",
                    stub,
                    Confidence.HIGH,
                    RULE_LANG,
                )
            }
        }

        // 3. data/<ns>/** (recipes + strict refusal of unsupported 1.13+ datapack directories)
        val dataDir = resourcesRoot.resolve("data")
        if (dataDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.walk(dataDir).use { stream ->
                stream.filter { it.isRegularFile(NOFOLLOW_LINKS) }
                    .sorted()
                    .forEach { file ->
                        val relParts = dataDir.relativize(file).map { it.toString() }
                        if (relParts.size < 3) {
                            errors += "${project.relativize(file)}: Unsupported top-level datapack file in Forge 1.12.2"
                            return@forEach
                        }
                        val ns = relParts[0]
                        val kind = relParts[1]
                        if (kind in unsupportedDataDirs) {
                            errors += "${project.relativize(file)}: 1.16.5 datapack '$kind' has no lossless automatic Forge 1.12.2 equivalent"
                            return@forEach
                        }
                        if (kind == "recipes" && file.fileName.toString().endsWith(".json")) {
                            try {
                                val before = file.readText(UTF_8)
                                validate1122CraftingRecipe(before)
                                val subRel = relParts.drop(2).joinToString("/")
                                val dst = resourcesRoot.resolve("assets/$ns/recipes/$subRel")
                                val dstExists = staging?.existsInOverlay(dst) ?: Files.exists(dst, NOFOLLOW_LINKS)
                                if (dstExists) {
                                    errors += "${project.relativize(file)}: Target recipe already exists: ${project.relativize(dst)}"
                                    return@forEach
                                }
                                pendingWrites += dst to before
                                pendingDeletes.add(file)
                                changes += Change(
                                    dst,
                                    1,
                                    "Relocate 1.16.5 data/$ns/recipes/$subRel -> assets/$ns/recipes/$subRel",
                                    before,
                                    before,
                                    Confidence.HIGH,
                                    RULE_RECIPE,
                                )
                            } catch (e: Exception) {
                                errors += "${project.relativize(file)}: ${e.message}"
                            }
                        } else {
                            errors += "${project.relativize(file)}: Unsupported 1.16.5 datapack category '$kind' for Forge 1.12.2"
                        }
                    }
            }
        }

        if (errors.isNotEmpty()) {
            staging?.markFailed()
            return PassResult(name, emptyList(), errors)
        }

        if (apply) {
            if (staging != null) {
                for ((dst, content) in pendingWrites) staging.stageWrite(dst, content)
                for (src in pendingDeletes) staging.stageDelete(src)
                if (dataDir.isDirectory(NOFOLLOW_LINKS)) staging.stagePruneEmptyDir(dataDir)
                staging.commitIfClean()
            } else {
                for ((dst, content) in pendingWrites) {
                    dst.parent?.let { Files.createDirectories(it) }
                    Files.writeString(dst, content, UTF_8)
                }
                for (src in pendingDeletes) {
                    Files.deleteIfExists(src)
                }
                if (dataDir.isDirectory(NOFOLLOW_LINKS)) {
                    pruneEmptyDirs(dataDir)
                }
            }
        }

        return PassResult(name, changes, errors)
    }

    private fun resolveProvenModIdForLang(project: Path, resourcesRoot: Path): String? {
        val mcmod = resourcesRoot.resolve("mcmod.info")
        val mcmodText = staging?.readCurrentText(mcmod) ?: if (mcmod.isRegularFile(NOFOLLOW_LINKS)) mcmod.readText(UTF_8) else null
        if (mcmodText != null) {
            val id = runCatching {
                val arr = Json.parseToJsonElement(mcmodText) as? kotlinx.serialization.json.JsonArray
                val obj = arr?.singleOrNull() as? JsonObject
                obj?.get("modid")?.jsonPrimitive?.contentOrNull?.trim()
            }.getOrNull()
            if (!id.isNullOrEmpty() && Regex("""^[a-z][a-z0-9_-]{1,63}$""").matches(id)) return id
        }
        val modsToml = resourcesRoot.resolve("META-INF/mods.toml")
        val tomlText = staging?.readCurrentText(modsToml) ?: if (modsToml.isRegularFile(NOFOLLOW_LINKS)) modsToml.readText(UTF_8) else null
        if (tomlText != null) {
            val id = runCatching { Forge1165To1122MetadataPass.parseModsToml(project, tomlText).modId }.getOrNull()
            if (!id.isNullOrEmpty() && Regex("""^[a-z][a-z0-9_-]{1,63}$""").matches(id)) return id
        }
        return null
    }

    private fun translateLangKeyTo1122(key: String): String {
        val blockMatch = Regex("""^block\.([a-z0-9_.-]+)\.([a-z0-9_./-]+)$""").matchEntire(key)
        if (blockMatch != null) return "tile.${blockMatch.groupValues[1]}.${blockMatch.groupValues[2]}.name"
        val itemMatch = Regex("""^item\.([a-z0-9_.-]+)\.([a-z0-9_./-]+)$""").matchEntire(key)
        if (itemMatch != null) return "item.${itemMatch.groupValues[1]}.${itemMatch.groupValues[2]}.name"
        val tabMatch = Regex("""^itemGroup\.([a-z0-9_.-]+)$""").matchEntire(key)
        if (tabMatch != null) return "itemGroup.${tabMatch.groupValues[1]}"
        return key
    }

    private fun validate1122CraftingRecipe(jsonText: String) {
        val root = Json.parseToJsonElement(jsonText).jsonObject
        val type = root["type"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalArgumentException("Recipe JSON missing 'type'")
        require(type in allowedRecipeTypes) {
            "1.16.5 recipe type '$type' has no lossless automatic Forge 1.12.2 JSON recipe equivalent"
        }
        if (containsTagKey(root)) {
            throw IllegalArgumentException(
                "1.16.5 recipe uses '#tag' ingredient which has no lossless automatic Forge 1.12.2 OreDictionary mapping"
            )
        }
    }

    private fun containsTagKey(el: JsonElement): Boolean = when (el) {
        is JsonObject -> "tag" in el || el.values.any { containsTagKey(it) }
        is kotlinx.serialization.json.JsonArray -> el.any { containsTagKey(it) }
        else -> false
    }

    private fun pruneEmptyDirs(dir: Path) {
        if (!dir.isDirectory(NOFOLLOW_LINKS)) return
        Files.list(dir).use { children ->
            children.forEach { child ->
                if (child.isDirectory(NOFOLLOW_LINKS)) pruneEmptyDirs(child)
            }
        }
        val empty = Files.list(dir).use { !it.findFirst().isPresent }
        if (empty) Files.deleteIfExists(dir)
    }
}

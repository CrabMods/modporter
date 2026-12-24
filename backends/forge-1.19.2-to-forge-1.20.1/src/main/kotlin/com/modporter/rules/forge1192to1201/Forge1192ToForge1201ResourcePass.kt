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
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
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
        RULE_MODEL_TEXTURE_ATLAS,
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
        const val RULE_MODEL_TEXTURE_ATLAS = "forge1192-1201.model-texture-atlas"
        private val VANILLA_BLOCK_ATLAS_PREFIXES = listOf("block/", "item/", "entity/conduit/")
        private val RL_NAMESPACE_REGEX = Regex("[a-z0-9_.-]+")
        private val RL_PATH_REGEX = Regex("[a-z0-9_./-]+")
        private val PATH_SEGMENT_REGEX = Regex("[-._a-z0-9]+")
        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }
    }

    private data class ParsedRl(val namespace: String, val path: String) {
        override fun toString(): String = "$namespace:$path"
    }

    private enum class SpriteCoverage {
        UNCOVERED,
        COVERED,
        FILTERED_OUT,
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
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
                    Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) &&
                    Files.isDirectory(it.parent.resolve("data"), LinkOption.NOFOLLOW_LINKS)
                }.forEach {
                    migratePackMcmeta(it.parent, apply, changes, accepted)
                    migratePackContents(it.parent, apply, changes)
                }
            }
        }
        if (roots.isNotEmpty()) {
            migrateModelTextureAtlas(roots, apply, changes, errors)
        }
        return PassResult(
            passName = name,
            changes = changes,
            errors = errors,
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

    private fun parseResourceLocation(raw: String): ParsedRl? {
        if (raw.isEmpty() || '\\' in raw) return null
        val colon = raw.indexOf(':')
        if (colon >= 0 && raw.indexOf(':', colon + 1) >= 0) return null
        val ns = if (colon >= 0) raw.substring(0, colon) else "minecraft"
        val path = if (colon >= 0) raw.substring(colon + 1) else raw
        if (!RL_NAMESPACE_REGEX.matches(ns)) return null
        if (!isValidTexturePath(path)) return null
        return ParsedRl(ns, path)
    }

    private fun isValidTexturePath(path: String): Boolean {
        if (path.isEmpty() || path.startsWith('/') || path.endsWith('/') || "//" in path || '\\' in path) return false
        if (!RL_PATH_REGEX.matches(path)) return false
        return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    private fun isValidDirectorySource(sourcePath: String): Boolean {
        if (sourcePath.isEmpty() || sourcePath.startsWith('/') || sourcePath.endsWith('/') || "//" in sourcePath || '\\' in sourcePath) {
            return false
        }
        return sourcePath.split('/').all { it.isNotEmpty() && it != "." && it != ".." && PATH_SEGMENT_REGEX.matches(it) }
    }

    private fun isValidDirectoryPrefix(prefix: String): Boolean {
        if (prefix.isEmpty()) return true
        if ('\\' in prefix || ".." in prefix) return false
        return RL_PATH_REGEX.matches(prefix)
    }

    private fun isFiniteJsonNumber(el: JsonElement?): Boolean {
        val prim = el as? JsonPrimitive ?: return false
        if (prim.isString) return false
        val d = prim.content.toDoubleOrNull() ?: return false
        return d.isFinite()
    }

    private fun textureExistsInRoots(roots: List<Path>, namespace: String, path: String): Boolean {
        if (!RL_NAMESPACE_REGEX.matches(namespace) || !isValidTexturePath(path)) return false
        val texRel = "assets/$namespace/textures/$path.png"
        return roots.any { r ->
            val realRoot = r.toRealPath()
            val candidate = r.resolve(texRel)
            Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) && candidate.toRealPath().startsWith(realRoot)
        }
    }

    /**
     * Minecraft 1.20.1 only stitches `block/`, `item/`, and `entity/conduit/` into the
     * blocks atlas by default. Simulate any existing `assets/minecraft/atlases/blocks.json`
     * using target `SpriteSource` semantics (`DirectoryLister`, `SingleFile`, `SourceFilter`,
     * `Unstitcher`, `PalettedPermutations`) and emit `single` sprite sources only for
     * genuinely uncovered non-vanilla model texture references whose backing PNG exists.
     */
    private fun migrateModelTextureAtlas(
        roots: List<Path>,
        apply: Boolean,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val modelRegex = Regex("""assets/[^/]+/models/.+\.json""")
        val needed = sortedSetOf<String>()

        fun collectTextureRefs(el: JsonElement) {
            when (el) {
                is JsonObject -> {
                    val texturesObj = el["textures"] as? JsonObject
                    if (texturesObj != null) {
                        for ((_, rawVal) in texturesObj) {
                            val tex = (rawVal as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: continue
                            if (tex.isEmpty() || tex.startsWith("#")) continue
                            val rl = parseResourceLocation(tex) ?: continue
                            if (rl.namespace == "minecraft") continue
                            if (VANILLA_BLOCK_ATLAS_PREFIXES.any { rl.path.startsWith(it) }) continue
                            if (textureExistsInRoots(roots, rl.namespace, rl.path)) {
                                needed += rl.toString()
                            }
                        }
                    }
                    for ((k, v) in el) {
                        if (k != "textures") collectTextureRefs(v)
                    }
                }
                is JsonArray -> el.forEach(::collectTextureRefs)
                else -> Unit
            }
        }

        for (root in roots) {
            val assetsDir = root.resolve("assets")
            if (!Files.isDirectory(assetsDir)) continue
            Files.walk(assetsDir).use { stream ->
                stream.filter {
                    Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) &&
                        it.fileName.toString().endsWith(".json") &&
                        modelRegex.matches(root.relativize(it).toString().replace('\\', '/'))
                }.forEach { file ->
                    val parsed = runCatching {
                        prettyJson.parseToJsonElement(Files.readString(file, UTF_8))
                    }.getOrNull() ?: return@forEach
                    collectTextureRefs(parsed)
                }
            }
        }

        if (needed.isEmpty()) return

        val existingAtlasFiles = roots
            .map { it.resolve("assets/minecraft/atlases/blocks.json") }
            .filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
        if (existingAtlasFiles.size > 1) {
            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Multiple assets/minecraft/atlases/blocks.json files found across resource roots; cannot safely determine atlas ownership"
            return
        }

        val atlasFile = existingAtlasFiles.singleOrNull() ?: roots.first().resolve("assets/minecraft/atlases/blocks.json")
        val before = if (existingAtlasFiles.size == 1) Files.readString(atlasFile, UTF_8) else ""
        val existingObj: JsonObject?
        val existingSources: List<JsonElement>
        val state = LinkedHashMap<String, SpriteCoverage>().apply {
            for (ref in needed) put(ref, SpriteCoverage.UNCOVERED)
        }
        val blanketFiltered = mutableSetOf<String>()

        if (existingAtlasFiles.size == 1) {
            val parsedRoot = runCatching { prettyJson.parseToJsonElement(before) }.getOrNull()
            if (parsedRoot !is JsonObject) {
                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json is not a valid JSON object; cannot prove sprite coverage"
                return
            }
            existingObj = parsedRoot
            val rawSources = parsedRoot["sources"]
            if (rawSources !is JsonArray) {
                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json is missing a JSON array 'sources' field; cannot prove sprite coverage"
                return
            }
            existingSources = rawSources.toList()

            for ((index, src) in existingSources.withIndex()) {
                val obj = src as? JsonObject
                if (obj == null) {
                    errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json source at index $index is not a JSON object"
                    return
                }
                val rawType = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val typeRl = rawType?.let(::parseResourceLocation)
                if (typeRl == null) {
                    errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json source at index $index has missing or invalid 'type'"
                    return
                }
                val normalizedType = typeRl.toString()
                when (normalizedType) {
                    "minecraft:directory" -> {
                        val source = (obj["source"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val prefix = (obj["prefix"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (source == null || !isValidDirectorySource(source)) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json directory source at index $index has missing or invalid 'source'"
                            return
                        }
                        if (prefix == null || !isValidDirectoryPrefix(prefix)) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json directory source at index $index has missing or invalid 'prefix'"
                            return
                        }
                        for (ref in needed) {
                            val parsedRef = parseResourceLocation(ref) ?: continue
                            if (parsedRef.path.startsWith(prefix)) {
                                val rel = parsedRef.path.removePrefix(prefix)
                                if (isValidTexturePath(rel) && textureExistsInRoots(roots, parsedRef.namespace, "$source/$rel")) {
                                    state[ref] = SpriteCoverage.COVERED
                                    blanketFiltered.remove(ref)
                                }
                            }
                        }
                    }
                    "minecraft:single" -> {
                        val rawRes = (obj["resource"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val resRl = rawRes?.let(::parseResourceLocation)
                        if (resRl == null) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json single source at index $index has missing or invalid 'resource'"
                            return
                        }
                        val spriteRl = if (obj.containsKey("sprite")) {
                            val rawSprite = (obj["sprite"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                            val parsedSprite = rawSprite?.let(::parseResourceLocation)
                            if (parsedSprite == null) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json single source at index $index has invalid 'sprite'"
                                return
                            }
                            parsedSprite
                        } else {
                            resRl
                        }
                        val spriteKey = spriteRl.toString()
                        if (spriteKey in state) {
                            if (textureExistsInRoots(roots, resRl.namespace, resRl.path)) {
                                state[spriteKey] = SpriteCoverage.COVERED
                                blanketFiltered.remove(spriteKey)
                            } else {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing blocks.json single source at index $index maps sprite '$spriteKey' to '$resRl', whose backing texture is not present in project resources; cannot prove coverage or safely overwrite alias"
                                return
                            }
                        }
                    }
                    "minecraft:filter" -> {
                        val patternObj = obj["pattern"] as? JsonObject
                        if (patternObj == null) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json filter source at index $index has missing or invalid 'pattern'"
                            return
                        }
                        val nsPattern: Pattern? = if (patternObj.containsKey("namespace")) {
                            val rawNs = (patternObj["namespace"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                            if (rawNs == null) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json filter source at index $index has non-string 'pattern.namespace'"
                                return
                            }
                            try {
                                Pattern.compile(rawNs)
                            } catch (e: PatternSyntaxException) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json filter source at index $index has invalid regex in 'pattern.namespace': ${e.description}"
                                return
                            }
                        } else {
                            null
                        }
                        val pathPattern: Pattern? = if (patternObj.containsKey("path")) {
                            val rawPath = (patternObj["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                            if (rawPath == null) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json filter source at index $index has non-string 'pattern.path'"
                                return
                            }
                            try {
                                Pattern.compile(rawPath)
                            } catch (e: PatternSyntaxException) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json filter source at index $index has invalid regex in 'pattern.path': ${e.description}"
                                return
                            }
                        } else {
                            null
                        }
                        val nsPred = nsPattern?.asPredicate()
                        val pathPred = pathPattern?.asPredicate()
                        for (ref in needed) {
                            val parsedRef = parseResourceLocation(ref) ?: continue
                            val nsMatch = nsPred == null || nsPred.test(parsedRef.namespace)
                            val pathMatch = pathPred == null || pathPred.test(parsedRef.path)
                            if (nsMatch && pathMatch) {
                                if (state[ref] == SpriteCoverage.COVERED) {
                                    state[ref] = SpriteCoverage.FILTERED_OUT
                                } else if (nsPattern != null || pathPattern != null) {
                                    state[ref] = SpriteCoverage.FILTERED_OUT
                                } else {
                                    blanketFiltered += ref
                                }
                            }
                        }
                    }
                    "minecraft:unstitch" -> {
                        val rawRes = (obj["resource"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val resRl = rawRes?.let(::parseResourceLocation)
                        if (resRl == null) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json unstitch source at index $index has missing or invalid 'resource'"
                            return
                        }
                        val regions = obj["regions"] as? JsonArray
                        if (regions == null || regions.isEmpty()) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json unstitch source at index $index has missing or empty 'regions'"
                            return
                        }
                        if (obj.containsKey("divisor_x") && !isFiniteJsonNumber(obj["divisor_x"])) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json unstitch source at index $index has invalid 'divisor_x'"
                            return
                        }
                        if (obj.containsKey("divisor_y") && !isFiniteJsonNumber(obj["divisor_y"])) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json unstitch source at index $index has invalid 'divisor_y'"
                            return
                        }
                        for ((regIdx, regEl) in regions.withIndex()) {
                            val regObj = regEl as? JsonObject
                            if (regObj == null) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json unstitch region $regIdx at index $index is not a JSON object"
                                return
                            }
                            val rawSprite = (regObj["sprite"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                            val spriteRl = rawSprite?.let(::parseResourceLocation)
                            if (spriteRl == null ||
                                !isFiniteJsonNumber(regObj["x"]) ||
                                !isFiniteJsonNumber(regObj["y"]) ||
                                !isFiniteJsonNumber(regObj["width"]) ||
                                !isFiniteJsonNumber(regObj["height"])
                            ) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json unstitch region $regIdx at index $index has missing or invalid fields"
                                return
                            }
                            val spriteKey = spriteRl.toString()
                            if (spriteKey in state) {
                                if (textureExistsInRoots(roots, resRl.namespace, resRl.path)) {
                                    state[spriteKey] = SpriteCoverage.COVERED
                                    blanketFiltered.remove(spriteKey)
                                } else {
                                    errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing blocks.json unstitch source at index $index maps sprite '$spriteKey' to '$resRl', whose backing texture is not present in project resources; cannot prove coverage"
                                    return
                                }
                            }
                        }
                    }
                    "minecraft:paletted_permutations" -> {
                        val texturesArr = obj["textures"] as? JsonArray
                        if (texturesArr == null || texturesArr.isEmpty()) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json paletted_permutations source at index $index has missing or empty 'textures'"
                            return
                        }
                        val texRls = mutableListOf<ParsedRl>()
                        for (tEl in texturesArr) {
                            val rawTex = (tEl as? JsonPrimitive)?.takeIf { it.isString }?.content
                            val parsedTex = rawTex?.let(::parseResourceLocation)
                            if (parsedTex == null) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json paletted_permutations source at index $index has invalid entry in 'textures'"
                                return
                            }
                            texRls += parsedTex
                        }
                        val rawPaletteKey = (obj["palette_key"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val paletteKeyRl = rawPaletteKey?.let(::parseResourceLocation)
                        if (paletteKeyRl == null) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json paletted_permutations source at index $index has missing or invalid 'palette_key'"
                            return
                        }
                        val permsObj = obj["permutations"] as? JsonObject
                        if (permsObj == null || permsObj.isEmpty()) {
                            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json paletted_permutations source at index $index has missing or empty 'permutations'"
                            return
                        }
                        val perms = mutableListOf<Pair<String, ParsedRl>>()
                        for ((permKey, permVal) in permsObj) {
                            val rawPerm = (permVal as? JsonPrimitive)?.takeIf { it.isString }?.content
                            val permRl = rawPerm?.let(::parseResourceLocation)
                            if (permKey.isEmpty() || !RL_PATH_REGEX.matches(permKey) || permRl == null) {
                                errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json paletted_permutations source at index $index has invalid permutation '$permKey'"
                                return
                            }
                            perms += permKey to permRl
                        }
                        for (texRl in texRls) {
                            for ((permKey, permRl) in perms) {
                                val produced = "${texRl.namespace}:${texRl.path}_$permKey"
                                if (produced in state) {
                                    val allPresent = textureExistsInRoots(roots, texRl.namespace, texRl.path) &&
                                        textureExistsInRoots(roots, paletteKeyRl.namespace, paletteKeyRl.path) &&
                                        textureExistsInRoots(roots, permRl.namespace, permRl.path)
                                    if (allPresent) {
                                        state[produced] = SpriteCoverage.COVERED
                                        blanketFiltered.remove(produced)
                                    } else {
                                        errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing blocks.json paletted_permutations source at index $index produces sprite '$produced', whose backing textures are not all present in project resources; cannot prove coverage"
                                        return
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        errors += "[$RULE_MODEL_TEXTURE_ATLAS] Existing assets/minecraft/atlases/blocks.json uses unsupported sprite source type '$normalizedType' at index $index; cannot prove coverage safely"
                        return
                    }
                }
            }
        } else {
            existingObj = null
            existingSources = emptyList()
        }

        if (blanketFiltered.isNotEmpty()) {
            errors += "[$RULE_MODEL_TEXTURE_ATLAS] Unconstrained blanket filter '{}' in assets/minecraft/atlases/blocks.json leaves uncovered sprite(s) ambiguous: ${blanketFiltered.sorted().joinToString(", ")}"
            return
        }

        val toAdd = needed.filter { state[it] == SpriteCoverage.UNCOVERED }
        if (toAdd.isEmpty()) return

        val mergedSources = buildJsonArray {
            existingSources.forEach { add(it) }
            for (ref in toAdd) {
                add(buildJsonObject {
                    put("type", JsonPrimitive("single"))
                    put("resource", JsonPrimitive(ref))
                })
            }
        }
        val updatedObj = if (existingObj != null) {
            JsonObject(LinkedHashMap(existingObj).apply { put("sources", mergedSources) })
        } else {
            buildJsonObject { put("sources", mergedSources) }
        }
        val after = prettyJson.encodeToString(JsonObject.serializer(), updatedObj) + "\n"
        if (apply) {
            Files.createDirectories(atlasFile.parent)
            Files.writeString(atlasFile, after, UTF_8)
        }
        changes += Change(
            file = atlasFile,
            line = 1,
            description = "Add ${toAdd.size} non-vanilla model texture sprite source(s) to assets/minecraft/atlases/blocks.json for Forge 1.20.1",
            before = before.trim(),
            after = after.trim(),
            confidence = Confidence.HIGH,
            ruleId = RULE_MODEL_TEXTURE_ATLAS,
        )
    }
}

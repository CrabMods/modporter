package com.modporter.rules.neoforge1211toforge1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Re-pluralizes singular 1.21.1 data folders back to Forge 1.20.1 plural layout,
 * converts `pack.mcmeta` (`34`/`48` -> `15`), and converts recipe `result.id` -> `result.item`
 * (strictly refusing recipes containing `result.components`).
 */
internal class Neo1211ToForge1201ResourcesPass(
    private val context: MigrationContext,
    private val resourceRenamesResource: String,
    private val targetTagsResource: String = Neo1211ToForge1201RulePackProvider.TARGET_TAGS_RESOURCE,
    private val sourceClasspath: Neo1211SourceClasspath? = null,
    private val extraSourceSdkJars: List<Path> = emptyList()
) : Pass {
    override val name = "Backport NeoForge 1.21.1 pack metadata, data folders, and recipes to Forge 1.20.1"
    override val order = 15
    override val migratesBuildRoot = false

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    private val folderRenames: List<Pair<String, String>> by lazy {
        val stream = requireNotNull(javaClass.getResourceAsStream(resourceRenamesResource)) {
            "Missing resource rename table: $resourceRenamesResource"
        }
        val root = Json.parseToJsonElement(stream.use { it.readBytes().toString(Charsets.UTF_8) }).jsonObject
        root.getValue("renames").jsonArray.map { el ->
            val o = el.jsonObject
            o.getValue("from").jsonPrimitive.content to o.getValue("to").jsonPrimitive.content
        }.sortedByDescending { it.first.length }
    }

    private val forgeTargetTags: Set<String> by lazy {
        val stream = requireNotNull(javaClass.getResourceAsStream(targetTagsResource)) {
            "Missing target tag catalog: $targetTagsResource"
        }
        val root = Json.parseToJsonElement(stream.use { it.readBytes().toString(Charsets.UTF_8) }).jsonObject
        root.getValue("tags").jsonArray.map { it.jsonPrimitive.content }.toSet()
    }

    override fun analyze(projectDir: Path): PassResult = process(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, apply = true)

    private fun process(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        // 1. pack.mcmeta (34/48 -> 15)
        val packFile = project.resolve("src/main/resources/pack.mcmeta")
        if (Files.exists(packFile, NOFOLLOW_LINKS)) {
            if (!packFile.isRegularFile(NOFOLLOW_LINKS)) {
                errors += "src/main/resources/pack.mcmeta: unsupported non-regular file"
            } else {
                val before = packFile.readText()
                try {
                    val after = convertPackMcmeta(before)
                    if (before != after) {
                        if (apply) packFile.writeText(after)
                        changes += Change(
                            packFile, 1,
                            "Update pack.mcmeta pack_format from 1.21.1 (34/48) to Forge 1.20.1 (15)",
                            before, after, Confidence.HIGH, "backport-pack-format-1201"
                        )
                    }
                } catch (e: Exception) {
                    errors += "src/main/resources/pack.mcmeta: ${e.message}"
                }
            }
        } else {
            val templatePack = project.resolve("src/main/templates/pack.mcmeta")
            val hasModDescriptor = listOf(
                "src/main/resources/META-INF/mods.toml",
                "src/main/resources/META-INF/neoforge.mods.toml",
                "src/main/templates/META-INF/mods.toml",
                "src/main/templates/META-INF/neoforge.mods.toml"
            ).any { Files.exists(project.resolve(it), NOFOLLOW_LINKS) }
            if (!Files.exists(templatePack, NOFOLLOW_LINKS) && hasModDescriptor) {
                val generated = "{\n  \"pack\": {\n    \"description\": \"Mod resources\",\n    \"pack_format\": 15\n  }\n}\n"
                if (apply) {
                    packFile.parent?.let { Files.createDirectories(it) }
                    packFile.writeText(generated)
                }
                changes += Change(
                    packFile, 1,
                    "Generate required Forge 1.20.1 pack.mcmeta (pack_format 15) omitted by NeoForge 1.21.1 mod",
                    "", generated, Confidence.HIGH, "backport-pack-mcmeta-required-1201"
                )
            }
        }

        // 2. Re-pluralize singular 1.21.1 data folders under src/*/resources/data/<ns>/
        val srcDir = project.resolve("src")
        if (srcDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.list(srcDir).use { sets ->
                for (set in sets.sorted().toList()) {
                    val dataRoot = set.resolve("resources/data")
                    if (!dataRoot.isDirectory(NOFOLLOW_LINKS)) continue
                    Files.list(dataRoot).use { namespaces ->
                        for (ns in namespaces.sorted().toList()) {
                            if (!ns.isDirectory(NOFOLLOW_LINKS)) continue
                            for ((fromRel, toRel) in folderRenames) {
                                val srcFolder = ns.resolve(fromRel)
                                if (!srcFolder.isDirectory(NOFOLLOW_LINKS)) continue
                                val dstFolder = ns.resolve(toRel)
                                if (Files.exists(dstFolder, NOFOLLOW_LINKS)) {
                                    errors += "${project.relativize(srcFolder)}: target plural folder already exists: ${project.relativize(dstFolder)}"
                                    continue
                                }
                                if (apply) {
                                    dstFolder.parent?.let { Files.createDirectories(it) }
                                    Files.move(srcFolder, dstFolder)
                                }
                                changes += Change(
                                    srcFolder, 1,
                                    "Re-pluralize data folder $fromRel -> $toRel for Forge 1.20.1",
                                    fromRel, toRel, Confidence.HIGH, "backport-data-folder-pluralize"
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2b. Move data/c/tags/ -> data/forge/tags/ and reverse common-tag filenames if present
        val modDefinedForgeTags = linkedSetOf<String>()
        val verifiedEmptyCommonTags = linkedMapOf<String, String>() // "data/c/tags/<pluralKind>/<path>.json" -> original pluralKind:path
        val sdkJars = (sourceClasspath?.resolvedJars ?: emptyList()) + extraSourceSdkJars
        if (srcDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.list(srcDir).use { sets ->
                for (set in sets.sorted().toList()) {
                    val existingForgeTagsDir = set.resolve("resources/data/forge/tags")
                    if (existingForgeTagsDir.isDirectory(NOFOLLOW_LINKS)) {
                        Files.walk(existingForgeTagsDir).use { s ->
                            s.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.toString().endsWith(".json") }.forEach { f ->
                                val rel = existingForgeTagsDir.relativize(f).toString().replace('\\', '/')
                                modDefinedForgeTags += "data/forge/tags/$rel"
                            }
                        }
                    }
                    val cTagsDir = set.resolve("resources/data/c/tags")
                    if (!cTagsDir.isDirectory(NOFOLLOW_LINKS)) continue
                    val forgeTagsDir = set.resolve("resources/data/forge/tags")
                    val files = Files.walk(cTagsDir).use { s ->
                        s.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.toString().endsWith(".json") }.sorted().toList()
                    }
                    for (srcTagFile in files) {
                        val rel = cTagsDir.relativize(srcTagFile).toString().replace('\\', '/')
                        val slash = rel.indexOf('/')
                        if (slash <= 0 || !rel.endsWith(".json")) continue
                        val kind = normalizeToPluralTagKind(rel.substring(0, slash))
                        val tagPath = rel.substring(slash + 1).removeSuffix(".json")
                        val dstRel = "$kind/${denormalizeCommonTagPath(tagPath)}.json"
                        val dstTagFile = forgeTagsDir.resolve(dstRel)
                        if (Files.exists(dstTagFile, NOFOLLOW_LINKS)) {
                            errors += "${project.relativize(srcTagFile)}: target forge tag already exists: ${project.relativize(dstTagFile)}"
                            continue
                        }
                        modDefinedForgeTags += "data/forge/tags/$dstRel"
                        if (apply) {
                            dstTagFile.parent?.let { Files.createDirectories(it) }
                            Files.move(srcTagFile, dstTagFile)
                        }
                        changes += Change(
                            srcTagFile, 1,
                            "Move common tag c:$tagPath -> forge:${denormalizeCommonTagPath(tagPath)} for Forge 1.20.1",
                            "data/c/tags/$rel", "data/forge/tags/$dstRel", Confidence.HIGH, "backport-common-tag-json-1201"
                        )
                    }
                    if (apply) {
                        Files.walk(cTagsDir).use { s -> s.sorted(Comparator.reverseOrder()).toList() }.forEach { d ->
                            if (Files.isDirectory(d, NOFOLLOW_LINKS) && Files.list(d).use { it.findAny().isEmpty }) {
                                Files.deleteIfExists(d)
                            }
                        }
                    }
                }
            }
        }

        // 2c. Rewrite #c:<path> references inside all data/<ns>/tags/**/*.json values arrays
        if (srcDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.list(srcDir).use { sets ->
                for (set in sets.sorted().toList()) {
                    val dataRoot = set.resolve("resources/data")
                    if (!dataRoot.isDirectory(NOFOLLOW_LINKS)) continue
                    Files.list(dataRoot).use { namespaces ->
                        for (ns in namespaces.sorted().toList()) {
                            val tagsDir = ns.resolve("tags")
                            if (!tagsDir.isDirectory(NOFOLLOW_LINKS)) continue
                            Files.walk(tagsDir).use { paths ->
                                paths.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.toString().endsWith(".json") }.sorted().forEach { file ->
                                    val before = file.readText()
                                    if ("#c:" !in before) return@forEach
                                    val relInsideTags = tagsDir.relativize(file).toString().replace('\\', '/')
                                    val pluralKind = extractTagKind(relInsideTags)
                                    try {
                                        val after = convertTagFile(
                                            input = before,
                                            pluralKind = pluralKind,
                                            modDefinedForgeTags = modDefinedForgeTags,
                                            sdkJars = sdkJars,
                                            verifiedEmptyOut = verifiedEmptyCommonTags
                                        )
                                        if (before != after) {
                                            if (apply) file.writeText(after)
                                            changes += Change(
                                                file, 1,
                                                "Convert #c: tag references in tag JSON to #forge: for Forge 1.20.1",
                                                before, after, Confidence.HIGH, "backport-common-tag-json-1201"
                                            )
                                        }
                                    } catch (e: IllegalArgumentException) {
                                        errors += "${project.relativize(file)}: ${e.message}"
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Recipe JSON result.id -> result.item (reject result.components)
        val recipeDirs = mutableListOf<Path>()
        if (srcDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.list(srcDir).use { sets ->
                for (set in sets.sorted().toList()) {
                    val dataRoot = set.resolve("resources/data")
                    if (!dataRoot.isDirectory(NOFOLLOW_LINKS)) continue
                    Files.list(dataRoot).use { namespaces ->
                        for (ns in namespaces.sorted().toList()) {
                            val r1 = ns.resolve("recipes")
                            val r2 = ns.resolve("recipe")
                            if (r1.isDirectory(NOFOLLOW_LINKS)) recipeDirs.add(r1)
                            if (!apply && r2.isDirectory(NOFOLLOW_LINKS)) recipeDirs.add(r2)
                        }
                    }
                }
            }
        }
        for (dir in recipeDirs) {
            Files.walk(dir).use { paths ->
                paths.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.toString().endsWith(".json") }.sorted().forEach { file ->
                    val before = file.readText()
                    try {
                        val after = convertRecipe(before, modDefinedForgeTags, sdkJars, verifiedEmptyCommonTags)
                        if (before != after) {
                            if (apply) file.writeText(after)
                            changes += Change(
                                file, 1,
                                "Convert recipe result.id -> result.item and c: tags -> forge: for Forge 1.20.1",
                                before, after, Confidence.HIGH, "backport-recipe-result-id"
                            )
                        }
                    } catch (e: IllegalArgumentException) {
                        errors += "${project.relativize(file)}: ${e.message}"
                    }
                }
            }
        }

        // 4. Advancement inventory_changed ItemPredicate ("items": "#tag" | "ns:item") and c: -> forge: tags
        val advancementDirs = mutableListOf<Path>()
        if (srcDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.list(srcDir).use { sets ->
                for (set in sets.sorted().toList()) {
                    val dataRoot = set.resolve("resources/data")
                    if (!dataRoot.isDirectory(NOFOLLOW_LINKS)) continue
                    Files.list(dataRoot).use { namespaces ->
                        for (ns in namespaces.sorted().toList()) {
                            val a1 = ns.resolve("advancements")
                            val a2 = ns.resolve("advancement")
                            if (a1.isDirectory(NOFOLLOW_LINKS)) advancementDirs.add(a1)
                            if (!apply && a2.isDirectory(NOFOLLOW_LINKS)) advancementDirs.add(a2)
                        }
                    }
                }
            }
        }
        for (dir in advancementDirs) {
            Files.walk(dir).use { paths ->
                paths.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.toString().endsWith(".json") }.sorted().forEach { file ->
                    val before = file.readText()
                    try {
                        val after = convertAdvancement(before, modDefinedForgeTags, sdkJars, verifiedEmptyCommonTags)
                        if (before != after) {
                            if (apply) file.writeText(after)
                            changes += Change(
                                file, 1,
                                "Convert 1.21.1 advancement ItemPredicate items/c: tags to Forge 1.20.1 format",
                                before, after, Confidence.HIGH, "backport-advancement-item-predicate-1201"
                            )
                        }
                    } catch (e: IllegalArgumentException) {
                        errors += "${project.relativize(file)}: ${e.message}"
                    }
                }
            }
        }

        // 5b. Emit verified empty non-replacing source-SDK c: tags preserving original namespace & extensibility
        val emptyTagPayload = "{\n  \"replace\": false,\n  \"values\": []\n}\n"
        for ((tagRelPath, tagId) in verifiedEmptyCommonTags) {
            val outFile = project.resolve("src/main/resources/$tagRelPath")
            if (Files.exists(outFile, NOFOLLOW_LINKS)) {
                val existing = outFile.readText()
                if (!isEmptyNonReplacingTagJson(existing)) {
                    errors += "src/main/resources/$tagRelPath: conflicting non-empty or replacing tag file already exists"
                    continue
                }
            } else {
                if (apply) {
                    outFile.parent?.let { Files.createDirectories(it) }
                    outFile.writeText(emptyTagPayload)
                }
                changes += Change(
                    outFile, 1,
                    "Preserve verified empty non-replacing source SDK common tag $tagId for Forge 1.20.1",
                    "", emptyTagPayload, Confidence.HIGH, "backport-verified-empty-common-tag-1201"
                )
            }
        }

        // 6. Rewrite NeoForge 1.21.1 model loader id neoforge:separate_transforms -> forge:separate_transforms
        if (srcDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.list(srcDir).use { sets ->
                for (set in sets.sorted().toList()) {
                    val assetsRoot = set.resolve("resources/assets")
                    if (!assetsRoot.isDirectory(NOFOLLOW_LINKS)) continue
                    Files.list(assetsRoot).use { namespaces ->
                        for (ns in namespaces.sorted().toList()) {
                            val modelsDir = ns.resolve("models")
                            if (!modelsDir.isDirectory(NOFOLLOW_LINKS)) continue
                            Files.walk(modelsDir).use { paths ->
                                paths.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.toString().endsWith(".json") }.sorted().forEach { file ->
                                    val before = file.readText()
                                    if ("neoforge:separate_transforms" !in before) return@forEach
                                    val after = convertSeparateTransformsLoader(before)
                                    if (before != after) {
                                        if (apply) file.writeText(after)
                                        changes += Change(
                                            file, 1,
                                            "Rewrite model loader neoforge:separate_transforms -> forge:separate_transforms for Forge 1.20.1",
                                            before, after, Confidence.HIGH, "backport-separate-transforms-loader-1201"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Lower 1.21.1 minecraft:item particle JSONs ({type, item: {id, count?}} -> {type, value: {id, Count}})
        if (srcDir.isDirectory(NOFOLLOW_LINKS)) {
            Files.list(srcDir).use { sets ->
                for (set in sets.sorted().toList()) {
                    val dataRoot = set.resolve("resources/data")
                    if (!dataRoot.isDirectory(NOFOLLOW_LINKS)) continue
                    Files.walk(dataRoot).use { paths ->
                        paths.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.toString().endsWith(".json") }.sorted().forEach { file ->
                            val before = file.readText()
                            if ("\"minecraft:item\"" !in before || "\"item\"" !in before) return@forEach
                            try {
                                val after = convertItemParticles(before)
                                if (before != after) {
                                    if (apply) file.writeText(after)
                                    changes += Change(
                                        file, 1,
                                        "Convert 1.21.1 minecraft:item particle object to Forge 1.20.1 KeyDispatchCodec value/Count format",
                                        before, after, Confidence.HIGH, "backport-item-particle-json-1201"
                                    )
                                }
                            } catch (e: IllegalArgumentException) {
                                errors += "${project.relativize(file)}: ${e.message}"
                            }
                        }
                    }
                }
            }
        }

        return PassResult(name, changes, errors)
    }

    private fun convertItemParticles(input: String): String {
        val root = runCatching { Json.parseToJsonElement(input).jsonObject }.getOrNull() ?: return input
        val (next, changed) = rewriteItemParticles(root)
        if (!changed) return input
        return prettyJson.encodeToString(JsonObject.serializer(), next as JsonObject) + "\n"
    }

    private fun rewriteItemParticles(el: JsonElement): Pair<JsonElement, Boolean> = when (el) {
        is JsonObject -> {
            val typeVal = (el["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val itemObj = el["item"] as? JsonObject
            if (typeVal == "minecraft:item" && itemObj != null && "value" !in el) {
                require("components" !in itemObj) {
                    "minecraft:item particle contains 1.21.1 data components with no lossless Forge 1.20.1 NBT equivalent"
                }
                val newItem = buildJsonObject {
                    var sawCount = false
                    for ((k, v) in itemObj) {
                        if (k == "count") {
                            put("Count", v)
                            sawCount = true
                        } else {
                            put(k, v)
                        }
                    }
                    if (!sawCount && "Count" !in itemObj) {
                        put("Count", JsonPrimitive(1))
                    }
                }
                val newObj = buildJsonObject {
                    for ((k, v) in el) {
                        if (k == "item") put("value", newItem) else put(k, v)
                    }
                }
                newObj to true
            } else {
                var any = false
                val out = buildJsonObject {
                    for ((k, v) in el) {
                        val (nv, ch) = rewriteItemParticles(v)
                        if (ch) any = true
                        put(k, nv)
                    }
                }
                out to any
            }
        }
        is JsonArray -> {
            var any = false
            val items = el.map { item ->
                val (nv, ch) = rewriteItemParticles(item)
                if (ch) any = true
                nv
            }
            JsonArray(items) to any
        }
        else -> el to false
    }

    private fun convertPackMcmeta(input: String): String {
        val root = Json.parseToJsonElement(input).jsonObject
        val pack = root["pack"]?.jsonObject ?: return input
        val fmt = (pack["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        val updatedPack = buildJsonObject {
            for ((k, v) in pack) {
                when (k) {
                    "supported_formats", "min_format", "max_format" -> Unit
                    "pack_format" -> {
                        if (fmt in setOf(34, 48, 15)) put("pack_format", JsonPrimitive(15))
                        else throw IllegalArgumentException("Unexpected pack_format $v (expected 34 or 48 for 1.21.1)")
                    }
                    else -> put(k, v)
                }
            }
            if (fmt == null) {
                throw IllegalArgumentException("Missing integer pack_format in pack.mcmeta")
            }
        }
        val updatedRoot = JsonObject(root.toMutableMap().apply { put("pack", updatedPack) })
        return prettyJson.encodeToString(JsonObject.serializer(), updatedRoot) + "\n"
    }

    private fun convertRecipe(
        input: String,
        modDefinedForgeTags: Set<String>,
        sdkJars: List<Path>,
        verifiedEmptyOut: MutableMap<String, String>
    ): String {
        val obj = runCatching { Json.parseToJsonElement(input).jsonObject }.getOrNull() ?: return input
        var changed = false
        val resultEl = obj["result"] as? JsonObject
        if (resultEl != null) {
            require("components" !in resultEl) {
                "Recipe result contains 1.21.1 data components with no lossless Forge 1.20.1 NBT equivalent"
            }
        }
        val transformedResult = if (resultEl != null && "id" in resultEl) {
            require("item" !in resultEl) {
                "Recipe result contains both 'id' and 'item' keys"
            }
            changed = true
            buildJsonObject {
                for ((k, v) in resultEl) {
                    if (k == "id") put("item", v) else put(k, v)
                }
            }
        } else {
            resultEl
        }
        val (withTags, tagChanged) = denormalizeTagEntries(
            if (transformedResult != null && transformedResult !== resultEl) {
                buildJsonObject {
                    for ((k, v) in obj) {
                        if (k == "result") put("result", transformedResult) else put(k, v)
                    }
                }
            } else obj,
            modDefinedForgeTags,
            sdkJars,
            verifiedEmptyOut
        )
        if (!changed && !tagChanged) return input
        return prettyJson.encodeToString(JsonObject.serializer(), withTags) + "\n"
    }

    private fun denormalizeTagEntries(
        el: JsonElement,
        modDefinedForgeTags: Set<String>,
        sdkJars: List<Path>,
        verifiedEmptyOut: MutableMap<String, String>
    ): Pair<JsonElement, Boolean> = when (el) {
        is JsonObject -> {
            var any = false
            val out = buildJsonObject {
                for ((k, v) in el) {
                    if (k == "tag" && v is JsonPrimitive && v.isString && v.content.startsWith("c:")) {
                        val mapped = resolveCommonTagRef(
                            rawId = v.content,
                            pluralKind = "items",
                            optional = false,
                            modDefinedForgeTags = modDefinedForgeTags,
                            sdkJars = sdkJars,
                            verifiedEmptyOut = verifiedEmptyOut
                        )
                        if (mapped != v.content) any = true
                        put(k, JsonPrimitive(mapped))
                    } else {
                        val (nv, ch) = denormalizeTagEntries(v, modDefinedForgeTags, sdkJars, verifiedEmptyOut)
                        if (ch) any = true
                        put(k, nv)
                    }
                }
            }
            out to any
        }
        is JsonArray -> {
            var any = false
            val items = el.map { item ->
                val (nv, ch) = denormalizeTagEntries(item, modDefinedForgeTags, sdkJars, verifiedEmptyOut)
                if (ch) any = true
                nv
            }
            JsonArray(items) to any
        }
        else -> el to false
    }

    private fun denormalizeTagEntries(
        obj: JsonObject,
        modDefinedForgeTags: Set<String>,
        sdkJars: List<Path>,
        verifiedEmptyOut: MutableMap<String, String>
    ): Pair<JsonObject, Boolean> {
        val (el, ch) = denormalizeTagEntries(obj as JsonElement, modDefinedForgeTags, sdkJars, verifiedEmptyOut)
        return (el as JsonObject) to ch
    }

    private fun convertAdvancement(
        input: String,
        modDefinedForgeTags: Set<String>,
        sdkJars: List<Path>,
        verifiedEmptyOut: MutableMap<String, String>
    ): String {
        val obj = runCatching { Json.parseToJsonElement(input).jsonObject }.getOrNull() ?: return input
        val criteriaEl = obj["criteria"] as? JsonObject ?: return input
        var changed = false
        val newCriteria = buildJsonObject {
            for ((critName, critVal) in criteriaEl) {
                val critObj = critVal as? JsonObject
                val condObj = critObj?.get("conditions") as? JsonObject
                val itemsArr = condObj?.get("items") as? JsonArray
                if (critObj == null || condObj == null || itemsArr == null) {
                    put(critName, critVal)
                    continue
                }
                var critChanged = false
                val newItems = JsonArray(itemsArr.map { predEl ->
                    val pred = predEl as? JsonObject ?: return@map predEl
                    var predChanged = false
                    val newPred = buildJsonObject {
                        for ((k, v) in pred) {
                            when {
                                k == "items" && v is JsonPrimitive && v.isString -> {
                                    val raw = v.content
                                    if (raw.startsWith("#")) {
                                        require("tag" !in pred) {
                                            "Advancement criterion '$critName' ItemPredicate specifies both 'items' tag string and 'tag' key"
                                        }
                                        put(
                                            "tag",
                                            JsonPrimitive(
                                                resolveCommonTagRef(
                                                    rawId = raw.removePrefix("#"),
                                                    pluralKind = "items",
                                                    optional = false,
                                                    modDefinedForgeTags = modDefinedForgeTags,
                                                    sdkJars = sdkJars,
                                                    verifiedEmptyOut = verifiedEmptyOut
                                                )
                                            )
                                        )
                                    } else {
                                        put("items", JsonArray(listOf(JsonPrimitive(raw))))
                                    }
                                    predChanged = true
                                }
                                k == "tag" && v is JsonPrimitive && v.isString && v.content.startsWith("c:") -> {
                                    val mapped = resolveCommonTagRef(
                                        rawId = v.content,
                                        pluralKind = "items",
                                        optional = false,
                                        modDefinedForgeTags = modDefinedForgeTags,
                                        sdkJars = sdkJars,
                                        verifiedEmptyOut = verifiedEmptyOut
                                    )
                                    if (mapped != v.content) predChanged = true
                                    put(k, JsonPrimitive(mapped))
                                }
                                else -> put(k, v)
                            }
                        }
                    }
                    if (predChanged) critChanged = true
                    if (predChanged) newPred else pred
                })
                if (critChanged) {
                    changed = true
                    val newCond = buildJsonObject {
                        for ((k, v) in condObj) {
                            if (k == "items") put("items", newItems) else put(k, v)
                        }
                    }
                    val newCrit = buildJsonObject {
                        for ((k, v) in critObj) {
                            if (k == "conditions") put("conditions", newCond) else put(k, v)
                        }
                    }
                    put(critName, newCrit)
                } else {
                    put(critName, critVal)
                }
            }
        }
        if (!changed) return input
        val next = buildJsonObject {
            for ((k, v) in obj) {
                if (k == "criteria") put("criteria", newCriteria) else put(k, v)
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), next) + "\n"
    }

    private fun convertTagFile(
        input: String,
        pluralKind: String,
        modDefinedForgeTags: Set<String>,
        sdkJars: List<Path>,
        verifiedEmptyOut: MutableMap<String, String>
    ): String {
        val obj = runCatching { Json.parseToJsonElement(input).jsonObject }.getOrNull() ?: return input
        val valuesArr = obj["values"] as? JsonArray ?: return input
        var changed = false
        val newValues = JsonArray(valuesArr.map { el ->
            when {
                el is JsonPrimitive && el.isString && el.content.startsWith("#c:") -> {
                    val mapped = "#" + resolveCommonTagRef(
                        rawId = el.content.removePrefix("#"),
                        pluralKind = pluralKind,
                        optional = false,
                        modDefinedForgeTags = modDefinedForgeTags,
                        sdkJars = sdkJars,
                        verifiedEmptyOut = verifiedEmptyOut
                    )
                    if (mapped != el.content) changed = true
                    JsonPrimitive(mapped)
                }
                el is JsonObject -> {
                    val idEl = el["id"]
                    val isOptional = (el["required"] as? JsonPrimitive)?.let { !it.isString && it.content == "false" } == true
                    if (idEl is JsonPrimitive && idEl.isString && idEl.content.startsWith("#c:")) {
                        val mapped = "#" + resolveCommonTagRef(
                            rawId = idEl.content.removePrefix("#"),
                            pluralKind = pluralKind,
                            optional = isOptional,
                            modDefinedForgeTags = modDefinedForgeTags,
                            sdkJars = sdkJars,
                            verifiedEmptyOut = verifiedEmptyOut
                        )
                        if (mapped != idEl.content) {
                            changed = true
                            buildJsonObject {
                                for ((k, v) in el) {
                                    if (k == "id") put(k, JsonPrimitive(mapped))
                                    else put(k, v)
                                }
                            }
                        } else el
                    } else el
                }
                else -> el
            }
        })
        if (!changed) return input
        val next = buildJsonObject {
            for ((k, v) in obj) {
                if (k == "values") put("values", newValues) else put(k, v)
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), next) + "\n"
    }

    private fun resolveCommonTagRef(
        rawId: String,
        pluralKind: String,
        optional: Boolean,
        modDefinedForgeTags: Set<String>,
        sdkJars: List<Path>,
        verifiedEmptyOut: MutableMap<String, String>
    ): String {
        if (!rawId.startsWith("c:")) return rawId
        val path = rawId.removePrefix("c:")
        val mappedForgePath = denormalizeCommonTagPath(path)
        val targetPath = "data/forge/tags/$pluralKind/$mappedForgePath.json"
        if (targetPath in forgeTargetTags || targetPath in modDefinedForgeTags) {
            return "forge:$mappedForgePath"
        }
        if (isVerifiedEmptyInSourceSdk(pluralKind, path, sdkJars)) {
            verifiedEmptyOut.putIfAbsent("data/c/tags/$pluralKind/$path.json", "c:$path")
            return rawId
        }
        if (optional) {
            // Preserve caller's existing optional=false contract; never forces optional.
            return "forge:$mappedForgePath"
        }
        throw IllegalArgumentException(
            "Required common tag '#$rawId' ($pluralKind) is absent from Forge 1.20.1 ($targetPath) " +
                "and has no verified empty non-replacing definition in the NeoForge 1.21.1 source SDK"
        )
    }

    private fun isVerifiedEmptyInSourceSdk(pluralKind: String, path: String, sdkJars: List<Path>): Boolean {
        val singularKind = pluralToSingularTagKind(pluralKind)
        val candidates = linkedSetOf(
            "data/c/tags/$singularKind/$path.json",
            "data/c/tags/$pluralKind/$path.json"
        )
        var foundAny = false
        for (jar in sdkJars) {
            if (!Files.isRegularFile(jar, NOFOLLOW_LINKS)) continue
            runCatching {
                java.util.zip.ZipFile(jar.toFile()).use { zf ->
                    for (entryPath in candidates) {
                        val entry = zf.getEntry(entryPath) ?: continue
                        val text = zf.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                        if (!isEmptyNonReplacingTagJson(text)) return false
                        foundAny = true
                    }
                }
            }
        }
        return foundAny
    }

    private fun isEmptyNonReplacingTagJson(text: String): Boolean {
        val obj = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return false
        val values = obj["values"] as? JsonArray ?: return false
        if (values.isNotEmpty()) return false
        val replaceEl = obj["replace"]
        if (replaceEl != null) {
            val p = replaceEl as? JsonPrimitive ?: return false
            if (p.isString || p.content != "false") return false
        }
        return true
    }

    private fun extractTagKind(relInsideTags: String): String {
        val parts = relInsideTags.split('/')
        val raw = if (parts.size >= 3 && parts[0] == "worldgen") "${parts[0]}/${parts[1]}" else parts[0]
        return normalizeToPluralTagKind(raw)
    }

    private fun normalizeToPluralTagKind(kind: String): String = when (kind) {
        "block" -> "blocks"
        "item" -> "items"
        "entity_type" -> "entity_types"
        "fluid" -> "fluids"
        "enchantment" -> "enchantments"
        "worldgen/biome" -> "worldgen/biomes"
        "worldgen/structure" -> "worldgen/structures"
        "worldgen/configured_feature" -> "worldgen/configured_features"
        else -> kind
    }

    private fun pluralToSingularTagKind(pluralKind: String): String = when (pluralKind) {
        "blocks" -> "block"
        "items" -> "item"
        "entity_types" -> "entity_type"
        "fluids" -> "fluid"
        "enchantments" -> "enchantment"
        "worldgen/biomes" -> "worldgen/biome"
        "worldgen/structures" -> "worldgen/structure"
        "worldgen/configured_features" -> "worldgen/configured_feature"
        else -> pluralKind.removeSuffix("s")
    }

    private fun convertSeparateTransformsLoader(input: String): String {
        val obj = runCatching { Json.parseToJsonElement(input).jsonObject }.getOrNull() ?: return input
        val loader = obj["loader"] as? JsonPrimitive ?: return input
        if (!loader.isString || loader.content != "neoforge:separate_transforms") return input
        val updated = buildJsonObject {
            for ((k, v) in obj) {
                if (k == "loader") put(k, JsonPrimitive("forge:separate_transforms"))
                else put(k, v)
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n"
    }

    private fun denormalizeTagId(id: String): String =
        if (id.startsWith("c:")) "forge:${denormalizeCommonTagPath(id.removePrefix("c:"))}" else id

    private fun denormalizeCommonTagPath(path: String): String {
        COMMON_TAG_PATH_RENAMES_REVERSE[path]?.let { return it }
        for ((from, to) in COMMON_TAG_PATH_PREFIX_RENAMES_REVERSE) {
            if (path.startsWith(from)) return to + path.removePrefix(from)
        }
        return path
    }

    companion object {
        // Exact injective inverse of paired forge2neo ResourceMigrator.kt common-tag renames.
        private val COMMON_TAG_PATH_RENAMES_REVERSE = mapOf(
            "cobblestones" to "cobblestone",
            "glass_blocks" to "glass",
            "gravels" to "gravel",
            "leathers" to "leather",
            "sands" to "sand",
            "stones" to "stone",
            "strings" to "string",
            "tools/bow" to "tools/bows",
            "tools/brush" to "tools/brushes",
            "tools/crossbow" to "tools/crossbows",
            "tools/fishing_rod" to "tools/fishing_rods",
            "tools/knife" to "tools/knives",
            "tools/shear" to "tools/shears",
            "tools/shield" to "tools/shields",
            "tools/spear" to "tools/tridents",
            "tools/wrench" to "tools/wrenches"
        )
        private val COMMON_TAG_PATH_PREFIX_RENAMES_REVERSE = mapOf(
            "cobblestones/" to "cobblestone/",
            "glass_blocks/" to "glass/",
            "gravels/" to "gravel/",
            "sands/" to "sand/"
        )
    }
}

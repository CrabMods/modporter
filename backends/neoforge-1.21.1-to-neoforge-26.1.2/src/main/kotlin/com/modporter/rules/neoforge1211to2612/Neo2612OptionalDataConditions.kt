// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Adds top-level `neoforge:mod_loaded` conditions to unconditioned `recipe` and `loot_table` JSON resources
 * that require concrete item or data-component IDs belonging to a proven optional mod integration.
 *
 * Without a condition, Minecraft fails JSON codec decoding whenever the optional mod is absent, causing
 * reload errors and disagreeing with NeoForge's condition evaluation (`enabled=true, loaded=false`).
 * Unknown/unproven namespaces and `required` dependencies are never conditioned, so typos and broken
 * required dependencies continue to fail loudly.
 */
internal object Neo2612OptionalDataConditions {
    const val RULE = "neo2612-optional-data-conditions"

    private val BUILTIN_NAMESPACES = setOf("minecraft", "neoforge", "c", "forge")
    private val IDENTIFIER = Regex("^[a-z0-9_.-]+:[a-z0-9/._-]+$")
    private val STANDARD_DATA_SUBDIRS = setOf(
        "advancement", "advancements", "banner_pattern", "chat_type", "damage_type",
        "dimension", "dimension_type", "enchantment", "enchantment_provider", "function",
        "functions", "instrument", "jukebox_song", "loot_modifier", "loot_modifiers",
        "loot_table", "loot_tables", "neoforge", "painting_variant", "recipe", "recipes",
        "structure", "structures", "tags", "trial_spawner", "trim_material", "trim_pattern",
        "wolf_variant", "worldgen"
    )

    data class Plan(val updates: Map<Path, JsonObject>, val notes: List<ReportNote>)

    fun plan(
        project: Path,
        roots: List<Path>,
        readText: (Path) -> String,
        parseJson: (String) -> JsonElement
    ): Plan {
        val evidence = collectOptionalNamespaces(project, roots, readText, parseJson)
        if (evidence.isEmpty()) return Plan(emptyMap(), emptyList())

        val updates = linkedMapOf<Path, JsonObject>()
        val notes = mutableListOf<ReportNote>()

        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            val namespaces = Files.list(data).use { it.toList() }.filter { it.isDirectory() }.sorted()
            for (namespace in namespaces) {
                for (kind in listOf("recipe", "loot_table")) {
                    val dir = namespace.resolve(kind)
                    if (!dir.isDirectory()) continue
                    val jsonFiles = Files.walk(dir).use { it.toList() }
                        .filter { it.isRegularFile() && it.extension == "json" }
                        .sorted()
                    for (file in jsonFiles) {
                        val element = runCatching { parseJson(readText(file)) }.getOrNull() as? JsonObject ?: continue
                        val needed = requiredForeignNamespaces(kind, element)
                            .filter { it in evidence }
                            .toSortedSet()
                        if (needed.isEmpty()) continue
                        val existingConditions = element["neoforge:conditions"] as? JsonArray
                        val alreadyMentioned = existingConditions?.let(::mentionedModIds).orEmpty()
                        val toAdd = needed.filterNot { it in alreadyMentioned }
                        if (toAdd.isEmpty()) continue
                        val mergedConditions = buildJsonArray {
                            existingConditions?.forEach(::add)
                            toAdd.forEach { modId ->
                                add(buildJsonObject {
                                    put("type", "neoforge:mod_loaded")
                                    put("modid", modId)
                                })
                            }
                        }
                        val updated = JsonObject(buildMap {
                            if (existingConditions == null) {
                                put("neoforge:conditions", mergedConditions)
                            }
                            for ((k, v) in element) {
                                put(k, if (k == "neoforge:conditions") mergedConditions else v)
                            }
                        })
                        updates[file] = updated
                        val rel = runCatching { project.relativize(file).toString().replace('\\', '/') }.getOrDefault(file.toString())
                        notes += ReportNote(
                            "Optional integration data conditions",
                            "$rel: added neoforge:mod_loaded condition for optional integration ${toAdd.joinToString()} " +
                                "because the $kind codec requires its item/component registry entries"
                        )
                    }
                }
            }
        }
        return Plan(updates, notes)
    }

    internal fun collectOptionalNamespaces(
        project: Path,
        roots: List<Path>,
        readText: (Path) -> String = { it.readText() },
        parseJson: (String) -> JsonElement = { Json.parseToJsonElement(it) }
    ): Set<String> {
        val ownModIds = mutableSetOf<String>()
        val ownAndRequired = mutableSetOf<String>()
        ownAndRequired += BUILTIN_NAMESPACES
        Neo2612ModMetadata.modIdOrNull(project)?.let {
            val id = it.lowercase()
            ownModIds += id
            ownAndRequired += id
        }

        val evidenced = mutableSetOf<String>()
        val tomlCandidates = listOf(
            project.resolve("src/main/resources/META-INF/neoforge.mods.toml"),
            project.resolve("src/main/templates/META-INF/neoforge.mods.toml")
        ) + roots.map { it.resolve("META-INF/neoforge.mods.toml") }
        for (toml in tomlCandidates.distinct()) {
            if (!toml.isRegularFile()) continue
            parseModsToml(toml.readText(), ownModIds, ownAndRequired, evidenced)
        }

        for (buildName in listOf("build.gradle", "build.gradle.kts")) {
            val buildFile = project.resolve(buildName)
            if (!buildFile.isRegularFile()) continue
            parseBuildDependencies(buildFile.readText(), evidenced)
        }

        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            Files.list(data).use { namespaces ->
                namespaces.filter { it.isDirectory() }.forEach { nsDir ->
                    val ns = nsDir.name.lowercase()
                    Files.list(nsDir).use { subdirs ->
                        subdirs.filter { it.isDirectory() }.forEach { sub ->
                            val name = sub.name.lowercase()
                            if (name !in STANDARD_DATA_SUBDIRS && '_' in name) {
                                val prefix = name.substringBefore('_')
                                if (prefix.length >= 3 && prefix.all { it in 'a'..'z' || it in '0'..'9' }) {
                                    evidenced += prefix
                                }
                            }
                        }
                    }
                    if (ownModIds.isNotEmpty() && ns !in ownAndRequired) {
                        val recipeDir = nsDir.resolve("recipe")
                        if (recipeDir.isDirectory()) {
                            Files.walk(recipeDir).use { files ->
                                val hasOwnSerializer = files
                                    .filter { it.isRegularFile() && it.extension == "json" }
                                    .anyMatch { file ->
                                        val doc = runCatching { parseJson(readText(file)) }.getOrNull() as? JsonObject
                                            ?: return@anyMatch false
                                        val type = doc["type"]?.jsonPrimitive?.contentOrNull?.lowercase()
                                            ?: return@anyMatch false
                                        type.startsWith("$ns:")
                                    }
                                if (hasOwnSerializer) evidenced += ns
                            }
                        }
                    }
                }
            }
        }

        val javaRoot = project.resolve("src/main/java")
        if (javaRoot.isDirectory()) {
            val isLoadedPattern = Regex("""\bisLoaded\s*\(\s*"([a-z][a-z0-9_-]{1,63})"\s*\)""")
            Files.walk(javaRoot).use { files ->
                files.filter { it.isRegularFile() && it.extension == "java" }.forEach { file ->
                    val text = runCatching { file.readText() }.getOrDefault("")
                    if ("isLoaded" in text) {
                        isLoadedPattern.findAll(text).forEach { match ->
                            evidenced += match.groupValues[1].lowercase()
                        }
                    }
                }
            }
        }

        return evidenced - ownAndRequired
    }

    private fun parseModsToml(text: String, ownModIds: MutableSet<String>, ownAndRequired: MutableSet<String>, evidenced: MutableSet<String>) {
        var section = ""
        var currentModId: String? = null
        var currentType: String? = null
        var currentMandatory: Boolean? = null

        fun flush() {
            val modId = currentModId?.lowercase() ?: return
            when {
                section == "mods" -> {
                    ownModIds += modId
                    ownAndRequired += modId
                }
                section.startsWith("dependencies") -> {
                    val required = currentType == "required" || (currentType == null && currentMandatory != false)
                    if (required) ownAndRequired += modId else evidenced += modId
                }
            }
        }

        val headerRegex = Regex("""^\s*\[\[([^\]]+)\]\]""")
        val modIdRegex = Regex("""^\s*modId\s*=\s*["']([^"']+)["']""")
        val typeRegex = Regex("""^\s*type\s*=\s*["']([^"']+)["']""")
        val mandatoryRegex = Regex("""^\s*mandatory\s*=\s*(true|false)\b""")

        for (rawLine in text.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val header = headerRegex.find(line)
            if (header != null) {
                flush()
                section = header.groupValues[1].trim()
                currentModId = null
                currentType = null
                currentMandatory = null
                continue
            }
            modIdRegex.find(line)?.let { currentModId = it.groupValues[1] }
            typeRegex.find(line)?.let { currentType = it.groupValues[1].lowercase() }
            mandatoryRegex.find(line)?.let { currentMandatory = it.groupValues[1] == "true" }
        }
        flush()
    }

    private fun parseBuildDependencies(text: String, evidenced: MutableSet<String>) {
        val depConfig = Regex("""(?i)\b(?:compileOnly|runtimeOnly|modCompileOnly|modRuntimeOnly|localRuntime|api|implementation)\b""")
        val quoted = Regex("""["']([^"']+)["']""")
        val tokenRegex = Regex("""[a-z][a-z0-9_-]{2,63}""")
        for (rawLine in text.lineSequence()) {
            val line = rawLine.substringBefore("//").trim()
            if (!depConfig.containsMatchIn(line)) continue
            for (q in quoted.findAll(line)) {
                val coord = q.groupValues[1]
                val parts = coord.split(':')
                if (parts.size < 2) continue
                val artifact = parts[1].lowercase().substringBefore('-').substringBefore('$')
                if (tokenRegex.matches(artifact)) evidenced += artifact
                val fullArtifact = parts[1].lowercase().replace('-', '_').substringBefore('$')
                if (tokenRegex.matches(fullArtifact)) evidenced += fullArtifact
                val compactArtifact = parts[1].lowercase().replace("-", "").replace("_", "").substringBefore('$')
                if (tokenRegex.matches(compactArtifact)) evidenced += compactArtifact
                val groupTail = parts[0].substringAfterLast('.').lowercase()
                if (tokenRegex.matches(groupTail)) evidenced += groupTail
            }
        }
    }

    private fun requiredForeignNamespaces(kind: String, doc: JsonObject): Set<String> {
        val out = linkedSetOf<String>()
        when (kind) {
            "recipe" -> collectRecipeNamespaces(doc, out)
            "loot_table" -> collectLootNamespaces(doc, out)
        }
        return out
    }

    private fun addIdNamespace(raw: String?, out: MutableSet<String>) {
        if (raw == null || raw.startsWith("#")) return
        val normalized = raw.removePrefix("!")
        if (!IDENTIFIER.matches(normalized)) return
        out += normalized.substringBefore(':').lowercase()
    }

    private fun collectComponents(obj: JsonObject?, out: MutableSet<String>) {
        if (obj == null) return
        for (key in obj.keys) {
            addIdNamespace(key, out)
        }
    }

    private fun collectIngredient(element: JsonElement?, out: MutableSet<String>) {
        when (element) {
            is JsonPrimitive -> if (element.isString) addIdNamespace(element.content, out)
            is JsonArray -> element.forEach { collectIngredient(it, out) }
            is JsonObject -> {
                addIdNamespace(element["item"]?.jsonPrimitive?.contentOrNull, out)
                element["ingredient"]?.let { collectIngredient(it, out) }
                element["ingredients"]?.let { collectIngredient(it, out) }
                element["children"]?.let { collectIngredient(it, out) }
                collectComponents(element["components"] as? JsonObject, out)
            }
            else -> Unit
        }
    }

    private fun collectRecipeNamespaces(doc: JsonObject, out: MutableSet<String>) {
        addIdNamespace(doc["type"]?.jsonPrimitive?.contentOrNull, out)
        (doc["result"] as? JsonObject)?.let { result ->
            addIdNamespace(result["id"]?.jsonPrimitive?.contentOrNull, out)
            addIdNamespace(result["item"]?.jsonPrimitive?.contentOrNull, out)
            collectComponents(result["components"] as? JsonObject, out)
        }
        (doc["result"] as? JsonPrimitive)?.takeIf { it.isString }?.let { addIdNamespace(it.content, out) }
        doc["ingredients"]?.let { collectIngredient(it, out) }
        doc["ingredient"]?.let { collectIngredient(it, out) }
        doc["template"]?.let { collectIngredient(it, out) }
        doc["base"]?.let { collectIngredient(it, out) }
        doc["addition"]?.let { collectIngredient(it, out) }
        (doc["key"] as? JsonObject)?.values?.forEach { collectIngredient(it, out) }
    }

    private fun collectLootNamespaces(doc: JsonObject, out: MutableSet<String>) {
        val pools = doc["pools"] as? JsonArray ?: return
        for (pool in pools) {
            val poolObj = pool as? JsonObject ?: continue
            collectLootEntries(poolObj["entries"] as? JsonArray, out)
            collectLootFunctions(poolObj["functions"] as? JsonArray, out)
        }
        collectLootFunctions(doc["functions"] as? JsonArray, out)
    }

    private fun collectLootEntries(entries: JsonArray?, out: MutableSet<String>) {
        if (entries == null) return
        for (entry in entries) {
            val obj = entry as? JsonObject ?: continue
            val type = obj["type"]?.jsonPrimitive?.contentOrNull
            if (type == "item" || type == "minecraft:item") {
                addIdNamespace(obj["name"]?.jsonPrimitive?.contentOrNull, out)
            }
            collectLootFunctions(obj["functions"] as? JsonArray, out)
            collectLootEntries(obj["children"] as? JsonArray, out)
        }
    }

    private fun collectLootFunctions(functions: JsonArray?, out: MutableSet<String>) {
        if (functions == null) return
        for (fn in functions) {
            val obj = fn as? JsonObject ?: continue
            val type = obj["function"]?.jsonPrimitive?.contentOrNull
            if (type == "set_components" || type == "minecraft:set_components") {
                collectComponents(obj["components"] as? JsonObject, out)
            }
        }
    }

    private fun mentionedModIds(element: JsonElement): Set<String> {
        val ids = mutableSetOf<String>()
        fun walk(node: JsonElement) {
            when (node) {
                is JsonArray -> node.forEach(::walk)
                is JsonObject -> {
                    val type = node["type"]?.jsonPrimitive?.contentOrNull
                    if (type == "neoforge:mod_loaded" || type == "forge:mod_loaded") {
                        node["modid"]?.jsonPrimitive?.contentOrNull?.lowercase()?.let { ids += it }
                    }
                    node.values.forEach(::walk)
                }
                else -> Unit
            }
        }
        walk(element)
        return ids
    }
}

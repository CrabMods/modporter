package com.modporter.rules.neoforge262tofabric262

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class ModInfo(val id: String, val version: String, val license: String, val fields: Map<String, String>)

internal class MetadataPass(private val plan: Plan, private val properties: Map<String, String>) {
    private val placeholder = Regex("""\$\{([a-z_]+)}""")
    private val literal = Regex("""([A-Za-z][A-Za-z0-9]*)\s*=\s*(?:"([^"\\\p{Cntrl}]*)"|'([^'\p{Cntrl}]*)')\s*(?:#.*)?""")
    private val dependency = Regex("""\[\[dependencies\.([a-z][a-z0-9_]{1,63})]]\s*(?:#.*)?""")

    private fun expand(value: String): String {
        val result = placeholder.replace(value) { match ->
            val key = match.groupValues[1]
            require(key.startsWith("mod_") || key in setOf("neo_version", "neo_version_range",
                "minecraft_version", "minecraft_version_range", "loader_version_range")) { "Unknown template $key" }
            properties.getValue(key)
        }
        require('$' !in result && result.isNotBlank()) { "Blank or unresolved metadata" }
        return result
    }

    fun read(): ModInfo {
        plan.at(Rule.METADATA, TOML)
        val header = linkedMapOf<String, String>()
        val mod = linkedMapOf<String, String>()
        val dependencies = mutableListOf<Pair<String, MutableMap<String, String>>>()
        var table = header
        var found = false
        // Deliberately a subset of TOML. Never infer sections from text inside a value.
        for ((i, raw) in plan.read(TOML).lines().withIndex()) {
            plan.at(Rule.METADATA, TOML, i + 1)
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            if (line.substringBefore('#').trimEnd() == "[[mods]]") {
                require(!found) { "Multiple mods cannot share the output" }
                found = true
                table = mod
            } else if (line.startsWith("[[")) {
                require(found) { "Expected [[mods]] before dependencies" }
                val owner = requireNotNull(dependency.matchEntire(expand(line.substringBefore('#').trimEnd()))) {
                    "Unsupported TOML section (including Mixins, ATs or coremods): $line"
                }.groupValues[1]
                table = linkedMapOf()
                dependencies.add(owner to table)
            } else {
                val match = requireNotNull(literal.matchEntire(line)) { "Expected a single quoted TOML assignment" }
                val key = match.groupValues[1]
                val value = expand(match.groups[2]?.value ?: match.groupValues[3])
                require(table.put(key, value) == null) { "Duplicate TOML key $key" }
            }
        }
        plan.at(Rule.METADATA, TOML)
        require(header.keys.all { it in setOf("license", "modLoader", "loaderVersion") } &&
            header["modLoader"] in listOf(null, "javafml") && header["loaderVersion"] in listOf(null, "[1,)")) {
            "Unsupported FML metadata"
        }
        require(found && mod.keys.all { it in setOf("modId", "version", "displayName", "description", "authors", "logoFile") }) {
            "Expected one supported [[mods]] table"
        }
        val id = mod.getValue("modId")
        val version = mod.getValue("version")
        require(id.matches(Regex("[a-z][a-z0-9_]{1,63}")) && (properties["mod_id"] == null || properties["mod_id"] == id) &&
            version.matches(Regex("[A-Za-z0-9_.+-]+")) &&
            (properties["mod_version"] == null || properties["mod_version"] == version)) { "Invalid or conflicting mod identity" }
        mod["logoFile"]?.let {
            require("$RES$it" in plan.files && it.endsWith(".png")) { "Missing or unsupported mod icon" }
        }
        val seen = mutableSetOf<String>()
        for ((owner, dep) in dependencies) {
            val name = dep.getValue("modId")
            require(owner == id && seen.add(name) && dep.keys.all {
                it in setOf("modId", "versionRange", "type", "ordering", "side")
            } && dep["type"] == "required" && dep["ordering"] in listOf(null, "NONE") &&
                dep["side"] in listOf(null, "BOTH")) { "Ambiguous, optional, ordered or sided dependency $name" }
            val range = dep.getValue("versionRange")
            require((name == "minecraft" && range == "[26.2]") ||
                (name == "neoforge" && range in setOf("[$NEO_VERSION,)", "[$NEO_VERSION]"))) {
                "No reviewed Fabric dependency for $name $range"
            }
        }
        return ModInfo(id, version, header.getValue("license"), mod)
    }

    fun emit(mod: ModInfo, entries: Map<String, List<String>>) {
        val json = buildJsonObject {
            put("schemaVersion", 1)
            put("id", mod.id)
            put("version", mod.version)
            put("license", mod.license)
            mod.fields["displayName"]?.let { put("name", it) }
            mod.fields["description"]?.let { put("description", it) }
            mod.fields["authors"]?.let { put("authors", buildJsonArray { add(JsonPrimitive(it)) }) }
            mod.fields["logoFile"]?.let { put("icon", it) }
            put("environment", "*")
            put("entrypoints", buildJsonObject {
                for ((key, names) in entries) put(key, buildJsonArray { names.forEach { add(JsonPrimitive(it)) } })
            })
            put("depends", buildJsonObject {
                put("minecraft", "26.2")
                put("java", ">=25")
                put("fabricloader", ">=$LOADER")
                put("fabric-api", "$API")
            })
        }
        val text = Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), json) + "\n"
        plan.stage("${RES}fabric.mod.json", text, Rule.METADATA, "Emit Fabric metadata and proven entrypoints", create = true)
        plan.stage(TOML, null, Rule.METADATA, "Retire NeoForge descriptor")
    }
}

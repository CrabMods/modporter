package com.modporter.rules.forge1201tofabric1201

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Literal TOML subset. A table or key without an explicit destination blocks the transaction. */
internal object ForgeMetadataPass {
    private val field = Regex("""([a-zA-Z]+)\s*=\s*(?:"([^"\\$\p{Cntrl}]*)"|(true|false))\s*(?:#.*)?""")

    fun parse(text: String, build: BuildPlan, logo: String?): Map<String, String> {
        val header = linkedMapOf<String, String>()
        val mod = linkedMapOf<String, String>()
        val dependencies = mutableListOf<MutableMap<String, String>>()
        var table = header
        text.lineSequence().map { it.trim(' ', '\t') }.forEachIndexed { index, line ->
            when {
                line.isEmpty() || line.startsWith("#") -> Unit
                line == "[[mods]]" && table === header -> table = mod
                line == "[[dependencies.${build.id}]]" && table !== header -> {
                    table = linkedMapOf()
                    dependencies.add(table)
                }
                else -> {
                    val match = requireNotNull(field.matchEntire(line)) { "Unsupported mods.toml line ${index + 1}" }
                    val (key, value, bool) = match.destructured
                    require((key == "mandatory") == bool.isNotEmpty() && key !in table) { "Invalid or duplicate $key" }
                    table[key] = value + bool
                }
            }
        }
        require(header.keys == setOf("modLoader", "loaderVersion", "license") &&
            header["modLoader"] == "javafml" && header["loaderVersion"] == "[47,)" &&
            header.getValue("license").isNotBlank()) { "Expected javafml 47 and explicit license" }
        // Compare with the inventoried filename. Never resolve a descriptor-supplied path.
        require(mod["logoFile"] == logo) { "Expected logoFile to match the sole root PNG exactly" }
        require(mod["modId"] == build.id && mod["version"] == build.version &&
            mod.keys.all { it in setOf("modId", "version", "displayName", "description", "authors", "logoFile") } &&
            mod.values.none { it.isBlank() }) { "Expected one matching literal mod, version and supported metadata" }
        val seen = mutableSetOf<String>()
        for (dep in dependencies) {
            val id = dep.getValue("modId")
            require(seen.add(id) && dep.keys == setOf("modId", "mandatory", "versionRange", "ordering", "side") &&
                dep["mandatory"] == "true" && dep["ordering"] == "NONE" && dep["side"] == "BOTH" &&
                when (id) {
                    "forge" -> dep["versionRange"] == "[47,)"
                    "minecraft" -> dep["versionRange"] in setOf("[1.20.1]", "[1.20.1,1.21)")
                    else -> false
                }) { "Unsupported dependency $id or constraint" }
        }
        return mod + ("license" to header.getValue("license"))
    }

    fun render(mod: Map<String, String>, main: List<String>, client: List<String>, mixin: String? = null): String {
        require(main.isNotEmpty())
        fun strings(values: List<String>) = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
        return buildJsonObject {
            put("schemaVersion", 1)
            put("id", mod.getValue("modId"))
            put("version", mod.getValue("version"))
            put("license", mod.getValue("license"))
            mod["displayName"]?.let { put("name", it) }
            mod["logoFile"]?.let { put("icon", it) }
            mod["description"]?.let { put("description", it) }
            mod["authors"]?.let { put("authors", strings(listOf(it))) }
            if (mixin != null) put("mixins", strings(listOf(mixin)))
            putJsonObject("entrypoints") {
                put("main", strings(main))
                if (client.isNotEmpty()) put("client", strings(client))
            }
            putJsonObject("depends") {
                put("minecraft", "1.20.1")
                put("java", ">=17")
                put("fabricloader", ">=${ForgeGradlePass.LOADER}")
                put("fabric-api", "${ForgeGradlePass.FABRIC}")
            }
        }.toString() + "\n"
    }
}

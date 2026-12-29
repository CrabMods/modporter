package com.modporter.rules.forge1182tofabric1182

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Literal TOML subset. A table or key without an explicit destination blocks the transaction. */
internal object ForgeMetadataPass {
    // Refuse commented descriptors rather than erasing notes during JSON conversion.
    private val field = Regex("""([a-zA-Z]+)[ \t]*=[ \t]*(?:"([^"\\$\p{Cntrl}]*)"|(true|false))""")

    fun parse(text: String, build: BuildPlan): Map<String, String> {
        val header = linkedMapOf<String, String>()
        val mod = linkedMapOf<String, String>()
        val dependencies = mutableListOf<MutableMap<String, String>>()
        var table = header
        text.lineSequence().map { it.trim(' ', '\t') }.forEachIndexed { index, line ->
            when {
                line.isEmpty() -> Unit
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
            header["modLoader"] == "javafml" && header["loaderVersion"] == "[40,)" &&
            header.getValue("license").isNotBlank()) { "Expected javafml 40 and explicit license" }
        require(mod["modId"] == build.id && mod["version"] == build.version &&
            mod.keys.all { it in setOf("modId", "version", "displayName", "description", "authors") } &&
            mod.values.none { it.isBlank() }) { "Expected one matching literal mod, version and supported metadata" }
        val seen = mutableSetOf<String>()
        for (dep in dependencies) {
            val id = dep.getValue("modId")
            require(seen.add(id) && dep.keys == setOf("modId", "mandatory", "versionRange", "ordering", "side") &&
                dep["mandatory"] == "true" && dep["ordering"] == "NONE" && dep["side"] == "BOTH" &&
                when (id) {
                    "forge" -> dep["versionRange"] == "[40,)"
                    "minecraft" -> dep["versionRange"] in setOf("[1.18.2]", "[1.18.2,1.19)")
                    else -> false
                }) { "Unsupported dependency $id or constraint" }
        }
        require(seen == setOf("forge", "minecraft")) { "Missing explicit Forge or Minecraft dependency" }
        return mod + ("license" to header.getValue("license"))
    }

    fun render(mod: Map<String, String>, main: List<String>, client: List<String>): String {
        require(main.isNotEmpty() && (main + client).distinct().size == main.size + client.size) {
            "Missing or duplicate entrypoint"
        }
        fun strings(values: List<String>) = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
        return buildJsonObject {
            put("schemaVersion", 1)
            put("id", mod.getValue("modId"))
            put("version", mod.getValue("version"))
            put("license", mod.getValue("license"))
            mod["displayName"]?.let { put("name", it) }
            mod["description"]?.let { put("description", it) }
            mod["authors"]?.let { put("authors", strings(listOf(it))) }
            putJsonObject("entrypoints") {
                put("main", strings(main))
                if (client.isNotEmpty()) put("client", strings(client))
            }
            putJsonObject("depends") {
                put("minecraft", "1.18.2")
                put("java", ">=17")
                put("fabricloader", ">=${ForgeGradlePass.LOADER}")
                put("fabric-api", ForgeGradlePass.FABRIC)
            }
        }.toString() + "\n"
    }
}

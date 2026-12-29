package com.modporter.rules.fabric1182to1171

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import java.nio.file.Path
import kotlinx.serialization.json.JsonPrimitive

/** Retain trivia, escapes and all unrelated values. Duplicate keys, including escaped aliases, are ambiguous. */
internal class ResourcePass(private val plan: BackportPlan) {
    private val resources = plan.root.resolve("src/main/resources")
    private val json = JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)

    fun planResources() {
        val mod = resources.resolve("fabric.mod.json")
        val pack = resources.resolve("pack.mcmeta")
        for (file in plan.files().filter { it.startsWith(resources) }) {
            val path = resources.relativize(file).toString().replace('\\', '/')
            plan.location = file
            require(!WORLD_DATA.matches(path) && !path.endsWith(".accesswidener") && !path.endsWith(".jar") &&
                !path.endsWith(".class") && !path.endsWith(".mixins.json") && !path.startsWith("mixins.") &&
                !path.endsWith("/fabric.mod.json") && !path.endsWith("/pack.mcmeta")) {
                "Unverified world data, Mixin, nested metadata or binary: $path"
            }
        }
        metadata(mod)
        if (plan.exists(pack)) {
            plan.rule = PACK
            val fields = fields(pack, "pack")
            require(fields.keys.none { it.first() in setOf("overlays", "filter") || it.last() == "supported_formats" }) {
                "Unsupported pack overlays, filters or format ranges"
            }
            val format = fields[listOf("pack", "pack_format")]
            require(format != null && format.kind == JsonToken.VALUE_NUMBER_INT && format.raw == "8") {
                "Expected integer pack.pack_format 8"
            }
            plan.stage(pack, listOf(Edit(format.start, format.raw, "7")))
        }
    }

    private fun metadata(file: Path) {
        val fields = fields(file, "depends")
        require(fields[listOf("schemaVersion")]?.raw == "1" && fields[listOf("id")]?.kind == JsonToken.VALUE_STRING &&
            fields[listOf("version")]?.kind == JsonToken.VALUE_STRING) { "Expected Fabric schema 1 id and version" }
        for (field in listOf("mixins", "accessWidener", "jars", "languageAdapters", "breaks", "conflicts")) {
            val value = fields[listOf(field)] ?: continue
            require(field == "mixins" && value.kind == JsonToken.START_ARRAY && value.raw.filterNot { it.isWhitespace() } == "[]") {
                "Unmapped Mixin or unverified metadata: $field"
            }
        }
        val dependencies = fields.filterKeys { it.size == 2 && it.first() == "depends" }
        require(listOf("depends", "minecraft") in dependencies) { "Missing depends.minecraft" }
        val edits = mutableListOf<Edit>()
        for ((path, value) in dependencies) {
            require(value.kind == JsonToken.VALUE_STRING) { "Expected a single constraint for ${path.last()}" }
            val old = value.text
            val replacement = when (val id = path.last()) {
                "minecraft" -> when {
                    old in setOf("1.18.2", "=1.18.2") -> "1.17.1"
                    old in setOf("1.18.x", "1.18.*", "~1.18", "~1.18.2") || RANGE.matches(old) -> ">=1.17.1 <1.18"
                    else -> error("Unbound Minecraft constraint $old")
                }
                "java" -> when (old) {
                    ">=17", ">=17.0", ">=17.0.0" -> ">=16"
                    "17", "=17" -> "16"
                    else -> error("Unsupported Java constraint $old")
                }
                "fabricloader" -> {
                    require(old in setOf("*", plan.sdk.source.loader, ">=${plan.sdk.source.loader}", ">=0.14.21")) {
                        "Unverified Loader constraint $old"
                    }
                    if (old == plan.sdk.source.loader) plan.sdk.target.loader else old
                }
                "fabric", "fabric-api" -> {
                    val from = requireNotNull(plan.sdk.source.api)
                    val to = requireNotNull(plan.sdk.target.api)
                    require(plan.apiDependency && id == from.id && id == to.id) { "Unbound Fabric API identity $id" }
                    when (old) {
                        "*" -> old
                        from.version -> to.version
                        ">=${from.version}" -> ">=${to.version}"
                        else -> error("Unbound Fabric API constraint $old")
                    }
                }
                else -> error("No reviewed target for required dependency $id")
            }
            if (replacement != old) edits += Edit(value.start, value.raw, JsonPrimitive(replacement).toString())
        }
        plan.stage(file, edits)
    }

    private data class Value(val kind: JsonToken, val start: Int, val raw: String, val text: String)

    private fun fields(file: Path, child: String): Map<List<String>, Value> {
        val text = plan.read(file)
        val result = mutableMapOf<List<String>, Value>()
        json.createParser(text).use { parser ->
            fun readObject(parent: List<String>) {
                require(parser.currentToken() == JsonToken.START_OBJECT) { "Expected JSON object at $parent" }
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    require(parser.currentToken() == JsonToken.FIELD_NAME) { "Invalid object field" }
                    val key = parent + parser.text
                    val kind = requireNotNull(parser.nextToken())
                    val position = parser.currentTokenLocation()
                    plan.line = position.lineNr
                    val start = position.charOffset.toInt()
                    val decoded = parser.text
                    if (key == listOf(child)) readObject(key) else parser.skipChildren()
                    result[key] = Value(kind, start, text.substring(start, parser.currentLocation().charOffset.toInt()), decoded)
                }
            }
            parser.nextToken()
            readObject(emptyList())
            require(parser.nextToken() == null) { "Trailing JSON document" }
        }
        return result
    }

    companion object {
        private val RANGE = Regex(""">=1\.18(?:\.[012])? +<1\.19(?:\.0)?""")
        private val WORLD_DATA = Regex("""data/[^/]+/(?:worldgen|dimension|dimension_type|structures|tags/worldgen)/.*""")
    }
}

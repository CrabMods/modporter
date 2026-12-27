package com.modporter.rules.forge189to1710

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

internal object LegacyResources {
    fun checkPath(path: String) {
        val parts = path.lowercase().split('/')
        requireInput(parts.last() !in setOf("mcmod.info", "pack.mcmeta") || path in setOf("mcmod.info", "pack.mcmeta")) {
            "Ambiguous resource metadata location"
        }
        requireInput(parts.none { it == "blockstates" || it == "models" }) {
            "No proven legacy renderer for model or blockstate resources (including variants and multipart)"
        }
        requireInput(parts.first() != "data") { "Data packs are not a 1.7.10 resource format" }
        if (parts.first() != "assets") return
        requireInput(parts.size >= 4 && parts[1].isNotEmpty()) { "Expected an asset namespace and a resource directory" }
        if (parts[2] == "textures") {
            requireInput(parts[3] !in setOf("block", "item")) { "Expected legacy blocks/ or items/ textures" }
            if (parts[3] in setOf("blocks", "items")) {
                requireInput(parts.size == 5 && parts[4].endsWith(".png")) { "Only flat block and item textures are proven" }
            }
        }
    }

    // Count keys before consuming their values. A tree parser alone would discard duplicates.
    private fun JsonReader.fields(visit: (String) -> Unit) {
        val names = mutableSetOf<String>()
        beginObject()
        while (hasNext()) {
            val name = nextName()
            requireInput(names.add(name)) { "Duplicate JSON key: $name" }
            visit(name)
        }
        endObject()
    }

    private fun JsonReader.other(depth: Int) {
        requireInput(depth < 64) { "Excessive metadata nesting" }
        when (peek()) {
            JsonToken.BEGIN_OBJECT -> fields {
                requireInput(it != "mcversion") { "Nested mcversion" }
                other(depth + 1)
            }
            JsonToken.BEGIN_ARRAY -> {
                beginArray()
                while (hasNext()) other(depth + 1)
                endArray()
            }
            else -> skipValue()
        }
    }

    private const val gameToken = "\${mcversion}"
    private const val versionToken = "\${version}"

    fun metadata(text: String, expandsMetadata: Boolean = false): Rewrite {
        if (expandsMetadata) {
            // Gradle expand uses a Groovy template even for JSON. Never admit code,
            // escaped expressions or substitutions outside the two declared fields.
            val plain = text.replace(gameToken, "").replace(versionToken, "")
            requireInput('$' !in plain && "<%" !in text && '\\' !in text) { "Unsafe metadata template" }
        }
        var version = false
        var mod = false
        var gameTemplate = false
        var versionTemplate = false
        JsonReader(StringReader(text)).use { json ->
            json.beginArray()
            json.fields { key ->
                when (key) {
                    "mcversion" -> {
                        requireInput(json.peek() == JsonToken.STRING) { "Expected string mcversion" }
                        val value = json.nextString()
                        gameTemplate = expandsMetadata && value == gameToken
                        requireInput(value == "1.8.9" || gameTemplate) { "Expected proven mcversion 1.8.9" }
                        version = true
                    }
                    "version" -> if (expandsMetadata && json.peek() == JsonToken.STRING) {
                        versionTemplate = json.nextString() == versionToken
                    } else json.other(0)
                    "modid" -> {
                        requireInput(json.peek() == JsonToken.STRING && json.nextString().matches(Regex("""[\w.-]+"""))) {
                            "Expected a literal modid"
                        }
                        mod = true
                    }
                    else -> json.other(0)
                }
            }
            json.endArray()
            requireInput(version && mod && json.peek() == JsonToken.END_DOCUMENT) { "Expected one complete mod record" }
        }
        if (expandsMetadata) {
            requireInput(text.count { it == '$' } == listOf(gameTemplate, versionTemplate).count { it }) {
                "Unreviewed metadata substitution"
            }
        }
        if (gameTemplate) return Rewrite(text) // project.minecraft.version is set by the retargeted build.
        val match = Regex(""""mcversion"\s*:\s*"(1\.8\.9)"""").findAll(text).singleOrNull()
            ?: throw InvalidInput("Expected an unescaped, unambiguous mcversion")
        val range = match.groups[1]!!.range
        return Rewrite(text.replaceRange(range, "1.7.10"),
            listOf(Edit(Rule.METADATA, 1 + text.take(range.first).count { it == '\n' }, "1.8.9", "1.7.10")))
    }

    fun pack(text: String): Rewrite {
        var valid = false
        JsonReader(StringReader(text)).use { json ->
            json.fields { name ->
                requireInput(name == "pack") { "Unsupported pack section: $name" }
                json.fields { field ->
                    when (field) {
                        "pack_format" -> valid = json.peek() == JsonToken.NUMBER && json.nextString() == "1"
                        "description" -> {
                            requireInput(json.peek() == JsonToken.STRING) { "Expected pack description string" }
                            json.nextString()
                        }
                        else -> throw InvalidInput("Unsupported pack field: $field")
                    }
                }
            }
            requireInput(valid && json.peek() == JsonToken.END_DOCUMENT) { "Only pack_format 1 is proven" }
        }
        return Rewrite(text)
    }
}

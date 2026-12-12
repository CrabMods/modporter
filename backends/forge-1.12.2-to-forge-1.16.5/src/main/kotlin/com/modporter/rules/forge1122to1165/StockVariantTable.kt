package com.modporter.rules.forge1122to1165

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A single stock block model, relative to models/block in both client packs. */
internal data class StockBlockModel(val domain: String, val path: String) {
    val id get() = "$domain:block/$path"
    val entry get() = "assets/$domain/models/block/$path.json"
    val alternatives get() = listOf("assets/$domain/models/$path.json", "assets/$domain/models/block/block/$path.json")
}

/**
 * 1.12 Variant.Deserializer inserts "block/" even for a namespaced model. The 1.16 reader
 * uses the supplied location directly. No Forge marker, multipart, weighted choice or custom
 * selector belongs to this grammar. Keep whitespace, line endings and numeric tokens verbatim.
 */
internal class StockVariantTable private constructor(
    val text: String,
    val models: Set<StockBlockModel>,
    val variants: Int,
    val legacy: Boolean,
) {
    companion object {
        private val token = Regex(""""([^"]*)"""")
        private val segment = Regex("[a-z0-9_][a-z0-9_.-]*")
        private val property = Regex("[a-z0-9_]+")
        private val angles = setOf("0", "90", "180", "270")

        fun parse(source: String, namespace: String): StockVariantTable {
            // Forbid escaped keys, non-JSON syntax, deep structures and non-ASCII resource
            // names before parsing. The accepted fields are all simple ASCII tokens.
            require('\\' !in source && '[' !in source && ']' !in source &&
                source.all { it in ' '..'~' || it == '\n' || it == '\r' || it == '\t' }) {
                "Expected plain stock variant objects without escapes or arrays"
            }
            var depth = 0
            for (c in source) {
                if (c == '{') depth++ else if (c == '}') depth--
                require(depth in 0..3) { "Unexpected blockstate nesting" }
            }
            val root = Json.parseToJsonElement(source) as? JsonObject
            require(root != null && root.keys == setOf("variants")) { "Only stock variants are supported" }
            val table = root.getValue("variants") as? JsonObject
            require(table != null && table.size in 1..1024) { "Expected between one and 1024 variants" }

            // JsonObject alone can silently keep only the last duplicate member. Bind every
            // quoted token in source order to its precise role, including unchanged keys.
            val tokens = token.findAll(source).iterator()
            val out = StringBuilder(source.length)
            var offset = 0
            fun consume(expected: String, replacement: String = expected) {
                require(tokens.hasNext()) { "Missing blockstate token" }
                val found = tokens.next()
                require(found.groupValues[1] == expected) { "Duplicate or ambiguous blockstate token" }
                out.append(source, offset, found.range.first).append('"').append(replacement).append('"')
                offset = found.range.last + 1
            }
            val models = linkedSetOf<StockBlockModel>()
            var legacy: Boolean? = null
            fun version(old: Boolean) {
                require(legacy == null || legacy == old) { "Mixed legacy and target blockstate syntax" }
                legacy = old
            }
            val dimensions = linkedMapOf<String, MutableSet<String>>()
            consume("variants")
            for ((selector, value) in table) {
                if (selector == "normal" || selector.isEmpty()) {
                    require(table.size == 1) { "The default selector must stand alone" }
                    version(selector == "normal")
                    consume(selector, "")
                } else {
                    val fields = selector.split(',')
                    require(fields.size <= 8) { "Too many property axes" }
                    val names = fields.map {
                        val parts = it.split('=')
                        require(parts.size == 2 && parts.all(property::matches)) { "Invalid property selector: $selector" }
                        parts[0]
                    }
                    require(names == names.distinct().sorted() &&
                        (dimensions.isEmpty() || names == dimensions.keys.toList())) {
                        "Property selectors must have the same unique ordered axes"
                    }
                    for ((i, name) in names.withIndex()) {
                        dimensions.getOrPut(name) { mutableSetOf() }.add(fields[i].substringAfter('='))
                    }
                    consume(selector)
                }
                require(value is JsonObject && "model" in value) { "One model object per variant is required" }
                for ((key, field) in value) {
                    consume(key)
                    require(field is JsonPrimitive) { "Expected a simple $key value" }
                    val raw = field.content
                    if (key == "model") {
                        require(field.isString) { "Expected a model identifier" }
                        val domain = raw.substringBefore(':', "minecraft")
                        val path = raw.substringAfter(':')
                        require(domain.length > 1 && (domain == namespace || domain == "minecraft") &&
                            path.length in 1..240 && path.split('/').all(segment::matches) && !path.endsWith(".json")) {
                            "Unresolved or ambiguous model: $raw"
                        }
                        val old = !path.startsWith("block/")
                        val model = StockBlockModel(domain, path.removePrefix("block/"))
                        require(!model.path.startsWith("block/") && (old || raw == model.id)) {
                            "An ambiguous block prefix cannot identify an emitted model"
                        }
                        version(old)
                        models.add(model)
                        consume(raw, model.id)
                    } else {
                        require(!field.isString && when (key) {
                            "x", "y" -> raw in angles
                            "uvlock" -> raw == "false"
                            "weight" -> raw == "1"
                            else -> false
                        }) { "Unsupported or noncanonical variant field: $key" }
                    }
                }
            }
            require(!tokens.hasNext()) { "Repeated blockstate member" }
            var combinations = 1
            for (axis in dimensions.values) {
                require(axis.size >= 2 && combinations <= table.size / axis.size) {
                    "Incomplete blockstate selector product"
                }
                combinations *= axis.size
            }
            require(combinations == table.size) { "Missing combinations of the declared property values" }
            out.append(source, offset, source.length)
            return StockVariantTable(out.toString(), models, table.size, requireNotNull(legacy))
        }
    }
}

package com.modporter.rules.forge1122to1165

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Change direct stock texture values, never references, mesh data, comments or mod-owned paths. */
internal class StockModelTextures private constructor(
    val text: String,
    val legacy: Boolean?,
    val slots: Int,
    val localSprites: Set<String>,
) {
    companion object {
        private val quoted = Regex(""""([^"]*)"""")
        private val segment = Regex("[a-z0-9_][a-z0-9_.-]*")
        private val field = Regex("[a-zA-Z0-9_.-]+")
        private val number = Regex("-?(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?")
        private val allowed = setOf("parent", "textures", "elements", "display", "ambientocclusion", "__comment", "credit")
        private val directions = setOf("up", "down", "north", "south", "east", "west")

        private fun literal(value: JsonElement?): String {
            require(value is JsonPrimitive && value.isString) { "Expected a literal model string" }
            return value.content
        }

        private fun checkStructure(text: String) {
            var depth = 0
            var string = false
            for (c in text) {
                require(c != '\\' && (c in ' '..'~' || !string && c in "\r\n\t")) {
                    "Escapes, control characters and non-ASCII model tokens require review"
                }
                if (c == '"') string = !string
                else if (!string) {
                    if (c == '{' || c == '[') depth++
                    if (c == '}' || c == ']') depth--
                    require(depth in 0..24) { "Unexpected model nesting" }
                }
            }
            require(!string && depth == 0) { "Incomplete model structure" }
        }

        private fun tree(source: String): JsonObject {
            checkStructure(source)
            return requireNotNull(Json.parseToJsonElement(source) as? JsonObject) { "Expected a model object" }
        }

        /** Same literal grammar, duplicate detection and size depth as the block-model writer. */
        fun readLiteral(source: String): JsonObject = tree(source).also {
            render(source, it, null, emptyMap())
        }

        fun parse(source: String, namespace: String, atlas: StockTextureAtlas): StockModelTextures {
            val root = tree(source)
            require(root.keys.all { it in allowed }) { "Unsupported model fields or custom loader" }
            val textures = root["textures"] as? JsonObject
            require(textures != null && textures.size in 1..1024 && textures.keys.all(field::matches)) {
                "Expected a closed model texture table"
            }
            val parent = root["parent"]?.let(::literal)
            if (parent != null) {
                require(parent.removePrefix("minecraft:") in atlas.parents) { "Unbound or modded model parent: $parent" }
            }
            val elements = root["elements"]
            require(parent != null || elements != null) { "Model has no parent or geometry" }
            if (elements != null) {
                require(elements is JsonArray && elements.size in 1..2048) { "Expected stock model elements" }
                for (element in elements) {
                    val faces = (element as? JsonObject)?.get("faces") as? JsonObject
                    require(faces != null && faces.isNotEmpty() && faces.keys.all { it in directions }) {
                        "Expected a stock element face table"
                    }
                    for (face in faces.values) {
                        val name = literal((face as? JsonObject)?.get("texture")).removePrefix("#")
                        require(name in textures) { "Unbound or inherited model face texture: $name" }
                    }
                }
            }

            val replacements = linkedMapOf<String, String>()
            val localSprites = linkedSetOf<String>()
            var legacy: Boolean? = null
            var slots = 0
            for ((key, element) in textures) {
                val raw = literal(element)
                if (raw.startsWith("#")) {
                    // Do not treat an alias as a literal asset. Only local, finite aliases
                    // are supported; inherited overrides need a separate parent graph.
                    val seen = mutableSetOf(key)
                    var alias = raw
                    while (alias.startsWith("#")) {
                        val target = alias.drop(1)
                        require(target in textures && seen.add(target)) { "Unbound or cyclic texture alias: $key" }
                        alias = literal(textures[target])
                    }
                    continue
                }
                val domain = raw.substringBefore(':', "minecraft")
                val path = raw.substringAfter(':')
                require(domain == "minecraft" || domain == namespace) { "Foreign texture owner: $raw" }
                require(path.length in 1..240 && path.split('/').all(segment::matches) && !path.endsWith(".png")) {
                    "Unsafe model texture: $raw"
                }
                if (domain != "minecraft") {
                    localSprites += path
                    continue
                }
                val next = atlas.bindings[path]
                val old = next != null
                require(old || path in atlas.targets && raw == "minecraft:$path") {
                    "No unique static stock texture successor: $raw"
                }
                require(legacy == null || old == legacy) { "Mixed source and target stock texture roles" }
                legacy = old
                slots++
                if (next != null) replacements[key] = "minecraft:$next"
            }
            return StockModelTextures(render(source, root, textures, replacements), legacy, slots, localSprites)
        }

        private fun render(
            source: String,
            root: JsonObject,
            textures: JsonObject?,
            replacements: Map<String, String>,
        ): String {
            // A JSON object parser may collapse duplicate keys. Consume every quoted token
            // in tree order, binding edits to the exact direct value span, not its spelling.
            val tokens = quoted.findAll(source).iterator()
            val out = StringBuilder(source.length)
            var offset = 0
            fun consume(expected: String, replacement: String? = null) {
                require(tokens.hasNext()) { "Missing model token" }
                val token = tokens.next()
                require(token.groupValues[1] == expected) { "Duplicate or ambiguous model token" }
                if (replacement != null) {
                    out.append(source, offset, token.range.first).append('"').append(replacement).append('"')
                    offset = token.range.last + 1
                }
            }
            fun visit(value: JsonElement) {
                when (value) {
                    is JsonArray -> value.forEach(::visit)
                    is JsonObject -> for ((name, child) in value) {
                        consume(name)
                        if (value === textures) consume(literal(child), replacements[name]) else visit(child)
                    }
                    is JsonPrimitive -> if (value.isString) consume(value.content) else {
                        val n = value.content
                        require(n == "true" || n == "false" || number.matches(n) && n.toDouble().isFinite()) {
                            "Invalid literal model value"
                        }
                    }
                }
            }
            visit(root)
            require(!tokens.hasNext()) { "Repeated model member" }
            out.append(source, offset, source.length)
            return out.toString()
        }
    }
}

package com.modporter.rules.forge1182to1192

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A value minted by the verified old-symbol and native target registry graph, not a string
 * read directly from a project or an approval switch in command-line arguments.
 */
internal data class RegisteredCenteredJigsawAlias(
    val originalType: String,
    val registeredSameType: String,
    val legacyTerrainKernelVerified: Boolean,
)

internal object LegacyCenteredJigsawData {
    private val configured = Regex("""data/([a-z0-9_.-]+)/worldgen/configured_structure_feature/([a-z0-9_/.-]+)\.json""")
    private val resource = Regex("""([a-z0-9_.-]+):([a-z0-9_/.-]+)""")
    private val rootFields = setOf("type", "config", "biomes", "adapt_noise", "spawn_overrides")
    private val cfgFields = setOf("start_pool", "size")

    sealed interface Outcome {
        data class Move(val source: String, val target: String, val output: String) : Outcome
        data class Hold(val reason: String) : Outcome
        data object Unchanged : Outcome
    }

    fun plan(
        projectRelativeResource: String,
        original: String,
        existingTarget: Boolean,
        witnessed: RegisteredCenteredJigsawAlias?,
    ): Outcome {
        val path = configured.matchEntire(projectRelativeResource) ?: return Outcome.Unchanged
        val outputKey = "${path.groupValues[1]}:${path.groupValues[2]}"
        if (!canonical(outputKey, false) || path.groupValues[2].isEmpty()) {
            return Outcome.Hold("Unsupported native structure resource path")
        }
        if (original.length !in 2..1_000_000) return Outcome.Hold("Unbounded original structure data")
        if (!UniqueJsonKeys(original).valid()) return Outcome.Hold("Ambiguous or unbounded legacy structure JSON keys")
        val raw = runCatching {
            Json.parseToJsonElement(original) as JsonObject
        }.getOrElse { return Outcome.Hold("Malformed native configured structure JSON") }
        val type = str(raw["type"]) ?: return Outcome.Hold("No literal declared legacy structure type")
        if (witnessed == null || type != witnessed.originalType || type != witnessed.registeredSameType || !canonical(type,false))
            return Outcome.Hold("No same-owner native type proof for legacy structure")
        if (raw.keys != rootFields) return Outcome.Hold("Unknown legacy configured structure fields")
        val cfg = raw["config"] as? JsonObject ?: return Outcome.Hold("Missing original jigsaw configuration")
        if (cfg.keys != cfgFields) return Outcome.Hold("Unsupported additional historical jigsaw parameters")
        val pool = str(cfg["start_pool"]) ?: return Outcome.Hold("Unproved native template pool key")
        if (!canonical(pool,false)) return Outcome.Hold("Noncanonical template pool key")
        val size = cfg["size"] as? JsonPrimitive ?: return Outcome.Hold("Missing original jigsaw depth")
        if (size.isString || size.content.length != 1 || size.content.single() !in '0'..'7')
            return Outcome.Hold("Wrong historical native jigsaw depth")
        val biomes = raw["biomes"] ?: return Outcome.Hold("Missing original biome selector")
        if (!(str(biomes)?.let { canonical(it,true) } ?: false) &&
            !(biomes is JsonArray && biomes.all { e -> str(e)?.let { canonical(it,false) } ?: false })) {
            return Outcome.Hold("Unproved original biome holders")
        }
        val spawns = raw["spawn_overrides"] as? JsonObject ?: return Outcome.Hold("Missing native spawn overrides")
        if (spawns.isNotEmpty()) return Outcome.Hold("Native spawn override migration not certified; leaving data intact")
        val adapt = raw["adapt_noise"] as? JsonPrimitive ?: return Outcome.Hold("Missing old terrain adaptation")
        if (adapt.isString || adapt.content !in setOf("true","false")) return Outcome.Hold("Invalid old terrain adaptation")
        if (adapt.content == "true" && !witnessed.legacyTerrainKernelVerified)
            return Outcome.Hold("Old terrain adaptation requires a verified occurrence-scoped native compatibility runtime")
        if (existingTarget) return Outcome.Hold("An existing target structure definition would be overwritten")
        val values = JsonObject(linkedMapOf(
            "type" to JsonPrimitive(type),
            "start_pool" to JsonPrimitive(pool),
            "size" to size,
            "biomes" to biomes,
            "step" to JsonPrimitive("surface_structures"),
            "spawn_overrides" to spawns,
            "terrain_adaptation" to JsonPrimitive(if (adapt.content == "true") "beard_thin" else "none"),
        ))
        return Outcome.Move(projectRelativeResource,
            "data/${path.groupValues[1]}/worldgen/structure/${path.groupValues[2]}.json",
            values.toString() + "\n")
    }

    private fun str(x: JsonElement?): String? = (x as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun canonical(s: String, allowsTag: Boolean): Boolean {
        if (s.startsWith('#') && !allowsTag) return false
        val m = resource.matchEntire(s.removePrefix("#")) ?: return false
        return m.groupValues[1] !in setOf(".","..") && m.groupValues[2].split('/').none { it in setOf("",".","..") }
    }

    // kotlinx.serialization validates syntax; it intentionally permits duplicate fields. Reject
    // duplicates independently using decoded string keys at each actual object node.
    private class UniqueJsonKeys(private val s: String) {
        private var at = 0

        fun valid(): Boolean = runCatching {
            walk(0); ws(); require(at == s.length)
        }.isSuccess

        private fun ws() { while (at < s.length && s[at] in " \t\r\n") at++ }
        private fun claim(c: Char): Boolean {
            ws()
            return if (at < s.length && s[at] == c) { at++; true } else false
        }

        private fun quoted(): String {
            ws()
            val begin = at
            require(claim('"'))
            while (at < s.length) {
                when (s[at++]) {
                    '"' -> return s.substring(begin, at)
                    '\\' -> { require(at < s.length); at++ }
                }
            }
            throw IllegalArgumentException("unterminated JSON key")
        }

        private fun walk(depth: Int) {
            require(depth <= 64)
            ws()
            when (s[at]) {
                '{' -> {
                    at++
                    if (claim('}')) return
                    val names = mutableSetOf<String>()
                    do {
                        val key = (Json.parseToJsonElement(quoted()) as JsonPrimitive).content
                        require(names.add(key) && claim(':'))
                        walk(depth+1)
                    } while (claim(','))
                    require(claim('}'))
                }
                '[' -> {
                    at++
                    if (claim(']')) return
                    do { walk(depth+1) } while (claim(','))
                    require(claim(']'))
                }
                '"' -> quoted()
                else -> {
                    val begin = at
                    while (at < s.length && s[at] !in ",]} \t\r\n") at++
                    require(at > begin)
                }
            }
        }
    }
}

package com.modporter.rules.neoforge1211to2612

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.SourceMask
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable private data class DependencyPins(val target: String, val pins: List<DependencyPin>)
@Serializable private data class RuntimeExclusion(val group: String, val module: String, val reason: String)
@Serializable private data class DependencyPin(val module: String, val coordinate: String, val repository: String, val evidence: String,
    val runtimeExclusions: List<RuntimeExclusion> = emptyList())

/** Versioned upstream pins are data. Explicit verified ModPorter candidates remain a separate local catalog. */
internal class Neo2612Dependencies(target: PlatformCoordinate, candidates: PortCandidateCatalog) {
    private data class Pin(val coordinate: String, val repository: String, val transitive: Boolean = true, val runtimeExclusions: List<RuntimeExclusion> = emptyList())
    private val pins: Map<String, Pin>
    init {
        val document = Json.decodeFromString<DependencyPins>(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/dependencies.json"))
            .bufferedReader().use { it.readText() })
        require(document.target == target.toString())
        require(document.pins.map { it.module }.distinct().size == document.pins.size)
        val upstream = document.pins.associate { pin ->
            require(pin.evidence.startsWith("https://") && pin.repository.startsWith("https://"))
            require(pin.runtimeExclusions.all { it.group.matches(Regex("[A-Za-z0-9_.-]+")) && it.module.matches(Regex("[A-Za-z0-9_.+-]+")) && it.reason.isNotBlank() })
            pin.module to Pin(pin.coordinate, pin.repository, runtimeExclusions = pin.runtimeExclusions)
        }
        val explicit = candidates.verifyFor(target).associate { pin ->
            pin.entry.sourceModule to Pin(pin.entry.coordinate, pin.repository.toUri().toASCIIString(), pin.entry.transitive)
        }
        pins = upstream + explicit
    }
    fun migrate(source: String, dependencyBlocks: List<IntRange>, kotlinDsl: Boolean): String {
        val visible = SourceMask.mask(source, literals = false)
        val code = SourceMask.mask(source)
        val pattern = Regex("""(?m)^[ \t]*(compileOnly|runtimeOnly|localRuntime|implementation|api|compileOnlyApi|modImplementation|modCompileOnly|modRuntimeOnly)\s*\(?\s*(['"])([A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+)\2""")
        val repositories = linkedSetOf<String>()
        var result = source
        for (match in pattern.findAll(visible).toList().asReversed()) {
            val config = requireNotNull(match.groups[1])
            if (!dependencyBlocks.any { match.range.first in it } || code.substring(config.range) != config.value) continue
            val literal = requireNotNull(match.groups[3])
            val pin = pins[literal.value.substringBeforeLast(':')] ?: continue
            if (literal.value == pin.coordinate) continue
            val settings = mutableListOf<String>()
            if (!pin.transitive) settings += "setTransitive(false)"
            if (config.value in setOf("runtimeOnly", "localRuntime", "modRuntimeOnly")) settings += pin.runtimeExclusions.map {
                if (kotlinDsl) "exclude(group = \"${it.group}\", module = \"${it.module}\")"
                else "exclude(group: \"${it.group}\", module: \"${it.module}\")"
            }
            if (settings.isEmpty()) result = result.replaceRange(literal.range, pin.coordinate)
            else {
                val end = source.indexOf('\n', match.range.last + 1).let { if (it == -1) source.length else it }
                val suffix = source.substring(match.range.last + 1, end).trim()
                require(suffix in setOf("", ")", ";", ");")) {
                    "Dependency settings need a complete simple declaration: ${match.value}"
                }
                // Groovy's command notation cannot safely receive a trailing configuration closure.
                // Normalize the complete call, retaining its configuration, indentation and quote style.
                val indent = source.substring(match.range.first, config.range.first)
                val quote = requireNotNull(match.groups[2]).value
                val statement = "$indent${config.value}($quote${pin.coordinate}$quote)"
                result = result.replaceRange(match.range.first until end, "$statement { ${settings.joinToString("; ")} }")
            }
            repositories += pin.repository
        }
        for (repository in repositories) {
            if (result.contains("\"$repository\"") || result.contains("'$repository'")) continue
            result += "\nrepositories { maven { url = uri(\"$repository\") } }\n"
        }
        return result
    }
}

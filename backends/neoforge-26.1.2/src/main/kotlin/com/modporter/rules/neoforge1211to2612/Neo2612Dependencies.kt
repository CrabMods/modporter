package com.modporter.rules.neoforge1211to2612

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.SourceMask
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable private data class DependencyPins(val target: String, val pins: List<DependencyPin>)
@Serializable private data class DependencyPin(val module: String, val coordinate: String, val repository: String, val evidence: String)

/** Versioned upstream pins are data. Explicit verified ModPorter candidates remain a separate local catalog. */
internal class Neo2612Dependencies(target: PlatformCoordinate, candidates: PortCandidateCatalog) {
    private data class Pin(val coordinate: String, val repository: String, val transitive: Boolean = true)
    private val pins: Map<String, Pin>
    init {
        val document = Json.decodeFromString<DependencyPins>(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/dependencies.json"))
            .bufferedReader().use { it.readText() })
        require(document.target == target.toString())
        require(document.pins.map { it.module }.distinct().size == document.pins.size)
        val upstream = document.pins.associate { pin ->
            require(pin.evidence.startsWith("https://") && pin.repository.startsWith("https://"))
            pin.module to Pin(pin.coordinate, pin.repository)
        }
        val explicit = candidates.verifyFor(target).associate { pin ->
            pin.entry.sourceModule to Pin(pin.entry.coordinate, pin.repository.toUri().toASCIIString(), pin.entry.transitive)
        }
        pins = upstream + explicit
    }
    fun migrate(source: String, dependencyBlocks: List<IntRange>): String {
        val visible = SourceMask.mask(source, literals = false)
        val code = SourceMask.mask(source)
        val pattern = Regex("""(?m)^[ \t]*(compileOnly|runtimeOnly|implementation|api|compileOnlyApi|modImplementation|modCompileOnly|modRuntimeOnly)\s*\(?\s*(['"])([A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+)\2""")
        val repositories = linkedSetOf<String>()
        var result = source
        for (match in pattern.findAll(visible).toList().asReversed()) {
            val config = requireNotNull(match.groups[1])
            if (!dependencyBlocks.any { match.range.first in it } || code.substring(config.range) != config.value) continue
            val literal = requireNotNull(match.groups[3])
            val pin = pins[literal.value.substringBeforeLast(':')] ?: continue
            if (literal.value == pin.coordinate) continue
            if (pin.transitive) result = result.replaceRange(literal.range, pin.coordinate)
            else {
                val end = source.indexOf('\n', match.range.last + 1).let { if (it == -1) source.length else it }
                val suffix = source.substring(match.range.last + 1, end).trim()
                require(suffix in setOf("", ")", ";", ");")) {
                    "Non-transitive candidate needs a complete simple dependency statement: ${match.value}"
                }
                val statement = source.substring(match.range.first, end).trimEnd().removeSuffix(";")
                    .replaceRange((literal.range.first - match.range.first)..(literal.range.last - match.range.first), pin.coordinate)
                result = result.replaceRange(match.range.first until end, "$statement { setTransitive(false) }")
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

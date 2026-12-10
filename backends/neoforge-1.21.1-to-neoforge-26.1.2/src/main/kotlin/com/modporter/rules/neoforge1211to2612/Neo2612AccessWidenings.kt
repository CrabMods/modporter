package com.modporter.rules.neoforge1211to2612

import java.nio.file.Path

/**
 * Access transformer entries that a typed Java contract needs because a platform member the project uses kept its
 * name and descriptor but lost access in 26.1.2 (for example `MinecraftServer#pollTask()Z`, public in 1.21.1 and
 * protected in 26.1.2). Widening access changes no behavior of the member: the call binds the same declaration
 * with the same dispatch. The API pass records them per module; the access transformer pass appends the ones the
 * module's access transformer file does not already contain, or fails closed when the module declares none (adding a
 * file needs loader and build declarations no contract here proves).
 */
class Neo2612AccessWidenings {
    /** One entry: the access transformer line and the source use that needs it. */
    data class Entry(val line: String, val reason: String)

    private val entries = linkedMapOf<Path, LinkedHashMap<String, Entry>>()

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    fun record(project: Path, entry: Entry) {
        entries.getOrPut(key(project)) { linkedMapOf() }.putIfAbsent(entry.line, entry)
    }

    fun entries(project: Path): List<Entry> = entries[key(project)]?.values?.toList().orEmpty()

    fun reset(project: Path) { entries.remove(key(project)) }

    companion object {
        /** [text] with every entry of [needed] that it does not already declare (ignoring comments and spacing) appended. */
        fun append(text: String, needed: List<Entry>): String {
            val declared = text.lines().map { it.substringBefore('#').trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }.toSet()
            val missing = needed.filter { it.line.replace(Regex("\\s+"), " ") !in declared }
            if (missing.isEmpty()) return text
            val newline = if (text.contains("\r\n")) "\r\n" else "\n"
            val separator = if (text.isEmpty() || text.endsWith(newline)) "" else newline
            return text + separator + missing.joinToString("") { "${it.line} # ModPorter 26.1.2: ${it.reason}$newline" }
        }
    }
}

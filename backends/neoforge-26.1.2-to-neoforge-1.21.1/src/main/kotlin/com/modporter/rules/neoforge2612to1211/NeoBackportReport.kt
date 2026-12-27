package com.modporter.rules.neoforge2612to1211

import com.modporter.core.pipeline.PassResult
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** The engine serializes PassResult verbatim. Keep local traces out of both report formats. */
internal object NeoBackportReport {
    private val absolute = Regex("""(?i)file:/+|[a-z]:[/\\]|\\\\|(?<![\w.])/(?!/)|(?:^|[/\\])\.\.[/\\]""")
    private val sensitive = Regex("""(?i)(?:password|secret|token|api[_-]?key|authorization|org\.gradle\.java\.home)\s*[:=]""")

    fun message(text: String): String {
        if (text.isBlank()) return text
        val line = text.lineSequence().first().trim()
        if (absolute.containsMatchIn(line) || sensitive.containsMatchIn(line)) return "Unsafe diagnostic omitted"
        return line.replace('\\', '/').take(320).ifBlank { "No diagnostic available" }
    }

    fun project(root: Path, result: PassResult): PassResult {
        fun relative(file: Path): Path {
            val path = if (file.isAbsolute) root.toAbsolutePath().normalize().relativize(file.normalize()) else file.normalize()
            require(!path.startsWith("..") && !path.isAbsolute) { "Unowned report path" }
            return Path.of(path.invariantSeparatorsPathString)
        }
        return result.copy(
            changes = result.changes.map {
                it.copy(file = relative(it.file), description = message(it.description),
                    before = message(it.before), after = message(it.after))
            },
            errors = result.errors.map(::message),
            skipped = result.skipped.map(::message),
            notes = result.notes.map { it.copy(text = message(it.text)) },
            refusals = result.refusals.map { it.copy(file = relative(it.file), reason = message(it.reason)) },
            fallbacks = result.fallbacks.map { it.copy(file = relative(it.file), reason = message(it.reason)) }
        )
    }
}

internal fun PassResult.report(project: Path, staging: NeoBackportStagingBuffer? = null): PassResult {
    val safe = NeoBackportReport.project(project, this)
    return staging?.defer(safe) ?: safe
}

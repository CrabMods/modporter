package com.modporter.rules.fabric1211toneoforge1211

import com.modporter.core.pipeline.PassResult
import java.nio.file.Path

/** Project reporting is independent of where the checkout, SDK or report directory lives. */
internal object Fabric1211Reports {
    private val host = Regex("""(?i)(?:[a-z]:[\\/]|\\\\|file:/|(?<![\w./])/(?!/))""")
    private val secret = Regex("""(?i)(password|secret|credential|access[_-]?token|api[_-]?key|token)\s*["']?\s*[:=]""")

    fun relative(root: Path, result: PassResult): PassResult {
        fun file(path: Path): Path {
            val absolute = root.resolve(path).normalize()
            owned(absolute.startsWith(root), "Report location is outside the project")
            return root.relativize(absolute)
        }
        fun text(value: String): String {
            val line = value.substringBefore('\n').substringBefore('\r')
            val sensitive = listOfNotNull(host.find(line), secret.find(line)).minOfOrNull { it.range.first }
            return (if (sensitive == null) line else line.take(sensitive) + "[redacted]").take(320)
        }
        return result.copy(
            changes = result.changes.map {
                it.copy(file = file(it.file), description = text(it.description), before = text(it.before), after = text(it.after))
            },
            refusals = result.refusals.map { it.copy(file = file(it.file), reason = text(it.reason)) },
            fallbacks = result.fallbacks.map { it.copy(file = file(it.file), reason = text(it.reason)) },
            errors = result.errors.map(::text),
            skipped = result.skipped.map(::text),
            notes = result.notes.map { it.copy(section = text(it.section), text = text(it.text)) },
        )
    }
}

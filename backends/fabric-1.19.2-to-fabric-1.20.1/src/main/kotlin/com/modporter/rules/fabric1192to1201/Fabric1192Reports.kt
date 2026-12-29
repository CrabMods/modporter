package com.modporter.rules.fabric1192to1201

import com.modporter.core.pipeline.PassResult
import java.nio.file.Path

// Scrub before dispatch to either report writer or the pipeline's diagnostic logger.
// Drop the entire untrusted excerpt, including path components containing spaces.
private val hostLocation = Regex("""(?i)(?:[a-z]:[\\/]|\\\\|file:/|(?<![\w./-])/(?![/*])|(?<!:)//[^/\s]|~/|%(?:USERPROFILE|APPDATA)%|\$\{?HOME\b)""")
private val secret = Regex("""(?i)(?:password|passwd|token|secret|api[_-]?key|credentials?|org\.gradle\.java\.home)\s*[:=]""")

private fun safeText(value: String): String {
    if (hostLocation.containsMatchIn(value) || secret.containsMatchIn(value)) {
        val code = value.takeWhile { it != ']' }
        return if (code.startsWith('[') && code.drop(1).all { it.isUpperCase() || it == '_' }) {
            "$code] [private detail omitted]"
        } else "[private detail omitted]"
    }
    return value.take(512)
}

internal fun PassResult.forReport(project: Path): PassResult {
    val root = project.toAbsolutePath().normalize()
    fun relative(path: Path): Path {
        val local = if (path.isAbsolute) {
            if (!path.startsWith(root)) return Path.of("external")
            root.relativize(path)
        } else path
        val text = local.normalize().toString().replace('\\', '/')
        return if (text.startsWith("..") || hostLocation.containsMatchIn(text)) Path.of("external")
        else Path.of(text.ifBlank { "." })
    }
    return copy(
        changes = changes.map {
            it.copy(file = relative(it.file), description = safeText(it.description),
                before = safeText(it.before), after = safeText(it.after))
        },
        notes = notes.map { it.copy(section = safeText(it.section), text = safeText(it.text)) },
        errors = errors.map(::safeText),
        skipped = skipped.map(::safeText),
        refusals = refusals.map { it.copy(file = relative(it.file), reason = safeText(it.reason)) },
        fallbacks = fallbacks.map { it.copy(file = relative(it.file), reason = safeText(it.reason)) },
    )
}

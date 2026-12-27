package com.modporter.core.pipeline

import java.nio.file.Path

/** Report inputs can have a different path syntax from the reporting host. */
object ReportPaths {
    private val absolute = Regex("""(?i)(?:\bfile:/{1,3}|\b[a-z]:[\\/]|\\\\|(?<![\w./])/(?![ \t\r\n])|(?<![\w.])\\(?![ \t\r\n]))[^\r\n\x60"'<>|]*""")
    private val url = Regex("""https?://[^\s\x60"'<>|]+""")

    fun text(value: String): String = value.lineSequence().joinToString("\n") { line ->
        // Protect URLs from Unix-root recognition without hiding a later host path.
        val safe = StringBuilder()
        var offset = 0
        for (link in url.findAll(line)) {
            safe.append(absolute.replace(line.substring(offset, link.range.first), "<path>"))
            safe.append(link.value)
            offset = link.range.last + 1
        }
        safe.append(absolute.replace(line.substring(offset), "<path>")).toString()
    }

    fun file(path: Path): String {
        val value = path.toString().replace('\\', '/')
        if (!value.startsWith('/') && !Regex("""^[A-Za-z]:""").containsMatchIn(value)) return text(value)
        val source = value.lastIndexOf("/src/")
        return if (source >= 0) value.substring(source + 1) else {
            val leaf = value.substringAfterLast('/')
            if ('.' in leaf) leaf else "<project>"
        }
    }
}

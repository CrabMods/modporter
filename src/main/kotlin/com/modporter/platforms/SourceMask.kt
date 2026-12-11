package com.modporter.platforms

/** Lexical masking for static detection; build scripts are never evaluated. */
object SourceMask {
    private val unappliedPlugin = Regex(
        """\bid\s*\(?\s*(['"])[^'"\r\n]+\1\s*\)?(?:\s*version\s*\(?\s*(['"])[^'"\r\n]+\2\s*\)?)?\s*apply\s*\(?\s*false\b\s*\)?"""
    )

    /** Retain loader dependencies and applied plugins when a root declares shared plugin versions. */
    fun appliedBuildCode(source: String): String {
        val code = mask(source, literals = false)
        val identifiers = mask(source)
        val active = StringBuilder(code)
        for (declaration in unappliedPlugin.findAll(code)) {
            if (!identifiers.startsWith("id", declaration.range.first)) continue
            for (index in declaration.range) {
                if (active[index] != '\n' && active[index] != '\r') active.setCharAt(index, ' ')
            }
        }
        return active.toString()
    }

    fun mask(source: String, literals: Boolean = true): String {
        val out = StringBuilder(source.length)
        var i = 0
        fun appendUntil(end: Int, hidden: Boolean) {
            while (i < end) {
                val ch = source[i++]
                out.append(if (hidden && ch != '\n' && ch != '\r') ' ' else ch)
            }
        }
        while (i < source.length) {
            when {
                source.startsWith("//", i) -> {
                    val end = source.indexOf('\n', i).let { if (it < 0) source.length else it }
                    appendUntil(end, true)
                }
                source.startsWith("/*", i) -> {
                    val end = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
                    appendUntil(end, true)
                }
                source[i] == '"' || source[i] == '\'' -> {
                    val quote = source[i]
                    val triple = source.startsWith("$quote$quote$quote", i)
                    val width = if (triple) 3 else 1
                    appendUntil(i + width, literals)
                    while (i < source.length) {
                        if (!triple && source[i] == '\\') {
                            appendUntil(minOf(i + 2, source.length), literals)
                        } else if (source.startsWith(quote.toString().repeat(width), i)) {
                            appendUntil(i + width, literals)
                            break
                        } else appendUntil(i + 1, literals)
                    }
                }
                else -> out.append(source[i++])
            }
        }
        return out.toString()
    }
}

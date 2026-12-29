package com.modporter.report

import java.nio.file.Path

/** A reporting view only. Keep private project paths for I/O and ownership checks. */
fun publicPath(relative: Path): Path {
    if (relative.isAbsolute || relative.normalize() != relative || relative.any { it.toString() == ".." }) {
        return Path.of(".")
    }
    if (relative.toString().isEmpty() || relative == Path.of(".")) return Path.of(".")
    return Path.of(relative.joinToString("/") { part ->
        val name = part.toString()
        if (name.all { it.isLetterOrDigit() || it in "_.+-" }) name else "[redacted]"
    })
}

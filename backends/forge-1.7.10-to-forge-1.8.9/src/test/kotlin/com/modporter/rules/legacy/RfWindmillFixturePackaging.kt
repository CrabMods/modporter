package com.modporter.rules.legacy

import com.modporter.platforms.SourceMask

internal object RfWindmillFixturePackaging {
    private val jarBlock = Regex("""\bjar[ \t]*\{""")

    internal fun rfApiOutput(source: String): String {
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        val block = """
            jar {
                from(sourceSets.api.output)
                from("src/api/java/buildcraft/LICENSE") {
                    into("buildcraft")
                }
            }
        """.trimIndent().replace("\n", newline)
        if (source.endsWith(newline + block + newline) &&
            jarBlock.findAll(SourceMask.mask(source)).count() == 1) return source
        require(!jarBlock.containsMatchIn(SourceMask.mask(source))) { "Unrecognized RF jar layout" }
        return source + newline + block + newline
    }
}

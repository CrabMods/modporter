package com.modporter.rules.forge1165to1182

import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/** One comparator per invocation. Do not share a mutable scratch buffer between passes. */
internal class Forge1165StrictSourceComparison {
    private val chars = CharArray(8192)

    /** Compare all decoded UTF-16 code units; never normalize newline or Unicode sequences. */
    fun matches(path: Path, expected: String, byteLimit: Int): Boolean {
        require(byteLimit in 0 until Int.MAX_VALUE)
        return Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { physical ->
            val bounded = Bounded(physical, byteLimit)
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val reader = InputStreamReader(bounded, decoder)
            var offset = 0
            var same = true
            try {
                while (true) {
                    val n = reader.read(chars)
                    if (n < 0) break
                    if (same && (n > expected.length - offset ||
                            !expected.regionMatchesChars(offset, chars, n))) same = false
                    offset += n
                }
            } catch (invalid: CharacterCodingException) {
                // The initial reader checked the byte cap before strict decoding. Drain
                // the bounded input even after a decoder failure to preserve that ordering.
                val drain = ByteArray(8192)
                while (bounded.read(drain) >= 0) { /* only the remaining physical bytes */ }
                throw invalid
            }
            same && offset == expected.length
        }
    }

    private fun String.regionMatchesChars(start: Int, values: CharArray, count: Int): Boolean {
        for (i in 0 until count) if (this[start + i] != values[i]) return false
        return true
    }

    private class Bounded(private val physical: InputStream, private val limit: Int) : InputStream() {
        private var count = 0

        override fun read(): Int = physical.read().also { if (it >= 0) consume(1) }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            physical.read(buffer, offset, minOf(length, limit + 1 - count))
                .also { if (it > 0) consume(it) }

        private fun consume(size: Int) {
            count += size
            require(count <= limit) { "Physical source input exceeds byte limit" }
        }
    }
}

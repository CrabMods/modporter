package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Old id, name and registration facts are fixed. The set of labels may vary by phase. */
internal data class Forge189BiomeRegistryInputs(val paths: List<Path>, val pins: String) {
    companion object {
        const val role = "forge189-biome-dictionary-phases/1"
        private const val early = "61f5aa265bb60c832cab518316112c8d7b7beaf0a9f99357c50531569654caf4"
        private const val late = "0a1a21b692a3ec7b7e0bc8ee44c87e585ea6d9e40b3430dea259b7aa49cd7bce"
        private const val limit = 65536

        fun read(entries: List<String>): Forge189BiomeRegistryInputs {
            require(entries.size == 4) { "Need four original phase observations" }
            val paths = entries.map { Path.of(it) }
            val digests = paths.mapIndexed { stage, path ->
                require(path.isAbsolute && path.normalize() == path && path.toRealPath() == path &&
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) <= limit) {
                    "Noncanonical biome observation"
                }
                val data = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
                require(data.size <= limit && data.all { it.toInt() in 0..127 } && data.lastOrNull() == 10.toByte()) {
                    "Expected bounded ASCII biome observations with LF termination"
                }
                val lines = data.toString(Charsets.US_ASCII).dropLast(1).split('\n')
                val tags = lines.first().split('\t').drop(1)
                require(lines.size == 62 && tags.size == 31) { "Not a stock identity table" }
                val identity = StringBuilder().append(lines.first()).append('\n')
                for (line in lines.drop(1)) {
                    val row = line.split('\t')
                    require(row.size in 3..33) { "Invalid biome row" }
                    val missing = row.size == 3 && row[2] == "?"
                    if (!missing) {
                        var ordinal = -1
                        for (token in row.drop(2)) {
                            val current = tags.indexOf(token)
                            require(current > ordinal) { "Unknown, repeated or out-of-order 2318 type" }
                            ordinal = current
                        }
                    }
                    identity.append(row[0]).append('\t').append(row[1]).append('\t')
                        .append(if (missing) '?' else '+').append('\n')
                }
                require(ForgeObservedJavaInventory.sha256(identity.toString().toByteArray(Charsets.US_ASCII)) ==
                    if (stage < 2) early else late) { "Unexpected source id, name, type ordering or registration phase" }
                ForgeObservedJavaInventory.sha256(data)
            }
            return Forge189BiomeRegistryInputs(paths, digests.joinToString(":"))
        }
    }
}

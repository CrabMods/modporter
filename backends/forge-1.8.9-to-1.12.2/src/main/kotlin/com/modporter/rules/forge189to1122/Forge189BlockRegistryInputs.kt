package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Locale

/**
 * The four external observations are data, never Java inputs, URLs or authority
 * to select a different runtime. Bind the data by content on every revalidation.
 */
internal data class Forge189BlockRegistryInputs(val paths: List<Path>, val pair: String) {
    companion object {
        const val role = "forge189-block-id-phases/1"
        private const val stock = "71cbc9b73fc37b2a28e1fd74476a8b45646793c26c60a55fa236a87af97f55e3"
        private const val limit = 1048576
        private val resource = Regex("[a-z0-9_.-]+:[A-Za-z0-9_./-]+")
        private val number = Regex("0|[1-9][0-9]{0,3}")

        fun read(locations: List<String>): Forge189BlockRegistryInputs {
            require(locations.size == 4) { "Require pre-init, init, post-init and available block observations" }
            val paths = locations.map { Path.of(it) }
            val digests = paths.map { path ->
                require(path.isAbsolute && path.normalize() == path && path.toRealPath() == path &&
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) <= limit) {
                    "Noncanonical block observation"
                }
                val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
                require(bytes.size <= limit && bytes.all { it.toInt() in 0..127 } && bytes.lastOrNull() == 10.toByte()) {
                    "Expected bounded ASCII block observations with LF termination"
                }
                val header = StringBuilder()
                val names = mutableSetOf<String>()
                val target = mutableSetOf<String>()
                val aliases = mutableMapOf<String, String>()
                var previous = -1
                var lastAlias = ""
                fun key(text: String) = text.length <= 512 && resource.matches(text)
                for (line in bytes.toString(Charsets.US_ASCII).dropLast(1).split('\n')) {
                    val fields = line.split('\t')
                    if (fields.size == 3 && fields[0] == "alias") {
                        val from = fields[1]
                        val to = fields[2]
                        require(key(from) && key(to) && from > lastAlias && from !in names) {
                            "Invalid legacy block alias"
                        }
                        lastAlias = from
                        aliases[from] = to
                        continue
                    }
                    require(aliases.isEmpty() && fields.size == 2 && number.matches(fields[0]) && key(fields[1])) {
                        "Invalid block id or unsupported registry mutation"
                    }
                    val id = fields[0].toInt()
                    val name = fields[1]
                    require(id > previous && id <= 4095 && names.add(name) && target.add(name.lowercase(Locale.ROOT))) {
                        "Duplicate or unordered id, duplicate key or colliding target path"
                    }
                    previous = id
                    if (id < 198) header.append(line).append('\n')
                }
                require(ForgeObservedJavaInventory.sha256(header.toString().toByteArray()) == stock) {
                    "Legacy stock block registry is not the verified 2318 prefix"
                }
                for (from in aliases.keys) {
                    var current = from
                    val seen = mutableSetOf<String>()
                    while (current !in names) {
                        require(seen.size < 128 && seen.add(current)) { "Cycle or excessive alias depth" }
                        current = requireNotNull(aliases[current]) { "Missing canonical legacy alias target" }
                    }
                    names.add(from)
                }
                ForgeObservedJavaInventory.sha256(bytes)
            }
            require(digests.drop(1).distinct().size == 1) { "Block ids changed after initialization" }
            return Forge189BlockRegistryInputs(paths, digests[0] + ":" + digests[1])
        }
    }
}

package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

/**
 * Recover Minecraft's stock sprite identity from the two clients and Mojang's optional
 * Programmer Art pack, without guessing a renamed resource by spelling. Only a single
 * old static PNG with a single byte-identical successor can establish a pair. Both the
 * target's default pack and its Programmer Art overlay must actually contain that path.
 * The shipped files remain references; no art is copied into the project.
 */
internal class StockTextureAtlas private constructor(
    val bindings: Map<String, String>,
    val parents: Set<String>,
) {
    val targets = bindings.values.toSet()

    companion object {
        private const val TEXTURES = "assets/minecraft/textures/"
        private const val MODELS = "assets/minecraft/models/"
        private const val ART_SHA = "100128a1c336b37e884241f5411e1677c99512db877fc1c11b9a225bea7c1dc9"

        fun verify(clients: StockClientArchives, setting: String?): Triple<Path, Path, Path> {
            val (old, target) = clients.verify()
            val art = clients.checked(setting, ART_SHA, "Mojang 1.16.5 Programmer Art pack")
            return Triple(old, target, art)
        }

        fun load(clients: StockClientArchives, setting: String?): StockTextureAtlas {
            val (before, after, art) = verify(clients, setting)
            ZipFile(before.toFile()).use { old ->
                ZipFile(after.toFile()).use { next ->
                    ZipFile(art.toFile()).use { overlay ->
                        return index(old, next, overlay)
                    }
                }
            }
        }

        private fun fingerprints(archive: ZipFile, folder: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            val prefix = TEXTURES + folder
            val sha = MessageDigest.getInstance("SHA-256")
            for (entry in archive.entries().asSequence()) {
                val name = entry.name
                if (!name.startsWith(prefix) || !name.endsWith(".png")) continue
                require(entry.size in 1L..65536L) { "Unexpected stock sprite size: $name" }
                val data = archive.getInputStream(entry).use { it.readNBytes(65537) }
                require(entry.size == data.size.toLong() &&
                    result.put(name, HexFormat.of().formatHex(sha.digest(data))) == null) {
                    "Truncated or duplicate stock sprite: $name"
                }
            }
            return result
        }

        private fun index(old: ZipFile, next: ZipFile, overlay: ZipFile): StockTextureAtlas {
            val original = fingerprints(old, "blocks/")
            val stock = fingerprints(next, "block/")
            val art = fingerprints(overlay, "block/")
            val oldIds = original.entries.groupBy({ it.value }, { it.key })
            val newIds = (stock + art).entries.groupBy({ it.value }, { it.key })
            val bindings = linkedMapOf<String, String>()
            for ((digest, files) in oldIds) {
                // Include animated/metadata-bearing files in the uniqueness check
                // before excluding them; a duplicate is not a unique identity.
                val from = files.singleOrNull() ?: continue
                val to = newIds[digest]?.singleOrNull() ?: continue
                if (to !in stock || to !in art || old.getEntry(to) != null ||
                    next.getEntry(from) != null || overlay.getEntry(from) != null ||
                    old.getEntry("$from.mcmeta") != null || next.getEntry("$to.mcmeta") != null ||
                    overlay.getEntry("$to.mcmeta") != null) continue
                bindings[from.removePrefix(TEXTURES).removeSuffix(".png")] =
                    to.removePrefix(TEXTURES).removeSuffix(".png")
            }
            val parents = old.entries().asSequence().map { it.name }
                .filter { it.startsWith(MODELS + "block/") && it.endsWith(".json") && next.getEntry(it) != null }
                .map { it.removePrefix(MODELS).removeSuffix(".json") }.toSet()
            require(bindings.isNotEmpty() && bindings.values.toSet().size == bindings.size) {
                "Unexpected stock texture identity graph"
            }
            return StockTextureAtlas(bindings, parents)
        }
    }
}

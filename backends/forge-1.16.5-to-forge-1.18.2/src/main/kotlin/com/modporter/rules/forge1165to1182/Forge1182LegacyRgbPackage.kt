package com.modporter.rules.forge1165to1182

import kotlinx.serialization.json.Json
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest
import java.util.HexFormat

/** Verifies the source resource layout; a custom Gradle build still needs output validation. */
internal class Forge1182LegacyRgbPackage private constructor(
    private val resources: Path, val archive: Path,
) {
    fun revalidate() {
        require(resources.toRealPath() == resources &&
            Files.isRegularFile(archive, NOFOLLOW_LINKS) && archive.toRealPath() == archive) {
            "Missing physical pinned shared RGB runtime in the prepared resources"
        }
        val metadata = resources.resolve(metadataPath)
        require(Files.isRegularFile(metadata, NOFOLLOW_LINKS) && metadata.toRealPath() == metadata) {
            "Missing physical Forge Jar-in-Jar metadata for the RGB runtime"
        }
        Files.newInputStream(metadata, READ, NOFOLLOW_LINKS).use { input ->
            val bytes = input.readNBytes(4097)
            // Exact accepted keys and values contain no colons; this also rejects duplicate keys.
            require(bytes.size <= 4096 && bytes.count { it == ':'.code.toByte() } == 9 &&
                Json.parseToJsonElement(Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()) == expected) {
                "Expected exactly one pinned, reobfuscated Forge Jar-in-Jar RGB entry"
            }
        }
        Files.newInputStream(archive, READ, NOFOLLOW_LINKS).use(::checkArchive)
        require(!Files.exists(resources.resolve("com/modporter/runtime/forge1182/tcon"), NOFOLLOW_LINKS) &&
            !Files.exists(resources.resolve("modporter_legacy_tcon_rgb_1182.mixins.json"), NOFOLLOW_LINKS)) {
            "Shared RGB runtime cannot also be copied into the consumer"
        }
    }

    companion object {
        private const val metadataPath = "META-INF/jarjar/metadata.json"
        private const val runtimePath = "META-INF/jarjar/legacy-tcon-rgb-forge1182-1.0.0.jar"
        private const val releaseSha = "61db2f617347c2ba73e1d8c586fde726284921c5941f849cd758f5e6c3464ead"
        private val expected = Json.parseToJsonElement(
            """{"jars":[{"identifier":{"group":"com.modporter.compat","artifact":"legacy-tcon-rgb-forge1182"},"version":{"range":"[1.0.0]","artifactVersion":"1.0.0"},"path":"$runtimePath","isObfuscated":true}]}"""
        )

        fun open(resources: Path) = Forge1182LegacyRgbPackage(resources, resources.resolve(runtimePath)).also { it.revalidate() }

        private fun checkArchive(input: InputStream) {
            val bytes = input.readNBytes(128 * 1024 + 1)
            require(bytes.size <= 128 * 1024 &&
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) == releaseSha) {
                "Shared RGB runtime bytes do not match the independently tested SRG release"
            }
        }
    }
}

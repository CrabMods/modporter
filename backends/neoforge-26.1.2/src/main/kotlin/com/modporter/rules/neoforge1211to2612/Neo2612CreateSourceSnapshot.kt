package com.modporter.rules.neoforge1211to2612

import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

/** Bind source-specific 1.21.1 Create contracts to the audited production Java sources. */
internal class Neo2612CreateSourceSnapshot {
    private var checked: Pair<Path, Boolean>? = null

    fun matches(project: Path): Boolean {
        val root = project.toAbsolutePath().normalize()
        return checked?.takeIf { it.first == root }?.second ?: sourceMatches(root).also { checked = root to it }
    }

    private fun sourceMatches(project: Path): Boolean = runCatching {
        val src = project.resolve("src")
        val source = src.resolve("main/java")
        if (!Files.isDirectory(source)) return@runCatching false
        if (Files.list(src).use { sets -> sets.anyMatch { it.fileName.toString() != "main" && Files.isDirectory(it.resolve("java")) } }) {
            return@runCatching false
        }
        val rawFiles = Files.walk(source).use { tree -> tree.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }.toList() }
        if (rawFiles.size != SOURCE_FILES) return@runCatching false
        val files = rawFiles.sortedBy { source.relativize(it).toString().replace('\\', '/') }
        val digest = MessageDigest.getInstance("SHA-256")
        val fileDigest = MessageDigest.getInstance("SHA-256")
        for (file in files) {
            digest.update(source.relativize(file).toString().replace('\\', '/').toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            digest.update(fileDigest.digest(Files.readAllBytes(file)))
        }
        HexFormat.of().formatHex(digest.digest()) == SOURCE_SHA256
    }.getOrDefault(false)

    companion object {
        const val PONDER_MODULE = "net.createmod.ponder:ponder-neoforge"
        const val TARGET_PONDER = "$PONDER_MODULE:1.0.52+mc26.1.2"
        const val TARGET_CATNIP = "net.createmod.catnip:catnip-neoforge:1.0.52+mc26.1.2"

        fun matchesSourcePonderClass(modules: List<ResolvedSourceModule>, owner: String, sha256: String): Boolean =
            matchesSourceClass(modules, PONDER_MODULE, "1.0.87+mc1.21.1", owner, sha256)

        fun matchesSourceClass(modules: List<ResolvedSourceModule>, key: String, version: String, owner: String, sha256: String): Boolean {
            val matches = modules.filter { it.key == key }
            val jar = matches.map { it.file }.distinct().singleOrNull() ?: return false
            if (matches.any { it.version != version }) return false
            return runCatching {
                ZipFile(jar.toFile()).use { artifact ->
                    val entry = artifact.getEntry(owner.replace('.', '/') + ".class") ?: return@use false
                    val data = artifact.getInputStream(entry).use { it.readAllBytes() }
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)) == sha256
                }
            }.getOrDefault(false)
        }

        private const val SOURCE_FILES = 2052
        // Sorted relative Java paths, followed by a zero byte and each file's SHA-256 bytes.
        private const val SOURCE_SHA256 = "2e81ab53643e7c745ec1965758454a741542276fdbe6d2c5e89a84cf64a0eb26"
    }
}

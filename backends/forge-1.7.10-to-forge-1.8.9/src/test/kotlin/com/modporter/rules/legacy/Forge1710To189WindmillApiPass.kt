package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** Migrate RF Windmills' embedded APIs from explicit, fingerprinted 1.8.9 sources. */
internal class Forge1710To189WindmillApiPass(
    private val inputs: Path?,
    private val pins: List<Pin> = loadPins()
) : ProjectScopedPass {
    override val name = "RF Windmills pinned embedded API migration"
    override val order = 105
    internal data class Pin(val path: String, val old: String, val target: String)

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!Files.exists(project.resolve("src/main/java/com/piepenguin/rfwindmill/RFWindmill.java"))) {
            return PassResult(name, emptyList())
        }
        val errors = mutableListOf<String>()
        val changes = mutableListOf<Change>()
        val writes = mutableMapOf<Path, ByteArray>()
        for ((path, old, target) in pins) {
            val relative = Path.of("src/api/java").resolve(path)
            val file = project.resolve(relative)
            try {
                val actual = sha256(pinnedRead(project, file))
                if (actual == target) continue
                require(actual == old) { "original API SHA-256 does not match checked RF Windmills 0.7c" }
                val input = requireNotNull(inputs) { "supply pinned 1.8.9 API sources using --legacy-api-inputs" }
                val replacement = pinnedRead(input, input.resolve(path))
                require(sha256(replacement) == target) { "target API SHA-256 mismatch" }
                changes += Change(relative, 1, "Replace pinned embedded API source", old, target,
                    Confidence.HIGH, "forge1710-forge189-rf-embedded-apis")
                writes[file] = replacement
            } catch (e: IOException) {
                errors += "$relative: ${e.message}"
            } catch (e: IllegalArgumentException) {
                errors += "$relative: ${e.message}"
            }
        }
        if (apply && errors.isEmpty()) writes.forEach { (file, bytes) -> Files.write(file, bytes) }
        return PassResult(name, if (apply && errors.isNotEmpty()) emptyList() else changes, errors)
    }

    companion object {
        /** RF's original release provided these API classes even in the no-TE configuration. */
        internal fun verifyTargetPackagingTree(project: Path) {
            val api = project.resolve("src/api/java")
            val pins = loadPins().associate { it.path to it.target } + mapOf(
                "buildcraft/LICENSE" to "1ad9fa058678196bfd211a44bbc64296e26aa69a2c160e394800e8a57b2aca26",
                "buildcraft/api/tools/IToolPipette.java" to "122bbd87c253a1a4e5f38eda46f86c4981b9471af1c8596c200426f2867375cc",
                "buildcraft/api/tools/package-info.java" to "83fa3fa105455b0f9c9fb4b30a18ab9e9cf9773fc5b931bd187098d29757205b"
            )
            Files.walk(api).use { paths ->
                val entries = paths.filter { Files.isSymbolicLink(it) || !Files.isDirectory(it) }
                    .map { api.relativize(it).toString().replace(java.io.File.separatorChar, '/') }
                    .toList().toSet()
                require(entries == pins.keys) { "RF embedded API runtime packaging tree differs from exact pins" }
            }
            for ((relative, target) in pins) {
                val bytes = pinnedRead(project, api.resolve(relative))
                val hash = sha256(bytes)
                // The earlier FML relocation pass writes the same publisher file with one import changed.
                val relocatedPackageInfo = relative == "buildcraft/api/tools/package-info.java" &&
                    hash == "7561a74987dfb83e0edb93658da5d48cda716ee854df1ad7fc5b562692349e8d"
                require(hash == target || relocatedPackageInfo) { "RF embedded API packaging source differs: $relative" }
            }
        }

        private const val maxBytes = 1024 * 1024

        private fun pinnedRead(root: Path, file: Path): ByteArray {
            val resolved = file.toRealPath()
            require(resolved.startsWith(root.toRealPath()) && !Files.isSymbolicLink(file) && Files.isRegularFile(resolved)) {
                "not a regular file in the designated API tree"
            }
            return Files.newInputStream(resolved).use { it.readNBytes(maxBytes + 1) }.also {
                require(it.size <= maxBytes) { "pinned API file exceeds the size limit" }
            }
        }

        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

        private fun loadPins(): List<Pin> = requireNotNull(
            Forge1710To189WindmillApiPass::class.java.getResourceAsStream("/routes/legacy/rfwindmill-189-api-pins.tsv")
        ).bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith('#') }.map {
                val parts = it.split('\t')
                require(parts.size == 3)
                val (path, old, target) = parts
                require(path.matches(Regex("(cofh|buildcraft)/api/[a-zA-Z0-9/_-]+\\.java")))
                require(old.matches(Regex("[a-f0-9]{64}")) && target.matches(Regex("[a-f0-9]{64}")))
                Pin(path, old, target)
            }.toList().also { require(it.size == 13 && it.map(Pin::path).distinct().size == it.size) }
        }
    }
}

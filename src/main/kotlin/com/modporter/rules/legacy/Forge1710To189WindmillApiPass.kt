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

    private companion object {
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

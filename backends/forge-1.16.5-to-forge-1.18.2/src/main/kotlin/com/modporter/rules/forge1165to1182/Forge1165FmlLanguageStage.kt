package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Plan the existing language rule, but let the FML outcome gate publish both roles.
 * No optimistic changes are reported before the Java cohort has passed attribution.
 */
internal class Forge1165FmlLanguageStage(private val resources: Pass) : Pass by resources {
    internal var pending: Pending? = null
        private set

    override fun analyze(projectDir: Path) = prepare(projectDir)
    override fun apply(projectDir: Path) = prepare(projectDir)
    // The FML inventory is the single project scope, including on early abort.
    fun finishProject(projectDir: Path) {
        pending = null
        if (resources is ProjectScopedPass) resources.finishProject(projectDir)
    }

    private fun prepare(projectDir: Path): PassResult {
        pending = null
        return try {
            val result = resources.analyze(projectDir)
            if (result.changes.isEmpty() || result.errorCount != 0 || result.skipped.isNotEmpty()) return result
            val metadata = result.changes.single()
            require(metadata.file == projectDir.resolve("src/main/resources/pack.mcmeta"))
            val language = inventory(projectDir, metadata.file, emptySet())
            require(resources.analyze(projectDir) == result) { "Language plan changed during FML preparation" }
            pending = Pending(projectDir, metadata, language)
            result.copy(changes = emptyList(), notes = result.notes + ReportNote(
                "FML publication", "The language metadata change is deferred to the joint Java and resource outcome."
            ))
        } catch (e: Exception) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Cannot bind language inputs"))
        }
    }

    internal class Pending(
        private val project: Path,
        private val metadata: Change,
        private val language: Map<Path, String>,
    ) {
        fun finish(
            root: Path, preview: PassResult, write: Boolean,
            writer: Forge1165NamespaceWriteback = Forge1165NamespaceWriteback(),
            verifyJava: (installed: Boolean) -> Unit,
        ): PassResult {
            if (preview.errorCount != 0 || preview.skipped.isNotEmpty()) return preview
            val changes = preview.changes + metadata
            fun verify(owned: Set<Path>, installed: Boolean) {
                require(root == project) { "The FML and language roots must coincide" }
                require(inventory(project, metadata.file, owned) == language) { "Language inventory changed during FML publication" }
                val expected = if (installed) metadata.after else metadata.before
                require(Files.readString(metadata.file) == expected) { "Language metadata drift during FML publication" }
                verifyJava(installed)
            }
            return try {
                verify(emptySet(), false)
                if (!write) return preview.copy(changes = changes)
                val plans = changes.map { Forge1165NamespaceWriteback.Plan(it.file, it.before, it.after) }
                val outcome = writer.publishChecked(plans, ::verify)
                preview.copy(
                    changes = changes.filter { it.file in outcome.written },
                    acceptedMatches = if (outcome.errors.isEmpty()) preview.acceptedMatches else emptyList(),
                    errors = outcome.errors,
                )
            } catch (e: Exception) {
                preview.copy(changes = emptyList(), acceptedMatches = emptyList(),
                    errors = listOf(e.message ?: "Cannot verify joint FML publication"))
            }
        }
    }

    private companion object {
        private fun inventory(project: Path, metadata: Path, owned: Set<Path>): Map<Path, String> {
            require(metadata.toRealPath() == metadata && Files.isRegularFile(metadata, NOFOLLOW_LINKS))
            val generated = project.resolve("src/generated")
            require(!Files.isSymbolicLink(generated) && !Files.exists(generated.resolve("resources"), NOFOLLOW_LINKS))
            val result = mutableMapOf<Path, String>()
            val digest = MessageDigest.getInstance("SHA-256")
            val chunk = ByteArray(8192)
            Files.walk(metadata.parent).use { paths ->
                for (path in paths) {
                    if (path == metadata || path in owned || Files.isDirectory(path, NOFOLLOW_LINKS)) continue
                    require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path)
                    Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                        while (true) {
                            val count = input.read(chunk)
                            if (count == -1) break
                            digest.update(chunk, 0, count)
                        }
                    }
                    result[path] = HexFormat.of().formatHex(digest.digest())
                }
            }
            require(result.isNotEmpty()) { "Missing language inputs for the FML resource plan" }
            return result
        }
    }
}

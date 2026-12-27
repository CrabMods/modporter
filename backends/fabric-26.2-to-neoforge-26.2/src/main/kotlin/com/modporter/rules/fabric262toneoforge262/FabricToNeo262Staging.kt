package com.modporter.rules.fabric262toneoforge262

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Keep the source solver, generated helpers and final validation on the same private tree.
 * Only a clean final pass can publish the delta. This protects against rule refusals,
 * not filesystem failures during publication.
 */
internal class FabricToNeo262Staging(private val sdk: FabricToNeo262SdkContext) {
    private class Session(val root: Path, val preview: Boolean) {
        val scratch: Path = Files.createTempDirectory("modporter-fabric262-")
        val project: Path = scratch.resolve("project")
        var blocked = false
        var nextOrder = 10
        lateinit var inputs: Map<Path, ByteArray>

        fun digest(file: Path): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(file).use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest()
        }

        fun files(): Set<Path> = Files.walk(project).use { paths ->
            paths.filter { Files.isRegularFile(it) }.map { project.relativize(it) }.toList().toSet()
        }

        fun publish(): Boolean {
            val outputs = files()
            // Do the entire conflict check before the first write, including deleted inputs.
            for ((relative, expected) in inputs) {
                val file = root.resolve(relative)
                if (!Files.isRegularFile(file) || file.toRealPath() != file ||
                    !expected.contentEquals(digest(file))) return false
            }
            for (relative in outputs - inputs.keys) {
                val target = root.resolve(relative)
                if (Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false
                var parent = target.parent
                while (parent != root) {
                    if (Files.exists(parent, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                        (!Files.isDirectory(parent) || parent.toRealPath() != parent)) return false
                    parent = parent.parent
                }
            }
            // Compare only against the copied inventory. Never prune excluded build outputs.
            val changed = outputs.filter { it !in inputs || Files.mismatch(project.resolve(it), root.resolve(it)) != -1L }
            for (path in changed) {
                val target = root.resolve(path)
                Files.createDirectories(target.parent)
                Files.copy(project.resolve(path), target, StandardCopyOption.REPLACE_EXISTING)
            }
            for (path in inputs.keys - outputs) Files.delete(root.resolve(path))
            return true
        }
    }

    private val current = ThreadLocal<Session>()

    private fun close() {
        val session = current.get() ?: return
        current.remove()
        sdk.forget(session.project)
        Files.walk(session.scratch).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    fun wrap(pass: Pass): Pass = object : Pass by pass, ProjectScopedPass {
        override val abortOnErrors = false // collect all refusal reasons on the private copy
        override fun finishProject(projectDir: Path) = close()

        // Analysis must validate the same generated files and retired inputs as application.
        override fun analyze(projectDir: Path) = runStaged(projectDir, preview = true)
        override fun apply(projectDir: Path) = runStaged(projectDir, preview = false)

        private fun runStaged(projectDir: Path, preview: Boolean): PassResult {
            val root = projectDir.toAbsolutePath().normalize()
            if (pass is FabricToNeo262ApiPass) {
                close()
                val session = Session(root, preview)
                current.set(session)
                ProjectCopy.copy(root, session.project)
                session.inputs = session.files().associateWith { session.digest(session.project.resolve(it)) }
            }
            val session = current.get()
            if (session == null || session.root != root || session.preview != preview || session.nextOrder != order) {
                close()
                return PassResult(name, emptyList(), errors = listOf("Expected all Fabric passes in order on one project."))
            }
            val work = session.project
            val result = pass.apply(work)
            session.nextOrder += 10
            if (result.errorCount != 0 || result.skipped.isNotEmpty() || result.fallbacks.isNotEmpty()) {
                session.blocked = true
            }
            fun original(file: Path): Path = root.resolve(work.relativize(file))
            val reported = result.copy(
                changes = result.changes.map { it.copy(file = original(it.file)) },
                refusals = result.refusals.map { it.copy(file = original(it.file)) },
                fallbacks = result.fallbacks.map { it.copy(file = original(it.file)) },
            )
            if (pass is FabricToNeo262ValidationPass) {
                if (!preview && !session.blocked && !session.publish()) {
                    close()
                    return reported.copy(errors = listOf("Project inputs or output paths changed during migration."))
                }
                close()
            }
            return reported
        }
    }
}

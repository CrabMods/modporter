package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Keep the source solver, generated helpers and final validation on the same private tree.
 * Only a clean final pass can publish the delta. This protects against rule refusals,
 * not filesystem failures during publication.
 */
internal class FabricToNeo2612Staging(private val sdk: FabricToNeo2612SdkContext) {
    private class Session(val root: Path) {
        val scratch: Path = Files.createTempDirectory("modporter-fabric2612-")
        val project: Path = scratch.resolve("project")
        var blocked = false
        var nextOrder = 10
        lateinit var inputs: Set<Path>

        fun files(): Set<Path> = Files.walk(project).use { paths ->
            paths.filter { Files.isRegularFile(it) }.map { project.relativize(it) }.toList().toSet()
        }

        fun publish() {
            val outputs = files()
            // Compare only against the copied inventory. Never prune excluded build outputs.
            val changed = outputs.filter { it !in inputs || Files.mismatch(project.resolve(it), root.resolve(it)) != -1L }
            for (path in changed) {
                val target = root.resolve(path)
                Files.createDirectories(target.parent)
                Files.copy(project.resolve(path), target, StandardCopyOption.REPLACE_EXISTING)
            }
            for (path in inputs - outputs) Files.delete(root.resolve(path))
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

        override fun apply(projectDir: Path): PassResult {
            val root = projectDir.toAbsolutePath().normalize()
            if (pass is FabricToNeo2612ApiPass) {
                close()
                val session = Session(root)
                current.set(session)
                ProjectCopy.copy(root, session.project)
                session.inputs = session.files()
            }
            val session = current.get()
            if (session == null || session.root != root || session.nextOrder != order) {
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
            if (pass is FabricToNeo2612ValidationPass) {
                if (!session.blocked) session.publish()
                close()
            }
            return reported
        }
    }
}

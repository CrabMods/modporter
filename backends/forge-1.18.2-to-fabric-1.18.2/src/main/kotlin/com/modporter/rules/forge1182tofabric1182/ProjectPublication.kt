package com.modporter.rules.forge1182tofabric1182

import com.modporter.core.pipeline.ReportNote
import com.modporter.registry.PhysicalIdentity
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

private fun <T> readStableFile(path: Path, read: (BasicFileAttributes) -> T): T {
    fun attributes(): BasicFileAttributes {
        require(path.toRealPath() == path)
        return Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
            require(it.isRegularFile) { "Missing regular file identity" }
        }
    }
    val identity = PhysicalIdentity.key(path)
    val first = attributes()
    val image = read(first)
    val last = attributes()
    require(identity == PhysicalIdentity.key(path) && first.creationTime() == last.creationTime() &&
        first.size() == last.size() && first.lastModifiedTime() == last.lastModifiedTime())
    return image
}

/** Bind reviewed UTF-8 bytes to a physical file. A same-content replacement is still a new input. */
internal data class FileImage(val key: Any, val created: FileTime, val text: String) {
    companion object {
        fun read(path: Path): FileImage = readStableFile(path) {
            FileImage(PhysicalIdentity.key(path), it.creationTime(), Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes().decodeToString(throwOnInvalidSequence = true) })
        }
    }
}

/** Include opaque assets without decoding or retaining their bytes in the migration plan. */
internal data class ResourceImage(val key: Any, val created: FileTime, val sha256: String) {
    companion object {
        fun read(path: Path, relative: String): ResourceImage = readStableFile(path) { attributes ->
            val digest = MessageDigest.getInstance("SHA-256")
            if (relative.endsWith(".json", ignoreCase = true) || relative.endsWith(".mcmeta", ignoreCase = true)) {
                val text = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes().decodeToString(throwOnInvalidSequence = true) }
                ResourceConditions.verify(relative, text)
                digest.update(text.toByteArray(Charsets.UTF_8))
            } else {
                DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), digest).use {
                    it.transferTo(OutputStream.nullOutputStream())
                }
            }
            ResourceImage(PhysicalIdentity.key(path), attributes.creationTime(), HexFormat.of().formatHex(digest.digest()))
        }
    }
}

internal class ResourceConflict(val relative: String, cause: Exception) : IOException("Resource conflict", cause)

internal data class ProjectInputs(val files: Map<String, FileImage>, val resources: Map<String, ResourceImage>) {
    fun verifyResources(root: Path) {
        var relative = "src/main/resources"
        try {
            val remaining = resources.toMutableMap()
            Files.walk(root.resolve(relative)).use { stream ->
                stream.sorted().forEach { path ->
                    relative = root.relativize(path).joinToString("/")
                    check(!Files.isSymbolicLink(path) && path.toRealPath() == path)
                    if (Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                    // The two descriptors have their own identity checks in PublicationStep.
                    if (relative == TOML || relative == JSON) return@forEach
                    val current = ResourceImage.read(path, relative)
                    check(remaining.remove(relative) == current)
                }
            }
            if (remaining.isNotEmpty()) {
                relative = remaining.keys.first()
                error("Missing reviewed resource")
            }
        } catch (failure: Exception) {
            throw ResourceConflict(relative, failure)
        }
    }
}

private class PublicationStep(
    val key: String, val path: Path, val original: FileImage?, dir: Path, index: Int, private val guard: Journal
) {
    val staged = dir.resolve("new-$index")
    val backup = dir.resolve("old-$index")
    private val undo = dir.resolve("undo-$index")
    private var replacement: FileImage? = null
    private var detached = false
    private var installed = false

    fun stage(text: String?) {
        if (text == null) return
        guard.stage(staged, text)
        replacement = FileImage.read(staged).also { check(it.text == text) }
    }

    fun install() {
        check(path.parent.toRealPath() == path.parent)
        if (original != null) {
            check(FileImage.read(path) == original)
            // Verify the detached input before installing any public name.
            guard.claim(path, backup) { check(FileImage.read(path) == original) }
            detached = true
            check(FileImage.read(backup) == original)
        }
        if (replacement != null) {
            guard.link(path, staged) // atomic create-if-absent, including fabric.mod.json
            installed = true
        }
    }

    fun verify() {
        if (detached) check(FileImage.read(backup) == original)
        if (installed) check(FileImage.read(path) == replacement)
        else check(Files.notExists(path, NOFOLLOW_LINKS))
    }

    fun rollback() {
        if (!installed && !detached) return
        check(path.parent.toRealPath() == path.parent)
        if (installed && !Files.notExists(path, NOFOLLOW_LINKS)) {
            // A later editor owns any different identity or bytes. Never unlink it by name.
            if (FileImage.read(path) == replacement) {
                guard.claim(path, undo) { check(FileImage.read(path) == replacement) }
                check(FileImage.read(undo) == replacement)
                guard.remove(undo)
            }
        }
        if (detached) {
            guard.link(path, backup)
            guard.remove(backup)
            detached = false
        }
    }

    fun cleanup() {
        if (replacement != null) guard.remove(staged)
        if (detached) {
            check(FileImage.read(backup) == original)
            guard.remove(backup)
        }
    }
}

/** No replacement moves onto public names. An incomplete rollback keeps the recovery journal. */
internal fun publish(
    root: Path, plan: ProjectInputs, writes: Map<String, String?>, beforePublish: (String) -> Unit,
    beforeCleanup: (Path) -> Unit, verifyLayout: (Path) -> Unit
): List<ReportNote> {
    val inputs = plan.files
    check(writes.keys.last() == TOML && writes[TOML] == null && JSON !in inputs && writes[JSON] != null)
    for (key in inputs.keys + plan.resources.keys + writes.keys) projectPath(root, key)
    require(writes.keys.all { it == JSON || it in inputs }) { "Unreviewed publication" }
    val dir = root.resolve(".modporter-forge1182-fabric1182")
    val guard = Journal(dir, (inputs.keys + writes.keys).map { root.resolve(it) })
    guard.use {
        // Reserve the new descriptor first. Filesystems without hard links fail before any input moves.
        val ordered = listOf(JSON) + writes.keys.filterNot { it == JSON }
        val steps = ordered.mapIndexed { index, key -> PublicationStep(key, root.resolve(key), inputs[key], dir, index, guard) }
        fun cleanup() {
            steps.forEach { it.cleanup() }
            guard.removeDirectory()
        }
        try {
            steps.forEach { it.stage(writes[it.key]) }
            for (step in steps) {
                beforePublish(step.key)
                guard.verify()
                checkProjectPath(root, step.path)
                if (step.key == TOML) plan.verifyResources(root)
                step.install()
            }
            steps.forEach { it.verify() }
            for ((key, original) in inputs) {
                if (key !in writes) check(FileImage.read(root.resolve(key)) == original)
            }
            plan.verifyResources(root)
            verifyJavaInventory(root, inputs.keys)
            guard.verifyAll()
            verifyLayout(dir)
            guard.verifyAll()
        } catch (failure: Exception) {
            val error = IOException("Could not publish Forge to Fabric plan", failure)
            for (step in steps.asReversed()) {
                try {
                    guard.verify()
                    step.rollback()
                } catch (rollback: Exception) {
                    error.addSuppressed(rollback)
                }
            }
            if (error.suppressed.isEmpty()) {
                try {
                    cleanup()
                } catch (cleanup: Exception) {
                    error.addSuppressed(cleanup)
                }
            }
            // Only a fully rolled-back resource veto can be reported as zero applied changes.
            if (failure is ResourceConflict && error.suppressed.isEmpty()) throw failure
            throw error
        }
        // The complete plan is committed. A locked journal cannot turn it into an unapplied migration.
        return try {
            beforeCleanup(dir)
            cleanup()
            emptyList()
        } catch (failure: Exception) {
            listOf(ReportNote("Publication", "Migration committed. Recovery files remain in ${dir.fileName}."))
        }
    }
}

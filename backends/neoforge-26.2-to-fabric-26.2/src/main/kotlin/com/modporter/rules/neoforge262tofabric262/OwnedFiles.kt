package com.modporter.rules.neoforge262tofabric262

import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** A file name alone never conveys ownership, even after a successful preview. */
internal class OwnedFiles(private val root: Path) {
    private data class Identity(val key: Any, val created: FileTime)
    private data class Snapshot(val identity: Identity, val text: String)
    private val directories = mutableMapOf<Path, Identity>()
    private val originals = linkedMapOf<Path, Snapshot?>()

    private data class Entry(val identity: Identity, val digest: String?)
    private lateinit var inventory: Map<Path, Entry>

    // Include resources and build inputs even when no rule needs their text.
    private fun scan(slots: Set<Path> = emptySet()): Map<Path, Entry> {
        checkDirectory(root)
        val result = linkedMapOf<Path, Entry>()
        val names = mutableSetOf<String>()
        fun collect(path: Path) {
            if (slots.any { path.startsWith(it) }) return
            val name = root.relativize(path).joinToString("/")
            require(name.none { it == '\\' || it == ':' || it.isISOControl() } && names.add(name.lowercase()))
            val directory = Files.isDirectory(path, NOFOLLOW_LINKS)
            val id = identity(path, directory)
            if (name.startsWith("gradle/")) require(name in setOf("gradle/wrapper",
                "gradle/wrapper/gradle-wrapper.properties", "gradle/wrapper/gradle-wrapper.jar"))
            val hash = if (directory) null else Files.newInputStream(path, NOFOLLOW_LINKS).use {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                java.security.DigestInputStream(it, digest).transferTo(java.io.OutputStream.nullOutputStream())
                java.util.HexFormat.of().formatHex(digest.digest())
            }
            require(identity(path, directory) == id)
            result[path] = Entry(id, hash)
        }
        Files.list(root).use { children ->
            children.forEach { path ->
                val name = path.fileName.toString()
                if (name in setOf("src", "gradle")) {
                    Files.walk(path).use { paths -> paths.forEach(::collect) }
                } else if (name.endsWith(".gradle", true) || name.endsWith(".gradle.kts", true) ||
                    name in setOf("gradle.properties", "gradle.lockfile", "build-logic", "buildSrc")) {
                    require(name in setOf("build.gradle", "build.gradle.kts", "settings.gradle",
                        "settings.gradle.kts", "gradle.properties"))
                    collect(path)
                }
            }
        }
        require(result.values.map { it.identity }.distinct().size == result.size) { "Aliased input" }
        return result
    }

    fun capture() { inventory = scan() }

    private fun identity(path: Path, directory: Boolean): Identity {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require((if (directory) attrs.isDirectory else attrs.isRegularFile) && path.toRealPath() == path) {
            "Unexpected filesystem object or alias"
        }
        return Identity(requireNotNull(attrs.fileKey()) { "Filesystem cannot prove identity" }, attrs.creationTime())
    }

    fun observeDirectory(path: Path) {
        require(path.startsWith(root) && path.normalize() == path)
        if (path != root) observeDirectory(path.parent)
        val current = identity(path, true)
        require(directories.getOrPut(path) { current } == current) { "Project directory was replaced" }
    }

    private fun checkDirectory(path: Path) {
        if (path != root) checkDirectory(path.parent)
        check(directories.getValue(path) == identity(path, true)) { "Lost directory ownership" }
    }

    private fun snapshot(path: Path): Snapshot {
        checkDirectory(path.parent)
        val key = identity(path, false)
        val text = Files.newInputStream(path, NOFOLLOW_LINKS).use {
            it.readBytes().decodeToString(throwOnInvalidSequence = true)
        }
        check(key == identity(path, false)) { "File replaced during read" }
        checkDirectory(path.parent)
        return Snapshot(key, text)
    }

    fun read(path: Path): String {
        observeDirectory(path.parent)
        if (path !in originals) originals[path] = snapshot(path)
        return requireNotNull(originals.getValue(path)).text
    }

    fun expectAbsent(path: Path) {
        observeDirectory(path.parent)
        require(path !in originals && Files.notExists(path, NOFOLLOW_LINKS))
        originals[path] = null
    }

    private fun confirm(path: Path, expected: Snapshot?) {
        checkDirectory(path.parent)
        check(if (expected == null) Files.notExists(path, NOFOLLOW_LINKS) else snapshot(path) == expected) {
            "File identity or content changed"
        }
    }

    fun verify(locate: (Path) -> Unit) {
        check(scan() == inventory) { "Project inputs changed" }
        for ((path, old) in originals) {
            locate(path)
            confirm(path, old)
        }
    }

    // Claim the actual directory entry and check it again after the rename.
    // Neither install nor recovery can overwrite a competing creator. Keep
    // displaced inputs in private sibling directories until the last check.
    private inner class Install(val path: Path) {
        private val old = originals.getValue(path)
        val slot = Files.createTempDirectory(path.parent, ".modporter-")
        private val original = slot.resolve(path.fileName)
        private val staged = slot.resolve("staged.tmp")
        private val linkProbe = slot.resolve("link.tmp")
        private val withdrawn = slot.resolve("withdrawn.tmp")
        private var claimed = false
        private var installed = false
        private var removed = false
        private var stagedFile: Snapshot? = null
        private var deleting = false
        val next: Snapshot? get() = if (deleting) null else stagedFile

        fun prepare(text: String?) {
            observeDirectory(slot)
            deleting = text == null
            // Rollback also needs hard links, even for a deletion. Prove
            // support on this filesystem before displacing any project file.
            val body = if (deleting) "" else requireNotNull(text)
            Files.writeString(staged, body, CREATE_NEW)
            stagedFile = snapshot(staged)
            check(stagedFile?.text == body) { "Prepared output differs" }
            Files.createLink(linkProbe, staged)
            confirm(linkProbe, stagedFile)
            Files.delete(linkProbe)
        }

        private fun withdraw(destination: Path, expected: Snapshot) {
            confirm(path, expected)
            checkDirectory(slot)
            // Only an exclusive link may claim a named recovery entry.
            Files.createLink(destination, path)
            confirm(destination, expected)
            confirm(path, expected)
            check(Files.isSameFile(destination, path))
            val detached = slot.resolve("detach-" + java.util.UUID.randomUUID())
            Files.move(path, detached)
            val displaced = snapshot(detached)
            try {
                confirm(destination, expected)
                check(displaced == expected && Files.isSameFile(detached, destination))
            } catch (changed: Exception) {
                // Restore the actual displaced file exclusively. If another writer
                // already took the path, retain both recovery entries for inspection.
                confirm(detached, displaced)
                Files.createLink(path, detached)
                confirm(path, displaced)
                confirm(detached, displaced)
                check(Files.isSameFile(path, detached))
                Files.delete(detached)
                throw changed
            }
            Files.delete(detached)
        }

        fun install() {
            confirm(staged, stagedFile)
            if (old != null) {
                withdraw(original, old)
                claimed = true
            }
            if (!deleting) {
                confirm(staged, next)
                confirm(path, null)
                Files.createLink(path, staged)
                installed = true
            }
            confirm(path, next)
        }

        fun rollback() {
            if (claimed) confirm(original, old)
            if (installed) {
                withdraw(withdrawn, checkNotNull(next))
                removed = true
            }
            if (claimed) {
                confirm(original, old)
                confirm(path, null)
                Files.createLink(path, original)
                confirm(path, old)
                confirm(original, old)
                check(Files.isSameFile(path, original))
            }
        }

        fun cleanup() {
            checkDirectory(slot)
            if (claimed) {
                confirm(original, old)
                Files.delete(original)
            }
            if (removed) {
                confirm(withdrawn, next)
                Files.delete(withdrawn)
            }
            if (stagedFile != null) {
                confirm(staged, stagedFile)
                Files.delete(staged)
            }
            checkDirectory(slot)
            Files.delete(slot)
        }
    }

    fun publish(outputs: Map<Path, String?>, beforeInstall: (Path) -> Unit,
                beforeCleanup: (Path) -> Unit): List<ReportNote> {
        val journal = linkedMapOf<Path, Install>()
        try {
            check(scan() == inventory)
            for ((path, text) in outputs.entries.sortedBy { it.value == null }) {
                confirm(path, originals.getValue(path))
                val install = Install(path)
                journal[path] = install
                install.prepare(text)
            }
            for ((path, operation) in journal) {
                beforeInstall(path)
                operation.install()
            }
            val current = scan(journal.values.map { it.slot }.toSet())
            check(current - outputs.keys == inventory - outputs.keys) { "Unreviewed project input" }
            for ((path, old) in originals) {
                confirm(path, if (path in journal) journal.getValue(path).next else old)
            }
        } catch (failure: Exception) {
            val error = IOException("Migration publication failed (${failure.javaClass.simpleName})")
            for (install in journal.values.reversed()) {
                try {
                    install.rollback()
                    install.cleanup()
                } catch (rollback: Exception) {
                    error.addSuppressed(IOException("Recovery incomplete for " +
                        "${root.relativize(install.path).joinToString("/")} (${rollback.javaClass.simpleName}). " +
                        "Inspect the retained .modporter- directory beside this file."))
                }
            }
            throw error
        }
        // A cleanup error after successful publication is not a failed install.
        val warnings = mutableListOf<ReportNote>()
        for (install in journal.values) {
            try {
                beforeCleanup(install.slot)
                install.cleanup()
            } catch (failure: Exception) {
                val location = root.relativize(install.slot).joinToString("/")
                warnings += ReportNote("Cleanup warning",
                    "Migration committed. Inspect retained recovery files in $location (${failure.javaClass.simpleName}).")
            }
        }
        return warnings
    }
}

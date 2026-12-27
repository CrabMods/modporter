package com.modporter.rules.neoforge262tofabric262

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** A file name alone never conveys ownership, even after a successful preview. */
internal class OwnedFiles(private val root: Path) {
    private data class Identity(val key: Any, val created: FileTime)
    private data class Snapshot(val identity: Identity, val text: String)
    private val directories = mutableMapOf<Path, Identity>()
    private val originals = linkedMapOf<Path, Snapshot?>()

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
        private val slot = Files.createTempDirectory(path.parent, ".modporter-")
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
            confirm(destination, null)
            confirm(path, expected)
            checkDirectory(slot)
            Files.move(path, destination, ATOMIC_MOVE)
            try {
                confirm(destination, expected)
            } catch (changed: Exception) {
                // A writer won the check/rename interval. Only return the
                // actual displaced entry, never the planned replacement.
                val displaced = snapshot(destination)
                confirm(path, null)
                confirm(destination, displaced)
                Files.createLink(path, destination)
                throw changed
            }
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

    fun publish(outputs: Map<Path, String?>, beforeInstall: (Path) -> Unit) {
        val journal = linkedMapOf<Path, Install>()
        try {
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
        val cleanup = IOException("Migration committed but recovery file cleanup was incomplete")
        for (install in journal.values) {
            try {
                install.cleanup()
            } catch (failure: Exception) {
                cleanup.addSuppressed(IOException("Retained recovery directory (${failure.javaClass.simpleName})"))
            }
        }
        if (cleanup.suppressed.isNotEmpty()) throw cleanup
    }
}

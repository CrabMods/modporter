package com.modporter.core.pipeline

import com.modporter.core.io.FileKey
import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.io.PhysicalFileIdentity.DefaultSystemProbe
import com.modporter.core.io.PhysicalFileIdentity.ExpectedKind
import com.modporter.core.io.PhysicalFileIdentity.SystemProbe
import com.modporter.core.io.PhysicalFileIdentity.VerifiedBytes
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.logging.Level
import java.util.logging.Logger

/**
 * One single-threaded analysis and publication. Register every input with [readBytes],
 * [readText] or [expectAbsent] before [commit]. All entries must be on one hard-link
 * capable filesystem. A failed proof leaves uncertain entries for external recovery.
 *
 * Callers must serialize writers and exclude untrusted namespace changes during filesystem
 * operations. NIO has no conditional unlink by file ID, directory-relative mkdir or link,
 * or atomic multi-file snapshot. The checks detect intervening changes at the boundaries
 * below. Readers can see intermediate states. This is in-process rollback, not crash recovery.
 */
class ProjectFileJournal internal constructor(
    project: Path,
    private val probe: SystemProbe,
    private val diagnostic: (Level, String, Throwable) -> Unit,
) {
    constructor(project: Path) : this(project, DefaultSystemProbe, { level, message, error ->
        log.log(level, message, error)
    })

    enum class Step { PREPARE, INSTALL, DELETE, RESTORE, CLEANUP, STAGE, LINK, LINKED }

    companion object {
        private val log = Logger.getLogger(ProjectFileJournal::class.java.name)

        private fun prefixes(path: Path) = generateSequence(path) { it.parent }.toList().asReversed()

        /** Validate syntax and every existing component. Analysis additionally pins identities. */
        fun checked(path: Path): Path {
            val full = path.toAbsolutePath()
            require(full == full.normalize()) { "Noncanonical project path" }
            for (part in prefixes(full)) {
                val kind = if (part == full) ExpectedKind.REGULAR_FILE_OR_DIRECTORY else ExpectedKind.DIRECTORY
                if (PhysicalFileIdentity.inspectOrNull(part, kind) == null) break
            }
            return full
        }

        fun child(base: Path, relative: String): Path {
            require(relative.isNotBlank() && relative == relative.trim() &&
                relative.none { it == '\\' || it == ':' || it == '$' || it.code < 32 } &&
                relative.split('/').none {
                    it.isEmpty() || it == ".." || it.endsWith(' ') || (it != "." && it.endsWith('.'))
                }
            ) { "Unsafe or computed project path" }
            val root = checked(base)
            val path = root.resolve(relative).normalize()
            require(path.startsWith(root) && path != root) { "Path escapes project directory" }
            return checked(path)
        }
    }

    val root: Path = project.toAbsolutePath()
    private val identity = PhysicalFileIdentity(probe)
    private val directories = linkedMapOf<Path, FileKey?>()
    private val originals = linkedMapOf<Path, VerifiedBytes?>()
    private var consumed = false

    init {
        require(root == root.normalize()) { "Noncanonical project root" }
        for (dir in prefixes(root)) directories[dir] = identity.requireDirectory(dir).key
    }

    // Null pins absence. Only our successful exclusive mkdir may transition it to a key.
    private fun checkChain(dir: Path, bind: Boolean = false): Boolean {
        var exists = true
        for (part in prefixes(dir)) {
            val key = if (exists) identity.inspectOrNull(part, ExpectedKind.DIRECTORY)?.key else null
            if (bind && part !in directories) directories[part] = key
            require(part in directories && directories[part] == key) { "Publication directory changed" }
            exists = key != null
        }
        return exists
    }

    private fun bind(path: Path) {
        check(!consumed) { "Analysis already consumed" }
        require(path.isAbsolute && path == path.normalize() && path != root && path.startsWith(root)) {
            "Invalid project path"
        }
        checkChain(path.parent, bind = true)
    }

    // Feed descriptor-relative attributes through the same FileKey policy as pathname probes.
    // Windows' default provider has no secure stream and uses the native FILE_ID_INFO probe.
    private class Parent(val stream: SecureDirectoryStream<Path>?, val verifier: PhysicalFileIdentity)

    private fun <T> withParent(path: Path, action: (Parent) -> T): T {
        val dir = path.parent
        require(checkChain(dir))
        return Files.newDirectoryStream(dir).use { stream ->
            val secure = stream as? SecureDirectoryStream<Path>
            val verifier = if (secure == null) identity else PhysicalFileIdentity(object : SystemProbe by probe {
                override fun readBasicAttributes(path: Path) = requireNotNull(
                    if (path == dir) secure.getFileAttributeView(BasicFileAttributeView::class.java)
                    else secure.getFileAttributeView(path.fileName, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
                ).readAttributes()
            })
            require(verifier.requireDirectory(dir).key == directories.getValue(dir)) { "Unowned directory handle" }
            val result = action(Parent(secure, verifier))
            require(checkChain(dir))
            result
        }
    }

    private fun snapshot(path: Path): VerifiedBytes? {
        if (!checkChain(path.parent)) return null
        return withParent(path) { parent ->
            val first = parent.verifier.inspectOrNull(path, ExpectedKind.REGULAR_FILE)
                ?: return@withParent null
            val bytes = if (parent.stream != null) {
                parent.stream.newByteChannel(path.fileName, setOf<OpenOption>(READ, NOFOLLOW_LINKS)).use {
                    Channels.newInputStream(it).readBytes()
                }
            } else {
                Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
            }
            require(bytes.size.toLong() == first.size) { "Incomplete publication read" }
            parent.verifier.verifyUnchanged(path, first)
            identity.verifyUnchanged(path, first)
            VerifiedBytes(first, bytes)
        }
    }

    private fun verify(path: Path, expected: VerifiedBytes?) {
        require(snapshot(path) == expected) { "Publication entry changed" }
    }

    fun readBytes(path: Path): ByteArray {
        bind(path)
        if (path !in originals) originals[path] = requireNotNull(snapshot(path)) { "Missing project input" }
        else verify(path, originals.getValue(path))
        return requireNotNull(originals[path]).bytes.copyOf()
    }

    fun readText(path: Path): String = readBytes(path).decodeToString(throwOnInvalidSequence = true)

    fun expectAbsent(path: Path) {
        bind(path)
        require(originals[path] == null) { "Conflicting publication expectation" }
        verify(path, null)
        originals[path] = null
    }

    private class Slot(val path: Path, val saved: VerifiedBytes)
    private class Edit(val path: Path, val backup: Slot?, val pending: Slot?) {
        var retired: Slot? = null
        var linked = false
    }

    /**
     * Publish analysed writes (null deletes) and disjoint moves to explicitly absent targets.
     * A move publishes its destination before retiring its source. Returns the number of
     * retained cleanup items. A thrown failure is pre-commit, with recovery errors suppressed.
     * [before] and [afterInstall] are synchronous fault/observation hooks.
     */
    fun commit(
        writes: Map<Path, ByteArray?>,
        moves: Map<Path, Path> = emptyMap(),
        before: (Step, Path) -> Unit = { _, _ -> },
        afterInstall: (Int) -> Unit = {},
    ): Int {
        check(!consumed) { "Journal already used" }
        consumed = true
        val edits = writes.mapValuesTo(linkedMapOf<Path, ByteArray?>()) { it.value?.copyOf() }
        val sources = mutableMapOf<Path, Path>()
        for ((src, dst) in moves) {
            require(src != dst && src !in edits && dst !in edits &&
                originals[src] != null && dst in originals && originals[dst] == null) {
                "Conflicting or unverified move"
            }
            edits[dst] = requireNotNull(originals.getValue(src)).bytes
            sources[dst] = src
            edits[src] = null
        }
        require(edits.all { (path, bytes) -> path in originals && (bytes != null || originals[path] != null) }) {
            "Unanalysed publication path or absent deletion source"
        }
        verifyAll(originals)
        if (edits.isEmpty()) return 0
        return Publication(before).publish(edits, sources, afterInstall)
    }

    private fun verifyAll(entries: Map<Path, VerifiedBytes?>) {
        for ((path, expected) in entries) verify(path, expected)
    }

    private inner class Publication(private val before: (Step, Path) -> Unit) {
        private val journal = root.resolve(".modporter-journal-" + UUID.randomUUID())
        private val created = mutableListOf<Path>()
        private val slots = linkedMapOf<Path, VerifiedBytes>()
        private val edits = mutableListOf<Edit>()
        private var lostJournal = false

        private fun guard() {
            check(!lostJournal) { "Lost publication journal" }
            try {
                require(checkChain(journal))
            } catch (failure: Throwable) {
                lostJournal = true
                throw failure
            }
        }

        private fun mkdir(dir: Path) {
            require(checkChain(dir.parent))
            if (dir == journal) {
                require(dir !in directories && dir !in originals)
                if ("posix" in dir.fileSystem.supportedFileAttributeViews()) {
                    val privateMode = PosixFilePermissions.fromString("rwx------")
                    Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(privateMode))
                } else {
                    Files.createDirectory(dir)
                }
            } else {
                guard()
                require(directories.getValue(dir) == null)
                Files.createDirectory(dir)
            }
            directories[dir] = identity.requireDirectory(dir).key
            require(checkChain(dir))
            if (dir != journal) created.add(dir)
        }

        private fun stage(role: String, bytes: ByteArray, modeFrom: Path? = null): Slot {
            val path = journal.resolve("$role-" + edits.size)
            before(Step.STAGE, path)
            guard()
            val permissions = if (modeFrom != null && "posix" in path.fileSystem.supportedFileAttributeViews()) {
                verify(modeFrom, originals.getValue(modeFrom))
                Files.getPosixFilePermissions(modeFrom, NOFOLLOW_LINKS)
            } else null
            var createdKey: FileKey? = null
            try {
                val key = withParent(path) { parent ->
                    val options = setOf<OpenOption>(CREATE_NEW, WRITE, NOFOLLOW_LINKS)
                    val attrs: Array<out FileAttribute<*>> = if (permissions == null) emptyArray()
                        else arrayOf(PosixFilePermissions.asFileAttribute(permissions))
                    val channel = if (parent.stream == null) {
                        Files.newByteChannel(path, options, *attrs)
                    } else {
                        parent.stream.newByteChannel(path.fileName, options, *attrs)
                    }
                    channel.use {
                        val empty = parent.verifier.requireRegularFile(path)
                        require(empty.size == 0L)
                        createdKey = empty.key
                        val buffer = ByteBuffer.wrap(bytes)
                        while (buffer.hasRemaining()) check(it.write(buffer) > 0) { "Incomplete journal write" }
                        parent.verifier.verifyUnchanged(path, empty, requireUnchangedMetadata = false)
                        empty.key
                    }
                }
                val saved = requireNotNull(snapshot(path))
                require(saved.identity.key == key && saved.bytes.contentEquals(bytes)) { "Unowned journal slot" }
                slots[path] = saved
                return Slot(path, saved)
            } catch (failure: Throwable) {
                val ownedKey = createdKey
                if (ownedKey != null) {
                    attempt(failure, "Retained partial publication entry $path") {
                        guard()
                        withParent(path) { parent ->
                            guard()
                            val current = parent.verifier.requireRegularFile(path)
                            require(current.key == ownedKey) { "Unowned partial journal slot" }
                            if (parent.stream == null) Files.delete(path) else parent.stream.deleteFile(path.fileName)
                        }
                    }
                }
                throw failure
            }
        }

        // Register the mutation before any fallible callback or second-link proof. A two-name
        // remnant never passes normal single-link verification and is left for recovery.
        private fun transfer(source: Slot, target: Path, linked: () -> Unit) {
            before(Step.LINK, target)
            guard()
            verify(source.path, source.saved)
            require(checkChain(target.parent))
            identity.installJournalFile(source.path, target, source.saved.identity.key) {
                linked()
                before(Step.LINKED, target)
                guard()
                require(checkChain(source.path.parent) && checkChain(target.parent))
            }
            guard()
            verify(target, source.saved)
            verify(source.path, null)
            slots.remove(source.path)
            if (target.parent == journal) slots[target] = source.saved
        }

        private fun install(index: Int, edit: Edit) {
            val path = edit.path
            before(if (edit.pending == null) Step.DELETE else Step.INSTALL, path)
            guard()
            edit.pending?.let { verify(it.path, it.saved) }
            edit.backup?.let { verify(it.path, it.saved) }
            val original = originals.getValue(path)
            verify(path, original)
            if (original != null) {
                // Keep the original inode for rollback as well as an independent byte copy.
                val retired = Slot(journal.resolve("original-$index"), original)
                transfer(Slot(path, original), retired.path) { edit.retired = retired }
            }
            edit.pending?.let { transfer(it, path) { edit.linked = true } }
            verify(path, edit.pending?.saved)
        }

        private fun removeFile(path: Path, saved: VerifiedBytes) {
            guard()
            verify(path, saved)
            withParent(path) { parent ->
                guard()
                parent.verifier.verifyUnchanged(path, saved.identity)
                if (parent.stream == null) Files.delete(path) else parent.stream.deleteFile(path.fileName)
            }
        }

        private fun removeDirectory(dir: Path) {
            guard()
            withParent(dir) { parent ->
                require(parent.verifier.requireDirectory(dir).key == directories.getValue(dir))
                if (parent.stream == null) Files.delete(dir) else parent.stream.deleteDirectory(dir.fileName)
            }
            directories.remove(dir)
        }

        private fun restore(edit: Edit) {
            before(Step.RESTORE, edit.path)
            guard()
            val retired = edit.retired
            retired?.let { verify(it.path, it.saved) }
            if (edit.linked) removeFile(edit.path, requireNotNull(edit.pending).saved)
            verify(edit.path, null)
            if (retired != null) transfer(retired, edit.path) {}
            verify(edit.path, originals.getValue(edit.path))
        }

        private fun attempt(cause: Throwable?, message: String, action: () -> Unit): Boolean {
            try {
                action()
                return true
            } catch (failure: Throwable) {
                if (cause != null && cause !== failure) cause.addSuppressed(failure)
                try {
                    diagnostic(if (cause == null) Level.WARNING else Level.SEVERE, message, failure)
                } catch (logging: Throwable) {
                    if (failure !== logging) failure.addSuppressed(logging)
                }
                return false
            }
        }

        private fun cleanup(cause: Throwable?): Int {
            var retained = 0
            fun clean(path: Path, action: () -> Unit) {
                val removed = attempt(cause, "Retained publication entry $path") {
                    before(Step.CLEANUP, path)
                    action()
                }
                if (!removed) retained++
            }
            for ((path, saved) in slots) clean(path) { removeFile(path, saved) }
            if (cause != null) {
                for (dir in created.asReversed()) clean(dir) { removeDirectory(dir) }
            }
            if (retained == 0) clean(journal) { removeDirectory(journal) }
            return retained
        }

        fun publish(
            writes: Map<Path, ByteArray?>,
            sources: Map<Path, Path>,
            afterInstall: (Int) -> Unit,
        ): Int {
            mkdir(journal)
            try {
                for ((path, bytes) in writes) {
                    before(Step.PREPARE, path)
                    guard()
                    val original = originals.getValue(path)
                    verify(path, original)
                    for (dir in prefixes(path.parent)) {
                        if (directories.getValue(dir) == null) mkdir(dir)
                    }
                    val backup = original?.let { stage("backup", it.bytes) }
                    val pending = bytes?.let { stage("pending", it, if (original != null) path else sources[path]) }
                    edits.add(Edit(path, backup, pending))
                }
                verifyAll(originals)
                val expected = LinkedHashMap(originals)
                for ((index, edit) in edits.withIndex()) {
                    install(index, edit)
                    expected[edit.path] = edit.pending?.saved
                    afterInstall(index + 1)
                }
                guard()
                verifyAll(slots)
                verifyAll(expected)
                guard()
            } catch (cause: Throwable) {
                var restored = true
                for (edit in edits.asReversed()) {
                    if (!edit.linked && edit.retired == null) continue
                    val success = attempt(cause, "Rollback failed for " + edit.path + ", retained journal $journal") {
                        restore(edit)
                    }
                    if (!success) restored = false
                }
                if (restored) cleanup(cause)
                throw cause
            }
            // Nothing below this boundary may start rollback or report publication failure.
            return cleanup(null)
        }
    }
}

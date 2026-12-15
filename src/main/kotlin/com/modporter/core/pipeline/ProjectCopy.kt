package com.modporter.core.pipeline

import java.io.IOException
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import kotlin.io.path.*

/** Copy project inputs, without carrying previous Gradle outputs or Minecraft worlds into a new port. */
object ProjectCopy {
    fun copy(source: Path, destination: Path) {
        copyFiles(source, destination, null, null)
    }

    /**
     * A write lease for one copied project. Only an active copy exposes a lease.
     * It cannot open a session and a later copy does not reactivate a stale lease.
     */
    interface CopiedOutput {
        fun writeString(path: Path, text: String)
        fun replaceCopiedGroup(sourceRoot: Path, edits: Map<Path, Pair<String, String>>, install: () -> Unit): Boolean
    }

    /**
     * One Port invocation's read-only copies, not a project-wide permission change.
     * Callers must exclusively control the output directory throughout this operation;
     * neither the empty-directory check nor this instance acquires an interprocess lock.
     * Creating a fresh PipelineOptions (including copy()) deliberately carries no such scope.
     */
    internal class PortOutput {
        private var eligible: MutableMap<Path, Any>? = null
        private var copyRoot: Path? = null
        private var blocked = false
        private var originals: Set<Path> = emptySet()

        private data class AliasDestination(val requested: Path, val canonical: Path, val directoryKey: Any?)

        private fun realPath(path: Path): Path? = try {
            path.toRealPath()
        } catch (_: IOException) {
            null
        }

        private fun directoryKey(path: Path): Any? = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                .takeIf { it.isDirectory }?.fileKey()
        } catch (_: IOException) {
            null
        }

        private fun checkAliasDestination(alias: AliasDestination) {
            if (alias.directoryKey == null || realPath(alias.requested) != alias.canonical ||
                realPath(alias.canonical) != alias.canonical || directoryKey(alias.canonical) != alias.directoryKey
            ) throw AccessDeniedException(alias.requested.toString(), null, "Copied output alias changed or is unverified")
        }

        private fun isSingleLink(path: Path): Boolean = try {
            (Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS) as? Number)?.toLong() == 1L
        } catch (_: IOException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }

        private fun resolveAliasFile(path: Path, alias: AliasDestination): Path {
            checkAliasDestination(alias)
            val requested = path.toAbsolutePath()
            val file = requested.normalize()
            val relative = when {
                file.startsWith(alias.requested) -> alias.requested.relativize(file)
                file.startsWith(alias.canonical) -> alias.canonical.relativize(file)
                else -> throw AccessDeniedException(file.toString(), null, "Not an active copied project file")
            }
            var target = alias.canonical
            for (part in relative) {
                target = target.resolve(part)
                if (Files.isSymbolicLink(target))
                    throw AccessDeniedException(target.toString(), null, "Linked copied output child")
            }
            if (target !in originals || realPath(requested) != target || realPath(target) != target ||
                !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || !isSingleLink(target)
            ) throw AccessDeniedException(file.toString(), null, "Not an active copied project file")
            return target
        }
        // A pass may be constructed before copyForPort. Bind it to this one
        // acquisition, not to whichever output happens to be active at write time.
        private class Slot {
            var lease: CopiedOutput? = null
            var expired = false
        }
        private var slot = Slot()
        internal val active: CopiedOutput? get() = slot.lease

        @JvmSynthetic
        internal fun bind(): () -> CopiedOutput? {
            val captured = slot
            return {
                check(!captured.expired) { "Expired project copy" }
                captured.lease
            }
        }

        private fun retireSlot() {
            slot.expired = true
            slot.lease = null
            slot = Slot()
        }

        @JvmSynthetic
        internal fun copyForPort(source: Path, destination: Path): AutoCloseable {
            check(eligible == null) { "This output is already in use" }
            val made = mutableMapOf<Path, Any>()
            val originalFiles = mutableSetOf<Path>()
            val (root, alias) = try {
                val requested = destination.toAbsolutePath().normalize()
                val canonical = copyFiles(source, destination, made, originalFiles)
                val pin = if (requested == canonical) null else AliasDestination(requested, canonical, directoryKey(canonical))
                requested to pin
            } catch (failure: Throwable) {
                retireSlot()
                throw failure
            }
            originals = originalFiles
            copyRoot = root
            eligible = made
            slot.lease = object : CopiedOutput {
                override fun writeString(path: Path, text: String) {
                    check(eligible === made) { "Expired project copy" }
                    if (alias == null) {
                        this@PortOutput.writeString(path, text, leaseBound = true)
                    } else {
                        check(!blocked && made.isEmpty())
                        val file = resolveAliasFile(path, alias)
                        // The user-selected alias is only a locator, never a permission loan.
                        // The ordinary write uses the pinned canonical file, not the alias.
                        Files.writeString(file, text, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                            LinkOption.NOFOLLOW_LINKS)
                    }
                }

                override fun replaceCopiedGroup(
                    sourceRoot: Path, edits: Map<Path, Pair<String, String>>, install: () -> Unit
                ): Boolean {
                    check(eligible === made) { "Expired project copy" }
                    if (alias != null) {
                        checkAliasDestination(alias)
                        check(!blocked && made.isEmpty())
                        return false // This copy never allows an aliased group to borrow permissions.
                    }
                    return this@PortOutput.replaceCopiedGroup(sourceRoot, edits, install, leaseBound = true)
                }
            }
            return AutoCloseable {
                if (eligible === made) {
                    eligible = null
                    retireSlot()
                    originals = emptySet()
                    copyRoot = null
                    blocked = false
                }
            }
        }

        /** Only an opted-in direct UTF-8 write may briefly need OWNER_WRITE. */
        @JvmSynthetic
        internal fun writeString(path: Path, text: String) = writeString(path, text, leaseBound = false)

        private fun writeString(path: Path, text: String, leaseBound: Boolean) {
            check(!blocked)
            val file = path.toAbsolutePath().normalize()
            val root = copyRoot
            if (leaseBound && (root == null || !file.startsWith(root) || file !in originals || file.toRealPath() != file)) {
                throw AccessDeniedException(file.toString(), null, "Not an active copied project file")
            }
            val key = eligible?.get(file)
            if (key == null) {
                if (leaseBound) {
                    check(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    Files.writeString(file, text, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                        LinkOption.NOFOLLOW_LINKS)
                } else {
                    Files.writeString(path, text) // Keep the original public-tip behavior for legacy callers.
                }
                return
            }
            // Only the original copy, under the output directory owned by this invocation.
            // Other passes can freely move, delete or replace files: nothing runs at scope
            // exit except discarding the index, and there is no lease across pass boundaries.
            val view = checkNotNull(posix(file))
            val before = view.readAttributes()
            val mode = before.permissions()
            if (OWNER_WRITE in mode) {
                // An earlier pass can legitimately replace the copy with a writable file.
                // Preserve that ordinary write, without borrowing permissions or creating a file.
                check(before.isRegularFile) { "Expected a regular project output: $file" }
                Files.writeString(path, text, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS)
                return
            }
            check(before.isRegularFile && before.fileKey() == key) { "Project copy changed identity: $file" }
            fun setOwnerWrite(enable: Boolean) {
                check(file.parent.toRealPath() == file.parent) { "Project copy directory changed: $file" }
                val current = view.readAttributes()
                check(current.isRegularFile && current.fileKey() == key) { "Project copy changed identity: $file" }
                val target = if (enable) mode + OWNER_WRITE else mode
                view.setPermissions(target)
                val after = view.readAttributes()
                check(after.isRegularFile && after.fileKey() == key && after.permissions() == target) {
                    "Cannot verify project copy permissions: $file"
                }
            }
            AutoCloseable { setOwnerWrite(false) }.use {
                setOwnerWrite(true)
                Files.writeString(file, text, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS)
            }
        }

        /**
         * Only an active, exclusively owned Port copy can opt into a joint installation.
         * The caller must check the entire transaction and throw on any failed install.
         * After a failure no further writes may use this scope, even if rollback succeeded.
         */
        @JvmSynthetic
        internal fun replaceCopiedGroup(
            sourceRoot: Path,
            edits: Map<Path, Pair<String, String>>,
            install: () -> Unit,
        ): Boolean = replaceCopiedGroup(sourceRoot, edits, install, leaseBound = false)

        private fun replaceCopiedGroup(
            sourceRoot: Path,
            edits: Map<Path, Pair<String, String>>,
            install: () -> Unit,
            leaseBound: Boolean,
        ): Boolean {
            val keys = eligible ?: return false
            check(!blocked)
            // Do not impose the read-only transaction's graph limits on ordinary writable projects.
            if (edits.keys.none { it in keys }) return false
            val base = checkNotNull(copyRoot)
            val root = sourceRoot.toAbsolutePath().normalize()
            if (base.toRealPath() != base || posix(base) == null) return false

            blocked = true
            require(root.startsWith(base) && edits.size > 1)
            val original = linkedMapOf<Path, PosixFileAttributes>()
            for ((file, texts) in edits) {
                check(file.isAbsolute && file.normalize() == file && file.startsWith(root) && (!leaseBound || file in originals))
                val before = verifiedCopy(file, texts.first)
                check(OWNER_WRITE in before.permissions() || keys[file] == before.fileKey()) {
                    "Unregistered read-only project copy: $file"
                }
                original[file] = before
            }

            install()
            check(eligible === keys && copyRoot == base && edits.keys == original.keys)
            val renew = linkedMapOf<Path, Any>()
            for ((file, before) in original) {
                val after = verifiedCopy(file, edits.getValue(file).second)
                check(before.fileKey() != after.fileKey() && before.permissions() == after.permissions()) {
                    "Cannot verify joint project replacement: $file"
                }
                if (OWNER_WRITE !in before.permissions()) {
                    check(keys[file] == before.fileKey())
                    renew[file] = checkNotNull(after.fileKey())
                }
            }
            // Never enroll a previously untracked path or renew a partial transaction.
            for ((file, key) in renew) check(keys.replace(file, key) != null)
            blocked = false
            return true
        }

        private fun verifiedCopy(file: Path, expected: String): PosixFileAttributes {
            check(file.toRealPath() == file)
            val view = checkNotNull(posix(file))
            val before = view.readAttributes()
            val bytes = expected.toByteArray(Charsets.UTF_8)
            check(before.isRegularFile && before.fileKey() != null && before.size() == bytes.size.toLong())
            Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use {
                check(it.readNBytes(bytes.size + 1).contentEquals(bytes)) { "Unexpected project content: $file" }
            }
            val after = view.readAttributes()
            check(after.isRegularFile && after.fileKey() == before.fileKey() &&
                after.size() == before.size() && after.permissions() == before.permissions())
            return after
        }
    }

    private fun posix(file: Path) =
        Files.getFileAttributeView(file, PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)

    private fun copyFiles(
        source: Path, destination: Path, copied: MutableMap<Path, Any>?, originals: MutableSet<Path>?
    ): Path {
        val root = source.toRealPath()
        val target = resolveDestination(destination)
        require(!target.startsWith(root)) { "Output must not be inside the source project" }
        require(!target.exists() || Files.list(target).use { it.findAny().isEmpty }) { "Output directory must be empty: $target" }
        // Preserve ordinary copy semantics for a destination reached through an alias.
        val track = copied?.takeIf { destination.toAbsolutePath().normalize() == target }
        val generated = setOf(".git", ".gradle", "build", "out", "run", "run-client", "run-server", "runs")
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                val parentBuild = dir.parent == root || dir.parent?.resolve("build.gradle")?.isRegularFile() == true ||
                    dir.parent?.resolve("build.gradle.kts")?.isRegularFile() == true
                if (dir != root && parentBuild && dir.name in generated) return FileVisitResult.SKIP_SUBTREE
                if (dir == root.resolve(".modporter/tmp")) return FileVisitResult.SKIP_SUBTREE
                target.resolve(root.relativize(dir)).createDirectories()
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!attrs.isSymbolicLink) { "Linked project input needs an explicit source copy: $file" }
                if (file.parent == root && file.name == ".git") return FileVisitResult.CONTINUE
                val output = target.resolve(root.relativize(file))
                val view = if (track != null && attrs.isRegularFile) posix(output) else null
                if (track != null && view != null) {
                    // Never enroll a pre-existing path. Merely copying does not grant write access.
                    Files.copy(file, output)
                    val actual = view.readAttributes()
                    val key = actual.fileKey()
                    if (actual.isRegularFile && key != null && attrs.fileKey() != null && key != attrs.fileKey() &&
                        OWNER_WRITE !in actual.permissions()) track[output] = key
                } else {
                    Files.copy(file, output, StandardCopyOption.REPLACE_EXISTING)
                }
                if (attrs.isRegularFile) originals?.add(output)
                return FileVisitResult.CONTINUE
            }
        })
        return target
    }

    private fun resolveDestination(destination: Path): Path {
        val absolute = destination.toAbsolutePath().normalize()
        // A new output can still be reached through a Windows short name, junction, or symlink.
        // Resolve the existing prefix before checking whether the output is inside the source.
        var existing = absolute
        while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = requireNotNull(existing.parent) { "Cannot resolve output directory: $absolute" }
        }
        return existing.toRealPath().resolve(existing.relativize(absolute))
    }
}

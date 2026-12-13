package com.modporter.core.pipeline

import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import kotlin.io.path.*

/** Copy project inputs, without carrying previous Gradle outputs or Minecraft worlds into a new port. */
object ProjectCopy {
    fun copy(source: Path, destination: Path) = copyFiles(source, destination, null)

    /**
     * One Port invocation's read-only copies, not a project-wide permission change.
     * Callers must exclusively control the output directory throughout this operation;
     * neither the empty-directory check nor this instance acquires an interprocess lock.
     * Creating a fresh PipelineOptions (including copy()) deliberately carries no such scope.
     */
    internal class PortOutput {
        private var eligible: Map<Path, Any>? = null

        @JvmSynthetic
        internal fun copyForPort(source: Path, destination: Path): AutoCloseable {
            check(eligible == null) { "This output is already in use" }
            val made = mutableMapOf<Path, Any>()
            copyFiles(source, destination, made)
            eligible = made
            return AutoCloseable { if (eligible === made) eligible = null }
        }

        /** Only an opted-in direct UTF-8 write may briefly need OWNER_WRITE. */
        @JvmSynthetic
        internal fun writeString(path: Path, text: String) {
            val file = path.toAbsolutePath().normalize()
            val key = eligible?.get(file)
            if (key == null) {
                Files.writeString(path, text)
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
    }

    private fun posix(file: Path) =
        Files.getFileAttributeView(file, PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)

    private fun copyFiles(source: Path, destination: Path, copied: MutableMap<Path, Any>?) {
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
                return FileVisitResult.CONTINUE
            }
        })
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

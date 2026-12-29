package com.modporter.core.pipeline

import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.*

/** Copy project inputs, without carrying previous Gradle outputs or Minecraft worlds into a new port. */
object ProjectCopy {
    fun copy(source: Path, destination: Path) = copy(source, destination, {})

    internal fun copy(source: Path, destination: Path, checkEntry: (Path) -> Unit,
                      created: ((Path) -> Unit)? = null) {
        val root = source.toRealPath()
        val target = resolveDestination(destination)
        require(!target.startsWith(root)) { "Output must not be inside the source project" }
        require(!target.exists() || Files.list(target).use { it.findAny().isEmpty }) { "Output directory must be empty: $target" }
        val generated = setOf(".git", ".gradle", "build", "out", "run", "run-client", "run-server", "runs")
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkEntry(dir)
                val parentBuild = dir.parent == root || dir.parent?.resolve("build.gradle")?.isRegularFile() == true ||
                    dir.parent?.resolve("build.gradle.kts")?.isRegularFile() == true
                if (dir != root && parentBuild && dir.name in generated) return FileVisitResult.SKIP_SUBTREE
                if (dir == root.resolve(".modporter/tmp")) return FileVisitResult.SKIP_SUBTREE
                val copy = target.resolve(root.relativize(dir))
                if (created == null) copy.createDirectories() else created(Files.createDirectory(copy))
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkEntry(file)
                require(!attrs.isSymbolicLink) { "Linked project input needs an explicit source copy: $file" }
                if (file.parent == root && file.name == ".git") return FileVisitResult.CONTINUE
                val copy = target.resolve(root.relativize(file))
                if (created == null) Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING)
                else created(Files.copy(file, copy))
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

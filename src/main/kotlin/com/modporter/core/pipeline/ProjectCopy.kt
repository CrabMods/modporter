package com.modporter.core.pipeline

import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.*

/** Copy project inputs, without carrying previous Gradle outputs or Minecraft worlds into a new port. */
object ProjectCopy {
    fun copy(source: Path, destination: Path) = copyInputs(source, destination, false)

    internal fun copyInputs(source: Path, destination: Path?, strict: Boolean) {
        if (strict) OwnedPaths.check(source)
        val root = source.toRealPath()
        val target = destination?.let(::resolveDestination)
        if (target != null) {
            require(!target.startsWith(root)) { "Output must not be inside the source project" }
            require(!target.exists() || Files.list(target).use { it.findAny().isEmpty }) { "Output directory must be empty: $target" }
        }
        val generated = setOf(".git", ".gradle", "build", "out", "run", "run-client", "run-server", "runs")
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (strict) OwnedPaths.checkEntry(dir, attrs)
                val parentBuild = dir != root && (dir.parent == root ||
                    dir.parent.resolve("build.gradle").isRegularFile(LinkOption.NOFOLLOW_LINKS) ||
                    dir.parent.resolve("build.gradle.kts").isRegularFile(LinkOption.NOFOLLOW_LINKS))
                if (dir != root && parentBuild && dir.name in generated) return FileVisitResult.SKIP_SUBTREE
                if (dir == root.resolve(".modporter/tmp")) return FileVisitResult.SKIP_SUBTREE
                target?.resolve(root.relativize(dir))?.createDirectories()
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (strict) OwnedPaths.checkEntry(file, attrs)
                require(!attrs.isSymbolicLink) { "Linked project input needs an explicit source copy" }
                if (file.parent == root && file.name == ".git") return FileVisitResult.CONTINUE
                if (target != null) Files.copy(file, target.resolve(root.relativize(file)), StandardCopyOption.REPLACE_EXISTING)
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

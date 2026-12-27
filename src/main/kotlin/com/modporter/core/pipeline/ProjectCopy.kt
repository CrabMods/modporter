package com.modporter.core.pipeline

import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.*

/** Copy project inputs, without carrying previous Gradle outputs or Minecraft worlds into a new port. */
object ProjectCopy {
    fun copy(source: Path, destination: Path) {
        val root = source.toRealPath()
        val target = resolveDestination(destination)
        require(!target.startsWith(root)) { "Output must not be inside the source project" }
        require(!target.exists() || Files.list(target).use { it.findAny().isEmpty }) { "Output directory must be empty: $target" }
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
                Files.copy(file, target.resolve(root.relativize(file)), StandardCopyOption.REPLACE_EXISTING)
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** Reports must not themselves mutate a source or output project, including via a linked parent. */
    fun checkReports(source: Path, output: Path?, reports: List<Path>) {
        val roots = listOfNotNull(source.toRealPath(), output?.let(::resolveDestination))
        val files = reports.map { report ->
            val path = resolveDestination(report)
            require(roots.none { path.startsWith(it) } && !Files.isSymbolicLink(report)) {
                "Write migration reports outside the source and output projects"
            }
            path
        }
        require(files.distinct().size == files.size) { "Report files must be distinct" }
    }

    /** Work on a private sibling. Even a missing chain of output parents appears only on clean commit. */
    fun runStaged(source: Path, output: Path, run: (Path) -> PipelineResult): PipelineResult {
        val target = resolveDestination(output)
        require(!target.startsWith(source.toRealPath())) { "Output must not be inside the source project" }
        val existed = target.exists()
        require(!existed || target.isDirectory() && Files.list(target).use { it.findAny().isEmpty }) {
            "Output directory must be empty"
        }
        val parent = generateSequence(target.parent) { it.parent }.first { it.exists() }
        val relative = parent.relativize(target)
        val scratch = Files.createTempDirectory(parent, ".modporter-port-")
        try {
            val project = scratch.resolve(relative)
            copy(source, project)
            val result = run(project)
            val committed = result.publication == null || result.publication == PublicationStatus.COMMITTED
            if (result.totalErrors == 0 && result.totalSkipped == 0 && committed) {
                val top = relative.getName(0)
                // Never merge into a destination created by another invocation.
                if (existed) {
                    require(Files.list(target).use { it.findAny().isEmpty }) { "Output is no longer empty" }
                    Files.move(project, target, StandardCopyOption.REPLACE_EXISTING)
                } else {
                    Files.move(scratch.resolve(top), parent.resolve(top))
                }
            }
            return result
        } finally {
            Files.walk(scratch).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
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

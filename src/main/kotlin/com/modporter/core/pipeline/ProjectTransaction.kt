package com.modporter.core.pipeline

import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes

/** Opt-in for routes that transform existing files and validate the resulting project together. */
interface TransactionalPass : Pass

object ProjectFiles {
    private val noFollow = LinkOption.NOFOLLOW_LINKS

    private fun checkEntry(path: Path, attrs: BasicFileAttributes) {
        require(!attrs.isSymbolicLink && (attrs.isDirectory || attrs.isRegularFile)) {
            "Project contains a link or special file"
        }
        if (path.fileSystem.separator == "\\") {
            val flags = Files.getAttribute(path, "dos:attributes", noFollow) as Int
            require(flags and 0x400 == 0) { "Project contains a reparse point" }
        }
    }

    fun checked(path: Path): Path {
        val absolute = path.toAbsolutePath()
        require(absolute.none { it.toString() == ".." }) { "Parent traversal in project path" }
        var prefix = requireNotNull(absolute.root)
        for (part in absolute.normalize()) {
            prefix = prefix.resolve(part)
            val attrs = try {
                Files.readAttributes(prefix, BasicFileAttributes::class.java, noFollow)
            } catch (_: NoSuchFileException) {
                break
            }
            checkEntry(prefix, attrs)
        }
        return absolute.normalize()
    }

    fun child(root: Path, relative: String): Path {
        require(relative.isNotBlank() && relative == relative.trim() &&
            relative.none { it == '\\' || it == ':' || it.code < 32 || it == '$' } &&
            relative.split('/').none { it.isEmpty() || it == ".." || it.endsWith(' ') || it != "." && it.endsWith('.') }
        ) { "Unsafe or computed project-relative path" }
        val base = checked(root)
        val path = base.resolve(relative).normalize()
        require(path.startsWith(base) && path != base) { "Path outside project" }
        return checked(path)
    }

    fun verifyTree(directory: Path) {
        val root = checked(directory)
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkEntry(dir, attrs)
                if (dir.parent == root && dir.fileName.toString() in setOf(".git", ".gradle", "build", "out", "run", "runs", "run-client", "run-server")) {
                    return FileVisitResult.SKIP_SUBTREE
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkEntry(file, attrs)
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** No truncation through links. Stage complete replacements and retain originals until the last move. */
    fun replace(root: Path, edits: Map<Path, ByteArray>, afterMove: (Int) -> Unit = {}) {
        if (edits.isEmpty()) return
        val base = checked(root)
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val installed = mutableListOf<Path>()
        try {
            for ((file, bytes) in edits) {
                require(file.startsWith(base) && checked(file) == file && Files.isRegularFile(file, noFollow))
                val temp = Files.createTempFile(file.parent, ".modporter-stage-", ".tmp")
                staged[file] = temp
                Files.copy(file, temp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES, noFollow)
                Files.write(temp, bytes, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, noFollow)
                val backup = Files.createTempFile(file.parent, ".modporter-original-", ".tmp")
                backups[file] = backup
                Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES, noFollow)
            }
            for ((file, temp) in staged) {
                require(Files.mismatch(checked(file), checked(backups.getValue(file))) == -1L) { "Project changed during publication" }
                Files.move(checked(temp), file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                installed.add(file)
                afterMove(installed.size)
            }
        } catch (failure: Throwable) {
            for (file in installed.asReversed()) {
                val original = backups.remove(file)!!
                try {
                    Files.move(checked(original), checked(file), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (rollback: Throwable) {
                    // Keep this backup for recovery even if the filesystem itself stopped accepting writes.
                    failure.addSuppressed(rollback)
                }
            }
            throw failure
        } finally {
            (staged.values + backups.values).forEach { Files.deleteIfExists(checked(it)) }
        }
    }
}

/** Each pass sees the previous pass's proposed bytes. No user project is touched until all gates finish. */
object ProjectTransaction {
    fun run(source: Path, output: Path?, preview: Boolean, afterMove: (Int) -> Unit = {},
            transform: (Path) -> PipelineResult): PipelineResult {
        val root = ProjectFiles.checked(source)
        ProjectFiles.verifyTree(root)
        val target = output?.let(ProjectFiles::checked) ?: root
        val separate = target != root && !preview
        if (separate) {
            require(!target.startsWith(root) && !root.startsWith(target)) { "Overlapping input and output" }
            require(!Files.exists(target) || Files.list(target).use { it.findAny().isEmpty }) { "Output must be empty" }
        }
        val parent = if (separate) generateSequence(target.parent) { it.parent }.first { Files.isDirectory(it) }
            else Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
        require(!parent.startsWith(root)) { "Cannot stage inside the input" }
        val scratch = Files.createTempDirectory(parent, "modporter-stage-")
        try {
            val project = scratch.resolve("project")
            ProjectCopy.copy(root, project)
            val result = transform(project)
            val failed = result.totalErrors != 0 || result.totalSkipped != 0
            fun relative(path: Path) = if (path.startsWith(project)) project.relativize(path) else path
            val report = result.copy(dryRun = preview, passResults = result.passResults.map { pass ->
                pass.copy(
                    changes = if (failed) emptyList() else pass.changes.map { it.copy(file = relative(it.file)) },
                    hiddenRuleChanges = if (failed) emptyMap() else pass.hiddenRuleChanges,
                    acceptedMatches = if (failed) emptyList() else pass.acceptedMatches,
                    refusals = pass.refusals.map { it.copy(file = relative(it.file)) },
                    fallbacks = pass.fallbacks.map { it.copy(file = relative(it.file)) },
                )
            })
            if (failed || preview) return report
            ProjectFiles.verifyTree(project)
            if (separate) {
                afterMove(1) // Last fault boundary before the single atomic publication.
                val missing = generateSequence(target.parent) { it.parent }.takeWhile { !Files.exists(it) }.toList()
                val created = mutableListOf<Path>()
                val existed = Files.exists(target)
                try {
                    for (dir in missing.asReversed()) created.add(Files.createDirectory(ProjectFiles.checked(dir)))
                    if (existed) Files.delete(ProjectFiles.checked(target)) // only succeeds for an empty directory
                    try {
                        Files.move(project, ProjectFiles.checked(target), StandardCopyOption.ATOMIC_MOVE)
                    } catch (failure: Throwable) {
                        if (existed) Files.createDirectory(ProjectFiles.checked(target))
                        throw failure
                    }
                } finally {
                    if (Files.exists(project)) created.asReversed().forEach { Files.delete(ProjectFiles.checked(it)) }
                }
            } else {
                val edits = linkedMapOf<Path, ByteArray>()
                Files.walk(project).use { paths ->
                    paths.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.sorted().forEach { file ->
                        val original = ProjectFiles.checked(root.resolve(project.relativize(file)))
                        if (Files.mismatch(original, file) != -1L) edits[original] = Files.readAllBytes(file)
                    }
                }
                ProjectFiles.replace(root, edits, afterMove)
            }
            return report
        } finally {
            Files.walk(scratch).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}

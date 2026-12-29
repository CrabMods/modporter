package com.modporter.rules.fabric1211to1201

import com.modporter.core.pipeline.ProjectFileJournal
import com.modporter.core.pipeline.PassResult
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Route-local project confinement, atomic replacement, and host-path report redaction. */
internal object Fabric1211To1201ProjectFiles {
    private val noFollow = LinkOption.NOFOLLOW_LINKS
    private val ignoredRoots = setOf(".git", ".gradle", "build", "out", "run", "runs", "run-client", "run-server")
    private val hostPathRx = Regex("""(?i)(?:\b[a-z]:[\\/]|\\\\|file:/+|(?<![a-z0-9_./])/(?!/))[^\r\n`"<>|]*""")
    private val secretRx = Regex("""(?i)(password|secret|credential|access[_-]?token|api[_-]?key|token)\s*["']?\s*[:=]""")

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
        require(
            relative.isNotBlank() &&
                relative == relative.trim() &&
                relative.none { it == '\\' || it == ':' || it.code < 32 || it == '$' } &&
                relative.split('/').none { it.isEmpty() || it == ".." || it.endsWith(' ') || (it != "." && it.endsWith('.')) }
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
                if (dir.parent == root && dir.fileName.toString() in ignoredRoots) {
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

    fun replace(
        journal: ProjectFileJournal,
        edits: Map<Path, ByteArray>,
        beforeCleanup: (Path) -> Unit,
        afterMove: (Int) -> Unit,
    ): Int = journal.commit(
        edits,
        before = { step, path -> if (step == ProjectFileJournal.Step.CLEANUP) beforeCleanup(path) },
        afterInstall = afterMove,
    )

    fun cleanText(value: String): String {
        val singleLine = value.substringBefore('\n').substringBefore('\r')
        val secretHit = secretRx.find(singleLine)
        val trimmed = if (secretHit != null) singleLine.take(secretHit.range.first) + "[redacted]" else singleLine
        return hostPathRx.replace(trimmed, "<path>")
    }

    fun relativePath(root: Path, path: Path): Path {
        val raw = path.toString().replace('\\', '/')
        if (Regex("""(?i)^(?:[a-z]:/|//)""").containsMatchIn(raw)) {
            return Path.of(raw.substringAfterLast('/').ifBlank { "<project>" })
        }
        val normRoot = root.toAbsolutePath().normalize()
        val normPath = if (path.isAbsolute) path.normalize() else normRoot.resolve(path).normalize()
        return if (normPath == normRoot) {
            Path.of(".")
        } else if (normPath.startsWith(normRoot)) {
            normRoot.relativize(normPath)
        } else {
            Path.of(raw.substringAfterLast('/').ifBlank { "<project>" })
        }
    }

    fun redactReport(root: Path, result: PassResult): PassResult = result.copy(
        changes = result.changes.map {
            it.copy(
                file = relativePath(root, it.file),
                description = cleanText(it.description),
                before = cleanText(it.before),
                after = cleanText(it.after),
            )
        },
        refusals = result.refusals.map {
            it.copy(file = relativePath(root, it.file), reason = cleanText(it.reason))
        },
        fallbacks = result.fallbacks.map {
            it.copy(file = relativePath(root, it.file), reason = cleanText(it.reason))
        },
        errors = result.errors.map(::cleanText),
        skipped = result.skipped.map(::cleanText),
        notes = result.notes.map { it.copy(section = cleanText(it.section), text = cleanText(it.text)) },
    )
}

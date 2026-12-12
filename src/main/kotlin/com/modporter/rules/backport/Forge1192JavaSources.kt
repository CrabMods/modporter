package com.modporter.rules.backport

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Read-only views are shared by the Java passes. A closed-world rewrite
 * must also establish that no linked or additional source owns those names. */
internal object Forge1192JavaSources {
    fun readSources(root: Path): Map<Path, String> {
        val main = root.resolve("src/main/java")
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return emptyMap()
        return Files.walk(main).use { files ->
            files.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                .sorted().toList().associateWith { it.readText() }
        }
    }

    fun closedRoot(root: Path): Boolean {
        val src = root.resolve("src")
        val main = src.resolve("main")
        val java = main.resolve("java")
        if (listOf(src, main, java).any { Files.isSymbolicLink(it) }) return false
        if (listOf("kotlin", "groovy", "scala").any { Files.exists(main.resolve(it)) }) return false
        return Files.walk(src).use { entries ->
            entries.noneMatch { path ->
                Files.isSymbolicLink(path) || (!path.startsWith(java) &&
                    path.fileName.toString().substringAfterLast('.', "") in setOf("java", "kt", "scala", "groovy"))
            }
        }
    }

    /** Snapshot conventional Java-only source sets as a single owner graph.
     * Only the main source set may be changed. Other source sets are witnesses
     * to declarations and dispatch, not extra rewrite targets. */
    fun snapshotWithPeers(root: Path): Map<Path, String>? {
        val src = root.resolve("src")
        if (!Files.isDirectory(src, NOFOLLOW_LINKS) ||
            !Files.isDirectory(src.resolve("main/java"), NOFOLLOW_LINKS)) return null
        val graph = linkedMapOf<Path, String>()
        val sourceSet = Regex("[A-Za-z][A-Za-z0-9_]*")
        return Files.walk(src).use { entries ->
            for (path in entries.sorted().toList()) {
                if (Files.isSymbolicLink(path)) return null
                val relative = src.relativize(path)
                if (relative.nameCount == 2 && relative.getName(1).toString() in setOf("kotlin", "groovy", "scala"))
                    return null
                if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) continue
                val ext = path.fileName.toString().substringAfterLast('.', "")
                if (ext in setOf("kt", "kts", "groovy", "scala", "class", "jar")) return null
                if (ext != "java") continue
                if (relative.nameCount < 3 || !sourceSet.matches(relative.getName(0).toString()) ||
                    relative.getName(1).toString() != "java") return null
                graph[path] = path.readText()
            }
            graph
        }
    }

    fun publishMainWithPeers(root: Path, before: Map<Path, String>, after: Map<Path, String>): Boolean {
        val main = root.resolve("src/main/java")
        if (!after.keys.all { it.startsWith(main) }) return false
        return publishIfStable(before, after) { snapshotWithPeers(root) == before }
    }

    /** Stage all files, recheck the whole input graph, then atomically replace
     * each path. If publication fails, restore only our own unchanged writes. */
    fun publish(root: Path, before: Map<Path, String>, after: Map<Path, String>): Boolean =
        publishIfStable(before, after) { closedRoot(root) && readSources(root) == before }

    private fun publishIfStable(
        before: Map<Path, String>, after: Map<Path, String>, stable: () -> Boolean,
    ): Boolean {
        if (!before.keys.containsAll(after.keys) || !stable()) return false
        val staged = linkedMapOf<Path, Path>()
        val published = mutableListOf<Path>()
        try {
            for ((file, content) in after) {
                val tmp = Files.createTempFile(file.parent, ".modporter-source-", ".pending")
                staged[file] = tmp
                Files.copy(file, tmp, NOFOLLOW_LINKS, COPY_ATTRIBUTES, REPLACE_EXISTING)
                if (!Files.isRegularFile(tmp, NOFOLLOW_LINKS) || tmp.readText() != before[file]) return false
                tmp.writeText(content)
            }
            if (!stable()) return false
            for ((file, tmp) in staged) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || file.readText() != before[file])
                    throw IOException("Java source changed before publication: $file")
                Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING)
                published.add(file)
            }
            return true
        } catch (e: Exception) {
            for (file in published.asReversed()) {
                try {
                    if (Files.isRegularFile(file, NOFOLLOW_LINKS) && file.readText() == after[file]) {
                        val tmp = staged.getValue(file)
                        Files.copy(file, tmp, NOFOLLOW_LINKS, COPY_ATTRIBUTES)
                        if (!Files.isRegularFile(tmp, NOFOLLOW_LINKS)) throw IOException("Linked rollback path: $file")
                        tmp.writeText(before.getValue(file))
                        Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                } catch (rollback: Exception) {
                    e.addSuppressed(rollback)
                }
            }
            throw e
        } finally {
            staged.values.forEach(Files::deleteIfExists)
        }
    }
}

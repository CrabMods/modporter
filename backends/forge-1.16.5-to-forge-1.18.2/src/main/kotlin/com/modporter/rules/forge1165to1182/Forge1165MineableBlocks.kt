package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

/**
 * Only the non-replacing mineable append for fresh stock metal copies.
 * An existing tag is never merged or overwritten. A target replay must
 * contain exactly the bytes proved by its typed registration graph.
 */
internal class Forge1165MineableBlocks(root: Path, keys: Set<String>, val fresh: Boolean) {
    companion object {
        const val profile = "forge-native-java-attached-blocks-and-tools-v1"
        fun target(root: Path): Path = root.resolve("src/main/resources/data/minecraft/tags/blocks/mineable/pickaxe.json")
    }

    val path = target(root)
    val text = keys.sorted().joinToString(",", "{\"replace\":false,\"values\":[", "]}\n") { key ->
        require(key.matches(Regex("[a-z][a-z0-9_]{1,63}:[a-z0-9_./-]{1,128}")))
        "\"$key\""
    }
    private val parents = generateSequence(path.parent) { if (it == root) null else it.parent }.toList().asReversed()
    private val identity = linkedMapOf<Path, Any>()
    private var fileKey: Any? = null

    init {
        require(keys.size in 1..127 && parents.first() == root)
        for (dir in parents) {
            if (Files.notExists(dir, NOFOLLOW_LINKS)) break
            identity[dir] = key(dir, true)
        }
        if (!fresh) fileKey = key(path, false)
        verify()
    }

    private fun key(p: Path, directory: Boolean): Any {
        val attrs = Files.readAttributes(p, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(!attrs.isSymbolicLink && p.toRealPath() == p &&
            (if (directory) attrs.isDirectory else attrs.isRegularFile)) { "Redirected tool-tag path: $p" }
        return requireNotNull(attrs.fileKey()) { "No physical file identity for $p" }
    }

    private fun verifyDirectories() {
        for ((dir, expected) in identity) require(key(dir, true) == expected) { "Tool-tag directory changed: $dir" }
    }

    private fun matches(file: Path, expected: Any) = key(file, false) == expected &&
        Forge1165TranslatableConstructorPass.readNativeInput(file, 32_768) == text && key(file, false) == expected

    fun verify() {
        verifyDirectories()
        val expected = fileKey
        if (expected == null) {
            require(fresh && Files.notExists(path, NOFOLLOW_LINKS)) { "A preexisting tool tag needs review" }
        } else {
            require(identity.size == parents.size && matches(path, expected)) { "Missing or edited tool tag: $path" }
        }
    }

    fun publish(writer: Forge1165NamespaceWriteback, edits: List<Forge1165NamespaceWriteback.Plan>,
                verifyGraph: (Set<Path>, Boolean) -> Unit): Forge1165NamespaceWriteback.Outcome {
        require(edits.size == 2)
        return publishBound(writer, edits, edits.map { it.path }.toSet(), verifyGraph)
    }

    /** Publish the append first. The Java writer still owns every replacement
     * when it checks the postimages, including the tag. Never publish a subset
     * of a proved graph, even when it contains more than two producers.
     */
    fun publishBound(writer: Forge1165NamespaceWriteback, edits: List<Forge1165NamespaceWriteback.Plan>,
                     expected: Set<Path>, verifyGraph: (Set<Path>, Boolean) -> Unit): Forge1165NamespaceWriteback.Outcome {
        require(fresh && fileKey == null && expected.size in 2..80 && path !in expected &&
            edits.size == expected.size && edits.map { it.path }.toSet() == expected) {
            "A tool tag requires the complete typed edit set"
        }
        val created = mutableListOf<Path>()
        val errors = mutableListOf<String>()
        var written = emptySet<Path>()
        try {
            verify()
            for (dir in parents.drop(identity.size)) {
                verifyDirectories()
                Files.createDirectory(dir)
                identity[dir] = key(dir, true)
                created.add(dir)
            }
            verify()
            val temp = Files.createTempFile(path.parent, ".modporter-block-", ".post")
            val post = key(temp, false)
            try {
                Files.writeString(temp, text, NOFOLLOW_LINKS, WRITE, TRUNCATE_EXISTING)
                verifyDirectories()
                require(matches(temp, post)) { "Cannot seal tool tag" }
                // createLink is exclusive. An input appearing late is never replaced.
                Files.createLink(path, temp)
                fileKey = post
            } finally {
                verifyDirectories()
                require(key(temp, false) == post) { "Tool-tag staging ownership changed: $temp" }
                Files.delete(temp)
            }
            verify()
            val result = writer.publishChecked(edits, verifyGraph)
            errors.addAll(result.errors)
            written = result.written
            if (written.size == edits.size) return result.copy(written = written + setOf(path))
        } catch (e: Exception) {
            errors.add(e.message ?: "Could not install tool tag")
        }
        fun undo(file: Path, action: () -> Unit) {
            try {
                action()
                Files.delete(file)
            } catch (e: Exception) {
                errors.add("Not removing changed or occupied tool-tag path $file: " + e.message)
            }
        }
        if (fileKey != null) undo(path) { verify() }
        for (dir in created.asReversed()) {
            undo(dir) { verifyDirectories() }
            identity.remove(dir)
        }
        return Forge1165NamespaceWriteback.Outcome(written, errors)
    }
}

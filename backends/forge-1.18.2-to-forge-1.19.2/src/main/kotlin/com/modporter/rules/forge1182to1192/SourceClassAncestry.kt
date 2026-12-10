package com.modporter.rules.forge1182to1192

import javassist.bytecode.ClassFile
import javassist.bytecode.InnerClassesAttribute
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarFile

/**
 * Optional, operator-attested source classpath for the current offline route.
 * Only class-file metadata is read: jar classes, plugins and annotation processors
 * are never loaded or executed. The manifest binds each path to the actual bytes.
 */
internal class SourceClassAncestry private constructor(private val jars: List<Path>) {
    fun hasNoMemberTypeShadow(
        sourceName: String, forbidden: Set<String>, nativeLeaves: Set<String>, authorSourceInPackage: (String) -> Boolean,
    ): Boolean = try {
        val seen = mutableSetOf<String>()
        val open = mutableSetOf<String>()
        fun walk(name: String): Boolean {
            if (authorSourceInPackage(name.substringBeforeLast('.'))) return false
            if (name in open || seen.size >= 128) return false
            if (name in seen) return true
            open += name
            val entry = read(name)
            if (name in nativeLeaves) {
                // A shadow classpath artifact cannot replace an assumed native root.
                if (entry != null) return false
            } else {
                val type = entry ?: return false
                val inner = type.getAttribute(InnerClassesAttribute.tag) as? InnerClassesAttribute
                if (inner != null && (0 until inner.tableLength()).any {
                    inner.outerClass(it) == name && inner.innerName(it) in forbidden
                }) return false
                if (!listOfNotNull(type.superclass, *type.interfaces).all(::walk)) return false
            }
            open -= name
            seen += name
            return true
        }

        // For a source name like a.b.Outer.Inner, at most one binary spelling may exist.
        val parts = sourceName.split('.')
        val names = (1 until parts.size).map { i ->
            parts.take(i).joinToString(".") + "." + parts.drop(i).joinToString("$")
        }.distinct()
        val selected = names.filter { read(it) != null }.singleOrNull()
        fun memberChain(name: String): Boolean {
            val outer = name.substringBeforeLast('$', "")
            if (outer.isEmpty()) return true
            val enclosing = read(outer) ?: return false
            val inner = enclosing.getAttribute(InnerClassesAttribute.tag) as? InnerClassesAttribute ?: return false
            return (0 until inner.tableLength()).any {
                inner.innerClass(it) == name && inner.outerClass(it) == outer &&
                    inner.innerName(it) == name.substringAfterLast('$')
            } && memberChain(outer)
        }
        selected != null && memberChain(selected) && walk(selected)
    } catch (_: Exception) {
        false
    }

    private fun read(name: String): ClassFile? {
        val key = name.replace('.', '/') + ".class"
        var result: ClassFile? = null
        for (path in jars) JarFile(path.toFile(), false).use { jar ->
            require(!jar.isMultiRelease && jar.size() <= 100_000)
            val entries = jar.entries().asSequence().filter { it.name == key }.take(2).toList()
            if (entries.isEmpty()) return@use
            require(entries.size == 1 && result == null)
            val entry = entries.single()
            require(entry.size in 1..1_048_576)
            DataInputStream(jar.getInputStream(entry).buffered()).use { input ->
                val file = ClassFile(input)
                require(file.name == name)
                result = file
            }
        }
        return result
    }

    companion object {
        const val MANIFEST_PROPERTY = "modporter.forge1182.sourceClasspathManifest"
        fun fromProperty(): SourceClassAncestry? {
            return try {
                val path = System.getProperty(MANIFEST_PROPERTY)?.let { Path.of(it) } ?: return null
                if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) !in 1..65_536) return null
                val rows = Files.readAllLines(path).filter { it.isNotBlank() }
                if (rows.isEmpty() || rows.size > 32) return null
                var totalBytes = 0L
                val paths = rows.map { row ->
                    val fields = row.split('\t', limit = 2)
                    require(fields.size == 2 && fields[0].matches(Regex("[0-9a-f]{64}")))
                    val jar = Path.of(fields[1])
                    require(jar.isAbsolute && Files.isRegularFile(jar, NOFOLLOW_LINKS))
                    val size = Files.size(jar)
                    require(size in 1..268_435_456)
                    totalBytes += size
                    require(totalBytes <= 268_435_456)
                    val digest = MessageDigest.getInstance("SHA-256")
                    Files.newInputStream(jar).use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                    require(java.util.HexFormat.of().formatHex(digest.digest()) == fields[0])
                    jar
                }
                require(paths.distinct().size == paths.size)
                SourceClassAncestry(paths)
            } catch (_: Exception) {
                null
            }
        }
    }
}

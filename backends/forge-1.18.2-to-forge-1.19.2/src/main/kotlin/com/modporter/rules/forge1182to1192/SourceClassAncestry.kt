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
    internal enum class ExpressionOwner { CLEAR, VALUE_SHADOW, UNVERIFIED }

    fun hasNoMemberTypeShadow(
        sourceName: String, forbidden: Set<String>, nativeLeaves: Set<String>, authorSourceInPackage: (String) -> Boolean,
    ): Boolean =
        expressionOwner(sourceName, forbidden, emptySet(), nativeLeaves, authorSourceInPackage) == ExpressionOwner.CLEAR

    /** Fully verify the same class graph before treating a field as an explicit hold witness. */
    fun expressionOwner(
        sourceName: String, forbiddenTypes: Set<String>, forbiddenValues: Set<String>, nativeLeaves: Set<String>,
        authorSourceInPackage: (String) -> Boolean,
    ): ExpressionOwner = try {
        val seen = mutableSetOf<String>()
        val open = mutableSetOf<String>()
        var inheritedValue = false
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
                    inner.outerClass(it) == name && inner.innerName(it) in forbiddenTypes
                }) return false
                if (forbiddenValues.isNotEmpty() && type.fields.any { it.name.javaLookupKey() in forbiddenValues })
                    inheritedValue = true
                if (!listOfNotNull(type.superclass, *type.interfaces).all(::walk)) return false
            }
            open -= name
            seen += name
            return true
        }

        val selected = resolve(sourceName)
        when {
            selected == null || !walk(selected) -> ExpressionOwner.UNVERIFIED
            inheritedValue -> ExpressionOwner.VALUE_SHADOW
            else -> ExpressionOwner.CLEAR
        }
    } catch (_: Exception) {
        ExpressionOwner.UNVERIFIED
    }

    /**
     * Prove a method still reaches the exact native ancestor. An unknown ancestor,
     * an introduced interface, or either old/new descriptor in a supplemental
     * class makes the binding ambiguous. Class-file names may be SRG, so match
     * the descriptor even if its method name is obfuscated.
     */
    fun inheritsUntouchedNativeMethod(
        sourceName: String, nativeBase: String, descriptors: Set<String>,
        authorSourceInPackage: (String) -> Boolean,
    ): Boolean = try {
        var name = resolve(sourceName) ?: error("Unknown source parent")
        val seen = mutableSetOf<String>()
        while (name != nativeBase) {
            require(seen.size < 32 && seen.add(name) && !authorSourceInPackage(name.substringBeforeLast('.')))
            val type = read(name) ?: error("Unresolved source ancestor")
            require(type.interfaces.isEmpty() && type.methods.none { it.descriptor in descriptors })
            name = type.superclass ?: error("No native ancestor")
        }
        !authorSourceInPackage(nativeBase.substringBeforeLast('.')) && read(nativeBase) == null
    } catch (_: Exception) {
        false
    }

    private fun resolve(sourceName: String): String? {
        // For a source name like a.b.Outer.Inner, at most one binary spelling may exist.
        val parts = sourceName.split('.')
        val names = (1 until parts.size).map { i ->
            parts.take(i).joinToString(".") + "." + parts.drop(i).joinToString("$")
        }.distinct()
        val selected = names.filter { read(it) != null }.singleOrNull() ?: return null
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
        return selected.takeIf(::memberChain)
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

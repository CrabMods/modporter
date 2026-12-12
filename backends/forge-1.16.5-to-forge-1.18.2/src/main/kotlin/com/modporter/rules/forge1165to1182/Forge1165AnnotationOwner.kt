package com.modporter.rules.forge1165to1182

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import javax.tools.*

/**
 * A separately built constant producer, not a second application classpath.
 * Only its original class bytes are made visible to the old compiler. The
 * digest identifies a user-supplied input; it does not certify its origin.
 * Recheck the same file before publication. No class is defined or executed.
 */
internal class Forge1165AnnotationOwner private constructor(
    val name: String, private val path: Path, private val bytes: ByteArray,
) {
    companion object {
        fun read(root: Path, rows: List<String>): Forge1165AnnotationOwner {
            require(rows.size == 3) { "Expected one separate compiled owner, its file and SHA-256" }
            val (name, location, hash) = rows
            require(name.length in 3..240 && name.split('.').size >= 2 &&
                name.substringBefore('.') !in setOf("java", "javax", "sun", "jdk", "kotlin") &&
                listOf("com.sun.", "net.minecraft.", "net.minecraftforge.").none { name.startsWith(it) } &&
                name.split('.').all { Regex("[A-Za-z_][A-Za-z_0-9]*").matches(it) })
            val file = Path.of(location)
            require(file.isAbsolute && file.normalize() == file && !file.startsWith(root) &&
                file.endsWith(name.replace('.', '/') + ".class"))
            val body = binary(file)
            require(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)) == hash) {
                "Compiled annotation owner does not match the selected bytes"
            }
            return Forge1165AnnotationOwner(name, file, body)
        }

        private fun binary(file: Path): ByteArray {
            require(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file)
            val size = Files.size(file)
            require(size in 32..262144)
            val data = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(size.toInt() + 1) }
            require(data.size.toLong() == size && data.slice(0..3) == listOf(0xca, 0xfe, 0xba, 0xbe).map { it.toByte() } &&
                data[6].toInt() == 0 && data[7].toInt() == 52) { "Expected the original Java 8 class file" }
            return data
        }
    }

    fun verify() {
        require(binary(path).contentEquals(bytes)) { "Compiled annotation owner changed" }
    }

    fun compiler(delegate: StandardJavaFileManager): JavaFileManager {
        val folder = name.substringBeforeLast('.')
        val source = object : SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.CLASS) {
            override fun openInputStream() = ByteArrayInputStream(bytes)
        }
        return object : ForwardingJavaFileManager<StandardJavaFileManager>(delegate) {
            override fun list(location: JavaFileManager.Location, packageName: String,
                              kinds: MutableSet<JavaFileObject.Kind>, recurse: Boolean): Iterable<JavaFileObject> {
                val entries = super.list(location, packageName, kinds, recurse)
                if (location != StandardLocation.CLASS_PATH || packageName != folder || JavaFileObject.Kind.CLASS !in kinds)
                    return entries
                val items = entries.toList()
                require(items.none { delegate.inferBinaryName(location, it) == name })
                return items + source
            }
            override fun inferBinaryName(location: JavaFileManager.Location, file: JavaFileObject): String? =
                if (file === source) name else super.inferBinaryName(location, file)
            override fun getJavaFileForInput(location: JavaFileManager.Location, className: String,
                                              kind: JavaFileObject.Kind): JavaFileObject? {
                if (location != StandardLocation.CLASS_PATH || kind != JavaFileObject.Kind.CLASS || className != name)
                    return super.getJavaFileForInput(location, className, kind)
                require(super.getJavaFileForInput(location, className, kind) == null)
                return source
            }
            override fun isSameFile(a: FileObject, b: FileObject) =
                if (a === source || b === source) a === b else super.isSameFile(a, b)
        }
    }
}

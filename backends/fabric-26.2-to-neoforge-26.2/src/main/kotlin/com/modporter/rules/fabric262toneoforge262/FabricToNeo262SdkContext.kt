package com.modporter.rules.fabric262toneoforge262

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.registry.SdkPair
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlin.io.path.isDirectory

/**
 * Paired SDK context for unobfuscated Java 25 `fabric@26.2 -> neoforge@26.2`.
 * Provides JavaParser SymbolSolvers (with nested JiJ JARs), lightweight Java 25 classfile
 * inspection against the NeoForge 26.2 target SDK, and shared per-project pass state.
 */
internal class FabricToNeo262SdkContext(val sdkPair: SdkPair? = null) {
    data class ClassMembers(
        val internalName: String,
        val fields: Set<Pair<String, String>>,
        val methods: Set<Pair<String, String>>,
    )

    class ProjectState {
        var modId: String = ""
        var basePackage: String = ""
        var needsRuntimeBridge: Boolean = false
        var needsCreativeTabBridge: Boolean = false
        var needsEntityAttributesBridge: Boolean = false
        var needsSpawnPlacementsBridge: Boolean = false
        var needsBiomeModifierBridge: Boolean = false
        var needsRegistryBridge: Boolean = false
        var needsArrayEvent: Boolean = false
        var needsCallbackBinding: Boolean = false
        var needsInteractionBridge: Boolean = false
        var needsNetworkBridge: Boolean = false
        var needsClientRuntimeBridge: Boolean = false
        var needsClientKeyMappingBridge: Boolean = false
        var needsClientReloadBridge: Boolean = false
        var needsClientEntityRendererBridge: Boolean = false
        var needsClientModelLayerBridge: Boolean = false
        var needsClientBootstrap: Boolean = false
        var convertedAccessTransformerRelPath: String? = null
        val removedDatagenFiles: MutableSet<Path> = linkedSetOf()
        val clientEventBridges: MutableSet<String> = linkedSetOf()
    }

    private val states = ConcurrentHashMap<Path, ProjectState>()

    fun state(projectDir: Path): ProjectState =
        states.computeIfAbsent(projectDir.toAbsolutePath().normalize()) { ProjectState() }

    fun forget(projectDir: Path) {
        states.remove(projectDir.toAbsolutePath().normalize())
    }

    // Validate custom locks too, before a solver can silently choose the first definition.
    private val sourceIndex = sdkPair?.let { Classpath(gradleOrder(it.source, it.sourceClasspath)) }
    private val targetIndex = sdkPair?.let { Classpath(gradleOrder(it.target, it.targetClasspath)) }

    fun hasTargetSdk(): Boolean = sdkPair != null

    fun targetHasClass(className: String): Boolean =
        targetIndex?.let { index -> candidateClassEntries(className).any { it in index.owners } } ?: false

    /** AW owners are binary names. Neither nested-name guesses nor classpath order prove identity. */
    fun accessOwner(internalName: String): ClassMembers? {
        fun unique(index: Classpath?): ClassMembers? {
            val bytes = index?.find(listOf("$internalName.class")) ?: return null
            return parseJvmClassMembers(bytes).takeIf { it.internalName == internalName }
        }
        val source = unique(sourceIndex) ?: return null
        val target = unique(targetIndex) ?: return null
        return ClassMembers(internalName, target.fields.filterTo(linkedSetOf()) { field ->
            field in source.fields && source.fields.count { it.first == field.first } == 1 &&
                target.fields.count { it.first == field.first } == 1
        }, target.methods.intersect(source.methods))
    }

    fun createSourceSolver(info: FabricToNeo262ProjectLayout.ProjectInfo): CombinedTypeSolver? =
        sourceIndex?.let { buildSolver(info, it) }

    fun createTargetSolver(info: FabricToNeo262ProjectLayout.ProjectInfo): CombinedTypeSolver? =
        targetIndex?.let { buildSolver(info, it) }

    private fun buildSolver(info: FabricToNeo262ProjectLayout.ProjectInfo, index: Classpath): CombinedTypeSolver {
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
        for (dir in info.javaRoots) {
            if (dir.isDirectory()) solver.add(JavaParserTypeSolver(dir, cfg))
        }
        for (archive in index.archives) {
            archive.open().use { solver.add(JarTypeSolver(it)) }
        }
        return solver
    }

    private class Archive(val label: String, val path: Path? = null, val open: () -> InputStream)

    private class Classpath(jars: List<Path>) {
        val archives = mutableListOf<Archive>()
        val owners = mutableMapOf<String, Archive>()
        private val seen = mutableSetOf<String>()
        private val directCanonical = mutableSetOf<String>()

        private data class NestedBlob(val label: String, val bytes: ByteArray, val sha256: String)
        private data class ScanResult(
            val canonicalDigest: String,
            val classes: List<String>,
            val nested: List<NestedBlob>,
        )

        init {
            // Keep explicit Gradle entries first, even when an earlier JAR embeds the same content.
            val direct = jars.filter { jar ->
                val digest = MessageDigest.getInstance("SHA-256")
                Files.newInputStream(jar).use { input ->
                    DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream())
                }
                seen.add(HexFormat.of().formatHex(digest.digest()))
            }
            for (jar in direct) {
                val archive = Archive(jar.fileName.toString(), jar) { Files.newInputStream(jar) }
                archives.add(archive)
            }
            val pending = ArrayDeque<NestedBlob>()
            direct.forEachIndexed { i, path ->
                val scan = scanArchive(path, archives[i].label)
                directCanonical.add(scan.canonicalDigest)
                registerClasses(archives[i], scan.classes)
                pending.addAll(scan.nested)
            }
            while (pending.isNotEmpty()) {
                val blob = pending.removeFirst()
                if (!seen.add(blob.sha256)) continue
                // ZipInputStream alone accepts arbitrary bytes or a missing central directory.
                val temp = Files.createTempFile("modporter-sdk-", ".jar")
                try {
                    Files.write(temp, blob.bytes)
                    val scan = scanArchive(temp, blob.label)
                    if (scan.canonicalDigest in directCanonical) continue
                    val child = Archive(blob.label) { blob.bytes.inputStream() }
                    archives.add(child)
                    registerClasses(child, scan.classes)
                    pending.addAll(scan.nested)
                } finally {
                    Files.delete(temp)
                }
            }
        }

        private fun registerClasses(archive: Archive, classes: List<String>) {
            for (name in classes) {
                val previous = owners.putIfAbsent(name, archive)
                require(previous == null) {
                    "Duplicate SDK class $name: ${previous?.label} and ${archive.label}"
                }
            }
        }

        private fun scanArchive(path: Path, label: String): ScanResult {
            val classes = mutableListOf<String>()
            val nested = mutableListOf<NestedBlob>()
            val entryHashes = mutableListOf<Pair<String, String>>()
            val hex = HexFormat.of()
            JarFile(path.toFile()).use { file ->
                require(file.size() > 0) { "Empty SDK archive: $label" }
                // Reject ambiguous names before opening any stream by name.
                val seenEntries = mutableSetOf<String>()
                for (entry in file.entries()) {
                    require(seenEntries.add(entry.name)) { "Duplicate JAR entry: ${entry.name} in $label" }
                }
                for (entry in file.entries()) {
                    val name = entry.name
                    val isNested = name.endsWith(".jar") &&
                        (name.startsWith("META-INF/jars/") || name.startsWith("META-INF/jarjar/"))
                    val isManifest = name == "META-INF/MANIFEST.MF"
                    val crc = CRC32()
                    val entrySha: String
                    if (isNested || isManifest) {
                        val bytes = CheckedInputStream(file.getInputStream(entry), crc).use { it.readBytes() }
                        require(crc.value == entry.crc) { "Bad SDK entry CRC: $label!/$name" }
                        if (isNested) {
                            entrySha = hex.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
                            nested.add(NestedBlob("$label!/$name", bytes, entrySha))
                        } else {
                            val canonMf = canonicalManifestBytes(bytes)
                            entrySha = hex.formatHex(MessageDigest.getInstance("SHA-256").digest(canonMf))
                        }
                    } else {
                        val digest = MessageDigest.getInstance("SHA-256")
                        val size = CheckedInputStream(DigestInputStream(file.getInputStream(entry), digest), crc).use { input ->
                            input.transferTo(OutputStream.nullOutputStream())
                        }
                        require(crc.value == entry.crc) { "Bad SDK entry CRC: $label!/$name" }
                        if (entry.isDirectory) {
                            // JarFile reads by compressed size. Check the streamed count and both declarations.
                            val validEncoding = when (entry.method) {
                                ZipEntry.STORED -> entry.compressedSize == 0L
                                ZipEntry.DEFLATED -> entry.compressedSize > 0L
                                else -> false
                            }
                            require(size == 0L && entry.size == 0L && entry.crc == 0L && validEncoding) {
                                "Non-empty JAR directory: $name in $label"
                            }
                        }
                        entrySha = hex.formatHex(digest.digest())
                    }
                    entryHashes.add(name to entrySha)
                    if (name.endsWith(".class") && name != "module-info.class" && !name.startsWith("META-INF/")) {
                        classes.add(name)
                    }
                }
            }
            val canon = MessageDigest.getInstance("SHA-256")
            for ((name, sha) in entryHashes.sortedBy { it.first }) {
                canon.update("$name\u0000$sha\n".toByteArray(UTF_8))
            }
            return ScanResult(hex.formatHex(canon.digest()), classes, nested)
        }

        fun find(entries: List<String>): ByteArray? {
            val name = entries.firstOrNull { it in owners } ?: return null
            val archive = owners.getValue(name)
            archive.path?.let { path ->
                JarFile(path.toFile()).use { file ->
                    return file.getInputStream(file.getJarEntry(name)).use { it.readBytes() }
                }
            }
            return ZipInputStream(archive.open()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null && entry.name != name) entry = zip.nextEntry
                checkNotNull(entry) { "Missing indexed SDK class $name" }
                zip.readBytes()
            }
        }
    }

    companion object {
        private fun canonicalManifestBytes(raw: ByteArray): ByteArray {
            val text = try {
                UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(raw))
                    .toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                return raw
            }
            val unfolded = text.replace("\r\n", "\n").replace("\r", "\n").replace("\n ", "")
            val normalized = unfolded.split("\n").joinToString("\n") { line ->
                if (line.startsWith("Fabric-Loom-Client-Only-Entries: ")) {
                    val entries = line.removePrefix("Fabric-Loom-Client-Only-Entries: ").split(";").sorted()
                    "Fabric-Loom-Client-Only-Entries: ${entries.joinToString(";")}"
                } else {
                    line
                }
            }
            return normalized.toByteArray(UTF_8)
        }

        /** The v1 lock stores the primary JAR separately. Plain custom locks declare it first. */
        internal fun gradleOrder(primary: Path, libraries: List<Path>): List<Path> {
            val directory = primary.parent?.fileName.toString()
            if (!directory.startsWith("gradle-index-")) return listOf(primary) + libraries
            val index = directory.removePrefix("gradle-index-").toIntOrNull()
            require(index != null && index in 0..libraries.size) { "Invalid SDK classpath position" }
            return libraries.toMutableList().apply { add(index, primary) }
        }

        fun candidateClassEntries(className: String): List<String> {
            val clean = className.trim()
                .removePrefix("L")
                .removeSuffix(";")
                .replace('.', '/')
                .trim('/')
                .removeSuffix(".class")
            if (clean.isEmpty()) return emptyList()
            val entries = linkedSetOf("$clean.class")
            val parts = clean.split('/')
            if (parts.size >= 2) {
                var idx = parts.size - 1
                while (idx >= 1) {
                    val outer = parts.subList(0, idx).joinToString("/")
                    val inner = parts.subList(idx, parts.size).joinToString("$")
                    entries.add("$outer$$inner.class")
                    idx--
                }
            }
            return entries.toList()
        }

        internal fun findClassBytesInJars(jars: List<Path>, classEntries: List<String>): ByteArray? =
            Classpath(jars).find(classEntries)

        /**
         * Minimal, spec-compliant JVM classfile reader (supports up to Java 25 / major 69)
         * extracting the internal name, declared fields `(name, descriptor)`, and declared
         * methods `(name, descriptor)`.
         */
        fun parseJvmClassMembers(bytes: ByteArray): ClassMembers {
            val input = DataInputStream(bytes.inputStream())
            val magic = input.readInt()
            require(magic == 0xCAFEBABE.toInt()) { "Invalid classfile magic" }
            input.readUnsignedShort() // minor
            input.readUnsignedShort() // major
            val cpCount = input.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)
            var idx = 1
            while (idx < cpCount) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> utf8[idx] = input.readUTF()
                    3, 4 -> input.skipBytes(4)
                    5, 6 -> {
                        input.skipBytes(8)
                        idx++ // long/double occupy 2 slots
                    }
                    7 -> classNameIdx[idx] = input.readUnsignedShort()
                    8, 16, 19, 20 -> input.skipBytes(2)
                    9, 10, 11, 12, 17, 18 -> input.skipBytes(4)
                    15 -> input.skipBytes(3)
                    else -> error("Unknown constant pool tag $tag")
                }
                idx++
            }
            input.readUnsignedShort() // access_flags
            val thisClass = input.readUnsignedShort()
            input.readUnsignedShort() // super_class
            val interfacesCount = input.readUnsignedShort()
            input.skipBytes(interfacesCount * 2)

            fun readMembers(): Set<Pair<String, String>> {
                val count = input.readUnsignedShort()
                val out = linkedSetOf<Pair<String, String>>()
                repeat(count) {
                    input.readUnsignedShort() // access_flags
                    val nameIndex = input.readUnsignedShort()
                    val descIndex = input.readUnsignedShort()
                    val attrCount = input.readUnsignedShort()
                    repeat(attrCount) {
                        input.readUnsignedShort() // attr name
                        val attrLen = input.readInt()
                        var rem = attrLen
                        while (rem > 0) {
                            val skipped = input.skipBytes(rem)
                            if (skipped <= 0) break
                            rem -= skipped
                        }
                    }
                    val n = utf8.getOrNull(nameIndex)
                    val d = utf8.getOrNull(descIndex)
                    if (n != null && d != null) out.add(n to d)
                }
                return out
            }

            val fields = readMembers()
            val methods = readMembers()
            val internalName = utf8.getOrNull(classNameIdx.getOrElse(thisClass) { 0 }).orEmpty()
            return ClassMembers(internalName, fields, methods)
        }
    }
}

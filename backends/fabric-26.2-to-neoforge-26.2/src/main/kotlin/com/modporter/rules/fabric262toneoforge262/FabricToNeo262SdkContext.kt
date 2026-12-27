package com.modporter.rules.fabric262toneoforge262

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.registry.SdkPair
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile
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
    private val targetClassPresentCache = ConcurrentHashMap<String, Boolean>()

    fun state(projectDir: Path): ProjectState =
        states.computeIfAbsent(projectDir.toAbsolutePath().normalize()) { ProjectState() }

    fun forget(projectDir: Path) {
        states.remove(projectDir.toAbsolutePath().normalize())
    }

    private val targetJars: List<Path> by lazy {
        val pair = sdkPair ?: return@lazy emptyList()
        listOf(pair.target) + pair.targetClasspath
    }

    fun hasTargetSdk(): Boolean = sdkPair != null

    /**
     * Checks whether an internal or dotted class name exists in the pinned NeoForge 26.2 target
     * SDK or target classpath (including nested jarjar and jars archives under META-INF).
     */
    fun targetHasClass(className: String): Boolean {
        val pair = sdkPair ?: return false
        val entries = candidateClassEntries(className)
        if (entries.isEmpty()) return false
        val cacheKey = entries.first()
        return targetClassPresentCache.computeIfAbsent(cacheKey) {
            findClassBytesInJars(listOf(pair.target) + pair.targetClasspath, entries) != null
        }
    }

    /** AW owners are binary names. Neither nested-name guesses nor classpath order prove identity. */
    fun accessOwner(internalName: String): ClassMembers? {
        val pair = sdkPair ?: return null
        fun unique(jars: List<Path>): ClassMembers? {
            val entry = "$internalName.class"
            val definitions = jars.mapNotNull { jar ->
                JarFile(jar.toFile()).use { archive ->
                    archive.getJarEntry(entry)?.let { archive.getInputStream(it).use { stream -> stream.readBytes() } }
                }
            }
            return definitions.singleOrNull()?.let { parseJvmClassMembers(it) }?.takeIf { it.internalName == internalName }
        }
        val source = unique(listOf(pair.source) + pair.sourceClasspath) ?: return null
        val target = unique(targetJars) ?: return null
        return ClassMembers(internalName, target.fields.filterTo(linkedSetOf()) { field ->
            field in source.fields && source.fields.count { it.first == field.first } == 1 &&
                target.fields.count { it.first == field.first } == 1
        }, target.methods.intersect(source.methods))
    }

    fun createSourceSolver(info: FabricToNeo262ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: FabricToNeo262ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(info: FabricToNeo262ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
        for (dir in info.javaRoots) {
            if (dir.isDirectory()) solver.add(JavaParserTypeSolver(dir, cfg))
        }
        for (jar in jars) {
            addJarAndNestedJij(solver, jar)
        }
        return solver
    }

    private fun addJarAndNestedJij(solver: CombinedTypeSolver, jar: Path) {
        Files.newInputStream(jar).use { solver.add(JarTypeSolver(it)) }
        run {
            JarFile(jar.toFile()).use { jf ->
                val entries = jf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name.endsWith(".jar") &&
                        (entry.name.startsWith("META-INF/jars/") || entry.name.startsWith("META-INF/jarjar/"))
                    ) {
                        val bytes = jf.getInputStream(entry).use { it.readBytes() }
                        ByteArrayInputStream(bytes).use { solver.add(JarTypeSolver(it)) }
                    }
                }
            }
        }
    }

    companion object {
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

        internal fun findClassBytesInJars(jars: List<Path>, classEntries: List<String>): ByteArray? {
            val wanted = classEntries.toSet()
            for (jar in jars) {
                val found = run {
                    JarFile(jar.toFile()).use archive@ { jf ->
                        for (w in classEntries) {
                            val e = jf.getJarEntry(w)
                            if (e != null && !e.isDirectory) {
                                return@archive jf.getInputStream(e).use { it.readBytes() }
                            }
                        }
                        val entries = jf.entries()
                        while (entries.hasMoreElements()) {
                            val e = entries.nextElement()
                            if (!e.isDirectory && e.name.endsWith(".jar") &&
                                (e.name.startsWith("META-INF/jars/") || e.name.startsWith("META-INF/jarjar/"))
                            ) {
                                val nested = jf.getInputStream(e).use { it.readBytes() }
                                ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                                    var sub = zis.nextEntry
                                    while (sub != null) {
                                        if (!sub.isDirectory && sub.name in wanted) {
                                            return@archive zis.readBytes()
                                        }
                                        sub = zis.nextEntry
                                    }
                                }
                            }
                        }
                        null
                    }
                }
                if (found != null) return found
            }
            return null
        }

        /**
         * Minimal, spec-compliant JVM classfile reader (supports up to Java 25 / major 69)
         * extracting the internal name, declared fields `(name, descriptor)`, and declared
         * methods `(name, descriptor)`.
         */
        fun parseJvmClassMembers(bytes: ByteArray): ClassMembers {
            val input = DataInputStream(ByteArrayInputStream(bytes))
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

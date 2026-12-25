package com.modporter.rules.neoforge2612tofabric2612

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
import kotlin.io.path.isRegularFile

/**
 * Paired SDK context for unobfuscated Java 25 `neoforge@26.1.2 -> fabric@26.1.2`.
 * Provides JavaParser SymbolSolvers (with nested JiJ JARs), lightweight Java 25 classfile
 * inspection against the Fabric 26.1.2 target SDK, and shared per-project pass state.
 */
internal class NeoToFabric2612SdkContext(val sdkPair: SdkPair? = null) {
    data class ClassMembers(
        val internalName: String,
        val fields: Set<Pair<String, String>>,
        val methods: Set<Pair<String, String>>,
    )

    enum class ModCtorKind {
        NONE,
        BUS,
        CONTAINER,
        BUS_CONTAINER,
        CONTAINER_BUS,
    }

    enum class TargetSide {
        BOTH,
        CLIENT,
        SERVER,
    }

    data class ModEntrypointSpec(
        val classFqn: String,
        val ctorKind: ModCtorKind,
        val side: TargetSide,
    )

    data class SubscriberMethodSpec(
        val classFqn: String,
        val methodName: String,
        val eventFqn: String,
        val isModBusEvent: Boolean,
        val side: TargetSide,
    )

    data class BiomeSpawnEntry(
        val biomeSelectorExpr: String,
        val entityTypeId: String,
        val weight: Int,
        val minCount: Int,
        val maxCount: Int,
    )

    class ProjectState {
        var modId: String = ""
        var basePackage: String = ""
        val modEntrypoints: MutableList<ModEntrypointSpec> = mutableListOf()
        val subscriberMethods: MutableList<SubscriberMethodSpec> = mutableListOf()
        val biomeSpawns: MutableList<BiomeSpawnEntry> = mutableListOf()
        var needsBusBridge: Boolean = false
        var needsRegistryBridge: Boolean = false
        var needsEventsBridge: Boolean = false
        var needsNetworkingBridge: Boolean = false
        var needsClientEventsBridge: Boolean = false
        var needsClientBootstrap: Boolean = false
        var needsServerBootstrap: Boolean = false
        var convertedAccessWidenerFileName: String? = null
        val removedDatagenFiles: MutableSet<Path> = linkedSetOf()
        val generatedMainEntrypointFqn: MutableList<String> = mutableListOf()
        val generatedClientEntrypointFqn: MutableList<String> = mutableListOf()
        val generatedServerEntrypointFqn: MutableList<String> = mutableListOf()
    }

    private val states = ConcurrentHashMap<Path, ProjectState>()
    private val targetClassBytesCache = ConcurrentHashMap<String, ByteArray>()
    private val targetClassPresentCache = ConcurrentHashMap<String, Boolean>()
    private val targetMembersCache = ConcurrentHashMap<String, ClassMembers>()

    fun state(projectDir: Path): ProjectState =
        states.computeIfAbsent(projectDir.toAbsolutePath().normalize()) { ProjectState() }

    private val targetJars: List<Path> by lazy {
        val pair = sdkPair ?: return@lazy emptyList()
        listOf(pair.target) + pair.targetClasspath
    }

    fun hasTargetSdk(): Boolean = sdkPair != null

    /**
     * Checks whether an internal or dotted class name exists in the pinned Fabric 26.1.2 target
     * SDK or target classpath (including nested JiJ JARs under META-INF/jars).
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

    /**
     * Reads declared fields and methods `(name, descriptor)` from a class inside the pinned
     * Fabric 26.1.2 target SDK/classpath. Handles Java 25 classfiles (major version 69) cleanly.
     */
    fun targetClassMembers(className: String): ClassMembers? {
        if (sdkPair == null) return null
        val entries = candidateClassEntries(className)
        if (entries.isEmpty()) return null
        val key = entries.first()
        targetMembersCache[key]?.let { return it }
        val bytes = targetClassBytesCache[key] ?: findClassBytesInJars(targetJars, entries)?.also {
            targetClassBytesCache[key] = it
        } ?: return null
        val parsed = runCatching { parseJvmClassMembers(bytes) }.getOrNull() ?: return null
        targetMembersCache[key] = parsed
        return parsed
    }

    fun createSourceSolver(info: NeoToFabric2612ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: NeoToFabric2612ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(info: NeoToFabric2612ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        for (dir in info.javaRoots) {
            if (dir.isDirectory()) solver.add(JavaParserTypeSolver(dir, cfg))
        }
        for (jar in jars) {
            addJarAndNestedJij(solver, jar)
        }
        return solver
    }

    private fun addJarAndNestedJij(solver: CombinedTypeSolver, jar: Path) {
        if (!jar.isRegularFile()) return
        runCatching {
            Files.newInputStream(jar).use { solver.add(JarTypeSolver(it)) }
        }
        runCatching {
            JarFile(jar.toFile()).use { jf ->
                val entries = jf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name.endsWith(".jar") &&
                        (entry.name.startsWith("META-INF/jars/") || entry.name.startsWith("META-INF/jarjar/"))
                    ) {
                        val bytes = jf.getInputStream(entry).use { it.readBytes() }
                        runCatching {
                            ByteArrayInputStream(bytes).use { solver.add(JarTypeSolver(it)) }
                        }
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

        private fun findClassBytesInJars(jars: List<Path>, classEntries: List<String>): ByteArray? {
            val wanted = classEntries.toSet()
            for (jar in jars) {
                if (!jar.isRegularFile()) continue
                val found = runCatching {
                    JarFile(jar.toFile()).use outer@{ jf ->
                        for (w in classEntries) {
                            val e = jf.getJarEntry(w)
                            if (e != null && !e.isDirectory) {
                                return@outer jf.getInputStream(e).use { it.readBytes() }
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
                                            return@outer zis.readBytes()
                                        }
                                        sub = zis.nextEntry
                                    }
                                }
                            }
                        }
                        null
                    }
                }.getOrNull()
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
                        idx++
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
                    input.readUnsignedShort()
                    val nameIndex = input.readUnsignedShort()
                    val descIndex = input.readUnsignedShort()
                    val attrCount = input.readUnsignedShort()
                    repeat(attrCount) {
                        input.readUnsignedShort()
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

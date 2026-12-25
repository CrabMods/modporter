package com.modporter.rules.fabric1192to1201

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.registry.SdkPair
import javassist.ClassPool
import javassist.CtClass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile
import java.util.zip.ZipInputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Shared paired SDK context for a single Fabric 1.19.2 -> Fabric 1.20.1 `--sdk-lock` run.
 * Uses Javassist bytecode indices, JavaParser symbol solvers, and in-memory nested JiJ scanning.
 */
internal class Fabric1192SdkContext(val sdkPair: SdkPair? = null) {
    data class GeneratedJava(
        val relPath: String,
        val source: String,
        val description: String,
        val ruleId: String,
    )

    data class ModInfo(val id: String, val version: String, val jar: Path)

    class BytecodeIndex(jars: List<Path>) {
        private val pool = ClassPool(false).apply { appendSystemPath() }
        private val loadedClassNames = mutableSetOf<String>()

        init {
            for (jar in jars) {
                if (!jar.isRegularFile()) continue
                indexJar(jar)
            }
        }

        private fun indexJar(jar: Path) {
            runCatching {
                JarFile(jar.toFile()).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val name = entry.name
                        if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                            val bytes = jf.getInputStream(entry).use { it.readBytes() }
                            registerClassBytes(bytes)
                        } else if (name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                            val nestedBytes = jf.getInputStream(entry).use { it.readBytes() }
                            ZipInputStream(ByteArrayInputStream(nestedBytes)).use { zis ->
                                var sub = zis.nextEntry
                                while (sub != null) {
                                    if (!sub.isDirectory && sub.name.endsWith(".class") && !sub.name.startsWith("META-INF/")) {
                                        registerClassBytes(zis.readBytes())
                                    }
                                    sub = zis.nextEntry
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun registerClassBytes(bytes: ByteArray) {
            runCatching {
                val ct = pool.makeClass(ByteArrayInputStream(bytes), false)
                loadedClassNames.add(ct.name)
            }
        }

        fun hasClass(fqn: String): Boolean = fqn in loadedClassNames || runCatching { pool.getOrNull(fqn) != null }.getOrDefault(false)

        fun getClass(fqn: String): CtClass? = runCatching { pool.getOrNull(fqn) }.getOrNull()

        fun hasMethod(ownerFqn: String, methodName: String, descriptor: String? = null): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredMethods.any { m ->
                m.name == methodName && (descriptor == null || m.signature == descriptor)
            }
        }

        fun hasMethodWithArity(ownerFqn: String, methodName: String, arity: Int): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredMethods.any { m ->
                m.name == methodName &&
                    runCatching { javassist.bytecode.Descriptor.numOfParameters(m.signature) == arity }.getOrDefault(false)
            }
        }

        fun isMethodProtected(ownerFqn: String, methodName: String, arity: Int): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredMethods.any { m ->
                m.name == methodName &&
                    javassist.Modifier.isProtected(m.modifiers) &&
                    runCatching { javassist.bytecode.Descriptor.numOfParameters(m.signature) == arity }.getOrDefault(false)
            }
        }

        fun hasConstructorWithArity(ownerFqn: String, arity: Int): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredConstructors.any { c ->
                runCatching { javassist.bytecode.Descriptor.numOfParameters(c.signature) == arity }.getOrDefault(false)
            }
        }

        fun hasField(ownerFqn: String, fieldName: String): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return runCatching { ct.getDeclaredField(fieldName) != null }.getOrDefault(false)
        }

        fun isFieldPublic(ownerFqn: String, fieldName: String): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            val f = runCatching { ct.getDeclaredField(fieldName) }.getOrNull() ?: return false
            return javassist.Modifier.isPublic(f.modifiers)
        }

        fun getMethodSignatures(ownerFqn: String, methodName: String): List<String> {
            val ct = getClass(ownerFqn) ?: return emptyList()
            return ct.declaredMethods.filter { it.name == methodName }.map { it.signature }
        }
    }

    val classRenames: Map<String, String> by lazy { loadClassRenamesTable() }

    private fun loadClassRenamesTable(): Map<String, String> {
        val stream = Fabric1192SdkContext::class.java.getResourceAsStream("/routes/fabric1192to1201/class-renames.tsv")
            ?: return emptyMap()
        val result = linkedMapOf<String, String>()
        stream.bufferedReader(UTF_8).useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split('\t')
                if (parts.size >= 2) {
                    result[parts[0].trim()] = parts[1].trim()
                }
            }
        }
        return result
    }

    val sourceIndex: BytecodeIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        BytecodeIndex(listOf(pair.source) + pair.sourceClasspath)
    }

    val targetIndex: BytecodeIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        BytecodeIndex(listOf(pair.target) + pair.targetClasspath)
    }

    val targetModsById: Map<String, ModInfo> by lazy {
        val pair = sdkPair ?: return@lazy emptyMap()
        val map = linkedMapOf<String, ModInfo>()
        for (jar in pair.targetClasspath) {
            val info = readFabricModInfo(jar) ?: continue
            map.putIfAbsent(info.id, info)
        }
        map
    }

    val targetYarnVersion: String? by lazy {
        val pair = sdkPair ?: return@lazy null
        for (jar in pair.targetClasspath) {
            val name = jar.fileName.toString()
            val m = Regex("""^yarn-(1\.20\.1\+build\.\d+)-v2\.jar$""").find(name)
            if (m != null) return@lazy m.groupValues[1]
        }
        null
    }

    private fun readFabricModInfo(jar: Path): ModInfo? {
        if (!jar.isRegularFile()) return null
        return runCatching {
            JarFile(jar.toFile()).use { jf ->
                val entry = jf.getJarEntry("fabric.mod.json") ?: return null
                val text = jf.getInputStream(entry).bufferedReader(UTF_8).use { it.readText() }
                val obj = Json.parseToJsonElement(text).jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: return null
                val version = obj["version"]?.jsonPrimitive?.content ?: return null
                ModInfo(id, version, jar)
            }
        }.getOrNull()
    }

    fun createSourceSolver(info: Fabric1192ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric1192ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(info: Fabric1192ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        for (dir in info.javaRoots) {
            if (dir.isDirectory()) solver.add(JavaParserTypeSolver(dir, cfg))
        }
        fun addJar(jar: Path) {
            if (!jar.isRegularFile()) return
            runCatching {
                Files.newInputStream(jar).use { solver.add(JarTypeSolver(it)) }
            }
            runCatching {
                JarFile(jar.toFile()).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (!entry.isDirectory && entry.name.startsWith("META-INF/jars/") && entry.name.endsWith(".jar")) {
                            val bytes = jf.getInputStream(entry).use { it.readBytes() }
                            runCatching {
                                ByteArrayInputStream(bytes).use { solver.add(JarTypeSolver(it)) }
                            }
                        }
                    }
                }
            }
        }
        for (lib in jars) addJar(lib)
        return solver
    }

    private val generatedJava = ConcurrentHashMap<Path, MutableMap<String, GeneratedJava>>()
    private val addedMainEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedClientEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedMixinClasses = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedAccessWidenerEntries = ConcurrentHashMap<Path, MutableSet<String>>()

    fun recordGeneratedJava(project: Path, item: GeneratedJava) {
        generatedJava.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedMapOf() }[item.relPath] = item
    }

    fun generatedJava(project: Path): List<GeneratedJava> =
        generatedJava[project.toAbsolutePath().normalize()]?.values?.toList().orEmpty()

    fun addMainEntrypoint(project: Path, fqn: String) {
        addedMainEntrypoints.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(fqn)
    }

    fun mainEntrypoints(project: Path): Set<String> =
        addedMainEntrypoints[project.toAbsolutePath().normalize()].orEmpty()

    fun addClientEntrypoint(project: Path, fqn: String) {
        addedClientEntrypoints.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(fqn)
    }

    fun clientEntrypoints(project: Path): Set<String> =
        addedClientEntrypoints[project.toAbsolutePath().normalize()].orEmpty()

    fun addMixinClass(project: Path, relClass: String) {
        addedMixinClasses.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(relClass)
    }

    fun mixinClasses(project: Path): Set<String> =
        addedMixinClasses[project.toAbsolutePath().normalize()].orEmpty()

    fun addAccessWidenerEntry(project: Path, entry: String) {
        addedAccessWidenerEntries.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(entry)
    }

    fun accessWidenerEntries(project: Path): Set<String> =
        addedAccessWidenerEntries[project.toAbsolutePath().normalize()].orEmpty()
}

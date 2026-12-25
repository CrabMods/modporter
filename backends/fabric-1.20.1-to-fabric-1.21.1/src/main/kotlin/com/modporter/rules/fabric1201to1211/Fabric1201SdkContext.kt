package com.modporter.rules.fabric1201to1211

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
 * Shared paired SDK context for a single Fabric 1.20.1 -> Fabric 1.21.1 `--sdk-lock` run.
 * Uses Javassist bytecode indices, JavaParser symbol solvers, and in-memory nested JiJ scanning.
 */
internal class Fabric1201SdkContext(val sdkPair: SdkPair? = null) {
    data class GeneratedJava(
        val relPath: String,
        val source: String,
        val description: String,
        val ruleId: String,
        val clientSide: Boolean = false,
    )

    data class GeneratedResource(
        val relPath: String,
        val content: String,
        val description: String,
        val ruleId: String,
        val atlasSourceType: String? = null,
    )

    data class ModInfo(val id: String, val version: String, val jar: Path)

    class BytecodeIndex(jars: List<Path>) {
        private val pool = ClassPool(false).apply {
            appendSystemPath()
        }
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

        private fun candidateJvmNames(fqn: String): List<String> {
            val clean = fqn.trim()
            if (clean.isEmpty()) return emptyList()
            val out = linkedSetOf(clean)
            if (!clean.contains('$') && clean.contains('.')) {
                val parts = clean.split('.')
                var idx = parts.size - 1
                while (idx >= 1) {
                    val outer = parts.subList(0, idx).joinToString(".")
                    val inner = parts.subList(idx, parts.size).joinToString("$")
                    out.add("$outer$$inner")
                    idx--
                }
            }
            return out.toList()
        }

        fun hasClass(fqn: String): Boolean =
            candidateJvmNames(fqn).any { name ->
                name in loadedClassNames || runCatching { pool.getOrNull(name) != null }.getOrDefault(false)
            }

        fun getClass(fqn: String): CtClass? {
            for (name in candidateJvmNames(fqn)) {
                val ct = runCatching { pool.getOrNull(name) }.getOrNull()
                if (ct != null) return ct
            }
            return null
        }

        fun findMethods(ownerFqn: String, methodName: String): List<String> {
            val ct = getClass(ownerFqn) ?: return emptyList()
            return ct.declaredMethods.filter { it.name == methodName }.map { it.signature }.sorted()
        }

        fun hasMethod(ownerFqn: String, methodName: String, descriptorPrefix: String? = null): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return ct.declaredMethods.any { m ->
                m.name == methodName && (descriptorPrefix == null || m.signature == descriptorPrefix)
            }
        }

        fun hasField(ownerFqn: String, fieldName: String): Boolean {
            val ct = getClass(ownerFqn) ?: return false
            return runCatching { ct.getDeclaredField(fieldName) != null }.getOrDefault(false)
        }

        fun directParents(fqn: String): Set<String> {
            val ct = getClass(fqn) ?: getClass(fqn.replace('.', '$')) ?: return emptySet()
            val cf = runCatching { ct.classFile2 }.getOrNull() ?: return emptySet()
            val parents = linkedSetOf<String>()
            val sup = cf.superclass
            if (!sup.isNullOrBlank() && sup != "java.lang.Object") {
                parents.add(sup.replace('$', '.'))
            }
            for (iface in cf.interfaces.orEmpty()) {
                if (!iface.isNullOrBlank()) {
                    parents.add(iface.replace('$', '.'))
                }
            }
            return parents
        }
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

    private val excludedOwnerIds = setOf("minecraft", "fabricloader", "fabric-api", "fabric", "java")

    sealed interface OptionalTargetOwnership {
        data class Unique(val modId: String) : OptionalTargetOwnership
        data class Ambiguous(val modIds: Set<String>) : OptionalTargetOwnership
        data class CoreOrNonOptional(val reason: String) : OptionalTargetOwnership
        data object Unknown : OptionalTargetOwnership
    }

    private fun candidateClassEntries(internalName: String): List<String> {
        val clean = internalName.trim().removePrefix("L").removeSuffix(";").replace('.', '/').trim('/').removeSuffix(".class")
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

    private fun jarContainsAnyClass(jar: Path, classEntries: List<String>): Boolean {
        if (!jar.isRegularFile() || classEntries.isEmpty()) return false
        val wanted = classEntries.toSet()
        return runCatching {
            JarFile(jar.toFile()).use { jf ->
                var found = wanted.any { jf.getJarEntry(it) != null }
                val entries = jf.entries()
                while (!found && entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory && e.name.startsWith("META-INF/jars/") && e.name.endsWith(".jar")) {
                        val nested = jf.getInputStream(e).use { it.readBytes() }
                        ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                            var sub = zis.nextEntry
                            while (sub != null) {
                                if (!sub.isDirectory && sub.name in wanted) {
                                    found = true
                                    break
                                }
                                sub = zis.nextEntry
                            }
                        }
                    }
                }
                found
            }
        }.getOrDefault(false)
    }

    /**
     * Resolves an internal/dotted class name to its strict optional Fabric mod ownership from
     * the target SDK + classpath. Fails closed on core/non-optional JARs, plain libraries,
     * unknown targets, or multi-owner ambiguity (never guesses).
     */
    fun resolveOptionalModOwnership(internalName: String): OptionalTargetOwnership {
        val pair = sdkPair ?: return OptionalTargetOwnership.Unknown
        val classEntries = candidateClassEntries(internalName)
        if (classEntries.isEmpty()) return OptionalTargetOwnership.Unknown
        if (jarContainsAnyClass(pair.target, classEntries)) {
            return OptionalTargetOwnership.CoreOrNonOptional("target SDK (${pair.target.fileName})")
        }
        val coreMatches = linkedSetOf<String>()
        val owners = linkedSetOf<String>()
        for (jar in pair.targetClasspath) {
            if (!jarContainsAnyClass(jar, classEntries)) continue
            val name = jar.fileName.toString().lowercase()
            val modInfo = readFabricModInfo(jar)
            val isCore = name.startsWith("yarn-") || name.startsWith("intermediary-") ||
                name.startsWith("minecraft-") || name.startsWith("mojang-client-") ||
                name.startsWith("fabric-loader-") || name.startsWith("fabric-api-") ||
                modInfo == null || modInfo.id in excludedOwnerIds
            if (isCore || modInfo == null) {
                coreMatches.add(modInfo?.id ?: jar.fileName.toString())
            } else {
                owners.add(modInfo.id)
            }
        }
        return when {
            coreMatches.isNotEmpty() -> OptionalTargetOwnership.CoreOrNonOptional(coreMatches.joinToString(", "))
            owners.isEmpty() -> OptionalTargetOwnership.Unknown
            owners.size > 1 -> OptionalTargetOwnership.Ambiguous(owners.toSet())
            else -> OptionalTargetOwnership.Unique(owners.single())
        }
    }

    /**
     * Resolves an internal class name (e.g. `mezz/jei/fabric/platform/RenderHelper`) to its
     * owning optional Fabric mod ID from the target SDK classpath. Returns `null` when zero,
     * core/non-optional, or multiple distinct optional mods own the class (fail closed).
     */
    fun findOptionalModIdForClass(internalName: String): String? =
        (resolveOptionalModOwnership(internalName) as? OptionalTargetOwnership.Unique)?.modId

    val targetYarnVersion: String? by lazy {
        val pair = sdkPair ?: return@lazy null
        findYarnVersion(pair.targetClasspath)
    }

    val sourceClientJar: Path? by lazy {
        val pair = sdkPair ?: return@lazy null
        findJarWithEntry(pair.sourceClasspath + pair.source, "assets/minecraft/textures/gui/icons.png")
    }

    val targetClientJar: Path? by lazy {
        val pair = sdkPair ?: return@lazy null
        findJarWithEntry(pair.targetClasspath + pair.target, "assets/minecraft/textures/gui/sprites/hud/food_full.png")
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

    private fun findYarnVersion(jars: List<Path>): String? {
        for (jar in jars) {
            val name = jar.fileName.toString()
            val m = Regex("""^yarn-(1\.21\.1\+build\.\d+)-v2\.jar$""").find(name)
            if (m != null) return m.groupValues[1]
        }
        return null
    }

    private fun findJarWithEntry(jars: List<Path>, entryName: String): Path? {
        for (jar in jars) {
            if (!jar.isRegularFile()) continue
            val found = runCatching {
                JarFile(jar.toFile()).use { it.getJarEntry(entryName) != null }
            }.getOrDefault(false)
            if (found) return jar
        }
        return null
    }

    fun createSourceSolver(info: Fabric1201ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric1201ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(info: Fabric1201ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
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

    // Per-project shared state accumulated across passes
    private val generatedJava = ConcurrentHashMap<Path, MutableMap<String, GeneratedJava>>()
    private val generatedResources = ConcurrentHashMap<Path, MutableMap<String, GeneratedResource>>()
    private val addedMainEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedClientEntrypoints = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedClientMixins = ConcurrentHashMap<Path, MutableSet<String>>()
    private val migratedShapedRecipeTypes = ConcurrentHashMap<Path, MutableSet<String>>()

    fun recordGeneratedJava(project: Path, item: GeneratedJava) {
        generatedJava.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedMapOf() }[item.relPath] = item
    }

    fun generatedJava(project: Path): List<GeneratedJava> =
        generatedJava[project.toAbsolutePath().normalize()]?.values?.toList().orEmpty()

    fun recordGeneratedResource(project: Path, item: GeneratedResource) {
        generatedResources.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedMapOf() }[item.relPath] = item
    }

    fun generatedResources(project: Path): List<GeneratedResource> =
        generatedResources[project.toAbsolutePath().normalize()]?.values?.toList().orEmpty()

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

    fun addClientMixin(project: Path, simpleName: String) {
        addedClientMixins.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(simpleName)
    }

    fun clientMixins(project: Path): Set<String> =
        addedClientMixins[project.toAbsolutePath().normalize()].orEmpty()

    fun recordMigratedShapedRecipeType(project: Path, recipeTypeId: String) {
        migratedShapedRecipeTypes.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(recipeTypeId)
    }

    fun migratedShapedRecipeTypeIds(project: Path): Set<String> =
        migratedShapedRecipeTypes[project.toAbsolutePath().normalize()].orEmpty()
}

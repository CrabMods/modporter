package com.modporter.rules.fabric1211to2612

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.registry.SdkPair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Shared paired SDK context for a Fabric 1.21.1 (Yarn or Official) -> unobfuscated Fabric 26.1.2 run.
 * Provides JavaParser SymbolSolvers including in-memory nested Fabric API JiJ JARs (`META-INF/jars`),
 * and buffers cross-pass staged writes for atomic flush at ValidationPass.
 */
internal class Fabric2612SdkContext(
    val sdkPair: SdkPair? = null,
    private val mappingsOverride: Fabric2612Mappings? = null,
    val deferFlush: Boolean = false,
) {
    data class GeneratedJava(
        val relPath: String,
        val source: String,
        val description: String,
        val ruleId: String,
        val clientOnly: Boolean = false,
    )

    data class ModInfo(val id: String, val version: String, val jar: Path)

    val mappings: Fabric2612Mappings by lazy { mappingsOverride ?: Fabric2612Mappings.load(this) }

    /**
     * Exact, unique, same-subsystem MC 1.21.1 Official -> MC 26.1.2 top-level package moves
     * derived directly from `mojang-client-mappings-1.21.1.txt` + target `minecraft-26.1.2.jar`.
     * Ambiguous simple names or cross-subsystem matches are strictly omitted (fail closed).
     */
    val dynamicOfficialClassMoves: Map<String, String> by lazy {
        val pair = sdkPair ?: return@lazy emptyMap()
        if (!pair.target.isRegularFile()) return@lazy emptyMap()
        val mojCandidates = buildList {
            for (p in pair.sourceClasspath) {
                if (p.fileName.toString().contains("mojang", ignoreCase = true) && p.fileName.toString().endsWith(".txt")) add(p)
            }
            pair.source.parent?.resolve("mojang-client-mappings-1.21.1.txt")?.let { add(it) }
            pair.target.parent?.resolve("mojang-client-mappings-1.21.1.txt")?.let { add(it) }
        }
        val mojTxt = mojCandidates.firstOrNull { it.isRegularFile() } ?: return@lazy emptyMap()
        runCatching {
            val oldClasses = linkedSetOf<String>()
            mojTxt.toFile().forEachLine(UTF_8) { line ->
                if (line.isNotEmpty() && !line[0].isWhitespace() && !line.startsWith("#")) {
                    val arrow = line.indexOf(" -> ")
                    if (arrow > 0) {
                        val cls = line.substring(0, arrow).trim()
                        if (cls.startsWith("net.minecraft.") && '$' !in cls) oldClasses.add(cls)
                    }
                }
            }
            val newClasses = linkedSetOf<String>()
            val bySimple = linkedMapOf<String, MutableList<String>>()
            JarFile(pair.target.toFile()).use { jf ->
                val en = jf.entries()
                while (en.hasMoreElements()) {
                    val name = en.nextElement().name
                    if (name.startsWith("net/minecraft/") && name.endsWith(".class") && '$' !in name && !name.endsWith("package-info.class")) {
                        val dot = name.removeSuffix(".class").replace('/', '.')
                        newClasses.add(dot)
                        bySimple.computeIfAbsent(dot.substringAfterLast('.')) { mutableListOf() }.add(dot)
                    }
                }
            }
            val moves = linkedMapOf<String, String>()
            for (oldFqn in oldClasses) {
                if (oldFqn in newClasses) continue
                val simple = oldFqn.substringAfterLast('.')
                val cands = bySimple[simple] ?: continue
                if (cands.size == 1) {
                    val targetFqn = cands[0]
                    val oldSub = oldFqn.split('.').take(3)
                    val newSub = targetFqn.split('.').take(3)
                    if (oldSub == newSub) {
                        moves[oldFqn] = targetFqn
                    }
                }
            }
            moves
        }.getOrDefault(emptyMap())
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
                        java.util.zip.ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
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

    fun createSourceSolver(info: Fabric2612ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric2612ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(info: Fabric2612ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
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
        // Index nested Fabric API / JiJ sub-module JARs in-memory so types like PayloadTypeRegistry resolve accurately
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

    private val generatedJava = ConcurrentHashMap<Path, MutableMap<String, GeneratedJava>>()
    private val addedCommonMixins = ConcurrentHashMap<Path, MutableSet<String>>()
    private val addedClientMixins = ConcurrentHashMap<Path, MutableSet<String>>()
    private val generatedMixinPackages = ConcurrentHashMap<Path, String>()
    private val stagedWrites = ConcurrentHashMap<Path, MutableMap<Path, String>>()
    private val stagedExecutables = ConcurrentHashMap<Path, MutableSet<Path>>()
    private val priorRefusal = ConcurrentHashMap<Path, Boolean>()

    fun resetProjectState(project: Path) {
        val norm = project.toAbsolutePath().normalize()
        generatedJava.remove(norm)
        addedCommonMixins.remove(norm)
        addedClientMixins.remove(norm)
        generatedMixinPackages.remove(norm)
        stagedWrites.remove(norm)
        stagedExecutables.remove(norm)
        priorRefusal.remove(norm)
    }

    fun markRefusal(project: Path) {
        priorRefusal[project.toAbsolutePath().normalize()] = true
    }

    fun hasPriorRefusal(project: Path): Boolean =
        priorRefusal[project.toAbsolutePath().normalize()] == true

    fun readText(project: Path, file: Path): String {
        val normProj = project.toAbsolutePath().normalize()
        val normFile = file.toAbsolutePath().normalize()
        return stagedWrites[normProj]?.get(normFile) ?: normFile.readText()
    }

    fun fileExists(project: Path, file: Path): Boolean {
        val normProj = project.toAbsolutePath().normalize()
        val normFile = file.toAbsolutePath().normalize()
        return (stagedWrites[normProj]?.containsKey(normFile) == true) || normFile.isRegularFile()
    }

    fun stagedJavaFiles(project: Path, javaRoots: List<Path>): List<Path> {
        val normProj = project.toAbsolutePath().normalize()
        val normRoots = javaRoots.map { it.toAbsolutePath().normalize() }
        val staged = stagedWrites[normProj]?.keys.orEmpty().filter { p ->
            p.fileName.toString().endsWith(".java") && normRoots.any { p.startsWith(it) }
        }
        return staged.sorted()
    }

    fun commitStagedPass(
        project: Path,
        localWrites: Map<Path, String>,
        localExecs: Set<Path>,
        passHasRefusals: Boolean,
        write: Boolean,
    ) {
        val normProj = project.toAbsolutePath().normalize()
        if (passHasRefusals) {
            priorRefusal[normProj] = true
            if (write) {
                stagedWrites.remove(normProj)
                stagedExecutables.remove(normProj)
            }
            return
        }
        val bucket = stagedWrites.computeIfAbsent(normProj) { linkedMapOf() }
        for ((p, content) in localWrites) {
            bucket[p.toAbsolutePath().normalize()] = content
        }
        if (write) {
            val execBucket = stagedExecutables.computeIfAbsent(normProj) { linkedSetOf() }
            for (ep in localExecs) execBucket.add(ep.toAbsolutePath().normalize())
            if (!deferFlush) {
                flushStagedInternal(normProj)
                stagedWrites.remove(normProj)
                stagedExecutables.remove(normProj)
            }
        }
    }

    fun flushOrDiscardAtValidation(project: Path, validationHasRefusals: Boolean, write: Boolean) {
        val normProj = project.toAbsolutePath().normalize()
        if (validationHasRefusals) {
            priorRefusal[normProj] = true
        }
        val refused = validationHasRefusals || (priorRefusal[normProj] == true)
        if (write && !refused) {
            flushStagedInternal(normProj)
        }
        stagedWrites.remove(normProj)
        stagedExecutables.remove(normProj)
        if (write) {
            priorRefusal.remove(normProj)
        }
    }

    private fun flushStagedInternal(normProj: Path) {
        val writes = stagedWrites[normProj]
        if (writes != null) {
            for ((path, content) in writes) {
                path.parent?.let { Files.createDirectories(it) }
                path.writeText(content)
            }
        }
        val execs = stagedExecutables[normProj]
        if (execs != null) {
            for (path in execs) {
                if (!path.isRegularFile()) continue
                runCatching {
                    val perms = Files.getPosixFilePermissions(path).toMutableSet()
                    if (perms.add(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE)) {
                        perms.add(java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE)
                        perms.add(java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE)
                        Files.setPosixFilePermissions(path, perms)
                    }
                }.onFailure {
                    runCatching { path.toFile().setExecutable(true, false) }
                }
            }
        }
    }

    fun recordGeneratedJava(project: Path, item: GeneratedJava) {
        generatedJava.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedMapOf() }[item.relPath] = item
    }

    fun generatedJava(project: Path): List<GeneratedJava> =
        generatedJava[project.toAbsolutePath().normalize()]?.values?.toList().orEmpty()

    fun setGeneratedMixinPackage(project: Path, pkg: String) {
        generatedMixinPackages[project.toAbsolutePath().normalize()] = pkg
    }

    fun generatedMixinPackage(project: Path): String? =
        generatedMixinPackages[project.toAbsolutePath().normalize()]

    fun addCommonMixin(project: Path, simpleName: String) {
        addedCommonMixins.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(simpleName)
    }

    fun commonMixins(project: Path): Set<String> =
        addedCommonMixins[project.toAbsolutePath().normalize()].orEmpty()

    fun addClientMixin(project: Path, simpleName: String) {
        addedClientMixins.computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }.add(simpleName)
    }

    fun clientMixins(project: Path): Set<String> =
        addedClientMixins[project.toAbsolutePath().normalize()].orEmpty()
}

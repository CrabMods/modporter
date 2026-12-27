package com.modporter.rules.fabric1211to2612

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.EditBatch
import com.modporter.core.pipeline.PassResult
import com.modporter.registry.SdkPair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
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
 * and buffers cross-pass staged writes for a single publication gate at ValidationPass.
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

    // A provider invocation can have a distinct Gradle root and Java module.
    // Standalone passes retain their original per-project keys.
    private var module: Path? = null
    private var buildRoot: Path? = null
    private var publication: EditBatch? = null

    fun begin(project: Path, batch: EditBatch) {
        check(module == null)
        module = project
        buildRoot = project
        publication = batch
    }

    fun bindBuildRoot(root: Path) {
        check(requireNotNull(module).startsWith(root))
        buildRoot = root
    }

    fun finish() {
        module?.let(::resetProjectState)
        module = null
        buildRoot = null
        publication = null
    }

    fun sourceModule(project: Path): Path = module ?: project

    private fun key(project: Path): Path {
        val path = project.toAbsolutePath().normalize()
        return if (path == buildRoot) requireNotNull(module) else path
    }

    fun resetProjectState(project: Path) {
        val norm = key(project)
        generatedJava.remove(norm)
        addedCommonMixins.remove(norm)
        addedClientMixins.remove(norm)
        generatedMixinPackages.remove(norm)
        stagedWrites.remove(norm)
        stagedExecutables.remove(norm)
        priorRefusal.remove(norm)
    }

    fun markRefusal(project: Path) {
        priorRefusal[key(project)] = true
    }

    fun hasPriorRefusal(project: Path): Boolean =
        priorRefusal[key(project)] == true

    fun readText(project: Path, file: Path): String {
        val normProj = key(project)
        val normFile = file.toAbsolutePath().normalize()
        return stagedWrites[normProj]?.get(normFile) ?: normFile.readText()
    }

    fun fileExists(project: Path, file: Path): Boolean {
        val normProj = key(project)
        val normFile = file.toAbsolutePath().normalize()
        return (stagedWrites[normProj]?.containsKey(normFile) == true) || normFile.isRegularFile()
    }

    fun stagedJavaFiles(project: Path, javaRoots: List<Path>): List<Path> {
        val normProj = key(project)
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
        val root = key(project)
        if (passHasRefusals) {
            if (!deferFlush && write) return
            markRefusal(root)
        }
        // Refusal vetoes publication, not analysis. Later passes must see the
        // complete plan, including valid changes from the refusing pass.
        val writes = stagedWrites.computeIfAbsent(root) { linkedMapOf() }
        for ((path, content) in localWrites) writes[path.toAbsolutePath().normalize()] = content
        if (!write) return
        val execs = stagedExecutables.computeIfAbsent(root) { linkedSetOf() }
        for (path in localExecs) execs.add(path.toAbsolutePath().normalize())
        if (!deferFlush) {
            try {
                preflight(root)?.let { throw java.io.IOException(it) }
                flushStagedInternal(root)
            } finally {
                stagedWrites.remove(root)
                stagedExecutables.remove(root)
            }
        }
    }

    fun flushOrDiscardAtValidation(project: Path, result: PassResult, write: Boolean): PassResult {
        val root = key(project)
        val batch = publication ?: EditBatch()
        try {
            val blocked = hasPriorRefusal(root) || result.errorCount != 0 || result.skipped.isNotEmpty()
            val conflict = if (blocked) null else preflight(root)
            val checked = if (conflict == null) result else result.copy(errors = result.errors + conflict)
            return when {
                !write -> batch.preview().track(checked)
                blocked || conflict != null -> batch.discard(checked)
                else -> batch.commit(checked) { flushStagedInternal(root) }
            }
        } finally {
            resetProjectState(root)
        }
    }

    /** Check the entire plan before creating even the first parent directory. */
    private fun preflight(root: Path): String? {
        val base = buildRoot ?: root
        val writes = stagedWrites[root].orEmpty()
        val targets = writes.keys + stagedExecutables[root].orEmpty()
        if (base.toRealPath() != base) return "Linked project root cannot be published."
        for (path in targets) {
            if (!path.startsWith(base) || path == base) return "Planned destination escapes the project."
            fun blocked(reason: String) = "Cannot publish " + base.relativize(path) + ": " + reason
            var parent = base
            for (part in base.relativize(path.parent)) {
                parent = parent.resolve(part)
                if (parent in targets || (!Files.notExists(parent, NOFOLLOW_LINKS) &&
                        !Files.isDirectory(parent, NOFOLLOW_LINKS))) return blocked("blocked or linked parent")
                if (Files.isDirectory(parent, NOFOLLOW_LINKS) && !Files.isWritable(parent))
                    return blocked("parent is not writable")
            }
            if (Files.notExists(path, NOFOLLOW_LINKS)) {
                if (path !in writes) return blocked("missing executable")
            } else if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !Files.isWritable(path)) {
                return blocked("destination is linked, obstructed or not writable")
            }
        }
        return null
    }

    private fun flushStagedInternal(root: Path) {
        for ((path, content) in stagedWrites[root].orEmpty()) {
            Files.createDirectories(path.parent)
            path.writeText(content)
        }
        for (path in stagedExecutables[root].orEmpty()) {
            val view = Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
            if (view != null) {
                val perms = view.readAttributes().permissions().toMutableSet()
                if (perms.add(PosixFilePermission.OWNER_EXECUTE)) {
                    perms.add(PosixFilePermission.GROUP_EXECUTE)
                    perms.add(PosixFilePermission.OTHERS_EXECUTE)
                    Files.setPosixFilePermissions(path, perms)
                }
            } else if (!Files.isExecutable(path) && !path.toFile().setExecutable(true, false)) {
                throw java.io.IOException("Cannot set launcher execute permission")
            }
        }
    }

    fun recordGeneratedJava(project: Path, item: GeneratedJava) {
        generatedJava.computeIfAbsent(key(project)) { linkedMapOf() }[item.relPath] = item
    }

    fun generatedJava(project: Path): List<GeneratedJava> =
        generatedJava[key(project)]?.values?.toList().orEmpty()

    fun setGeneratedMixinPackage(project: Path, pkg: String) {
        generatedMixinPackages[key(project)] = pkg
    }

    fun generatedMixinPackage(project: Path): String? =
        generatedMixinPackages[key(project)]

    fun addCommonMixin(project: Path, simpleName: String) {
        addedCommonMixins.computeIfAbsent(key(project)) { linkedSetOf() }.add(simpleName)
    }

    fun commonMixins(project: Path): Set<String> =
        addedCommonMixins[key(project)].orEmpty()

    fun addClientMixin(project: Path, simpleName: String) {
        addedClientMixins.computeIfAbsent(key(project)) { linkedSetOf() }.add(simpleName)
    }

    fun clientMixins(project: Path): Set<String> =
        addedClientMixins[key(project)].orEmpty()
}

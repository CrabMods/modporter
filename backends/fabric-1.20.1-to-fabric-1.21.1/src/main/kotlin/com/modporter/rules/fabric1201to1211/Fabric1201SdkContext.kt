package com.modporter.rules.fabric1201to1211

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.EditBatch
import com.modporter.core.pipeline.FileBaseline
import com.modporter.core.pipeline.FilePublishPlan
import com.modporter.core.pipeline.FilePublishTransaction
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PublishOutcome
import com.modporter.core.pipeline.PublicationStatus
import com.modporter.registry.SdkPair
import javassist.ClassPool
import javassist.CtClass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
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
internal class Fabric1201SdkContext(
    val sdkPair: SdkPair? = null,
) {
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

        // An inherited declaration alone does not prove the owner or descriptor encoded
        // at a Mixin INVOKE site. Inspect the selected caller's actual method references.
        fun staticCalls(owner: String, method: String, descriptor: String): List<String>? {
            val caller = getClass(owner)?.declaredMethods?.singleOrNull {
                it.name == method && it.signature == descriptor
            } ?: return null
            val info = caller.methodInfo2
            val it = info.codeAttribute?.iterator() ?: return null
            val cp = info.constPool
            return buildList {
                while (it.hasNext()) {
                    val pc = it.next()
                    if (it.byteAt(pc) != javassist.bytecode.Opcode.INVOKESTATIC) continue
                    val ref = it.u16bitAt(pc + 1)
                    if (cp.getTag(ref) != javassist.bytecode.ConstPool.CONST_Methodref) continue
                    val target = cp.getMethodrefClassName(ref).replace('.', '/')
                    add("L$target;" + cp.getMethodrefName(ref) + cp.getMethodrefType(ref))
                }
            }
        }

        fun fieldDescriptor(ownerFqn: String, fieldName: String): String? {
            val ct = getClass(ownerFqn) ?: return null
            val f = runCatching { ct.getDeclaredField(fieldName) }.getOrNull() ?: return null
            return runCatching { f.signature }.getOrNull()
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

    private class ProjectRun(root: Path) {
        val generatedJava = linkedMapOf<String, GeneratedJava>()
        val generatedResources = linkedMapOf<String, GeneratedResource>()
        val addedMainEntrypoints = linkedSetOf<String>()
        val addedClientEntrypoints = linkedSetOf<String>()
        val addedClientMixins = linkedSetOf<String>()
        val migratedShapedRecipeTypes = linkedSetOf<String>()
        val retiredMixinClasses = linkedSetOf<String>()
        val staging = StagedFs(root)
        val batch = EditBatch()
        var refused = false
    }

    private val runs = ConcurrentHashMap<Path, ProjectRun>()
    private fun state(project: Path): ProjectRun {
        val norm = project.toAbsolutePath().normalize()
        return runs.computeIfAbsent(norm) { ProjectRun(norm) }
    }

    fun finishProject(project: Path) {
        runs.remove(project.toAbsolutePath().normalize())?.let { run ->
            if (run.batch.status == PublicationStatus.STAGED) run.batch.discard()
            run.staging.clear()
        }
    }

    fun trackResult(project: Path, result: PassResult): PassResult =
        state(project).batch.track(result)

    fun flushOrDiscard(project: Path, result: PassResult, write: Boolean): PassResult {
        val norm = project.toAbsolutePath().normalize()
        val run = state(norm)
        val batch = run.batch
        val blocked = run.refused || result.errorCount != 0 || result.skipped.isNotEmpty()
        if (!write) {
            return batch.preview().track(result)
        }
        if (blocked) {
            return batch.discard(result)
        }
        val (plan, planError) = run.staging.buildPublishPlan(norm)
        if (planError != null || plan == null) {
            return batch.discard(result.copy(errors = result.errors + (planError ?: "Invalid publication plan.")))
        }
        val conflict = FilePublishTransaction.preflight(plan)
        if (conflict != null) {
            return batch.discard(result.copy(errors = result.errors + conflict))
        }
        return batch.commitTransaction(result) { FilePublishTransaction().execute(plan) }
    }

    /**
     * In-memory staged filesystem supporting intra-pass and cross-pass atomic writes, moves,
     * deletes, and empty-directory cleanups. Published via the shared [FilePublishTransaction]
     * strictly when write=true and total refusals across all passes == 0.
     */
    class StagedFs(
        private val root: Path? = null,
        private val executor: (FilePublishPlan) -> PublishOutcome = { FilePublishTransaction().execute(it) },
    ) {
        private val writes = linkedMapOf<Path, String>()
        private val moves = linkedMapOf<Path, Path>() // dst -> original src on disk
        private val movedSources = linkedSetOf<Path>()
        private val deletes = linkedSetOf<Path>()
        private val cleanupEmptyDirs = linkedSetOf<Path>()
        private val baselines = ConcurrentHashMap<Path, FileBaseline>()

        private fun norm(path: Path): Path = path.toAbsolutePath().normalize()

        private fun recordBaselineIfMissing(path: Path, bytes: ByteArray? = null) {
            val n = norm(path)
            if (baselines.containsKey(n)) return
            if (bytes != null) {
                baselines.putIfAbsent(n, FileBaseline.Present(FilePublishTransaction.sha256(bytes)))
                return
            }
            when {
                Files.notExists(n, NOFOLLOW_LINKS) -> baselines.putIfAbsent(n, FileBaseline.Absent)
                !Files.isSymbolicLink(n) && Files.isRegularFile(n, NOFOLLOW_LINKS) -> {
                    runCatching { Files.readAllBytes(n) }.getOrNull()?.let { live ->
                        baselines.putIfAbsent(n, FileBaseline.Present(FilePublishTransaction.sha256(live)))
                    }
                }
            }
        }

        fun stageWrite(path: Path, content: String) {
            val n = norm(path)
            recordBaselineIfMissing(n)
            deletes.remove(n)
            writes[n] = content
        }

        fun stageMove(src: Path, dst: Path) {
            val ns = norm(src)
            val nd = norm(dst)
            if (ns == nd) return
            recordBaselineIfMissing(ns)
            recordBaselineIfMissing(nd)
            deletes.remove(nd)
            val stagedContent = writes.remove(ns)
            if (stagedContent != null) {
                writes[nd] = stagedContent
                val origSrc = moves.remove(ns)
                if (origSrc != null) {
                    moves[nd] = origSrc
                } else if (Files.exists(ns)) {
                    deletes.add(ns)
                    movedSources.add(ns)
                }
            } else {
                val origSrc = moves.remove(ns) ?: ns
                recordBaselineIfMissing(origSrc)
                moves[nd] = origSrc
                movedSources.add(ns)
                movedSources.add(origSrc)
            }
        }

        fun stageDelete(path: Path) {
            val n = norm(path)
            recordBaselineIfMissing(n)
            writes.remove(n)
            val origSrc = moves.remove(n)
            if (origSrc != null) {
                recordBaselineIfMissing(origSrc)
                deletes.add(origSrc)
            }
            deletes.add(n)
        }

        fun stageCleanupEmptyDir(dir: Path) {
            cleanupEmptyDirs.add(norm(dir))
        }

        fun exists(path: Path): Boolean {
            val n = norm(path)
            if (n in writes || n in moves) return true
            if (n in deletes || n in movedSources) return false
            return Files.exists(n)
        }

        fun isRegularFile(path: Path): Boolean {
            val n = norm(path)
            if (n in writes || n in moves) return true
            if (n in deletes || n in movedSources) return false
            return Files.isRegularFile(n)
        }

        fun readText(path: Path): String {
            val n = norm(path)
            writes[n]?.let { return it }
            val live = moves[n] ?: n
            val bytes = Files.readAllBytes(live)
            recordBaselineIfMissing(live, bytes)
            return bytes.toString(UTF_8)
        }

        fun readBytes(path: Path): ByteArray {
            val n = norm(path)
            writes[n]?.let { return it.toByteArray(UTF_8) }
            val live = moves[n] ?: n
            val bytes = Files.readAllBytes(live)
            recordBaselineIfMissing(live, bytes)
            return bytes
        }

        fun listRegularFilesUnder(dir: Path): List<Path> {
            val nd = norm(dir)
            val result = linkedSetOf<Path>()
            if (Files.isDirectory(nd)) {
                Files.walk(nd).use { s ->
                    s.filter { Files.isRegularFile(it) }.forEach { p ->
                        val np = norm(p)
                        if (np !in deletes && np !in movedSources) result.add(np)
                    }
                }
            }
            for (p in writes.keys) {
                if (p.startsWith(nd) && p != nd) result.add(p)
            }
            for (p in moves.keys) {
                if (p.startsWith(nd) && p != nd) result.add(p)
            }
            return result.sorted()
        }

        fun allStagedJavaFiles(baseJavaFiles: List<Path>): List<Path> {
            val result = linkedSetOf<Path>()
            for (f in baseJavaFiles) {
                val nf = norm(f)
                if (nf !in deletes && nf !in movedSources) result.add(nf)
            }
            for (p in writes.keys) {
                if (p.fileName.toString().endsWith(".java")) result.add(p)
            }
            for (p in moves.keys) {
                if (p.fileName.toString().endsWith(".java")) result.add(p)
            }
            return result.sorted()
        }

        fun blockedAncestor(path: Path): Path? =
            generateSequence(norm(path).parent) { it.parent }.firstOrNull {
                it in moves || it in writes ||
                    (!Files.notExists(it, NOFOLLOW_LINKS) && !Files.isDirectory(it, NOFOLLOW_LINKS))
            }

        private fun displayRel(base: Path, path: Path): String =
            if (path.startsWith(base)) base.relativize(path).toString().replace('\\', '/')
            else path.fileName?.toString() ?: "path"

        fun buildPublishPlan(projectRoot: Path? = root): Pair<FilePublishPlan?, String?> {
            val destinations = moves.keys + writes.keys
            val removals = (moves.values + deletes).toSet() - destinations
            val base = (projectRoot ?: inferCommonRoot(destinations + removals + cleanupEmptyDirs))
                ?.toAbsolutePath()?.normalize()
            if (base == null) {
                if (destinations.isEmpty() && removals.isEmpty() && cleanupEmptyDirs.isEmpty()) {
                    return null to null
                }
                return null to "Missing project root for staged publication."
            }
            for (dst in destinations) {
                if (blockedAncestor(dst) != null) {
                    return null to "Cannot publish ${displayRel(base, dst)}: blocked or linked parent"
                }
                if (dst in moves && !Files.notExists(dst, NOFOLLOW_LINKS)) {
                    return null to "Cannot publish ${displayRel(base, dst)}: occupied destination"
                }
            }
            for (src in moves.values + deletes) {
                if (blockedAncestor(src) != null || Files.isSymbolicLink(src) || !Files.isRegularFile(src, NOFOLLOW_LINKS)) {
                    return null to "Cannot publish ${displayRel(base, src)}: missing or unsafe source"
                }
            }
            val planWrites = linkedMapOf<Path, ByteArray>()
            for (dst in destinations) {
                val bytes = writes[dst]?.toByteArray(UTF_8) ?: try {
                    Files.readAllBytes(moves.getValue(dst))
                } catch (e: IOException) {
                    return null to "Cannot publish ${displayRel(base, dst)}: source is not readable (${e.javaClass.simpleName})"
                }
                planWrites[dst] = bytes
            }
            val planBaselines = LinkedHashMap<Path, FileBaseline>(baselines)
            for (dst in moves.keys) {
                planBaselines.putIfAbsent(dst, FileBaseline.Absent)
            }
            return FilePublishPlan(
                root = base,
                writes = planWrites,
                deletes = LinkedHashSet(removals),
                executables = emptySet(),
                expectedBaselines = planBaselines,
                cleanupEmptyDirs = LinkedHashSet(cleanupEmptyDirs),
            ) to null
        }

        private fun inferCommonRoot(paths: Collection<Path>): Path? {
            var current = paths.firstOrNull()?.parent ?: return null
            for (path in paths) {
                while (!path.startsWith(current)) {
                    current = current.parent ?: return null
                }
            }
            return current
        }

        fun flush(projectRoot: Path? = root) {
            try {
                val (plan, planError) = buildPublishPlan(projectRoot)
                if (planError != null) throw IOException(planError)
                if (plan == null) return
                when (val outcome = executor(plan)) {
                    PublishOutcome.Committed -> Unit
                    is PublishOutcome.Discarded -> throw IOException(outcome.error)
                    is PublishOutcome.RolledBack -> throw IOException(outcome.error)
                    is PublishOutcome.PartialOrUnknown -> throw IOException(outcome.errors.joinToString("; "))
                }
            } finally {
                clear()
            }
        }

        fun clear() {
            writes.clear()
            moves.clear()
            movedSources.clear()
            deletes.clear()
            cleanupEmptyDirs.clear()
            baselines.clear()
        }
    }

    fun staging(project: Path): StagedFs = state(project).staging

    fun recordOutcome(project: Path, blocked: Boolean) {
        if (blocked) state(project).refused = true
    }

    fun isBlocked(project: Path): Boolean =
        runs[project.toAbsolutePath().normalize()]?.refused == true

    fun recordGeneratedJava(project: Path, item: GeneratedJava) {
        state(project).generatedJava[item.relPath] = item
    }

    fun generatedJava(project: Path): List<GeneratedJava> =
        runs[project.toAbsolutePath().normalize()]?.generatedJava?.values?.toList().orEmpty()

    fun recordGeneratedResource(project: Path, item: GeneratedResource) {
        state(project).generatedResources[item.relPath] = item
    }

    fun generatedResources(project: Path): List<GeneratedResource> =
        runs[project.toAbsolutePath().normalize()]?.generatedResources?.values?.toList().orEmpty()

    fun addMainEntrypoint(project: Path, fqn: String) {
        state(project).addedMainEntrypoints.add(fqn)
    }

    fun mainEntrypoints(project: Path): Set<String> =
        runs[project.toAbsolutePath().normalize()]?.addedMainEntrypoints.orEmpty()

    fun addClientEntrypoint(project: Path, fqn: String) {
        state(project).addedClientEntrypoints.add(fqn)
    }

    fun clientEntrypoints(project: Path): Set<String> =
        runs[project.toAbsolutePath().normalize()]?.addedClientEntrypoints.orEmpty()

    fun addClientMixin(project: Path, simpleName: String) {
        state(project).addedClientMixins.add(simpleName)
    }

    fun clientMixins(project: Path): Set<String> =
        runs[project.toAbsolutePath().normalize()]?.addedClientMixins.orEmpty()

    fun recordMigratedShapedRecipeType(project: Path, recipeTypeId: String) {
        state(project).migratedShapedRecipeTypes.add(recipeTypeId)
    }

    fun migratedShapedRecipeTypeIds(project: Path): Set<String> =
        runs[project.toAbsolutePath().normalize()]?.migratedShapedRecipeTypes.orEmpty()

    fun recordRetiredMixinClass(project: Path, mixinFqn: String) {
        state(project).retiredMixinClasses.add(mixinFqn)
    }

    fun retiredMixinClasses(project: Path): Set<String> =
        runs[project.toAbsolutePath().normalize()]?.retiredMixinClasses.orEmpty()
}

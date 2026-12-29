package com.modporter.rules.fabric262to2612

import com.modporter.core.pipeline.ProjectFileJournal
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.registry.SdkPair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Shared paired SDK context for an unobfuscated Fabric 26.2 (source) -> Fabric 26.1.2 (target) run.
 * Indexes nested Fabric API JiJ JARs (`META-INF/jars`) into JavaParser SymbolSolvers
 * and reads exact declared member tables and JVM `Code`-attribute invoke/field targets
 * directly from source (26.2) and target (26.1.2) JAR bytecode.
 */
internal class Fabric262To2612SdkContext(
    val sdkPair: SdkPair? = null,
    private val sourceJarOverride: Path? = null,
    private val targetJarOverride: Path? = null,
    private val targetClasspathOverride: List<Path> = emptyList(),
    val deferFlush: Boolean = false,
    private val gradleCacheRootOverride: Path? = null,
) {
    data class ModInfo(val id: String, val version: String, val jar: Path)
    data class TransitiveDepInspection(
        val incompatible262: List<String> = emptyList(),
        val inspectionErrors: List<String> = emptyList(),
    )
    data class ClassMembers(
        val fields: Set<String>,
        val methods: Set<String>,
        val methodDescriptors: Map<String, List<String>> = emptyMap(),
        val varargsMethodKeys: Set<String> = emptySet(),
        val superInternalName: String? = null,
        val interfaceInternalNames: List<String> = emptyList(),
        val methodInvokes: Map<String, Set<String>> = emptyMap(),
        val methodFields: Map<String, Set<String>> = emptyMap(),
        val methodSignatures: Map<String, String> = emptyMap(),
        val methodAccess: Map<String, Int> = emptyMap(),
        val clinitStringFields: Map<String, String> = emptyMap(),
        val fieldSignatures: Map<String, String> = emptyMap(),
        val fieldDescriptors: Map<String, String> = emptyMap(),
        val fieldAccess: Map<String, Int> = emptyMap(),
        val classAccess: Int = 0x0001,
    )
    data class ParsedMethodDescriptor(
        val raw: String,
        val paramTypes: List<String>,
        val rawParamJvmTypes: List<String>,
        val returnType: String,
    )

    private val sourceMemberCache = mutableMapOf<String, ClassMembers?>()
    private val targetMemberCache = mutableMapOf<String, ClassMembers?>()
    private val sourceMethodHierarchyCache = mutableMapOf<Pair<String, String>, Boolean>()
    private val targetMethodHierarchyCache = mutableMapOf<Pair<String, String>, Boolean>()
    private val sourceFieldHierarchyCache = mutableMapOf<Pair<String, String>, Boolean>()
    private val targetFieldHierarchyCache = mutableMapOf<Pair<String, String>, Boolean>()
    private val sourceMethodArityHierarchyCache = mutableMapOf<Triple<String, String, Int>, Boolean>()
    private val targetMethodArityHierarchyCache = mutableMapOf<Triple<String, String, Int>, Boolean>()

    /**
     * Tracks whether an earlier pass in the same pipeline run recorded any refusal/error,
     * allowing downstream passes (e.g. Gradle/Resource, Validation) to abstain from flushing staged disk writes.
     */
    var hasPriorRefusal: Boolean = false

    /**
     * Cross-pass staged file contents buffered when [deferFlush] is true (pipeline runs).
     * Inspected by [Fabric262To2612ValidationPass] and flushed to disk once at the end of
     * [Fabric262To2612ValidationPass.apply] ONLY when zero refusals/errors occurred across all passes.
     */
    val stagedWrites: LinkedHashMap<Path, String> = linkedMapOf()
    private var journal: ProjectFileJournal? = null

    fun inputs(root: Path): ProjectFileJournal {
        if (!deferFlush) return ProjectFileJournal(root)
        val active = journal ?: ProjectFileJournal(root).also { journal = it }
        require(active.root == root) { "Project changed across staged passes" }
        return active
    }

    fun discard() {
        stagedWrites.clear()
        journal = null
    }

    val sourceClassIndex: Set<String> by lazy {
        val jars = listOfNotNull(sourceJarOverride ?: sdkPair?.source) + sdkPair?.sourceClasspath.orEmpty()
        indexJarClasses(jars)
    }

    val targetClassIndex: Set<String> by lazy {
        val cp = targetClasspathOverride.ifEmpty { sdkPair?.targetClasspath.orEmpty() }
        val jars = listOfNotNull(targetJarOverride ?: sdkPair?.target) + cp
        indexJarClasses(jars)
    }

    val targetModsById: Map<String, ModInfo> by lazy {
        val jars = targetClasspathOverride.ifEmpty { sdkPair?.targetClasspath.orEmpty() }
        val map = linkedMapOf<String, ModInfo>()
        for (jar in jars) {
            for (info in readFabricModInfos(jar)) {
                map.putIfAbsent(info.id, info)
            }
        }
        map
    }

    val sourceModsById: Map<String, ModInfo> by lazy {
        val pair = sdkPair ?: return@lazy emptyMap()
        val map = linkedMapOf<String, ModInfo>()
        for (jar in pair.sourceClasspath) {
            for (info in readFabricModInfos(jar)) {
                map.putIfAbsent(info.id, info)
            }
        }
        map
    }

    fun hasClassInSourceSdk(fqn: String): Boolean {
        if (sourceClassIndex.isEmpty()) return false
        val internal = toJvmInternalName(fqn)
        return internal in sourceClassIndex || fqn.replace('.', '/') in sourceClassIndex
    }

    fun hasClassInTargetSdk(fqn: String): Boolean {
        if (targetClassIndex.isEmpty()) return false
        val internal = toJvmInternalName(fqn)
        return internal in targetClassIndex || fqn.replace('.', '/') in targetClassIndex
    }

    fun createSourceSolver(info: Fabric262To2612ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric262To2612ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    /**
     * Returns ALL declared field/method names, exact JVM method descriptors, and `Code` refs
     * for [fqnOrInternal] from the source 26.2 SDK JAR, or `null` if unavailable.
     */
    fun declaredMembersInSource(fqnOrInternal: String): ClassMembers? {
        val sourceJar = sourceJarOverride ?: sdkPair?.source ?: return null
        val sourceCp = sdkPair?.sourceClasspath.orEmpty()
        val internal = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        return sourceMemberCache.getOrPut(internal) {
            val entryName = "$internal.class"
            val bytes = readClassEntry(sourceJar, entryName)
                ?: sourceCp.firstNotNullOfOrNull { readClassEntry(it, entryName, includeJij = true) }
                ?: return@getOrPut null
            parseClassMembers(bytes)
        }
    }

    /**
     * Returns ALL declared field/method names, exact JVM method descriptors, and `Code` refs
     * for [fqnOrInternal] from the target 26.1.2 SDK JAR, or `null` if unavailable.
     */
    fun declaredMembersInTarget(fqnOrInternal: String): ClassMembers? {
        val targetJar = targetJarOverride ?: sdkPair?.target
        val targetCp = targetClasspathOverride.ifEmpty { sdkPair?.targetClasspath.orEmpty() }
        if (targetJar == null && targetCp.isEmpty()) return null
        val internal = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        return targetMemberCache.getOrPut(internal) {
            val entryName = "$internal.class"
            val bytes = (targetJar?.let { readClassEntry(it, entryName) })
                ?: targetCp.firstNotNullOfOrNull { readClassEntry(it, entryName, includeJij = true) }
                ?: return@getOrPut null
            parseClassMembers(bytes)
        }
    }

    /**
     * Inspects local offline Gradle / Maven cache metadata (`.pom` / `.module`) for
     * [group]:[artifact]:[version] and returns any transitive Minecraft 26.2 / Fabric 26.2
     * dependencies declared by that artifact. Performs zero network I/O.
     */
    fun findCachedTransitive262Deps(group: String, artifact: String, version: String): List<String> =
        inspectCachedTransitive262Deps(group, artifact, version).incompatible262

    fun inspectCachedTransitive262Deps(group: String, artifact: String, version: String): TransitiveDepInspection {
        if (group.isBlank() || artifact.isBlank() || version.isBlank() || version.contains('$')) {
            return TransitiveDepInspection()
        }
        val metadataFiles = linkedSetOf<Path>()
        val jarFiles = linkedSetOf<Path>()

        val gradleHomes = mutableListOf<Path>()
        if (gradleCacheRootOverride != null) {
            gradleHomes.add(gradleCacheRootOverride)
        } else {
            System.getenv("GRADLE_USER_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let { gradleHomes.add(Path.of(it)) }
            System.getProperty("user.home")?.trim()?.takeIf { it.isNotEmpty() }?.let { gradleHomes.add(Path.of(it, ".gradle")) }
        }
        for (gh in gradleHomes.distinct()) {
            val roots = listOf(
                gh.resolve("caches/modules-2/files-2.1").resolve(group).resolve(artifact).resolve(version),
                gh.resolve(group).resolve(artifact).resolve(version),
            )
            for (r in roots) {
                if (!r.isDirectory()) continue
                runCatching {
                    Files.walk(r, 3).use { stream ->
                        stream.filter { it.isRegularFile() }.forEach { p ->
                            val fn = p.fileName.toString()
                            if (fn.endsWith(".pom") || fn.endsWith(".module")) {
                                metadataFiles.add(p)
                            } else if (fn.endsWith(".jar") && !fn.endsWith("-sources.jar") && !fn.endsWith("-javadoc.jar")) {
                                jarFiles.add(p)
                            }
                        }
                    }
                }
            }
        }
        if (gradleCacheRootOverride == null) {
            System.getProperty("user.home")?.trim()?.takeIf { it.isNotEmpty() }?.let { uh ->
                val m2Dir = Path.of(uh, ".m2", "repository")
                    .resolve(group.replace('.', '/'))
                    .resolve(artifact)
                    .resolve(version)
                if (m2Dir.isDirectory()) {
                    val pom = m2Dir.resolve("$artifact-$version.pom")
                    if (pom.isRegularFile()) metadataFiles.add(pom)
                    val jar = m2Dir.resolve("$artifact-$version.jar")
                    if (jar.isRegularFile()) jarFiles.add(jar)
                }
            }
        }

        if (metadataFiles.isEmpty() && jarFiles.isEmpty()) return TransitiveDepInspection()
        val hits = linkedSetOf<String>()
        val errors = linkedSetOf<String>()
        for (mf in metadataFiles) {
            val fn = mf.fileName.toString()
            val text = try {
                mf.readText(UTF_8)
            } catch (e: Exception) {
                errors.add("unreadable-metadata:$fn(${e.javaClass.simpleName})")
                continue
            }
            if (fn.endsWith(".pom")) {
                collect262DepsFromPom(text, hits)
            } else if (fn.endsWith(".module")) {
                collect262DepsFromGradleModule(text, fn, hits, errors)
            }
        }
        for (jf in jarFiles) {
            collect262DepsFromFabricModJar(jf, hits, errors)
        }
        return TransitiveDepInspection(incompatible262 = hits.sorted(), inspectionErrors = errors.sorted())
    }

    private fun collect262DepsFromFabricModJar(
        jarPath: Path,
        out: MutableSet<String>,
        errors: MutableSet<String>,
    ) {
        fun inspectFmjJson(rawJson: String, sourceLabel: String) {
            val root = try {
                Json.parseToJsonElement(rawJson).jsonObject
            } catch (e: Exception) {
                errors.add("malformed-fabric-mod-json:$sourceLabel(${e.javaClass.simpleName})")
                return
            }
            val modId = (root["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: "unknown"
            val depsEl = root["depends"] ?: return
            val deps = depsEl as? JsonObject ?: run {
                errors.add("malformed-fabric-mod-json-depends:$sourceLabel:$modId")
                return
            }
            val mcEl = deps["minecraft"] ?: return
            val clauses: List<String> = when (mcEl) {
                is JsonPrimitive -> {
                    if (!mcEl.isString || mcEl.content.isBlank()) {
                        errors.add("malformed-minecraft-range:$sourceLabel:$modId")
                        return
                    }
                    listOf(mcEl.content)
                }
                is JsonArray -> {
                    if (mcEl.isEmpty()) {
                        errors.add("malformed-minecraft-range:$sourceLabel:$modId(empty)")
                        return
                    }
                    val parsed = mutableListOf<String>()
                    for (el in mcEl) {
                        val prim = el as? JsonPrimitive
                        if (prim == null || !prim.isString || prim.content.isBlank()) {
                            errors.add("malformed-minecraft-range:$sourceLabel:$modId")
                            return
                        }
                        parsed.add(prim.content)
                    }
                    parsed
                }
                else -> {
                    errors.add("malformed-minecraft-range:$sourceLabel:$modId")
                    return
                }
            }
            val eval2612 = clauses.map { it to fabricMcRangeAccepts(it, 26, 1, 2) }
            val eval262 = clauses.map { it to fabricMcRangeAccepts(it, 26, 2, 0) }
            val unsupported = (eval2612 + eval262).filter { it.second == null }.map { it.first }.distinct()
            if (unsupported.isNotEmpty()) {
                for (bad in unsupported) {
                    errors.add("unsupported-minecraft-range:$sourceLabel:$modId($bad)")
                }
                return
            }
            val accepts2612 = eval2612.any { it.second == true }
            val accepts262 = eval262.any { it.second == true }
            if (!accepts2612 && accepts262) {
                out.add("fabric.mod.json:$modId(minecraft=${clauses.joinToString(" || ")})")
            }
        }

        try {
            JarFile(jarPath.toFile()).use { jf ->
                jf.getJarEntry("fabric.mod.json")?.let { e ->
                    inspectFmjJson(jf.getInputStream(e).readBytes().toString(UTF_8), jarPath.fileName.toString())
                }
                val entries = jf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory && e.name.startsWith("META-INF/jars/") && e.name.endsWith(".jar")) {
                        try {
                            val nestedBytes = jf.getInputStream(e).use { it.readBytes() }
                            readZipEntryStrict(nestedBytes, "fabric.mod.json")?.let { fmjBytes ->
                                inspectFmjJson(fmjBytes.toString(UTF_8), "${jarPath.fileName}!${e.name}")
                            }
                        } catch (ex: Exception) {
                            errors.add("unreadable-nested-jar:${jarPath.fileName}!${e.name}(${ex.javaClass.simpleName})")
                        }
                    }
                }
            }
        } catch (ex: Exception) {
            errors.add("unreadable-jar:${jarPath.fileName}(${ex.javaClass.simpleName})")
        }
    }

    private fun readZipEntryStrict(zipBytes: ByteArray, entryName: String): ByteArray? {
        if (zipBytes.size < 4 || zipBytes[0] != 0x50.toByte() || zipBytes[1] != 0x4B.toByte()) {
            throw java.util.zip.ZipException("Invalid ZIP magic bytes in nested archive")
        }
        var sawEntry = false
        var hit: ByteArray? = null
        java.util.zip.ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var ze = zis.nextEntry
            while (ze != null) {
                sawEntry = true
                if (ze.name == entryName) {
                    hit = zis.readBytes()
                }
                zis.closeEntry()
                ze = zis.nextEntry
            }
        }
        if (!sawEntry) {
            throw java.util.zip.ZipException("Empty or truncated nested archive")
        }
        return hit
    }

    private fun fabricMcRangeAccepts(rangeExpr: String, tMaj: Int, tMin: Int, tPat: Int): Boolean? {
        val tokens = rangeExpr.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        var allTrue = true
        for (tok in tokens) {
            val res = fabricMcSinglePredicateAccepts(tok, tMaj, tMin, tPat) ?: return null
            if (!res) allTrue = false
        }
        return allTrue
    }

    private fun fabricMcSinglePredicateAccepts(pred: String, tMaj: Int, tMin: Int, tPat: Int): Boolean? {
        val p = pred.trim()
        if (p == "*" || p == "x" || p == "X") return true
        val m = Regex("""^(>=|<=|>|<|=|~|\^)?(\d+)(?:\.(\d+|x|X|\*))?(?:\.(\d+|x|X|\*))?(-[A-Za-z0-9._-]+)?(?:\+[A-Za-z0-9._-]+)?$""")
            .matchEntire(p) ?: return null
        val op = m.groupValues[1]
        val maj = m.groupValues[2].toIntOrNull() ?: return null
        val minRaw = m.groupValues[3]
        val patRaw = m.groupValues[4]
        val pre = m.groupValues[5]
        val isMinWild = minRaw.isEmpty() || minRaw.equals("x", true) || minRaw == "*"
        val isPatWild = patRaw.isEmpty() || patRaw.equals("x", true) || patRaw == "*"
        val min = if (isMinWild) 0 else minRaw.toIntOrNull() ?: return null
        val pat = if (isPatWild) 0 else patRaw.toIntOrNull() ?: return null
        val isPre = pre.isNotEmpty()

        // Compare target (tMaj, tMin, tPat, non-prerelease) against bound (maj, min, pat, isPre)
        fun cmpTargetVs(bMaj: Int, bMin: Int, bPat: Int, bPre: Boolean): Int {
            if (tMaj != bMaj) return tMaj.compareTo(bMaj)
            if (tMin != bMin) return tMin.compareTo(bMin)
            if (tPat != bPat) return tPat.compareTo(bPat)
            return if (bPre) 1 else 0
        }

        val cmp = cmpTargetVs(maj, min, pat, isPre)
        return when (op) {
            ">=" -> cmp >= 0
            ">" -> cmp > 0
            "<=" -> cmp <= 0
            "<" -> cmp < 0
            "~" -> {
                if (cmp < 0) false
                else if (minRaw.isEmpty()) tMaj == maj
                else tMaj == maj && tMin == min
            }
            "^" -> {
                if (cmp < 0) false
                else if (maj > 0) tMaj == maj
                else if (min > 0) tMaj == maj && tMin == min
                else tMaj == maj && tMin == min && tPat == pat
            }
            "=", "" -> {
                if (minRaw.equals("x", true) || minRaw == "*") tMaj == maj
                else if (patRaw.equals("x", true) || patRaw == "*") tMaj == maj && tMin == min
                else cmp == 0
            }
            else -> null
        }
    }

    private fun collect262DepsFromPom(pomXml: String, out: MutableSet<String>) {
        val noComments = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL).replace(pomXml, "")
        val noMgmt = Regex("""<dependencyManagement\b[^>]*>.*?</dependencyManagement>""", RegexOption.DOT_MATCHES_ALL)
            .replace(noComments, "")
        val depRx = Regex("""<dependency\b[^>]*>(.*?)</dependency>""", RegexOption.DOT_MATCHES_ALL)
        fun tag(body: String, name: String): String? =
            Regex("""<$name\b[^>]*>\s*([^<\s][^<]*?)\s*</$name>""").find(body)?.groupValues?.get(1)?.trim()

        for (m in depRx.findAll(noMgmt)) {
            val body = m.groupValues[1]
            val scope = tag(body, "scope")?.lowercase()
            if (scope == "test") continue
            val g = tag(body, "groupId") ?: continue
            val a = tag(body, "artifactId") ?: continue
            val v = tag(body, "version") ?: continue
            if (isTransitive262SdkDependency(g, a, v)) {
                out.add("$g:$a:$v")
            }
        }
    }

    private fun collect262DepsFromGradleModule(
        moduleJson: String,
        sourceLabel: String,
        out: MutableSet<String>,
        errors: MutableSet<String>,
    ) {
        val rootObj = try {
            Json.parseToJsonElement(moduleJson).jsonObject
        } catch (e: Exception) {
            errors.add("malformed-gradle-module:$sourceLabel(${e.javaClass.simpleName})")
            return
        }
        val variants = rootObj["variants"] as? JsonArray ?: return
        for (vEl in variants) {
            val vObj = vEl as? JsonObject ?: continue
            val deps = vObj["dependencies"] as? JsonArray ?: continue
            for (dEl in deps) {
                val dObj = dEl as? JsonObject ?: continue
                val g = (dObj["group"] as? JsonPrimitive)?.content ?: continue
                val a = (dObj["module"] as? JsonPrimitive)?.content ?: continue
                val verObj = dObj["version"] as? JsonObject ?: continue
                val v = listOf("strictly", "requires", "prefers")
                    .firstNotNullOfOrNull { k -> (verObj[k] as? JsonPrimitive)?.content }
                    ?: continue
                if (isTransitive262SdkDependency(g, a, v)) {
                    out.add("$g:$a:$v")
                }
            }
        }
    }

    private fun indexJarClasses(jars: List<Path>): Set<String> {
        val out = hashSetOf<String>()
        for (jar in jars) {
            if (!jar.isRegularFile()) continue
            runCatching {
                JarFile(jar.toFile()).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (e.isDirectory) continue
                        if (e.name.endsWith(".class") && !e.name.startsWith("META-INF/")) {
                            out.add(e.name.removeSuffix(".class"))
                        } else if (e.name.startsWith("META-INF/jars/") && e.name.endsWith(".jar")) {
                            val nested = jf.getInputStream(e).use { it.readBytes() }
                            java.util.zip.ZipInputStream(ByteArrayInputStream(nested)).use { zis ->
                                var ze = zis.nextEntry
                                while (ze != null) {
                                    if (!ze.isDirectory && ze.name.endsWith(".class") && !ze.name.startsWith("META-INF/")) {
                                        out.add(ze.name.removeSuffix(".class"))
                                    }
                                    ze = zis.nextEntry
                                }
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private fun readClassEntry(jar: Path, entryName: String, includeJij: Boolean = false): ByteArray? {
        if (!jar.isRegularFile()) return null
        return runCatching {
            JarFile(jar.toFile()).use { jf ->
                val direct = jf.getJarEntry(entryName)
                if (direct != null) {
                    return@use jf.getInputStream(direct).use { it.readBytes() }
                }
                if (includeJij) {
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (!e.isDirectory && e.name.startsWith("META-INF/jars/") && e.name.endsWith(".jar")) {
                            val nestedBytes = jf.getInputStream(e).use { it.readBytes() }
                            val hit = readZipEntry(nestedBytes, entryName)
                            if (hit != null) return@use hit
                        }
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun readZipEntry(zipBytes: ByteArray, entryName: String): ByteArray? {
        java.util.zip.ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var ze = zis.nextEntry
            while (ze != null) {
                if (ze.name == entryName) return zis.readBytes()
                ze = zis.nextEntry
            }
        }
        return null
    }

    fun hasMethodInSourceHierarchy(fqnOrInternal: String, methodName: String): Boolean {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        return sourceMethodHierarchyCache.getOrPut(root to methodName) {
            val queue = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            queue.add(root)
            while (queue.isNotEmpty() && visited.size < 64) {
                val cur = queue.removeFirst()
                if (cur == "java/lang/Object" || !visited.add(cur)) continue
                val members = declaredMembersInSource(cur) ?: continue
                if (methodName in members.methods) return@getOrPut true
                members.superInternalName?.let { queue.add(it) }
                members.interfaceInternalNames.forEach { queue.add(it) }
            }
            false
        }
    }

    fun hasMethodInTargetHierarchy(fqnOrInternal: String, methodName: String): Boolean {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        return targetMethodHierarchyCache.getOrPut(root to methodName) {
            val queue = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            queue.add(root)
            while (queue.isNotEmpty() && visited.size < 64) {
                val cur = queue.removeFirst()
                if (cur == "java/lang/Object" || !visited.add(cur)) continue
                val members = declaredMembersInTarget(cur) ?: continue
                if (methodName in members.methods) return@getOrPut true
                members.superInternalName?.let { queue.add(it) }
                members.interfaceInternalNames.forEach { queue.add(it) }
            }
            false
        }
    }

    fun hasFieldInSourceHierarchy(fqnOrInternal: String, fieldName: String): Boolean {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        return sourceFieldHierarchyCache.getOrPut(root to fieldName) {
            val queue = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            queue.add(root)
            while (queue.isNotEmpty() && visited.size < 64) {
                val cur = queue.removeFirst()
                if (cur == "java/lang/Object" || !visited.add(cur)) continue
                val members = declaredMembersInSource(cur) ?: continue
                if (fieldName in members.fields) return@getOrPut true
                members.superInternalName?.let { queue.add(it) }
                members.interfaceInternalNames.forEach { queue.add(it) }
            }
            false
        }
    }

    fun hasFieldInTargetHierarchy(fqnOrInternal: String, fieldName: String): Boolean {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        return targetFieldHierarchyCache.getOrPut(root to fieldName) {
            val queue = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            var hasUnindexedNonJdkSupertype = false
            queue.add(root)
            while (queue.isNotEmpty() && visited.size < 64) {
                val cur = queue.removeFirst()
                if (cur == "java/lang/Object" || !visited.add(cur)) continue
                val members = declaredMembersInTarget(cur)
                if (members == null) {
                    if (!cur.startsWith("java/")) hasUnindexedNonJdkSupertype = true
                    continue
                }
                if (fieldName in members.fields) return@getOrPut true
                members.superInternalName?.let { queue.add(it) }
                members.interfaceInternalNames.forEach { queue.add(it) }
            }
            hasUnindexedNonJdkSupertype
        }
    }

    private fun descriptorAcceptsArity(
        mName: String,
        desc: String,
        arity: Int,
        varargsKeys: Set<String>,
    ): Boolean {
        val parsed = parseMethodDescriptor(desc) ?: return false
        val paramCount = parsed.paramTypes.size
        return if ("$mName$desc" in varargsKeys) {
            arity >= paramCount - 1
        } else {
            arity == paramCount
        }
    }

    private fun jdkClassHasMethodWithArity(internalName: String, methodName: String, arity: Int): Boolean {
        if (!internalName.startsWith("java/")) return false
        val cls = runCatching { Class.forName(internalName.replace('/', '.')) }.getOrNull() ?: return false
        return cls.methods.any { m ->
            m.name == methodName && if (m.isVarArgs) arity >= m.parameterCount - 1 else arity == m.parameterCount
        }
    }

    fun hasMethodWithArityInSourceHierarchy(fqnOrInternal: String, methodName: String, arity: Int): Boolean {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        return sourceMethodArityHierarchyCache.getOrPut(Triple(root, methodName, arity)) {
            val queue = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            queue.add(root)
            while (queue.isNotEmpty() && visited.size < 64) {
                val cur = queue.removeFirst()
                if (cur == "java/lang/Object" || !visited.add(cur)) continue
                val members = declaredMembersInSource(cur) ?: continue
                val descs = members.methodDescriptors[methodName].orEmpty()
                if (descs.any { descriptorAcceptsArity(methodName, it, arity, members.varargsMethodKeys) }) {
                    return@getOrPut true
                }
                members.superInternalName?.let { queue.add(it) }
                members.interfaceInternalNames.forEach { queue.add(it) }
            }
            false
        }
    }

    fun hasMethodWithArityInTargetHierarchy(fqnOrInternal: String, methodName: String, arity: Int): Boolean {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        return targetMethodArityHierarchyCache.getOrPut(Triple(root, methodName, arity)) {
            val queue = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            var hasUnindexedNonJdkSupertype = false
            queue.add(root)
            while (queue.isNotEmpty() && visited.size < 64) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                if (cur == "java/lang/Object") {
                    if (jdkClassHasMethodWithArity(cur, methodName, arity)) return@getOrPut true
                    continue
                }
                val members = declaredMembersInTarget(cur)
                if (members == null) {
                    if (cur.startsWith("java/")) {
                        if (jdkClassHasMethodWithArity(cur, methodName, arity)) return@getOrPut true
                    } else {
                        hasUnindexedNonJdkSupertype = true
                    }
                    continue
                }
                val descs = members.methodDescriptors[methodName].orEmpty()
                if (descs.any { descriptorAcceptsArity(methodName, it, arity, members.varargsMethodKeys) }) {
                    return@getOrPut true
                }
                members.superInternalName?.let { queue.add(it) }
                members.interfaceInternalNames.forEach { queue.add(it) }
            }
            hasUnindexedNonJdkSupertype
        }
    }

    fun isInternalSubtypeOrEqualInTarget(subInternal: String, baseInternal: String): Boolean {
        if (subInternal == baseInternal) return true
        val queue = ArrayDeque<String>()
        val visited = mutableSetOf<String>()
        queue.add(subInternal)
        while (queue.isNotEmpty() && visited.size < 64) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            if (cur == baseInternal) return true
            if (cur == "java/lang/Object") continue
            val members = declaredMembersInTarget(cur) ?: continue
            members.superInternalName?.let { queue.add(it) }
            members.interfaceInternalNames.forEach { queue.add(it) }
        }
        return false
    }

    private fun isMethodOverridableBy(ownerInternal: String, mAccess: Int, callerPackage: String): Boolean {
        if ((mAccess and 0x0008) != 0) return false // static
        if ((mAccess and 0x0002) != 0) return false // private
        if ((mAccess and 0x0010) != 0) return false // final
        if ((mAccess and 0x0001) != 0 || (mAccess and 0x0004) != 0) return true // public or protected
        val ownerPkg = ownerInternal.substringBeforeLast('/', "").replace('/', '.')
        return ownerPkg == callerPackage
    }

    private fun parseGenericMethodSigParamTokens(sig: String?): List<String>? {
        if (sig == null) return null
        val open = sig.indexOf('(')
        val close = sig.indexOf(')', open + 1)
        if (open < 0 || close < 0) return null
        val out = mutableListOf<String>()
        var i = open + 1
        while (i < close) {
            val start = i
            while (i < close && sig[i] == '[') i++
            if (i >= close) return null
            when (sig[i]) {
                'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z' -> {
                    i++
                    out.add(sig.substring(start, i))
                }
                'T' -> {
                    val semi = sig.indexOf(';', i + 1)
                    if (semi < 0 || semi > close) return null
                    i = semi + 1
                    out.add(sig.substring(start, i))
                }
                'L' -> {
                    var depth = 0
                    i++
                    while (i < close) {
                        when (sig[i]) {
                            '<' -> depth++
                            '>' -> depth--
                            ';' -> if (depth == 0) {
                                i++
                                break
                            }
                        }
                        i++
                    }
                    out.add(sig.substring(start, i))
                }
                else -> return null
            }
        }
        return out
    }

    private fun descriptorMatchesOverrideParams(
        mDesc: String,
        mSig: String?,
        expectedParamFqns: List<String?>,
    ): Boolean {
        val parsed = parseMethodDescriptor(mDesc) ?: return false
        if (parsed.paramTypes.size != expectedParamFqns.size) return false
        val sigTokens = parseGenericMethodSigParamTokens(mSig)
        for (i in expectedParamFqns.indices) {
            val act = parsed.paramTypes[i]
            val exp = expectedParamFqns[i]
            val actIsPrim = act in PRIMITIVE_TYPES
            if (exp == null) {
                if (actIsPrim) return false
                continue
            }
            val expNorm = exp.replace('$', '.')
            if (expNorm == act) continue
            val expIsPrim = expNorm in PRIMITIVE_TYPES
            if (actIsPrim || expIsPrim) return false
            val sigTok = sigTokens?.getOrNull(i)
            val isErasedTypeVar = sigTok != null && sigTok.startsWith("T") && sigTok.endsWith(";")
            if (act == "java.lang.Object" && isErasedTypeVar) continue
            return false
        }
        return true
    }

    fun jdkClassHasOverridableMethod(
        internalName: String,
        methodName: String,
        expectedParamFqns: List<String?>,
    ): Boolean {
        if (!internalName.startsWith("java/")) return false
        val cls = runCatching { Class.forName(internalName.replace('/', '.')) }.getOrNull() ?: return false
        return cls.methods.any { m ->
            if (m.name != methodName) return@any false
            val mod = m.modifiers
            if (java.lang.reflect.Modifier.isStatic(mod) ||
                java.lang.reflect.Modifier.isPrivate(mod) ||
                java.lang.reflect.Modifier.isFinal(mod)
            ) return@any false
            val params = m.parameterTypes
            if (params.size != expectedParamFqns.size) return@any false
            params.indices.all { i ->
                val exp = expectedParamFqns[i]
                val act = params[i].canonicalName?.replace('$', '.') ?: params[i].name.replace('$', '.')
                if (exp == null) !params[i].isPrimitive
                else exp.replace('$', '.') == act || (act == "java.lang.Object" && !params[i].isPrimitive)
            }
        }
    }

    fun hasOverridableMethodInSourceHierarchy(
        fqnOrInternal: String,
        methodName: String,
        expectedParamFqns: List<String?>,
        callerPackage: String,
    ): Boolean {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        val queue = ArrayDeque<String>()
        val visited = mutableSetOf<String>()
        queue.add(root)
        while (queue.isNotEmpty() && visited.size < 64) {
            val cur = queue.removeFirst()
            if (cur == "java/lang/Object" || !visited.add(cur)) continue
            val members = declaredMembersInSource(cur) ?: continue
            val descs = members.methodDescriptors[methodName].orEmpty()
            for (d in descs) {
                val key = "$methodName$d"
                val acc = members.methodAccess[key] ?: 0
                if (isMethodOverridableBy(cur, acc, callerPackage) &&
                    descriptorMatchesOverrideParams(d, members.methodSignatures[key], expectedParamFqns)
                ) {
                    return true
                }
            }
            members.superInternalName?.let { queue.add(it) }
            members.interfaceInternalNames.forEach { queue.add(it) }
        }
        return false
    }

    fun hasOverridableMethodInTargetHierarchy(
        fqnOrInternal: String,
        methodName: String,
        expectedParamFqns: List<String?>,
        callerPackage: String,
    ): Boolean {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        val queue = ArrayDeque<String>()
        val visited = mutableSetOf<String>()
        var hasUnindexedNonJdkSupertype = false
        queue.add(root)
        while (queue.isNotEmpty() && visited.size < 64) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            if (cur == "java/lang/Object") {
                if (jdkClassHasOverridableMethod(cur, methodName, expectedParamFqns)) return true
                continue
            }
            val members = declaredMembersInTarget(cur)
            if (members == null) {
                if (cur.startsWith("java/")) {
                    if (jdkClassHasOverridableMethod(cur, methodName, expectedParamFqns)) return true
                } else {
                    hasUnindexedNonJdkSupertype = true
                }
                continue
            }
            val descs = members.methodDescriptors[methodName].orEmpty()
            for (d in descs) {
                val key = "$methodName$d"
                val acc = members.methodAccess[key] ?: 0
                if (isMethodOverridableBy(cur, acc, callerPackage) &&
                    descriptorMatchesOverrideParams(d, members.methodSignatures[key], expectedParamFqns)
                ) {
                    return true
                }
            }
            members.superInternalName?.let { queue.add(it) }
            members.interfaceInternalNames.forEach { queue.add(it) }
        }
        return hasUnindexedNonJdkSupertype
    }

    fun lookupMethodReturnTypeInSource(fqnOrInternal: String, methodName: String, arity: Int): String? {
        val root = if ('/' in fqnOrInternal) fqnOrInternal else toJvmInternalName(fqnOrInternal)
        val queue = ArrayDeque<String>()
        val visited = mutableSetOf<String>()
        val returns = linkedSetOf<String>()
        queue.add(root)
        while (queue.isNotEmpty() && visited.size < 64) {
            val cur = queue.removeFirst()
            if (cur == "java/lang/Object" || !visited.add(cur)) continue
            val members = declaredMembersInSource(cur) ?: continue
            val descs = members.methodDescriptors[methodName].orEmpty()
            for (d in descs) {
                val parsed = parseMethodDescriptor(d) ?: continue
                if (parsed.paramTypes.size == arity && parsed.returnType != "void") {
                    returns.add(parsed.returnType)
                }
            }
            members.superInternalName?.let { queue.add(it) }
            members.interfaceInternalNames.forEach { queue.add(it) }
        }
        return if (returns.size == 1) returns.first() else null
    }

    private fun DataInputStream.skipExact(count: Int) {
        var rem = count
        while (rem > 0) {
            val skipped = skipBytes(rem)
            if (skipped <= 0) throw java.io.EOFException("Unexpected EOF while skipping $rem bytes")
            rem -= skipped
        }
    }

    private fun parseClassMembers(bytes: ByteArray): ClassMembers? {
        return runCatching {
            val dis = DataInputStream(ByteArrayInputStream(bytes))
            if (dis.readInt() != 0xCAFEBABE.toInt()) return null
            dis.readUnsignedShort() // minor
            dis.readUnsignedShort() // major
            val cpCount = dis.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)
            val stringLiteralIdx = IntArray(cpCount)
            val memberRefTag = IntArray(cpCount)
            val memberRefClassIdx = IntArray(cpCount)
            val memberRefNatIdx = IntArray(cpCount)
            val natNameIdx = IntArray(cpCount)
            val natDescIdx = IntArray(cpCount)
            var i = 1
            while (i < cpCount) {
                when (val tag = dis.readUnsignedByte()) {
                    1 -> utf8[i] = dis.readUTF()
                    3, 4 -> dis.skipExact(4)
                    5, 6 -> {
                        dis.skipExact(8)
                        i++
                    }
                    7 -> classNameIdx[i] = dis.readUnsignedShort()
                    8 -> stringLiteralIdx[i] = dis.readUnsignedShort()
                    16, 19, 20 -> dis.skipExact(2)
                    9, 10, 11 -> {
                        memberRefTag[i] = tag
                        memberRefClassIdx[i] = dis.readUnsignedShort()
                        memberRefNatIdx[i] = dis.readUnsignedShort()
                    }
                    12 -> {
                        natNameIdx[i] = dis.readUnsignedShort()
                        natDescIdx[i] = dis.readUnsignedShort()
                    }
                    17, 18 -> dis.skipExact(4)
                    15 -> dis.skipExact(3)
                    else -> return null
                }
                i++
            }
            val classAccess = dis.readUnsignedShort() // access
            val thisClassCpIdx = dis.readUnsignedShort() // this
            val thisInternal = if (thisClassCpIdx in 1 until cpCount) {
                utf8.getOrNull(classNameIdx[thisClassCpIdx])
            } else {
                null
            }
            val superClassCpIdx = dis.readUnsignedShort() // super
            val superInternal = if (superClassCpIdx in 1 until cpCount) {
                utf8.getOrNull(classNameIdx[superClassCpIdx])
            } else {
                null
            }
            val ifaceCount = dis.readUnsignedShort()
            val interfaceInternals = mutableListOf<String>()
            repeat(ifaceCount) {
                val ifaceCpIdx = dis.readUnsignedShort()
                if (ifaceCpIdx in 1 until cpCount) {
                    utf8.getOrNull(classNameIdx[ifaceCpIdx])?.let { interfaceInternals.add(it) }
                }
            }

            fun resolveCpMember(cpIdx: Int, expectField: Boolean): String? {
                if (cpIdx !in 1 until cpCount) return null
                val tag = memberRefTag[cpIdx]
                if (expectField && tag != 9) return null
                if (!expectField && tag != 10 && tag != 11) return null
                val cIdx = memberRefClassIdx[cpIdx]
                val nIdx = memberRefNatIdx[cpIdx]
                if (cIdx !in 1 until cpCount || nIdx !in 1 until cpCount) return null
                val owner = utf8.getOrNull(classNameIdx[cIdx]) ?: return null
                val name = utf8.getOrNull(natNameIdx[nIdx]) ?: return null
                val desc = utf8.getOrNull(natDescIdx[nIdx]) ?: return null
                return if (expectField) "L$owner;$name:$desc" else "L$owner;$name$desc"
            }

            val fields = linkedSetOf<String>()
            val fieldSignatures = linkedMapOf<String, String>()
            val fieldDescriptors = linkedMapOf<String, String>()
            val fieldAccess = linkedMapOf<String, Int>()
            val fieldCount = dis.readUnsignedShort()
            repeat(fieldCount) {
                val fAccess = dis.readUnsignedShort()
                val nameIdx = dis.readUnsignedShort()
                val descIdx = dis.readUnsignedShort()
                val fName = utf8.getOrNull(nameIdx)
                val fDesc = utf8.getOrNull(descIdx)
                val fAttrCount = dis.readUnsignedShort()
                repeat(fAttrCount) {
                    val attrNameIdx = dis.readUnsignedShort()
                    val attrLen = dis.readInt()
                    if (utf8.getOrNull(attrNameIdx) == "Signature" && attrLen == 2) {
                        val sig = utf8.getOrNull(dis.readUnsignedShort())
                        if (fName != null && sig != null) fieldSignatures[fName] = sig
                    } else {
                        dis.skipExact(attrLen)
                    }
                }
                if (fName != null) {
                    fields.add(fName)
                    fieldAccess[fName] = fAccess
                    if (fDesc != null) fieldDescriptors[fName] = fDesc
                }
            }

            val methods = linkedSetOf<String>()
            val methodDescriptors = linkedMapOf<String, MutableList<String>>()
            val varargsMethodKeys = linkedSetOf<String>()
            val methodInvokes = linkedMapOf<String, Set<String>>()
            val methodFields = linkedMapOf<String, Set<String>>()
            val methodSignatures = linkedMapOf<String, String>()
            val methodAccess = linkedMapOf<String, Int>()
            val clinitStringFields = linkedMapOf<String, String>()
            fun resolveCpString(cpIdx: Int): String? {
                if (cpIdx !in 1 until cpCount) return null
                val uIdx = stringLiteralIdx[cpIdx]
                return if (uIdx in 1 until cpCount) utf8.getOrNull(uIdx) else null
            }
            val methodCount = dis.readUnsignedShort()
            repeat(methodCount) {
                val mAccess = dis.readUnsignedShort()
                val nameIdx = dis.readUnsignedShort()
                val descIdx = dis.readUnsignedShort()
                val mName = utf8.getOrNull(nameIdx)
                val mDesc = utf8.getOrNull(descIdx)
                var decodedCode: Pair<Set<String>, Set<String>>? = null
                val attrCount = dis.readUnsignedShort()
                repeat(attrCount) {
                    val attrNameIdx = dis.readUnsignedShort()
                    val attrLen = dis.readInt()
                    if (utf8.getOrNull(attrNameIdx) == "Signature" && attrLen == 2) {
                        val signature = utf8.getOrNull(dis.readUnsignedShort()) ?: return null
                        if (mName != null && mDesc != null &&
                            methodSignatures.put(mName + mDesc, signature) != null) return null
                    } else if (utf8.getOrNull(attrNameIdx) == "Code" && attrLen >= 12) {
                        val attrBytes = ByteArray(attrLen)
                        dis.readFully(attrBytes)
                        val recordClinit = mName == "<clinit>" && mDesc == "()V" && thisInternal != null
                        decodedCode = extractCodeReferences(
                            attrBytes,
                            ::resolveCpMember,
                            if (recordClinit) ::resolveCpString else null,
                            if (recordClinit) thisInternal else null,
                            if (recordClinit) clinitStringFields else null,
                        )
                    } else {
                        dis.skipExact(attrLen)
                    }
                }
                if (mName != null) {
                    methods.add(mName)
                    if (mDesc != null) {
                        methodDescriptors.getOrPut(mName) { mutableListOf() }.add(mDesc)
                        val key = "$mName$mDesc"
                        methodAccess[key] = mAccess
                        if ((mAccess and 0x0080) != 0) {
                            varargsMethodKeys.add(key)
                        }
                        if (decodedCode != null) {
                            methodInvokes[key] = decodedCode!!.first
                            methodFields[key] = decodedCode!!.second
                        }
                    }
                }
            }
            ClassMembers(
                fields = fields,
                methods = methods,
                methodDescriptors = methodDescriptors,
                varargsMethodKeys = varargsMethodKeys,
                superInternalName = superInternal,
                interfaceInternalNames = interfaceInternals,
                methodInvokes = methodInvokes,
                methodFields = methodFields,
                methodSignatures = methodSignatures,
                methodAccess = methodAccess,
                clinitStringFields = clinitStringFields,
                fieldSignatures = fieldSignatures,
                fieldDescriptors = fieldDescriptors,
                fieldAccess = fieldAccess,
                classAccess = classAccess,
            )
        }.getOrNull()
    }

    private fun extractCodeReferences(
        attrBytes: ByteArray,
        resolveCpMember: (Int, Boolean) -> String?,
        resolveCpString: ((Int) -> String?)? = null,
        clinitOwnerInternal: String? = null,
        clinitStringFieldsOut: MutableMap<String, String>? = null,
    ): Pair<Set<String>, Set<String>>? {
        if (attrBytes.size < 8) return null
        fun b1(off: Int): Int = attrBytes[off].toInt() and 0xFF
        fun b2(off: Int): Int = (b1(off) shl 8) or b1(off + 1)
        fun b4(off: Int): Int = (b1(off) shl 24) or (b1(off + 1) shl 16) or (b1(off + 2) shl 8) or b1(off + 3)

        val codeLen = b4(4)
        val codeStart = 8
        if (codeLen < 0 || codeStart.toLong() + codeLen.toLong() > attrBytes.size.toLong()) return null

        val invokes = linkedSetOf<String>()
        val fieldRefs = linkedSetOf<String>()
        val expectedCreateInvoke = clinitOwnerInternal?.let {
            "L$it;create(Ljava/lang/String;)Lnet/minecraft/resources/ResourceKey;"
        }
        val expectedPutPrefix = clinitOwnerInternal?.let { "L$it;" }
        val expectedPutSuffix = ":Lnet/minecraft/resources/ResourceKey;"
        var pendingStr: String? = null
        var pendingCreate = false
        var pc = 0
        while (pc < codeLen) {
            val op = b1(codeStart + pc)
            when (op) {
                in 0..15, in 26..53, in 59..131, in 133..152, in 172..177, 190, 191, 194, 195 -> {
                    pendingStr = null; pendingCreate = false
                    pc += 1
                }
                18 -> {
                    if (pc + 2 > codeLen) return null
                    pendingStr = resolveCpString?.invoke(b1(codeStart + pc + 1))
                    pendingCreate = false
                    pc += 2
                }
                16, in 21..25, in 54..58, 169, 188 -> {
                    pendingStr = null; pendingCreate = false
                    pc += 2
                }
                19 -> {
                    if (pc + 3 > codeLen) return null
                    pendingStr = resolveCpString?.invoke(b2(codeStart + pc + 1))
                    pendingCreate = false
                    pc += 3
                }
                17, 20, 132, in 153..168, 187, 189, 192, 193, 198, 199 -> {
                    pendingStr = null; pendingCreate = false
                    pc += 3
                }
                in 178..181 -> {
                    if (pc + 3 > codeLen) return null
                    val fRef = resolveCpMember(b2(codeStart + pc + 1), true)
                    if (fRef != null) {
                        fieldRefs.add(fRef)
                        if (op == 179 && pendingCreate && pendingStr != null &&
                            clinitStringFieldsOut != null && expectedPutPrefix != null &&
                            fRef.startsWith(expectedPutPrefix) && fRef.endsWith(expectedPutSuffix)
                        ) {
                            val fname = fRef.substring(expectedPutPrefix.length, fRef.length - expectedPutSuffix.length)
                            if (fname.isNotEmpty()) clinitStringFieldsOut[fname] = pendingStr
                        }
                    }
                    pendingStr = null; pendingCreate = false
                    pc += 3
                }
                in 182..184 -> {
                    if (pc + 3 > codeLen) return null
                    val mRef = resolveCpMember(b2(codeStart + pc + 1), false)
                    if (mRef != null) invokes.add(mRef)
                    if (op == 184 && pendingStr != null && mRef != null && mRef == expectedCreateInvoke) {
                        pendingCreate = true
                    } else {
                        pendingStr = null; pendingCreate = false
                    }
                    pc += 3
                }
                185 -> {
                    if (pc + 5 > codeLen) return null
                    resolveCpMember(b2(codeStart + pc + 1), false)?.let { invokes.add(it) }
                    pendingStr = null; pendingCreate = false
                    pc += 5
                }
                186, 200, 201 -> {
                    pendingStr = null; pendingCreate = false
                    pc += 5
                }
                197 -> {
                    pendingStr = null; pendingCreate = false
                    pc += 4
                }
                196 -> {
                    if (pc + 2 > codeLen) return null
                    val subOp = b1(codeStart + pc + 1)
                    pendingStr = null; pendingCreate = false
                    pc += if (subOp == 132) 6 else 4
                }
                170 -> {
                    val aligned = (pc + 4) and 3.inv()
                    if (aligned + 12 > codeLen) return null
                    val low = b4(codeStart + aligned + 4)
                    val high = b4(codeStart + aligned + 8)
                    if (high < low) return null
                    val nextPc = aligned.toLong() + 12L + (high.toLong() - low.toLong() + 1L) * 4L
                    if (nextPc > codeLen.toLong()) return null
                    pendingStr = null; pendingCreate = false
                    pc = nextPc.toInt()
                }
                171 -> {
                    val aligned = (pc + 4) and 3.inv()
                    if (aligned + 8 > codeLen) return null
                    val npairs = b4(codeStart + aligned + 4)
                    if (npairs < 0) return null
                    val nextPc = aligned.toLong() + 8L + npairs.toLong() * 8L
                    if (nextPc > codeLen.toLong()) return null
                    pendingStr = null; pendingCreate = false
                    pc = nextPc.toInt()
                }
                else -> return null
            }
        }
        return invokes to fieldRefs
    }

    companion object {
        private val PRIMITIVE_TYPES = setOf("boolean", "byte", "char", "short", "int", "long", "float", "double")
        private val MC_262_VERSION_RX = Regex("""(?i)(?:\+26\.2(?:\.[0-9]+)?|(?:^|[+_-])mc26\.2(?:\.[0-9]+)?)(?:$|[+_-])""")
        private val FAPI_262_VERSION_RX = Regex("""(?i)(?:^|[+_-])(?:mc)?26\.2(?:\.[0-9]+)?(?:$|[+_-])""")

        fun is262TargetVersion(version: String): Boolean {
            val trimmed = version.trim()
            if (trimmed.isEmpty() || trimmed.contains('$')) return false
            return MC_262_VERSION_RX.containsMatchIn(trimmed)
        }

        fun isTransitive262SdkDependency(group: String, artifact: String, version: String): Boolean {
            val v = version.trim()
            if (v.isEmpty() || v.contains('$')) return false
            return when {
                group == "net.fabricmc.fabric-api" && FAPI_262_VERSION_RX.containsMatchIn(v) -> true
                group == "com.mojang" && artifact == "minecraft" && (v == "26.2" || v.startsWith("26.2.")) -> true
                group == "net.fabricmc" && artifact == "fabric-loader" && Regex("""^0\.2[0-9]\.[0-9]+""").containsMatchIn(v) -> true
                else -> false
            }
        }

        fun toJvmInternalName(fqn: String): String {
            val parts = fqn.split('.')
            val sb = StringBuilder(fqn.length)
            var inClass = false
            for (p in parts) {
                if (sb.isNotEmpty()) sb.append(if (inClass) '$' else '/')
                if (p.isNotEmpty() && p[0].isUpperCase()) inClass = true
                sb.append(p)
            }
            return sb.toString()
        }

        fun parseMethodDescriptor(desc: String): ParsedMethodDescriptor? {
            if (!desc.startsWith("(")) return null
            val close = desc.indexOf(')')
            if (close < 1) return null
            val params = mutableListOf<String>()
            val rawJvmParams = mutableListOf<String>()
            var idx = 1
            while (idx < close) {
                val parsed = readDescriptorType(desc, idx) ?: return null
                params.add(parsed.first.replace('$', '.'))
                rawJvmParams.add(parsed.first)
                idx = parsed.second
            }
            val ret = readDescriptorType(desc, close + 1) ?: return null
            return ParsedMethodDescriptor(
                raw = desc,
                paramTypes = params,
                rawParamJvmTypes = rawJvmParams,
                returnType = ret.first.replace('$', '.'),
            )
        }

        private fun readDescriptorType(desc: String, start: Int): Pair<String, Int>? {
            if (start >= desc.length) return null
            var dims = 0
            var i = start
            while (i < desc.length && desc[i] == '[') {
                dims++
                i++
            }
            if (i >= desc.length) return null
            val base: String
            val next: Int
            when (desc[i]) {
                'B' -> { base = "byte"; next = i + 1 }
                'C' -> { base = "char"; next = i + 1 }
                'D' -> { base = "double"; next = i + 1 }
                'F' -> { base = "float"; next = i + 1 }
                'I' -> { base = "int"; next = i + 1 }
                'J' -> { base = "long"; next = i + 1 }
                'S' -> { base = "short"; next = i + 1 }
                'Z' -> { base = "boolean"; next = i + 1 }
                'V' -> { base = "void"; next = i + 1 }
                'L' -> {
                    val semi = desc.indexOf(';', i + 1)
                    if (semi < 0) return null
                    base = desc.substring(i + 1, semi).replace('/', '.')
                    next = semi + 1
                }
                else -> return null
            }
            val suffix = "[]".repeat(dims)
            return (base + suffix) to next
        }
    }

    private fun buildSolver(info: Fabric262To2612ProjectLayout.ProjectInfo, jars: List<Path>): CombinedTypeSolver {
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

    private fun parseFabricModInfosFromJson(text: String, jar: Path): List<ModInfo> {
        val obj = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val version = (obj["version"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val out = mutableListOf(ModInfo(id, version, jar))
        val provides = obj["provides"] as? JsonArray
        if (provides != null) {
            for (el in provides) {
                val pId = (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                out.add(ModInfo(pId, version, jar))
            }
        }
        return out
    }

    private fun readFabricModInfos(jar: Path): List<ModInfo> {
        if (!jar.isRegularFile()) return emptyList()
        return runCatching {
            val out = mutableListOf<ModInfo>()
            JarFile(jar.toFile()).use { jf ->
                jf.getJarEntry("fabric.mod.json")?.let { entry ->
                    val text = jf.getInputStream(entry).bufferedReader(UTF_8).use { it.readText() }
                    out.addAll(parseFabricModInfosFromJson(text, jar))
                }
                val entries = jf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory && e.name.startsWith("META-INF/jars/") && e.name.endsWith(".jar")) {
                        val nestedBytes = jf.getInputStream(e).use { it.readBytes() }
                        val nestedFmj = readZipEntry(nestedBytes, "fabric.mod.json") ?: continue
                        out.addAll(parseFabricModInfosFromJson(nestedFmj.toString(UTF_8), jar))
                    }
                }
            }
            out
        }.getOrDefault(emptyList())
    }
}

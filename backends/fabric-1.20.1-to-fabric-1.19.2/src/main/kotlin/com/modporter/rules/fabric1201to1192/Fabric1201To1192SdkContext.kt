package com.modporter.rules.fabric1201to1192

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.registry.SdkPair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Both report writers print refusal locations verbatim. Keep the staging root private. */
internal fun PassResult.relativeLocations(root: Path): PassResult {
    fun relative(file: Path): Path {
        if (!file.isAbsolute) return file
        require(file.normalize().startsWith(root)) { "Report location outside the migration project" }
        return root.relativize(file.normalize()).takeIf { it.toString().isNotEmpty() } ?: Path.of(".")
    }
    return copy(
        changes = changes.map { it.copy(file = relative(it.file)) },
        refusals = refusals.map { it.copy(file = relative(it.file)) },
    )
}

/**
 * Shared paired SDK context for a Yarn Fabric 1.20.1 -> Yarn Fabric 1.19.2 backport run.
 * Loads injective `class-renames.tsv`, indexes nested Fabric API JiJ JARs (`META-INF/jars`),
 * and exposes the target Yarn 1.19.2 version + SDK-backed Yarn 1.20.1 -> Yarn 1.19.2 mapping table.
 */
internal class Fabric1201To1192SdkContext(
    val sdkPair: SdkPair? = null,
    private val targetModsOverride: Map<String, ModInfo>? = null,
    private val mappingTableOverride: Fabric1201To1192MappingTable? = null,
) {
    data class ModInfo(val id: String, val version: String, val jar: Path)

    internal val enforceSdkDependencies: Boolean
        get() = sdkPair != null || targetModsOverride != null

    internal val stagedWrites: MutableMap<Path, String> = linkedMapOf()
    internal var hasPriorRefusal: Boolean = false

    internal fun stageWrite(path: Path, content: String) {
        stagedWrites[path.toAbsolutePath().normalize()] = content
    }

    internal fun readEffectiveText(path: Path): String {
        val norm = path.toAbsolutePath().normalize()
        return stagedWrites[norm] ?: path.readText()
    }

    internal fun clearStagedWrites() {
        stagedWrites.clear()
    }

    internal fun flushStagedWritesIfClean() {
        if (hasPriorRefusal) {
            stagedWrites.clear()
            return
        }
        for ((path, content) in stagedWrites) {
            path.parent?.let { Files.createDirectories(it) }
            path.writeText(content)
        }
        stagedWrites.clear()
    }

    val classRenames: Map<String, String> by lazy { loadInjectiveClassRenames() }

    val mappingTable: Fabric1201To1192MappingTable by lazy {
        mappingTableOverride ?: Fabric1201To1192MappingTable.load(sdkPair)
    }

    val targetModsById: Map<String, ModInfo> by lazy {
        if (targetModsOverride != null) return@lazy targetModsOverride
        val pair = sdkPair ?: return@lazy emptyMap()
        val map = linkedMapOf<String, ModInfo>()
        for (jar in pair.targetClasspath) {
            val info = readFabricModInfo(jar) ?: continue
            map.putIfAbsent(info.id, info)
        }
        map
    }

    /**
     * All mod IDs provided at runtime by the target 1.19.2 SDK classpath (including `provides`
     * aliases and nested JiJ Fabric API sub-module JARs under `META-INF/jars/`).
     */
    val targetProvidedModIds: Set<String> by lazy {
        val out = linkedSetOf<String>()
        if (targetModsOverride != null) {
            out.addAll(targetModsOverride.keys)
            if ("fabric-api" in out) {
                out.add("fabric")
                out.add("fabric-api-base")
            }
            if ("cloth-config" in out) out.add("cloth-config2")
            if ("cloth-config2" in out) out.add("cloth-config")
            return@lazy out
        }
        val pair = sdkPair ?: return@lazy emptySet()
        for (jar in pair.targetClasspath) {
            collectFabricProvidedModIds(jar, out)
        }
        out
    }

    val targetYarnVersion: String? by lazy {
        val pair = sdkPair ?: return@lazy null
        val yarnJar = pair.targetClasspath.firstOrNull {
            it.fileName.toString().startsWith("yarn-1.19.2")
        } ?: return@lazy null
        val raw = yarnJar.fileName.toString()
            .removePrefix("yarn-")
            .removeSuffix(".jar")
            .removeSuffix("-v2")
        raw.takeIf { it.startsWith("1.19.2+") }
    }

    fun createSourceSolver(info: Fabric1201To1192ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric1201To1192ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(
        info: Fabric1201To1192ProjectLayout.ProjectInfo,
        jars: List<Path>,
    ): CombinedTypeSolver {
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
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

    private fun collectFabricProvidedModIds(jar: Path, out: MutableSet<String>) {
        if (!jar.isRegularFile()) return
        fun parseFmjText(text: String) {
            val obj = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { out.add(it) }
            val provides = obj["provides"] as? JsonArray
            if (provides != null) {
                for (el in provides) {
                    (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { out.add(it) }
                }
            }
        }
        runCatching {
            JarFile(jar.toFile()).use { jf ->
                jf.getJarEntry("fabric.mod.json")?.let { e ->
                    parseFmjText(jf.getInputStream(e).bufferedReader(UTF_8).use { it.readText() })
                }
                val entries = jf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name.startsWith("META-INF/jars/") && entry.name.endsWith(".jar")) {
                        val bytes = jf.getInputStream(entry).use { it.readBytes() }
                        runCatching {
                            java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                                var ze = zis.nextEntry
                                while (ze != null) {
                                    if (ze.name == "fabric.mod.json") {
                                        parseFmjText(zis.bufferedReader(UTF_8).readText())
                                        break
                                    }
                                    ze = zis.nextEntry
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun loadInjectiveClassRenames(): Map<String, String> {
        val stream = Fabric1201To1192SdkContext::class.java.classLoader
            .getResourceAsStream("routes/fabric1201to1192/class-renames.tsv")
            ?: error("Missing routes/fabric1201to1192/class-renames.tsv on classpath")
        val forward = linkedMapOf<String, String>()
        val reverseSeen = mutableSetOf<String>()
        stream.bufferedReader(UTF_8).useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split('\t')
                require(parts.size == 2) { "Malformed class-renames.tsv entry: $line" }
                val src = parts[0].trim()
                val dst = parts[1].trim()
                require(src !in forward) { "Duplicate source key in class-renames.tsv: $src" }
                require(reverseSeen.add(dst)) { "Non-injective target value in class-renames.tsv: $dst" }
                forward[src] = dst
            }
        }
        return forward
    }
}

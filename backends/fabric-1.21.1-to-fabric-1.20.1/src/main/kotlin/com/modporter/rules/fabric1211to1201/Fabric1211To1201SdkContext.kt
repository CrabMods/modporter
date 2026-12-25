package com.modporter.rules.fabric1211to1201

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
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Shared paired SDK context for a Yarn Fabric 1.21.1 -> Yarn Fabric 1.20.1 backport run.
 * Indexes nested Fabric API JiJ JARs (`META-INF/jars`) in memory and exposes the target Yarn 1.20.1
 * version + SDK-backed Yarn 1.21.1 -> Yarn 1.20.1 mapping table.
 */
internal class Fabric1211To1201SdkContext(
    val sdkPair: SdkPair? = null,
    private val targetModsOverride: Map<String, ModInfo>? = null,
) {
    data class ModInfo(val id: String, val version: String, val jar: Path)

    internal val enforceSdkDependencies: Boolean
        get() = sdkPair != null || targetModsOverride != null

    val mappingTable: Fabric1211To1201MappingTable by lazy {
        Fabric1211To1201MappingTable.load(sdkPair)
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

    val targetYarnVersion: String? by lazy {
        val pair = sdkPair ?: return@lazy null
        val yarnJar = pair.targetClasspath.firstOrNull {
            it.fileName.toString().startsWith("yarn-1.20.1")
        } ?: return@lazy null
        val raw = yarnJar.fileName.toString()
            .removePrefix("yarn-")
            .removeSuffix(".jar")
            .removeSuffix("-v2")
        raw.takeIf { it.startsWith("1.20.1+") }
    }

    fun createSourceSolver(info: Fabric1211To1201ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric1211To1201ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(
        info: Fabric1211To1201ProjectLayout.ProjectInfo,
        jars: List<Path>,
    ): CombinedTypeSolver {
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
}

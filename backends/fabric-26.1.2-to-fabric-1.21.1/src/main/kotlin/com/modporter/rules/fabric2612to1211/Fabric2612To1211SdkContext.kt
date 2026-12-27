package com.modporter.rules.fabric2612to1211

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
 * Shared paired SDK context for an unobfuscated Fabric 26.1.2 -> Yarn Fabric 1.21.1 backport run.
 * Indexes nested Fabric API JiJ JARs (`META-INF/jars`) in memory and exposes the target Yarn
 * version derived strictly from `targetClasspath`.
 */
internal class Fabric2612To1211SdkContext(
    val sdkPair: SdkPair? = null,
    private val mappingTableOverride: Fabric2612To1211MappingTable? = null,
    private val targetModsOverride: Map<String, ModInfo>? = null,
    private val yarnFixture: String? = null,
    private val artifactPins: Map<String, String> = approvedPins,
) {
    private companion object {
        // Same artifact identities as validation/prepare_sdk.py. A renamed JAR cannot select a version.
        val approvedPins = mapOf(
            "fabric-loader-0.19.5.jar" to "93044e4dd46de5d8136701292f05e868da096d2c9fddb4793e4fdbcc63efc695",
            "fabric-loader-0.18.4.jar" to "ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a",
            "yarn-1.21.1+build.3-v2.jar" to "4ec570889585cb958b7d3c9dd94ce4064b16ab797dffec152bc8486c59a4010b",
            "intermediary-1.21.1-v2.jar" to "e8bd6a4c39e235ee2dc73063558610775c72a2572fa0c6b32915b149074012a6",
        )
    }

    data class ModInfo(val id: String, val version: String, val jar: Path)

    val mappingTable: Fabric2612To1211MappingTable by lazy {
        mappingTableOverride ?: Fabric2612To1211MappingTable.load(sdkPair)
    }

    private fun verifiedArtifact(paths: List<Path>, prefix: String, version: String): Path? {
        val candidate = paths.singleOrNull { it.fileName.toString().startsWith(prefix) } ?: return null
        val name = candidate.fileName.toString()
        if (!name.startsWith(prefix + version) || name !in artifactPins) return null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        java.security.DigestInputStream(Files.newInputStream(candidate), digest).use {
            it.transferTo(java.io.OutputStream.nullOutputStream())
        }
        return candidate.takeIf { java.util.HexFormat.of().formatHex(digest.digest()) == artifactPins[name] }
    }

    private fun yarn(paths: List<Path>, version: String): String? =
        verifiedArtifact(paths, "yarn-", "$version+build.")?.fileName?.toString()
            ?.removePrefix("yarn-")?.removeSuffix("-v2.jar")

    val targetYarnVersion: String? by lazy {
        if (sdkPair == null) yarnFixture else yarn(sdkPair.targetClasspath, "1.21.1")
    }

    private fun providers(paths: List<Path>): Map<String, ModInfo> {
        val providers = paths.mapNotNull(::readFabricModInfo)
        require(providers.distinctBy { it.id }.size == providers.size) { "Duplicate Fabric SDK mod provider" }
        return providers.associateBy { it.id }
    }

    val targetModsById: Map<String, ModInfo> by lazy {
        targetModsOverride ?: sdkPair?.let { providers(it.targetClasspath) }.orEmpty()
    }

    fun validateSdk() {
        val pair = sdkPair
        if (pair != null && targetModsOverride == null) {
            val source = providers(pair.sourceClasspath)
            require(source["fabricloader"]?.version == "0.19.5" &&
                targetModsById["fabricloader"]?.version == "0.18.4") { "Loader pair disagrees with route" }
            for ((mods, paths) in listOf(source to pair.sourceClasspath, targetModsById to pair.targetClasspath)) {
                val loader = requireNotNull(mods["fabricloader"]) { "Missing Fabric Loader provider" }
                require(verifiedArtifact(paths, "fabric-loader-", loader.version + ".jar") == loader.jar) {
                    "Unverified Fabric Loader identity"
                }
            }
            require(verifiedArtifact(pair.targetClasspath, "intermediary-", "1.21.1-v2.jar") != null) {
                "Missing or ambiguous target intermediary mappings"
            }
            require(pair.sourceClasspath.none { it.fileName.toString().startsWith("yarn-") }) {
                "Unobfuscated source SDK contains custom mappings"
            }
            val mappings = pair.targetClasspath.map { it.parent }.distinct()
                .map { it.resolve("mojang-client-mappings-1.21.1.txt") }.singleOrNull { it.isRegularFile() }
            require(mappings != null && !Files.isSymbolicLink(mappings) && java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(mappings))
            ) == "140c47931cccc8fc9e4c22d7603e2d714d1a953a146f51ea7397d95c955536ec") {
                "Missing or unverified official mappings"
            }
        }
        require(targetModsById["fabricloader"] != null) { "Missing Fabric Loader provider" }
    }

    fun createSourceSolver(info: Fabric2612To1211ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.source) + pair.sourceClasspath)
    }

    fun createTargetSolver(info: Fabric2612To1211ProjectLayout.ProjectInfo): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        return buildSolver(info, listOf(pair.target) + pair.targetClasspath)
    }

    private fun buildSolver(
        info: Fabric2612To1211ProjectLayout.ProjectInfo,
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
        return JarFile(jar.toFile()).use { jf ->
            val entry = jf.getJarEntry("fabric.mod.json") ?: return null
            val text = jf.getInputStream(entry).bufferedReader(UTF_8).use { it.readText() }
            val obj = Json.parseToJsonElement(text).jsonObject
            val id = requireNotNull(obj["id"]?.jsonPrimitive?.content) { "Missing Fabric SDK mod ID" }
            val version = requireNotNull(obj["version"]?.jsonPrimitive?.content) { "Missing Fabric SDK mod version" }
            require(id.isNotBlank() && version.isNotBlank()) { "Invalid SDK mod identity" }
            ModInfo(id, version, jar)
        }
    }
}

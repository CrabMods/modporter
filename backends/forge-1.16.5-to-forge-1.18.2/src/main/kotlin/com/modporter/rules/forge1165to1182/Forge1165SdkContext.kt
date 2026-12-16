package com.modporter.rules.forge1165to1182

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared paired SDK context for one Forge 1.16.5 -> Forge 1.18.2 `--sdk-lock` run.
 * Uses Javassist bytecode indices and JavaParser type solvers (zero reflection).
 */
internal class Forge1165SdkContext(
    val sdkPair: SdkPair? = null,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
) {
    data class HarvestIntent(
        val modId: String,
        val registryPath: String,
        val tool: String,
        val level: Int,
    )

    val verifiedCandidates: List<PinnedPortCandidate> =
        portCandidates.verifyFor(PlatformCoordinate("forge", "1.18.2"))

    val catalogPackagePrefixes: Set<String> =
        verifiedCandidates.flatMap { it.entry.packagePrefixes }
            .map { it.trimEnd('.') }
            .filter { it.isNotEmpty() }
            .toSet()

    fun isCatalogPackage(fqn: String): Boolean =
        mappings.isCatalogPackage(fqn, catalogPackagePrefixes)

    val mappings: Forge1165To1182Mappings get() = Forge1165To1182Mappings.INSTANCE

    val sourceIndex: Forge1165SdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1165SdkIndex.combined(listOf(pair.source) + pair.sourceClasspath)
    }

    val targetIndex: Forge1165SdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1165SdkIndex.combined(
            listOf(pair.target) + pair.targetClasspath + verifiedCandidates.map { it.artifact },
            catalogPrefixes = catalogPackagePrefixes,
        )
    }

    private val harvestIntentsByProject = ConcurrentHashMap<Path, MutableList<HarvestIntent>>()
    private val emittedAtByProject = ConcurrentHashMap<Path, MutableSet<String>>()
    private val mappingModeByProject = ConcurrentHashMap<Path, MappingMode>()

    fun recordSourceMappingMode(project: Path, mode: MappingMode) {
        mappingModeByProject[project.toAbsolutePath().normalize()] = mode
    }

    fun sourceMappingMode(project: Path): MappingMode =
        mappingModeByProject[project.toAbsolutePath().normalize()] ?: detectSourceMappingMode(project)

    fun recordHarvestIntent(project: Path, intent: HarvestIntent) {
        harvestIntentsByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { mutableListOf() }
            .add(intent)
    }

    fun harvestIntents(project: Path): List<HarvestIntent> =
        harvestIntentsByProject[project.toAbsolutePath().normalize()].orEmpty()

    fun recordAtEntry(project: Path, entry: String) {
        emittedAtByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }
            .add(entry)
    }

    fun atEntries(project: Path): Set<String> =
        emittedAtByProject[project.toAbsolutePath().normalize()].orEmpty()

    fun createSourceSolver(project: Path, extraJars: List<Path> = emptyList()): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration().setCharacterEncoding(UTF_8).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        for (rel in Forge1165JavaLayout.sourceRoots(project, includeTests = false, resources = false)) {
            val dir = project.resolve(rel)
            if (Files.isDirectory(dir)) {
                solver.add(JavaParserTypeSolver(dir, cfg))
            }
        }
        for (dir in Forge1165JavaLayout.sharedJavaRoots(project)) {
            solver.add(JavaParserTypeSolver(dir, cfg))
        }
        solver.add(JarTypeSolver(pair.source))
        for (lib in pair.sourceClasspath) {
            if (Files.isRegularFile(lib)) runCatching { solver.add(JarTypeSolver(lib)) }
        }
        for (candidate in verifiedCandidates) {
            if (Files.isRegularFile(candidate.artifact)) runCatching { solver.add(JarTypeSolver(candidate.artifact)) }
        }
        for (jar in extraJars) {
            if (Files.isRegularFile(jar)) runCatching { solver.add(JarTypeSolver(jar)) }
        }
        return solver
    }

    fun detectSourceMappingMode(project: Path): MappingMode {
        val forgeRoot = Forge1165JavaLayout.forgeModuleRoot(project)
        val build = forgeRoot.resolve("build.gradle")
        val props = forgeRoot.resolve("gradle.properties")
        val rootBuild = project.resolve("build.gradle")
        val rootProps = project.resolve("gradle.properties")
        val text = buildString {
            for (f in listOf(build, props, rootBuild, rootProps).distinct()) {
                if (Files.isRegularFile(f)) append(Files.readString(f)).append('\n')
            }
        }
        if (Regex("""channel\s*[:=]\s*['"]official['"]|mapping_channel\s*=\s*official""").containsMatchIn(text)) {
            return MappingMode.MOJANG_OFFICIAL
        }
        return MappingMode.MCP_SNAPSHOT
    }

    fun detectModId(project: Path): String? {
        for (root in Forge1165JavaLayout.resourceRoots(project)) {
            val modsToml = root.resolve("META-INF/mods.toml")
            if (Files.isRegularFile(modsToml)) {
                val text = Files.readString(modsToml)
                val m = Regex("""(?m)^\s*modId\s*=\s*["']([a-z0-9_.-]+)["']""").find(text)
                if (m != null) return m.groupValues[1]
            }
        }
        val props = project.resolve("gradle.properties")
        if (Files.isRegularFile(props)) {
            val text = Files.readString(props)
            val m = Regex("""(?m)^\s*mod_?[iI]d\s*=\s*([a-z0-9_.-]+)""").find(text)
            if (m != null) return m.groupValues[1]
        }
        return null
    }

    enum class MappingMode { MCP_SNAPSHOT, MOJANG_OFFICIAL }
}

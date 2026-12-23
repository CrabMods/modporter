package com.modporter.rules.forge1182to1192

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
 * Shared paired SDK context for one Forge 1.18.2 -> Forge 1.19.2 `--sdk-lock` run.
 * Uses Javassist bytecode indices and JavaParser type solvers (zero reflection).
 */
internal class Forge1182SdkContext(
    val sdkPair: SdkPair? = null,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
) {
    data class JsonEmission(
        val relPath: String,
        val jsonBody: String,
        val description: String,
    )

    val verifiedCandidates: List<PinnedPortCandidate> =
        portCandidates.verifyFor(PlatformCoordinate("forge", "1.19.2"))

    val catalogPackagePrefixes: Set<String> =
        verifiedCandidates.flatMap { it.entry.packagePrefixes }
            .map { it.trimEnd('.') }
            .filter { it.isNotEmpty() }
            .toSet()

    fun isCatalogPackage(fqn: String): Boolean =
        mappings.isCatalogPackage(fqn, catalogPackagePrefixes)

    val mappings: Forge1182ToForge1192Mappings get() = Forge1182ToForge1192Mappings.INSTANCE

    val sourceIndex: Forge1182SdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1182SdkIndex.combined(listOf(pair.source) + pair.sourceClasspath)
    }

    val targetIndex: Forge1182SdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1182SdkIndex.combined(
            listOf(pair.target) + pair.targetClasspath + verifiedCandidates.map { it.artifact },
            catalogPrefixes = catalogPackagePrefixes,
        )
    }

    private val emittedAtByProject = ConcurrentHashMap<Path, MutableSet<String>>()
    private val generatedJsonByProject = ConcurrentHashMap<Path, MutableList<JsonEmission>>()

    fun recordAtEntry(project: Path, entry: String) {
        emittedAtByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }
            .add(entry)
    }

    fun atEntries(project: Path): Set<String> =
        emittedAtByProject[project.toAbsolutePath().normalize()].orEmpty()

    fun recordGeneratedJson(project: Path, emission: JsonEmission) {
        generatedJsonByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { mutableListOf() }
            .add(emission)
    }

    fun generatedJson(project: Path): List<JsonEmission> =
        generatedJsonByProject[project.toAbsolutePath().normalize()].orEmpty()

    class SolverSession(
        val solver: CombinedTypeSolver,
        private val closeables: List<AutoCloseable>,
    ) : AutoCloseable {
        override fun close() {
            for (c in closeables) {
                runCatching { c.close() }
            }
        }
    }

    fun createSourceSolver(project: Path, extraJars: List<Path> = emptyList()): CombinedTypeSolver? =
        createSourceSolverSession(project, extraJars)?.solver

    fun createSourceSolverSession(project: Path, extraJars: List<Path> = emptyList()): SolverSession? {
        val pair = sdkPair ?: return null
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val closeables = mutableListOf<AutoCloseable>()
        val cfg = ParserConfiguration().setCharacterEncoding(UTF_8).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        for (rel in Forge1182JavaLayout.sourceRoots(project, includeTests = false, resources = false)) {
            val dir = project.resolve(rel)
            if (Files.isDirectory(dir)) {
                solver.add(JavaParserTypeSolver(dir, cfg))
            }
        }
        for (dir in Forge1182JavaLayout.sharedJavaRoots(project)) {
            solver.add(JavaParserTypeSolver(dir, cfg))
        }
        fun addJar(jar: Path) {
            if (!Files.isRegularFile(jar)) return
            runCatching {
                val jts = Files.newInputStream(jar).use { JarTypeSolver(it) }
                solver.add(jts)
            }
        }
        addJar(pair.source)
        for (lib in pair.sourceClasspath) addJar(lib)
        for (candidate in verifiedCandidates) addJar(candidate.artifact)
        for (jar in extraJars) addJar(jar)
        return SolverSession(solver, closeables)
    }

    fun detectModId(project: Path): String? {
        for (root in Forge1182JavaLayout.resourceRoots(project)) {
            val modsToml = root.resolve("META-INF/mods.toml")
            if (Files.isRegularFile(modsToml)) {
                val text = Forge1182JavaLayout.readUtf8(modsToml)
                val modsSection = Regex("""(?ms)^\s*\[\[mods\]\][^\r\n]*\r?\n(.*?)(?=^\s*\[\[|\z)""").find(text)?.groupValues?.get(1)
                if (modsSection != null) {
                    val m = Regex("""(?m)^\s*modId\s*=\s*["']([a-z0-9_.-]+)["']""").find(modsSection)
                    val id = m?.groupValues?.get(1)
                    if (id != null && id != "forge" && id != "minecraft") return id
                }
            }
        }
        val props = project.resolve("gradle.properties")
        if (Files.isRegularFile(props)) {
            val text = Forge1182JavaLayout.readUtf8(props)
            val m = Regex("""(?m)^\s*mod_?[iI]d\s*=\s*([a-z0-9_.-]+)""").find(text)
            if (m != null) return m.groupValues[1]
        }
        return null
    }
}

package com.modporter.rules.forge1192to1182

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
 * Shared paired SDK context for one Forge 1.19.2 -> Forge 1.18.2 `--sdk-lock` run.
 * Uses Javassist bytecode indices and JavaParser type solvers (zero reflection).
 */
internal class Forge1192BackportSdkContext(
    val sdkPair: SdkPair? = null,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
    val sourceForge: String = "43.5.0",
    val targetForge: String = Forge1192ToForge1182GradleBuildPass.TARGET_FORGE_VERSION,
) {
    val verifiedCandidates: List<PinnedPortCandidate> =
        portCandidates.verifyFor(PlatformCoordinate("forge", "1.18.2"))

    val mappings: Forge1192BackportMappings get() = Forge1192BackportMappings.INSTANCE

    val sourceIndex: Forge1192BackportSdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1192BackportSdkIndex.combined(listOf(pair.source) + pair.sourceClasspath)
    }

    val targetIndex: Forge1192BackportSdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        val jars = listOf(pair.target) + pair.targetClasspath + verifiedCandidates.map { it.artifact }
        Forge1192BackportSdkIndex.combined(jars)
    }

    private val emittedAtByProject = ConcurrentHashMap<Path, MutableSet<String>>()

    fun recordAtEntry(project: Path, entry: String) {
        emittedAtByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }
            .add(entry)
    }

    fun atEntries(project: Path): Set<String> =
        emittedAtByProject[project.toAbsolutePath().normalize()].orEmpty()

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

    fun createSourceSolverSession(project: Path, extraJars: List<Path> = emptyList()): SolverSession? {
        val pair = sdkPair ?: return null
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val closeables = mutableListOf<AutoCloseable>()
        val cfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        for (rel in Forge1192BackportJavaLayout.sourceRoots(project, includeTests = false, resources = false)) {
            val dir = com.modporter.core.pipeline.OwnedPaths.resolve(project, rel)
            if (Files.isDirectory(dir)) {
                solver.add(JavaParserTypeSolver(dir, cfg))
            }
        }
        for (dir in Forge1192BackportJavaLayout.sharedJavaRoots(project)) {
            solver.add(JavaParserTypeSolver(dir, cfg))
        }
        fun addJar(jar: Path) {
            require(Files.isRegularFile(jar)) { "Missing verified source solver input" }
            solver.add(JarTypeSolver(jar))
        }
        addJar(pair.source)
        for (lib in pair.sourceClasspath) addJar(lib)
        for (candidate in verifiedCandidates) addJar(candidate.artifact)
        for (jar in extraJars) addJar(jar)
        return SolverSession(solver, closeables)
    }
}

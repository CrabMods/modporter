package com.modporter.rules.forge1122to189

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

/**
 * Shared paired SDK context for one Forge 1.12.2 -> Forge 1.8.9 `--sdk-lock` run.
 * Uses Javassist bytecode indices and JavaParser Java 8 type solvers (zero reflection).
 */
internal class Forge1122BackportSdkContext(
    val sdkPair: SdkPair? = null,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
) {
    val verifiedCandidates: List<PinnedPortCandidate> =
        portCandidates.verifyFor(PlatformCoordinate("forge", "1.8.9"))

    val mappings: Forge1122BackportMappings get() = Forge1122BackportMappings.INSTANCE

    val sourceIndex: Forge1122BackportSdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1122BackportSdkIndex.combined(listOf(pair.source) + pair.sourceClasspath)
    }

    val targetIndex: Forge1122BackportSdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        val jars = listOf(pair.target) + pair.targetClasspath + verifiedCandidates.map { it.artifact }
        Forge1122BackportSdkIndex.combined(jars)
    }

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
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        for (rel in Forge1122BackportJavaLayout.sourceRoots(project, includeTests = false, resources = false)) {
            val dir = project.resolve(rel)
            if (Files.isDirectory(dir)) {
                solver.add(JavaParserTypeSolver(dir, cfg))
            }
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
}

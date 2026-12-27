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
import java.nio.file.StandardCopyOption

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

    /**
     * Cross-pass atomic staging buffer shared across GradleBuildPass -> ResourcePass ->
     * TypedApiPass -> ValidationPass. Passes 1-3 write and move files ONLY in memory;
     * ValidationPass.apply() flushes to disk once strictly when zero refusals/errors exist.
     */
    class CrossPassStaging {
        val writes: LinkedHashMap<Path, String> = linkedMapOf()
        val moves: LinkedHashMap<Path, Path> = linkedMapOf()
        var blocked: Boolean = false
            private set

        private fun norm(path: Path): Path = path.toAbsolutePath().normalize()

        fun stageWrite(path: Path, content: String) {
            writes[norm(path)] = content
        }

        fun stageMove(src: Path, dst: Path) {
            moves[norm(src)] = norm(dst)
        }

        fun markBlocked() {
            blocked = true
        }

        fun readUtf8(path: Path): String {
            val n = norm(path)
            writes[n]?.let { return it }
            return Forge1122BackportJavaLayout.readUtf8(path)
        }

        fun exists(path: Path): Boolean {
            val n = norm(path)
            if (n in writes) return true
            if (n in moves.values) return true
            if (n in moves.keys) return false
            return Files.isRegularFile(path)
        }

        fun flushToDisk() {
            check(!blocked) { "Refusing to flush blocked Forge 1.12.2 -> 1.8.9 staging transaction" }
            for ((path, content) in writes) {
                Files.createDirectories(path.parent)
                Files.writeString(path, content, UTF_8)
            }
            for ((src, dst) in moves) {
                if (Files.isRegularFile(src)) {
                    val tmp = Files.createTempFile(src.parent, "modporter-lang-", ".tmp")
                    Files.move(src, tmp, StandardCopyOption.REPLACE_EXISTING)
                    Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING)
                }
            }
            clear()
        }

        fun clear() {
            writes.clear()
            moves.clear()
            blocked = false
        }
    }

    private val stagingByProject = linkedMapOf<Path, CrossPassStaging>()

    fun stagingFor(project: Path): CrossPassStaging =
        stagingByProject.getOrPut(project.toAbsolutePath().normalize()) { CrossPassStaging() }

    fun resetStagingFor(project: Path): CrossPassStaging =
        CrossPassStaging().also { stagingByProject[project.toAbsolutePath().normalize()] = it }

    fun clearStagingFor(project: Path) {
        stagingByProject.remove(project.toAbsolutePath().normalize())?.clear()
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

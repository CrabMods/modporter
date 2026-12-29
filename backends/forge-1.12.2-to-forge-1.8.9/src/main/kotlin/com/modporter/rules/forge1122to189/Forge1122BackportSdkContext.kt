package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.ProjectFileJournal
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

    /**
     * Cross-pass atomic staging buffer shared across GradleBuildPass -> ResourcePass ->
     * TypedApiPass -> ValidationPass. Passes 1-3 write and move files ONLY in memory;
     * ValidationPass.apply() flushes to disk once strictly when zero refusals/errors exist.
     */
    class CrossPassStaging(project: Path) {
        private val inputs = ProjectFileJournal(project)
        private val utf8Bom = mutableMapOf<Path, Boolean>()
        private val writes: LinkedHashMap<Path, String> = linkedMapOf()
        private val moves: LinkedHashMap<Path, Path> = linkedMapOf()
        var blocked: Boolean = false
            private set

        private fun norm(path: Path): Path {
            val full = path.toAbsolutePath()
            require(full.startsWith(inputs.root) && full != inputs.root) { "Path outside project" }
            return ProjectFileJournal.checked(full)
        }

        fun stageWrite(path: Path, content: String) {
            val file = norm(path)
            require(file in utf8Bom && file !in moves && file !in moves.values) { "Unanalysed or moved write destination" }
            writes[file] = content
        }

        fun stageMove(src: Path, dst: Path) {
            val source = norm(src)
            val destination = norm(dst)
            require(source !in writes && destination !in writes && source !in moves && destination !in moves &&
                source !in moves.values && destination !in moves.values) { "Conflicting resource move" }
            inputs.readBytes(source)
            require(Forge1122LanguageFile.available(source, destination)) { "Unverified or occupied resource destination" }
            if (source != destination) inputs.expectAbsent(destination)
            moves[source] = destination
        }

        fun markBlocked() {
            blocked = true
        }

        fun readUtf8(path: Path): String {
            val n = norm(path)
            writes[n]?.let { return it }
            val bytes = inputs.readBytes(n)
            val decoded = Forge1122BackportJavaLayout.decodeUtf8(bytes)
            utf8Bom[n] = bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() &&
                bytes[2] == 0xbf.toByte()
            return decoded
        }

        fun exists(path: Path): Boolean {
            val n = norm(path)
            if (n in writes) return true
            if (n in moves.values) return moves.values.any { it.toString() == n.toString() }
            if (n in moves.keys) return false
            return Files.isRegularFile(path)
        }

        fun flushToDisk(before: (ProjectFileJournal.Step, Path) -> Unit = { _, _ -> }): Int {
            check(!blocked) { "Refusing to flush blocked Forge 1.12.2 -> 1.8.9 staging transaction" }
            val encoded = writes.mapValuesTo(linkedMapOf<Path, ByteArray>()) { (path, content) ->
                val output = if (utf8Bom.getValue(path)) "\uFEFF$content" else content
                output.encodeToByteArray(throwOnInvalidSequence = true)
            }
            val aliases = moves.filter { (source, target) -> source == target }
            if (aliases.isEmpty()) return inputs.commit(encoded, moves, before)

            // One physical slot needs one journal edit. Keep the original spelling as
            // the recovery path, including when a later language install fails.
            for (source in aliases.keys) encoded[source] = inputs.readBytes(source)
            var installing: Path? = null
            return inputs.commit(encoded, moves - aliases.keys, before = { step, path ->
                before(step, path)
                if (step == ProjectFileJournal.Step.INSTALL) {
                    installing = path.takeIf { it in aliases }
                    installing?.let {
                        require(Forge1122LanguageFile.available(it, aliases.getValue(it))) { "Language alias changed" }
                    }
                }
            }, afterInstall = {
                installing?.let { Forge1122LanguageFile.recase(it, aliases.getValue(it)) }
                installing = null
            })
        }

        fun clear() {
            utf8Bom.clear()
            writes.clear()
            moves.clear()
            blocked = false
        }
    }

    private val stagingByProject = linkedMapOf<Path, CrossPassStaging>()

    fun stagingFor(project: Path): CrossPassStaging =
        stagingByProject.getOrPut(project.toAbsolutePath().normalize()) { CrossPassStaging(project) }

    fun resetStagingFor(project: Path): CrossPassStaging =
        CrossPassStaging(project).also { stagingByProject[project.toAbsolutePath().normalize()] = it }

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
            val dir = ProjectFileJournal.child(project, rel)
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

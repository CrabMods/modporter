package com.modporter.rules.forge1201to1192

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
 * Shared paired SDK context for one Forge 1.20.1 -> Forge 1.19.2 `--sdk-lock` run.
 * Uses Javassist bytecode indices and JavaParser type solvers (zero reflection).
 */
internal class Forge1201BackportSdkContext(
    val sdkPair: SdkPair? = null,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
) {
    data class JsonEmission(
        val relPath: String,
        val jsonBody: String,
        val description: String,
    )

    data class JavaEmission(
        val relPath: String,
        val javaSource: String,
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

    val mappings: Forge1201BackportMappings get() = Forge1201BackportMappings.INSTANCE

    val sourceIndex: Forge1201BackportSdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1201BackportSdkIndex.combined(listOf(pair.source) + pair.sourceClasspath)
    }

    fun targetJars(): List<Path> {
        val pair = sdkPair ?: return emptyList()
        return listOf(pair.target) + pair.targetClasspath + verifiedCandidates.map { it.artifact }
    }

    val targetIndex: Forge1201BackportSdkIndex? by lazy {
        val jars = targetJars()
        if (jars.isEmpty()) return@lazy null
        Forge1201BackportSdkIndex.combined(jars, catalogPrefixes = catalogPackagePrefixes)
    }

    private val emittedAtByProject = ConcurrentHashMap<Path, MutableSet<String>>()
    private val generatedJsonByProject = ConcurrentHashMap<Path, MutableList<JsonEmission>>()
    private val generatedJavaByProject = ConcurrentHashMap<Path, MutableMap<String, JavaEmission>>()
    private val prunedMixinsByProject = ConcurrentHashMap<Path, MutableSet<String>>()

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

    fun recordGeneratedJava(project: Path, emission: JavaEmission) {
        generatedJavaByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { linkedMapOf() }[emission.relPath] = emission
    }

    fun generatedJava(project: Path): List<JavaEmission> =
        generatedJavaByProject[project.toAbsolutePath().normalize()]?.values?.toList().orEmpty()

    fun recordPrunedMixin(project: Path, fqn: String) {
        prunedMixinsByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }
            .add(fqn)
    }

    fun prunedMixins(project: Path): Set<String> =
        prunedMixinsByProject[project.toAbsolutePath().normalize()].orEmpty()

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
        val cfg = ParserConfiguration().setCharacterEncoding(UTF_8).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        for (rel in Forge1201BackportJavaLayout.sourceRoots(project, includeTests = false, resources = false)) {
            val dir = project.resolve(rel)
            if (Files.isDirectory(dir)) {
                solver.add(JavaParserTypeSolver(dir, cfg))
            }
        }
        for (dir in Forge1201BackportJavaLayout.sharedJavaRoots(project)) {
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
        for (root in Forge1201BackportJavaLayout.resourceRoots(project)) {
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
}

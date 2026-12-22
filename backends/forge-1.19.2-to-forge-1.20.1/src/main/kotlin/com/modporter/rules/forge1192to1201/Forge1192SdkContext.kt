package com.modporter.rules.forge1192to1201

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
 * Shared paired SDK context for one Forge 1.19.2 -> Forge 1.20.1 `--sdk-lock` run.
 * Uses Javassist bytecode indices and JavaParser type solvers (zero reflection).
 */
internal class Forge1192SdkContext(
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
        portCandidates.verifyFor(PlatformCoordinate("forge", "1.20.1"))

    val catalogPackagePrefixes: Set<String> =
        verifiedCandidates.flatMap { it.entry.packagePrefixes }
            .map { it.trimEnd('.') }
            .filter { it.isNotEmpty() }
            .toSet()

    fun isCatalogPackage(fqn: String): Boolean =
        mappings.isCatalogPackage(fqn, catalogPackagePrefixes)

    val mappings: Forge1192ToForge1201Mappings get() = Forge1192ToForge1201Mappings.INSTANCE

    val sourceIndex: Forge1192SdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1192SdkIndex.combined(listOf(pair.source) + pair.sourceClasspath)
    }

    fun targetJars(): List<Path> {
        val pair = sdkPair ?: return emptyList()
        return listOf(pair.target) + pair.targetClasspath + verifiedCandidates.map { it.artifact }
    }

    val targetIndex: Forge1192SdkIndex? by lazy {
        val jars = targetJars()
        if (jars.isEmpty()) return@lazy null
        Forge1192SdkIndex.combined(jars, catalogPrefixes = catalogPackagePrefixes)
    }

    private val emittedAtByProject = ConcurrentHashMap<Path, MutableSet<String>>()
    private val generatedJsonByProject = ConcurrentHashMap<Path, MutableList<JsonEmission>>()
    private val generatedJavaByProject = ConcurrentHashMap<Path, MutableMap<String, JavaEmission>>()
    private val prunedMixinsByProject = ConcurrentHashMap<Path, MutableSet<String>>()
    private val compatPackageByProject = ConcurrentHashMap<Path, String>()
    data class GeoArmorRendererReg(
        val armorClassFqn: String,
        val supplierExpr: String,
        val imports: Set<String> = emptySet(),
    )

    private val lookupProviderTagGensByProject = ConcurrentHashMap<Path, MutableMap<String, Int>>()
    private val removedStitchListenersByProject = ConcurrentHashMap<Path, MutableSet<Pair<String, String>>>()
    private val geoArmorRenderersByProject = ConcurrentHashMap<Path, MutableMap<String, GeoArmorRendererReg>>()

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

    fun setCompatPackage(project: Path, pkg: String) {
        compatPackageByProject[project.toAbsolutePath().normalize()] = pkg
    }

    fun compatPackage(project: Path): String =
        compatPackageByProject[project.toAbsolutePath().normalize()] ?: "modporter_compat"

    fun recordLookupProviderTagGen(project: Path, fqn: String, insertIndex: Int) {
        lookupProviderTagGensByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { linkedMapOf() }[fqn] = insertIndex
    }

    fun lookupProviderTagGens(project: Path): Map<String, Int> =
        lookupProviderTagGensByProject[project.toAbsolutePath().normalize()].orEmpty()

    fun recordRemovedStitchListener(project: Path, ownerFqn: String, methodName: String) {
        removedStitchListenersByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { linkedSetOf() }
            .add(ownerFqn to methodName)
    }

    fun removedStitchListeners(project: Path): Set<Pair<String, String>> =
        removedStitchListenersByProject[project.toAbsolutePath().normalize()].orEmpty()

    fun recordGeoArmorRenderer(project: Path, reg: GeoArmorRendererReg) {
        geoArmorRenderersByProject
            .computeIfAbsent(project.toAbsolutePath().normalize()) { linkedMapOf() }[reg.armorClassFqn] = reg
    }

    fun geoArmorRenderers(project: Path): Map<String, GeoArmorRendererReg> =
        geoArmorRenderersByProject[project.toAbsolutePath().normalize()].orEmpty()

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
        for (rel in Forge1192JavaLayout.sourceRoots(project, includeTests = false, resources = false)) {
            val dir = project.resolve(rel)
            if (Files.isDirectory(dir)) {
                solver.add(JavaParserTypeSolver(dir, cfg))
            }
        }
        for (dir in Forge1192JavaLayout.sharedJavaRoots(project)) {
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
        for (root in Forge1192JavaLayout.resourceRoots(project)) {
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

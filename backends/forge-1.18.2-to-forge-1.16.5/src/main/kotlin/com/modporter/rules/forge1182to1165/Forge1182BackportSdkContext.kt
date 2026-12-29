package com.modporter.rules.forge1182to1165

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.core.pipeline.Change
import com.modporter.registry.SdkPair
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Shared paired SDK context for one Forge 1.18.2 -> Forge 1.16.5 `--sdk-lock` run.
 * Uses Javassist bytecode indices and JavaParser type solvers (zero reflection).
 */
internal class Forge1182BackportSdkContext(
    val sdkPair: SdkPair? = null,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
    val deferFlush: Boolean = false,
    private val afterEffect: (String, Path) -> Unit = { _, _ -> },
    private val beforePublish: (Path) -> Unit = {},
) {
    private val originals = linkedMapOf<Path, FileSnapshot?>()
    private val stagedWrites = linkedMapOf<Path, String?>()
    private val outcomes = mutableListOf<Change>()
    var hasPriorRefusal: Boolean = false
        private set

    private var bound: ProjectPaths? = null
    private val paths get() = checkNotNull(bound) { "Project root required before staging" }

    fun bind(project: Path) {
        if (bound == null) bound = ProjectPaths(project)
        val selected = paths.check(project)
        require(selected == paths.root || selected == Forge1182BackportJavaLayout.forgeModuleRoot(paths.root)) {
            "Unexpected module during migration: $project"
        }
    }

    fun resetRunState() {
        bound = null
        discardStaged()
        hasPriorRefusal = false
    }

    private fun original(path: Path): FileSnapshot? {
        val key = paths.check(path)
        if (key !in originals) originals[key] = paths.snapshot(key)
        return originals[key]
    }

    fun ownsGeneratedDestination(path: Path, generated: String): Boolean {
        val original = original(path) ?: return true
        return original.bytes.contentEquals(generated.toByteArray(UTF_8))
    }

    fun readText(path: Path): String {
        val bytes = checkNotNull(original(path)?.bytes)
        return UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }

    fun readSource(path: Path): String = Forge1182BackportJavaLayout.decodeSource(checkNotNull(original(path)?.bytes))

    fun stageWrite(path: Path, content: String) {
        original(path)
        stagedWrites[paths.check(path)] = content
    }

    fun stageDelete(path: Path) {
        check(original(path)?.bytes != null) { "Missing deletion input: ${path.fileName}" }
        stagedWrites[paths.check(path)] = null
    }

    fun readStagedOrDisk(path: Path): String {
        val key = paths.check(path)
        if (key in stagedWrites) return checkNotNull(stagedWrites[key]) { "Read of staged deletion" }
        return readSource(key)
    }

    fun stagedPaths(): Set<Path> = stagedWrites.keys.toSet()
    fun isDeleted(path: Path): Boolean = path in stagedWrites && stagedWrites[path] == null

    fun recordRefusal() {
        hasPriorRefusal = true
        discardStaged()
    }

    fun discardStaged() {
        stagedWrites.clear()
        originals.clear()
        outcomes.clear()
    }

    fun commitOrStage(
        pendingWrites: Map<Path, String>,
        changes: List<Change>,
        apply: Boolean,
        hasErrors: Boolean,
    ): List<Change> {
        if (hasErrors || (deferFlush && hasPriorRefusal)) {
            if (deferFlush) recordRefusal() else discardStaged()
            return emptyList()
        }
        pendingWrites.forEach { (path, content) -> stageWrite(path, content) }
        outcomes += changes
        if (deferFlush) return emptyList()
        return flushStaged(apply)
    }

    // Publish outcomes only after validation. Analyze returns the same plan without touching disk.
    fun flushStaged(apply: Boolean = true): List<Change> {
        if (hasPriorRefusal) return emptyList()
        try {
            if (apply) publish()
            return outcomes.toList()
        } catch (failure: Throwable) {
            recordRefusal()
            throw failure
        } finally {
            discardStaged()
        }
    }

    private fun publish() {
        for ((path, expected) in originals) {
            val actual = paths.snapshot(path)
            check(if (expected == null) actual == null else expected.matches(actual)) { "Input changed: $path" }
        }
        if (stagedWrites.isNotEmpty()) {
            ProjectPublication(paths, beforePublish, afterEffect).publish(originals, stagedWrites)
        }
    }

    val mappings: Forge1182ToForge1165Mappings get() = Forge1182ToForge1165Mappings.INSTANCE

    val sourceIndex: Forge1182BackportSdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1182BackportSdkIndex.combined(listOf(pair.source) + pair.sourceClasspath)
    }

    val targetIndex: Forge1182BackportSdkIndex? by lazy {
        val pair = sdkPair ?: return@lazy null
        Forge1182BackportSdkIndex.combined(listOf(pair.target) + pair.targetClasspath)
    }

    fun createSourceSolver(project: Path): CombinedTypeSolver? {
        val pair = sdkPair ?: return null
        val solver = CombinedTypeSolver(ReflectionTypeSolver(true))
        val cfg = ParserConfiguration().setCharacterEncoding(UTF_8).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        for (rel in Forge1182BackportJavaLayout.sourceRoots(project, includeTests = false, resources = false)) {
            val dir = ProjectPaths(project).resolve(rel)
            if (Files.isDirectory(dir)) {
                solver.add(JavaParserTypeSolver(dir, cfg))
            }
        }
        fun addJar(jar: Path) {
            require(Files.isRegularFile(jar) && Files.isReadable(jar)) { "Missing or unreadable solver JAR: $jar" }
            try {
                java.util.jar.JarFile(jar.toFile()).use { require(it.size() > 0) { "Empty solver JAR: $jar" } }
                Files.newInputStream(jar).use { solver.add(JarTypeSolver(it)) }
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot register solver JAR: $jar", failure)
            }
        }
        addJar(pair.source)
        for (lib in pair.sourceClasspath) addJar(lib)
        return solver
    }

    fun detectModId(project: Path): String? {
        for (root in Forge1182BackportJavaLayout.resourceRoots(project)) {
            val modsToml = ProjectPaths(project).check(root.resolve("META-INF/mods.toml"))
            if (Files.isRegularFile(modsToml)) {
                val text = Files.readString(modsToml)
                val m = Regex("""(?m)^\s*modId\s*=\s*["']([a-z0-9_.-]+)["']""").find(text)
                if (m != null) return m.groupValues[1]
            }
        }
        val props = ProjectPaths(project).resolve("gradle.properties")
        if (Files.isRegularFile(props)) {
            val text = Files.readString(props)
            val m = Regex("""(?m)^\s*mod_?[iI]d\s*=\s*([a-z0-9_.-]+)""").find(text)
            if (m != null) return m.groupValues[1]
        }
        return null
    }
}

package com.modporter.rules.forge1182to1165

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.dependencies.PortCandidateCatalog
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
) {
    private val stagedWrites = LinkedHashMap<Path, String>()
    var hasPriorRefusal: Boolean = false
        private set

    fun resetRunState() {
        stagedWrites.clear()
        hasPriorRefusal = false
    }

    fun stageWrite(path: Path, content: String) {
        stagedWrites[path.toAbsolutePath().normalize()] = content
    }

    fun readStagedOrDisk(path: Path): String {
        val key = path.toAbsolutePath().normalize()
        stagedWrites[key]?.let { return it }
        return Forge1182BackportJavaLayout.readUtf8(path)
    }

    fun stagedPaths(): Set<Path> = stagedWrites.keys.toSet()

    fun recordRefusal() {
        hasPriorRefusal = true
        stagedWrites.clear()
    }

    fun discardStaged() {
        stagedWrites.clear()
    }

    fun commitOrStage(pendingWrites: Map<Path, String>, apply: Boolean, hasErrors: Boolean) {
        if (!deferFlush) {
            if (!hasErrors && apply) {
                for ((path, content) in pendingWrites) {
                    path.parent?.let { Files.createDirectories(it) }
                    Files.writeString(path, content, UTF_8)
                }
            }
            return
        }
        if (hasErrors || hasPriorRefusal) {
            recordRefusal()
            return
        }
        for ((path, content) in pendingWrites) {
            stageWrite(path, content)
        }
    }

    fun flushStaged() {
        if (hasPriorRefusal) {
            stagedWrites.clear()
            return
        }
        val entries = stagedWrites.entries.toList()
        stagedWrites.clear()
        for ((path, content) in entries) {
            path.parent?.let { Files.createDirectories(it) }
            Files.writeString(path, content, UTF_8)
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
            val dir = project.resolve(rel)
            if (Files.isDirectory(dir)) {
                solver.add(JavaParserTypeSolver(dir, cfg))
            }
        }
        fun addJar(jar: Path) {
            if (!Files.isRegularFile(jar)) return
            runCatching {
                Files.newInputStream(jar).use { solver.add(JarTypeSolver(it)) }
            }
        }
        addJar(pair.source)
        for (lib in pair.sourceClasspath) addJar(lib)
        return solver
    }

    fun detectModId(project: Path): String? {
        for (root in Forge1182BackportJavaLayout.resourceRoots(project)) {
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

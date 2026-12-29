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
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes

/**
 * Shared paired SDK context for one Forge 1.18.2 -> Forge 1.16.5 `--sdk-lock` run.
 * Uses Javassist bytecode indices and JavaParser type solvers (zero reflection).
 */
internal class Forge1182BackportSdkContext(
    val sdkPair: SdkPair? = null,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
    val deferFlush: Boolean = false,
    private val beforePublish: (Path) -> Unit = {},
) {
    private data class Original(val attributes: BasicFileAttributes?, val bytes: ByteArray?) {
        fun matches(other: Original): Boolean =
            attributes?.fileKey() == other.attributes?.fileKey() &&
                attributes?.lastModifiedTime() == other.attributes?.lastModifiedTime() &&
                bytes.contentEquals(other.bytes)
    }

    private val originals = linkedMapOf<Path, Original>()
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

    private fun snapshot(path: Path): Original {
        paths.check(path)
        if (Files.notExists(path, NOFOLLOW_LINKS)) return Original(null, null)
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attrs.isRegularFile) { "Expected regular input: ${path.fileName}" }
        return Original(attrs, Files.readAllBytes(path))
    }

    private fun original(path: Path): Original {
        val key = paths.check(path)
        return originals.getOrPut(key) { snapshot(key) }
    }

    fun readText(path: Path): String {
        val bytes = checkNotNull(original(path).bytes)
        return UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }

    fun readSource(path: Path): String = Forge1182BackportJavaLayout.decodeSource(checkNotNull(original(path).bytes))

    fun stageWrite(path: Path, content: String) {
        original(path)
        stagedWrites[paths.check(path)] = content
    }

    fun stageDelete(path: Path) {
        check(original(path).bytes != null) { "Missing deletion input: ${path.fileName}" }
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
        fun verify(path: Path) {
            check(originals.getValue(path).matches(snapshot(path))) {
                "Input changed before publication: ${path.fileName}"
            }
        }
        // Recheck the entire read set before moving even the first file, then each target at use.
        originals.keys.forEach(::verify)
        val undo = ArrayDeque<() -> Unit>()
        val backups = mutableListOf<Path>()
        fun ensureParent(dir: Path) {
            paths.check(dir)
            if (Files.isDirectory(dir, NOFOLLOW_LINKS)) return
            ensureParent(dir.parent)
            Files.createDirectory(dir)
            undo.addFirst { Files.delete(paths.check(dir)) }
        }
        try {
            for ((path, content) in stagedWrites.entries.sortedBy { it.value == null }) {
                beforePublish(path)
                verify(path)
                ensureParent(path.parent)
                val existed = originals.getValue(path).bytes != null
                val next = if (content == null) null else Files.createTempFile(path.parent, ".mp-", ".new")
                try {
                    if (next != null) {
                        if (existed) Files.copy(paths.check(path), paths.check(next), REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
                        Files.writeString(paths.check(next), checkNotNull(content), UTF_8, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, NOFOLLOW_LINKS)
                    }
                    if (existed) {
                        val backup = Files.createTempFile(path.parent, ".mp-", ".original")
                        try {
                            Files.move(paths.check(path), paths.check(backup), REPLACE_EXISTING)
                        } catch (failure: Throwable) {
                            Files.deleteIfExists(paths.check(backup))
                            throw failure
                        }
                        backups.add(backup)
                        undo.addFirst {
                            if (Files.notExists(paths.check(backup), NOFOLLOW_LINKS)) {
                                // Cleanup may already have removed a prior backup. Its byte snapshot
                                // remains live until the last deletion has succeeded.
                                val input = originals.getValue(path)
                                Files.write(paths.check(path), checkNotNull(input.bytes), java.nio.file.StandardOpenOption.CREATE_NEW)
                                Files.setLastModifiedTime(paths.check(path), checkNotNull(input.attributes).lastModifiedTime())
                            } else {
                                check(originals.getValue(path).matches(snapshot(backup))) { "Backup changed: $backup" }
                                Files.move(paths.check(backup), paths.check(path))
                            }
                        }
                        check(originals.getValue(path).matches(snapshot(backup))) { "Input changed during publication: ${path.fileName}" }
                    }
                    if (next != null) {
                        val replacement = snapshot(next)
                        Files.move(paths.check(next), paths.check(path))
                        undo.addFirst {
                            check(replacement.matches(snapshot(path))) { "Published file changed during rollback: ${path.fileName}" }
                            Files.delete(path)
                        }
                    }
                } finally {
                    if (next != null) Files.deleteIfExists(paths.check(next))
                }
            }
            backups.forEach { Files.delete(paths.check(it)) }
        } catch (failure: Throwable) {
            // A failed restoration must remain visible. Leave its backup intact for recovery.
            for (restore in undo) {
                try {
                    restore()
                } catch (rollback: Throwable) {
                    failure.addSuppressed(rollback)
                }
            }
            throw failure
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

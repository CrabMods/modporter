package com.modporter.core.pipeline

import com.modporter.platforms.SourceMask
import com.modporter.platforms.ProjectInspector
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText

/** Only absence is optional. A linked or non-regular input cannot supply inspection evidence. */
internal fun Path.isInspectionFile(): Boolean {
    if (Files.notExists(this, NOFOLLOW_LINKS)) return false
    require(isRegularFile(NOFOLLOW_LINKS) && toRealPath() == toAbsolutePath().normalize()) {
        "Expected an unlinked inspection file: $this"
    }
    return true
}

/**
 * Where the Forge mod lives in a Gradle build.
 *
 * A single-project mod keeps its build and sources at the root. A multi-project build (a
 * platform-independent core library beside the loader module, as EngineHub's WorldEdit is laid
 * out) has exactly one subproject whose build applies ForgeGradle or depends on Forge (or, once
 * converted, applies NeoForge's ModDev or NeoGradle, so the same module is found on both sides of
 * the migration): that module is the mod, so the source and resource migrations work on it, while the root keeps the settings,
 * `buildSrc` and wrapper the build migration updates. Anything ambiguous (no such subproject, or
 * several) keeps the root, the single-project behaviour.
 */
object GradleModLayout {
    private val buildFiles = listOf("build.gradle", "build.gradle.kts")
    private val loaderBuild = Regex("""net\.minecraftforge\.gradle|net\.minecraftforge:forge:|net\.neoforged\.moddev|net\.neoforged\.gradle|net\.neoforged:neoforge:""")
    private val skippedDirs = setOf("build", "buildSrc", "gradle", ".gradle", ".git", "src", "run", "out")

    /** Discovery skips src. Check each existing directory before resolving anything below it. */
    internal fun validateSourcePrefixes(module: Path) {
        fun directory(parent: Path, name: String): Path? {
            val path = parent.resolve(name)
            if (Files.notExists(path, NOFOLLOW_LINKS)) return null
            return ProjectRoot.directory(path)
        }
        val src = directory(module, "src") ?: return
        val main = directory(src, "main") ?: return
        directory(main, "java")
        for (name in listOf("resources", "templates")) {
            directory(main, name)?.let { directory(it, "META-INF") }
        }
    }

    /** The directory of the Forge mod module of the build rooted at [projectDir]. */
    fun modModule(projectDir: Path): Path {
        ProjectRoot.directory(projectDir)
        validateSourcePrefixes(projectDir)
        if (projectDir.resolve("src/main/java").isDirectory(NOFOLLOW_LINKS) || isLoaderBuild(projectDir)) return projectDir
        val sourceProjects = subprojectDirs(projectDir).filter { it.resolve("src/main/java").isDirectory(NOFOLLOW_LINKS) }
        // Several applied ForgeGradle projects remain ambiguous even if just one
        // checks in a descriptor. Its peers can generate theirs at build time.
        val forgeProjects = sourceProjects.filter { dir ->
            buildFiles.map { dir.resolve(it) }.filter { it.isInspectionFile() }.any { file ->
                "net.minecraftforge.gradle" in SourceMask.appliedBuildCode(file.readText())
            }
        }
        if (forgeProjects.size > 1) return projectDir
        val declaredMods = sourceProjects.filter(::hasModDescriptor)
        // A repository may keep an inactive loader's sources alongside the
        // selected loader. Resolve ties only with an explicit settings entry.
        // ProjectInspector still rejects an ambiguous --src at the build root.
        if (declaredMods.size > 1) {
            val included = ProjectInspector.includedModules(projectDir)
            return declaredMods.singleOrNull { it in included } ?: projectDir
        }
        // Shared code can use ModDevGradle for the Minecraft classes without defining a mod.
        return if (declaredMods.isNotEmpty()) declaredMods.singleOrNull() ?: projectDir
        else sourceProjects.filter(::isLoaderBuild).singleOrNull() ?: projectDir
    }

    /** Whether the mod is a subproject of a multi-project build rather than the build root itself. */
    fun isMultiProject(projectDir: Path): Boolean = modModule(projectDir) != projectDir

    private fun hasModDescriptor(dir: Path): Boolean =
        listOf("src/main/resources/META-INF", "src/main/templates/META-INF").any { root ->
            listOf("neoforge.mods.toml", "mods.toml").any { dir.resolve("$root/$it").isInspectionFile() }
        }

    private fun isLoaderBuild(dir: Path): Boolean = buildFiles.map { dir.resolve(it) }.filter { it.isInspectionFile() }.any { file ->
        loaderBuild.containsMatchIn(SourceMask.appliedBuildCode(file.readText()))
    }

    /** Validate each level before listing children or probing a candidate's build files. */
    internal fun moduleCandidates(projectDir: Path, skipped: Set<String>): List<Path> {
        fun children(dir: Path): List<Path> = Files.list(dir).use { entries ->
            entries.filter { it.name !in skipped && !it.name.startsWith(".") }
                .filter { it.isDirectory(NOFOLLOW_LINKS) || Files.isSymbolicLink(it) }
                .toList().onEach { ProjectRoot.directory(it) }.sorted()
        }
        val firstLevel = children(projectDir)
        return firstLevel + firstLevel.flatMap { children(it) }
    }

    /** Directories up to two levels below the root that carry their own build script. */
    private fun subprojectDirs(projectDir: Path): List<Path> =
        moduleCandidates(projectDir, skippedDirs)
            .onEach(::validateSourcePrefixes)
            .filter { dir -> buildFiles.any { dir.resolve(it).isInspectionFile() } }
            .sorted()
}

package com.modporter.platforms

import com.modporter.core.pipeline.GradleModLayout
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*

data class ModuleFacts(val directory: Path, val loaders: Set<String>, val minecraftVersions: Set<String>, val evidence: List<String>)

data class ProjectInspection(val root: Path, val modules: List<ModuleFacts>) {
    val evidence get() = modules.flatMap { it.evidence }

    fun resolve(explicit: PlatformCoordinate? = null): PlatformCoordinate {
        val sourceModules = modules.filter { it.directory.resolve("src/main").isDirectory() }
        val active = (sourceModules.ifEmpty { modules }).filter { it.loaders.isNotEmpty() }
        require(active.size <= 1) { "Multiple loader modules detected; select one module with --src before migrating" }
        active.singleOrNull()?.let { module ->
            val hasBuildRoot = module.directory == root ||
                listOf("settings.gradle", "settings.gradle.kts").any { root.resolve(it).isRegularFile() }
            require(hasBuildRoot && GradleModLayout.modModule(root) == module.directory) {
                "Build root and detected loader module disagree; select ${module.directory} with --src"
            }
        }
        val loaders = active.flatMap { it.loaders }.toSet()
        val versions = modules.flatMap { it.minecraftVersions }.toSet()
        require(loaders.size <= 1 && versions.size <= 1) { "Conflicting source platform evidence: loaders=$loaders, versions=$versions" }
        if (explicit != null) {
            require(loaders.isEmpty() || explicit.loader in loaders) { "--from $explicit conflicts with detected loaders $loaders" }
            require(versions.isEmpty() || versions.all { versionMatches(explicit, it) }) {
                "--from $explicit conflicts with detected Minecraft versions $versions"
            }
            return explicit
        }
        return PlatformCoordinate(
            loaders.singleOrNull() ?: throw IllegalArgumentException("Cannot detect source loader; specify --from"),
            versions.singleOrNull() ?: throw IllegalArgumentException("Cannot detect exact source Minecraft version; specify --from")
        )
    }

    private fun versionMatches(explicit: PlatformCoordinate, detected: String): Boolean {
        if (detected == explicit.minecraft) return true
        return explicit == PlatformCoordinate("forge", "1.16.5") &&
            detected in setOf("1.16.3", "1.16.4", "1.16.5")
    }
}

/** Static evidence only: imports identify loaders, never Minecraft versions or destinations. */
object ProjectInspector {
    private val skipped = setOf("build", "buildSrc", "gradle", "src", "run", "out", "node_modules")

    fun inspect(root: Path): ProjectInspection {
        val project = root.toAbsolutePath().normalize()
        fun children(dir: Path): List<Path> = Files.list(dir).use { stream ->
            stream.filter { it.isDirectory() && !it.name.startsWith('.') && it.name !in skipped }.toList().sorted()
        }
        val firstLevel = children(project)
        val discovered = firstLevel + firstLevel.flatMap { children(it) }
        // A nested standalone validation build is not a second module of the source mod.
        // When the root already owns mod sources, only explicitly included projects join it.
        val rootOwnsSources = project.resolve("src/main/java").isDirectory() && inspectModule(project, project).loaders.isNotEmpty()
        val included = includedModules(project)
        val directories = listOf(project) + if (rootOwnsSources) included else discovered
        val modules = directories.filter { dir ->
            dir.resolve("src/main").isDirectory() || listOf("build.gradle", "build.gradle.kts").any { dir.resolve(it).isRegularFile() }
        }.map { inspectModule(project, it) }
        return ProjectInspection(project, modules.ifEmpty { listOf(inspectModule(project, project)) })
    }

    /** An explicitly selected loader module still needs its declared Gradle root, siblings, and wrapper. */
    fun inspectMigrationSource(source: Path): ProjectInspection {
        val leaf = source.toAbsolutePath().normalize()
        if (!leaf.resolve("settings.gradle").isRegularFile() && !leaf.resolve("settings.gradle.kts").isRegularFile()) {
            val parent = generateSequence(leaf.parent) { it.parent }.take(2).firstOrNull { root ->
                leaf in includedModules(root) && GradleModLayout.modModule(root) == leaf
            }
            if (parent != null) return ProjectInspection(parent, listOf(inspectModule(parent, leaf)))
        }
        return inspect(leaf)
    }

    internal fun includedModules(project: Path): List<Path> {
        return listOf("settings.gradle", "settings.gradle.kts").map { project.resolve(it) }
            .filter { it.isRegularFile() }.flatMap { settings ->
                val text = SourceMask.mask(settings.readText(), literals = false)
                val identifiers = SourceMask.mask(settings.readText())
                Regex("""\binclude\b\s*(\([^)]*\)|[^;\r\n]+)""").findAll(text)
                    .filter { identifiers.substring(it.range.first, it.range.first + 7) == "include" }
                    .flatMap { include -> Regex("""["']([A-Za-z0-9_:-]+)["']""").findAll(include.value) }
                    .map { project.resolve(it.groupValues[1].trimStart(':').replace(':', '/')).normalize() }.toList()
            }
    }

    private fun inspectModule(root: Path, dir: Path): ModuleFacts {
        val loaders = linkedSetOf<String>()
        val versions = linkedSetOf<String>()
        val evidence = mutableListOf<String>()
        var libraryManifest: Path? = null
        fun loader(value: String, file: Path) {
            loaders += value
            evidence += "${root.relativize(file)}: loader=$value"
        }
        fun version(value: String, file: Path) {
            if (value.matches(Regex("[0-9][A-Za-z0-9.+_-]*"))) {
                versions += value
                evidence += "${root.relativize(file)}: minecraft=$value"
            }
        }
        val legacySdkVersions = linkedSetOf<String>()
        val gradlePropertiesFile = dir.resolve("gradle.properties").takeIf { it.isRegularFile() }
            ?: root.resolve("gradle.properties").takeIf { it.isRegularFile() }
        val gradleProperties = gradlePropertiesFile?.readText().orEmpty()
        for (file in listOf(root.resolve("gradle.properties"), dir.resolve("gradle.properties")).distinct().filter { it.isRegularFile() }) {
            val properties = Properties().apply { file.inputStream().use { load(it) } }
            listOf("minecraft_version", "minecraftVersion", "mc_version", "mcVersion").forEach { key ->
                properties.getProperty(key)?.trim()?.let { version(it, file) }
            }
        }
        for (file in listOf("build.gradle", "build.gradle.kts").map { dir.resolve(it) }.filter { it.isRegularFile() }) {
            val raw = file.readText()
            val legacyForge = LegacyForgeGradleEvidence.inspect(raw, gradleProperties) { name -> dir.resolve(name).takeIf { it.isRegularFile() }?.readText() }
            if (legacyForge.sdk != null) legacySdkVersions += legacyForge.sdk.minecraft
            if (legacyForge.isLegacyForgeBuild) loader("forge", file)
            legacyForge.minecraftVersions.forEach { version(it, file) }
            val active = SourceMask.appliedBuildCode(raw)
            if (Regex("""(?m)^\s*["']FMLModType["']\s*:\s*["']LIBRARY["']\s*,?\s*$""").containsMatchIn(active)) {
                libraryManifest = file
            }
            Regex("""net\.(?:minecraftforge|neoforged):forge:([0-9.]+)-[0-9]""").findAll(active).forEach { version(it.groupValues[1], file) }
            Regex("""com\.mojang:minecraft:([0-9][A-Za-z0-9.+_-]*)""").findAll(active).forEach { version(it.groupValues[1], file) }
            Regex("""(?:minecraft_version|minecraftVersion|mc_version)\s*=\s*["']([0-9][A-Za-z0-9.+_-]*)["']""")
                .findAll(active).forEach { version(it.groupValues[1], file) }
            // The 1.20.1 NeoGradle fork used the Forge API and published net.neoforged:forge.
            val forgeFork = versions.singleOrNull() == "1.20.1" &&
                Regex("""(?m)^\s*minecraft\b\s*\(?\s*["']net\.neoforged:forge:""").containsMatchIn(active)
            if (forgeFork || Regex("net\\.minecraftforge\\.gradle|net\\.minecraftforge:forge:").containsMatchIn(active)) loader("forge", file)
            val withoutLegacyPlugin = active.replace("net.neoforged.moddev.legacyforge", "")
            if (Regex("net\\.neoforged\\.moddev|net\\.neoforged:neoforge:").containsMatchIn(withoutLegacyPlugin) ||
                !forgeFork && withoutLegacyPlugin.contains("net.neoforged.gradle")) loader("neoforge", file)
            if (active.contains("net.neoforged.moddev.legacyforge")) loader("forge", file)
            // NeoForge mods can compile optional Fabric compatibility code.
            // A loader API dependency is fallback evidence; an applied Loom
            // build still conflicts with a Forge/NeoForge build in this module.
            if (active.contains("fabric-loom") ||
                (loaders.isEmpty() && active.contains("net.fabricmc:fabric-loader:"))) loader("fabric", file)
        }
        // An archive declared as an FML library may import loader or Gradle APIs without being a second mod.
        val modDescriptors = listOf("resources", "templates").flatMap { sourceSet ->
            listOf("META-INF/mods.toml", "META-INF/neoforge.mods.toml", "fabric.mod.json").map { descriptor ->
                dir.resolve("src/main/$sourceSet/$descriptor")
            }
        }
        if (libraryManifest != null && modDescriptors.none { it.isRegularFile() }) {
            return ModuleFacts(dir, emptySet(), versions, evidence.filterNot { ": loader=" in it } +
                "${root.relativize(libraryManifest)}: FML library archive")
        }
        val java = dir.resolve("src/main/java")
        val buildLoaders = loaders.toSet()
        if (java.isDirectory()) Files.walk(java).use { files ->
            files.filter { it.isRegularFile() && it.extension == "java" }.sorted().forEach { file ->
                val active = SourceMask.mask(file.readText())
                if (buildLoaders.isEmpty()) {
                    if (Regex("""\bimport\s+(?:static\s+)?(?:net\.minecraftforge\.|cpw\.mods\.fml\.)""").containsMatchIn(active)) {
                        loader("forge", file)
                    }
                    if (Regex("""\bimport\s+(?:static\s+)?net\.neoforged\.""").containsMatchIn(active)) loader("neoforge", file)
                    if (Regex("""\bimport\s+(?:static\s+)?net\.fabricmc\.""").containsMatchIn(active)) loader("fabric", file)
                }
            }
        }
        return ModuleFacts(dir, loaders, legacySdkVersions.ifEmpty { versions }, evidence.distinct())
    }
}

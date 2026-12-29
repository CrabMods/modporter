package com.modporter.platforms

import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.ProjectRoot
import com.modporter.core.pipeline.isInspectionFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*

data class ModuleFacts(val directory: Path, val loaders: Set<String>, val minecraftVersions: Set<String>, val evidence: List<String>)

data class ProjectInspection(val root: Path, val modules: List<ModuleFacts>) {
    val evidence get() = modules.flatMap { it.evidence }

    fun resolve(explicit: PlatformCoordinate? = null): PlatformCoordinate {
        val sourceModules = modules.filter {
            GradleModLayout.validateSourcePrefixes(it.directory)
            it.directory.resolve("src/main").isDirectory(NOFOLLOW_LINKS)
        }
        val active = (sourceModules.ifEmpty { modules }).filter { it.loaders.isNotEmpty() }
        require(active.size <= 1) { "Multiple loader modules detected; select one module with --src before migrating" }
        active.singleOrNull()?.let { module ->
            val hasBuildRoot = module.directory == root ||
                listOf("settings.gradle", "settings.gradle.kts").any { root.resolve(it).isInspectionFile() }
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
        return (explicit == PlatformCoordinate("forge", "1.16.5") &&
            detected in setOf("1.16.3", "1.16.4", "1.16.5")) ||
            (explicit == PlatformCoordinate("forge", "1.18.2") &&
                detected in setOf("1.18", "1.18.1", "1.18.2"))
    }
}

/** Static evidence only: imports identify loaders, never Minecraft versions or destinations. */
object ProjectInspector {
    private val skipped = setOf("build", "buildSrc", "gradle", "src", "run", "out", "node_modules")

    fun inspect(root: Path): ProjectInspection {
        val project = ProjectRoot.directory(root)
        GradleModLayout.validateSourcePrefixes(project)
        val discovered = GradleModLayout.moduleCandidates(project, skipped)
        // A nested standalone validation build is not a second module of the source mod.
        // When the root already owns mod sources, only explicitly included projects join it.
        val rootOwnsSources = project.resolve("src/main/java").isDirectory(NOFOLLOW_LINKS) && inspectModule(project, project).loaders.isNotEmpty()
        val included = includedModules(project)
        // Settings can name deeper modules and may include directories that do not exist yet.
        val directories = listOf(project) + if (rootOwnsSources) included.map(ProjectRoot::destination) else discovered
        val modules = directories.filter { dir ->
            if (dir != project) GradleModLayout.validateSourcePrefixes(dir)
            dir.resolve("src/main").isDirectory(NOFOLLOW_LINKS) ||
                listOf("build.gradle", "build.gradle.kts").any { dir.resolve(it).isInspectionFile() }
        }.map { inspectModule(project, it) }
        return ProjectInspection(project, modules.ifEmpty { listOf(inspectModule(project, project)) })
    }

    /** An explicitly selected loader module still needs its declared Gradle root, siblings, and wrapper. */
    fun inspectMigrationSource(source: Path): ProjectInspection {
        val leaf = ProjectRoot.directory(source)
        GradleModLayout.validateSourcePrefixes(leaf)
        if (!leaf.resolve("settings.gradle").isInspectionFile() && !leaf.resolve("settings.gradle.kts").isInspectionFile()) {
            val parent = generateSequence(leaf.parent) { it.parent }.take(2).firstOrNull { root ->
                leaf in includedModules(root) && GradleModLayout.modModule(root) == leaf
            }
            if (parent != null) return ProjectInspection(parent, listOf(inspectModule(parent, leaf)))
        }
        return inspect(leaf)
    }

    internal fun includedModules(project: Path): List<Path> {
        return listOf("settings.gradle", "settings.gradle.kts").map { project.resolve(it) }
            .filter { it.isInspectionFile() }.flatMap { settings ->
                val text = SourceMask.mask(settings.readText(), literals = false)
                val identifiers = SourceMask.mask(settings.readText())
                Regex("""\binclude\b\s*(\([^)]*\)|[^;\r\n]+)""").findAll(text)
                    .filter { identifiers.substring(it.range.first, it.range.first + 7) == "include" }
                    .flatMap { include -> Regex("""["']([A-Za-z0-9_:-]+)["']""").findAll(include.value) }
                    .map { project.resolve(it.groupValues[1].trimStart(':').replace(':', '/')).normalize() }.toList()
            }
    }

    /** Direct file evidence only: a stage may not borrow root props for a child module. */
    internal fun inspectCanonicalStageModule(directory: Path): ModuleFacts {
        require(directory.isAbsolute && directory.toRealPath()==directory)
        GradleModLayout.validateSourcePrefixes(directory)
        val local=inspectModule(directory, directory, requireAllVersions = true)
        val legacy=legacyForgeStageVersion(directory) ?: return local
        return local.copy(minecraftVersions=local.minecraftVersions+legacy,
            evidence=local.evidence+"build.gradle + local gradle.properties: legacy Forge minecraft=$legacy")
    }

    /** Resolve the direct old ForgeGradle version composition, including nonstandard property names. */
    private fun legacyForgeStageVersion(directory: Path): String? {
        val build=directory.resolve("build.gradle")
        val props=directory.resolve("gradle.properties")
        if (!Files.isRegularFile(build,java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
            !Files.isRegularFile(props,java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
            build.toRealPath()!=build || props.toRealPath()!=props) return null
        val text=SourceMask.mask(build.readText(),literals=false)
        if (!Regex("""(?m)^\s*apply\s+plugin:\s*['"]net\.minecraftforge\.gradle\.forge['"]\s*$""").containsMatchIn(text) ||
            !Regex("""(?m)^\s*classpath\s+['"]net\.minecraftforge\.gradle:ForgeGradle:2\.[^'"]+['"]\s*$""").containsMatchIn(text)) return null
        val body=Regex("""(?ms)^\s*minecraft\s*\{([^{}]*)^\s*\}""").findAll(text).singleOrNull()?.groupValues?.get(1) ?: return null
        val composed=Regex("""(?m)^\s*version\s*=\s*([A-Za-z_][A-Za-z_0-9]*)\s*\+\s*['"]-['"]\s*\+\s*([A-Za-z_][A-Za-z_0-9]*)\s*$""")
            .findAll(body).singleOrNull() ?: return null
        val original=props.readText()
        fun value(key: String): String? = Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*([0-9.]+)\s*$""")
            .findAll(original).singleOrNull()?.groupValues?.get(1)
        val minecraft=value(composed.groupValues[1])?.takeIf {it.matches(Regex("""[0-9]+\.[0-9]+(?:\.[0-9]+)?"""))} ?: return null
        value(composed.groupValues[2])?.takeIf {it.matches(Regex("""[0-9]+(?:\.[0-9]+){2,4}"""))} ?: return null
        return minecraft
    }

    /** No evaluated or computed Gradle graph is presumed to be covered by a static root stage. */
    internal fun canonicalStaticStageGraph(root: Path): Set<Path> {
        require(root.toRealPath()==root)
        val present=listOf("settings.gradle","settings.gradle.kts").map(root::resolve)
            .filter { Files.exists(it,java.nio.file.LinkOption.NOFOLLOW_LINKS) }
        require(present.size<=1) { "Opt-in source root has multiple Gradle settings files" }
        val members=linkedSetOf(root)
        val settings=present.singleOrNull() ?: return members
        require(Files.isRegularFile(settings,java.nio.file.LinkOption.NOFOLLOW_LINKS) && settings.toRealPath()==settings)
        val include=Regex("""^include(?:\s+(.+)|\((.*)\))$""")
        val projectName=Regex("""^rootProject\.name\s*=\s*(?:"[^"\\]+"|'[^'\\]+')$""")
        val path=Regex("""^(?:"(:[A-Za-z0-9_][A-Za-z0-9_.-]*(?::[A-Za-z0-9_][A-Za-z0-9_.-]*)*)"|'(:[A-Za-z0-9_][A-Za-z0-9_.-]*(?::[A-Za-z0-9_][A-Za-z0-9_.-]*)*)')$""")
        for (raw in SourceMask.mask(settings.readText(),literals=false).lineSequence()) {
            val line=raw.trim()
            if (line.isEmpty() || projectName.matches(line)) continue
            val expr=requireNotNull(include.matchEntire(line)) { "Opt-in source root requires a static explicit Gradle graph" }
            val args=expr.groupValues[1].ifEmpty {expr.groupValues[2]}
            for (arg in args.split(',')) {
                val literal=requireNotNull(path.matchEntire(arg.trim())) { "Unproved included module in opt-in source root" }
                val dir=root.resolve(literal.groupValues[1].ifEmpty {literal.groupValues[2]}.drop(1).replace(':','/'))
                require(dir.toRealPath()==dir && dir.startsWith(root) && members.add(dir)) {
                    "Opt-in source root has an aliased or repeated included module"
                }
            }
        }
        return members
    }

    private fun inspectModule(root: Path, dir: Path, requireAllVersions: Boolean = false): ModuleFacts {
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
        val gradlePropertiesFile = dir.resolve("gradle.properties").takeIf { it.isInspectionFile() }
            ?: root.resolve("gradle.properties").takeIf { it.isInspectionFile() }
        val gradleProperties = gradlePropertiesFile?.readText().orEmpty()
        for (file in listOf(root.resolve("gradle.properties"), dir.resolve("gradle.properties")).distinct().filter { it.isInspectionFile() }) {
            val properties = Properties().apply { file.inputStream().use { load(it) } }
            listOf("minecraft_version", "minecraftVersion", "mc_version", "mcVersion").forEach { key ->
                properties.getProperty(key)?.trim()?.let { version(it, file) }
            }
        }
        for (file in listOf("build.gradle", "build.gradle.kts").map { dir.resolve(it) }.filter { it.isInspectionFile() }) {
            val raw = file.readText()
            val legacyForge = LegacyForgeGradleEvidence.inspect(raw, gradleProperties) { name -> dir.resolve(name).takeIf { it.isInspectionFile() }?.readText() }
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
        if (libraryManifest != null && modDescriptors.none { it.isInspectionFile() }) {
            return ModuleFacts(dir, emptySet(), versions, evidence.filterNot { ": loader=" in it } +
                "${root.relativize(libraryManifest)}: FML library archive")
        }
        val java = dir.resolve("src/main/java")
        val buildLoaders = loaders.toSet()
        if (java.isDirectory(NOFOLLOW_LINKS)) Files.walk(java).use { files ->
            files.filter { it.extension == "java" && it.isInspectionFile() }.sorted().forEach { file ->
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
        // A stage attesting the entire source graph must not hide conflicting local version evidence.
        val detected = if (requireAllVersions) legacySdkVersions + versions else legacySdkVersions.ifEmpty { versions }
        return ModuleFacts(dir, loaders, detected, evidence.distinct())
    }
}

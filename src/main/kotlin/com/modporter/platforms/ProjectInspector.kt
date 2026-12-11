package com.modporter.platforms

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
            require(com.modporter.core.pipeline.GradleModLayout.modModule(root) == module.directory) {
                "Build root and detected loader module disagree; select ${module.directory} with --src"
            }
        }
        val loaders = active.flatMap { it.loaders }.toSet()
        val versions = modules.flatMap { it.minecraftVersions }.toSet()
        require(loaders.size <= 1 && versions.size <= 1) { "Conflicting source platform evidence: loaders=$loaders, versions=$versions" }
        if (explicit != null) {
            require(loaders.isEmpty() || explicit.loader in loaders) { "--from $explicit conflicts with detected loaders $loaders" }
            require(versions.isEmpty() || explicit.minecraft in versions) { "--from $explicit conflicts with detected Minecraft versions $versions" }
            return explicit
        }
        return PlatformCoordinate(
            loaders.singleOrNull() ?: throw IllegalArgumentException("Cannot detect source loader; specify --from"),
            versions.singleOrNull() ?: throw IllegalArgumentException("Cannot detect exact source Minecraft version; specify --from")
        )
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
        val included = listOf("settings.gradle", "settings.gradle.kts").map { project.resolve(it) }
            .filter { it.isRegularFile() }.flatMap { settings ->
                val text = SourceMask.mask(settings.readText(), literals = false)
                val identifiers = SourceMask.mask(settings.readText())
                Regex("""\binclude\b\s*(\([^)]*\)|[^;\r\n]+)""").findAll(text)
                    .filter { identifiers.substring(it.range.first, it.range.first + 7) == "include" }
                    .flatMap { include -> Regex("""["']([A-Za-z0-9_:-]+)["']""").findAll(include.value) }
                    .map { project.resolve(it.groupValues[1].trimStart(':').replace(':', '/')).normalize() }.toList()
            }
        val directories = listOf(project) + if (rootOwnsSources) included else discovered
        val modules = directories.filter { dir ->
            dir.resolve("src/main").isDirectory() || listOf("build.gradle", "build.gradle.kts").any { dir.resolve(it).isRegularFile() }
        }.map { inspectModule(project, it) }
        return ProjectInspection(project, modules.ifEmpty { listOf(inspectModule(project, project)) })
    }

    /** Direct file evidence only: a stage may not borrow root props for a child module. */
    internal fun inspectCanonicalStageModule(directory: Path): ModuleFacts {
        require(directory.isAbsolute && directory.toRealPath()==directory)
        val local=inspectModule(directory,directory)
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

    private fun inspectModule(root: Path, dir: Path): ModuleFacts {
        val loaders = linkedSetOf<String>()
        val versions = linkedSetOf<String>()
        val evidence = mutableListOf<String>()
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
        for (file in listOf(root.resolve("gradle.properties"), dir.resolve("gradle.properties")).distinct().filter { it.isRegularFile() }) {
            val properties = Properties().apply { file.inputStream().use { load(it) } }
            listOf("minecraft_version", "minecraftVersion", "mc_version", "mcVersion").forEach { key ->
                properties.getProperty(key)?.trim()?.let { version(it, file) }
            }
        }
        for (file in listOf("build.gradle", "build.gradle.kts").map { dir.resolve(it) }.filter { it.isRegularFile() }) {
            val active = SourceMask.mask(file.readText(), literals = false)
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
        val java = dir.resolve("src/main/java")
        val buildLoaders = loaders.toSet()
        if (java.isDirectory()) Files.walk(java).use { files ->
            files.filter { it.isRegularFile() && it.extension == "java" }.sorted().forEach { file ->
                val active = SourceMask.mask(file.readText())
                if (buildLoaders.isEmpty()) {
                    if (Regex("""\bimport\s+(?:static\s+)?net\.minecraftforge\.""").containsMatchIn(active)) loader("forge", file)
                    if (Regex("""\bimport\s+(?:static\s+)?net\.neoforged\.""").containsMatchIn(active)) loader("neoforge", file)
                    if (Regex("""\bimport\s+(?:static\s+)?net\.fabricmc\.""").containsMatchIn(active)) loader("fabric", file)
                }
            }
        }
        return ModuleFacts(dir, loaders, versions, evidence.distinct())
    }
}

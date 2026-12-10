package com.modporter.platforms

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Resolves one complete, same-platform Gradle producer/consumer closure, based on native task observations. */
internal object ObservedGradleModuleSelection {
    data class Archive(val producerModule: String, val taskPath: String, val relativeOutput: String)
    data class SourceSet(
        val name: String, val javaRoots: List<String>, val resourceRoots: List<String>,
        val directProjects: Set<String>, val projectArchives: List<Archive>,
    )
    data class Module(val path: String, val relativeDirectory: String, val buildScript: String,
        val sourceSets: List<SourceSet>, val producedArchives: List<Archive>)
    /** An internal launcher must pass its own expected nonce, not one supplied by a CLI file/receipt. */
    data class Graph(val root: Path, val nonce: String, val includedBuilds: List<String>,
        val scripts: Map<String, String>, val modules: List<Module>)
    data class Scope(val module: Module, val directory: Path, val dependencies: Set<String>)
    data class Selection(val source: PlatformCoordinate, val producerModule: String, val dependencyFirst: List<Scope>)

    fun select(inspection: ProjectInspection, explicit: PlatformCoordinate?, graph: Graph,
        launcherNonce: String, producerModule: String): Selection {
        val root = inspection.root.toRealPath()
        require(graph.root.toRealPath() == root && launcherNonce.matches(Regex("[0-9a-f]{32}")) &&
                graph.nonce == launcherNonce) { "Gradle module graph is not bound to the active native inventory" }
        require(graph.includedBuilds.isEmpty()) { "Composite Gradle builds require a verified cross-build graph" }
        require(producerModule.matches(projectIdentity) && graph.modules.isNotEmpty()) { "Explicit producer module required" }
        val modules = graph.modules.associateBy { it.path }
        require(modules.size == graph.modules.size && ":" in modules && producerModule in modules) {
            "Missing or duplicate Gradle project identities"
        }
        require(graph.scripts.keys.any { it == "settings.gradle" || it == "settings.gradle.kts" }) {
            "Missing original Gradle settings digest"
        }
        for ((name, expected) in graph.scripts) {
            val file = resolveUnder(root, name)
            require(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file &&
                    expected.matches(Regex("[0-9a-f]{64}")) && hash(file) == expected) {
                "Gradle build input changed: $name"
            }
        }
        val directories = modules.values.associate { m ->
            require(m.path.matches(projectIdentity) && (m.path == ":") == m.relativeDirectory.isEmpty())
            val dir = resolveUnder(root, m.relativeDirectory, allowEmpty = true)
            require(Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath() == dir &&
                    m.buildScript in graph.scripts && resolveUnder(root, m.buildScript).parent == dir) {
                "Gradle module is not bound to an exact authored build script: ${m.path}"
            }
            m.path to dir
        }
        require(directories.values.toSet().size == directories.size) { "Alias Gradle project directories" }

        val authored = inspection.modules.associateBy { it.directory.toRealPath() }
        require(authored.size == inspection.modules.size) { "Ambiguous static module identities" }
        val active = authored.values.filter { it.loaders.isNotEmpty() && Files.isDirectory(it.directory.resolve("src/main")) }
        require(active.isNotEmpty()) { "No authored loader module observed" }
        val activePaths = active.map { it.directory.toRealPath() }.toSet()
        require(directories.getValue(producerModule) in activePaths && activePaths.all { it in directories.values }) {
            "Selected producer or authored loader module absent from native Gradle graph"
        }

        fun ownedBy(path: Path, owner: String): Boolean =
            directories.filterValues { path.startsWith(it) }.maxByOrNull { it.value.nameCount }?.key == owner
        val dependencies = modules.values.associate { m ->
            val dir = directories.getValue(m.path)
            require(m.sourceSets.map { it.name }.distinct().size == m.sourceSets.size) { "Duplicate source sets" }
            if (dir in activePaths) require(m.sourceSets.any { it.name == "main" && it.javaRoots.isNotEmpty() }) {
                "Observed loader module lacks an authored main Java source set"
            }
            for (archive in m.producedArchives) {
                require(archive.producerModule == m.path &&
                        archive.taskPath.matches(projectTaskIdentity) &&
                        archive.taskPath.substringBeforeLast(':').ifEmpty { ":" } == m.path &&
                        ownedBy(resolveUnder(root, archive.relativeOutput), m.path) &&
                        archive.relativeOutput.endsWith(".jar")) { "Unproved producing archive: ${archive.taskPath}" }
            }
            require(m.producedArchives.toSet().size == m.producedArchives.size &&
                    m.producedArchives.map { it.relativeOutput }.distinct().size == m.producedArchives.size) {
                "Ambiguous Gradle archive outputs"
            }
            val edges = linkedSetOf<String>()
            for (sourceSet in m.sourceSets) {
                require(sourceSet.name.isNotBlank())
                for (sourcePath in sourceSet.javaRoots + sourceSet.resourceRoots) {
                    val relative = resolveUnder(root, sourcePath)
                    require(ownedBy(relative, m.path) && relative != dir &&
                            (!Files.exists(relative) || (relative.toRealPath() == relative && Files.isDirectory(relative)))) {
                        "Source set leaves Gradle module: $sourcePath"
                    }
                }
                require(sourceSet.projectArchives.toSet().size == sourceSet.projectArchives.size) {
                    "Duplicate classpath archive evidence"
                }
                sourceSet.directProjects.forEach { dependency ->
                    val producer = modules[dependency] ?: error("Unknown Gradle project dependency: $dependency")
                    require(sourceSet.projectArchives.any { it.producerModule == dependency && it in producer.producedArchives }) {
                        "Project dependency has no proved producing archive: ${m.path}/${sourceSet.name} -> $dependency"
                    }
                }
                sourceSet.projectArchives.forEach { a ->
                    require(a.producerModule != m.path && a in (modules[a.producerModule]?.producedArchives ?: emptyList())) {
                        "Classpath archive not produced by its claimed Gradle module: ${a.taskPath}"
                    }
                }
                edges.addAll(sourceSet.directProjects)
            }
            m.path to edges
        }
        val visiting = linkedSetOf<String>()
        val complete = linkedSetOf<String>()
        fun visit(path: String) {
            if (path in complete) return
            require(visiting.add(path)) { "Cyclic Gradle project dependencies: ${visiting.joinToString(" -> ")} -> $path" }
            for (dep in dependencies.getValue(path).sorted()) visit(dep)
            visiting.remove(path)
            complete += path
        }
        visit(producerModule)
        require(activePaths.all { p -> complete.any { directories.getValue(it) == p } }) {
            "Native dependency closure does not include every authored loader module"
        }
        // Also check every observed classifier/runtime archive is either direct or genuinely transitive.
        for (consumer in complete) {
            fun reachable(p: String, seen: MutableSet<String>): Set<String> {
                for (dep in dependencies.getValue(p)) if (seen.add(dep)) reachable(dep, seen)
                return seen
            }
            val upstream = reachable(consumer, linkedSetOf())
            require(modules.getValue(consumer).sourceSets.flatMap { it.projectArchives }.all { it.producerModule in upstream }) {
                "Classpath archive lies outside proved dependency closure: $consumer"
            }
        }
        val scopes = complete.map { p -> Scope(modules.getValue(p), directories.getValue(p), dependencies.getValue(p).toSet()) }
        val facts = scopes.mapNotNull { authored[it.directory] }
        val loaders = facts.flatMap { it.loaders }.toSet()
        val versions = facts.flatMap { it.minecraftVersions }.toSet()
        require(loaders.size == 1 && versions.size <= 1) { "Conflicting observed loader/version scope: $loaders/$versions" }
        val source = explicit ?: PlatformCoordinate(loaders.single(),
            versions.singleOrNull() ?: error("Exact original Minecraft version was not proved"))
        require(source.loader in loaders && (versions.isEmpty() || source.minecraft in versions)) {
            "Requested source platform conflicts with observed Gradle module scope"
        }
        return Selection(source, producerModule, scopes)
    }

    private val projectIdentity = Regex(":(?:[A-Za-z0-9_.-]+(?::[A-Za-z0-9_.-]+)*)?")
    private val projectTaskIdentity = Regex("(?:[:][A-Za-z0-9_.-]+)+")
    private fun resolveUnder(root: Path, text: String, allowEmpty: Boolean = false): Path {
        require(text.isNotEmpty() || allowEmpty)
        require('\\' !in text && (text.isEmpty() || text.split('/').none { it.isEmpty() || it == ".." || it == "." })) { "Unsafe Gradle-relative path" }
        val path = Path.of(text)
        require(!path.isAbsolute && root.resolve(path).normalize().startsWith(root))
        val absolute = root.resolve(path).normalize()
        val existing = generateSequence(absolute) { it.parent }.firstOrNull { Files.exists(it, NOFOLLOW_LINKS) }
        require(existing != null && existing.toRealPath() == existing) { "Gradle path crosses a symlink: $text" }
        return absolute
    }
    private fun hash(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                if (count > 0) digest.update(bytes, 0, count)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }
}

package com.modporter.rules.fabric1182toforge1182

import com.modporter.core.pipeline.Change
import com.modporter.registry.SdkPair
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

// The shared report API accepts Path and serializes toString() verbatim.
private data class ReportPath(val relative: Path) : Path by relative {
    override fun toString() = relative.joinToString("/")
}

internal class ProjectPlan(private val root: Path) {
    private var file: Path = root
    val location: Path get() {
        val relative = root.relativize(file)
        if (file == root || relative.any { part -> part.toString().any { it == '\\' || it == ':' || it.isISOControl() } })
            return Path.of(".")
        return if (relative.fileSystem.separator == "/") relative else ReportPath(relative)
    }
    var rule = "layout"
        private set
    val changes = mutableListOf<Change>()
    private val sourcePaths = sortedSetOf<String>()
    val sources: Set<String> get() = sourcePaths
    private val inventory = sortedSetOf<String>()
    private val dataPaths = sortedSetOf<String>()
    private val inputs = linkedMapOf<Path, ReviewedFile>()
    private val outputs = linkedMapOf<Path, String?>()
    private val resources = "src/main/resources/"

    fun inspect(generated: Set<Path> = emptySet()) {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Expected physical project directory" }
        verifyBuildRoot(root)
        for (name in listOf("build.gradle.kts", "settings.gradle.kts", "buildSrc", "build-logic",
            "gradle.lockfile", "libs.versions.toml", "build.gradle.dcl", "settings.gradle.dcl")) {
            file = root.resolve(name)
            require(Files.notExists(file, NOFOLLOW_LINKS)) { "Unsupported build input $name" }
        }
        val seen = mutableSetOf<String>()
        for (name in listOf("gradle", "src")) {
            file = root.resolve(name)
            Files.walk(file).use { paths ->
                for (path in paths.sorted().toList()) {
                    file = path
                    val rel = location.toString()
                    require(rel != ".") { "Non-portable project path" }
                    require(!Files.isSymbolicLink(path) && path.toRealPath() == path && seen.add(rel.lowercase())) {
                        "Link or path alias"
                    }
                    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                        require(!rel.equals(resources + "META-INF", ignoreCase = true) || rel == resources + "META-INF") {
                            "Ambiguous output directory"
                        }
                        continue
                    }
                    require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Non-regular input" }
                    if (path in generated) continue
                    inventory.add(rel)
                    when {
                        rel.startsWith("gradle/") -> require(rel in setOf(
                            "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"
                        )) { "Unsupported Gradle input or version catalog" }
                        rel.startsWith("src/main/java/") && rel.endsWith(".java") -> {
                            require(rel.matches(Regex("""src/main/java/(?:[A-Za-z_$][A-Za-z0-9_$]*/)*(?:[A-Za-z_$][A-Za-z0-9_$]*|package-info)\.java"""))) {
                                "Unsafe Java source path"
                            }
                            sourcePaths.add(rel)
                        }
                        rel.startsWith(resources) -> {
                            val asset = rel.removePrefix(resources).lowercase()
                            if (asset.startsWith("data/") && asset.endsWith(".json")) dataPaths.add(rel)
                            val resourceName = asset.substringAfterLast('/')
                            require(!resourceName.contains("refmap") && !resourceName.contains("accesstransformer") &&
                                !resourceName.contains("coremod") && !resourceName.endsWith(".at") &&
                                !resourceName.matches(Regex("""(?:.*[._-])?mixins?(?:[._-].*)?\.json""")) &&
                                resourceName !in setOf("mods.toml", "neoforge.mods.toml", "quilt.mod.json")) {
                                "Unsupported loader resource"
                            }
                            require(!asset.endsWith(".jar") && !asset.endsWith(".class") &&
                                !asset.endsWith(".accesswidener") && !asset.endsWith(".aw") &&
                                (asset.substringAfterLast('/') != "fabric.mod.json" || rel == resources + "fabric.mod.json") &&
                                !asset.startsWith("meta-inf/") && asset != "pack.mcmeta") {
                                "Unsupported resource or occupied output"
                            }
                        }
                        else -> throw IllegalArgumentException("Unsupported source layout")
                    }
                }
            }
        }
    }

    fun read(path: String, rule: String): String {
        this.rule = rule
        file = projectPath(root, path)
        require(Files.isRegularFile(file, NOFOLLOW_LINKS)) { "Expected a regular input file" }
        return inputs.getOrPut(file) { ReviewedFile.read(file) }.text
    }

    fun inspectData() {
        for (path in dataPaths) FabricMetadata.inspectData(read(path, "metadata"))
    }

    fun generateEntry(path: String, main: String, generate: () -> String) {
        file = projectPath(root, path)
        rule = "entrypoint"
        require(sources.none { it.equals(path, ignoreCase = true) }) { "Generated Forge entry path is occupied" }
        replace(path, generate(), rule, "Fabric main entrypoint", "Dedicated Forge entry for $main")
    }

    fun edit(path: String, text: String?) {
        file = projectPath(root, path)
        require(file !in outputs && (file in inputs || Files.notExists(file, NOFOLLOW_LINKS))) {
            "Duplicate or occupied output"
        }
        require(Files.notExists(file.parent, NOFOLLOW_LINKS) || Files.isDirectory(file.parent, NOFOLLOW_LINKS)) {
            "Output parent is occupied"
        }
        outputs[file] = text
    }

    fun replace(path: String, text: String?, id: String, before: String, after: String) {
        rule = id
        edit(path, text)
        record(id, 1, before, after)
    }

    fun record(id: String, line: Int, before: String, after: String) {
        changes += Change(location, line, "Fabric to Forge 1.18.2 $id", before, after, Confidence.HIGH, "f2f.1182.$id")
    }

    private fun verifyInventory(generated: Set<Path>) {
        val live = ProjectPlan(root)
        live.inspect(generated)
        require(live.inventory == inventory && live.sources == sources && live.dataPaths == dataPaths) { "Java or data JSON inventory changed" }
    }

    fun verify() {
        rule = "layout"
        verifyInventory(emptySet())
        for ((path, original) in inputs) {
            file = path
            require(original.matches(path)) {
                "Source changed during analysis"
            }
        }
        for (path in outputs.keys - inputs.keys) {
            file = path
            require(Files.notExists(path, NOFOLLOW_LINKS)) { "New output collision" }
        }
    }

    // Include helpers and the generated bridge. Never depend on a workstation classpath.
    fun attribute(pair: SdkPair) {
        rule = "scope"
        file = root
        val before = sources.associateWith { inputs.getValue(projectPath(root, it)).text }
        val after = before.toMutableMap()
        for ((path, text) in outputs) {
            if (path.fileName.toString().endsWith(".java")) {
                after[root.relativize(path).joinToString("/")] = requireNotNull(text)
            }
        }
        SdkAttribution.check(before, listOf(pair.source) + pair.sourceClasspath, true)
        SdkAttribution.check(after, listOf(pair.target) + pair.targetClasspath, false)
    }

    fun commit(publication: Publication): List<ReportNote> =
        publication.publish(root, inputs, outputs, ::verify, ::verifyInventory) { file = it }
}

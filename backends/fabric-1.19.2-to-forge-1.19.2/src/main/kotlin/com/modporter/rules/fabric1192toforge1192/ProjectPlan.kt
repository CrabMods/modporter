package com.modporter.rules.fabric1192toforge1192

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.modporter.core.pipeline.Change
import com.modporter.registry.SdkPair
import com.modporter.core.pipeline.Confidence
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

// The engine serializes Path.toString() in both reports. Keep I/O paths private
// and give report values the same slash spelling on Windows and Unix.
private data class ReportPath(val relative: Path) : Path by relative {
    override fun toString() = relative.joinToString("/")
}

internal class ProjectPlan(private val root: Path) {
    private var file: Path = root
    val reportFile: Path get() {
        val relative = if (file == root) Path.of(".") else root.relativize(file)
        return if (relative.fileSystem.separator == "/") relative else ReportPath(relative)
    }
    var rule = "layout"
        private set
    val changes = mutableListOf<Change>()
    val sources = sortedSetOf<String>()
    private val inputs = linkedMapOf<Path, ReviewedFile>()
    private val outputs = linkedMapOf<Path, String?>()
    private val resources = "src/main/resources/"
    private val conditionKeys = setOf("fabric:load_conditions", "conditions", "forge:conditions", "neoforge:conditions")

    private var layout: Set<String>? = null

    fun inspect(added: Set<Path> = emptySet()) {
        rule = "layout"
        file = root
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
                    val rel = root.relativize(path).joinToString("/")
                    file = root
                    require(rel.none { it == '\\' || it == ':' || it.isISOControl() }) { "Unsafe project path" }
                    file = path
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
                    // Only new, individually verified publications may occupy
                    // reserved outputs. Never skip an entire directory tree.
                    if (path in added) continue
                    when {
                        rel.startsWith("gradle/") -> require(rel in setOf(
                            "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"
                        )) { "Unsupported Gradle input or version catalog" }
                        rel.startsWith("src/main/java/") && rel.endsWith(".java") -> {
                            require(rel.matches(Regex("""src/main/java/(?:[A-Za-z_$][A-Za-z0-9_$]*/)*(?:[A-Za-z_$][A-Za-z0-9_$]*|package-info)\.java"""))) {
                                "Unsafe Java source path"
                            }
                            sources.add(rel)
                        }
                        rel.startsWith(resources) -> {
                            val asset = rel.removePrefix(resources).lowercase()
                            val resourceName = asset.substringAfterLast('/')
                            require(!resourceName.contains("refmap") && !resourceName.contains("accesstransformer") &&
                                !resourceName.contains("coremod") && !resourceName.endsWith(".at") &&
                                !resourceName.matches(Regex("""(?:.*[._-])?mixins?(?:[._-].*)?\.json""")) &&
                                resourceName !in setOf("mods.toml", "neoforge.mods.toml", "quilt.mod.json")) {
                                "Unsupported loader resource"
                            }
                            require(!asset.endsWith(".jar") && !asset.endsWith(".class") &&
                                !asset.endsWith(".accesswidener") && !asset.endsWith(".aw") &&
                                (!asset.endsWith("fabric.mod.json") || rel == resources + "fabric.mod.json") &&
                                !asset.endsWith(".mixins.json") && !asset.startsWith("mixins.") &&
                                !asset.startsWith("meta-inf/") && asset != "pack.mcmeta") {
                                "Unsupported resource or occupied output"
                            }
                            if (layout == null && asset.startsWith("data/") && asset.endsWith(".json")) {
                                checkDataResource(read(rel, "layout"))
                            }
                        }
                        else -> throw IllegalArgumentException("Unsupported source layout")
                    }
                }
            }
        }
        val original = layout
        if (original == null) layout = seen else {
            val additions = added.map { root.relativize(it).joinToString("/").lowercase() }
            require(seen == original + additions) { "Source layout changed during analysis" }
        }
    }

    // No loader predicate has a reviewed 1.19.2 mapping on this route. Inspect
    // keys at every depth, including escaped names and keys in array elements.
    private fun checkDataResource(text: String) {
        JsonReader(StringReader(text)).use { reader ->
            val objects = ArrayDeque<MutableSet<String>>()
            while (true) {
                when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        objects.addLast(mutableSetOf())
                    }
                    JsonToken.END_OBJECT -> {
                        reader.endObject()
                        objects.removeLast()
                    }
                    JsonToken.BEGIN_ARRAY -> reader.beginArray()
                    JsonToken.END_ARRAY -> reader.endArray()
                    JsonToken.NAME -> {
                        val key = reader.nextName()
                        require(objects.last().add(key)) { "Duplicate data resource key" }
                        require(key !in conditionKeys && key.substringAfterLast(':') !in setOf("conditions", "load_conditions")) { "Unverified data resource conditions" }
                        if (key == "type" && reader.peek() == JsonToken.STRING) {
                            require(reader.nextString() != "forge:conditional") { "Unverified conditional recipe" }
                        }
                    }
                    JsonToken.END_DOCUMENT -> return
                    else -> reader.skipValue()
                }
            }
        }
    }

    fun read(path: String, rule: String): String {
        this.rule = rule
        file = projectPath(root, path)
        require(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file) { "Expected a regular file" }
        return inputs.getOrPut(file) { ReviewedFile.capture(file) }.text
    }

    fun edit(path: String, text: String?) {
        file = projectPath(root, path)
        require(file !in outputs && (file in inputs ||
            (Files.notExists(file, NOFOLLOW_LINKS) && layout?.contains(path.lowercase()) != true))) {
            "Duplicate or occupied output"
        }
        require(Files.notExists(file.parent, NOFOLLOW_LINKS) || Files.isDirectory(file.parent, NOFOLLOW_LINKS)) {
            "Output parent is occupied"
        }
        outputs[file] = text
    }

    fun replace(path: String, text: String?, id: String, before: String, after: String, createOnly: Boolean = false) {
        rule = id
        file = projectPath(root, path)
        require(!createOnly || file !in inputs) { "Generated output would replace an existing source" }
        edit(path, text)
        record(id, 1, before, after)
    }

    fun record(id: String, line: Int, before: String, after: String) {
        changes += Change(reportFile, line, "Fabric to Forge 1.19.2 $id", before, after, Confidence.HIGH, "f2f.1192.$id")
    }

    fun verify(published: Map<Path, ReviewedFile> = emptyMap(), created: List<Path> = emptyList()) {
        inspect((published.keys - inputs.keys) + created)
        for ((path, original) in inputs) {
            file = path
            (published[path] ?: original).verify(path)
        }
        for (path in outputs.keys - inputs.keys) {
            file = path
            val replacement = published[path]
            if (replacement != null) replacement.verify(path)
            else require(Files.notExists(path, NOFOLLOW_LINKS)) { "New output collision" }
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

    fun commit(transaction: ProjectTransaction = ProjectTransaction()) = transaction.publish(root, inputs, outputs, ::verify)
}

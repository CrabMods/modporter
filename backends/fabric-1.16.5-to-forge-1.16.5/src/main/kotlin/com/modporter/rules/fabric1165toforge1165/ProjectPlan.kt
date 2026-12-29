package com.modporter.rules.fabric1165toforge1165

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

// The engine stores Path and calls toString() in both renderers, including on Windows.
private data class ReportPath(private val relative: Path) : Path by relative {
    override fun toString() = relative.joinToString("/")
}

internal class ProjectPlan(private val root: Path) {
    private var file: Path = root
    val reportFile: Path get() {
        val relative = root.relativize(file)
        if (file == root || relative.any { invalidSegment(it.toString()) }) return Path.of(".")
        return if (relative.fileSystem.separator == "/") relative else ReportPath(relative)
    }

    private fun invalidSegment(name: String) = name.any { it == '\\' || it == ':' || it.isISOControl() }
    var rule = "layout"
        private set
    val changes = mutableListOf<Change>()
    val sources = sortedSetOf<String>()
    private val inputs = linkedMapOf<Path, ReviewedFile>()
    private val outputs = linkedMapOf<Path, String?>()
    private val resources = "src/main/resources/"

    private val layout = sortedSetOf<String>()

    private fun verifyAbsentBuildInputs() {
        for (name in listOf("build.gradle.kts", "settings.gradle.kts", "buildSrc", "build-logic", "gradle.lockfile")) {
            file = root.resolve(name)
            require(Files.notExists(file, NOFOLLOW_LINKS)) { "Unsupported build input $name" }
        }
    }

    fun inspect() {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Expected physical project directory" }
        verifyAbsentBuildInputs()
        val seen = mutableSetOf<String>()
        for (name in listOf("gradle", "src")) {
            file = root.resolve(name)
            Files.walk(file).use { paths ->
                for (path in paths.sorted().toList()) {
                    file = path
                    val rel = root.relativize(path).joinToString("/")
                    require(!invalidSegment(rel)) { "Non-portable project path" }
                    require(!Files.isSymbolicLink(path) && path.toRealPath() == path && seen.add(rel.lowercase())) {
                        "Link or path alias at $rel"
                    }
                    layout.add(rel)
                    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                        require(!rel.equals(resources + "META-INF", ignoreCase = true) || rel == resources + "META-INF") {
                            "Alias of output directory $rel"
                        }
                        continue
                    }
                    require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Non-regular input $rel" }
                    when {
                        rel.startsWith("gradle/") -> require(rel in setOf(
                            "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"
                        )) { "Unsupported Gradle input or version catalog $rel" }
                        rel.startsWith("src/main/java/") && rel.endsWith(".java") -> sources.add(rel)
                        rel.startsWith(resources) -> {
                            val asset = rel.removePrefix(resources).lowercase()
                            require(!asset.endsWith(".jar") && !asset.endsWith(".class") &&
                                !asset.endsWith(".accesswidener") && !asset.endsWith(".aw") &&
                                (!asset.endsWith("fabric.mod.json") || rel == resources + "fabric.mod.json") &&
                                !(asset.contains("mixin") && asset.endsWith(".json")) &&
                                !asset.startsWith("meta-inf/") && asset != "pack.mcmeta") {
                                "Unsupported resource or occupied output $rel"
                            }
                            if (asset.startsWith("data/") && asset.endsWith(".json")) {
                                inspectData(read(rel, "layout"))
                            }
                        }
                        else -> throw IllegalArgumentException("Unsupported source layout $rel")
                    }
                }
            }
        }
    }

    // No cross-loader resource predicate has a reviewed translation on this route.
    // Inspect every object, including array elements, before planning metadata retirement.
    private fun inspectData(text: String) {
        JsonReader(StringReader(text)).use { reader ->
            fun visit(depth: Int, field: String? = null) {
                require(depth <= 128) { "Data JSON nesting exceeds the review limit" }
                when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        val keys = mutableSetOf<String>()
                        while (reader.hasNext()) {
                            val key = reader.nextName()
                            require(keys.add(key)) { "Duplicate data JSON key" }
                            require(key.substringAfterLast(':') !in setOf("conditions", "load_conditions", "condition")) {
                                "Unsupported conditional data JSON"
                            }
                            visit(depth + 1, key)
                        }
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        while (reader.hasNext()) visit(depth + 1)
                        reader.endArray()
                    }
                    JsonToken.STRING -> require(reader.nextString() != "forge:conditional" || field != "type") {
                        "Unsupported Forge conditional resource"
                    }
                    JsonToken.NUMBER, JsonToken.BOOLEAN, JsonToken.NULL -> reader.skipValue()
                    else -> throw IllegalArgumentException("Malformed data JSON")
                }
            }
            visit(0)
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing data JSON" }
        }
    }

    fun read(path: String, rule: String): String {
        this.rule = rule
        file = root.resolve(path)
        require(Files.isRegularFile(file, NOFOLLOW_LINKS)) { "Expected a regular $path" }
        return inputs.getOrPut(file) { ReviewedFile.read(file) }.text()
    }

    fun edit(path: String, text: String?) {
        file = root.resolve(path)
        if (file !in inputs) require(layout.none { it.equals(path, ignoreCase = true) }) {
            "Generated output collides with an existing path"
        }
        require(file !in outputs && (file in inputs || Files.notExists(file, NOFOLLOW_LINKS))) {
            "Duplicate or occupied output $path"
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
        // Source excerpts (including JSON names and Java literals) may themselves contain paths.
        fun excerpt(text: String) = if ('/' in text || '\\' in text) "[path omitted]" else text
        changes += Change(reportFile, line, "Fabric to Forge 1.16.5 $id",
            excerpt(before), excerpt(after), Confidence.HIGH, "f2f.1165.$id")
    }

    fun verify() {
        rule = "layout"
        val current = ProjectPlan(root)
        current.inspect()
        require(layout == current.layout) { "Source tree changed during analysis" }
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

    // Recheck the inventory as well as the files we read. An editor could have
    // added another data resource or recreated the descriptor during publication.
    private fun verifyPublishedLayout(created: List<Path>) {
        val expected = layout.toMutableSet()
        for (dir in created) expected.add(root.relativize(dir).joinToString("/"))
        for ((path, text) in outputs) {
            if (!path.startsWith(root.resolve("src"))) continue
            val rel = root.relativize(path).joinToString("/")
            if (text == null) expected.remove(rel) else expected.add(rel)
        }
        for (name in listOf("gradle", "src")) {
            Files.walk(root.resolve(name)).use { paths ->
                paths.forEach { path ->
                    require(!Files.isSymbolicLink(path) && path.toRealPath() == path &&
                        expected.remove(root.relativize(path).joinToString("/"))) { "Unexpected project input" }
                }
            }
        }
        require(expected.isEmpty()) { "Missing project input" }
        verifyAbsentBuildInputs()
    }

    fun commit(publication: Publication) =
        publication.commit(root, inputs, outputs, ::verify, ::verifyPublishedLayout)
}

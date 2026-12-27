package com.modporter.rules.fabric1165toforge1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal class ProjectPlan(private val root: Path) {
    var file: Path = root
        private set
    var rule = "layout"
        private set
    val changes = mutableListOf<Change>()
    val sources = sortedSetOf<String>()
    private val inputs = linkedMapOf<Path, String>()
    private val outputs = linkedMapOf<Path, String?>()
    private val resources = "src/main/resources/"

    private val layout = sortedSetOf<String>()

    fun inspect() {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Expected physical project directory" }
        for (name in listOf("build.gradle.kts", "settings.gradle.kts", "buildSrc", "build-logic", "gradle.lockfile")) {
            file = root.resolve(name)
            require(Files.notExists(file, NOFOLLOW_LINKS)) { "Unsupported build input $name" }
        }
        val seen = mutableSetOf<String>()
        for (name in listOf("gradle", "src")) {
            Files.walk(root.resolve(name)).use { paths ->
                for (path in paths.sorted().toList()) {
                    file = path
                    val rel = root.relativize(path).joinToString("/")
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
                        }
                        else -> throw IllegalArgumentException("Unsupported source layout $rel")
                    }
                }
            }
        }
    }

    fun read(path: String, rule: String): String {
        this.rule = rule
        file = root.resolve(path)
        require(Files.isRegularFile(file, NOFOLLOW_LINKS)) { "Expected a regular $path" }
        return inputs.getOrPut(file) { Files.readString(file) }
    }

    fun edit(path: String, text: String?) {
        file = root.resolve(path)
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
        changes += Change(file, line, "Fabric to Forge 1.16.5 $id", before, after, Confidence.HIGH, "f2f.1165.$id")
    }

    fun verify() {
        rule = "layout"
        val current = ProjectPlan(root)
        current.inspect()
        require(layout == current.layout) { "Source tree changed during analysis" }
        for ((path, original) in inputs) {
            file = path
            require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.readString(path) == original) {
                "Source changed during analysis"
            }
        }
        for (path in outputs.keys - inputs.keys) {
            file = path
            require(Files.notExists(path, NOFOLLOW_LINKS)) { "New output collision" }
        }
    }

    // No filesystem writes before this point. Stage bytes beside each target,
    // retain originals through publication, then retire fabric.mod.json last.
    // I/O failures are errors, never semantic refusals.
    fun commit() {
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val created = mutableListOf<Path>()
        val published = mutableListOf<Path>()
        try {
            for ((path, text) in outputs) {
                if (Files.notExists(path.parent)) created.add(Files.createDirectory(path.parent))
                if (text != null) {
                    val tmp = Files.createTempFile(path.parent, ".modporter-", ".tmp")
                    staged[path] = tmp
                    Files.writeString(tmp, text)
                }
                if (path in inputs) {
                    val backup = Files.createTempFile(path.parent, ".modporter-", ".bak")
                    backups[path] = backup
                    Files.copy(path, backup, REPLACE_EXISTING, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
                }
            }
            for (path in outputs.keys.sortedBy { outputs[it] == null }) {
                val tmp = staged[path]
                if (tmp == null) Files.delete(path)
                else if (path in inputs) Files.move(tmp, path, ATOMIC_MOVE, REPLACE_EXISTING)
                else Files.move(tmp, path)
                published.add(path)
            }
        } catch (failure: IOException) {
            fun recover(action: () -> Unit) {
                try {
                    action()
                } catch (error: IOException) {
                    failure.addSuppressed(error)
                }
            }
            for (path in published.asReversed()) recover {
                val backup = backups.remove(path)
                if (backup == null) Files.delete(path) else Files.move(backup, path, ATOMIC_MOVE, REPLACE_EXISTING)
            }
            for (tmp in staged.values + backups.values) recover { Files.deleteIfExists(tmp) }
            for (dir in created.asReversed()) recover { Files.delete(dir) }
            throw failure
        }
        backups.values.forEach { Files.delete(it) }
    }
}

package com.modporter.rules.fabric1201toforge1201

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlin.io.path.invariantSeparatorsPathString

internal enum class CommitStep { STAGED, CLAIM, CLAIMED, RETIRE, CLEANUP }

// The report API takes Path but serializes toString(), including on Windows.
private data class ReportPath(private val relative: Path) : Path by relative {
    override fun toString() = relative.invariantSeparatorsPathString
}

internal class ProjectPlan(private val root: Path) {
    var file: Path = root
        private set
    var rule = "layout"
        private set
    val changes = mutableListOf<Change>()
    val sources = sortedSetOf<String>()
    private data class Stamp(val key: Any, val digest: String?)
    private val original = linkedMapOf<Path, Stamp>()
    private val inputs = mutableSetOf<Path>()
    private val outputs = linkedMapOf<Path, String?>()
    private val resources = "src/main/resources/"

    val reportFile: Path get() {
        val relative = if (file == root) Path.of(".") else root.relativize(file)
        return if (relative.fileSystem.separator == "/") relative else ReportPath(relative)
    }

    private fun stamp(path: Path): Stamp {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require((attributes.isDirectory || attributes.isRegularFile) && path.toRealPath() == path) {
            "Expected a physical directory or regular file"
        }
        val key = requireNotNull(attributes.fileKey()) { "Filesystem does not expose file identities" }
        if (attributes.isDirectory) return Stamp(key, null)
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, NOFOLLOW_LINKS).use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return Stamp(key, java.util.HexFormat.of().formatHex(digest.digest()))
    }

    private fun inventory(): Map<Path, Stamp> {
        rule = "layout"
        file = root
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Expected physical project directory" }
        val result = linkedMapOf(root to stamp(root))
        for (name in listOf("build.gradle.kts", "settings.gradle.kts", "buildSrc", "build-logic", "gradle.lockfile")) {
            file = root.resolve(name)
            require(Files.notExists(file, NOFOLLOW_LINKS)) { "Unsupported build input $name" }
        }
        for (name in listOf("build.gradle", "settings.gradle", "gradle.properties")) {
            file = root.resolve(name)
            result[file] = stamp(file)
        }
        val seen = mutableSetOf<String>()
        for (name in listOf("gradle", "src")) {
            file = root.resolve(name)
            Files.walk(file).use { paths ->
                for (path in paths.sorted().toList()) {
                    file = path
                    val rel = root.relativize(path).invariantSeparatorsPathString
                    require('\\' !in rel && seen.add(rel.lowercase())) { "Path alias in project" }
                    result[path] = stamp(path)
                }
            }
        }
        return result
    }

    fun inspect() {
        original.putAll(inventory())
        for ((path, stamp) in original) {
            if (stamp.digest == null || path.parent == root) continue
            file = path
            val rel = reportFile.toString()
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
                        JsonReader(StringReader(read(rel, "layout"))).use { reader ->
                            inspectResource(reader, 0)
                            require(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing resource JSON" }
                        }
                    }
                }
                else -> throw IllegalArgumentException("Unsupported source layout $rel")
            }
        }
    }

    private fun inspectResource(reader: JsonReader, depth: Int) {
        require(depth < 128) { "Resource JSON too deeply nested" }
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) inspectResource(reader, depth + 1)
                reader.endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                val keys = mutableSetOf<String>()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(keys.add(key)) { "Duplicate resource JSON key" }
                    require(key !in setOf("fabric:load_conditions", "conditions", "forge:conditions")) {
                        "Unverified resource predicate $key"
                    }
                    inspectResource(reader, depth + 1)
                }
                reader.endObject()
            }
            JsonToken.STRING, JsonToken.NUMBER, JsonToken.BOOLEAN, JsonToken.NULL -> reader.skipValue()
            else -> throw IllegalArgumentException("Invalid resource JSON")
        }
    }

    fun read(path: String, rule: String): String {
        this.rule = rule
        file = root.resolve(path)
        val expected = requireNotNull(original[file]) { "Input missing from reviewed inventory" }
        require(expected.digest != null && stamp(file) == expected) { "Input changed before review" }
        val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readBytes() }
        require(java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) == expected.digest) {
            "Input changed during review"
        }
        inputs.add(file)
        return bytes.decodeToString(throwOnInvalidSequence = true)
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
        changes += Change(reportFile, line, "Fabric to Forge 1.20.1 $id", before, after, Confidence.HIGH, "f2f.1201.$id")
    }

    fun verify() {
        require(inventory() == original) { "Project inventory changed during analysis" }
        for (path in outputs.keys - inputs) {
            file = path
            require(Files.notExists(path, NOFOLLOW_LINKS)) { "New output collision" }
        }
    }

    // CREATE_DIRECTORY excludes other publishers. The private transaction is outside
    // src/ and gradle/ so scans never need a wildcard exception for staging files.
    fun commit(step: (CommitStep, Path) -> Unit): List<ReportNote> {
        val transaction = Files.createDirectory(root.resolve(".modporter-fabric-to-forge-1201"))
        val staged = linkedMapOf<Path, Path>()
        val stagedStamps = linkedMapOf<Path, Stamp>()
        val backups = linkedMapOf<Path, Path>()
        val created = linkedMapOf<Path, Stamp>()
        val published = linkedMapOf<Path, Stamp>()
        val expected = original.toMutableMap()

        fun verifyParent(path: Path) {
            require(stamp(path.parent) == expected[path.parent]) { "Output parent changed" }
        }

        fun claim(path: Path) {
            step(CommitStep.CLAIM, path)
            verifyParent(path)
            val backup = transaction.resolve("${backups.size}-${path.fileName}.bak")
            // Check the object actually removed from the namespace, not just a prior stat.
            Files.move(path, backup, ATOMIC_MOVE)
            backups[path] = backup
            step(CommitStep.CLAIMED, path)
            require(stamp(backup) == original[path]) { "Reviewed input was replaced or edited" }
        }

        try {
            for ((path, text) in outputs) {
                if (text == null) continue
                val tmp = transaction.resolve("${staged.size}.new")
                Files.writeString(tmp, text, CREATE_NEW)
                staged[path] = tmp
                stagedStamps[path] = stamp(tmp)
            }
            step(CommitStep.STAGED, transaction)
            verify()
            for ((path, tmp) in staged) {
                if (path.parent !in expected) {
                    verifyParent(path.parent)
                    Files.createDirectory(path.parent)
                    val directory = stamp(path.parent)
                    created[path.parent] = directory
                    expected[path.parent] = directory
                }
                verifyParent(path)
                if (path in inputs) claim(path)
                val output = stagedStamps.getValue(path)
                require(stamp(tmp) == output) { "Staged file changed" }
                // Hard-link creation is an atomic no-clobber publication, even if an
                // editor saved after claim. Files.move(ATOMIC_MOVE) can overwrite.
                Files.createLink(path, tmp)
                published[path] = output
                expected[path] = output
            }
            val descriptor = outputs.filterValues { it == null }.keys.single()
            step(CommitStep.RETIRE, descriptor)
            require(inventory() == expected) { "Inventory changed before retirement" }
            claim(descriptor)
            expected.remove(descriptor)
            require(inventory() == expected && backups.all { (path, backup) -> stamp(backup) == original[path] }) {
                "Project changed at retirement"
            }
        } catch (failure: Exception) {
            fun recover(action: () -> Unit) {
                try {
                    action()
                } catch (error: Exception) {
                    failure.addSuppressed(error)
                }
            }
            // Quarantine before inspecting. A concurrent replacement (even byte-identical)
            // belongs to the editor. Put it back without overwriting a newer save.
            for ((path, output) in published.entries.reversed()) recover {
                verifyParent(path)
                val held = transaction.resolve(staged.getValue(path).fileName.toString() + ".held")
                Files.move(path, held, ATOMIC_MOVE)
                if (stamp(held) != output) Files.createLink(path, held)
                Files.delete(held)
            }
            for ((path, backup) in backups.entries.reversed()) recover {
                verifyParent(path)
                Files.createLink(path, backup)
                Files.delete(backup)
            }
            for ((path, tmp) in staged) recover {
                require(stamp(tmp) == stagedStamps[path]) { "Staged file changed" }
                Files.delete(tmp)
            }
            for ((path, directory) in created.entries.reversed()) recover {
                if (stamp(path) == directory) Files.delete(path)
            }
            recover { Files.delete(transaction) }
            throw failure
        }

        // Publication is complete. Cleanup cannot change the reported outcome.
        try {
            for ((path, backup) in backups) {
                step(CommitStep.CLEANUP, backup)
                require(stamp(backup) == original[path]) { "Backup changed" }
                Files.delete(backup)
            }
            for ((path, tmp) in staged) {
                require(stamp(tmp) == stagedStamps[path]) { "Staged file changed" }
                Files.delete(tmp)
            }
            Files.delete(transaction)
        } catch (failure: Exception) {
            return listOf(ReportNote("Cleanup warning",
                "Migration committed. Inspect retained files in ${transaction.fileName} (${failure.javaClass.simpleName})."))
        }
        return emptyList()
    }
}

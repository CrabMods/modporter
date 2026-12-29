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
    companion object {
        private val PREDICATE_KEYS = setOf("fabric:load_conditions", "conditions", "forge:conditions")
        private val ADVANCEMENT_PATH = Regex("""data/[a-z0-9_.-]+/advancements/[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*\.json""")
        private val RESOURCE_LOCATION = Regex("""[a-z0-9_.-]+:[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*""")

        private fun isVanillaAdvancementPath(resourcePath: String): Boolean {
            if (!ADVANCEMENT_PATH.matches(resourcePath)) return false
            return resourcePath.removeSuffix(".json").split('/').none { it == "." || it == ".." }
        }

        private fun isResourceLocation(value: String): Boolean {
            if (!RESOURCE_LOCATION.matches(value)) return false
            val (namespace, path) = value.split(':')
            return namespace != "." && namespace != ".." && path.split('/').none { it == "." || it == ".." }
        }
    }

    var file: Path = root
        private set
    var rule = "layout"
        private set
    val changes = mutableListOf<Change>()
    val sources = sortedSetOf<String>()
    var mixin: String? = null
        private set
    var mixinSources = emptySet<String>()
        private set

    private fun confined(path: String): Path {
        require(path.split('/').none { it.isBlank() || it == ".." || it == "." } &&
            path.none { it == '\\' || it == ':' || it.isISOControl() } && !Path.of(path).isAbsolute)
        return root.resolve(path)
    }

    fun locate(path: String, owner: String) {
        file = confined(path)
        rule = owner
    }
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
        require(result.values.map { it.key }.distinct().size == result.size) { "Aliased project input" }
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
                    if (rel.matches(Regex("""src/main/resources/[a-z0-9_-]+\.mixins\.json"""))) {
                        require(mixin == null) { "Multiple Mixin configurations" }
                        mixin = asset
                        mixinSources = com.modporter.names1201.MixinConfig.sources(read(rel, "layout"))
                        continue
                    }
                    require(!asset.endsWith(".jar") && !asset.endsWith(".class") &&
                        !asset.endsWith(".accesswidener") && !asset.endsWith(".aw") &&
                        (!asset.endsWith("fabric.mod.json") || rel == resources + "fabric.mod.json") &&
                        !(asset.contains("mixin") && asset.endsWith(".json")) &&
                        !asset.startsWith("meta-inf/") && asset != "pack.mcmeta") {
                        "Unsupported resource or occupied output $rel"
                    }
                    if (asset.startsWith("data/") && asset.endsWith(".json")) {
                        val resourcePath = rel.removePrefix(resources)
                        JsonReader(StringReader(read(rel, "layout"))).use { reader ->
                            if (isVanillaAdvancementPath(resourcePath)) {
                                inspectAdvancement(reader)
                            } else {
                                inspectResource(reader, 0)
                            }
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
                    require(key !in PREDICATE_KEYS) {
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

    private fun inspectAdvancement(reader: JsonReader) {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Invalid resource JSON" }
        reader.beginObject()
        val keys = mutableSetOf<String>()
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(keys.add(key)) { "Duplicate resource JSON key" }
            require(key !in PREDICATE_KEYS) { "Unverified resource predicate $key" }
            if (key == "criteria") {
                inspectAdvancementCriteria(reader, 1)
            } else {
                inspectResource(reader, 1)
            }
        }
        reader.endObject()
    }

    private fun inspectAdvancementCriteria(reader: JsonReader, depth: Int) {
        require(depth < 128) { "Resource JSON too deeply nested" }
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Invalid advancement criteria" }
        reader.beginObject()
        val criteria = mutableSetOf<String>()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(name.isNotEmpty()) { "Empty advancement criterion name" }
            require(criteria.add(name)) { "Duplicate resource JSON key" }
            require(name !in PREDICATE_KEYS) { "Unverified resource predicate $name" }
            inspectAdvancementCriterion(reader, depth + 1)
        }
        require(criteria.isNotEmpty()) { "Empty advancement criteria" }
        reader.endObject()
    }

    private fun inspectAdvancementCriterion(reader: JsonReader, depth: Int) {
        require(depth < 128) { "Resource JSON too deeply nested" }
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Invalid advancement criterion" }
        reader.beginObject()
        val keys = mutableSetOf<String>()
        var trigger: String? = null
        var hasConditions = false
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(keys.add(key)) { "Duplicate resource JSON key" }
            require(key != "fabric:load_conditions" && key != "forge:conditions") {
                "Unverified resource predicate $key"
            }
            when (key) {
                "trigger" -> {
                    require(reader.peek() == JsonToken.STRING) { "Invalid advancement trigger" }
                    val id = reader.nextString()
                    require(isResourceLocation(id)) { "Invalid advancement trigger" }
                    trigger = id
                }
                "conditions" -> {
                    hasConditions = true
                    inspectInventoryChangedConditions(reader, depth + 1)
                }
                else -> throw IllegalArgumentException("Unverified advancement criterion key $key")
            }
        }
        reader.endObject()
        require(trigger != null) { "Missing advancement trigger" }
        if (hasConditions) {
            require(trigger == "minecraft:inventory_changed") { "Unverified resource predicate conditions" }
        }
    }

    private fun inspectInventoryChangedConditions(reader: JsonReader, depth: Int) {
        require(depth < 128) { "Resource JSON too deeply nested" }
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Unverified resource predicate conditions" }
        reader.beginObject()
        val keys = mutableSetOf<String>()
        var hasItems = false
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(keys.add(key)) { "Duplicate resource JSON key" }
            require(key !in PREDICATE_KEYS) { "Unverified resource predicate $key" }
            require(key == "items") { "Unverified resource predicate conditions" }
            hasItems = true
            require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Invalid advancement item predicates" }
            reader.beginArray()
            var predicateCount = 0
            while (reader.hasNext()) {
                inspectItemPredicate(reader, depth + 1)
                predicateCount++
            }
            reader.endArray()
            require(predicateCount > 0) { "Empty advancement item predicates" }
        }
        reader.endObject()
        require(hasItems) { "Unverified resource predicate conditions" }
    }

    private fun inspectItemPredicate(reader: JsonReader, depth: Int) {
        require(depth < 128) { "Resource JSON too deeply nested" }
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Invalid advancement item predicate" }
        reader.beginObject()
        val keys = mutableSetOf<String>()
        var hasItems = false
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(keys.add(key)) { "Duplicate resource JSON key" }
            require(key !in PREDICATE_KEYS) { "Unverified resource predicate $key" }
            require(key == "items") { "Unverified advancement item predicate key $key" }
            hasItems = true
            require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Invalid advancement item list" }
            reader.beginArray()
            var itemCount = 0
            while (reader.hasNext()) {
                require(reader.peek() == JsonToken.STRING) { "Invalid advancement item id" }
                require(isResourceLocation(reader.nextString())) { "Invalid advancement item id" }
                itemCount++
            }
            reader.endArray()
            require(itemCount > 0) { "Empty advancement item list" }
        }
        reader.endObject()
        require(hasItems) { "Missing advancement item list" }
    }

    fun read(path: String, rule: String): String {
        this.rule = rule
        file = confined(path)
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
        file = confined(path)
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

    // Reserve the recovery name exclusively. Detach to a fresh sibling without
    // replacement so an editor save racing the claim is inspected before removal.
    private fun claimEntry(path: Path, entry: Path, expected: Stamp, verifyParent: () -> Unit) {
        verifyParent()
        check(stamp(path) == expected) { "File changed before claim" }
        Files.createLink(entry, path)
        verifyParent()
        check(stamp(entry) == expected && Files.isSameFile(entry, path)) { "File changed during claim" }
        val detached = entry.resolveSibling("detach-${java.util.UUID.randomUUID()}")
        Files.move(path, detached)
        verifyParent()
        val actual = stamp(detached)
        if (actual != expected || stamp(entry) != expected || !Files.isSameFile(detached, entry)) {
            // Preserve both names if another save has already taken the destination.
            Files.createLink(path, detached)
            verifyParent()
            check(stamp(path) == actual && stamp(detached) == actual && Files.isSameFile(path, detached))
            Files.delete(detached)
            error("File changed while detaching")
        }
        Files.delete(detached)
    }

    // CREATE_DIRECTORY excludes other publishers. The private transaction is outside
    // src/ and gradle/ so scans never need a wildcard exception for staging files.
    fun commit(step: (CommitStep, Path) -> Unit): List<ReportNote> {
        val transaction = Files.createDirectory(root.resolve(".modporter-fabric-to-forge-1201"))
        val journalStamp = stamp(transaction)
        fun checkJournal() = require(stamp(transaction) == journalStamp) { "Transaction directory replaced" }
        val staged = linkedMapOf<Path, Path>()
        val stagedStamps = linkedMapOf<Path, Stamp>()
        val backups = linkedMapOf<Path, Path>()
        val created = linkedMapOf<Path, Stamp>()
        val published = linkedMapOf<Path, Stamp>()
        val expected = original.toMutableMap()

        fun verifyParent(path: Path) {
            checkJournal()
            require(stamp(path.parent) == expected[path.parent]) { "Output parent changed" }
        }

        fun claim(path: Path) {
            step(CommitStep.CLAIM, path)
            val backup = transaction.resolve("${backups.size}-${path.fileName}.bak")
            claimEntry(path, backup, original.getValue(path)) { verifyParent(path) }
            backups[path] = backup
            step(CommitStep.CLAIMED, path)
            checkJournal()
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
            checkJournal()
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
            fun verifyBackup(path: Path, backup: Path) {
                verifyParent(path)
                require(backup.parent == transaction && stamp(backup) == original.getValue(path)) {
                    "Recovery copy identity or contents changed"
                }
            }
            // A concurrent replacement (even byte-identical) belongs to the editor.
            for ((path, output) in published.entries.reversed()) recover {
                verifyParent(path)
                backups[path]?.let { verifyBackup(path, it) }
                val held = transaction.resolve(staged.getValue(path).fileName.toString() + ".held")
                claimEntry(path, held, output) { verifyParent(path) }
                checkJournal()
                require(stamp(held) == output) { "Quarantined output changed" }
                Files.delete(held)
            }
            for ((path, backup) in backups.entries.reversed()) recover {
                verifyBackup(path, backup)
                Files.createLink(path, backup)
                verifyBackup(path, backup)
                require(stamp(path) == original.getValue(path) && Files.isSameFile(path, backup))
                Files.delete(backup)
            }
            for ((path, tmp) in staged) recover {
                checkJournal()
                require(stamp(tmp) == stagedStamps[path]) { "Staged file changed" }
                Files.delete(tmp)
            }
            for ((path, directory) in created.entries.reversed()) recover {
                if (stamp(path) == directory) Files.delete(path)
            }
            recover { checkJournal(); Files.delete(transaction) }
            throw failure
        }

        // Publication is complete. Cleanup cannot change the reported outcome.
        try {
            for ((path, backup) in backups) {
                step(CommitStep.CLEANUP, backup)
                checkJournal()
                require(stamp(backup) == original[path]) { "Backup changed" }
                Files.delete(backup)
            }
            for ((path, tmp) in staged) {
                checkJournal()
                require(stamp(tmp) == stagedStamps[path]) { "Staged file changed" }
                Files.delete(tmp)
            }
            checkJournal()
            Files.delete(transaction)
        } catch (failure: Exception) {
            return listOf(ReportNote("Cleanup warning",
                "Migration committed. Inspect retained files in ${transaction.fileName} (${failure.javaClass.simpleName})."))
        }
        return emptyList()
    }
}

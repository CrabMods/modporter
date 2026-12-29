package com.modporter.rules.forge1201tofabric1201

import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.HexFormat

internal data class Stamp(val identity: Any, val created: FileTime, val digest: String?)

private fun attributes(path: Path): BasicFileAttributes {
    require(path.toRealPath() == path && !Files.isSymbolicLink(path)) { "Indirect project path" }
    return Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
}

private fun stamp(path: Path, consume: (ByteArray) -> Unit = {}): Stamp {
    val attrs = attributes(path)
    val key = requireNotNull(attrs.fileKey()) { "Cannot establish file identity" }
    if (attrs.isDirectory) return Stamp(key, attrs.creationTime(), null)
    require(attrs.isRegularFile) { "Unexpected project file type" }
    val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
    require(attributes(path).fileKey() == key) { "File changed during inspection" }
    consume(bytes)
    return Stamp(key, attrs.creationTime(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
}

private val required = setOf("settings.gradle", "build.gradle", "gradle.properties", TOML, WRAPPER)
private val ignored = setOf(".git", ".gradle", "build", "out", "run")

internal data class ProjectInventory(val inputs: Map<String, String>, val entries: Map<String, Stamp>, val logo: String?,
                                     val mixinSources: Set<String>) {
    companion object {
        fun inspect(root: Path, journal: Path? = null, retired: Boolean = false): ProjectInventory {
            require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Indirect project root" }
            val read = linkedMapOf<String, String>()
            val entries = linkedMapOf<String, Stamp>()
            var logo: String? = null
            var mixinSources = emptySet<String>()
            val aliases = mutableSetOf<String>()
            Files.walk(root).use { stream ->
                stream.sorted().forEach { path ->
                    val key = root.relativize(path).joinToString("/")
                    if (key.substringBefore('/') in ignored || journal != null && path.startsWith(journal)) return@forEach
                    require(key.none { it == '\\' || it == ':' || it.isISOControl() } && aliases.add(key.lowercase())) { "Ambiguous project path" }
                    entries[key] = stamp(path) { bytes ->
                        val lower = key.lowercase()
                        when {
                            key in required || key.startsWith("src/main/java/") && key.endsWith(".java") ->
                                read[key] = bytes.decodeToString(throwOnInvalidSequence = true)
                            key == "gradle/wrapper/gradle-wrapper.jar" || key == JSON && journal != null -> Unit
                            key.matches(Regex("""src/main/resources/[a-z0-9_-]+\.mixins\.json""")) -> {
                                require(mixinSources.isEmpty()) { "Multiple Mixin configs" }
                                val text = bytes.decodeToString(throwOnInvalidSequence = true)
                                mixinSources = com.modporter.names1201.MixinConfig.sources(text)
                                read[key] = text
                            }
                            lower.contains("mixin") || lower.contains("accesstransformer") ||
                                lower.contains("coremod") || lower.endsWith(".accesswidener") ||
                                lower.endsWith("mods.toml") || lower.endsWith("fabric.mod.json") ||
                                lower.endsWith("quilt.mod.json") || lower.contains("meta-inf/") ||
                                lower.startsWith("buildsrc/") || lower.startsWith("gradle/") ||
                                lower.endsWith(".gradle") || lower.endsWith(".gradle.kts") ||
                                lower.endsWith("/gradle.properties") || lower.endsWith(".jar") ||
                                lower.endsWith(".class") || lower.endsWith(".java") || lower.endsWith(".kt") ||
                                lower.endsWith(".groovy") || lower.endsWith(".scala") ->
                                error("Unsupported module, build logic or loader resource $key")
                            ForgeLogo.path.matches(key) -> {
                                require(logo == null) { "Multiple root PNG resources" }
                                ForgeLogo.verify(bytes)
                                logo = key.substringAfterLast('/')
                            }
                            key.startsWith("src/") -> {
                                require(key == "src/main/resources/pack.mcmeta" ||
                                    key.startsWith("src/main/resources/assets/") || key.startsWith("src/main/resources/data/")) {
                                    "Unclassified source or resource $key"
                                }
                                if (lower.endsWith(".json") || lower.endsWith(".mcmeta")) checkJson(bytes, key)
                            }
                        }
                    }
                }
            }
            require(entries.values.map { it.identity }.distinct().size == entries.size) { "Aliased inputs" }
            require(read.keys.containsAll(if (retired) required - TOML else required)) { "Missing ${required - read.keys}" }
            require(read.keys.any { it.endsWith(".java") }) { "No Java sources" }
            require(journal != null || JSON !in entries) { "Fabric descriptor already exists" }
            return ProjectInventory(read, entries, logo, mixinSources)
        }

        // Count raw keys too: a duplicate ancestor must not hide a conditional subtree in the decoded map.
        private val strings = Regex(""""(?:[^"\\]|\\.)*+"(\s*:)?""")
        private fun checkJson(bytes: ByteArray, key: String) {
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            fun inspectNode(node: JsonElement): Int = when (node) {
                is JsonObject -> {
                    require(node.keys.none { it == "conditions" || it == "fabric:load_conditions" ||
                        it == "forge:conditions" }) { "Unverified resource conditions in $key" }
                    node.size + node.values.sumOf { inspectNode(it) }
                }
                is JsonArray -> node.sumOf { inspectNode(it) }
                else -> 0
            }
            val parsed = try {
                Json.parseToJsonElement(text)
            } catch (_: IllegalArgumentException) {
                error("Invalid JSON resource $key")
            }
            require(inspectNode(parsed) == strings.findAll(text).count { it.groups[1] != null }) {
                "Ambiguous JSON resource $key"
            }
        }
    }
}

/** Claim exclusive recovery links, then publish complete staged files by non-replacing hard link. */
internal class ProjectPublication(
    private val root: Path,
    private val before: ProjectInventory,
    private val beforePublish: (String) -> Unit
) {
    private val backups = linkedMapOf<String, Path>()
    private val installed = linkedMapOf<String, Stamp>()
    private val journal = Files.createTempDirectory(root, ".modporter-")
    private val journalStamp = stamp(journal)

    private fun checkedPath(key: String): Path {
        checkJournal()
        require(key.split('/').none { it.isBlank() || it == "." || it == ".." } &&
            '\\' !in key && ':' !in key && !Path.of(key).isAbsolute)
        val path = root.resolve(key)
        val parent = root.relativize(path.parent).joinToString("/")
        check(stamp(path.parent) == before.entries.getValue(parent)) { "Publication parent changed" }
        return path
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

    private fun claim(key: String, path: Path) {
        val backup = journal.resolve("original-${backups.size}")
        claimEntry(path, backup, before.entries.getValue(key)) { checkedPath(key) }
        backups[key] = backup
        verifyOriginal(key, backup)
    }

    private fun checkJournal() {
        check(stamp(journal) == journalStamp) { "Publication journal changed" }
    }

    private fun verifyOriginal(key: String, backup: Path) {
        checkJournal()
        check(backup.parent == journal && stamp(backup) == before.entries.getValue(key)) {
            "Original identity or contents changed"
        }
    }

    fun publish(writes: Map<String, String>, beforeCleanup: (Path) -> Unit): List<ReportNote> {
        try {
            check(ProjectInventory.inspect(root, journal) == before) { "Inventory changed before staging" }
            for ((key, text) in writes) {
                beforePublish(key)
                val path = checkedPath(key)
                if (key != JSON) claim(key, path)
                val temp = Files.createTempFile(journal, "new-", ".tmp")
                try {
                    Files.writeString(temp, text)
                    val owned = stamp(temp)
                    Files.createLink(path, temp)
                    installed[key] = owned
                } finally {
                    Files.delete(temp)
                }
            }
            beforePublish(TOML)
            val current = ProjectInventory.inspect(root, journal)
            check(current.entries == before.entries + installed) { "Project changed before metadata retirement" }
            claim(TOML, checkedPath(TOML))
            check(ProjectInventory.inspect(root, journal, retired = true).entries == before.entries + installed - TOML &&
                backups.all { (key, path) -> stamp(path) == before.entries[key] }) { "Project changed at retirement" }
        } catch (failure: Exception) {
            val error = IOException("Could not publish Forge to Fabric plan. Check ${journal.fileName} for retained originals.", failure)
            for (key in (backups.keys + installed.keys).reversed()) {
                try {
                    rollback(key)
                } catch (problem: Exception) {
                    error.addSuppressed(problem)
                }
            }
            try {
                checkJournal()
                Files.delete(journal)
            } catch (problem: Exception) {
                error.addSuppressed(problem)
            }
            throw error
        }
        try {
            for ((key, backup) in backups) {
                beforeCleanup(backup)
                verifyOriginal(key, backup)
                Files.delete(backup)
            }
            checkJournal()
            Files.delete(journal)
        } catch (failure: Exception) {
            return listOf(ReportNote("Cleanup warning",
                "Migration committed. Inspect retained files in ${journal.fileName} (${failure.javaClass.simpleName})."))
        }
        return emptyList()
    }

    private fun rollback(key: String) {
        val path = checkedPath(key)
        val original = backups[key]
        if (original != null) verifyOriginal(key, original)
        val owned = installed[key]
        if (owned != null && Files.isRegularFile(path, NOFOLLOW_LINKS) && stamp(path) == owned) {
            val withdrawn = journal.resolve("withdrawn-${installed.keys.indexOf(key)}")
            claimEntry(path, withdrawn, owned) { checkedPath(key) }
            checkJournal()
            check(stamp(withdrawn) == owned)
            Files.delete(withdrawn)
        }
        if (original == null) return
        checkedPath(key)
        verifyOriginal(key, original)
        if (Files.notExists(path, NOFOLLOW_LINKS)) Files.createLink(path, original)
        checkedPath(key)
        verifyOriginal(key, original)
        check(stamp(path) == before.entries.getValue(key) && Files.isSameFile(path, original)) {
            "Destination occupied. Retain ${journal.fileName}/${original.fileName} for recovery"
        }
        Files.delete(original)
    }
}

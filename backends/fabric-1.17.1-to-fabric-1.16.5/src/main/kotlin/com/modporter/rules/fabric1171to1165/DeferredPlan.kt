package com.modporter.rules.fabric1171to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.invariantSeparatorsPathString

internal class DeferredPlan(private val root: Path) {
    var rule = "fabric1171.sdk"
        private set
    var file = Path.of(".")
        private set
    private val original = linkedMapOf<Path, String>()
    private val pending = linkedMapOf<Path, String>()
    val changes = mutableListOf<Change>()

    fun at(category: String, relative: String) {
        rule = "fabric1171.$category"
        file = Path.of(relative)
    }

    fun exists() = Files.exists(root.resolve(file), NOFOLLOW_LINKS)

    fun read(): String = original.getOrPut(file) {
        val path = root.resolve(file)
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
            "Missing, aliased or non-regular input $file"
        }
        Files.readString(path)
    }

    fun inspect(): Map<String, String> {
        at("layout", ".")
        require(root.toRealPath() == root) { "Aliased project root" }
        for (unsupported in listOf("build.gradle.kts", "settings.gradle.kts", "buildSrc", "build-logic", "libs")) {
            require(!Files.exists(root.resolve(unsupported), NOFOLLOW_LINKS)) { "Unsupported build input $unsupported" }
        }
        val sources = sortedMapOf<String, String>()
        for (dir in listOf("src", "gradle")) {
            val base = root.resolve(dir)
            if (!Files.exists(base, NOFOLLOW_LINKS)) continue
            Files.walk(base).use { paths ->
                paths.sorted().forEach { path ->
                    val rel = root.relativize(path).invariantSeparatorsPathString
                    at("layout", rel)
                    require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Aliased project input $rel" }
                    if (Files.isDirectory(path)) return@forEach
                    require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Non-regular project input $rel" }
                    when {
                        rel.startsWith("gradle/") -> require(rel in setOf(
                            "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"
                        )) { "Unsupported Gradle input or version catalog $rel" }
                        rel.startsWith("src/main/java/") && rel.endsWith(".java") -> sources[rel] = read()
                        rel.startsWith("src/main/resources/") -> {
                            val resource = rel.removePrefix("src/main/resources/")
                            require(resource in setOf("fabric.mod.json", "pack.mcmeta") ||
                                resource.endsWith(".png") ||
                                Regex("""assets/[a-z0-9_.-]+/lang/[a-z0-9_]+\.json""").matches(resource)) {
                                "Unverified pack content, integration or Mixin input $rel"
                            }
                        }
                        else -> error("Unsupported source set or language $rel")
                    }
                }
            }
        }
        require(sources.isNotEmpty()) { "No Java sources in src/main/java" }
        return sources
    }

    fun stage(text: String, description: String) {
        val before = read()
        if (before == text) return
        require(pending.putIfAbsent(file, text) == null) { "Conflicting plans for $file" }
        val offset = before.commonPrefixWith(text).length
        val line = before.take(offset).count { it == '\n' } + 1
        fun excerpt(s: String) = s.substring(offset).substringBefore('\n').take(160)
        changes += Change(file, line, description, excerpt(before), excerpt(text), Confidence.HIGH, rule)
    }

    // No file is opened for writing until all semantic checks pass. Prepare sibling
    // copies and retain originals for rollback if a later atomic replacement fails.
    fun commit(install: (Path, Path) -> Unit = { tmp, path ->
        Files.move(tmp, path, ATOMIC_MOVE, REPLACE_EXISTING)
    }) {
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val installed = mutableListOf<Path>()
        val retained = mutableSetOf<Path>()
        fun verify(path: Path, text: String) {
            require(path.toRealPath() == path && Files.readString(path) == text) { "Input changed during planning: $path" }
        }
        try {
            for ((rel, text) in original) verify(root.resolve(rel), text)
            for ((rel, text) in pending) {
                val path = root.resolve(rel)
                val tmp = Files.createTempFile(path.parent, ".modporter-", ".new")
                staged[path] = tmp
                Files.copy(path, tmp, REPLACE_EXISTING, COPY_ATTRIBUTES)
                Files.writeString(tmp, text)
                val backup = Files.createTempFile(path.parent, ".modporter-", ".old")
                backups[path] = backup
                Files.copy(path, backup, REPLACE_EXISTING, COPY_ATTRIBUTES)
            }
            for ((path, tmp) in staged) {
                verify(path, original.getValue(root.relativize(path)))
                install(tmp, path)
                installed.add(path)
            }
        } catch (failure: Exception) {
            for (path in installed.asReversed()) {
                val backup = backups.getValue(path)
                try {
                    Files.move(backup, path, ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (rollback: Exception) {
                    retained.add(backup)
                    failure.addSuppressed(rollback)
                }
            }
            if (retained.isNotEmpty()) {
                val recovery = backups.filterValues { it in retained }
                throw java.io.IOException("Rollback failed. Original file to backup: $recovery", failure)
            }
            throw failure
        } finally {
            for (temp in (staged.values + backups.values) - retained) Files.deleteIfExists(temp)
        }
    }
}

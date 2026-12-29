package com.modporter.rules.fabric1171to1165

import com.modporter.core.pipeline.ProjectFileTransaction
import com.modporter.report.publicPath
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.invariantSeparatorsPathString

// ReportGenerator renders Path.toString() directly, including on Windows. Keep
// the report view separate from the native paths used for every file operation.
private data class ReportPath(val path: Path) : Path by path {
    override fun toString() = path.invariantSeparatorsPathString
}

internal class CleanupFailure(val temp: Path, cause: Exception) :
    IOException("Could not remove temporary file $temp", cause)

internal class RecoveryFailure(val destination: Path, val backup: Path, cause: Exception) :
    IOException("Could not restore $destination from $backup", cause)

private fun replaceFile(source: Path, target: Path) {
    Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING)
}

internal class DeferredPlan(private val root: Path) {
    var rule = "fabric1171.sdk"
        private set
    private var file = Path.of(".")
    val reportFile: Path get() {
        val safe = publicPath(file)
        return if ('\\' in safe.toString()) ReportPath(safe) else safe
    }
    private val transaction = ProjectFileTransaction(root)
    private val original = linkedMapOf<Path, String>()
    private val pending = linkedMapOf<Path, String>()
    val changes = mutableListOf<Change>()

    fun at(category: String, relative: String) {
        rule = "fabric1171.$category"
        file = Path.of(".")
        require(relative == "." || relative.split('/').all { segment ->
            segment.isNotEmpty() && segment != "." && segment != ".." &&
                segment.none { it == '\\' || it == ':' || it.isISOControl() }
        }) { "Unsafe project-relative path" }
        file = Path.of(relative)
    }

    fun exists(): Boolean {
        val path = root.resolve(file)
        transaction.checkPath(path)
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false
        require(Files.exists(path, NOFOLLOW_LINKS)) { "Inaccessible input" }
        return true
    }

    private var inspected: Set<Path>? = null
    private fun inventory(temporary: Set<Path>): Set<Path> {
        transaction.checkPath(root)
        return Files.walk(root).use { paths ->
            paths.filter { it !in temporary }.peek {
                require(!Files.isSymbolicLink(it) && it.toRealPath() == it) { "Indirect project input" }
            }.toList().toSet()
        }
    }

    fun read(): String = original.getOrPut(file) {
        val path = root.resolve(file)
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
            "Missing, aliased or non-regular input $file"
        }
        transaction.read(path)
    }

    fun inspect(): Map<String, String> {
        at("layout", ".")
        require(root.toRealPath() == root) { "Aliased project root" }
        for (unsupported in listOf("build.gradle.kts", "settings.gradle.kts", "buildSrc", "build-logic", "libs")) {
            require(!Files.exists(root.resolve(unsupported), NOFOLLOW_LINKS)) { "Unsupported build input $unsupported" }
        }
        inspected = inventory(emptySet())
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
                                resource.endsWith(".png") || ResourcePass.isLanguageFile(resource)) {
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
        // A single metadata or source line may also contain private, unrelated values.
        fun fingerprint(s: String) = "sha256:" + HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
        changes += Change(reportFile, line, description, fingerprint(before), fingerprint(text), Confidence.HIGH, rule)
    }

    fun commit(
        cleanup: (Path) -> Unit = { Files.deleteIfExists(it) },
        restore: (Path, Path) -> Unit = { backup, path -> Files.createLink(path, backup) },
        install: (Path, Path) -> Unit = ::replaceFile
    ): List<CleanupFailure> {
        val warnings = mutableListOf<CleanupFailure>()
        for ((rel, text) in original) {
            val path = root.resolve(rel)
            transaction.checkPath(path)
            require(Files.readString(path) == text) { "Input changed during planning" }
        }
        transaction.publish(pending.mapKeys { root.resolve(it.key) }, inventory = { temporary ->
            inspected?.let { require(it == inventory(temporary)) { "Project inventory changed" } }
        }, current = { file = root.relativize(it) }, install = install, cleanup = cleanup,
            cleanupFailed = { temp, problem, primary ->
                val warning = CleanupFailure(publicPath(root.relativize(temp)), problem)
                if (primary == null) warnings.add(warning) else primary.addSuppressed(warning)
            },
            recoveryFailed = { path, backup, problem, primary ->
                primary.addSuppressed(RecoveryFailure(publicPath(root.relativize(path)), publicPath(root.relativize(backup)), problem))
            }, restore = restore)
        return warnings
    }
}

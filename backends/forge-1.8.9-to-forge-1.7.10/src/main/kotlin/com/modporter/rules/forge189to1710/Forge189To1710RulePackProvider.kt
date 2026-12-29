package com.modporter.rules.forge189to1710

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes

internal const val ROUTE = "forge-1.8.9-to-forge-1.7.10"
internal const val PACK = "forge189-forge1710"

class Forge189To1710RulePackProvider : RulePackProvider {
    override val id = PACK

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == ROUTE && context.route.from == "forge@1.8.9" &&
            context.route.to == "forge@1.7.10")
        return listOf(BackportPass(requireNotNull(options.sdkPair) { "$ROUTE requires --sdk-lock" }))
    }
}

internal enum class Rule(val description: String) {
    SDK("Verify named Forge SDKs"),
    BUILD("Retarget ForgeGradle and its wrapper"),
    METADATA("Retarget mcmod.info"),
    ASSETS("Check flat legacy resources"),
    JAVA("Check Java ownership and supported uses"),
    MOD("Retarget FML mod declaration"),
    KEY_INPUT("Route an isolated key listener to the FML game event bus"),
    POSITION("Expand integer World coordinates"),
    STATE("Lower a proven block and metadata pair"),
    DIRECTION("Lower a shared direction and its offsets");

    val id = "$PACK-${name.lowercase()}"
}

internal data class Edit(val rule: Rule, val line: Int, val before: String, val after: String)
internal data class Rewrite(val text: String, val edits: List<Edit> = emptyList())
internal class Unsupported(val rule: Rule, val line: Int, val reason: String, cause: Throwable? = null) :
    IllegalArgumentException(reason, cause)

// Only explicit rule diagnostics can cross the report boundary. Never serialize a library exception.
internal class InvalidInput(val reason: String) : IllegalArgumentException(reason)

internal inline fun requireInput(valid: Boolean, reason: () -> String) {
    if (!valid) throw InvalidInput(reason())
}

/** All transformations share the same decision. The host may continue after a failed Pass. */
internal class BackportPass(
    private val sdk: SdkPair,
    private val beforeInstall: (Path) -> Unit = {},
) : Pass {
    override val name = "Forge 1.8.9 to 1.7.10 backport"
    override val order = 100
    override val migratesBuildRoot = true
    override val registeredRuleIds = Rule.values().map { it.id }.toSet()
    override fun analyze(projectDir: Path) = plan(projectDir, false)
    override fun apply(projectDir: Path) = plan(projectDir, true)

    private class Write(val file: Path, val rule: Rule, val original: Snapshot, val replacement: String)

    private fun plan(root: Path, apply: Boolean): PassResult {
        val writes = mutableListOf<Write>()
        val changes = mutableListOf<Change>()
        var relative = Path.of(".")
        var rule = Rule.SDK
        try {
            SdkSurface.verify(sdk)
            rule = Rule.BUILD
            requireInput(Files.isDirectory(root) && !Files.isSymbolicLink(root)) { "Expected a real project directory" }
            val files = Files.walk(root).use { paths ->
                paths.sorted().filter { file ->
                    requireInput(!Files.isSymbolicLink(file)) { "Symlink in project: ${root.relativize(file)}" }
                    !Files.isDirectory(file)
                }.toList()
            }
            requireInput(root.resolve("build.gradle") in files) { "Missing root build.gradle" }
            var expandsMetadata = false
            for (file in files) {
                relative = root.relativize(file)
                val path = relative.joinToString("/")
                val base = file.fileName.toString()
                requireInput(Files.isRegularFile(file)) { "Non-regular input" }
                fun transform(owner: Rule, rewrite: (String) -> Rewrite) {
                    rule = owner
                    val original = Snapshot.capture(file)
                    val input = original.bytes.decodeToString(throwOnInvalidSequence = true)
                    val output = rewrite(input)
                    if (input == output.text) return
                    requireInput(output.edits.isNotEmpty()) { "Unreported edit" }
                    writes += Write(file, owner, original, output.text)
                    changes += output.edits.map {
                        Change(relative, it.line, it.rule.description, it.before, it.after, Confidence.HIGH, it.rule.id)
                    }
                }
                rule = Rule.BUILD
                when {
                    path == "build.gradle" -> transform(Rule.BUILD) {
                        val build = LegacyBuild.inspect(it)
                        expandsMetadata = build.expandsMetadata
                        build.rewrite
                    }
                    path == "settings.gradle" -> transform(Rule.BUILD, LegacyBuild::settings)
                    path == "gradle/wrapper/gradle-wrapper.properties" -> transform(Rule.BUILD, LegacyBuild::wrapper)
                    path == "gradle.properties" -> transform(Rule.BUILD, LegacyBuild::properties)
                    base.endsWith(".gradle") || base.endsWith(".gradle.kts") ||
                        base == "gradle-wrapper.properties" || base == "gradle.properties" ||
                        path.startsWith("buildSrc/") -> throw InvalidInput("Unsupported build script or multi-project layout")
                    path.startsWith("src/main/resources/") -> {
                        rule = Rule.ASSETS
                        LegacyResources.checkPath(path.removePrefix("src/main/resources/"))
                        if (base == "mcmod.info") transform(Rule.METADATA) {
                            LegacyResources.metadata(it, expandsMetadata)
                        }
                        if (base == "pack.mcmeta") transform(Rule.ASSETS, LegacyResources::pack)
                    }
                    path.startsWith("src/main/java/") && base.endsWith(".java") ->
                        transform(Rule.JAVA) { source ->
                            val result = JavaBackport.rewrite(source)
                            if (result.edits.any { it.rule == Rule.KEY_INPUT }) {
                                rule = Rule.SDK
                                SdkSurface.verifyKeyInput(sdk)
                                if (result.edits.any { "SideOnly" in it.after || "fontRenderer" in it.after || "TickEvent" in it.after || "ClientRegistry" in it.after }) {
                                    SdkSurface.verifyClientListener(sdk)
                                }
                                rule = Rule.JAVA
                            }
                            result
                        }
                    base == "mcmod.info" || path.startsWith("src/") || base.endsWith(".java") ||
                        base.endsWith(".scala") || base.endsWith(".kt") || base.endsWith(".groovy") ->
                        throw InvalidInput("Unsupported source or resource layout")
                }
            }
            // Do not let a stale plan overwrite a concurrent edit.
            for (write in writes) {
                relative = root.relativize(write.file)
                rule = write.rule
                requireInput(write.original.matches(write.file)) {
                    "Input changed during planning"
                }
            }
        } catch (e: Exception) {
            val unsupported = e as? Unsupported
            val reason = when (e) {
                is Unsupported -> e.reason
                is IOException, is UncheckedIOException, is SecurityException -> "Cannot read project input"
                is InvalidInput -> e.reason
                else -> "Failed to validate ${rule.name.lowercase()} input"
            }
            val refusal = RuleRefusal((unsupported?.rule ?: rule).id, relative, unsupported?.line ?: 1, reason)
            return PassResult(name, emptyList(), refusals = listOf(refusal), registeredRuleIds = registeredRuleIds)
        }
        if (apply && writes.isNotEmpty()) publish(root, writes)
        return PassResult(name, changes, registeredRuleIds = registeredRuleIds)
    }

    private fun publish(root: Path, writes: List<Write>) {
        val journal = PublicationJournal(root)
        val originals = linkedMapOf<Write, Path>()
        val installed = mutableMapOf<Write, Snapshot>()
        var failure: IOException? = null
        var retain = false
        try {
            val staged = writes.mapIndexed { index, write -> journal.stage(index, write.replacement) }
            journal.probe(staged.first())
            for ((index, write) in writes.withIndex()) {
                val path = write.file
                beforeInstall(path)
                originals[write] = journal.capture(path, "original-$index", write.original)
                val expected = journal.install(path, staged[index])
                installed[write] = expected
                check(expected.matches(path)) { "Replacement changed during installation" }
            }
            for ((write, backup) in originals) {
                journal.verify(backup)
                check(installed.getValue(write).matches(write.file)) { "Project changed during publication" }
            }
            journal.verify()
        } catch (cause: Exception) {
            val error = IOException("Could not publish Forge backport", cause)
            failure = error
            for ((index, entry) in originals.entries.reversed().withIndex()) {
                val (write, backup) = entry
                val path = write.file
                try {
                    journal.verify(backup)
                    val ours = installed[write]
                    if (ours != null) journal.capture(path, "withdrawn-$index", ours)
                    check(journal.install(path, backup).matches(path))
                } catch (rollback: Exception) {
                    retain = true
                    error.addSuppressed(IOException("Rollback conflict, preserved recovery files in ${journal.dir}", rollback))
                }
            }
            throw error
        } finally {
            if (!retain) {
                try {
                    journal.cleanup()
                } catch (cleanup: Exception) {
                    val primary = failure ?: throw IOException("Published but could not clean journal ${journal.dir}", cleanup)
                    primary.addSuppressed(cleanup)
                }
            }
        }
    }
}

internal class Snapshot(val key: Any, val bytes: ByteArray) {
    fun matches(path: Path): Boolean {
        val current = capture(path)
        return current.key == key && bytes.contentEquals(current.bytes)
    }

    companion object {
        fun capture(path: Path): Snapshot {
            fun identity(): Any {
                val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                requireInput(attrs.isRegularFile && path.toRealPath() == path.toAbsolutePath().normalize()) {
                    "Indirect or non-regular project input"
                }
                return attrs.fileKey() ?: throw IOException("Cannot verify file identity")
            }
            val key = identity()
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
            requireInput(identity() == key) { "Project input changed while reading" }
            return Snapshot(key, bytes)
        }
    }
}

// A pathname is not proof of ownership. Check the directory key and the exact
// occupant before each use, including when unwinding a partially published plan.
internal class PublicationJournal(root: Path) {
    val dir: Path = Files.createTempDirectory(root, ".modporter-")
    private val key = directoryKey(dir)
    private val preimages = mutableMapOf<Path, Path>()
    private val owned = linkedMapOf<Path, Snapshot>()
    var retain = false
        private set

    private fun directoryKey(dir: Path): Any {
        val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attrs.isDirectory && dir.toRealPath() == dir.toAbsolutePath().normalize())
        return checkNotNull(attrs.fileKey()) { "Cannot verify journal identity" }
    }

    fun verify() {
        check(directoryKey(dir) == key) { "Publication journal replaced" }
    }

    fun verify(path: Path) {
        verify()
        check(path.parent == dir && owned.getValue(path).matches(path)) { "Journal occupant changed" }
        preimages[path]?.let { copy ->
            check(owned.getValue(copy).matches(copy)) { "Recovery preimage changed" }
        }
        verify()
    }

    fun stage(index: Int, text: String): Path = create("new-$index", text.toByteArray())

    private fun create(name: String, bytes: ByteArray): Path {
        verify()
        val path = dir.resolve(name)
        Files.newOutputStream(path, java.nio.file.StandardOpenOption.CREATE_NEW).use { output ->
            verify()
            val created = Snapshot.capture(path)
            output.write(bytes)
            output.flush()
            verify()
            val expected = Snapshot.capture(path)
            check(created.key == expected.key && expected.bytes.contentEquals(bytes)) { "Staged output changed" }
            owned[path] = expected
        }
        return path
    }

    fun probe(source: Path) {
        val probe = dir.resolve("probe")
        verify(source)
        Files.createLink(probe, source)
        owned[probe] = owned.getValue(source)
        verify(probe)
    }

    fun install(path: Path, source: Path): Snapshot {
        checkParent(path)
        verify(source)
        Files.createLink(path, source)
        return owned.getValue(source)
    }

    private fun checkParent(path: Path) {
        val parent = path.toAbsolutePath().normalize().parent
        check(parent.toRealPath() == parent) { "Project parent changed" }
    }

    // Move the actual occupant directly to its final name. Never reserve an
    // empty scratch inode that rename could subsequently overwrite.
    fun capture(path: Path, name: String, expected: Snapshot): Path {
        checkParent(path)
        verify()
        check(expected.matches(path)) { "Project occupant changed" }
        val backup = dir.resolve(name)
        if (name.startsWith("original-")) {
            // A writer may still hold the original open. Save the reviewed bytes
            // on a distinct inode before taking it out of the project.
            val copy = create("preimage-$name", expected.bytes)
            check(owned.getValue(copy).key != expected.key)
            preimages[backup] = copy
        }
        checkParent(path)
        check(expected.matches(path)) { "Project occupant changed" }
        verify()
        ExclusiveMove.move(path, backup)
        owned[backup] = expected
        try {
            verify(backup)
        } catch (changed: Exception) {
            retain = true
            throw IOException("Capture conflict, preserved recovery files in $dir", changed)
        }
        return backup
    }

    private fun inventory(directory: Path) {
        check(directoryKey(directory) == key) { "Publication journal replaced" }
        Files.newDirectoryStream(directory).use { entries ->
            check(entries.map { it.fileName }.toSet() == owned.keys.map { it.fileName }.toSet()) {
                "Unexpected journal entries"
            }
        }
        for ((path, expected) in owned) {
            check(expected.matches(directory.resolve(path.fileName))) { "Journal occupant changed" }
        }
        check(directoryKey(directory) == key)
    }

    fun cleanup(beforeDetach: () -> Unit = {}) {
        if (retain) return
        inventory(dir)
        // A writer may still have an open handle to the original directory.
        // Isolate retirement in a fresh private directory, never that handle's
        // namespace. Check the actual occupants after each exclusive transfer.
        val vault = Files.createTempDirectory(dir.parent, ".modporter-retired-")
        val vaultKey = directoryKey(vault)
        val detached = vault.resolve("journal")
        fun verifyVault() = check(directoryKey(vault) == vaultKey) { "Retirement directory changed" }
        var moved = false
        try {
            beforeDetach()
            verifyVault()
            ExclusiveMove.move(dir, detached)
            moved = true
            inventory(detached)
            Files.newDirectoryStream(vault).use { stream ->
                verifyVault()
                if (stream is java.nio.file.SecureDirectoryStream<Path>) {
                    check(stream.getFileAttributeView(java.nio.file.attribute.BasicFileAttributeView::class.java)
                        .readAttributes().fileKey() == vaultKey)
                }
                // A backup modified through an open descriptor must not cost
                // us the separately written recovery bytes.
                for (path in owned.keys.sortedBy { it in preimages.values }) {
                    val source = detached.resolve(path.fileName)
                    val tomb = vault.resolve(java.util.UUID.randomUUID().toString())
                    verifyVault()
                    check(directoryKey(detached) == key)
                    ExclusiveMove.move(source, tomb)
                    try {
                        verifyVault()
                        check(owned.getValue(path).matches(tomb)) { "Journal occupant changed" }
                        if (stream is java.nio.file.SecureDirectoryStream<Path>) stream.deleteFile(tomb.fileName)
                        else Files.delete(tomb)
                    } catch (changed: Exception) {
                        try {
                            verifyVault()
                            check(directoryKey(detached) == key)
                            ExclusiveMove.move(tomb, source)
                        } catch (conflict: Exception) {
                            changed.addSuppressed(IOException("Inspect retained occupant $tomb", conflict))
                        }
                        throw changed
                    }
                }
                verifyVault()
                check(directoryKey(detached) == key)
                if (stream is java.nio.file.SecureDirectoryStream<Path>) stream.deleteDirectory(detached.fileName)
                else Files.delete(detached)
                moved = false
            }
            verifyVault()
            Files.delete(vault)
        } catch (problem: Exception) {
            try {
                verifyVault()
                if (moved) ExclusiveMove.move(detached, dir)
                Files.delete(vault)
            } catch (restore: Exception) {
                problem.addSuppressed(IOException("Inspect detached journal $vault", restore))
            }
            throw problem
        }
    }
}

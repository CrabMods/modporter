package com.modporter.rules.forge1192tofabric1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

class ForgeToFabric1192RulePackProvider : RulePackProvider {
    override val id = "forge1192-fabric1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.allowExperimental && context.route.id == "forge-1.19.2-to-fabric-1.19.2" &&
            context.source.platform == "forge@1.19.2" && context.target.platform == "fabric@1.19.2")
        return listOf(ForgeToFabricPass(context, options.sdkPair))
    }
}

internal const val TOML = "src/main/resources/META-INF/mods.toml"
internal const val JSON = "src/main/resources/fabric.mod.json"
internal const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
internal const val GRADLE = "forge1192-fabric1192.gradle"
internal const val METADATA = "forge1192-fabric1192.metadata"
internal const val LAYOUT = "forge1192-fabric1192.layout"
internal const val SDK = "forge1192-fabric1192.sdk"

/** One invocation owns the entire plan. No shared preview state or independently flushing subpass. */
internal class ForgeToFabricPass(
    private val context: MigrationContext,
    private val sdk: SdkPair?,
    private val unlink: (Path) -> Unit = { Files.delete(it) }
) : Pass {
    override val name = "Forge 1.19.2 to Fabric 1.19.2 (PROTOCOL_V1)"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(LAYOUT, SDK, GRADLE, METADATA) + JavaMigration.RULES

    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun execute(dir: Path, write: Boolean): PassResult {
        val root = dir.toAbsolutePath().normalize()
        var rule = LAYOUT
        var file = "."
        fun refused(reason: String, line: Int = 1) = PassResult(name, emptyList(),
            refusals = listOf(RuleRefusal(rule, reportPath(file), line, reason)), registeredRuleIds = registeredRuleIds)

        val before: Map<String, String>
        val writes = linkedMapOf<String, String?>()
        val changes = mutableListOf<Change>()
        val matches: List<String>
        fun record(path: String, line: Int, owner: String, from: String, to: String) {
            changes += Change(reportPath(path), line, "Convert [$owner]", from, to, Confidence.MEDIUM, owner)
        }
        try {
            before = inspect(root) { file = it }
            rule = GRADLE
            file = "build.gradle"
            val build = ForgeGradlePass.plan(before, context) { file = it }
            build.files.forEach { (path, text) ->
                writes[path] = text
                record(path, 1, GRADLE, before.getValue(path), text)
            }
            rule = METADATA
            file = TOML
            val metadata = ForgeMetadataPass.parse(before.getValue(TOML), build)
            rule = SDK
            file = "."
            val pair = requireNotNull(sdk) { "Missing locked Forge and Yarn Fabric SDK pair" }
            file = "src/main/java"
            rule = JavaMigration.SCOPE
            val sources = before.filterKeys { it.endsWith(".java") }
            val result = JavaMigration.migrate(sources, build.id,
                listOf(pair.source) + pair.sourceClasspath, listOf(pair.target) + pair.targetClasspath)
            matches = listOf(GRADLE) + result.matches() + METADATA
            result.sources().forEach { (path, text) ->
                if (text != before[path]) writes[path] = text
            }
            result.edits().forEach { record(it.path(), it.line(), it.rule(), it.before(), it.after()) }
            rule = METADATA
            file = JSON
            val descriptor = ForgeMetadataPass.render(metadata, result.main(), result.client())
            writes[JSON] = descriptor
            writes[TOML] = null
            record(JSON, 1, METADATA, "", descriptor)
            record(TOML, 1, METADATA, before.getValue(TOML), "")
            rule = LAYOUT
            file = "."
            val current = inspect(root) { file = it }
            file = "."
            require(current == before) { "Project changed while planning migration" }
        } catch (e: JavaMigration.Refusal) {
            rule = e.rule
            file = e.path
            return refused(e.message!!, e.line)
        } catch (e: Exception) {
            // Host exceptions (including file-manager and stream errors) can contain absolute paths.
            val reason = when {
                rule == JavaMigration.SCOPE -> "Could not attribute Java against the locked SDKs"
                e is IOException || e is java.io.UncheckedIOException -> "Could not read project input"
                e is IllegalArgumentException || e is IllegalStateException || e is NoSuchElementException -> e.message
                else -> null
            }
            val safe = reason?.takeIf { it.isNotBlank() && it.none { ch -> ch in "/\\\r\n" } }
            return refused(safe ?: "Cannot verify project input")
        }
        // Publication failures propagate after rollback. Cleanup after commit is a separate diagnostic.
        val notes = if (write) publish(root, before, writes) else emptyList()
        return PassResult(name, changes, notes = notes, acceptedMatches = matches, registeredRuleIds = registeredRuleIds)
    }

    // Both shared serializers call Path.toString(). Keep logical locations slash-separated on Windows too.
    private data class SlashPath(val relative: Path) : Path by relative {
        override fun toString() = relative.joinToString("/")
    }

    private fun reportPath(key: String): Path {
        val relative = Path.of(key)
        require(!relative.isAbsolute && relative.none { it.toString() == ".." })
        return if (relative.fileSystem.separator == "/") relative else SlashPath(relative)
    }

    private fun inspect(root: Path, checking: (String) -> Unit): Map<String, String> {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Indirect project root" }
        val read = mutableMapOf<String, String>()
        val required = setOf("settings.gradle", "build.gradle", "gradle.properties", TOML, WRAPPER)
        val sourcePath = Regex("""src/main/java/(?:[A-Za-z_$][A-Za-z0-9_$]*/)+[A-Za-z_$][A-Za-z0-9_$]*\.java""")
        Files.walk(root).use { stream ->
            stream.sorted().forEach { path ->
                val key = root.relativize(path).joinToString("/")
                if (key.substringBefore('/') in setOf(".git", ".gradle", "build", "out", "run")) return@forEach
                checking(key.ifEmpty { "." })
                require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Indirect path" }
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected file" }
                val lower = key.lowercase()
                val java = key.startsWith("src/main/java/") && key.endsWith(".java")
                require(!java || key.matches(sourcePath)) {
                    "Unproven source path"
                }
                when {
                    key in required || java -> read[key] = Files.readString(path)
                    key == "gradle/wrapper/gradle-wrapper.jar" -> Unit
                    lower.contains("mixin") || lower.contains("accesstransformer") ||
                        lower.contains("coremod") || lower.endsWith(".accesswidener") ||
                        lower.endsWith("mods.toml") || lower.endsWith("fabric.mod.json") ||
                        lower.endsWith("quilt.mod.json") || lower.contains("meta-inf/") ||
                        lower.startsWith("buildsrc/") || lower.startsWith("gradle/") ||
                        lower.endsWith(".gradle.dcl") || lower.endsWith(".kts") ||
                        lower.endsWith(".gradle") ||
                        lower.endsWith("/gradle.properties") || lower.endsWith(".jar") ||
                        lower.endsWith(".class") || lower.endsWith(".java") || lower.endsWith(".kt") ||
                        lower.endsWith(".groovy") || lower.endsWith(".scala") ->
                        error("Unsupported module, build logic or loader resource")
                    (key.startsWith("src/main/resources/data/") || key.startsWith("src/main/resources/assets/")) &&
                        lower.endsWith(".json") -> {
                        val text = Files.readString(path)
                        ResourceConditions.verify(key, text)
                        read[key] = text
                    }
                    key.startsWith("src/") -> require(key == "src/main/resources/pack.mcmeta" ||
                        key.startsWith("src/main/resources/assets/") || key.startsWith("src/main/resources/data/")) {
                        "Unclassified source or resource"
                    }
                }
            }
        }
        checking(".")
        for (key in required) {
            if (key !in read) {
                checking(key)
                error("Missing required project input")
            }
        }
        require(read.keys.any { it.endsWith(".java") }) { "No Java sources" }
        require(Files.notExists(root.resolve(JSON), NOFOLLOW_LINKS)) { "Fabric descriptor already exists" }
        return read
    }

    /**
     * Publish only a fully admitted project. Stage all new bytes beside their destinations first.
     * Link the new descriptor without clobbering an intervening writer. Retire the parsed TOML last.
     * An I/O error propagates after reverse-order restoration, never as a successful partial port.
     */
    private fun publish(root: Path, before: Map<String, String>, edits: Map<String, String?>): List<ReportNote> {
        val staged = linkedMapOf<String, Path>()
        val pending = linkedSetOf<Path>()
        val notes = mutableListOf<ReportNote>()
        var publicationError: IOException? = null
        val applied = mutableListOf<String>()
        fun stage(key: String, text: String): Path {
            val temp = Files.createTempFile(root.resolve(key).parent, ".modporter-", ".tmp")
            pending.add(temp)
            return Files.writeString(temp, text)
        }
        fun unchanged(key: String): Boolean {
            val file = root.resolve(key)
            return Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file &&
                Files.readString(file) == before.getValue(key)
        }
        try {
            for ((key, text) in edits) {
                if (text != null) staged[key] = stage(key, text)
            }
            for ((key, temp) in staged) {
                val file = root.resolve(key)
                if (key == JSON) {
                    Files.createLink(file, temp)
                } else {
                    check(unchanged(key)) { "Input changed during publication: $key" }
                    Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
                    pending.remove(temp)
                }
                applied.add(key)
            }
            check(unchanged(TOML)) { "Descriptor changed during publication" }
            unlink(root.resolve(TOML)) // Commit point. No fallible publication operations follow.
        } catch (failure: Exception) {
            applied.asReversed().forEach { key ->
                try {
                    val file = root.resolve(key)
                    check(Files.readString(file) == edits.getValue(key)) { "Concurrent change during rollback: $key" }
                    if (key == JSON) {
                        check(Files.isSameFile(file, staged.getValue(key)))
                        Files.delete(file)
                    } else {
                        val restore = stage(key, before.getValue(key))
                        Files.move(restore, file, ATOMIC_MOVE, REPLACE_EXISTING)
                        pending.remove(restore)
                    }
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                }
            }
            publicationError = IOException("Could not publish Forge to Fabric plan", failure)
            throw publicationError
        } finally {
            for (temp in pending) {
                try {
                    unlink(temp)
                } catch (cleanup: Exception) {
                    val error = publicationError
                    if (error != null) error.addSuppressed(cleanup)
                    else notes += ReportNote("Publication cleanup",
                        "Migration committed. Could not remove staging link " + root.relativize(temp).joinToString("/"))
                }
            }
        }
        return notes
    }
}

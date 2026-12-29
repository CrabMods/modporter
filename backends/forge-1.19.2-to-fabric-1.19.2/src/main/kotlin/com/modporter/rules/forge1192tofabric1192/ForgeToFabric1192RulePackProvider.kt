package com.modporter.rules.forge1192tofabric1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

class ForgeToFabric1192RulePackProvider : RulePackProvider {
    override val id = "forge1192-fabric1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.allowExperimental && context.route.id == "forge-1.19.2-to-fabric-1.19.2" &&
            context.source.platform == "forge@1.19.2" && context.target.platform == "fabric@1.19.2" &&
            context.source == PlatformProfiles.get(context.route.source) &&
            context.target == PlatformProfiles.get(context.route.target))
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
    private val beforeMove: (Path) -> Unit = {},
    private val beforeLink: (Path) -> Unit = {},
    private val unlink: (Path) -> Unit = {}
) : Pass {
    // Capture physical identities as soon as the resolved pair reaches this route.
    private val binding = sdk?.let {
        try { LockedSdk(it, context.route.id) } catch (_: Exception) { null }
    }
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

        val reviewed: ProjectInputs
        val writes = linkedMapOf<String, String>()
        val changes = mutableListOf<Change>()
        val matches: List<String>
        fun record(path: String, line: Int, owner: String, from: String, to: String) {
            changes += Change(reportPath(path), line, "Convert [$owner]", from, to, Confidence.MEDIUM, owner)
        }
        try {
            require(dir.none { it.toString() == ".." }) { "Project root contains traversal" }
            reviewed = inspect(root) { file = it }
            val before = reviewed.text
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
            requireNotNull(sdk) { "Missing locked Forge and Yarn Fabric SDK pair" }
            file = "src/main/java"
            rule = JavaMigration.SCOPE
            val sources = before.filterKeys { it.endsWith(".java") }
            val result = JavaMigration.migrate(sources, build.id, requireNotNull(binding) { "Cannot bind SDK lock" })
            matches = listOf(GRADLE) + result.matches() + METADATA
            result.sources().forEach { (path, text) ->
                if (text != before[path]) writes[path] = text
            }
            result.edits().forEach { record(it.path(), it.line(), it.rule(), it.before(), it.after()) }
            rule = METADATA
            file = JSON
            val descriptor = ForgeMetadataPass.render(metadata, result.main(), result.client())
            writes[JSON] = descriptor
            record(JSON, 1, METADATA, "", descriptor)
            record(TOML, 1, METADATA, before.getValue(TOML), "")
            rule = LAYOUT
            file = "."
            val current = inspect(root) { file = it }
            file = "."
            require(current.images == reviewed.images) { "Project changed while planning migration" }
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
        // Only a fully recovered conflict can be reported as a zero-change refusal.
        val notes = try {
            if (write) ProjectPublication(root, reviewed.images, beforeMove, beforeLink, unlink, { journal ->
                inspect(root, journal) { file = it }
            }).publish(writes)
            else emptyList()
        } catch (conflict: PublicationConflict) {
            file = conflict.key
            return refused("Project changed during publication")
        }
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

    private data class ProjectInputs(val text: Map<String, String>, val images: Map<String, FileImage>)

    private fun inspect(root: Path, journal: Path? = null, checking: (String) -> Unit): ProjectInputs {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Indirect project root" }
        val read = mutableMapOf<String, String>()
        val images = mutableMapOf<String, FileImage>()
        val required = setOf("settings.gradle", "build.gradle", "gradle.properties", if (journal == null) TOML else JSON, WRAPPER)
        val sourcePath = Regex("""src/main/java/(?:[A-Za-z_$][A-Za-z0-9_$]*/)+[A-Za-z_$][A-Za-z0-9_$]*\.java""")
        val seen = mutableSetOf<String>()
        Files.walk(root).use { stream ->
            stream.sorted().forEach { path ->
                val key = root.relativize(path).joinToString("/")
                require(key.none { it == '\\' || it == ':' || it.isISOControl() } && seen.add(key.lowercase())) {
                    "Non-portable path or case alias"
                }
                if (journal != null && path.startsWith(journal)) return@forEach
                require(key.lowercase() !in setOf("buildsrc", "build-logic")) { "Competing build logic" }
                if (path.parent == root) require(!Files.isSymbolicLink(path)) { "Indirect root entry" }
                if (key.substringBefore('/') in setOf(".git", ".gradle", "build", "out", "run")) return@forEach
                checking(key.ifEmpty { "." })
                require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Indirect path" }
                // Include directories, pack.mcmeta and opaque assets, even when no rewrite reads them.
                if (isResource(key)) images[key] = FileImage.read(path)
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected file" }
                val lower = key.lowercase()
                val java = key.startsWith("src/main/java/") && key.endsWith(".java")
                require(!java || key.matches(sourcePath)) {
                    "Unproven source path"
                }
                when {
                    key in required || java -> read[key] = images.getOrPut(key) { FileImage.read(path) }.text()
                    key == "gradle/wrapper/gradle-wrapper.jar" -> Unit
                    lower.endsWith(".aw") || lower.endsWith(".at") || lower.contains("refmap") || lower.startsWith("build-logic/") ||
                        lower.endsWith(".lockfile") || lower.endsWith(".versions.toml") ||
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
                        ResourceConditions.verify(key, images.getValue(key).text())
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
        require(Files.notExists(root.resolve(if (journal == null) JSON else TOML), NOFOLLOW_LINKS)) { "Conflicting descriptor" }
        return ProjectInputs(read, images)
    }
}

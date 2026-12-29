package com.modporter.rules.forge1182tofabric1182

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

class ForgeToFabric1182RulePackProvider : RulePackProvider {
    override val id = "forge1182-fabric1182"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.allowExperimental && context.route.id == "forge-1.18.2-to-fabric-1.18.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "fabric@1.18.2" &&
            context.source == PlatformProfiles.get(context.route.source) &&
            context.target == PlatformProfiles.get(context.route.target))
        return listOf(ForgeToFabricPass(context, options.sdkPair))
    }
}

internal const val TOML = "src/main/resources/META-INF/mods.toml"
internal const val JSON = "src/main/resources/fabric.mod.json"
internal const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
internal const val GRADLE = "forge1182.fabric1182.gradle"
internal const val METADATA = "forge1182.fabric1182.metadata"
internal const val LAYOUT = "forge1182.fabric1182.layout"
internal const val SDK = "forge1182.fabric1182.sdk"

/** One invocation owns the entire plan. No shared preview state or independently flushing subpass. */
internal class ForgeToFabricPass(
    private val context: MigrationContext,
    private val sdk: SdkPair?,
    private val beforeCleanup: (Path) -> Unit = {},
    private val beforePublish: (String) -> Unit = {}
) : Pass {
    // Capture physical identities as soon as the resolved pair reaches this route.
    private val binding = sdk?.let {
        try { LockedSdk(it, context.route.id) } catch (_: Exception) { null }
    }
    override val name = "Forge 1.18.2 to Fabric 1.18.2 (PROTOCOL_V1)"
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

        val inputs: ProjectInputs
        val writes = linkedMapOf<String, String?>()
        val changes = mutableListOf<Change>()
        val matches: List<String>
        try {
            require(dir.none { it.toString() == ".." }) { "Project root contains traversal" }
            inputs = inspect(root) { file = it }
            val before = inputs.files.mapValues { it.value.text }
            fun wholeFile(path: String, text: String?, owner: String) {
                writes[path] = text
                changes += Change(reportPath(path), 1, "Convert $path", before[path].orEmpty(), text.orEmpty(),
                    Confidence.MEDIUM, owner)
            }

            rule = GRADLE
            file = "build.gradle"
            val build = ForgeGradlePass.plan(before, context) { file = it }
            build.files.forEach { (path, text) -> wholeFile(path, text, GRADLE) }
            rule = METADATA
            file = TOML
            val metadata = ForgeMetadataPass.parse(before.getValue(TOML), build)
            rule = SDK
            file = "src/main/java"
            requireNotNull(sdk) { "Missing locked Forge and Yarn Fabric SDK pair" }
            val sources = before.filterKeys { it.endsWith(".java") }
            val result = JavaMigration.migrate(sources, build.id, requireNotNull(binding) { "Cannot bind SDK lock" })
            matches = result.matches()
            result.sources().forEach { (path, text) ->
                if (text != before[path]) writes[path] = text
            }
            result.edits().forEach { edit ->
                changes += Change(reportPath(edit.path()), edit.line(), "Convert ${edit.rule().substringAfterLast('.')}",
                    edit.before(), edit.after(), Confidence.MEDIUM, edit.rule())
            }
            rule = METADATA
            file = TOML
            wholeFile(JSON, ForgeMetadataPass.render(metadata, result.main(), result.client()), METADATA)
            wholeFile(TOML, null, METADATA)
            rule = LAYOUT
            file = "."
            require(inspect(root) { file = it } == inputs) { "Project changed while planning migration" }
        } catch (e: JavaMigration.Refusal) {
            rule = e.rule
            file = e.path
            return refused(e.message!!, e.line)
        } catch (e: Exception) {
            // Never forward provider, parser or filesystem exception messages to public reports.
            return refused(when {
                e is IOException || e is SecurityException -> "Unable to read or verify migration input"
                rule == GRADLE -> "Unproven Forge or Loom script, property or wrapper configuration"
                rule == METADATA -> "Unsupported or conflicting Forge metadata"
                rule == SDK -> "Missing or invalid paired Forge and Yarn Fabric SDKs"
                file.endsWith(".json") || file.endsWith(".mcmeta") -> "Unsupported loader resource or unproven JSON conditions"
                else -> "Unsupported or changed project layout"
            })
        }
        val notes = try {
            if (write) publish(root, inputs, writes, beforePublish, beforeCleanup) { journal ->
                inspect(root, journal) { file = it }
            } else emptyList()
        } catch (conflict: ResourceConflict) {
            file = conflict.relative
            return refused("Resource inventory changed or conditions could not be verified during publication")
        }
        return PassResult(name, changes, notes = notes, acceptedMatches = matches, registeredRuleIds = registeredRuleIds)
    }

    private fun inspect(root: Path, journal: Path? = null, inspecting: (String) -> Unit): ProjectInputs {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Indirect project root" }
        val read = linkedMapOf<String, FileImage>()
        val resources = linkedMapOf<String, ResourceImage>()
        val required = setOf("settings.gradle", "build.gradle", "gradle.properties", if (journal == null) TOML else JSON, WRAPPER)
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
                inspecting(key.ifEmpty { "." })
                require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Indirect path $key" }
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected file $key" }
                val lower = key.lowercase()
                val java = key.startsWith("src/main/java/") && key.endsWith(".java")
                require(!java || key.matches(Regex("""src/main/java/(?:[A-Za-z_$][A-Za-z0-9_$]*/)+[A-Za-z_$][A-Za-z0-9_$]*\.java"""))) {
                    "Unproven source path"
                }
                when {
                    key in required || java -> read[key] = FileImage.read(path)
                    key == "gradle/wrapper/gradle-wrapper.jar" -> Unit
                    lower.endsWith(".aw") || lower.endsWith(".at") || lower.contains("refmap") || lower.startsWith("build-logic/") ||
                        lower.endsWith(".lockfile") || lower.endsWith(".versions.toml") ||
                        lower.contains("mixin") || lower.contains("accesstransformer") ||
                        lower.contains("coremod") || lower.endsWith(".accesswidener") ||
                        lower.endsWith("mods.toml") || lower.endsWith("fabric.mod.json") ||
                        lower.endsWith("quilt.mod.json") || lower.contains("meta-inf/") ||
                        lower.startsWith("buildsrc/") || lower.startsWith("gradle/") ||
                        lower.endsWith(".gradle") || lower.endsWith(".kts") || lower.endsWith(".gradle.dcl") ||
                        lower.endsWith("/gradle.properties") || lower.endsWith(".jar") ||
                        lower.endsWith(".class") || lower.endsWith(".java") || lower.endsWith(".kt") ||
                        lower.endsWith(".groovy") || lower.endsWith(".scala") ->
                        error("Unsupported module, build logic or loader resource $key")
                    key.startsWith("src/") -> {
                        require(key == "src/main/resources/pack.mcmeta" ||
                            key.startsWith("src/main/resources/assets/") || key.startsWith("src/main/resources/data/")) {
                            "Unclassified source or resource $key"
                        }
                        resources[key] = ResourceImage.read(path, key)
                    }
                }
            }
        }
        inspecting(".")
        require(read.keys.containsAll(required)) { "Missing ${required - read.keys}" }
        require(read.keys.any { it.endsWith(".java") }) { "No Java sources" }
        require(Files.notExists(root.resolve(if (journal == null) JSON else TOML), NOFOLLOW_LINKS)) { "Conflicting descriptor" }
        return ProjectInputs(read, resources)
    }
}

// The shared report writer uses Path.toString() for both Markdown and rule JSON.
private data class ReportPath(val relative: Path) : Path by relative {
    override fun toString() = relative.joinToString("/")
}

private fun reportPath(key: String): Path {
    val relative = Path.of(key)
    require(!relative.isAbsolute && relative.none { it.toString() == ".." })
    return if (relative.fileSystem.separator == "/") relative else ReportPath(relative)
}

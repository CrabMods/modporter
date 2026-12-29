package com.modporter.rules.forge1201tofabric1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Path

class ForgeToFabric1201RulePackProvider : RulePackProvider {
    override val id = "forge1201-fabric1201"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "forge-1.20.1-to-fabric-1.20.1" &&
            context.source.platform == "forge@1.20.1" && context.target.platform == "fabric@1.20.1")
        return listOf(ForgeToFabricPass(context, options.sdkPair))
    }
}

internal const val TOML = "src/main/resources/META-INF/mods.toml"
internal const val JSON = "src/main/resources/fabric.mod.json"
internal const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
internal const val GRADLE = "forge2fabric.gradle"
internal const val METADATA = "forge2fabric.metadata"
internal const val LAYOUT = "forge2fabric.layout"
internal const val SDK = "forge2fabric.sdk"

internal class RouteRefusal(
    val rule: String,
    val path: String,
    val line: Int,
    message: String
) : IllegalArgumentException(message) {
    init {
        require(line >= 1) { "Refusal line must be positive" }
        require(message.isNotBlank()) { "Refusal message must not be blank" }
    }
}

// The shared Markdown and JSON writers both use Path.toString(), including on Windows.
private data class ReportFile(val relative: Path) : Path by relative {
    override fun toString() = relative.joinToString("/")
}

private fun reportFile(key: String): Path {
    val path = Path.of(key)
    require(!path.isAbsolute && path.none { it.toString() == ".." })
    return if (path.toString() == key) path else ReportFile(path)
}

private val hostPath = Regex("""(?i)(?:[a-z]:[/\\]|\\\\|file:/|(?:^|[\s('"=])/(?!/))""")

private fun diagnostic(failure: Exception): String {
    // Filesystem, SDK and parser exceptions can embed arbitrary paths or complete inputs.
    val message = failure.message.orEmpty()
    if (failure is com.modporter.names1201.NamespacePass.Problem || failure is RouteRefusal || failure is JavaMigration.Refusal ||
        failure.javaClass == IllegalArgumentException::class.java ||
        failure.javaClass == IllegalStateException::class.java) {
        if (message.isNotBlank() && !hostPath.containsMatchIn(message)) return message
    }
    return "Migration check failed (${failure.javaClass.simpleName})"
}

/** One invocation owns the entire plan. No shared preview state or independently flushing subpass. */
internal class ForgeToFabricPass(
    private val context: MigrationContext,
    private val sdk: SdkPair?,
    private val beforeCleanup: (Path) -> Unit = {},
    private val beforePublish: (String) -> Unit = {}
) : Pass {
    override val name = "Forge 1.20.1 to Fabric 1.20.1 (PROTOCOL_V1)"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(LAYOUT, SDK, GRADLE, METADATA) + JavaMigration.RULES

    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun execute(dir: Path, write: Boolean): PassResult {
        val root = dir.toAbsolutePath().normalize()
        var rule = LAYOUT
        var file = "."
        fun refused(e: Exception, line: Int = 1) = PassResult(name, emptyList(),
            refusals = listOf(RuleRefusal(rule, reportFile(file), line, diagnostic(e))), registeredRuleIds = registeredRuleIds)

        val before: ProjectInventory
        val writes = linkedMapOf<String, String>()
        val changes = mutableListOf<Change>()
        val result: JavaMigration.Result
        try {
            before = ProjectInventory.inspect(root)
            fun plan(path: String, text: String?, owner: String) {
                if (text != null) writes[path] = text
                changes += Change(reportFile(path), 1, "Convert $path", before.inputs[path].orEmpty(),
                    text.orEmpty(), Confidence.MEDIUM, owner)
            }
            rule = GRADLE
            file = "build.gradle"
            val build = ForgeGradlePass.plan(before.inputs, context)
            build.files.forEach { (path, text) -> plan(path, text, GRADLE) }
            rule = METADATA
            file = TOML
            val metadata = ForgeMetadataPass.parse(before.inputs.getValue(TOML), build, before.logo)
            rule = SDK
            file = "src/main/java"
            val pair = requireNotNull(sdk) { "Missing locked Forge and Yarn Fabric SDK pair" }
            val sources = before.inputs.filterKeys { it.endsWith(".java") }
            result = JavaMigration.migrate(sources, build.id,
                listOf(pair.source) + pair.sourceClasspath, listOf(pair.target) + pair.targetClasspath)
            require(result.mixins() == before.mixinSources) { "Unregistered or missing Mixin source" }
            result.sources().forEach { (path, text) ->
                if (text != sources[path]) writes[path] = text
            }
            result.edits().forEach { edit ->
                changes += Change(reportFile(edit.path()), edit.line(), "Apply ${edit.rule()}", edit.before(),
                    edit.after(), Confidence.MEDIUM, edit.rule())
            }
            rule = METADATA
            file = JSON
            plan(JSON, ForgeMetadataPass.render(metadata, result.main(), result.client(), build.mixin), METADATA)
            plan(TOML, null, METADATA)
            rule = LAYOUT
            file = "."
            require(ProjectInventory.inspect(root) == before) { "Project changed while planning migration" }
        } catch (e: RouteRefusal) {
            rule = e.rule
            file = e.path
            return refused(e, e.line)
        } catch (e: com.modporter.names1201.NamespacePass.Problem) {
            file = e.path
            return refused(e, e.line)
        } catch (e: JavaMigration.Refusal) {
            rule = e.rule
            file = e.path
            return refused(e, e.line)
        } catch (e: Exception) {
            return refused(e)
        }
        val notes = if (write) ProjectPublication(root, before, beforePublish).publish(writes, beforeCleanup) else emptyList()
        return PassResult(name, changes, notes = notes, acceptedMatches = result.matches(), registeredRuleIds = registeredRuleIds)
    }
}

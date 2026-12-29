package com.modporter.rules.fabric1192toforge1192

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Path

class FabricToForge1192RulePackProvider : RulePackProvider {
    override val id = "fabric1192-forge1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.allowExperimental && context.route.id == "fabric-1.19.2-to-forge-1.19.2" &&
            context.source.platform == "fabric@1.19.2" && context.target.platform == "forge@1.19.2" &&
            context.source == PlatformProfiles.get(context.route.source) &&
            context.target == PlatformProfiles.get(context.route.target))
        return listOf(FabricToForgeProject(context, options.sdkPair))
    }
}

// The engine applies each Pass immediately. All rules share one invocation-local
// plan so even the last Java file can veto the build and metadata conversions.
internal class FabricToForgeProject(
    private val context: MigrationContext,
    sdk: SdkPair?,
    private val transaction: ProjectTransaction = ProjectTransaction(),
) : ProjectScopedPass {
    // Capture physical identities as soon as the resolved pair reaches this route.
    private val binding = sdk?.let {
        try { LockedSdk(it, context.route.id) } catch (_: Exception) { null }
    }
    override val name = "Fabric 1.19.2 to Forge 1.19.2"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        "f2f.1192.layout", "f2f.1192.gradle", "f2f.1192.properties", "f2f.1192.wrapper",
        "f2f.1192.metadata", "f2f.1192.pack", "f2f.1192.scope", "f2f.1192.entrypoint",
        "f2f.1192.client", "f2f.1192.lifecycle", "f2f.1192.tick", "f2f.1192.registry",
        "f2f.1192.networking", "f2f.1192.keybind", "f2f.1192.tooltip", "f2f.1192.item-group",
    )

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun execute(dir: Path, write: Boolean): PassResult {
        val plan = ProjectPlan(dir.toAbsolutePath().normalize())
        fun refused(reason: String, rule: String = plan.rule, line: Int = 1): PassResult {
            // Parser diagnostics may quote arbitrary input. Never forward a
            // filesystem path, multiline source fragment or exception payload.
            val safe = if (reason.any { it == '/' || it == '\\' || it.isISOControl() }) {
                "Unsupported or ambiguous $rule input"
            } else reason
            return PassResult(name, emptyList(),
                refusals = listOf(RuleRefusal("f2f.1192.$rule", plan.reportFile, line, safe)),
                registeredRuleIds = registeredRuleIds)
        }
        try {
            require(dir.none { it.toString() == ".." }) { "Project root contains traversal" }
            plan.inspect()
            val build = LoomBuild.plan(plan, context)
            val meta = FabricMetadata.plan(plan, build, context.target)
            val entries = listOfNotNull(meta.main, meta.client).associateBy { "src/main/java/" + it.replace('.', '/') + ".java" }
            require(plan.sources.containsAll(entries.keys)) { "Entrypoint source missing from src/main/java" }
            val projectTypes = mutableSetOf<String>()
            for (path in plan.sources) {
                val source = plan.read(path, "scope")
                val result = Entrypoints.convert(source, path, entries[path], meta.client, meta.id,
                    build.yarn, build.api, projectTypes)
                if (result.text() != source) {
                    plan.edit(path, result.text())
                    for (edit in result.edits()) {
                        plan.record(edit.rule(), edit.line(), edit.before(), edit.after())
                    }
                }
            }
            val bridge = meta.main + Entrypoints.FORGE_SUFFIX
            val bridgeFile = "src/main/java/" + bridge.replace('.', '/') + ".java"
            plan.replace(bridgeFile, Entrypoints.forgeEntry(meta.main, meta.id), "entrypoint",
                "No Forge entry class", "@Mod(\"${meta.id}\") $bridge", createOnly = true)
            require(projectTypes.none { it.equals(bridge, ignoreCase = true) || it.startsWith("$bridge.") }) {
                "Generated Forge entry class conflicts with a project type or package"
            }
            if (binding == null) return refused("Missing or invalid paired Fabric and Forge SDKs", "scope")
            plan.attribute(binding, build.yarn)
            plan.verify()
        } catch (e: Entrypoints.Refusal) {
            return refused(requireNotNull(e.message), e.rule, e.line)
        } catch (e: IllegalStateException) {
            return refused("Invalid project structure")
        } catch (e: IllegalArgumentException) {
            return refused(e.message ?: "Invalid project input")
        } catch (e: IOException) {
            return refused("Cannot inspect project (${e.javaClass.simpleName})")
        } catch (e: UncheckedIOException) {
            return refused("Cannot enumerate project (${e.cause?.javaClass?.simpleName})")
        }
        check(plan.changes.all { it.ruleId in registeredRuleIds })
        val notes = if (write) {
            try {
                plan.commit(transaction)
            } catch (e: PublicationFailure) {
                return PassResult(name, emptyList(), errors = e.errors, registeredRuleIds = registeredRuleIds)
            }
        } else emptyList()
        return PassResult(name, plan.changes, notes = notes, acceptedMatches = plan.changes.map { it.ruleId },
            registeredRuleIds = registeredRuleIds)
    }
}

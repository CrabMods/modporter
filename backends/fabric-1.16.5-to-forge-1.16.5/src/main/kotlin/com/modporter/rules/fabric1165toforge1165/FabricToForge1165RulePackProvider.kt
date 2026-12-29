package com.modporter.rules.fabric1165toforge1165

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Path

class FabricToForge1165RulePackProvider : RulePackProvider {
    override val id = "fabric1165-forge1165"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "fabric-1.16.5-to-forge-1.16.5" &&
            context.source.platform == "fabric@1.16.5" && context.target.platform == "forge@1.16.5")
        return listOf(FabricToForgeProject(context))
    }
}

// The engine applies each Pass immediately. All rules share one invocation-local
// plan so even the last Java file can veto the build and metadata conversions.
internal class FabricToForgeProject(
    private val context: MigrationContext,
    private val publication: Publication = Publication(),
) : ProjectScopedPass {
    override val name = "Fabric 1.16.5 to Forge 1.16.5"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        "f2f.1165.layout", "f2f.1165.gradle", "f2f.1165.properties", "f2f.1165.wrapper",
        "f2f.1165.metadata", "f2f.1165.pack", "f2f.1165.scope", "f2f.1165.entrypoint",
        "f2f.1165.client", "f2f.1165.lifecycle", "f2f.1165.tick", "f2f.1165.registry",
        "f2f.1165.networking", "f2f.1165.keybind", "f2f.1165.tooltip", "f2f.1165.item-group",
    )

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun execute(dir: Path, write: Boolean): PassResult {
        val plan = ProjectPlan(dir.toAbsolutePath().normalize())
        fun refused(reason: String, rule: String = plan.rule, line: Int = 1): PassResult {
            // Never echo path-bearing parser diagnostics, including untrusted property or JSON keys.
            val message = if (reason.any { it == '/' || it == '\\' || it.isISOControl() }) {
                "Invalid project input for $rule"
            } else reason
            return PassResult(name, emptyList(),
                refusals = listOf(RuleRefusal("f2f.1165.$rule", plan.reportFile, line, message)),
                registeredRuleIds = registeredRuleIds)
        }
        try {
            plan.inspect()
            val build = LoomBuild.plan(plan, context)
            val meta = FabricMetadata.plan(plan, build, context.target)
            val entries = listOfNotNull(meta.main, meta.client).associateBy { "src/main/java/" + it.replace('.', '/') + ".java" }
            require(plan.sources.containsAll(entries.keys)) { "Entrypoint source missing from src/main/java" }
            val bridge = meta.main + "ForgeEntry"
            val bridgePath = "src/main/java/" + bridge.replace('.', '/') + ".java"
            plan.replace(bridgePath, Entrypoints.forgeEntry(meta.main, bridge.substringAfterLast('.'), meta.id),
                "entrypoint", "Fabric main", "Forge @Mod entry for " + meta.main)
            for (path in plan.sources) {
                val source = plan.read(path, "scope")
                val result = Entrypoints.convert(source, path, entries[path], meta.client, meta.id, build.api, bridge)
                if (result.text() != source) {
                    plan.edit(path, result.text())
                    for (edit in result.edits()) {
                        plan.record(edit.rule(), edit.line(), edit.before(), edit.after())
                    }
                }
            }
            plan.verify()
        } catch (e: Entrypoints.Refusal) {
            return refused(requireNotNull(e.message), e.rule, e.line)
        } catch (e: IllegalArgumentException) {
            return refused(e.message ?: "Invalid project input")
        } catch (e: IOException) {
            return refused("Cannot inspect project input (" + e.javaClass.simpleName + ")")
        } catch (e: UncheckedIOException) {
            return refused("Cannot enumerate project inputs")
        }
        check(plan.changes.all { it.ruleId in registeredRuleIds })
        val warnings = if (write) {
            try {
                plan.commit(publication)
            } catch (e: Exception) {
                val failures = listOf("Publication aborted (" + e.javaClass.simpleName + ")") +
                    e.suppressed.map { "Recovery failed (" + it.javaClass.simpleName + "). Inspect .modporter-fabric1165.lock." }
                return PassResult(name, emptyList(), errors = failures, registeredRuleIds = registeredRuleIds)
            }
        } else emptyList()
        return PassResult(name, plan.changes, notes = listOf(LoomBuild.toolchainNote(context)) + warnings,
            acceptedMatches = plan.changes.map { it.ruleId },
            registeredRuleIds = registeredRuleIds)
    }
}

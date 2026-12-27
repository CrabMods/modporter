package com.modporter.rules.fabric1182toforge1182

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

class FabricToForge1182RulePackProvider : RulePackProvider {
    override val id = "fabric1182-forge1182"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "fabric-1.18.2-to-forge-1.18.2" &&
            context.source.platform == "fabric@1.18.2" && context.target.platform == "forge@1.18.2")
        return listOf(FabricToForgeProject(context))
    }
}

// The engine applies each Pass immediately. All rules share one invocation-local
// plan so even the last Java file can veto the build and metadata conversions.
private class FabricToForgeProject(private val context: MigrationContext) : ProjectScopedPass {
    override val name = "Fabric 1.18.2 to Forge 1.18.2"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        "f2f.1182.layout", "f2f.1182.gradle", "f2f.1182.properties", "f2f.1182.wrapper",
        "f2f.1182.metadata", "f2f.1182.pack", "f2f.1182.scope", "f2f.1182.entrypoint",
        "f2f.1182.client", "f2f.1182.lifecycle", "f2f.1182.tick", "f2f.1182.registry",
        "f2f.1182.networking", "f2f.1182.keybind", "f2f.1182.tooltip", "f2f.1182.item-group",
    )

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun execute(dir: Path, write: Boolean): PassResult {
        val plan = ProjectPlan(dir.toAbsolutePath().normalize())
        fun refused(reason: String, rule: String = plan.rule, line: Int = 1) = PassResult(
            name, emptyList(), refusals = listOf(RuleRefusal("f2f.1182.$rule", plan.file, line, reason)),
            registeredRuleIds = registeredRuleIds,
        )
        try {
            plan.inspect()
            val build = LoomBuild.plan(plan, context)
            val meta = FabricMetadata.plan(plan, build, context.target)
            val entries = listOfNotNull(meta.main, meta.client).associateBy { "src/main/java/" + it.replace('.', '/') + ".java" }
            require(plan.sources.containsAll(entries.keys)) { "Entrypoint source missing from src/main/java" }
            val converter = Entrypoints()
            for (path in plan.sources) {
                val source = plan.read(path, "scope")
                val result = converter.convert(source, path, entries[path], meta.client, meta.id, build.yarn, build.api)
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
            return refused("Cannot inspect project: ${e.message}")
        } catch (e: UncheckedIOException) {
            return refused("Cannot enumerate project: ${e.message}")
        }
        check(plan.changes.all { it.ruleId in registeredRuleIds })
        if (write) {
            try {
                plan.commit()
            } catch (e: IOException) {
                val failures = (listOf(e) + e.suppressed).map { "Commit I/O error: ${it.message}" }
                return PassResult(name, emptyList(), errors = failures, registeredRuleIds = registeredRuleIds)
            }
        }
        return PassResult(name, plan.changes, acceptedMatches = plan.changes.map { it.ruleId },
            registeredRuleIds = registeredRuleIds)
    }
}

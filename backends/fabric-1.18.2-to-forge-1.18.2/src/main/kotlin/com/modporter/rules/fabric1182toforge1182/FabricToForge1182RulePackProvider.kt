package com.modporter.rules.fabric1182toforge1182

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

class FabricToForge1182RulePackProvider : RulePackProvider {
    override val id = "fabric1182-forge1182"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.allowExperimental && context.route.id == "fabric-1.18.2-to-forge-1.18.2" &&
            context.source.platform == "fabric@1.18.2" && context.target.platform == "forge@1.18.2" &&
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
    private val publication: Publication = Publication(),
) : ProjectScopedPass {
    // Capture physical identities as soon as the resolved pair reaches this route.
    private val binding = sdk?.let {
        try { LockedSdk(it, context.route.id) } catch (_: Exception) { null }
    }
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
        fun refused(reason: String?, rule: String = plan.rule, line: Int = 1): PassResult {
            val safe = reason?.takeUnless { it.isBlank() || '/' in it || '\\' in it || it.any(Char::isISOControl) }
                ?: "Invalid project input"
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds,
                refusals = listOf(RuleRefusal("f2f.1182.$rule", plan.location, line, safe)))
        }
        try {
            require(dir.none { it.toString() == ".." }) { "Project root contains traversal" }
            plan.inspect()
            plan.inspectData()
            val build = LoomBuild.plan(plan, context)
            val meta = FabricMetadata.plan(plan, build, context.target)
            fun sourcePath(name: String) = "src/main/java/" + name.replace('.', '/') + ".java"
            val entries = listOfNotNull(meta.main, meta.client).associateBy(::sourcePath)
            require(plan.sources.containsAll(entries.keys)) { "Missing Java entrypoint source" }
            val converter = Entrypoints(meta.main)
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
            plan.generateEntry(sourcePath(converter.bridgeName), meta.main) {
                converter.forgeEntry(meta.id)
            }
            if (binding == null) return refused("Missing or invalid paired Fabric and Forge SDKs", "scope")
            plan.attribute(binding, build.yarn)
            plan.verify()
        } catch (e: Entrypoints.Refusal) {
            return refused(e.message, e.rule, e.line)
        } catch (e: IllegalStateException) {
            return refused("Invalid project structure")
        } catch (e: IllegalArgumentException) {
            return refused(e.message)
        } catch (e: IOException) {
            return refused("Cannot inspect project input (${e.javaClass.simpleName})")
        } catch (e: UncheckedIOException) {
            return refused("Cannot enumerate project inputs (${e.cause?.javaClass?.simpleName})")
        }
        check(plan.changes.all { it.ruleId in registeredRuleIds })
        val notes = try {
            if (write) plan.commit(publication) else emptyList()
        } catch (e: Exception) {
            val failures = listOf("Publication failed at ${plan.location} (${e.javaClass.simpleName})") +
                e.suppressed.map { "Recovery failed. Inspect .modporter-1182.transaction (${it.javaClass.simpleName})" }
            return PassResult(name, emptyList(), errors = failures, registeredRuleIds = registeredRuleIds)
        }
        return PassResult(name, plan.changes, notes = notes, acceptedMatches = plan.changes.map { it.ruleId },
            registeredRuleIds = registeredRuleIds)
    }
}

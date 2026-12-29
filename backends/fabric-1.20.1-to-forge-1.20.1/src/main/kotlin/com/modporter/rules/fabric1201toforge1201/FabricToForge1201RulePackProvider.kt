package com.modporter.rules.fabric1201toforge1201

import com.modporter.names1201.NamespacePass
import com.modporter.registry.SdkPair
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

class FabricToForge1201RulePackProvider : RulePackProvider {
    override val id = "fabric1201-forge1201"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "fabric-1.20.1-to-forge-1.20.1" &&
            context.source.platform == "fabric@1.20.1" && context.target.platform == "forge@1.20.1")
        return listOf(FabricToForgeProject(context, options.sdkPair))
    }
}

// The engine applies each Pass immediately. All rules share one invocation-local
// plan so even the last Java file can veto the build and metadata conversions.
internal class FabricToForgeProject(
    private val context: MigrationContext,
    private val sdk: SdkPair? = null,
    private val step: (CommitStep, Path) -> Unit = { _, _ -> },
) : ProjectScopedPass {
    override val name = "Fabric 1.20.1 to Forge 1.20.1"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        "f2f.1201.layout", "f2f.1201.gradle", "f2f.1201.properties", "f2f.1201.wrapper",
        "f2f.1201.metadata", "f2f.1201.pack", "f2f.1201.scope", "f2f.1201.entrypoint",
        "f2f.1201.client", "f2f.1201.lifecycle", "f2f.1201.tick", "f2f.1201.registry",
        "f2f.1201.networking", "f2f.1201.keybind", "f2f.1201.tooltip", "f2f.1201.item-group",
    )

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun execute(dir: Path, write: Boolean): PassResult {
        val plan = ProjectPlan(dir.toAbsolutePath().normalize())
        fun cleanReason(reason: String): String {
            val root = dir.toAbsolutePath().normalize()
            return reason.replace(root.toString(), "<project>").replace(root.joinToString("/", prefix = "/"), "<project>")
                .replace(Regex("""(?:[A-Za-z]:[\\/]|\\\\|/(?:home|tmp|var|Users|private|opt)/)\S+"""), "<path>")
        }
        fun refused(reason: String, rule: String = plan.rule, line: Int = 1) = PassResult(
            name, emptyList(), refusals = listOf(RuleRefusal("f2f.1201.$rule", plan.reportFile, line, cleanReason(reason))),
            registeredRuleIds = registeredRuleIds,
        )
        try {
            plan.inspect()
            val build = LoomBuild.plan(plan, context)
            val meta = FabricMetadata.plan(plan, build, context.target)
            val entries = listOfNotNull(meta.main, meta.client).associateBy { "src/main/java/" + it.replace('.', '/') + ".java" }
            require(plan.sources.containsAll(entries.keys)) { "Entrypoint source missing from src/main/java" }
            val generated = meta.main + "ForgeEntry"
            val adapter = "src/main/java/" + generated.replace('.', '/')
            var forgeEntry: String? = null
            val sources = plan.sources.associateWith { plan.read(it, "scope") }
            plan.locate("src/main/java", "scope")
            val pair = requireNotNull(sdk) { "Missing locked Fabric and Forge SDK pair" }
            val targetJars = listOf(pair.target) + pair.targetClasspath
            val mapped = if (build.yarn) {
                NamespacePass.plan(sources, listOf(pair.source) + pair.sourceClasspath, targetJars, true).toMutableMap()
            } else mutableMapOf()
            val declared = mapped.filterValues { it.mixin() }.mapValues { it.value.mixinClass() }
            require(declared == plan.mixinSources.associateWith {
                it.removePrefix("src/main/java/").removeSuffix(".java").replace('/', '.')
            }) { "Registered Mixin source and attributed binary name disagree" }
            val target = linkedMapOf<String, String>()
            for ((path, source) in sources) {
                plan.locate(path, "scope")
                val input = if (build.yarn) mapped.getValue(path).text() else source
                require(!path.equals("$adapter.java", ignoreCase = true) && !path.startsWith("$adapter/", ignoreCase = true)) {
                    "Generated Forge entry path or package is occupied"
                }
                val result = Entrypoints.convert(input, path, entries[path], meta.client, meta.id, generated,
                    build.yarn, build.api, path in plan.mixinSources)
                val registrations = result.edits().count { it.rule() == "registry" }
                if (build.yarn && registrations > 0) {
                    mapped[path] = mapped.getValue(path)
                        .consumeStatic("net/minecraft/core/Registry", "register", registrations)
                        .consumeStatic("net/minecraft/core/registries/BuiltInRegistries", "ITEM", registrations)
                }
                target[path] = result.text()
                if (source != input) plan.record("scope", 1, source, input)
                if (result.text() != source) {
                    plan.edit(path, result.text())
                    for (edit in result.edits()) {
                        plan.record(edit.rule(), edit.line(), edit.before(), edit.after())
                    }
                }
                result.forgeEntry()?.let { forgeEntry = it }
            }
            target["$adapter.java"] = requireNotNull(forgeEntry)
            plan.locate("src/main/java", "scope")
            NamespacePass.verify(target, targetJars, mapped)
            plan.replace("$adapter.java", requireNotNull(forgeEntry), "entrypoint", meta.main, generated)
            plan.verify()
        } catch (e: NamespacePass.Problem) {
            plan.locate(e.path, "scope")
            return refused(requireNotNull(e.message), "scope", e.line)
        } catch (e: Entrypoints.Refusal) {
            return refused(requireNotNull(e.message), e.rule, e.line)
        } catch (e: IllegalArgumentException) {
            return refused(e.message ?: "Invalid project input")
        } catch (e: IOException) {
            return refused("Cannot inspect project (${e.javaClass.simpleName})")
        } catch (e: UncheckedIOException) {
            return refused("Cannot enumerate project (${e.javaClass.simpleName})")
        } catch (e: RuntimeException) {
            return refused("Unproven project or SDK input (${e.javaClass.simpleName})")
        }
        check(plan.changes.all { it.ruleId in registeredRuleIds })
        val notes = try {
            if (write) plan.commit(step) else emptyList()
        } catch (failure: Exception) {
            val recovery = if (failure.suppressed.isEmpty()) "" else
                " Recovery incomplete. Inspect retained files in .modporter-fabric-to-forge-1201."
            val message = "Commit aborted (${failure.javaClass.simpleName}).$recovery"
            return PassResult(name, emptyList(), errors = listOf(message), registeredRuleIds = registeredRuleIds)
        }
        return PassResult(name, plan.changes, notes = notes, acceptedMatches = plan.changes.map { it.ruleId },
            registeredRuleIds = registeredRuleIds)
    }
}

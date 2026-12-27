package com.modporter.rules.fabric1171to1165

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Path

class Fabric1171ToFabric1165RulePackProvider : RulePackProvider {
    override val id = "fabric1171-fabric1165"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.source.platform == "fabric@1.17.1" && context.target.platform == "fabric@1.16.5")
        return listOf(Fabric1171Backport(options.sdkPair))
    }
}

// A single engine pass owns the transaction. No intermediate pass may independently
// apply, be skipped, or report changes that a later refusal would invalidate.
internal class Fabric1171Backport(private val pair: SdkPair?) : Pass {
    override val name = "Fabric 1.17.1 -> 1.16.5 (Yarn)"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        "fabric1171.sdk", "fabric1171.layout", "fabric1171.gradle", "fabric1171.properties",
        "fabric1171.wrapper", "fabric1171.metadata", "fabric1171.pack", "fabric1171.java", "fabric1171.commit"
    )

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val plan = DeferredPlan(projectDir.toAbsolutePath().normalize())
        return try {
            val sdk = requireNotNull(pair) { "Missing paired Yarn --sdk-lock" }
            val bindings = YarnBindings.read(sdk)
            val sources = plan.inspect()
            GradleBuildPass.plan(plan, bindings)
            ResourcePass.plan(plan, bindings)
            plan.at("java", "src/main/java")
            val rewritten = TypedApiPass.rewrite(
                sources, listOf(sdk.source) + sdk.sourceClasspath, listOf(sdk.target) + sdk.targetClasspath,
                bindings.types, bindings.methods
            )
            for ((file, text) in rewritten) {
                plan.at("java", file)
                plan.stage(text, "Backport SDK-bound Java references and Java 16 APIs")
            }
            plan.at("commit", ".")
            if (write) plan.commit()
            PassResult(name, plan.changes, registeredRuleIds = registeredRuleIds)
        } catch (failure: Exception) {
            val reason = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.name
            if (plan.rule == "fabric1171.commit") {
                return PassResult(name, emptyList(), errors = listOf("Project installation failed: $reason"),
                    registeredRuleIds = registeredRuleIds)
            }
            val refusal = RuleRefusal(plan.rule, plan.file, 1, reason)
            PassResult(name, emptyList(), refusals = listOf(refusal), registeredRuleIds = registeredRuleIds)
        }
    }
}

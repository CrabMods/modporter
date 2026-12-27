package com.modporter.rules.fabric1171to1165

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

class Fabric1171ToFabric1165RulePackProvider : RulePackProvider {
    override val id = "fabric1171-fabric1165"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.source.platform == "fabric@1.17.1" && context.target.platform == "fabric@1.16.5")
        return listOf(Fabric1171Backport(options.sdkPair))
    }
}

// A single engine pass owns the transaction. No intermediate pass may independently
// apply, be skipped, or report changes that a later refusal would invalidate.
internal class Fabric1171Backport(
    private val pair: SdkPair?,
    private val publish: (DeferredPlan) -> List<CleanupFailure> = { it.commit() }
) : Pass {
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
            val warnings = if (write) publish(plan) else emptyList()
            PassResult(name, plan.changes, notes = warnings.map {
                ReportNote("Installation warnings", "Changes installed. " + cleanupMessage(it))
            }, registeredRuleIds = registeredRuleIds)
        } catch (failure: Exception) {
            if (plan.rule == "fabric1171.commit") {
                val error = buildString {
                    append("Project installation failed (").append(failure.javaClass.simpleName).append(").")
                    for (detail in failure.suppressed) when (detail) {
                        is RecoveryFailure -> append(" Rollback failed. Restore ")
                            .append(detail.destination.invariantSeparatorsPathString)
                            .append(" from ").append(detail.backup.invariantSeparatorsPathString).append('.')
                        is CleanupFailure -> append(' ').append(cleanupMessage(detail))
                    }
                }
                return PassResult(name, emptyList(), errors = listOf(error),
                    registeredRuleIds = registeredRuleIds)
            }
            // Parser, compiler and filesystem exception messages may quote user
            // text, credentials or absolute SDK paths. Only publish known facts.
            val reason = when {
                failure is TypedApiPass.UnprovenNullCheck -> {
                    plan.at("java", failure.file)
                    requireNotNull(failure.message)
                }
                failure is IOException -> "Cannot read the required input. Check file access and encoding."
                pair == null -> "Missing paired Yarn --sdk-lock"
                plan.rule == "fabric1171.sdk" -> "Check both named SDKs, Tiny mappings and Fabric Loader versions."
                plan.rule == "fabric1171.layout" -> "Expected an unaliased single-module Java project with supported resources."
                plan.rule == "fabric1171.gradle" -> "Check Groovy scopes, pinned dependencies and Java 16 compilation settings."
                plan.rule == "fabric1171.properties" -> "Check for duplicate, unsupported or competing version properties."
                plan.rule == "fabric1171.wrapper" -> "Expected a complete wrapper with a supported Gradle distribution."
                plan.rule == "fabric1171.metadata" -> "Check Fabric schema, integrations and platform constraints."
                plan.rule == "fabric1171.pack" -> "Expected a single numeric pack format 7 without overlays."
                else -> "Java 16 source or Java 8 target binding could not be proven."
            }
            val refusal = RuleRefusal(plan.rule, plan.reportFile, 1, reason)
            PassResult(name, emptyList(), refusals = listOf(refusal), registeredRuleIds = registeredRuleIds)
        }
    }

    private fun cleanupMessage(warning: CleanupFailure) =
        "Could not remove temporary file ${warning.temp.invariantSeparatorsPathString}."
}

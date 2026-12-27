package com.modporter.rules.fabric1182to1171

import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Path

class Fabric1182ToFabric1171RulePackProvider : RulePackProvider {
    override val id = "fabric1182-fabric1171"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.source.platform == "fabric@1.18.2" && context.target.platform == "fabric@1.17.1")
        return backportPasses { YarnSdk.open(requireNotNull(options.sdkPair) { "Missing paired Yarn SDK lock" }) }
    }
}

internal const val BUILD = "fabric.1182.loom"
internal const val API = "fabric.1182.yarn-method"
internal const val METADATA = "fabric.1182.dependencies"
internal const val PACK = "fabric.1182.pack-format"
internal const val COMMIT = "fabric.1182.commit"

internal fun backportPasses(files: PublicationFiles = PublicationFiles(), open: () -> YarnSdk): List<Pass> {
    val session = ThreadLocal<BackportPlan>()
    return listOf(
        PlanningPass(session, 10, BUILD) { plan ->
            plan.sdk = open()
            GradleBuildPass(plan).planBuild()
        },
        PlanningPass(session, 20, API) { TypedApiPass(it).planJava() },
        PlanningPass(session, 30, METADATA) { ResourcePass(it).planResources() },
        PublishPass(session, files)
    )
}

/** All four stages deliberately share the build root. A nested module is never guessed. */
private open class PlanningPass(
    private val session: ThreadLocal<BackportPlan>,
    override val order: Int,
    private val rule: String,
    private val stage: (BackportPlan) -> Unit
) : ProjectScopedPass {
    override val name = "Fabric 1.18.2 to 1.17.1 / $rule"
    override val migratesBuildRoot = true
    override val registeredRuleIds = if (rule == METADATA) setOf(rule, PACK) else setOf(rule)
    override fun finishProject(projectDir: Path) = session.remove()
    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    protected fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        if (order == 10) session.set(BackportPlan(root, write))
        val plan = session.get()
        try {
            require(plan != null && plan.root == root && plan.write == write && plan.next == order) {
                "Expected one ordered run with the same project and mode"
            }
            plan.location = root
            plan.line = 1
            plan.rule = rule
            stage(plan)
            plan.next += 10
            // Pipeline snapshots each result immediately. Only the final gate can report
            // the batch, whether as an applied change or a fully validated preview.
            val changes = if (rule == COMMIT) plan.changes.toList() else emptyList()
            val accepted = when (rule) {
                API -> List(plan.verifiedCalls) { API }
                COMMIT -> listOf(COMMIT)
                else -> emptyList()
            }
            return PassResult(name, changes, notes = plan.notes.toList(), acceptedMatches = accepted,
                registeredRuleIds = registeredRuleIds + changes.map { it.ruleId })
        } catch (failure: Exception) {
            session.remove()
            val failedRule = plan?.rule?.takeIf { it in registeredRuleIds } ?: rule
            val notes = plan?.notes.orEmpty()
            val reason = publicReason(failure, failedRule) + notes.joinToString("") { ". " + it.text }
            val refusal = RuleRefusal(failedRule, reportFile(root, plan?.location ?: root), plan?.line ?: 1, reason)
            return PassResult(name, emptyList(), notes = notes, refusals = listOf(refusal), registeredRuleIds = registeredRuleIds)
        } finally {
            if (order == 40) session.remove()
        }
    }

    // SDK, parser, compiler and filesystem exceptions may contain arbitrary paths, source
    // snippets or credentials. Only emit controlled diagnostics, never the raw message.
    private fun publicReason(failure: Exception, id: String): String = when (failure) {
        is BackportRefusal -> failure.reason
        is AccessDeniedException -> "Access denied during $id"
        is IOException -> "I/O failure during $id"
        else -> when (id) {
            BUILD -> "Cannot verify the paired SDK or Loom build"
            API -> "Cannot verify Java source and target bindings"
            METADATA -> "Cannot verify Fabric metadata or dependencies"
            PACK -> "Cannot verify resource pack format"
            else -> "Cannot verify or install the staged project"
        }
    }
}

internal class BackportRefusal(val reason: String) : IllegalArgumentException(reason)

private class PublishPass(session: ThreadLocal<BackportPlan>, files: PublicationFiles) :
    PlanningPass(session, 40, COMMIT, { it.publish(files) }), OutcomeGatePass {
    override val registeredRuleIds = setOf(COMMIT)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) = gate(projectDir, false, precedingResults)
    override fun apply(projectDir: Path, precedingResults: List<PassResult>) = gate(projectDir, true, precedingResults)

    private fun gate(root: Path, write: Boolean, prior: List<PassResult>): PassResult {
        if (prior.any { it.errorCount != 0 || it.skipped.isNotEmpty() || it.fallbacks.isNotEmpty() }) {
            finishProject(root)
            return PassResult(name, emptyList(), notes = listOf(ReportNote("Publication", "Blocked by an earlier finding")),
                registeredRuleIds = registeredRuleIds)
        }
        return execute(root, write)
    }
}

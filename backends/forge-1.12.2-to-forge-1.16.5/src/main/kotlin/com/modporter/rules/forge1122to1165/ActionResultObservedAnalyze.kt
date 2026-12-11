package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.VerifiedCompilerPlan
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import java.nio.file.Path

/** Trusted native launcher supplies fresh phases directly; no CLI/default registration or receipt parser. */
internal object ActionResultObservedAnalyze {
    const val RULE="forge1122-1165.observed-actionresult-constructor-plan"
    private const val TITLE="Observed native ActionResult read-only plan"
    data class LivePair(
        val original: ActionResultObservedReadOnlyPlan.CurrentPhase,
        val proposed: ActionResultObservedReadOnlyPlan.CurrentPhase,
    )
    data class Result(val report: PipelineResult,val candidate: ActionResultObservedReadOnlyPlan.Candidate?)

    /**
     * Entry reserved for the actual trusted native-launch callbacks, not test or serialized plans.
     * No default invocation and no write side effects.
     */
    fun analyzeTrusted(selected: MigrationContext, graph: Selection, module: String, relativeSource: String,
        old: VerifiedCompilerPlan, target: VerifiedCompilerPlan, oldSdk: Path, targetSdk: Path): Result {
        val live=LivePair(
            ActionResultObservedReadOnlyPlan.CurrentPhase(old.coordinate,old.root,oldSdk,old.inputs,old::verifyCurrent),
            ActionResultObservedReadOnlyPlan.CurrentPhase(target.coordinate,target.root,targetSdk,target.inputs,target::verifyCurrent),
        )
        return analyze(old.root,selected,graph,module,relativeSource,live)
    }

    fun analyze(buildRoot: Path, selected: MigrationContext, graph: Selection,
        module: String, relativeSource: String, live: LivePair?): Result {
        require(MigrationRoutes.get(selected.route.id)==selected.route &&
            selected.route.id=="forge-1.12.2-to-forge-1.16.5" &&
            graph.source==selected.source.coordinate &&
            (selected.route.status==com.modporter.routes.RouteStatus.AVAILABLE ||
                selected.route.status==com.modporter.routes.RouteStatus.EXPERIMENTAL && selected.allowExperimental))
        val scope=graph.dependencyFirst.single {it.module.path==module}
        val root=buildRoot.toRealPath()
        val relative=Path.of(relativeSource)
        require(!relative.isAbsolute && relative.normalize()==relative && !relative.startsWith(".."))
        val input=root.resolve(relative)
        require(input.startsWith(scope.directory) && input.fileName.toString().endsWith(".java"))
        var proof: ActionResultObservedReadOnlyPlan.Candidate?=null
        fun held(reason: String)=PassResult(TITLE,emptyList(),
            refusals=listOf(RuleRefusal(RULE,input,1,reason)),registeredRuleIds=setOf(RULE))
        val pass=object: Pass {
            override val name=TITLE
            override val order=96
            override val registeredRuleIds=setOf(RULE)
            override fun apply(projectDir: Path)=held("Observed compiler plans can only be analyzed")
            override fun analyze(projectDir: Path): PassResult {
                if(live==null) return held("Live original and target JavaCompile observations were not provided by the trusted launcher")
                return try {
                    require(projectDir==scope.directory && live.original.root==root &&
                        live.original.route==selected.source.coordinate && live.proposed.route==selected.target.coordinate &&
                        live.original.compiler.link.module==module && live.proposed.compiler.link.module==module &&
                        input in live.original.compiler.sourceSha256)
                    val candidate=ActionResultObservedReadOnlyPlan.plan(live.original,live.proposed,relativeSource)
                    proof=candidate
                    val note="One "+candidate.relativePath+" postimage with "+candidate.calls+" native calls was verified read-only; no source file was changed."
                    PassResult(name,emptyList(),
                        notes=listOf(ReportNote("Observed compiler plans",note)),
                        acceptedMatches=listOf(RULE),registeredRuleIds=registeredRuleIds)
                } catch(e:Exception) {
                    held(e.message ?: "Native ActionResult plan was not verified")
                }
            }
        }
        val result=Pipeline(listOf(pass),dryRun=true,pipelineName=TITLE,migrationContext=selected)
            .analyzeObservedScope(root,scope,Pipeline.ObservedPhase.MODULE)
        return Result(result,proof)
    }
}

package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.platforms.ProjectInspector
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Ordinary read-only pipeline execution, selected only by an authenticated in-process launcher. */
internal object LootObservedAnalyze {
    const val RULE = "forge1122-1165.observed-native-loot-selector-plan"
    private const val TITLE = "Observed native Loot selector read-only plan"
    private const val ROUTE = "forge-1.12.2-to-forge-1.16.5"

    data class SelectedSource(val root:Path,val path:Path,val sha256:String,val oldCompilerAbi:Path)
    data class TargetLauncher(
        val targetRoot:Path,val ownedScratchParent:Path,
        val approvedBuildInputs:Map<Path,String>,val approvedProjection:Map<Path,String>,
        val prepare:NativeLootLiveHost.ManagedLauncher,
    )
    data class Result(val report:PipelineResult,val candidate:NativeLootCompilerPlan.Result?)

    fun analyzeTrusted(selected:MigrationContext, source:SelectedSource, target:TargetLauncher):Result {
        require(MigrationRoutes.get(ROUTE)==selected.route && selected.route.id==ROUTE &&
            selected.target.loaderVersion=="36.2.42" && selected.target.javaRelease==8 &&
            (selected.route.status==RouteStatus.AVAILABLE ||
             selected.route.status==RouteStatus.EXPERIMENTAL && selected.allowExperimental)){
            "Select the enabled exact Forge 1.12.2 to 1.16.5 route"
        }
        require(source.root.isAbsolute&&source.root.toRealPath()==source.root &&
            target.targetRoot.isAbsolute&&target.targetRoot.toRealPath()==target.targetRoot&&
            !source.root.startsWith(target.targetRoot)&&!target.targetRoot.startsWith(source.root)){
            "The original and managed target project must be independent canonical roots"
        }
        val original=ProjectInspector.inspect(source.root)
        require(original.modules.size==1&&original.modules.single().directory==source.root&&
            original.resolve()==selected.source.coordinate) {
            "The original source root lacks the exact selected single legacy loader coordinate"
        }
        val src=source.root.resolve("src/main/java")
        val file=source.path
        require(src.toRealPath()==src&&file.isAbsolute&&file.startsWith(src)&&file.toRealPath()==file&&
            Files.isRegularFile(file,NOFOLLOW_LINKS)&&file.fileName.toString().endsWith(".java"))
        val selectedFile=NativeLootLiveHost.SourceBinding(src,file,source.sha256)
        selectedFile.verify()
        var candidate:NativeLootCompilerPlan.Result?=null
        fun held(message:String)=PassResult(TITLE,emptyList(),
            refusals=listOf(RuleRefusal(RULE,file,1,message)),registeredRuleIds=setOf(RULE))
        val pass=object:Pass{
            override val name=TITLE
            override val order=96
            override val migratesBuildRoot=true
            override val registeredRuleIds=setOf(RULE)
            override fun apply(projectDir:Path)=held("Observed native loot evidence does not authorize edits")
            override fun analyze(projectDir:Path):PassResult {
                require(projectDir==source.root)
                return try {
                    NativeLootLiveHost.runBound(target.targetRoot,target.ownedScratchParent,target.approvedBuildInputs,
                        target.approvedProjection,selectedFile,80_000L,target.prepare){ live->
                        val proposal=live.verifyAndPlan(source.oldCompilerAbi,src,file)
                        require(proposal.source()==file)
                        candidate=proposal
                    }
                    val confirmed=checkNotNull(candidate)
                    PassResult(TITLE,emptyList(),notes=listOf(ReportNote("Observed native Loot selector",
                        "Verified ${confirmed.operations().size} ordered native operations for ${file.fileName}; no file was changed.")),
                        acceptedMatches=listOf(RULE),registeredRuleIds=registeredRuleIds)
                }catch(e:Exception){
                    candidate=null
                    held(e.message ?: "Native Loot compiler observation failed")
                }
            }
        }
        val report=Pipeline(listOf(pass),dryRun=true,pipelineName=TITLE,migrationContext=selected).run(source.root)
        return Result(report,candidate)
    }
}

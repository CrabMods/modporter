package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal class ForgeRegisteredVendorSoundPlay(private val property:String):ProjectScopedPass {
    private val rule="forge-typed-registered-external-sound-play"
    override val name="Forge registered external sound field"
    override val order=0
    override val abortOnErrors=false
    override val registeredRuleIds=setOf(rule)
    override fun finishProject(projectDir:Path) {}
    override fun analyze(projectDir:Path)=migrate(projectDir,false)
    override fun apply(projectDir:Path)=migrate(projectDir,true)

    private fun migrate(project:Path,write:Boolean):PassResult {
        val root=project.resolve("src/main/java").toAbsolutePath().normalize()
        if(!Files.isDirectory(root,NOFOLLOW_LINKS))return PassResult(name,emptyList())
        return try {
            val evidence=VerifiedVendorSoundRoles.admit(property)
            val graph=HistoricJavaAttribution.freezeAnchored(root)
            val plan=HistoricJavaAttribution.compile(root,evidence.oldClasspath(),graph,true,
                "Original authoritative vendor sound graph did not attribute") { units ->
                TypedVendorSoundPlay.inspect(units,evidence.old(),evidence.target(),false)
            }
            val refused=plan.sites().filter { it.reason()!=null }.map { item ->
                RuleRefusal(rule,root.resolve(item.file()),item.line(),item.reason())
            }
            val allowed=plan.sites().filter { it.edit()!=null }
            val unsupportedImports=plan.importEdits().keys-allowed.map { it.file() }.toSet()
            if(refused.isNotEmpty()||unsupportedImports.isNotEmpty()||allowed.isEmpty()){
                return PassResult(name,emptyList(),refusals=refused+unsupportedImports.map {
                    RuleRefusal(rule,root.resolve(it),1,"Old sound holder import isn't confined to a verified direct play")
                })
            }
            val substitutions=linkedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes=allowed.groupBy { it.file() }.map { (relative, items) ->
                val dest=root.resolve(relative).normalize()
                require(dest.startsWith(root))
                val beforeBytes=Files.newInputStream(dest,NOFOLLOW_LINKS).use{it.readNBytes(4_000_001)}
                val before=String(beforeBytes,StandardCharsets.UTF_8)
                require(beforeBytes.size<=4_000_000&&beforeBytes.contentEquals(before.toByteArray(StandardCharsets.UTF_8))&&
                    items.all{it.sha()==TypedDictionaryProof.textSha(before)}){"Changed original external sound file"}
                var after=before
                var limit=before.length
                val edits=items.map { it.edit() } + listOfNotNull(plan.importEdits()[relative])
                for(edit in edits.sortedByDescending { it.start() }){
                    require(edit.start()>=0&&edit.end() in (edit.start()+1)..limit&&
                        before.substring(edit.start(),edit.end())==edit.before()){"Changed or overlapping sound proof"}
                    limit=edit.start()
                    after=after.replaceRange(edit.start(),edit.end(),edit.after())
                }
                substitutions[relative]=HistoricJavaAttribution.Postimage(items.first().sha(),after)
                Change(dest,items.minOf { it.line() },"Use the same registered sound event at the native playback call",
                    before,after,Confidence.HIGH,rule)
            }
            val expected=allowed.groupingBy { it.file() to it.field() }.eachCount()
            HistoricJavaAttribution.compilePostimage(root,evidence.targetClasspath(),graph,substitutions,
                "Complete target Java after the external sound plan did not attribute") { units ->
                val target=TypedVendorSoundPlay.inspect(units,evidence.old(),evidence.target(),true)
                require(target.sites().none { it.reason()!=null } &&
                    target.sites().groupingBy { it.file() to it.field() }.eachCount()==expected){
                    "The target playback call or registry field bound differently"
                }
            }
            require(evidence==VerifiedVendorSoundRoles.admit(property)&&graph==HistoricJavaAttribution.freezeAnchored(root)){
                "Vendor sound evidence or original source changed before commit"
            }
            if(!write)return PassResult(name,changes,acceptedMatches=List(allowed.size){rule})
            val receipt=AtomicOldSourceWrites.commit(root,changes.map{
                AtomicOldSourceWrites.Pending(root.relativize(it.file),it.before,it.after)
            },graph,true)
            val actual=receipt.installed().toSet()
            PassResult(name,changes.filter{root.relativize(it.file) in actual},errors=receipt.failures(),
                acceptedMatches=allowed.filter{Path.of(it.file()) in actual}.map{rule})
        } catch (error:Exception) {
            PassResult(name,emptyList(),errors=listOf(error.message?:"Blocked vendor sound source attribution"))
        }
    }
}


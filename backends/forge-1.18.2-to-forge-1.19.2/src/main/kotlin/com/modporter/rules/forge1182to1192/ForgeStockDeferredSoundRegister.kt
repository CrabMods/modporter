package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal class ForgeStockDeferredSoundRegister(private val evidence:String): ProjectScopedPass {
    private val rule="forge-stock-deferred-sound-resource-key"
    override val name="Forge stock DeferredRegister sound key"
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
            val p=evidence.split('\t')
            require(p.size==4){"Expected exact ordered old and target Forge SDK manifests"}
            fun old()=StockDeferredSoundClasspath.admit(Path.of(p[0]),p[1],true)
            fun target()=StockDeferredSoundClasspath.admit(Path.of(p[2]),p[3],false)
            val oldCp=old()
            val targetCp=target()
            val graph=HistoricJavaAttribution.freezeAnchored(root)
            val (proposed,existing)=HistoricJavaAttribution.compile(root,oldCp,graph,true,
                "Original Forge DeferredRegister Java did not attribute") { units ->
                TypedStockDeferredSoundRegistry.inspect(units,false) to TypedStockDeferredSoundRegistry.inspect(units,true)
            }
            val allowed=proposed.filter{it.edit()!=null}
            val holds=proposed.filter{it.refusal()!=null}.map {
                RuleRefusal(rule,root.resolve(it.file()),it.line(),it.refusal())
            }
            val note=if(proposed.isEmpty())emptyList() else listOf(ReportNote(name,
                "${allowed.size} stock SoundEvent class token(s); ${holds.size} unproved static/class registration(s). " +
                    "No external class-to-registry-name inference."))
            if(allowed.isEmpty()||holds.isNotEmpty())return PassResult(name,emptyList(),notes=note,refusals=holds)
            val expected=(existing + allowed).groupingBy{it.file()}.eachCount()
            val postimages=linkedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes=allowed.groupBy{it.file()}.map{(relative,items)->
                val path=root.resolve(relative).normalize()
                require(path.startsWith(root))
                val utf=Files.newInputStream(path,NOFOLLOW_LINKS).use{it.readNBytes(4_000_001)}
                val before=String(utf,StandardCharsets.UTF_8)
                require(utf.size<=4_000_000&&utf.contentEquals(before.toByteArray(StandardCharsets.UTF_8))&&
                    items.all{it.sha()==TypedDictionaryProof.textSha(before)}){"Changed original deferred sound source"}
                var after=before
                var limit=before.length
                for(site in items.sortedByDescending{it.edit().start()}){
                    val edit=site.edit()
                    require(edit.start()>=0&&edit.end() in (edit.start()+1)..limit&&
                        before.substring(edit.start(),edit.end())==edit.before()){"Changed or overlapping deferred sound claim"}
                    limit=edit.start()
                    after=after.replaceRange(edit.start(),edit.end(),edit.replacement())
                }
                postimages[relative]=HistoricJavaAttribution.Postimage(items.first().sha(),after)
                Change(path,items.minOf{it.line()},"Use the exact Forge stock sound registry key while preserving deferred dispatch",
                    before,after,Confidence.HIGH,rule)
            }
            HistoricJavaAttribution.compilePostimage(root,targetCp,graph,postimages,
                "Complete target Java did not attribute with the stock deferred sound key") { units ->
                require(TypedStockDeferredSoundRegistry.inspect(units,true).groupingBy{it.file()}.eachCount()==expected){
                    "Target ResourceKey overload was not the exact stock sound authority"
                }
            }
            require(oldCp==old()&&targetCp==target()&&graph==HistoricJavaAttribution.freezeAnchored(root)){
                "Deferred sound source or named SDK changed before applying"
            }
            if(!write)return PassResult(name,changes,notes=note,acceptedMatches=List(allowed.size){rule})
            val outcome=AtomicOldSourceWrites.commit(root,changes.map{
                AtomicOldSourceWrites.Pending(root.relativize(it.file),it.before,it.after)
            },graph,true)
            val applied=outcome.installed().toSet()
            PassResult(name,changes.filter{root.relativize(it.file) in applied},errors=outcome.failures(),
                notes=note,acceptedMatches=allowed.filter{Path.of(it.file()) in applied}.map{rule})
        } catch(failure:Exception) {
            PassResult(name,emptyList(),errors=listOf(failure.message?:"Unproved stock DeferredRegister sound key"))
        }
    }
}


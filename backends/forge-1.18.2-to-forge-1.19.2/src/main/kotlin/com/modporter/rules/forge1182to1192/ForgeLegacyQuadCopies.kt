package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal class ForgeLegacyQuadCopies(private val evidence: String) : ProjectScopedPass {
    private val rule = "forge-legacy-stock-block-quad-copy"
    override val name = "Forge legacy BLOCK quad copier"
    override val order = 0
    override val abortOnErrors = false
    override val registeredRuleIds = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = process(projectDir,false)
    override fun apply(projectDir: Path) = process(projectDir,true)
    private fun process(projectDir: Path,write:Boolean): PassResult {
        val root=projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name,emptyList())
        return try {
            val fields=evidence.split('\t')
            require(fields.size==5) {"Expected exact old/target compiler manifests and shared renderquads distribution artifact"}
            fun binary()=QuadCopyClasspath.distribution(Path.of(fields[4]))
            fun old()=QuadCopyClasspath.admit(Path.of(fields[0]),fields[1],true)
            fun target()=QuadCopyClasspath.admit(Path.of(fields[2]),fields[3],false)
            val runtime=binary()
            val a=old()
            val b=target()
            val graph=HistoricJavaAttribution.freezeAnchored(root)
            val inspected=HistoricJavaAttribution.compile(root,a,graph,true,"Historical BLOCK quad source did not attribute") {
                LegacyQuadCopyAdmission.inspectProject(it,false)
            }
            val refusals=inspected.filter{!it.plan().onlySupportedSourceUses()}.map{
                RuleRefusal(rule,root.resolve(it.file()),1,"Legacy transformer is not a closed fresh local used only for exact processMany")
            }
            if(inspected.isEmpty()||refusals.isNotEmpty())return PassResult(name,emptyList(),refusals=refusals)
            val posts=linkedMapOf<String,HistoricJavaAttribution.Postimage>()
            val changes=inspected.map { item ->
                val path=root.resolve(item.file()).normalize()
                require(path.startsWith(root)){"Unanchored quad source"}
                val original=Files.newInputStream(path,NOFOLLOW_LINKS).use{it.readNBytes(4_000_001)}
                val before=original.toString(Charsets.UTF_8)
                require(original.size<=4_000_000 && original.contentEquals(before.toByteArray(Charsets.UTF_8)) &&
                  item.sha()==TypedDictionaryProof.textSha(before)){"Quad source changed"}
                val p=item.plan()
                val edits=p.oldTypeTokens().map{it to LegacyQuadCopyAdmission.COMPAT}+p.oldImports().map{it to ""}
                var end=before.length
                var after=before
                for((span,value) in edits.sortedByDescending{it.first.start()}) {
                    val x=Math.toIntExact(span.start())
                    val y=Math.toIntExact(span.end())
                    require(x in 0 until y && y<=end){"Overlapping quad source spans"}
                    after=after.replaceRange(x,y,value)
                    end=x
                }
                posts[item.file()]=HistoricJavaAttribution.Postimage(item.sha(),after)
                Change(path,1,"Preserve legacy quad vertex words and copy ordering using the versioned renderquads runtime",
                    before,after,Confidence.HIGH,rule)
            }
            fun shape(batch: List<LegacyQuadCopyAdmission.FilePlan>)=batch.associate{it.file() to it.plan().callCounts()}
            val expected=shape(inspected)
            HistoricJavaAttribution.compilePostimage(root,b,graph,posts,"Target quad scopes did not attribute to exact renderquads runtime") {
                val landed=LegacyQuadCopyAdmission.inspectProject(it,true)
                require(landed.all{it.plan().onlySupportedSourceUses()} && shape(landed)==expected){"Target quad ownership or calls changed"}
            }
            require(a==old() && b==target() && runtime==binary() && graph==HistoricJavaAttribution.freezeAnchored(root)){"Quad proof changed before apply"}
            if(!write)return PassResult(name,changes,acceptedMatches=inspected.map{rule})
            val outcome=AtomicOldSourceWrites.commit(root,changes.map{
                AtomicOldSourceWrites.Pending(root.relativize(it.file),it.before,it.after)
            },graph,true)
            val installed=outcome.installed().toSet()
            PassResult(name,changes.filter{root.relativize(it.file) in installed},errors=outcome.failures(),
                acceptedMatches=inspected.filter{Path.of(it.file()) in installed}.map{rule})
        } catch(e:Exception){
            PassResult(name,emptyList(),errors=listOf(e.message?:"Unproved legacy BLOCK quad copies"))
        }
    }
}

package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The original and full proposed target graphs both need native Java attribution. */
internal class ForgeCommittedBlockRoundTrip(private val evidence: String) : ProjectScopedPass {
    private val rule = "forge-typed-committed-block-round-trip"
    override val name = "Forge committed block lookup round trip"
    override val order = 0
    override val abortOnErrors = false
    override fun finishProject(projectDir: Path) {}
    override val registeredRuleIds = setOf(rule)
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, write: Boolean): PassResult {
        val root=project.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name,emptyList())
        return try {
            val parts=evidence.split('\t')
            require(parts.size==4) { "Expected original and target ordered committed-block manifests" }
            fun old()=CommittedBlockRoundTripClasspath.admit(Path.of(parts[0]),parts[1],true)
            fun target()=CommittedBlockRoundTripClasspath.admit(Path.of(parts[2]),parts[3],false)
            val oldCp=old()
            val targetCp=target()
            val graph=HistoricJavaAttribution.freezeAnchored(root)
            val (sites,current)=HistoricJavaAttribution.compile(root,oldCp,graph,true,
                "Original named Forge block graph was not proved") { units ->
                TypedCommittedBlockRoundTrip.inspect(units) to TypedCommittedBlockRoundTrip.emittedBindings(units)
            }
            val candidates=sites.filter { it.authorized() }
            val holds=sites.filterNot { it.authorized() }.map { site ->
                RuleRefusal(rule,root.resolve(site.file()),site.line(),site.reason())
            }
            val notes=if (sites.isEmpty()) emptyList() else listOf(ReportNote(name,
                "${candidates.size} adjacent lookup/read candidate(s), ${holds.size} open or unproved value(s); " +
                    "the selected transaction needs a fully attributed target Java graph."))
            if (holds.isNotEmpty()||candidates.isEmpty())
                return PassResult(name,emptyList(),notes=notes,refusals=holds)
            val expected=current.toMutableMap()
            val postimages=linkedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes=candidates.groupBy { it.file() }.map { (relative,group) ->
                val file=root.resolve(relative).normalize()
                require(file.startsWith(root))
                val bytes=Files.newInputStream(file,NOFOLLOW_LINKS).use { it.readNBytes(4_000_001) }
                val before=String(bytes,StandardCharsets.UTF_8)
                require(bytes.size<=4_000_000 && bytes.contentEquals(before.toByteArray(StandardCharsets.UTF_8)) &&
                    group.all { it.sha()==TypedDictionaryProof.textSha(before) }) { "Changed committed block input text" }
                var after=before
                var limit=before.length
                for (site in group.sortedByDescending { it.span().start() }) {
                    val edit=site.span()
                    require(edit.start()>=0&&edit.end() in (edit.start()+1)..limit &&
                        edit.before()==before.substring(edit.start(),edit.end())) { "Changed or overlapping registry read" }
                    limit=edit.start()
                    after=after.replaceRange(edit.start(),edit.end(),edit.after())
                }
                expected[relative]=(expected[relative]?:0)+group.size
                postimages[relative]=HistoricJavaAttribution.Postimage(group.first().sha(),after)
                Change(file,group.minOf { it.line() },"Use the native inverse key of the same committed block",
                    before,after,Confidence.HIGH,rule)
            }
            HistoricJavaAttribution.compilePostimage(root,targetCp,graph,postimages,
                "Complete target Java after the committed block plans did not attribute") { units ->
                require(expected==TypedCommittedBlockRoundTrip.emittedBindings(units)) { "Target inverse block call did not bind to the native role" }
            }
            require(oldCp==old()&&targetCp==target()&&graph==HistoricJavaAttribution.freezeAnchored(root)) {
                "Committed block source or named SDK changed before applying the transaction"
            }
            if(!write)return PassResult(name,changes,notes=notes,acceptedMatches=List(candidates.size){rule})
            val result=AtomicOldSourceWrites.commit(root,changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file),it.before,it.after)
            },graph,true)
            val actual=result.installed().toSet()
            val retained=changes.filter { root.relativize(it.file) in actual }
            PassResult(name,retained,errors=result.failures(),notes=notes,acceptedMatches=candidates.filter {
                Path.of(it.file()) in actual }.map { rule })
        } catch (failure: Exception) {
            PassResult(name,emptyList(),errors=listOf(failure.message?:"Committed block proof failed"))
        }
    }
}


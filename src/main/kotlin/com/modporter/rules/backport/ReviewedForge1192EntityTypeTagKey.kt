package com.modporter.rules.backport

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.core.provenance.VerifiedJavaNativeSpans
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe
import com.modporter.routes.ReviewedRouteRuleScope
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Pure source rewrite after paired, closed authentic compiler scopes. No runtime installed or evidence imported. */
internal class ReviewedForge1192EntityTypeTagKey private constructor(
    private val source: Path,
    private val nativeSource: Map<String,String>,
    private val staged: Path,
    private val nativeStaged: Map<String,String>,
    private val scopedEdits: List<ScopeEdit>,
    private val analysisGroup: Boolean,
    private val structure: Boolean,
) : ReviewedRouteRuleScope {
    override val name = if (structure) "Reviewed stock structure TagKey" else "Reviewed stock entity-type TagKey"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = !analysisGroup
    private data class ScopeEdit(val file: String, val before: String, val projected: String, val line: Int)
    private val ruleId = if(structure) STRUCTURE_RULE else RULE_ID
    override val registeredRuleIds = setOf(ruleId)
    private var applied = false
    private fun verifyInputs() {
        require(inventory(source)==nativeSource && inventory(staged)==nativeStaged) {
            "Reviewed original or staged entity-type TagKey scope Java graph changed"
        }
    }
    private fun accepted(p: Path): PassResult {
        val match = RuleExecution()
        scopedEdits.forEach { match.match(ruleId,p.resolve(it.file),it.line).accept() }
        return match.recordIn(PassResult(name,scopedEdits.map { e -> Change(p.resolve(e.file),e.line,
            "Use the existing native ${if(structure) "STRUCTURE" else "ENTITY_TYPE"} tag registry anchor",
            e.before,e.projected,Confidence.HIGH,ruleId) },notes=listOf(
            if(structure)
                ReportNote("Native structure TagKey", "Exact native ResourceKey<Registry<Structure>> and TagKey.create; no datapack tag membership or other registry role changed.")
            else
                ReportNote("Native entity-type TagKey", "Exact native ResourceKey<Registry<EntityType<?>>> and TagKey.create; no datapack tag membership or other registry role changed.")
        )))
    }
    override fun analyze(projectDir: Path): PassResult {
        require(physical(projectDir)==source) { "Reviewed entity-type TagKey scope analysis requires the original source" }
        verifyInputs()
        return accepted(source)
    }
    override fun apply(projectDir: Path): PassResult {
        require(!analysisGroup) { "Grouped ENTITY_TYPE tag certificates are analysis-only" }
        val edit=scopedEdits.single()
        val dest=physical(projectDir)
        require(dest!=source&&dest!=staged&&!dest.startsWith(source)&&!dest.startsWith(staged)&&
          !source.startsWith(dest)&&!staged.startsWith(dest)&&inventory(dest)==nativeSource) {
            "Reviewed entity-type TagKey scope requires a fresh matching copied output workspace"
        }
        verifyInputs()
        val out=dest.resolve(edit.file)
        val replacement=Files.createTempFile(out.parent,".modporter-entity-type-tag-key-",".tmp")
        try {
            Files.write(replacement,edit.projected.toByteArray(UTF_8))
            Files.move(replacement,out,ATOMIC_MOVE,REPLACE_EXISTING)
        } finally { Files.deleteIfExists(replacement) }
        applied=true
        return accepted(dest)
    }
    override fun finishProject(projectDir: Path) = Unit
    override fun verifyFinalOutput(projectDir: Path) {
        val targetEnv=ReviewedForge1192DimensionKey.TARGET_ENVELOPE.mapValues {
            ReviewedForge1192DimensionKey.sha(it.value.toByteArray(UTF_8))
        }
        require(applied && inventory(physical(projectDir))==nativeStaged+targetEnv) {
            "Later pipeline changes do not match the reviewed entity-type TagKey scope workspace"
        }
        verifyInputs()
    }

    companion object {
        private const val RULE_ID = "forge1192-reviewed-entity-type-tag-key"
        private const val HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_ENTITY_TYPE_TAG_KEY"
        private const val STRUCTURE_HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_STRUCTURE_TAG_KEY"
        private const val STRUCTURE_RULE = "forge1192-reviewed-structure-tag-key"
        private const val STRUCTURE_MODERN = "36299d272205a755a6ef122a88ad64443f2ec0896e6168d1ad82f2a2624717f1"
        private const val GROUP_HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_ENTITY_TYPE_TAG_KEY_GROUP"
        private const val MODERN = "f586456bf8723029d237c5b8e40273a4eb6406a4d95f825ad568daf7bfffba0a"
        private const val LEGACY = "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"
        private const val ROOT = "src/main/java"
        private val HASH = Regex("[a-f0-9]{64}")
        private fun physical(p: Path) = ReviewedForge1192DimensionKey.physical(p)
        private fun inventory(p: Path) = ReviewedForge1192DimensionKey.readClosedProject(p)
            .mapValues { ReviewedForge1192DimensionKey.sha(it.value) }

        private fun bounded(p: Path, src: Path, limit: Long): Path = physical(p).also { x ->
            require(!x.startsWith(src) && Files.isRegularFile(x, NOFOLLOW_LINKS) && Files.size(x) in 1..limit) {
                "Expected a physical independent compiler input"
            }
        }

        fun selects(p: Path, src: Path): Boolean = Files.newBufferedReader(bounded(p,physical(src),16384),UTF_8)
            .use { it.readLine() in setOf(HEADER,GROUP_HEADER,STRUCTURE_HEADER) }

        fun load(p: Path, src: Path, allowAnalysisOnly: Boolean): ReviewedForge1192EntityTypeTagKey {
            val source = physical(src)
            val lines = Files.readAllLines(bounded(p,source,16384),UTF_8)
            val structure=lines.firstOrNull()==STRUCTURE_HEADER
            val scope=if(structure) Forge1192EntityTypeTagKey.Scope.STRUCTURE else Forge1192EntityTypeTagKey.Scope.ENTITY_TYPE
            val grouped = lines.firstOrNull() == GROUP_HEADER
            require(!grouped || allowAnalysisOnly) { "Grouped ENTITY_TYPE tag certificates are analysis-only" }
            require(lines.size in 7..23 && lines.firstOrNull() in setOf(HEADER,GROUP_HEADER,STRUCTURE_HEADER)) { "Incomplete entity-type tag native proof manifest" }
            val verifiedSource = linkedMapOf<String,String>()
            val external = linkedMapOf<String,Path>()
            for (row in lines.drop(1)) {
                val parts = row.split('\t')
                when (parts.first()) {
                    "file" -> require(parts.size == 3 && HASH.matches(parts[1]) &&
                        verifiedSource.putIfAbsent(parts[2],parts[1]) == null) { "Invalid or duplicate source snapshot" }
                    "staged", "modern-classpath", "target-classpath" -> require(parts.size == 2 &&
                        external.putIfAbsent(parts[0],Path.of(parts[1])) == null) { "Invalid or duplicate role manifest" }
                    else -> throw IllegalArgumentException("Unreviewed entity-type tag native manifest record")
                }
            }
            val staged = physical(requireNotNull(external["staged"]))
            require(!source.startsWith(staged) && !staged.startsWith(source)) { "Expected an independent pre-staged compiler tree" }
            val srcFiles = ReviewedForge1192DimensionKey.readClosedProject(source)
            val targetFiles = ReviewedForge1192DimensionKey.readClosedProject(staged)
            require(srcFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) } == verifiedSource &&
                srcFiles.keys==targetFiles.keys) { "Unreviewed original or staged entity-type tag graph change" }
            require(ReviewedForge1192DimensionKey.SOURCE_ENVELOPE.all { (path,text) ->
                srcFiles[path]?.contentEquals(text.toByteArray(UTF_8)) == true
            }) { "Unreviewed compiler source roots/build envelope" }
            fun libs(key: String, digest: String): List<Artifact> {
                val list = Files.readAllLines(bounded(requireNotNull(external[key]),source,262144),UTF_8).map {
                    val f=it.split('\t')
                    require(f.size==2 && HASH.matches(f[0])) { "Invalid pinned Java artifact record" }
                    val artifact=bounded(Path.of(f[1]),source,268435456)
                    require(!artifact.startsWith(staged)) { "Compiler dependency aliases the staged project" }
                    Artifact(artifact,f[0])
                }
                require(list.size in 1..256 && list[0].sha256()==digest) { "Wrong verified entity-type tag native SDK" }
                return list
            }
            val modernCp = libs("modern-classpath", if (structure) STRUCTURE_MODERN else MODERN)
            val targetCp = libs("target-classpath", LEGACY)
            val selection=srcFiles.filter { (f, a)->!a.contentEquals(targetFiles.getValue(f)) }.toSortedMap()
            require(if(grouped) selection.size in 2..8 else selection.size==1) {
                "Expected a bounded complete staged entity-type TagKey scope graph"
            }
            val plans=selection.map { (file,bytes) ->
                require(file.startsWith("$ROOT/")&&file.endsWith(".java")) { "Entity-type TagKey proof cannot change the build envelope" }
                val before=bytes.toString(UTF_8)
                val plan=Forge1192EntityTypeTagKey.stage(file,before,scope)
                require(targetFiles.getValue(file).contentEquals(plan.target().toByteArray(UTF_8))) {
                    "Staged entity-type TagKey scope bytes differ from the closed plan"
                }
                ScopeEdit(file,before,plan.target(),plan.firstLine()) to plan
            }
            fun prove(root: Path, cp: List<Artifact>, probes: List<Probe>, isTarget:Boolean)=
                VerifiedJavaNativeSpans.prove(root,listOf(root.resolve(ROOT)),cp,
                    Forge1192EntityTypeTagKey.owners(cp,isTarget,scope),probes)
            val original=plans.flatMap { it.second.original() }
            val legacy=plans.flatMap { it.second.legacy() }
            val a=prove(source,modernCp,original,false)
            val b=prove(staged,targetCp,legacy,true)
            require(Forge1192EntityTypeTagKey.complete(a.proven(),original,scope) &&
                Forge1192EntityTypeTagKey.complete(b.proven(),legacy,scope)) {
                "Unsupported exact nominal entity-type TagKey registry role"
            }
            val stagedHashes=targetFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) }
            require(inventory(source)==verifiedSource && inventory(staged)==stagedHashes) {
                "Original or staged entity-type tag graph drifted during paired compile"
            }
            return ReviewedForge1192EntityTypeTagKey(source,verifiedSource,staged,stagedHashes,plans.map { it.first },grouped,structure)
        }
    }
}

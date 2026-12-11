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
internal class ReviewedForge1192NativeSoundLineage private constructor(
    private val source: Path,
    private val nativeSource: Map<String,String>,
    private val staged: Path,
    private val nativeStaged: Map<String,String>,
    private val file: String,
    private val before: String,
    private val projected: String,
    private val line: Int,
) : ReviewedRouteRuleScope {
    override val name = "Reviewed native sound-holder lookup lineage"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(RULE_ID)
    private var applied = false
    private fun verifyInputs() {
        require(inventory(source)==nativeSource && inventory(staged)==nativeStaged) {
            "Reviewed original or staged native sound-holder scope Java graph changed"
        }
    }
    private fun accepted(p: Path): PassResult {
        val match = RuleExecution()
        match.match(RULE_ID,p.resolve(file),line).accept()
        return match.recordIn(PassResult(name,listOf(Change(p.resolve(file),line,
            "Use old native sound registry while retaining the complete typed holder lookup",
            before,projected,Confidence.HIGH,RULE_ID)),notes=listOf(
            ReportNote("Native sound-holder lookup", "Only a private Holder<SoundEvent> lineage with native get/getResourceKey/getHolderOrThrow uses the older registry field. Dynamic registry, Reference return, playback and tags are outside this scope.")
        )))
    }
    override fun analyze(projectDir: Path): PassResult {
        require(physical(projectDir)==source) { "Reviewed native sound-holder scope analysis requires the original source" }
        verifyInputs()
        return accepted(source)
    }
    override fun apply(projectDir: Path): PassResult {
        val dest=physical(projectDir)
        require(dest!=source&&dest!=staged&&!dest.startsWith(source)&&!dest.startsWith(staged)&&
          !source.startsWith(dest)&&!staged.startsWith(dest)&&inventory(dest)==nativeSource) {
            "Reviewed native sound-holder scope requires a fresh matching copied output workspace"
        }
        verifyInputs()
        val out=dest.resolve(file)
        val replacement=Files.createTempFile(out.parent,".modporter-sound-lineage-",".tmp")
        try {
            Files.write(replacement,projected.toByteArray(UTF_8))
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
            "Later pipeline changes do not match the reviewed native sound-holder scope workspace"
        }
        verifyInputs()
    }

    companion object {
        private const val RULE_ID = "forge1192-reviewed-native-sound-lineage"
        private const val HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_SOUND_LINEAGE"
        private const val MODERN = "36299d272205a755a6ef122a88ad64443f2ec0896e6168d1ad82f2a2624717f1"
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
            .use { it.readLine() == HEADER }

        fun load(p: Path, src: Path): ReviewedForge1192NativeSoundLineage {
            val source = physical(src)
            val lines = Files.readAllLines(bounded(p,source,16384),UTF_8)
            require(lines.size in 7..23 && lines.firstOrNull() == HEADER) { "Incomplete native sound-holder proof manifest" }
            val verifiedSource = linkedMapOf<String,String>()
            val external = linkedMapOf<String,Path>()
            for (row in lines.drop(1)) {
                val parts = row.split('\t')
                when (parts.first()) {
                    "file" -> require(parts.size == 3 && HASH.matches(parts[1]) &&
                        verifiedSource.putIfAbsent(parts[2],parts[1]) == null) { "Invalid or duplicate source snapshot" }
                    "staged", "modern-classpath", "target-classpath" -> require(parts.size == 2 &&
                        external.putIfAbsent(parts[0],Path.of(parts[1])) == null) { "Invalid or duplicate role manifest" }
                    else -> throw IllegalArgumentException("Unreviewed native sound-holder manifest record")
                }
            }
            val staged = physical(requireNotNull(external["staged"]))
            require(!source.startsWith(staged) && !staged.startsWith(source)) { "Expected an independent pre-staged compiler tree" }
            val srcFiles = ReviewedForge1192DimensionKey.readClosedProject(source)
            val targetFiles = ReviewedForge1192DimensionKey.readClosedProject(staged)
            require(srcFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) } == verifiedSource &&
                srcFiles.keys==targetFiles.keys) { "Unreviewed original or staged sound-holder graph change" }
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
                require(list.size in 1..256 && list[0].sha256()==digest) { "Wrong verified native sound-holder SDK" }
                return list
            }
            val modernCp = libs("modern-classpath", MODERN)
            val targetCp = libs("target-classpath", LEGACY)
            val selection=srcFiles.filter { (f, a)->!a.contentEquals(targetFiles.getValue(f)) }.entries.singleOrNull()
            requireNotNull(selection) { "Expected one staged plain Java edit in the reviewed native sound-holder scope graph" }
            val file=selection.key
            require(file.startsWith("$ROOT/")&&file.endsWith(".java")) { "Criterion proof cannot change the build envelope" }
            val before=selection.value.toString(UTF_8)
            val plan=Forge1192NativeSoundLineage.stage(file,before)
            require(targetFiles.getValue(file).contentEquals(plan.target().toByteArray(UTF_8))) {
                "Staged native sound-holder scope bytes differ from the closed plan"
            }
            fun prove(root: Path, cp: List<Artifact>, probes: List<Probe>, isTarget:Boolean)=
                VerifiedJavaNativeSpans.prove(root,listOf(root.resolve(ROOT)),cp,
                    Forge1192NativeSoundLineage.owners(cp,isTarget),probes)
            val a=prove(source,modernCp,plan.original(),false)
            val b=prove(staged,targetCp,plan.legacy(),true)
            fun complete(result: List<VerifiedJavaNativeSpans.SpanProof>, probes: List<Probe>,
                         target: Boolean): Boolean =
                result.size == probes.size && result.all { proved ->
                    when (proved.site().memberName()) {
                        "SOUND_EVENT" -> proved.fullyPinnedNominalType().orElse("") ==
                            "net.minecraft.core.Registry<net.minecraft.sounds.SoundEvent>"
                        "get" -> proved.erasedReturnOrFieldType() == "java.lang.Object"
                        "getResourceKey" -> proved.erasedReturnOrFieldType() == "java.util.Optional"
                        "getHolderOrThrow" -> proved.erasedReturnOrFieldType() ==
                            if (target) "net.minecraft.core.Holder" else "net.minecraft.core.Holder.Reference"
                        else -> false
                    }
                }
            require(complete(a.proven(),plan.original(),false) && complete(b.proven(),plan.legacy(),true)) {
                "Unsupported native sound registry role or reference contract"
            }
            val stagedHashes=targetFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) }
            require(inventory(source)==verifiedSource && inventory(staged)==stagedHashes) {
                "Original or staged sound-holder graph drifted during paired compile"
            }
            return ReviewedForge1192NativeSoundLineage(source,verifiedSource,staged,stagedHashes,file,before,plan.target(),
                plan.firstLine())
        }
    }
}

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
internal class ReviewedForge1192OrderedBlockBounds private constructor(
    private val source: Path,
    private val nativeSource: Map<String,String>,
    private val staged: Path,
    private val nativeStaged: Map<String,String>,
    private val file: String,
    private val before: String,
    private val projected: String,
    private val line: Int,
) : ReviewedRouteRuleScope {
    override val name = "Reviewed native ordered AABB BlockPos"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(RULE_ID)
    private var applied = false
    private fun verifyInputs() {
        require(inventory(source)==nativeSource && inventory(staged)==nativeStaged) {
            "Reviewed original or staged native ordered AABB BlockPos scope Java graph changed"
        }
    }
    private fun accepted(p: Path): PassResult {
        val match = RuleExecution()
        match.match(RULE_ID,p.resolve(file),line).accept()
        return match.recordIn(PassResult(name,listOf(Change(p.resolve(file),line,
            "Read three native AABB fields before the equivalent BlockPos allocation",
            before,projected,Confidence.HIGH,RULE_ID)),notes=listOf(
            ReportNote("Native ordered AABB BlockPos", "Keeps each exact instance field read in the caller and in source order, before the legacy native allocation. Direct block-local corners only.")
        )))
    }
    override fun analyze(projectDir: Path): PassResult {
        require(physical(projectDir)==source) { "Reviewed native ordered AABB BlockPos scope analysis requires the original source" }
        verifyInputs()
        return accepted(source)
    }
    override fun apply(projectDir: Path): PassResult {
        val dest=physical(projectDir)
        require(dest!=source&&dest!=staged&&!dest.startsWith(source)&&!dest.startsWith(staged)&&
          !source.startsWith(dest)&&!staged.startsWith(dest)&&inventory(dest)==nativeSource) {
            "Reviewed native ordered AABB BlockPos scope requires a fresh matching copied output workspace"
        }
        verifyInputs()
        val out=dest.resolve(file)
        val replacement=Files.createTempFile(out.parent,".modporter-ordered-block-bounds-",".tmp")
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
            "Later pipeline changes do not match the reviewed native ordered AABB BlockPos scope workspace"
        }
        verifyInputs()
    }

    companion object {
        private const val RULE_ID = "forge1192-reviewed-ordered-block-bounds"
        private const val HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_ORDERED_AABB_BLOCKPOS"
        private const val MODERN = "a7f17ba752d4716ea884a061fc7f1b1727c1f04902ae9b810ffd1b04beaf7fc6"
        private const val MODERN_POS = "ab9189cdae65eae48281832ec2ad28435d5bffa7c4aa195fe092ff21344927a2"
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

        fun load(p: Path, src: Path): ReviewedForge1192OrderedBlockBounds {
            val source = physical(src)
            val lines = Files.readAllLines(bounded(p,source,16384),UTF_8)
            require(lines.size in 7..23 && lines.firstOrNull() == HEADER) { "Incomplete native ordered AABB BlockPos proof manifest" }
            val verifiedSource = linkedMapOf<String,String>()
            val external = linkedMapOf<String,Path>()
            for (row in lines.drop(1)) {
                val parts = row.split('\t')
                when (parts.first()) {
                    "file" -> require(parts.size == 3 && HASH.matches(parts[1]) &&
                        verifiedSource.putIfAbsent(parts[2],parts[1]) == null) { "Invalid or duplicate source snapshot" }
                    "staged", "modern-classpath", "target-classpath" -> require(parts.size == 2 &&
                        external.putIfAbsent(parts[0],Path.of(parts[1])) == null) { "Invalid or duplicate role manifest" }
                    else -> throw IllegalArgumentException("Unreviewed native ordered AABB BlockPos manifest record")
                }
            }
            val staged = physical(requireNotNull(external["staged"]))
            require(!source.startsWith(staged) && !staged.startsWith(source)) { "Expected an independent pre-staged compiler tree" }
            val srcFiles = ReviewedForge1192DimensionKey.readClosedProject(source)
            val targetFiles = ReviewedForge1192DimensionKey.readClosedProject(staged)
            require(srcFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) } == verifiedSource &&
                srcFiles.keys==targetFiles.keys) { "Unreviewed original or staged ordered AABB BlockPos graph change" }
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
                require(list.size in 1..256 && list[0].sha256()==digest) { "Wrong verified native ordered AABB BlockPos SDK" }
                return list
            }
            val modernCp = libs("modern-classpath", MODERN)
            require(modernCp.getOrNull(1)?.sha256()==MODERN_POS) { "Wrong verified native BlockPos source SDK" }
            val targetCp = libs("target-classpath", LEGACY)
            val selection=srcFiles.filter { (f, a)->!a.contentEquals(targetFiles.getValue(f)) }.entries.singleOrNull()
            requireNotNull(selection) { "Expected one staged plain Java edit in the reviewed native ordered AABB BlockPos scope graph" }
            val file=selection.key
            require(file.startsWith("$ROOT/")&&file.endsWith(".java")) { "Ordered AABB BlockPos proof cannot change the build envelope" }
            val before=selection.value.toString(UTF_8)
            srcFiles.filterKeys { it.startsWith("$ROOT/") && it.endsWith(".java") }.forEach { (p, bytes) ->
                Forge1192OrderedBlockBounds.checkDecls(bytes.toString(UTF_8),p==file)
            }
            val plan=Forge1192OrderedBlockBounds.stage(file,before)
            require(targetFiles.getValue(file).contentEquals(plan.target().toByteArray(UTF_8))) {
                "Staged native ordered AABB BlockPos scope bytes differ from the closed plan"
            }
            val box = "net.minecraft.world.phys.AABB"
            val pos = "net.minecraft.core.BlockPos"
            fun prove(root: Path, cp: List<Artifact>, sites: List<Probe>, legacy: Boolean) =
                VerifiedJavaNativeSpans.prove(root,listOf(root.resolve(ROOT)),cp,
                    listOf(Owner(box,cp[0].sha256()),Owner(pos,cp[if (legacy) 0 else 1].sha256())),sites)
            val a=prove(source,modernCp,plan.original(),false)
            val b=prove(staged,targetCp,plan.legacy(),true)
            require(a.proven().map { it.site() }.toSet()==plan.original().toSet() &&
                b.proven().map { it.site() }.toSet()==plan.legacy().toSet() &&
                (a.proven()+b.proven()).all {
                    if (it.site().ownerBinaryName()==box) it.erasedReturnOrFieldType()=="double"
                    else it.erasedReturnOrFieldType()==pos
                }) { "Unsupported native AABB fields or BlockPos construction" }
            VerifyOrderedBoundsJdk.prove(source.resolve(ROOT),source.resolve(file),modernCp,plan.mathOriginal(),plan.offsetOriginal())
            VerifyOrderedBoundsJdk.prove(staged.resolve(ROOT),staged.resolve(file),targetCp,plan.mathLegacy(),plan.offsetLegacy())
            val stagedHashes=targetFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) }
            require(inventory(source)==verifiedSource && inventory(staged)==stagedHashes) {
                "Original or staged ordered AABB BlockPos graph drifted during paired compile"
            }
            return ReviewedForge1192OrderedBlockBounds(source,verifiedSource,staged,stagedHashes,file,before,plan.target(),
                plan.firstLine())
        }
    }
}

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
internal class ReviewedForge1192ParticleRegister private constructor(
    private val source: Path,
    private val nativeSource: Map<String,String>,
    private val staged: Path,
    private val nativeStaged: Map<String,String>,
    private val file: String,
    private val before: String,
    private val projected: String,
    private val line: Int,
) : ReviewedRouteRuleScope {
    override val name = "Reviewed native particle event registration"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(RULE_ID)
    private var applied = false
    private fun verifyInputs() {
        require(inventory(source)==nativeSource && inventory(staged)==nativeStaged) {
            "Reviewed original or staged native particle event registration scope Java graph changed"
        }
    }
    private fun accepted(p: Path): PassResult {
        val match = RuleExecution()
        match.match(RULE_ID,p.resolve(file),line).accept()
        return match.recordIn(PassResult(name,listOf(Change(p.resolve(file),line,
            "Restore exact legacy Forge particle registration overload",
            before,projected,Confidence.HIGH,RULE_ID)),notes=listOf(
            ReportNote("Native particle registration", "The source label selects the legacy overload for the same two ordered arguments on a freshly constructed native event. This does not certify event dispatch or client rendering.")
        )))
    }
    override fun analyze(projectDir: Path): PassResult {
        require(physical(projectDir)==source) { "Reviewed native particle event registration scope analysis requires the original source" }
        verifyInputs()
        return accepted(source)
    }
    override fun apply(projectDir: Path): PassResult {
        val dest=physical(projectDir)
        require(dest!=source&&dest!=staged&&!dest.startsWith(source)&&!dest.startsWith(staged)&&
          !source.startsWith(dest)&&!staged.startsWith(dest)&&inventory(dest)==nativeSource) {
            "Reviewed native particle event registration scope requires a fresh matching copied output workspace"
        }
        verifyInputs()
        val out=dest.resolve(file)
        val replacement=Files.createTempFile(out.parent,".modporter-particle-register-",".tmp")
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
            "Later pipeline changes do not match the reviewed native particle event registration scope workspace"
        }
        verifyInputs()
    }

    companion object {
        private const val RULE_ID = "forge1192-reviewed-particle-event-register"
        private const val HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_PARTICLE_EVENT_REGISTER"
        private const val MODERN = "a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c"
        private const val LEGACY = "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"
        private const val CLIENT = "c0baecea567643d6068950df41195924655d5cba064572bf02a1f32d5dc82356"
        private const val COMMON = "cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2"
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

        fun load(p: Path, src: Path): ReviewedForge1192ParticleRegister {
            val source = physical(src)
            val lines = Files.readAllLines(bounded(p,source,16384),UTF_8)
            require(lines.size in 7..23 && lines.firstOrNull() == HEADER) { "Incomplete native particle event registration proof manifest" }
            val verifiedSource = linkedMapOf<String,String>()
            val external = linkedMapOf<String,Path>()
            for (row in lines.drop(1)) {
                val parts = row.split('\t')
                when (parts.first()) {
                    "file" -> require(parts.size == 3 && HASH.matches(parts[1]) &&
                        verifiedSource.putIfAbsent(parts[2],parts[1]) == null) { "Invalid or duplicate source snapshot" }
                    "staged", "modern-classpath", "target-classpath" -> require(parts.size == 2 &&
                        external.putIfAbsent(parts[0],Path.of(parts[1])) == null) { "Invalid or duplicate role manifest" }
                    else -> throw IllegalArgumentException("Unreviewed native particle event registration manifest record")
                }
            }
            val staged = physical(requireNotNull(external["staged"]))
            require(!source.startsWith(staged) && !staged.startsWith(source)) { "Expected an independent pre-staged compiler tree" }
            val srcFiles = ReviewedForge1192DimensionKey.readClosedProject(source)
            val targetFiles = ReviewedForge1192DimensionKey.readClosedProject(staged)
            require(srcFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) } == verifiedSource &&
                srcFiles.keys==targetFiles.keys) { "Unreviewed original or staged particle event registration graph change" }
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
                require(list.size in 1..256 && list[0].sha256()==digest) { "Wrong verified native particle event registration SDK" }
                return list
            }
            val modernCp = libs("modern-classpath", CLIENT).also { libs ->
                require(libs.map { it.sha256() }.take(3)==listOf(CLIENT,COMMON,MODERN)) {"Wrong particle client/Forge compiler authority"}
            }
            val targetCp = libs("target-classpath", LEGACY)
            val selection=srcFiles.filter { (f, a)->!a.contentEquals(targetFiles.getValue(f)) }.entries.singleOrNull()
            requireNotNull(selection) { "Expected one staged plain Java edit in the reviewed native particle event registration scope graph" }
            val file=selection.key
            require(file.startsWith("$ROOT/")&&file.endsWith(".java")) { "Particle registration proof cannot change the build envelope" }
            for ((path, data) in srcFiles) if (path != file && path.startsWith("$ROOT/") && path.endsWith(".java"))
                Forge1192ReviewedParticleRegister.checkUnselected(data.toString(UTF_8))
            val before=selection.value.toString(UTF_8)
            val plan=Forge1192ReviewedParticleRegister.stage(file,before)
            require(targetFiles.getValue(file).contentEquals(plan.source().toByteArray(UTF_8))) {
                "Staged particle event registration bytes differ from the closed plan"
            }
            fun prove(root: Path, cp: List<Artifact>, sites: List<Probe>, legacy: Boolean): VerifiedJavaNativeSpans.Result {
                val forge=if(legacy) LEGACY else MODERN
                require(cp.count { it.sha256()==forge }==1) { "Missing exact native Forge particle event authority" }
                val pinned=listOf(Owner("net.minecraftforge.client.event.RegisterParticleProvidersEvent",forge))
                return VerifiedJavaNativeSpans.prove(root,listOf(root.resolve(ROOT)),cp,pinned,sites)
            }
            val a=prove(source,modernCp,plan.modern(),false)
            val b=prove(staged,targetCp,plan.target(),true)
            require(a.proven().map { it.site() }.toSet()==plan.modern().toSet() &&
                b.proven().map { it.site() }.toSet()==plan.target().toSet()) {
                "Unsupported native particle event or overload"
            }
            val stagedHashes=targetFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) }
            require(inventory(source)==verifiedSource && inventory(staged)==stagedHashes) {
                "Original or staged particle event registration graph drifted during paired compile"
            }
            return ReviewedForge1192ParticleRegister(source,verifiedSource,staged,stagedHashes,file,before,plan.source(),
                plan.firstLine())
        }
    }
}

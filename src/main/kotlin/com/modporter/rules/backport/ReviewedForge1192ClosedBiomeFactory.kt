package com.modporter.rules.backport

import com.modporter.core.pipeline.PassResult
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

/** Owner-reviewed, closed compiler graph. Does not alter registrations, datagen ingress, or the source/output. */
internal class ReviewedForge1192ClosedBiomeFactory private constructor(
    private val source: Path,
    private val nativeSource: Map<String,String>,
    private val staged: Path,
    private val nativeStaged: Map<String,String>,
    private val acceptedFiles: Map<String,Int>,
) : ReviewedRouteRuleScope {
    override val name = "Reviewed exact closed biome factory proof"
    override val order = Int.MIN_VALUE
    override val registeredRuleIds = setOf(RULE_ID)

    override fun analyze(projectDir: Path): PassResult {
        require(physical(projectDir) == source && inventory(source) == nativeSource &&
            inventory(staged) == nativeStaged) { "Biome proof original or staged Java graph changed" }
        val exec = RuleExecution()
        for ((path, count) in acceptedFiles) repeat(count) { exec.match(RULE_ID, source.resolve(path), 1).accept() }
        return exec.recordIn(PassResult(name, emptyList(), notes = listOf(
            ReportNote("Native original and target nominal role proof",
             "Read-only typed holder consumer; no automatic bootstrap, dynamic provider, or author ABI changes."),
        )))
    }
    override fun apply(projectDir: Path): PassResult =
        throw IllegalStateException("Reviewed closed biome factory is analysis-only; no copy/write authorized")
    override fun finishProject(projectDir: Path) = Unit
    override fun verifyFinalOutput(projectDir: Path) =
        throw IllegalStateException("Biome native role analysis may not approve output")

    companion object {
        private const val RULE_ID = "forge1192-reviewed-closed-biome-factory"
        private const val HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_CLOSED_BIOME_FACTORY_ANALYSIS_ONLY"
        private const val MODERN = "e295fe415d0a3d265d3c8a3dd79b4a3ab751edb89c958654e735beb7d50f43a0"
        private const val LEGACY = "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"
        private const val ROOT = "src/main/java"
        private val HASH = Regex("[a-f0-9]{64}")
        private val BASE = listOf("net.minecraft.core.Registry", "net.minecraft.resources.ResourceKey",
            "net.minecraft.resources.ResourceLocation", "net.minecraft.world.level.biome.Biome",
            "net.minecraft.world.level.levelgen.placement.PlacedFeature",
            "net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver")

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

        fun load(p: Path, src: Path, allowAnalysisOnly: Boolean): ReviewedForge1192ClosedBiomeFactory {
            require(allowAnalysisOnly) { "Reviewed closed biome factory is analysis-only and cannot Port" }
            val source = physical(src)
            val lines = Files.readAllLines(bounded(p,source,16384),UTF_8)
            require(lines.size in 7..23 && lines.firstOrNull() == HEADER) { "Incomplete biome native proof manifest" }
            val verifiedSource = linkedMapOf<String,String>()
            val external = linkedMapOf<String,Path>()
            for (row in lines.drop(1)) {
                val parts = row.split('\t')
                when (parts.first()) {
                    "file" -> require(parts.size == 3 && HASH.matches(parts[1]) &&
                        verifiedSource.putIfAbsent(parts[2],parts[1]) == null) { "Invalid or duplicate source snapshot" }
                    "staged", "modern-classpath", "target-classpath", "runtime-named" -> require(parts.size == 2 &&
                        external.putIfAbsent(parts[0],Path.of(parts[1])) == null) { "Invalid or duplicate role manifest" }
                    else -> throw IllegalArgumentException("Unreviewed biome native manifest record")
                }
            }
            val staged = physical(requireNotNull(external["staged"]))
            require(!source.startsWith(staged) && !staged.startsWith(source)) { "Expected an independent pre-staged compiler tree" }
            val srcFiles = ReviewedForge1192DimensionKey.readClosedProject(source)
            val targetFiles = ReviewedForge1192DimensionKey.readClosedProject(staged)
            require(srcFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) } == verifiedSource &&
                srcFiles.keys==targetFiles.keys) { "Unreviewed original or staged biome graph change" }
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
                require(list.size in 1..256 && list[0].sha256()==digest) { "Wrong verified biome native SDK" }
                return list
            }
            val modernCp = libs("modern-classpath", MODERN)
            val targetCp = libs("target-classpath", LEGACY)
            val namedBridge = bounded(requireNotNull(external["runtime-named"]),source,65536)
            require(!namedBridge.startsWith(staged) && ReviewedForge1192DimensionKey.sha(Files.readAllBytes(namedBridge)) ==
                "de62aaa2c2235cba7553cfcfe644731c806570beb819cef119d5b50a6d80eda0") {
                "Wrong immutable biome runtime compiler surface"
            }
            val counts = linkedMapOf<String,Int>()
            for ((file, raw) in srcFiles) {
                val next = requireNotNull(targetFiles[file])
                if (raw.contentEquals(next)) continue
                require(file.startsWith("$ROOT/") && file.endsWith(".java")) { "Staged biome proof changes the build/resource envelope" }
                val reviewed = ClosedBiomeFactoryStage.plan(raw.toString(UTF_8))
                require(reviewed.edits().size == 3 &&
                    next.contentEquals(reviewed.projected().toByteArray(UTF_8))) {
                    "Staged source differs from one exact closed biome factory"
                }
                val a = ClosedFactoryNativeProbe.certify(source,file,modernCp,namedBridge,false)
                val b = ClosedFactoryNativeProbe.certify(staged,file,targetCp,namedBridge,true)
                require(a == 11 && b == 8) { "Incomplete paired biome factory compiler certificates" }
                counts[file] = 1
            }
            require(counts.size == 1) { "Expected exactly one reviewed closed factory file" }
            val stagedHashes=targetFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) }
            require(inventory(source)==verifiedSource && inventory(staged)==stagedHashes) {
                "Original or staged biome graph drifted during paired compile"
            }
            return ReviewedForge1192ClosedBiomeFactory(source,verifiedSource,staged,stagedHashes,counts)
        }
    }
}

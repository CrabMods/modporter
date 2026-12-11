package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.core.provenance.VerifiedJavaNativeSpans
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe
import com.modporter.routes.ReviewedRouteRuleScope
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Restore the stock modern Forge access role without rewriting a gamerule callback. */
internal class ReviewedForge1192BooleanGameruleCallback private constructor(
    private val original: Path,
    private val before: Map<String, String>,
    private val staged: Path,
    private val after: Map<String, String>,
    private val originalAt: String,
    private val migratedAt: String,
    private val uses: Int,
) : ReviewedRouteRuleScope {
    override val name = "Reviewed native Boolean gamerule change callback access"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(ID)
    private var applied = false

    private fun verifyInputs() {
        require(inventory(original) == before && inventory(staged) == after) { "Reviewed gamerule source or staged graph drifted" }
    }
    private fun report(root: Path): PassResult {
        val file = root.resolve(AT)
        val execution = RuleExecution()
        execution.match(ID, file, 1).accept()
        return execution.recordIn(PassResult(name, listOf(Change(file, 1,
            "Retain the native Boolean gamerule change callback with the exact missing factory access declaration",
            originalAt, migratedAt, Confidence.HIGH, ID)), notes=listOf(
            ReportNote(name, "Paired native register/create uses: $uses. Only the existing ForgeGradle AT resource changes; Java and callback bytes do not.")
        )))
    }
    override fun analyze(projectDir: Path): PassResult {
        require(physical(projectDir) == original)
        verifyInputs()
        return report(original)
    }
    override fun apply(projectDir: Path): PassResult {
        val root = physical(projectDir)
        require(root != original && root != staged && !root.startsWith(original) && !root.startsWith(staged) &&
            !original.startsWith(root) && !staged.startsWith(root) && inventory(root) == before) {
            "Expected a fresh exact copied gamerule scope"
        }
        verifyInputs()
        val out = root.resolve(AT)
        val temp = Files.createTempFile(out.parent, ".modporter-gamerule-", ".tmp")
        try {
            Files.writeString(temp, migratedAt, UTF_8)
            Files.move(temp, out, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
        applied = true
        return report(root)
    }
    override fun finishProject(projectDir: Path) = Unit
    override fun verifyFinalOutput(projectDir: Path) {
        val target = targetEnvelope().mapValues { (_, text) -> sha(text.toByteArray(UTF_8)) }
        require(applied && inventory(physical(projectDir)) == after + target) {
            "Final native gamerule target scope differs from its independently attributed staged graph"
        }
        verifyInputs()
    }
    companion object {
        private const val ID = "forge1192-reviewed-boolean-gamerule-callback-access"
        private const val HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_BOOLEAN_GAMERULE_CALLBACK_ACCESS"
        private const val ORIGINAL = "d7e94e86a02534fa01092c93aa6c1c3e432e7f3326ca4b9f623ec1c5f87770e2"
        private const val TARGET = "1faa13b9d272c4bbd43c328a84bb0ba308882582484947bb50af4b5ddf76e8e4"
        private const val ROOT = "src/main/java"
        private const val AT = "src/main/resources/META-INF/accesstransformer.cfg"
        private const val OWNER = "net.minecraft.world.level.GameRules\$BooleanValue"
        private const val DIRECTIVE = "public $OWNER m_46252_(ZLjava/util/function/BiConsumer;)Lnet/minecraft/world/level/GameRules\$Type;"
        private val HASH = Regex("[0-9a-f]{64}")
        private val JAVA = Regex("""src/main/java/(?:[A-Za-z0-9_$]+/)*[A-Za-z0-9_$]+[.]java""")
        private val MODIFIER = Regex("""(?:public|protected|default|private)(?:[+-]f)?""")
        private val CLASS = Regex("""[A-Za-z_$][A-Za-z0-9_.$]*""")
        private fun physical(p: Path) = ReviewedForge1192DimensionKey.physical(p)
        private fun sha(b: ByteArray) = ReviewedForge1192DimensionKey.sha(b)
        private fun configured(base: Map<String, String>): Map<String, String> = base.mapValues { (path, text) ->
            if (path == "build.gradle") text.replace("    mappings channel: mapping_channel, version: mapping_version\n",
                "    mappings channel: mapping_channel, version: mapping_version\n" +
                    "    accessTransformer = file('$AT')\n") else text
        }
        private fun sourceEnvelope() = configured(ReviewedForge1192DimensionKey.SOURCE_ENVELOPE)
        private fun targetEnvelope() = configured(ReviewedForge1192DimensionKey.TARGET_ENVELOPE)
        private fun inventory(root: Path) = snapshot(root).mapValues { sha(it.value) }

        private fun snapshot(root: Path): Map<String, ByteArray> {
            val java = root.resolve(ROOT)
            val external = sourceEnvelope().keys + AT
            val allowedParents = external.flatMap { relative ->
                generateSequence(root.resolve(relative).parent) { if (it == root) null else it.parent }.toList()
            }.toSet()
            require(Files.isDirectory(java, NOFOLLOW_LINKS)) { "The reviewed gamerule profile needs one conventional Java source root" }
            val result = sortedMapOf<String, ByteArray>()
            Files.walk(root).use { stream ->
                val i = stream.iterator()
                var n = 0
                while (i.hasNext()) {
                    val p = i.next()
                    require(++n <= 96 && !Files.isSymbolicLink(p)) { "Unexpected size or symlink in gamerule source scope" }
                    if (Files.isDirectory(p, NOFOLLOW_LINKS)) {
                        require(java.startsWith(p) || p.startsWith(java) || p in allowedParents) { "Unexpected gamerule source directory" }
                        continue
                    }
                    val file = root.relativize(p).joinToString("/")
                    require(Files.isRegularFile(p, NOFOLLOW_LINKS) && (file in external || JAVA.matches(file)) &&
                        Files.size(p) <= 256_000 && result.size < 21) { "Unreviewed file in the exact gamerule source/AT graph" }
                    result[file] = Files.readAllBytes(p)
                }
            }
            require(result.keys.containsAll(external) && result.keys.any(JAVA::matches)) { "Incomplete reviewed Java and owned AT scope" }
            return result
        }

        private fun bounded(p: Path, root: Path, limit: Long): Path = physical(p).also {
            require(!it.startsWith(root) && Files.isRegularFile(it, NOFOLLOW_LINKS) && Files.size(it) in 1..limit) {
                "Expected an independent reviewed gamerule compiler input"
            }
        }
        fun selects(p: Path, root: Path): Boolean = Files.newBufferedReader(bounded(p, physical(root), 16384), UTF_8)
            .use { it.readLine() == HEADER }

        fun load(manifest: Path, source: Path): ReviewedForge1192BooleanGameruleCallback {
            val root = physical(source)
            val lines = Files.readAllLines(bounded(manifest, root, 16384), UTF_8)
            require(lines.size in 8..27 && lines.firstOrNull() == HEADER) { "Incomplete gamerule access proof manifest" }
            val pins = linkedMapOf<String, String>()
            val external = linkedMapOf<String, Path>()
            for (line in lines.drop(1)) {
                val cols = line.split('\t')
                when (cols.first()) {
                    "file" -> require(cols.size == 3 && HASH.matches(cols[1]) && pins.putIfAbsent(cols[2], cols[1]) == null)
                    "staged", "modern-classpath", "target-classpath" ->
                        require(cols.size == 2 && external.putIfAbsent(cols[0], Path.of(cols[1])) == null)
                    else -> throw IllegalArgumentException("Unknown gamerule access proof role")
                }
            }
            val staged = physical(external.getValue("staged"))
            require(!staged.startsWith(root) && !root.startsWith(staged))
            val a = snapshot(root)
            val b = snapshot(staged)
            require(a.keys == b.keys && a.mapValues { sha(it.value) } == pins) { "Unreviewed gamerule scope snapshot" }
            require(sourceEnvelope().all { (path, value) -> a.getValue(path).contentEquals(value.toByteArray(UTF_8)) }) {
                "Expected the exact supported ForgeGradle accessTransformer owner and compiler root configuration"
            }
            val old = a.getValue(AT).toString(UTF_8)
            require(old.toByteArray(UTF_8).contentEquals(a.getValue(AT)) && old.length <= 32768 &&
                !old.contains('\r') && !old.contains('\u0000') && (old.isEmpty() || old.endsWith('\n'))) {
                "Expected a plain LF UTF-8 access transformer file"
            }
            old.lineSequence().forEach { row ->
                val parts = row.substringBefore('#').trim().split(Regex("\\s+")).filter(String::isNotEmpty)
                if (parts.isNotEmpty()) {
                    require(parts.size in 2..3 && MODIFIER.matches(parts[0]) && CLASS.matches(parts[1])) {
                        "Unreviewed access transformer directive"
                    }
                    require(parts[1] != OWNER) { "The native BooleanValue access role is already configured or conflicts; do not append a duplicate" }
                }
            }
            val next = old + DIRECTIVE + "\n"
            require(b.getValue(AT).contentEquals(next.toByteArray(UTF_8)) &&
                a.filterKeys { it != AT }.all { (file, bytes) -> bytes.contentEquals(b.getValue(file)) }) {
                "Staged gamerule access scope must add exactly the native callback factory directive and retain unchanged Java"
            }
            fun artifacts(key: String, digest: String): List<Artifact> {
                val entries = Files.readAllLines(bounded(external.getValue(key), root, 262144), UTF_8).map { record ->
                    val f = record.split('\t')
                    require(f.size == 2 && HASH.matches(f[0]))
                    val p = bounded(Path.of(f[1]), root, 268435456)
                    require(!p.startsWith(staged))
                    Artifact(p, f[0])
                }
                require(entries.size in 1..160 && entries.first().sha256() == digest) {
                    "Wrong named official GameRules compiler access projection"
                }
                return entries
            }
            val modern = artifacts("modern-classpath", ORIGINAL)
            val oldWithAt = artifacts("target-classpath", TARGET)
            val probes = a.filterKeys(JAVA::matches).flatMap { (file, bytes) ->
                Forge1192BooleanGameruleCallback.find(file, bytes.toString(UTF_8))
            }
            require(probes.size in 2..16 && probes.size % 2 == 0) { "No bounded direct native Boolean gamerule callback registration" }
            fun verify(project: Path, cp: List<Artifact>) {
                val auth = VerifiedJavaNativeSpans.prove(project, listOf(project.resolve(ROOT)), cp,
                    Forge1192BooleanGameruleCallback.owners(cp), probes)
                require(auth.proven().map { it.erasedReturnOrFieldType() } ==
                    List(probes.size/2) { listOf("net.minecraft.world.level.GameRules.Type", "net.minecraft.world.level.GameRules.Key") }.flatten()) {
                    "Unproved native Boolean gamerule factory and registration role"
                }
            }
            verify(root, modern)
            verify(staged, oldWithAt)
            val target = b.mapValues { sha(it.value) }
            require(inventory(root) == pins && inventory(staged) == target) { "Reviewed gamerule snapshot changed during compiler verification" }
            return ReviewedForge1192BooleanGameruleCallback(root,pins,staged,target,old,next,probes.size/2)
        }
    }
}

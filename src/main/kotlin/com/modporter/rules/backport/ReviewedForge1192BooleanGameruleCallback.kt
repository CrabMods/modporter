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

/** The common closed AT writer restores only separately reviewed exact modern native access roles. */
internal class ReviewedForge1192NativeAtAccess private constructor(
    private val role: ReviewedAccessRole,
    private val original: Path,
    private val before: Map<String, String>,
    private val staged: Path,
    private val after: Map<String, String>,
    private val originalAt: String,
    private val migratedAt: String,
    private val uses: Int,
) : ReviewedRouteRuleScope {
    override val name = role.title
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(role.id)
    private var applied = false

    private fun verifyInputs() {
        require(inventory(original) == before && inventory(staged) == after) { "Reviewed native access source or staged graph drifted" }
    }
    private fun report(root: Path): PassResult {
        val file = root.resolve(AT)
        val execution = RuleExecution()
        execution.match(role.id, file, 1).accept()
        return execution.recordIn(PassResult(name, listOf(Change(file, 1,
            role.change,
            originalAt, migratedAt, Confidence.HIGH, role.id)), notes=listOf(
            ReportNote(name, role.note(uses))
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
            "Expected a fresh exact copied native access scope"
        }
        verifyInputs()
        val out = root.resolve(AT)
        val temp = Files.createTempFile(out.parent, ".modporter-native-at-", ".tmp")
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
        private const val ROOT = "src/main/java"
        private const val AT = "src/main/resources/META-INF/accesstransformer.cfg"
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
            require(Files.isDirectory(java, NOFOLLOW_LINKS)) { "The reviewed native access profile needs one conventional Java source root" }
            val result = sortedMapOf<String, ByteArray>()
            Files.walk(root).use { stream ->
                val i = stream.iterator()
                var n = 0
                while (i.hasNext()) {
                    val p = i.next()
                    require(++n <= 96 && !Files.isSymbolicLink(p)) { "Unexpected size or symlink in native access source scope" }
                    if (Files.isDirectory(p, NOFOLLOW_LINKS)) {
                        require(java.startsWith(p) || p.startsWith(java) || p in allowedParents) { "Unexpected native access source directory" }
                        continue
                    }
                    val file = root.relativize(p).joinToString("/")
                    require(Files.isRegularFile(p, NOFOLLOW_LINKS) && (file in external || JAVA.matches(file)) &&
                        Files.size(p) <= 256_000 && result.size < 21) { "Unreviewed file in the exact native access source/AT graph" }
                    result[file] = Files.readAllBytes(p)
                }
            }
            require(result.keys.containsAll(external) && result.keys.any(JAVA::matches)) { "Incomplete reviewed Java and owned AT scope" }
            return result
        }

        private fun bounded(p: Path, root: Path, limit: Long): Path = physical(p).also {
            require(!it.startsWith(root) && Files.isRegularFile(it, NOFOLLOW_LINKS) && Files.size(it) in 1..limit) {
                "Expected an independent reviewed native access compiler input"
            }
        }
        fun selects(p: Path, root: Path): Boolean = Files.newBufferedReader(bounded(p, physical(root), 16384), UTF_8)
            .use { reader -> reader.readLine().let { header -> ReviewedAccessRole.entries.any { it.header == header } } }

        fun load(manifest: Path, source: Path): ReviewedForge1192NativeAtAccess {
            val root = physical(source)
            val lines = Files.readAllLines(bounded(manifest, root, 16384), UTF_8)
            val role = requireNotNull(ReviewedAccessRole.entries.singleOrNull { it.header == lines.firstOrNull() }) {
                "Unknown reviewed native access proof profile"
            }
            require(lines.size in 8..27) { "Incomplete native access proof manifest" }
            val pins = linkedMapOf<String, String>()
            val external = linkedMapOf<String, Path>()
            for (line in lines.drop(1)) {
                val cols = line.split('\t')
                when (cols.first()) {
                    "file" -> require(cols.size == 3 && HASH.matches(cols[1]) && pins.putIfAbsent(cols[2], cols[1]) == null)
                    "staged", "modern-classpath", "target-classpath" ->
                        require(cols.size == 2 && external.putIfAbsent(cols[0], Path.of(cols[1])) == null)
                    else -> throw IllegalArgumentException("Unknown native access proof role")
                }
            }
            val staged = physical(external.getValue("staged"))
            require(!staged.startsWith(root) && !root.startsWith(staged))
            val a = snapshot(root)
            val b = snapshot(staged)
            require(a.keys == b.keys && a.mapValues { sha(it.value) } == pins) { "Unreviewed native access scope snapshot" }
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
                    require(parts[1] != role.owner) { "The native access role is already configured or conflicts; do not append a duplicate" }
                }
            }
            val next = old + role.directive + "\n"
            require(b.getValue(AT).contentEquals(next.toByteArray(UTF_8)) &&
                a.filterKeys { it != AT }.all { (file, bytes) -> bytes.contentEquals(b.getValue(file)) }) {
                role.stagedError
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
                    role.pinError
                }
                return entries
            }
            val modern = artifacts("modern-classpath", role.original)
            val oldWithAt = artifacts("target-classpath", role.target)
            val probes = a.filterKeys(JAVA::matches).flatMap { (file, bytes) ->
                role.probes(file, bytes.toString(UTF_8))
            }
            require(probes.size in role.arity..16 && probes.size % role.arity == 0) { "No bounded direct native use of the selected access role" }
            fun verify(project: Path, cp: List<Artifact>) {
                val auth = VerifiedJavaNativeSpans.prove(project, listOf(project.resolve(ROOT)), cp,
                    role.owners(cp), probes)
                require(auth.proven().map { it.erasedReturnOrFieldType() } ==
                    List(probes.size / role.arity) { role.results }.flatten()) {
                    "Unproved descriptor in selected native access role"
                }
            }
            verify(root, modern)
            verify(staged, oldWithAt)
            val target = b.mapValues { sha(it.value) }
            require(inventory(root) == pins && inventory(staged) == target) { "Reviewed native access snapshot changed during compiler verification" }
            return ReviewedForge1192NativeAtAccess(role,root,pins,staged,target,old,next,probes.size / role.arity)
        }
    }
}


private enum class ReviewedAccessRole(
    val header: String, val id: String, val title: String, val owner: String, val directive: String,
    val original: String, val target: String, val change: String, val stagedError: String, val pinError: String,
    val results: List<String>,
) {
    GAMERULE(
        "profile\tPUBLISHER_1201_TO_FORGE_435_BOOLEAN_GAMERULE_CALLBACK_ACCESS",
        "forge1192-reviewed-boolean-gamerule-callback-access", "Reviewed native Boolean gamerule change callback access",
        "net.minecraft.world.level.GameRules\$BooleanValue",
        "public net.minecraft.world.level.GameRules\$BooleanValue m_46252_(ZLjava/util/function/BiConsumer;)Lnet/minecraft/world/level/GameRules\$Type;",
        "d7e94e86a02534fa01092c93aa6c1c3e432e7f3326ca4b9f623ec1c5f87770e2", "1faa13b9d272c4bbd43c328a84bb0ba308882582484947bb50af4b5ddf76e8e4",
        "Retain the native Boolean gamerule change callback with the exact missing factory access declaration",
        "Staged gamerule access scope must add exactly the native callback factory directive and retain unchanged Java",
        "Wrong named official GameRules compiler access projection", listOf("net.minecraft.world.level.GameRules.Type", "net.minecraft.world.level.GameRules.Key")
    ),
    ARMOR_STAND(
        "profile\tPUBLISHER_1201_TO_FORGE_435_ARMOR_STAND_ARMS_ACCESS",
        "forge1192-reviewed-armor-stand-arms-access", "Reviewed native ArmorStand arms setter access",
        "net.minecraft.world.entity.decoration.ArmorStand", "public net.minecraft.world.entity.decoration.ArmorStand m_31675_(Z)V",
        "5c5eb59d18d4528518ff68713cad52164a8d650312b1ed9ff1e86695ff328e5c", "72003ce5c62b6f55cf5a41a86fd03b5354cdde2e6de2622bb90c53ddcfa7fce7",
        "Retain the native virtual ArmorStand arms setter with the exact missing access declaration",
        "Staged ArmorStand access scope must add exactly the native arms setter directive and retain unchanged Java",
        "Wrong named official ArmorStand compiler access projection", listOf("void")
    );

    val arity get() = results.size
    fun owners(cp: List<Artifact>) = when (this) {
        GAMERULE -> Forge1192BooleanGameruleCallback.owners(cp)
        ARMOR_STAND -> Forge1192ArmorStandArms.owners(cp)
    }
    fun probes(file: String, src: String): List<Probe> = when (this) {
        GAMERULE -> Forge1192BooleanGameruleCallback.find(file, src)
        ARMOR_STAND -> Forge1192ArmorStandArms.find(file, src)
    }
    fun note(sites: Int) = when (this) {
        GAMERULE -> "Paired native register/create uses: $sites. Only the existing ForgeGradle AT resource changes; Java and callback bytes do not."
        ARMOR_STAND -> "Paired native instance setter uses: $sites. Preserve the authored Java, virtual dispatch, synced data and native NBT path."
    }
}

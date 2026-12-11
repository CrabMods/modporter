package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.core.provenance.TrustedNativeReceipt
import com.modporter.core.provenance.VerifiedJavaNativeSpans
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner
import com.modporter.routes.ReviewedRouteRuleScope
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Comparator

/** Explicit owner-witnessed Java-only rule. Never chosen by default or by the provider's name. */
internal class ReviewedForge1192StaticTags private constructor(
    private val source: Path,
    private val original: Map<String, String>,
    private val draft: Forge1192StrictStaticTagPlan.Draft,
    private val checkedTarget: Map<String, String>,
    private val witness: TrustedNativeReceipt.Verified,
) : ReviewedRouteRuleScope {
    override val name = "Reviewed Forge 1.19.2 validated static tag provider"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(RULE_ID)

    override fun analyze(projectDir: Path): PassResult {
        val path = projectDir.resolve(draft.file())
        val execution = RuleExecution()
        execution.match(RULE_ID, path, 1).accept()
        return execution.recordIn(PassResult(name, listOf(change(path)), notes = listOf(
            ReportNote("Validated native static-tag evidence", witness.generatedOutputsSha256()),
        )))
    }

    override fun apply(projectDir: Path): PassResult {
        val output = physical(projectDir)
        require(output != source && inventory(output) == original && inventory(source) == original) {
            "Reviewed static-tag source changed after the deployment certificate"
        }
        Forge1192FeatureWorkspace.atomicallyReplace(output.resolve(draft.file()), draft.staged().toByteArray(UTF_8))
        return analyze(output)
    }

    override fun finishProject(projectDir: Path) = Unit
    override fun verifyFinalOutput(projectDir: Path) {
        require(inventory(source) == original && inventory(physical(projectDir)) == checkedTarget) {
            "Ordinary pipeline output differs from the exact witnessed static-tag source and build envelope"
        }
    }

    private fun change(path: Path) = Change(path,1,"Install the source- and owner-certified static tag provider",
        draft.source(),draft.staged(),Confidence.HIGH,RULE_ID)

    companion object {
        private const val HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_VALIDATED_STATIC_TAGS_APPLY"
        private const val RULE_ID = "forge1192-reviewed-validated-static-tags"
        private const val LANE = "validated-server-static-tag-datagen"
        private const val ROUTE = "forge1201-forge1192"
        private const val ROOT = "src/main/java"
        private const val RUNTIME = "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75"
        private val MODERN = listOf("7f08937793275a77078b7ee2db1d22dfb5d3aea430a23aaef5670a0320ccc6eb", "a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c", "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7", "a42edc9cab792e39fe39bb94f3fca655ed157ff87a8af78e1d6ba5b07c4a00ab", "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef", "ae8bd4ea6b32509ace6dba904698b52e13d222625488c8291a05ab870e66c1dd", "6776a2a606d1d0633f9d14b66b2a9b7b8bb417e3c4d338925d15f997f6dbceb9",)
        private val LEGACY = listOf("17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b", "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7", "d5be94d65e87bd219fb3193ad1517baa55a3b88fc91d21cf735826ab5af087b9", "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d", "2695a3da2aae8e012a70530ca7e9ba3a537d6dc91f9c9ee97ae1fb8ec4cbb1c2", "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897",)
        private val HASH = Regex("[a-f0-9]{64}")

        private fun physical(path: Path) = ReviewedForge1192DimensionKey.physical(path)
        private fun inventory(path: Path) = ReviewedForge1192DimensionKey.readClosedProject(path)
            .mapValues { ReviewedForge1192DimensionKey.sha(it.value) }

        fun selects(path: Path, source: Path): Boolean {
            val manifest = physical(path)
            require(!manifest.startsWith(physical(source)) && Files.isRegularFile(manifest, NOFOLLOW_LINKS)
                    && Files.size(manifest) <= 16_384) { "Expected external bounded reviewed rule manifest" }
            return Files.newBufferedReader(manifest, UTF_8).use { it.readLine() == HEADER }
        }

        private data class Stage(
            val root: Path, val sources: Map<String,String>, val target: Map<String,String>,
            val draft: Forge1192StrictStaticTagPlan.Draft, val identity: TrustedNativeReceipt.Workspace,
            val modern: List<Artifact>, val legacy: List<Artifact>, val evidence: TrustedNativeReceipt.Verified?,
        )

        fun load(path: Path, project: Path, authority: Path?): ReviewedForge1192StaticTags {
            require(authority != null) { "No separately selected owner native authority for validated static tags" }
            val stage = prepare(path, project, authority, issueStage = false)
            return ReviewedForge1192StaticTags(stage.root, stage.sources, stage.draft, stage.target, checkNotNull(stage.evidence))
        }

        private fun prepare(path: Path, project: Path, authority: Path, issueStage: Boolean): Stage {
            val root = physical(project)
            val manifest = physical(path)
            require(selects(manifest, root))
            val lines = Files.readAllLines(manifest, UTF_8)
            require(lines.firstOrNull() == HEADER && lines.size in 18..19) { "Closed static-tag manifest is incomplete" }
            val modern = mutableListOf<Artifact>()
            val legacy = mutableListOf<Artifact>()
            val sources = linkedMapOf<String, String>()
            var signed: Artifact? = null
            for (line in lines.drop(1)) {
                val parts = line.split('\t')
                require(parts.size == 3 && HASH.matches(parts[1])) { "Invalid reviewed static-tag record" }
                val (kind, sha, value) = parts
                when (kind) {
                    "source" -> require(sources.putIfAbsent(value, sha) == null) { "Duplicate static-tag source" }
                    "modern", "target", "native-witness" -> {
                        val file = Path.of(value)
                        require(file.isAbsolute && physical(file) == file && !file.startsWith(root)
                            && Files.isRegularFile(file, NOFOLLOW_LINKS)) { "Expected physical external reviewed input" }
                        val art = Artifact(file, sha)
                        when (kind) {
                            "modern" -> modern += art
                            "target" -> legacy += art
                            else -> {
                                require(signed == null && Files.size(file) <= 8192) { "Invalid detached static-tag witness" }
                                signed = art
                            }
                        }
                    }
                    else -> throw IllegalArgumentException("Unknown reviewed static-tag record")
                }
            }
            require(modern.map { it.sha256() } == MODERN && legacy.map { it.sha256() } == LEGACY) {
                "Unpinned static-tag compiler closure"
            }
            val bytes = ReviewedForge1192DimensionKey.readClosedProject(root)
            require(bytes.mapValues { ReviewedForge1192DimensionKey.sha(it.value) } == sources
               && ReviewedForge1192DimensionKey.SOURCE_ENVELOPE.all { (p,text) -> bytes[p]?.contentEquals(text.toByteArray(UTF_8)) == true }) {
                "Static-tag source snapshot differs from the reviewed Gradle closure"
            }
            val file = bytes.keys.filter(ReviewedForge1192DimensionKey.JAVA_PATH::matches).singleOrNull()
                ?: throw IllegalArgumentException("Expected one closed static tag provider")
            val code = String(bytes.getValue(file), UTF_8)
            val d = Forge1192StrictStaticTagPlan.plan(file, code)
            val target = sources + (file to Forge1192StrictStaticTagPlan.digest(d.staged())) +
                ReviewedForge1192DimensionKey.TARGET_ENVELOPE.mapValues { Forge1192StrictStaticTagPlan.digest(it.value) }
            val expected = TrustedNativeReceipt.Workspace(ROUTE,LANE,Forge1192FeatureWorkspace.fingerprint(sources),
                Forge1192FeatureWorkspace.fingerprint(target),Forge1192FeatureWorkspace.compilerClosure(modern,legacy),RUNTIME)
            val trust = TrustedNativeReceipt.fromOwnerDeployment(authority, root)
            val evidence = if (issueStage) {
                require(signed == null) { "Detached evidence is not an input to unsigned staging" }
                null
            } else {
                val artifact = requireNotNull(signed) { "Missing detached native static-tag validation witness" }
                val envelope = Files.newInputStream(artifact.path(), NOFOLLOW_LINKS).use { it.readNBytes(8193) }
                require(envelope.size <= 8192 && ReviewedForge1192DimensionKey.sha(envelope) == artifact.sha256()) {
                    "Detached native static-tag witness identity changed"
                }
                TrustedNativeReceipt.requireWorkspace(envelope, trust, expected)
            }
            val originalOwners = d.original().map { it.ownerBinaryName() }.distinct().map {
                Owner(it, MODERN[if (it.startsWith("net.minecraftforge.")) 1 else 0])
            }
            val targetOwners = d.target().map { Owner(it.ownerBinaryName(), LEGACY.first()) }.distinct()
            val originalProof = VerifiedJavaNativeSpans.prove(root, listOf(root.resolve(ROOT)), modern, originalOwners, d.original())
            val staged = Files.createTempDirectory("modporter-typed-static-tags-")
            try {
                val stagedFile = staged.resolve(file)
                Files.createDirectories(stagedFile.parent)
                Files.writeString(stagedFile, d.staged(), UTF_8)
                val targetProof = VerifiedJavaNativeSpans.prove(staged, listOf(staged.resolve(ROOT)), legacy, targetOwners, d.target())
                d.requireExactCompilerProof(originalProof, targetProof)
            } finally {
                Files.walk(staged).use { it.sorted(Comparator.reverseOrder()).forEach { p -> Files.deleteIfExists(p) } }
            }
            require(inventory(root) == sources) { "Static-tag source changed during detached verification" }
            return Stage(root,sources.toMap(),target,d,expected,modern.toList(),legacy.toList(),evidence)
        }
        internal fun exportUnsigned(path: Path, project: Path, authority: Path, destination: Path) {
            val source = physical(project)
            require(destination.isAbsolute && destination.normalize() == destination && !destination.startsWith(source) &&
                physical(destination.parent) == destination.parent && Files.getOwner(destination.parent) == Files.getOwner(authority) &&
                Files.getPosixFilePermissions(destination.parent) == java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")) {
                "Unsigned static-tag staging requires external owner-only 0700 receiver"
            }
            val stage = prepare(path, source, authority, issueStage = true)
            val d = stage.draft
            val bytes = ReviewedForge1192DimensionKey.readClosedProject(stage.root) +
                ReviewedForge1192DimensionKey.TARGET_ENVELOPE.mapValues { it.value.toByteArray(UTF_8) } +
                (d.file() to d.staged().toByteArray(UTF_8))
            require(bytes.mapValues { ReviewedForge1192DimensionKey.sha(it.value) } == stage.target &&
                inventory(source) == stage.sources) { "Static-tag source changed during staging" }
            Files.createDirectory(destination, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")))
            val output = destination.resolve("unsigned-build-input")
            Files.createDirectory(output)
            bytes.toSortedMap().forEach { (rel,content) ->
                val file = output.resolve(rel)
                Files.createDirectories(file.parent)
                Files.write(file, content, java.nio.file.StandardOpenOption.CREATE_NEW)
            }
            val descriptor = mutableListOf(
                "schema\tmodporter-unsigned-static-tags-stage-v1",
                "source\t"+stage.identity.inputSha(),
                "target\t"+stage.identity.targetSha(),
                "compiler\t"+stage.identity.sdkSha(),
                "runtime\t"+stage.identity.runtimeSha(),
                "class\t"+d.binaryName(),
            )
            d.outputs().forEach { tag ->
                descriptor.add("tag\t"+tag.path()+"\t"+tag.required()+"\t"+(tag.optional() ?: "-"))
            }
            for ((kind,group) in listOf("modern" to stage.modern,"target-sdk" to stage.legacy)) {
                group.forEach { artifact -> descriptor.add(kind+"\t"+artifact.sha256()+"\t"+artifact.path()) }
            }
            Files.writeString(destination.resolve("UNSIGNED-STATIC-TAGS.tsv"), descriptor.joinToString("\n",postfix="\n"),
                UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW)
        }

    }
}

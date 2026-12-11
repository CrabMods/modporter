package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.ReviewedRouteRuleScope
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.core.provenance.VerifiedJavaNativeSpans
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat

/** Closed Java roots with an exact static ForgeGradle envelope, not a general build-graph resolver. */
internal class ReviewedForge1192DimensionKey private constructor(
    private val profile: Forge1192CertifiedDimensionKey.Profile?,
    private val combinedAnalysis: Boolean,
    private val blockReverseAnalysis: Boolean,
    private val tagKeyAnalysis: Boolean,
    private val itemTagKey: Boolean,
    private val canonicalPair: Boolean,
    private val chunkCodec: Boolean,
    private val featureBootstrapIntake: Boolean,
    private val featureProducerPreview: Boolean,
    private val featureWorkspace: Forge1192FeatureWorkspace?,
    private val original: Path,
    private val reviewed: Map<String, String>,
    private val modern: List<Artifact>,
    private val legacy: List<Artifact>,
) : ReviewedRouteRuleScope {
    private val worldgen = profile == Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY
    private val nominal = profile == Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY
    private val coordinates = profile == null && !combinedAnalysis && !blockReverseAnalysis && !tagKeyAnalysis && !itemTagKey && !canonicalPair && !chunkCodec && !featureBootstrapIntake
    private val ruleId = if (featureWorkspace != null) FEATURE_PRODUCER_APPLY_ID else if (featureProducerPreview) FEATURE_PRODUCER_PREVIEW_ID else if (featureBootstrapIntake) FEATURE_BOOTSTRAP_INTAKE_ID else if (canonicalPair) CANONICAL_PAIR_ID else if (itemTagKey) ITEM_TAG_KEY_ID else if (chunkCodec) CHUNK_CODEC_ID else if (worldgen) "forge1192-reviewed-worldgen-resource-key" else if (tagKeyAnalysis) TAG_KEY_ID else if (blockReverseAnalysis) BLOCK_REVERSE_ID else if (combinedAnalysis) COMBINED_ID else if (coordinates) COORDINATE_ID else if (nominal) "forge1192-reviewed-nominal-registry-key" else ID
    override val name = if (featureWorkspace != null) "Reviewed Forge feature producer workspace" else if (featureProducerPreview) "Reviewed Forge feature producer compiler preview" else if (featureBootstrapIntake) "Reviewed Forge 1.20.1 feature builder intake (analysis only)" else if (canonicalPair) "Reviewed Forge 1.19.2 same-file canonical registry factories" else if (itemTagKey) "Reviewed Forge 1.19.2 native ITEM TagKey factory" else if (chunkCodec) "Reviewed Forge 1.19.2 canonical chunk codec registration" else if (worldgen) "Reviewed Forge 1.19.2 native worldgen ResourceKey factories" else if (tagKeyAnalysis) "Reviewed Forge 1.19.2 native BLOCK/BIOME TagKey analysis" else if (blockReverseAnalysis) "Reviewed Forge 1.19.2 built-in BLOCK reverse lookup analysis" else if (combinedAnalysis) "Reviewed Forge 1.19.2 coordinate and nominal key analysis" else if (coordinates) "Reviewed Forge 1.19.2 native BlockPos coordinate factories" else if (nominal) "Reviewed Forge 1.19.2 nominal registry key" else "Reviewed Forge 1.19.2 native dimension key"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(ruleId)
    private var emittedHashes: Map<String, String>? = null
    private data class PreparedFeature(
        val file: String, val source: String, val staged: String, val evidence: Forge1192FeatureWorkspace.Witness,
    )
    private var preparedFeature: PreparedFeature? = null
    private data class CheckedStage(val path: String, val source: String)
    private var checkedStage: CheckedStage? = null

    override fun analyze(projectDir: Path): PassResult = if (featureBootstrapIntake) analyzeFeatureBootstrap(projectDir) else if (combinedAnalysis) analyzeCombined(projectDir) else run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = if (featureWorkspace != null) applyReviewedFeature(projectDir) else if (featureBootstrapIntake)
        PassResult(name, emptyList(), errors = listOf("The feature builder intake profile is analysis-only")) else if (tagKeyAnalysis)
        PassResult(name, emptyList(), errors = listOf("The TagKey profile is analysis-only")) else if (blockReverseAnalysis)
        PassResult(name, emptyList(), errors = listOf("The BLOCK reverse lookup profile is analysis-only")) else if (combinedAnalysis)
        PassResult(name, emptyList(), errors = listOf("The combined reviewed profile is analysis-only")) else run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    override fun verifyFinalOutput(projectDir: Path) {
        val expected = checkNotNull(emittedHashes) { "No reviewed rule output was emitted" }
        val actual = physical(projectDir)
        val untouched = readClosedProject(actual)
        require(untouched.mapValues { sha(it.value) } == expected) {
            "Later passes changed the certified output graph; this reviewed profile is not applicable"
        }
        if (featureWorkspace != null) {
            require(readClosedProject(original).mapValues { sha(it.value) } == reviewed) { "Reviewed source changed before final binding" }
            val actualExpected = expected + featureWorkspace.provision(actual, untouched.getValue("build.gradle"))
            val actualFiles = linkedMapOf<String, String>()
            Files.walk(actual).use { walk ->
                walk.forEach { f ->
                    val rel = actual.relativize(f).joinToString("/")
                    require(!Files.isSymbolicLink(f)) { "Symlink in reviewed feature workspace" }
                    if (f != actual && Files.isDirectory(f, NOFOLLOW_LINKS)) {
                        require(actualExpected.keys.any { it.startsWith("$rel/") }) { "Unreviewed output directory" }
                    } else if (f != actual) {
                        require(actualExpected.containsKey(rel) && Files.isRegularFile(f, NOFOLLOW_LINKS) && Files.size(f) <= 262144) {
                            "Unreviewed output file"
                        }
                        actualFiles[rel] = sha(Files.readAllBytes(f))
                    }
                }
            }
            require(actualFiles == actualExpected) { "Final verified feature workspace differs from exact planned bytes" }
        }
    }

    private fun featureTargetIdentity(file: String, targetSourceSha: String): String {
        val base = reviewed + (file to targetSourceSha) + TARGET_ENVELOPE.mapValues { sha(it.value.toByteArray(UTF_8)) }
        return Forge1192FeatureWorkspace.targetIdentity(base)
    }

    private fun applyReviewedFeature(project: Path): PassResult {
        val execution = RuleExecution()
        return try {
            val actual = physical(project)
            require(actual != original) { "Reviewed feature apply requires a separate copied output workspace" }
            val candidate = requireNotNull(preparedFeature) { "No pre-copy deployment-verified native feature witness" }
            val path = actual.resolve(candidate.file)
            val inputs = readClosedProject(actual)
            require(inputs.mapValues { sha(it.value) } == reviewed && readClosedProject(original).mapValues { sha(it.value) } == reviewed) {
                "Reviewed source differs from the checked copy or was modified after proof"
            }
            require(featureTargetIdentity(candidate.file, sha(candidate.staged.toByteArray(UTF_8))) == candidate.evidence.targetSha()) { "Candidate differs from the immutable native witness" }
            val rule = execution.match(ruleId, path, 1)
            Forge1192FeatureWorkspace.atomicallyReplace(path, candidate.staged.toByteArray(UTF_8))
            emittedHashes = reviewed + (candidate.file to sha(candidate.staged.toByteArray(UTF_8))) + TARGET_ENVELOPE.mapValues { sha(it.value.toByteArray(UTF_8)) }
            rule.accept()
            execution.recordIn(PassResult(name, listOf(Change(path,1,"Install the exact two-role feature producer",
                candidate.source,candidate.staged,Confidence.HIGH,ruleId)), notes=listOf(
                ReportNote("Stored scoped native witness", "Deployment-signed unchanged-input native executable set " + candidate.evidence.verifiedConsumerSha() +
                    ", generated JSON receipt " + candidate.evidence.generatedJsonSha() + "; the current output was not rerun."),
                ReportNote("Canonical feature datagen runtime", Forge1192FeatureWorkspace.runtimeDigest() +
                    "; exact runtime binding is revalidated after the ordinary pipeline, not a whole-directory atomic publish.")
            )))
        } catch (e: IllegalArgumentException) {
            execution.recordIn(PassResult(name,emptyList(),errors=listOf(e.message ?: "Reviewed feature workspace refused")))
        } catch (e: java.io.IOException) {
            execution.recordIn(PassResult(name,emptyList(),errors=listOf("Reviewed feature source replacement failed: " + e.javaClass.simpleName)))
        }
    }

    private class ReviewedEdit(
        val original: List<VerifiedJavaNativeSpans.Probe>,
        val target: List<VerifiedJavaNativeSpans.Probe>,
        val staged: String,
        val highlight: Int,
        val owners: (List<Artifact>, Boolean) -> List<VerifiedJavaNativeSpans.Owner>,
        val release: (String, VerifiedJavaNativeSpans.Result, VerifiedJavaNativeSpans.Result) -> String?,
    )
    private fun propose(file: String, before: String): ReviewedEdit? {
        if (canonicalPair) {
            val draft = Forge1192ReviewedCanonicalRegistryFactories.analyze(file, before).orElse(null) ?: return null
            return ReviewedEdit(draft.originalProbes(), draft.targetProbes(), draft.forTargetCompilerOnly(), 1,
                { cp, modern -> Forge1192ReviewedCanonicalRegistryFactories.owners(cp, modern) },
                { code, originalProof, targetProof ->
                    draft.forTargetCompilerOnly().takeIf {
                        Forge1192ReviewedCanonicalRegistryFactories.certifies(draft, code, originalProof, targetProof)
                    }
                })
        }
        if (chunkCodec) {
            val draft = Forge1192ReviewedChunkCodecRegister.analyze(file, before).orElse(null) ?: return null
            return ReviewedEdit(draft.originalProbes(), draft.targetProbes(), draft.forTargetCompilerOnly(), 1,
                { cp, modern -> Forge1192ReviewedChunkCodecRegister.owners(draft, cp, modern) },
                { code, originalProof, targetProof ->
                    draft.forTargetCompilerOnly().takeIf {
                        Forge1192ReviewedChunkCodecRegister.certifies(draft, code, originalProof, targetProof)
                    }
                })
        }
        if (tagKeyAnalysis || itemTagKey) {
            val draft = (if (itemTagKey) Forge1192ReviewedTagKey.analyzeItem(file, before)
                else Forge1192ReviewedTagKey.analyze(file, before)).orElse(null) ?: return null
            return ReviewedEdit(draft.originalProbes(), draft.targetProbes(), draft.forTargetCompilerOnly(), 1,
                { cp, modern -> Forge1192ReviewedTagKey.owners(draft, cp, modern) },
                { code, originalProof, targetProof ->
                    draft.forTargetCompilerOnly().takeIf {
                        Forge1192ReviewedTagKey.certifies(draft, code, originalProof, targetProof)
                    }
                })
        }
        if (blockReverseAnalysis) {
            val draft = Forge1192CertifiedBlockReverseLookup.analyze(file, before).orElse(null) ?: return null
            return ReviewedEdit(draft.originalProbes(), draft.targetProbes(), draft.forTargetCompilerOnly(), 0,
                { cp, modern -> Forge1192CertifiedBlockReverseLookup.owners(cp, modern) },
                { code, originalProof, targetProof ->
                    draft.forTargetCompilerOnly().takeIf {
                        Forge1192CertifiedBlockReverseLookup.certifies(draft, code, originalProof, targetProof)
                    }
                })
        }
        val registry = profile
        if (registry != null) {
            val draft = Forge1192CertifiedDimensionKey.analyze(registry, file, before).orElse(null) ?: return null
            return ReviewedEdit(draft.originalQueries(), draft.targetQueries(), draft.stagedSourceForCompilerOnly(), 1,
                { cp, modern -> Forge1192CertifiedDimensionKey.owners(draft, cp, modern) },
                { code, original, target -> Forge1192CertifiedDimensionKey.releaseEdit(draft, code, original, target).orElse(null) })
        }
        val draft = Forge1192CertifiedCoordinateFactories.analyze(file, before).orElse(null) ?: return null
        return ReviewedEdit(draft.inputQueries(), draft.outputQueries(), draft.stagedForTargetCompiler(), 0,
            { cp, _ -> listOf(VerifiedJavaNativeSpans.Owner("net.minecraft.core.BlockPos", cp.first().sha256())) },
            { code, original, target -> Forge1192CertifiedCoordinateFactories.release(draft, code, original, target).orElse(null) })
    }

    private fun analyzeFeatureBootstrap(project: Path): PassResult {
        checkedStage = null
        val execution = RuleExecution()
        return try {
            val actual = physical(project)
            val inputs = readClosedProject(actual)
            require(actual == original && inputs.mapValues { sha(it.value) } == reviewed) { "Input changed after review" }
            val javaInputs = inputs.filterKeys(JAVA_PATH::matches)
            require(javaInputs.size == 1) { "A feature builder intake requires one reviewed Java source file" }
            val (file, bytes) = javaInputs.entries.single()
            val match = execution.match(ruleId, actual.resolve(file), 1)
            try {
                val producerSdk = if (featureProducerPreview && modern.firstOrNull()?.sha256() == FEATURE_COUNT_ORIGINAL_SDK)
                    FEATURE_COUNT_ORIGINAL_SDK else FEATURE_PRODUCER_ORIGINAL_SDK
                val pins = if (featureProducerPreview) listOf(producerSdk) + FEATURE_BOOTSTRAP_ORIGINAL_PINS.drop(1) else FEATURE_BOOTSTRAP_ORIGINAL_PINS
                require(modern.map { it.sha256() } == pins) { "Unpinned original compiler input for feature builder intake" }
                val d = Forge1192FeatureBootstrapIntake.scan(file, String(bytes, UTF_8))
                val producer = if (featureProducerPreview) Forge1192FeatureProviderIntake.inspect(String(bytes, UTF_8), d) else null
                val emitted = if (producer == null) emptyList() else producer.sourceSpans()
                val owners = Forge1192FeatureBootstrapIntake.owners(pins.first()) + if (producer == null) emptyList() else
                    listOf("net.minecraftforge.common.data.DatapackBuiltinEntriesProvider", "net.minecraft.data.DataGenerator", "net.minecraft.data.registries.VanillaRegistries").map {
                        VerifiedJavaNativeSpans.Owner(it, pins.first())
                    }
                val proof = VerifiedJavaNativeSpans.prove(actual, listOf(actual.resolve(ROOT)), modern, owners, d.original() + emitted)
                require(proof.exactJavaSourceHashes() == reviewed.filterKeys(JAVA_PATH::matches) &&
                    proof.proven().size == d.original().size + emitted.size && d.callbackSites() > 0 && d.registrations().size >= 2 && proof.proven().count {
                        it.fullyPinnedNominalType().orElse("").contains("world.level.levelgen.")
                    } >= 2) { "Original compiler did not certify the closed ordered typed registration graph" }
                val producerReport = if (producer == null) emptyList() else {
                    require(legacy.map { it.sha256() } == FEATURE_PRODUCER_TARGET_PINS) { "Unpinned target compiler input for feature producer preview" }
                    val staged = Forge1192FeatureTargetStage.stageForCompilerOnly(String(bytes, UTF_8), d, producer, proof)
                    val wanted = sha(staged.toByteArray(UTF_8))
                    val tmp = Files.createTempDirectory("modporter-feature-provider-preview-")
                    try {
                        val out = tmp.resolve(file)
                        Files.createDirectories(out.parent)
                        Files.writeString(out, staged, UTF_8)
                        val wantedProbes = Forge1192FeatureTargetCertificate.inspect(file, staged)
                        val targetOwners = listOf("FeaturePatchDataProvider", "FeaturePatchWriter\$Context", "FeaturePatchWriter\$CallbackOrder")
                            .map { VerifiedJavaNativeSpans.Owner("com.modporter.compat.worldgen." + it, FEATURE_PRODUCER_TARGET_PINS[0]) } +
                            listOf("net.minecraft.core.Registry", "net.minecraft.resources.ResourceKey",
                                "net.minecraft.world.level.levelgen.feature.ConfiguredFeature", "net.minecraft.world.level.levelgen.placement.PlacedFeature")
                            .map { VerifiedJavaNativeSpans.Owner(it, FEATURE_PRODUCER_TARGET_PINS[1]) } +
                            VerifiedJavaNativeSpans.Owner("com.mojang.serialization.Lifecycle", FEATURE_PRODUCER_TARGET_PINS.last())
                        val preview = VerifiedJavaNativeSpans.prove(tmp, listOf(tmp.resolve(ROOT)), legacy, targetOwners, wantedProbes)
                        require(preview.exactJavaSourceHashes() == mapOf(file to wanted) && preview.proven().size == 7 &&
                            preview.proven().count { it.fullyPinnedNominalType().orElse("").contains("world.level.levelgen.") } == 2) {
                            "Target compiler could not prove the exact staged feature producer and the two nominal output registries"
                        }
                    } finally {
                        Files.walk(tmp).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
                    }
                    if (proof.proven().size == 19) checkedStage = CheckedStage(file, staged)
                    if (featureWorkspace != null) {
                        require(proof.proven().size == 19) { "Native feature witness is limited to the exact 19+7 closed producer" }
                        val witness = featureWorkspace.requireFor(Forge1192FeatureWorkspace.fingerprint(reviewed),
                            featureTargetIdentity(file, wanted), Forge1192FeatureWorkspace.compilerClosure(modern, legacy))
                        preparedFeature = PreparedFeature(file, String(bytes, UTF_8), staged, witness)
                    }
                    listOf(ReportNote("Target compiler-only preview",
                        "7 verified target spans, staged SHA-256 $wanted. Analysis writes no source output."))
                }
                require(readClosedProject(actual).mapValues { sha(it.value) } == reviewed) { "Input changed during compiler intake" }
                match.accept()
                execution.recordIn(PassResult(name, emptyList(), notes = listOf(
                    ReportNote("Certified original feature builder roles",
                        d.orderedRoles().joinToString(" → ") + "; " + proof.proven().size + " native binary spans, " + d.registrations().size + " distinct typed entries."),
                    ReportNote("Read-only intake", if (producer == null) "Original closed static registration/lookup intake checked. Datapack producer binding, generated target and Apply are not certified."
                        else "Original Forge producer binding checked. The staged target was used only for the target compiler; no apply or whole-mod assurance is implied.")) + producerReport))
            } catch (e: IllegalArgumentException) {
                match.refuse(e.message ?: "Feature builder intake refused")
                execution.recordIn(PassResult(name, emptyList()))
            } catch (e: java.io.IOException) {
                match.refuse("Feature builder intake attribution failed: " + e.javaClass.simpleName)
                execution.recordIn(PassResult(name, emptyList()))
            }
        } catch (e: IllegalArgumentException) {
            execution.recordIn(PassResult(name, emptyList(), errors = listOf(e.message ?: "Feature builder intake refused")))
        } catch (e: java.io.IOException) {
            execution.recordIn(PassResult(name, emptyList(), errors = listOf("Feature builder graph unavailable: " + e.javaClass.simpleName)))
        }
    }

    private fun analyzeCombined(project: Path): PassResult {
        val execution = RuleExecution()
        return try {
            val actual = physical(project)
            val inputs = readClosedProject(actual)
            val javaInputs = inputs.filterKeys(JAVA_PATH::matches)
            val reviewedJava = reviewed.filterKeys(JAVA_PATH::matches)
            require(actual == original && inputs.mapValues { sha(it.value) } == reviewed) { "Input changed after review" }
            val candidates = javaInputs.mapValues { String(it.value, UTF_8) }
            val coords = candidates.mapNotNull { (file, before) -> Forge1192CertifiedCoordinateFactories.analyze(file, before)
                .map { file to it }.orElse(null) }
            val keys = candidates.mapNotNull { (file, before) -> Forge1192CertifiedDimensionKey.analyze(
                Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY, file, before)
                .map { file to it }.orElse(null) }
            require(coords.size == 1 && keys.size == 1 && coords[0].first != keys[0].first) {
                "Expected coordinate and nominal-key drafts in different Java files"
            }
            val (coordFile, position) = coords.single()
            val (keyFile, key) = keys.single()
            val path = actual.resolve(coordFile)
            val line = 1 + candidates.getValue(coordFile).take(position.inputQueries().first().begin()).count { it == '\n' }
            val match = execution.match(ruleId, path, line)
            try {
                val originalResult = Forge1192CoordinateNominalAnalysis.prove(actual, modern,
                    position.inputQueries(), key.originalQueries(), true)
                require(originalResult.exactJavaSourceHashes() == reviewedJava) { "Original compiler graph differs from the reviewed inputs" }
                val staged = mapOf(coordFile to position.stagedForTargetCompiler().toByteArray(UTF_8),
                    keyFile to key.stagedSourceForCompilerOnly().toByteArray(UTF_8))
                val predicted = reviewedJava + staged.mapValues { sha(it.value) }
                val tmp = Files.createTempDirectory("modporter-composed-analysis-")
                try {
                    for ((rel, bytes) in javaInputs) {
                        val p = tmp.resolve(rel)
                        Files.createDirectories(p.parent)
                        Files.write(p, staged[rel] ?: bytes)
                    }
                    val targetResult = Forge1192CoordinateNominalAnalysis.prove(tmp, legacy,
                        position.outputQueries(), key.targetQueries(), false)
                    require(targetResult.exactJavaSourceHashes() == predicted) { "Composed compiler graph differs from the two exact drafts" }
                } finally {
                    Files.walk(tmp).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
                }
                require(readClosedProject(actual).mapValues { sha(it.value) } == reviewed) { "Input changed during composition analysis" }
                val keyProbe = key.originalQueries()[1]
                val keyLine = 1 + candidates.getValue(keyFile).take(keyProbe.begin()).count { it == '\n' }
                match.accept()
                // The existing ordinary coordinate preview may describe these same calls.
                // Keep the stronger group certificate in notes and outcomes, not duplicate Changes.
                execution.recordIn(PassResult(name, emptyList(), notes = listOf(
                    ReportNote("Reviewed compiler analysis",
                        "Two Java files, one verified staged target graph; no output was written and no apply is supported."),
                    ReportNote("Certified coordinate plan",
                        "$coordFile:$line: ${position.inputQueries().size} native constructor spans; target ${predicted.getValue(coordFile)}."),
                    ReportNote("Certified nominal key plan",
                        "$keyFile:$keyLine: ${keyProbe.exactText()} → ${key.targetQueries()[1].exactText()}; target ${predicted.getValue(keyFile)}."))))
            } catch (e: IllegalArgumentException) {
                match.refuse(e.message ?: "Combined compiler proof refused")
                execution.recordIn(PassResult(name, emptyList()))
            } catch (e: java.io.IOException) {
                match.refuse("Combined compiler staging failed: ${e.javaClass.simpleName}")
                execution.recordIn(PassResult(name, emptyList()))
            }
        } catch (e: IllegalArgumentException) {
            execution.recordIn(PassResult(name, emptyList(), errors = listOf(e.message ?: "Reviewed analysis rejected")))
        } catch (e: java.io.IOException) {
            execution.recordIn(PassResult(name, emptyList(), errors = listOf("Reviewed graph unavailable: ${e.javaClass.simpleName}")))
        }
    }

    private fun run(project: Path, write: Boolean): PassResult {
        val execution = RuleExecution()
        return try {
            val target = physical(project)
            val inputs = readClosedProject(target)
            require(inputs.mapValues { sha(it.value) } == reviewed) { "Copied input differs from the reviewed Java graph" }
            require(readClosedProject(original).mapValues { sha(it.value) } == reviewed) { "Original Java graph changed after review" }
            val supported = inputs.filterKeys(JAVA_PATH::matches).mapNotNull { (file, bytes) ->
                val before = String(bytes, UTF_8)
                propose(file, before)?.let { Triple(file, before, it) }
            }
            require(supported.size == 1) { if (canonicalPair) "Reviewed canonical registry composition requires an ITEM factory and a ChunkGenerator codec factory in the same Java file" else if (itemTagKey) "Reviewed ITEM TagKey scope must contain one canonical native factory in one Java file" else if (chunkCodec) "Reviewed chunk codec scope must contain one canonical native DeferredRegister site in one Java file" else if (tagKeyAnalysis) "Reviewed TagKey scope must contain supported sites in exactly one Java file" else if (blockReverseAnalysis) "Reviewed BLOCK reverse scope must contain supported sites in exactly one Java file" else if (coordinates) "Reviewed coordinate scope must contain supported sites in exactly one Java file" else if (worldgen) "Reviewed Worldgen scope must contain supported native registry-key sites in exactly one Java file" else "Reviewed scope must contain exactly one supported native registry-key site" }
            val (file, before, edit) = supported.single()
            val line = 1 + before.take(edit.original[edit.highlight].begin()).count { it == '\n' }
            val matched = execution.match(ruleId, target.resolve(file), line)
            try {
                val beforeProof = prove(original, modern, edit, true)
                require(beforeProof.exactJavaSourceHashes() == reviewed.filterKeys(JAVA_PATH::matches)) { "Original compiler snapshot differs from the reviewed graph" }
                val staged = edit.staged.toByteArray(UTF_8)
                val expected = reviewed + (file to sha(staged))
                val tmp = Files.createTempDirectory("modporter-reviewed-key-")
                val output = try {
                    for ((rel, bytes) in inputs) {
                        val p = tmp.resolve(rel)
                        Files.createDirectories(p.parent)
                        if (JAVA_PATH.matches(rel)) Files.write(p, if (rel == file) staged else bytes)
                    }
                    val targetProof = prove(tmp, legacy, edit, false)
                    require(targetProof.exactJavaSourceHashes() == expected.filterKeys(JAVA_PATH::matches)) { "Unexpected target compiler source snapshot" }
                    edit.release(before, beforeProof, targetProof)
                        ?: throw IllegalArgumentException("Source/target compiler proofs or ordered classpath do not admit this edit")
                } finally {
                    Files.walk(tmp).use { paths ->
                        paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                    }
                }
                require(sha(output.toByteArray(UTF_8)) == expected.getValue(file)) { "Emitted bytes differ from certified source" }
                require(readClosedProject(original).mapValues { sha(it.value) } == reviewed) { "Original graph changed during attribution" }
                require(readClosedProject(target).mapValues { sha(it.value) } == reviewed) { "Destination graph changed during attribution" }
                if (write) {
                    val destination = target.resolve(file)
                    val replacement = Files.createTempFile(destination.parent, ".modporter-key-", ".tmp")
                    try {
                        Files.write(replacement, output.toByteArray(UTF_8))
                        Files.move(replacement, destination, ATOMIC_MOVE, REPLACE_EXISTING)
                    } finally {
                        Files.deleteIfExists(replacement)
                    }
                    emittedHashes = expected + TARGET_ENVELOPE.mapValues { sha(it.value.toByteArray(UTF_8)) }
                }
                matched.accept()
                if (tagKeyAnalysis) return execution.recordIn(PassResult(name, emptyList(), notes = listOf(
                    ReportNote("Reviewed BLOCK/BIOME TagKey analysis",
                        "${edit.original.size / 2} exact type-qualified native TagKey.create sites. " +
                            "Target draft ${expected.getValue(file)}. Analysis only: no output was written. " +
                            "This project was not run; see the stock Forge 47.3.0 and 43.5.0 scope in the verification guide. " +
                            "ITEM, tag loading and holder behavior are outside this scope."))))
                if (blockReverseAnalysis) return execution.recordIn(PassResult(name, emptyList(), notes = listOf(
                    ReportNote("Reviewed BLOCK reverse lookup",
                        "One reviewed Java file; ${edit.original.size / 2} exact type-qualified calls certified. " +
                            "Target draft ${expected.getValue(file)}. Analysis only: no output was written; " +
                            "target Registry.BLOCK is deprecated. Forge 43.5.0 was tested after registration; " +
                            "Forge 47.3.0 evidence is limited to the inspected binary lookup contract, not an executed runtime."))))
                execution.recordIn(PassResult(name, listOf(Change(target.resolve(file), line,
                    (if (coordinates) "Keep the certified native BlockPos coordinate construction" else "Keep the certified native registry key"), edit.original[edit.highlight].exactText(),
                    edit.target[edit.highlight].exactText(), Confidence.HIGH, ruleId)), notes = listOf(ReportNote(
                     "Reviewed compiler evidence", if (coordinates)
                        "Exact native BlockPos coordinate construction via $COORDINATE_PROFILE; original ${reviewed.getValue(file)}, " +
                            "target ${expected.getValue(file)}; ${edit.original.size} original and ${edit.target.size} target ABI spans."
                        else if (canonicalPair)
                        "Two separately authenticated canonical native factories in one file; " +
                            "original ${reviewed.getValue(file)}, target ${expected.getValue(file)}; " +
                            "${edit.original.size} original and ${edit.target.size} target ABI spans."
                        else if (itemTagKey)
                        "One certified native ITEM TagKey.create factory; original ${reviewed.getValue(file)}, " +
                            "target ${expected.getValue(file)}. Tag loading and other registry roles are outside this scope."
                        else if (chunkCodec)
                        "One canonical type-qualified native DeferredRegister<Codec<? extends ChunkGenerator>> factory; " +
                            "original ${reviewed.getValue(file)}, target ${expected.getValue(file)}. " +
                            "Dynamic registry roles and arbitrary codec implementations are not migrated."
                        else if (worldgen)
                        "${edit.original.size / 2} separately certified native worldgen key factories; original ${reviewed.getValue(file)}, " +
                            "target ${expected.getValue(file)}; ${edit.original.size} original and ${edit.target.size} target ABI spans."
                        else "One exact native registry role via ${checkNotNull(profile).name}; original ${reviewed.getValue(file)}, " +
                            "target ${expected.getValue(file)}; 2 original and 2 target ABI spans; no runtime parity claim."))))
            } catch (e: IllegalArgumentException) {
                matched.refuse(e.message ?: "Compiler proof refused the reviewed dimension-key match")
                execution.recordIn(PassResult(name, emptyList()))
            } catch (e: java.io.IOException) {
                matched.refuse("Compiler staging or atomic target write failed: ${e.javaClass.simpleName}")
                execution.recordIn(PassResult(name, emptyList()))
            }
        } catch (e: IllegalArgumentException) {
            execution.recordIn(PassResult(name, emptyList(), errors = listOf(e.message ?: "Reviewed rule input rejected")))
        } catch (e: java.io.IOException) {
            execution.recordIn(PassResult(name, emptyList(), errors = listOf("Reviewed graph unavailable: ${e.javaClass.simpleName}")))
        }
    }

    private fun prove(project: Path, classpath: List<Artifact>, edit: ReviewedEdit,
                      modern: Boolean): VerifiedJavaNativeSpans.Result {
        val probes = if (modern) edit.original else edit.target
        val owners = edit.owners(classpath, modern)
        return VerifiedJavaNativeSpans.prove(project, listOf(project.resolve(ROOT)), classpath, owners, probes)
    }

    companion object {
        const val ID = "forge1192-reviewed-dimension-key"
        private const val CHUNK_CODEC_ID = "forge1192-reviewed-chunk-codec-register"
        private const val CHUNK_CODEC_PROFILE = "PUBLISHER_1201_TO_FORGE_435_CHUNK_CODEC_DEFERRED_REGISTER"
        private const val FEATURE_PRODUCER_APPLY_ID = "forge1192-reviewed-feature-producer-apply"
        private const val FEATURE_PRODUCER_APPLY_PROFILE = "PUBLISHER_1201_TO_FORGE_435_FEATURE_PRODUCER_CERTIFIED_APPLY"
        private const val FEATURE_PRODUCER_PREVIEW_ID = "forge1192-reviewed-feature-producer-preview"
        private const val FEATURE_PRODUCER_PREVIEW_PROFILE = "PUBLISHER_1201_TO_FORGE_435_FEATURE_PRODUCER_PREVIEW"
        private const val FEATURE_COUNT_ORIGINAL_SDK = "a80e9ef499ed1ab9796ff02ff1d5b1ef1b6be7508bd2b96151e296bfe129cf12"
        private const val FEATURE_PRODUCER_ORIGINAL_SDK = "7605b037b261dd01dd20a6a3d1ce03f9ae6a9b8acf232f3c455fd70b803f2d04"
        private val FEATURE_PRODUCER_TARGET_PINS = listOf(
            "08ecb693f26a58ae7702d0b3bd31abc7a4349f4455ff623b9b556ae758c70f8b",
            "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
            "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7",
            "d3999291855de495c94c743761b8ab5176cfeabe281a5ab0d8e8d45326fd703e",
            "d5be94d65e87bd219fb3193ad1517baa55a3b88fc91d21cf735826ab5af087b9",
            "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d",
        )
        private const val FEATURE_BOOTSTRAP_INTAKE_ID = "forge1192-reviewed-feature-bootstrap-intake"
        private const val FEATURE_BOOTSTRAP_INTAKE_PROFILE = "PUBLISHER_1201_TO_FORGE_435_FEATURE_BOOTSTRAP_INTAKE"
        private val FEATURE_BOOTSTRAP_ORIGINAL_PINS = listOf(
            "2c763707941873803b8b672d3d2bcef2e17ea8e3035cf13c43fa27d72ac4138a",
            "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7",
            "a42edc9cab792e39fe39bb94f3fca655ed157ff87a8af78e1d6ba5b07c4a00ab",
            "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef",
        )
        private const val CANONICAL_PAIR_ID = "forge1192-reviewed-canonical-registry-factory-composition"
        private const val CANONICAL_PAIR_PROFILE = "PUBLISHER_1201_TO_FORGE_435_ITEM_AND_CHUNK_CODEC_FACTORIES"
        private const val ITEM_TAG_KEY_ID = "forge1192-reviewed-item-tag-key"
        private const val ITEM_TAG_KEY_PROFILE = "PUBLISHER_1201_TO_FORGE_435_ITEM_TAG_KEY"
        private const val TAG_KEY_ID = "forge1192-reviewed-tag-key-analysis"
        private const val TAG_KEY_PROFILE = "PUBLISHER_1201_TO_FORGE_435_TAG_KEY_BLOCK_BIOME_ANALYSIS"
        private const val BLOCK_REVERSE_ID = "forge1192-reviewed-block-reverse-analysis"
        private const val BLOCK_REVERSE_PROFILE = "PUBLISHER_1201_TO_FORGE_435_BLOCK_REVERSE_LOOKUP_ANALYSIS"
        private const val COMBINED_ID = "forge1192-reviewed-coordinate-nominal-analysis"
        private const val COMBINED_PROFILE = "PUBLISHER_1201_TO_FORGE_435_COORDINATE_LEVEL_STEM_ANALYSIS"
        private const val COORDINATE_ID = "forge1192-reviewed-blockpos-coordinate-factories"
        private const val COORDINATE_PROFILE = "PUBLISHER_1201_TO_FORGE_435_BLOCKPOS_COORDINATE_FACTORIES"
        private const val ROOT = "src/main/java"
        private val HASH = Regex("[0-9a-f]{64}")
        internal val SOURCE_ENVELOPE = linkedMapOf(
            "build.gradle" to ("""
                plugins {
                    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
                }
                minecraft {
                    mappings channel: mapping_channel, version: mapping_version
                }
                dependencies {
                    minecraft "net.minecraftforge:forge:${'$'}{minecraft_version}-${'$'}{forge_version}"
                }
            """.trimIndent() + "\n"),
            "gradle.properties" to "minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n",
            "gradle/wrapper/gradle-wrapper.properties" to "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n",
        )
        internal val TARGET_ENVELOPE = SOURCE_ENVELOPE.mapValues { (name, text) ->
            when (name) {
                "build.gradle" -> text.replace("[6.0,6.2)", "6.0.54")
                "gradle.properties" -> text.replace("1.20.1", "1.19.2").replace("47.3.0", "43.5.0")
                else -> text.replace("8.12-bin.zip", "8.8-bin.zip")
            }
        }
        internal val JAVA_PATH = Regex("""src/main/java/(?:[A-Za-z0-9_$]+/)*[A-Za-z0-9_$]+[.]java""")
        internal fun sha(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        internal fun physical(path: Path): Path = path.toAbsolutePath().normalize().also {
            require(it == it.toRealPath()) { "Symlinked reviewed rule path" }
        }

        internal fun readClosedProject(project: Path): Map<String, ByteArray> {
            val java = project.resolve(ROOT)
            require(Files.isDirectory(java, NOFOLLOW_LINKS)) { "Expected explicit src/main/java root" }
            val entries = sortedMapOf<String, ByteArray>()
            Files.walk(project).use { paths ->
                val iterator = paths.iterator()
                var count = 0
                while (iterator.hasNext()) {
                    val p = iterator.next()
                    require(++count <= 128 && !Files.isSymbolicLink(p)) { "Unsupported Java tree size or symlink" }
                    if (Files.isDirectory(p, NOFOLLOW_LINKS)) {
                        require(java.startsWith(p) || p.startsWith(java) ||
                            p == project.resolve("gradle") || p == project.resolve("gradle/wrapper")) { "Custom build tree or generated source directory is outside the reviewed rule scope" }
                        continue
                    }
                    val rel = project.relativize(p).joinToString("/")
                    require(Files.isRegularFile(p, NOFOLLOW_LINKS) && (JAVA_PATH.matches(rel) || rel in SOURCE_ENVELOPE) &&
                        Files.size(p) <= 256_000 && entries.size < 19) { "Only the closed Java graph and exact static ForgeGradle envelope are admitted" }
                    val bytes = Files.readAllBytes(p)
                    require(bytes.size <= 256_000) { "Oversized reviewed Java source" }
                    entries[rel] = bytes
                }
            }
            require(entries.keys.any(JAVA_PATH::matches) && entries.keys.containsAll(SOURCE_ENVELOPE.keys)) { "Incomplete static ForgeGradle and Java source envelope" }
            return entries
        }

        /** Isolated operator tool: compiler-checked build input, NOT an admission or ordinary Port output. */
        internal fun exportUnsignedStage(path: Path, source: Path, runtime: Artifact, authority: Path, destination: Path) {
            val project = physical(source)
            val rule = load(path, project, allowAnalysisOnly = true)
            require(rule.featureProducerPreview && rule.featureWorkspace == null) { "Use only the feature producer preview manifest" }
            com.modporter.core.provenance.TrustedNativeReceipt.fromOwnerDeployment(authority, project)
            require(destination.isAbsolute && destination == destination.normalize() && !destination.startsWith(project) &&
                physical(destination.parent) == destination.parent && Files.getOwner(destination.parent) == Files.getOwner(authority) &&
                Files.getPosixFilePermissions(destination.parent) == java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")) {
                "Unsigned staging needs a new destination in an external owner-only 0700 directory"
            }
            val proof = rule.analyzeFeatureBootstrap(project)
            val checked = requireNotNull(rule.checkedStage) { "No exact 19+7 feature producer stage" }
            require(proof.errors.isEmpty() && proof.refusals.isEmpty()) { "Compiler-only preview refused" }
            val raw = readClosedProject(project)
            require(raw.mapValues { sha(it.value) } == rule.reviewed) { "Input changed after compiler stage" }
            val stagedJava = checked.source.toByteArray(UTF_8)
            val linked = Forge1192FeatureWorkspace.unsignedStagingBinding(project, runtime, TARGET_ENVELOPE.getValue("build.gradle").toByteArray(UTF_8))
            val files = raw + TARGET_ENVELOPE.mapValues { it.value.toByteArray(UTF_8) } + (checked.path to stagedJava) + linked
            val descriptor = listOf(
                "schema\tmodporter-unsigned-stage-v1",
                "source\t" + Forge1192FeatureWorkspace.fingerprint(rule.reviewed),
                "target\t" + rule.featureTargetIdentity(checked.path, sha(stagedJava)),
                "sdk\t" + Forge1192FeatureWorkspace.compilerClosure(rule.modern, rule.legacy),
                "runtime\t" + Forge1192FeatureWorkspace.runtimeDigest(),
                "staged-file\t" + checked.path,
            ).joinToString("\n", postfix = "\n").toByteArray(UTF_8)
            Files.createDirectory(destination, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")))
            val out = destination.resolve("unsigned-build-input")
            Files.createDirectory(out)
            files.toSortedMap().forEach { (rel, data) ->
                val to = out.resolve(rel)
                Files.createDirectories(to.parent)
                Files.write(to, data, java.nio.file.StandardOpenOption.CREATE_NEW)
            }
            Files.write(destination.resolve("UNSIGNED-STAGE.tsv"), descriptor, java.nio.file.StandardOpenOption.CREATE_NEW)
        }

        fun load(path: Path, source: Path, allowAnalysisOnly: Boolean = false, authority: Path? = null): ReviewedForge1192DimensionKey {
            val project = physical(source)
            val manifest = physical(path)
            require(!manifest.startsWith(project) && Files.isRegularFile(manifest, NOFOLLOW_LINKS) && Files.size(manifest) <= 16_384) {
                "Reviewed rule input must be an external bounded manifest"
            }
            val lines = Files.readAllLines(manifest, UTF_8)
            val header = requireNotNull(lines.firstOrNull()) { "Missing reviewed rule input header" }.split('\t')
            require(lines.size in 9..27 && header.size == 2 && header[0] == "profile") {
                "Unknown or missing reviewed rule profile"
            }
            val profile = Forge1192CertifiedDimensionKey.Profile.values().singleOrNull { it.name == header[1] }
            val combined = header[1] == COMBINED_PROFILE
            val blockReverse = header[1] == BLOCK_REVERSE_PROFILE
            val tagKey = header[1] == TAG_KEY_PROFILE
            val itemTagKey = header[1] == ITEM_TAG_KEY_PROFILE
            val canonicalPair = header[1] == CANONICAL_PAIR_PROFILE
            val chunkCodec = header[1] == CHUNK_CODEC_PROFILE
            val featureProducerApply = header[1] == FEATURE_PRODUCER_APPLY_PROFILE
            require(authority == null || featureProducerApply) { "The selected reviewed profile does not accept an owner native authority" }
            val featureProducerPreview = featureProducerApply || header[1] == FEATURE_PRODUCER_PREVIEW_PROFILE
            val featureBootstrapIntake = featureProducerPreview || header[1] == FEATURE_BOOTSTRAP_INTAKE_PROFILE
            require(!featureBootstrapIntake || allowAnalysisOnly || featureProducerApply) { "Feature builder intake is analysis-only; use analyze or port --dry-run" }
            require(!tagKey || allowAnalysisOnly) { "TagKey profile is analysis-only; use analyze or port --dry-run" }
            require(!blockReverse || allowAnalysisOnly) { "BLOCK reverse lookup profile is analysis-only; use analyze or port --dry-run" }
            require(profile != null || header[1] == COORDINATE_PROFILE || combined || blockReverse || tagKey || itemTagKey || canonicalPair || chunkCodec || featureBootstrapIntake) { "Unknown or missing reviewed rule profile" }
            require(!combined || allowAnalysisOnly) { "Combined reviewed profile is analysis-only; use analyze or port --dry-run" }
            val sources = sortedMapOf<String, String>()
            val modern = mutableListOf<Artifact>()
            val legacy = mutableListOf<Artifact>()
            var featureRuntime: Artifact? = null
            var featureWitness: Artifact? = null
            for (line in lines.drop(1)) {
                val cols = line.split('\t')
                require(cols.size == 3 && HASH.matches(cols[1])) { "Invalid reviewed rule manifest record" }
                val (kind, digest, value) = cols
                when (kind) {
                    "source" -> require((JAVA_PATH.matches(value) || value in SOURCE_ENVELOPE) && sources.putIfAbsent(value, digest) == null) {
                        "Invalid or duplicate reviewed Java source"
                    }
                    "modern", "target" -> {
                        val p = Path.of(value)
                        require(p.isAbsolute && p == physical(p) && !p.startsWith(project)) { "Expected physical external SDK path" }
                        (if (kind == "modern") modern else legacy) += Artifact(p, digest)
                    }
                    "runtime", "native-witness" -> {
                        require(featureProducerApply) { "Runtime/native witness is not admitted on this reviewed profile" }
                        val external = Path.of(value)
                        require(external.isAbsolute && external == physical(external) && !external.startsWith(project)) { "Expected physical external feature witness path" }
                        if (kind == "runtime") {
                            require(featureRuntime == null) { "Duplicate feature runtime record" }
                            featureRuntime = Artifact(external,digest)
                        } else {
                            require(featureWitness == null) { "Duplicate feature native witness record" }
                            featureWitness = Artifact(external,digest)
                        }
                    }
                    else -> throw IllegalArgumentException("Unknown reviewed rule record")
                }
            }
            val discovered = readClosedProject(project)
            require(SOURCE_ENVELOPE.all { (rel, text) -> discovered[rel]?.contentEquals(text.toByteArray(UTF_8)) == true }) {
                "Reviewed rule admits only the exact static ForgeGradle build envelope, without sourceSets or custom build inputs"
            }
            val targetCount = if (featureProducerPreview) 6 else if (featureBootstrapIntake) 0 else if (combined || blockReverse || tagKey || itemTagKey || canonicalPair || chunkCodec || profile == Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY) 3 else if (profile == Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY) 1 else 2
            val modernCount = if (featureBootstrapIntake) 4 else if (combined) 6 else if (blockReverse || tagKey || itemTagKey || canonicalPair || chunkCodec || profile == Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY) 3 else if (profile == null) 2 else 5
            require(modern.size == modernCount && legacy.size == targetCount && discovered.mapValues { sha(it.value) } == sources) {
                "Reviewed Java hashes or exact compiler inputs are incomplete"
            }
            val runtimeScope = if (featureProducerApply) Forge1192FeatureWorkspace.load(project,
                requireNotNull(featureRuntime) { "Missing exact private feature runtime" },
                requireNotNull(featureWitness) { "Missing verified native feature witness" }, authority) else null
            val rule = ReviewedForge1192DimensionKey(profile, combined, blockReverse, tagKey, itemTagKey, canonicalPair, chunkCodec,
                featureBootstrapIntake, featureProducerPreview, runtimeScope, project, sources.toMap(), modern.toList(), legacy.toList())
            if (runtimeScope != null && !allowAnalysisOnly) {
                val preflight = rule.analyzeFeatureBootstrap(project)
                require(preflight.errors.isEmpty() && preflight.refusals.isEmpty() && rule.preparedFeature != null) {
                    "Feature producer refused before copying: " + (preflight.errors + preflight.refusals.map { it.reason }).joinToString("; ")
                }
            }
            return rule
        }
    }
}

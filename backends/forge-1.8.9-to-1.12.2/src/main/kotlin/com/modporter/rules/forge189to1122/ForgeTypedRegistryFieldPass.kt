package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFileAttributeView
import java.security.MessageDigest
import java.util.jar.JarFile
import java.util.HexFormat

/** Opt-in only, with one atomic edited Java file in a bounded complete source cohort. */
internal abstract class ForgeTypedRegistryFieldPass(
    private val inputs: Path,
    private val schema: TypedRegistryFieldSchema,
    private val selectedProfile: String,
    private val targetSdkSha256: String = targetPin,
    private val fields: List<TypedRegistryFieldSchema> = listOf(schema),
    private val previewOnly: Boolean = false,
    private val construction: TypedConstructionContract? = null,
    private val explicitPlanner: ((ForgeTypedRegistryFieldPlanner, Map<Path, String>, Path, Path, Boolean) -> List<ForgeTypedRegistryFieldPlanner.Prepared>)? = null,
    private val stagedOwner: String = schema.owner,
    private val explicitDescription: Pair<String, String>? = null
) : ProjectScopedPass {
    protected data class InspectionOutcome(val file: Path, val line: Int, val refusal: String?)
    protected open val inspectionTitle: String? get() = null
    protected open fun inspect(
        planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>, oldSdk: Path, targetSdk: Path
    ): List<InspectionOutcome>? = null

    private val label get() = inspectionTitle ?: if (previewOnly) "client field union" else schema.label
    private val planner = ForgeTypedRegistryFieldPlanner(schema)
    override val name get() = inspectionTitle ?: "Forge compiler-bound vanilla $label fields (opt-in)"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(selectedProfile)
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = if (previewOnly)
        PassResult(name, emptyList(), errors = listOf(inspectionTitle?.let {
            "$it is Analyze-only; no source edits are applied"
        } ?: "The typed client field union is Analyze-only; no source edits are applied"))
    else run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, commit: Boolean): PassResult {
        var observation: ReportNote? = null
        var oldMatches: ReportNote? = null
        fun notes() = listOfNotNull(observation, oldMatches)
        return try {
            val manifest = inputs.toAbsolutePath().normalize()
            val manifestBefore = read(manifest, 16384)
            val rows = manifestBefore.removeSuffix("\n").split('\n')
            require((rows.size == 3 || previewOnly && rows.size in setOf(5,12)) && rows[0] == selectedProfile) {
                "Expected selected $label profile, pinned SDKs, and optionally observed inventory and client support inputs"
            }
            require(inspectionTitle == null || rows.size == 3) { "Inspection accepts only the explicit paired SDKs" }
            require(!commit || rows.size == 3) { "An observed Java inventory is Analyze-only and cannot authorize writes" }
            val pins = rows.subList(1,3).map(Path::of)
            val observed = if (rows.size >= 5) {
                val path = Path.of(rows[3])
                val digest = rows[4]
                require(Regex("[a-f0-9]{64}").matches(digest)) { "Invalid observed Java inventory digest" }
                Observed(path,digest)
            } else null
            val support = if (rows.size == 12) {
                require(targetSdkSha256 == clientPin && rows[5] == Forge189ClientCompilerLibraries.version) {
                    "Client compiler support has to be explicitly selected on the pinned client SDK"
                }
                rows.drop(6).map(Path::of)
            } else emptyList()
            fun verifyCompilerInputs(): Pair<List<Path>,List<Path>> {
                checkPins(pins)
                return if (support.isEmpty()) listOf(pins[0]) to listOf(pins[1])
                else Forge189ClientCompilerLibraries.verify(pins[0], pins[1], support.take(3), support.drop(3))
            }
            val compilerInputs = verifyCompilerInputs()
            val sourceRoot = projectDir.toAbsolutePath().normalize()
            val beforeCohort = capture(sourceRoot, !commit, observed)
            if (observed != null) observation = ReportNote("Observed Java inputs, preview only",
                "Receipt agrees with ${beforeCohort.sources.size} independently enumerated physical Java units and exact control bytes. It does not authenticate the producer, prove other Gradle behavior, grant classpath authority or authorize writes.")
            if (beforeCohort.sources.isEmpty()) return PassResult(name, emptyList())
            fun revalidate() {
                verifyCompilerInputs()
                require(read(manifest, 16384) == manifestBefore) { "$label input manifest changed" }
                if (!beforeCohort.topology.hasGradle)
                    requireCohortPreimage(sourceRoot, beforeCohort.sources)
                else require(capture(sourceRoot, true, observed) == beforeCohort) { "$label exact Gradle cohort preimage changed" }
            }
            val onOldMatches: ((Map<String, Int>) -> Unit)? = if (observed == null) null else { counts ->
                oldMatches = ReportNote("Old SDK matches only",
                    "Not target-accepted. " + counts.toSortedMap().entries.joinToString { (owner, count) -> "$owner: $count" })
            }
            if (inspectionTitle != null) {
                require(!commit && rows.size == 3) { "Inspection requires the explicit paired SDKs and cannot authorize writes" }
                val findings = requireNotNull(inspect(planner, beforeCohort.sources, pins[0], pins[1]))
                revalidate()
                val decisions = RuleExecution()
                findings.forEach { finding ->
                    val match = decisions.match(selectedProfile, finding.file, finding.line)
                    if (finding.refusal == null) match.accept() else match.refuse(finding.refusal)
                }
                return decisions.recordIn(PassResult(name, emptyList(), notes = notes() + ReportNote(
                    "Spelling check only",
                    "Accepted observations preserve the configured tile ID spelling in both pinned compilers; this is not a source edit, runtime save migration, pack-wide key uniqueness proof, or registration lifecycle acceptance."
                )))
            }
            val prepared = try {
                if (explicitPlanner != null) {
                    explicitPlanner.invoke(planner, beforeCohort.sources, pins[0], pins[1], commit)
                } else if (construction == null) {
                    planner.prepareUnion(beforeCohort.sources, compilerInputs.first, compilerInputs.second,
                        commit, fields, onOldMatches)
                } else {
                    planner.prepareConstructionWithFields(beforeCohort.sources, pins[0], pins[1], commit, construction)
                }
            } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                if (observed != null) revalidate()
                throw failure
            } catch (held: ForgeTypedRegistryFieldPlanner.HeldField) {
                if (observed != null) revalidate()
                val decisions = RuleExecution()
                decisions.match(selectedProfile, held.file, held.line).refuse(requireNotNull(held.message))
                return decisions.recordIn(PassResult(name, emptyList(), notes = notes()))
            }
            if (observed != null || prepared.isNotEmpty()) revalidate()
            if (prepared.isEmpty()) return PassResult(name, emptyList(), notes = notes())
            if (commit) {
                val one = prepared.single()
                val source = one.file
                val tmp = Files.createTempFile(source.parent, ".forge-registry-field-", ".tmp")
                try {
                    Files.writeString(tmp, one.text, UTF_8, NOFOLLOW_LINKS, WRITE, TRUNCATE_EXISTING)
                    Files.getFileAttributeView(source, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)?.let {
                        Files.setPosixFilePermissions(tmp, it.readAttributes().permissions())
                    }
                    revalidate()
                    Files.move(tmp, source, ATOMIC_MOVE, REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(tmp)
                }
            }
            val decisions = RuleExecution()
            val changes = prepared.map { update ->
                update.lines.forEach { line -> decisions.match(selectedProfile, update.file, line).accept() }
                val summary = when {
                    explicitDescription != null -> explicitDescription.first
                    explicitPlanner != null -> "Port the closed native callback without changing the authored entry body"
                    construction != null -> "Migrate exact typed stock construction and field with verified native signatures"
                    else -> "Rename exact typed stock $label fields with verified identical native descriptors"
                }
                Change(update.file, 1, summary,
                    beforeCohort.sources.getValue(update.file), update.text, Confidence.HIGH, selectedProfile)
            }
            val scopeNotes = mutableListOf(
                ReportNote("$label scope", when {
                    explicitDescription != null -> explicitDescription.second
                    explicitPlanner != null -> "Both callback signatures and the preserved authored body were verified in the complete pinned Java cohort."
                    construction != null -> "Exact native field and constructor owners, signatures and source spans were verified in the complete pinned Java cohort."
                    else -> "Exact native declaration and every staged output field owner, descriptor and source span were verified in the complete pinned Java cohort."
                })
            )
            scopeNotes.addAll(notes())
            if (observed == null && beforeCohort.topology.hasGradle) scopeNotes.add(
                ReportNote("Gradle preview only", "Closed literal Gradle Java source topology read without executing scripts. No Gradle migration is applied; the normal Port path has no atomic project publication.")
            )
            decisions.recordIn(PassResult(name, changes, notes = scopeNotes))
        } catch (failure: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf(failure.message ?: "Closed $label proof not established"),
                notes = notes())
        } catch (failure: IOException) {
            PassResult(name, emptyList(), errors = listOf("$label physical input or source replacement unavailable: " + failure.javaClass.simpleName),
                notes = notes())
        }

    }

    internal fun requireCohortPreimage(root: Path, before: Map<Path, String>) {
        require(readCohort(root) == before) { "$label exact Java cohort preimage changed" }
    }

    internal fun readCohort(root: Path): Map<Path, String> = capture(root, false).sources

    private data class Cohort(
        val topology: ForgePhysicalJavaTopology.Inventory,
        val sources: Map<Path, String>
    )

    private data class Observed(val path: Path, val digest: String)

    private fun capture(root: Path, gradlePreview: Boolean, observed: Observed? = null): Cohort {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) {
            "$label profile requires a physical src/main/java root"
        }
        if (!gradlePreview) require(rootGradleDeclarations.none { Files.exists(root.resolve(it), NOFOLLOW_LINKS) }) {
            "$label profile supports one source-only Java root for writes, not build scripts or additional JVM sources; Gradle is preview only"
        }
        val selectedReceipt = observed?.let {
            val bytes = readBytes(it.path, 262144)
            require(ForgeObservedJavaInventory.sha256(bytes) == it.digest) { "Observed Java inventory digest mismatch" }
            UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        }
        val topology = if (selectedReceipt == null) ForgePhysicalJavaTopology.resolve(root, ::read) else null
        require(selectedReceipt == null || !Files.exists(root.resolve("buildSrc"), NOFOLLOW_LINKS)) {
            "Observed Java inventory does not cover Gradle buildSrc"
        }
        val controls = if (selectedReceipt == null) emptyMap() else ForgeObservedJavaInventory.controlNames
            .map(root::resolve).filter { Files.exists(it, NOFOLLOW_LINKS) }
            .associateWith { ForgeObservedJavaInventory.sha256(readBytes(it, 1048576)) }
        val files = mutableListOf<Path>()
        Files.walk(root).use { paths ->
            paths.forEach { path ->
                require(!Files.isSymbolicLink(path)) { "Symbolic link or external source root in $label cohort" }
                if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    if (path in controls || path in topology?.declarations.orEmpty()) return@forEach
                    val n = path.fileName.toString().lowercase(java.util.Locale.ROOT)
                    require(n !in setOf("pom.xml", "gradle.properties") && sourceTopologyHolds.none(n::endsWith)) {
                        "$label profile supports one source-only Java root, not build scripts or additional JVM sources"
                    }
                    if (n.endsWith(".java")) {
                        require(topology == null || topology.roots.any(path::startsWith)) { "Alternate Java source root in $label cohort" }
                        ensurePhysical(path)
                        files.add(path)
                        require(files.size <= maxUnits) { "$label Java cohort exceeds $maxUnits physical units" }
                    }
                }
            }
        }
        var total = 0
        val values = linkedMapOf<Path, String>()
        for (file in files.sorted()) {
            val source = read(file, maxFileBytes)
            total += source.toByteArray(UTF_8).size
            require(total <= maxCohortBytes) { "$label Java cohort exceeds $maxCohortBytes UTF-8 bytes" }
            values[file] = source
        }
        if (topology != null) return Cohort(topology, values)
        val proof = ForgeObservedJavaInventory.compare(root, requireNotNull(selectedReceipt), values, controls)
        return Cohort(ForgePhysicalJavaTopology.Inventory(proof.roots, proof.controlHashes), values)
    }

    private fun ensurePhysical(path: Path) {
        require(path.isAbsolute && path.normalize() == path &&
            Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
            "$label inputs must be canonical physical regular files"
        }
    }

    private fun read(path: Path, limit: Int): String =
        UTF_8.newDecoder().decode(ByteBuffer.wrap(readBytes(path,limit))).toString()

    private fun readBytes(path: Path, limit: Int): ByteArray {
        ensurePhysical(path)
        val bytes = Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "$label source or manifest exceeds its bounded input scope" }
        return bytes
    }

    private fun checkPins(paths: List<Path>) {
        val expected = listOf(oldPin, targetSdkSha256)
        for ((i, path) in paths.withIndex()) {
            ensurePhysical(path)
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
                val block = ByteArray(65536)
                while (true) {
                    val count = input.read(block)
                    if (count < 0) break
                    digest.update(block, 0, count)
                }
            }
            require(HexFormat.of().formatHex(digest.digest()) == expected[i]) {
                "$label " + listOf("old named SDK", "target named SDK")[i] + " pin mismatch"
            }
            JarFile(path.toFile(), false).use { jar ->
                val attrs = jar.manifest?.mainAttributes
                require(attrs?.getValue("Class-Path") == null && attrs?.getValue("Multi-Release") == null &&
                    jar.stream().noneMatch { it.name.startsWith("META-INF/versions/", ignoreCase = true) } &&
                    jar.getJarEntry("META-INF/INDEX.LIST") == null &&
                    fields.all {
                        val stockOwner = if (i == 1 && it.owner == schema.owner) stagedOwner else it.owner
                        jar.getJarEntry(stockOwner.replace('.', '/') + ".class") != null
                    } &&
                    (construction == null || jar.getJarEntry(
                        (if (i == 0) construction.oldOwner else construction.targetOwner).replace('.', '/') + ".class"
                    ) != null)) {
                    "Named $label SDK includes alternate class loading or does not contain the stock owner"
                }
            }
        }
    }

    companion object {
        private val rootGradleDeclarations = setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")
        private const val maxUnits = 32
        private const val maxFileBytes = 1_048_576
        private const val maxCohortBytes = 2_097_152
        private val sourceTopologyHolds=setOf(".kt",".kts",".groovy",".scala",".sbt",".gradle",".class",".jar",".clj")
        const val clientPin = "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val oldPin = "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
        private const val targetPin = "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec"
    }
}

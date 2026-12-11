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
    private val previewOnly: Boolean = false
) : ProjectScopedPass {
    private val label = if (previewOnly) "client field union" else schema.label
    private val planner = ForgeTypedRegistryFieldPlanner(schema)
    override val name = "Forge compiler-bound vanilla $label fields (opt-in)"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(selectedProfile)
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = if (previewOnly)
        PassResult(name, emptyList(), errors = listOf("The typed client field union is Analyze-only; no source edits are applied"))
    else run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, commit: Boolean): PassResult {
        return try {
            val manifest = inputs.toAbsolutePath().normalize()
            val manifestBefore = read(manifest, 16384)
            val rows = manifestBefore.removeSuffix("\n").split('\n')
            require(rows.size == 3 && rows[0] == selectedProfile) {
                "Expected selected $label profile followed by old and target named SDK paths"
            }
            val pins = rows.drop(1).map(Path::of)
            checkPins(pins)
            val sourceRoot = projectDir.toAbsolutePath().normalize()
            val beforeCohort = capture(sourceRoot, !commit)
            if (beforeCohort.sources.isEmpty()) return PassResult(name, emptyList())
            val prepared = try {
                planner.prepareUnion(beforeCohort.sources, pins[0], pins[1], commit, fields)
            } catch (held: ForgeTypedRegistryFieldPlanner.HeldField) {
                val decisions = RuleExecution()
                decisions.match(selectedProfile, held.file, held.line).refuse(requireNotNull(held.message))
                return decisions.recordIn(PassResult(name, emptyList()))
            }
            if (prepared.isEmpty()) return PassResult(name, emptyList())

            fun revalidate() {
                checkPins(pins)
                require(read(manifest, 16384) == manifestBefore) { "$label input manifest changed" }
                if (!beforeCohort.topology.hasGradle)
                    requireCohortPreimage(sourceRoot, beforeCohort.sources)
                else require(capture(sourceRoot, true) == beforeCohort) { "$label exact Gradle cohort preimage changed" }
            }
            revalidate()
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
                Change(update.file, 1, "Rename exact typed stock $label fields with verified identical native descriptors",
                    beforeCohort.sources.getValue(update.file), update.text, Confidence.HIGH, selectedProfile)
            }
            val scopeNotes = mutableListOf(
                ReportNote("$label scope", "Exact native declaration and every staged output field owner, descriptor and source span were verified in the complete pinned Java cohort.")
            )
            if (beforeCohort.topology.hasGradle) scopeNotes.add(
                ReportNote("Gradle preview only", "Closed literal Gradle Java source topology read without executing scripts. No Gradle migration is applied; the normal Port path has no atomic project publication.")
            )
            decisions.recordIn(PassResult(name, changes, notes = scopeNotes))
        } catch (failure: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf(failure.message ?: "Closed $label proof not established"))
        } catch (failure: IOException) {
            PassResult(name, emptyList(), errors = listOf("$label physical input or source replacement unavailable: " + failure.javaClass.simpleName))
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

    private fun capture(root: Path, gradlePreview: Boolean): Cohort {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) {
            "$label profile requires a physical src/main/java root"
        }
        if (!gradlePreview) require(rootGradleDeclarations.none { Files.exists(root.resolve(it), NOFOLLOW_LINKS) }) {
            "$label profile supports one source-only Java root for writes, not build scripts or additional JVM sources; Gradle is preview only"
        }
        val topology = ForgePhysicalJavaTopology.resolve(root, ::read)
        val files = mutableListOf<Path>()
        Files.walk(root).use { paths ->
            paths.forEach { path ->
                require(!Files.isSymbolicLink(path)) { "Symbolic link or external source root in $label cohort" }
                if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    if (path in topology.declarations) return@forEach
                    val n = path.fileName.toString().lowercase(java.util.Locale.ROOT)
                    require(n !in setOf("pom.xml", "gradle.properties") && sourceTopologyHolds.none(n::endsWith)) {
                        "$label profile supports one source-only Java root, not build scripts or additional JVM sources"
                    }
                    if (n.endsWith(".java")) {
                        require(topology.roots.any(path::startsWith)) { "Alternate Java source root in $label cohort" }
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
        return Cohort(topology, values)
    }

    private fun ensurePhysical(path: Path) {
        require(path.isAbsolute && path.normalize() == path &&
            Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
            "$label inputs must be canonical physical regular files"
        }
    }

    private fun read(path: Path, limit: Int): String {
        ensurePhysical(path)
        val bytes = Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "$label source or manifest exceeds its bounded input scope" }
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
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
                    fields.all { jar.getJarEntry(it.owner.replace('.', '/') + ".class") != null }) {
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

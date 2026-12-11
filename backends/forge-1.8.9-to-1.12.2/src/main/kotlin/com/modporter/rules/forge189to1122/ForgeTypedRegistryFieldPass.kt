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

/** Opt-in only, with one atomic Java file in the supported source cohort. */
internal abstract class ForgeTypedRegistryFieldPass(
    private val inputs: Path,
    private val schema: TypedRegistryFieldSchema,
    private val selectedProfile: String
) : ProjectScopedPass {
    private val label = schema.label
    private val planner = ForgeTypedRegistryFieldPlanner(schema)
    override val name = "Forge compiler-bound vanilla $label fields (opt-in)"
    override val order = Int.MIN_VALUE
    override val registeredRuleIds = setOf(selectedProfile)
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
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
            val source = oneJava(sourceRoot) ?: return PassResult(name, emptyList())
            val before = read(source, 1048576)
            val prepared = try {
                planner.prepare(source, before, pins[0], pins[1])
            } catch (held: ForgeTypedRegistryFieldPlanner.HeldField) {
                val decisions = RuleExecution()
                decisions.match(selectedProfile, source, held.line).refuse(requireNotNull(held.message))
                return decisions.recordIn(PassResult(name, emptyList()))
            }
            val after = prepared.text
            if (after == before) return PassResult(name, emptyList())

            fun revalidate() {
                checkPins(pins)
                require(read(manifest, 16384) == manifestBefore && oneJava(sourceRoot) == source &&
                    read(source, 1048576) == before) { "$label input or exact Java preimage changed" }
            }
            revalidate()
            if (commit) {
                val tmp = Files.createTempFile(source.parent, ".forge-registry-field-", ".tmp")
                try {
                    Files.writeString(tmp, after, UTF_8, NOFOLLOW_LINKS, WRITE, TRUNCATE_EXISTING)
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
            prepared.lines.forEach { line -> decisions.match(selectedProfile, source, line).accept() }
            decisions.recordIn(PassResult(name, listOf(Change(source, 1, "Rename exact typed stock $label fields with verified identical native descriptors",
                before, after, Confidence.HIGH, selectedProfile)), notes = listOf(
                ReportNote("$label scope", "The exact stock declaration and every staged output field owner, descriptor and source span were verified against the pinned named SDKs. Static imports and authored shadows are held.")
            )))
        } catch (failure: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf(failure.message ?: "Closed $label proof not established"))
        } catch (failure: IOException) {
            PassResult(name, emptyList(), errors = listOf("$label physical input or source replacement unavailable: " + failure.javaClass.simpleName))
        }

    }

    private fun oneJava(root: Path): Path? {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) {
            "$label profile requires a physical src/main/java root"
        }
        val files = mutableListOf<Path>()
        Files.walk(root).use { paths ->
            paths.forEach { path ->
                require(!Files.isSymbolicLink(path)) { "Symbolic link or external source root in $label cohort" }
                if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    val n = path.fileName.toString().lowercase(java.util.Locale.ROOT)
                    require(n != "pom.xml" && sourceTopologyHolds.none(n::endsWith)) {
                        "$label profile supports one source-only Java root, not build scripts or additional JVM sources"
                    }
                    if (n.endsWith(".java")) files.add(path)
                }
            }
        }
        if (files.isEmpty()) return null
        require(files.size == 1 && files.single().toRealPath() == files.single() &&
            files.single().startsWith(root.resolve("src/main/java"))) {
            "$label instance profile requires exactly one complete, physical Java source file"
        }
        return files.single()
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
        require(bytes.size <= limit) { "$label source or manifest exceeds its bounded single-file scope" }
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun checkPins(paths: List<Path>) {
        val expected = listOf(oldPin, targetPin)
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
                    jar.getJarEntry(schema.owner.replace('.', '/') + ".class") != null) {
                    "Named $label SDK includes alternate class loading or does not contain the stock owner"
                }
            }
        }
    }

    companion object {
        private val sourceTopologyHolds=setOf(".kt",".kts",".groovy",".scala",".sbt",".gradle",".class",".jar",".clj")
        private const val oldPin = "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
        private const val targetPin = "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec"
    }
}

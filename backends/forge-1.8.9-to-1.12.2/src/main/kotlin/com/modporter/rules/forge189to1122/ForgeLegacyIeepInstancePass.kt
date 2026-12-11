package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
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
import java.util.HexFormat

/** Opt-in only, with one atomic Java file in the supported source cohort. */
internal class ForgeLegacyIeepInstancePass(private val inputs: Path) : ProjectScopedPass {
    override val name = "Forge closed legacy entity properties (opt-in)"
    override val order = Int.MIN_VALUE
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, commit: Boolean): PassResult = try {
        val manifest = inputs.toAbsolutePath().normalize()
        val manifestBefore = read(manifest, 16384)
        val rows = manifestBefore.removeSuffix("\n").split('\n')
        require(rows.size == 5 && rows[0] == profile) {
            "Expected selected IEEP profile followed by old SDK, early runtime, named compile-only overlay, and target SDK paths"
        }
        val pins = rows.drop(1).map(Path::of)
        checkPins(pins)
        val sourceRoot = projectDir.toAbsolutePath().normalize()
        val source = oneJava(sourceRoot)
        val before = read(source, 1048576)
        val plan = ForgeLegacyIeepInstancePlanner.plan(source, before, pins[0])
        require(plan.reason == null) { plan.reason ?: "No closed legacy API cohort" }
        val after = plan.materialize(before)
        require(after != before) { "Empty IEEP rewrite" }
        ForgeLegacyIeepInstancePlanner.verifyTarget(source, after, plan, listOf(pins[2], pins[1], pins[3]))

        fun revalidate() {
            checkPins(pins)
            require(read(manifest, 16384) == manifestBefore && oneJava(sourceRoot) == source &&
                read(source, 1048576) == before) { "IEEP input or exact Java preimage changed" }
        }
        revalidate()
        if (commit) {
            val tmp = Files.createTempFile(source.parent, ".forge-ieep-", ".tmp")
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
        PassResult(name, listOf(Change(source, 1, "Preserve closed legacy entity properties with the exact shared instance ABI",
            before, after, Confidence.HIGH, profile)), notes = listOf(
            ReportNote("IEEP runtime", "Install the pinned 0.1.0 early coremod directly and once in the Forge 2859 mods directory. It is not embedded or copied by ModPorter."),
            ReportNote("IEEP runtime", "Staged exact source passed target javac attribution. The locally derived pinned named overlay and runtime API are compile inputs only; do not publish or package the overlay."),
            ReportNote("IEEP runtime", "No DataWatcher/network migration, client acceptance, or generic run-time injection into other Forge versions is claimed.")
        ))
    } catch (failure: IllegalArgumentException) {
        PassResult(name, emptyList(), errors = listOf(failure.message ?: "Closed IEEP proof not established"))
    } catch (failure: IOException) {
        PassResult(name, emptyList(), errors = listOf("IEEP physical input or source replacement unavailable: " + failure.javaClass.simpleName))
    }

    private fun oneJava(root: Path): Path {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) {
            "IEEP profile requires a physical src/main/java root"
        }
        val files = mutableListOf<Path>()
        Files.walk(root).use { paths ->
            paths.forEach { path ->
                require(!Files.isSymbolicLink(path)) { "Symbolic link or external source root in IEEP cohort" }
                if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    val n = path.fileName.toString().lowercase(java.util.Locale.ROOT)
                    require(n != "pom.xml" && unsupportedSourceTopology.none(n::endsWith)) {
                        "IEEP profile supports one source-only Java root, not build scripts or additional JVM sources"
                    }
                    if (n.endsWith(".java")) files.add(path)
                }
            }
        }
        require(files.size == 1 && files.single().toRealPath() == files.single() &&
            files.single().startsWith(root.resolve("src/main/java"))) {
            "IEEP instance profile requires exactly one complete, physical Java source file"
        }
        return files.single()
    }

    private fun ensurePhysical(path: Path) {
        require(path.isAbsolute && path.normalize() == path &&
            Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
            "IEEP inputs must be canonical physical regular files"
        }
    }

    private fun read(path: Path, limit: Int): String {
        ensurePhysical(path)
        val bytes = Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "IEEP source or manifest exceeds its bounded single-file scope" }
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun checkPins(paths: List<Path>) {
        val expected = listOf(oldPin, runtimePin, overlayPin, targetPin)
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
                "IEEP " + listOf("old named SDK", "Forge early runtime", "named compile-only overlay", "target named SDK")[i] + " pin mismatch"
            }
        }
    }

    companion object {
        const val profile = "forge1122-ieep-closed-instance-v1"
        private const val targetPin = "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec"
        private val unsupportedSourceTopology = setOf(".kt",".kts",".groovy",".scala",".sbt",".gradle",".class",".jar",".clj")
        private const val oldPin = "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
        private const val runtimePin = "abb19856f6ad94fa7e10b6e776644f179b21b4aaf6d3669b180103e5a870d078"
        private const val overlayPin = "4069c540b77385457b07da91e20ccbfb032d25e5f866252c4f023d59a157a4a3"
    }
}


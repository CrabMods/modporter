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
internal class ForgeFreshIntBlockPosPass(private val inputs: Path, private val directional: Boolean = false, private val floating: Boolean = false, private val entitySnapshot: Boolean = false) : ProjectScopedPass {
    override val name = if (entitySnapshot) "Forge closed native Entity coordinate snapshot (opt-in)" else if (floating) "Forge closed fresh three-double BlockPos (opt-in)" else if (directional) "Forge closed directional integer BlockPos (opt-in)" else "Forge closed fresh three-int BlockPos (opt-in)"
    private val selected = if (entitySnapshot) entitySnapshotProfile else if (floating) floatingProfile else if (directional) directionalProfile else profile
    override val registeredRuleIds = if (directional || floating || entitySnapshot) setOf(selected) else emptySet()
    override val order = Int.MIN_VALUE
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, commit: Boolean): PassResult {
        return try {
            val manifest = inputs.toAbsolutePath().normalize()
            val manifestBefore = read(manifest, 16384)
            val rows = manifestBefore.removeSuffix("\n").split('\n')
            require(rows.size == 3 && rows[0] == selected) {
                "Expected selected BlockPos profile followed by old and target named SDK paths"
            }
            val pins = rows.drop(1).map(Path::of)
            checkPins(pins)
            val sourceRoot = projectDir.toAbsolutePath().normalize()
            val source = oneJava(sourceRoot) ?: return PassResult(name, emptyList())
            val before = read(source, 1048576)
            val after = ForgeFreshIntBlockPosPlanner.prepare(source, before, pins[0], pins[1], directional, floating, entitySnapshot)
            if (after == before) return PassResult(name, emptyList())

            fun revalidate() {
                checkPins(pins)
                require(read(manifest, 16384) == manifestBefore && oneJava(sourceRoot) == source &&
                    read(source, 1048576) == before) { "BlockPos input or exact Java preimage changed" }
            }
            revalidate()
            if (commit) {
                val tmp = Files.createTempFile(source.parent, ".forge-blocks-", ".tmp")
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
            val report = PassResult(name, listOf(Change(source, 1, if (entitySnapshot) "Relocate the native Entity allocation and closed primitive coordinate reads" else if (floating) "Relocate the native three-double allocation and closed primitive reads" else "Relocate the exact fresh immutable integer BlockPos allocation and its closed primitive reads",
                before, after, Confidence.HIGH, selected)), notes = listOf(
                ReportNote("BlockPos scope", if (entitySnapshot) "Exact native Entity snapshot constructor and primitive coordinate getters on both named SDKs; no World consumers or escaping position." else if (floating) "Both named SDKs proved the exact (DDD) constructor, argument kinds and same-fence native coordinate getters. No World calls or position escapes are accepted." else "Both attributed SDKs verified each declaration, exact (int,int,int) allocation, and closed native coordinate reads/offsets. Other constructors, mutability, fields, and escaped values are held.")
            ))
            if (directional || floating || entitySnapshot) {
                val decisions=RuleExecution()
                decisions.match(selected,source,1).accept()
                decisions.recordIn(report)
            } else report
        } catch (failure: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf(failure.message ?: "Closed BlockPos proof not established"))
        } catch (failure: IOException) {
            PassResult(name, emptyList(), errors = listOf("BlockPos physical input or source replacement unavailable: " + failure.javaClass.simpleName))
        }

    }

    private fun oneJava(root: Path): Path? {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) {
            "BlockPos profile requires a physical src/main/java root"
        }
        val files = mutableListOf<Path>()
        Files.walk(root).use { paths ->
            paths.forEach { path ->
                require(!Files.isSymbolicLink(path)) { "Symbolic link or external source root in BlockPos cohort" }
                if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    val n = path.fileName.toString().lowercase(java.util.Locale.ROOT)
                    require(n != "pom.xml" && sourceTopologyHolds.none(n::endsWith)) {
                        "BlockPos profile supports one source-only Java root, not build scripts or additional JVM sources"
                    }
                    if (n.endsWith(".java")) files.add(path)
                }
            }
        }
        if (files.isEmpty()) return null
        require(files.size == 1 && files.single().toRealPath() == files.single() &&
            files.single().startsWith(root.resolve("src/main/java"))) {
            "BlockPos instance profile requires exactly one complete, physical Java source file"
        }
        return files.single()
    }

    private fun ensurePhysical(path: Path) {
        require(path.isAbsolute && path.normalize() == path &&
            Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
            "BlockPos inputs must be canonical physical regular files"
        }
    }

    private fun read(path: Path, limit: Int): String {
        ensurePhysical(path)
        val bytes = Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "BlockPos source or manifest exceeds its bounded single-file scope" }
        return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun checkPins(paths: List<Path>) {
        val expected = listOf(oldPin, if (directional) targetDirectionalPin else targetPin)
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
                "BlockPos " + listOf("old named SDK", "target named SDK")[i] + " pin mismatch"
            }
            JarFile(path.toFile(), false).use { jar ->
                val attrs = jar.manifest?.mainAttributes
                require(attrs?.getValue("Class-Path") == null && attrs?.getValue("Multi-Release") == null &&
                    jar.stream().noneMatch { it.name.startsWith("META-INF/versions/", ignoreCase = true) } &&
                    jar.getJarEntry("META-INF/INDEX.LIST") == null &&
                    jar.getJarEntry(if (i == 0) "net/minecraft/util/BlockPos.class" else "net/minecraft/util/math/BlockPos.class") != null) {
                    "Named BlockPos SDK includes alternate class loading or does not contain the stock owner"
                }
            }
        }
    }

    companion object {
        const val profile = "forge1122-fresh-int-blockpos-v1"
        const val entitySnapshotProfile = "forge1122-fresh-entity-blockpos-v1"
        const val floatingProfile = "forge1122-fresh-double-blockpos-v1"
        const val directionalProfile = "forge1122-fresh-int-blockpos-direction-v1"
        private const val targetDirectionalPin = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val sourceTopologyHolds=setOf(".kt",".kts",".groovy",".scala",".sbt",".gradle",".class",".jar",".clj")
        private const val oldPin = "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
        private const val targetPin = "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec"
    }
}

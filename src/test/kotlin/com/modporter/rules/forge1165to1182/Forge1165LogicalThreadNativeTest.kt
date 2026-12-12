package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit

/** Independent old/new JDKs; the observer, never the product, adapts its native import directly. */
class Forge1165LogicalThreadNativeTest {
    @TempDir lateinit var temp: Path
    private val names = listOf("jobs/Enqueue.java", "guards/Access.java")
    private fun fixture(name: String) =
        requireNotNull(javaClass.getResourceAsStream("/fixtures/forge1165-fml-threads/$name")).use { it.readBytes() }
    private fun restore(at: Path) = names.map { name ->
        val p = at.resolve("src/main/java").resolve(name)
        Files.createDirectories(p.parent)
        Files.write(p, fixture("input/src/main/java/$name"))
    }

    private fun proof(project: Path, source: Path, target: Path): List<Path> {
        val paths = restore(project)
        val profile = Forge1165EffectiveSidePass.logicalThreadProfile
        val inputs = Files.writeString(temp.resolve(project.fileName.toString() + ".marker"), "$profile\n$source\n$target\n")
        val route = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val result = MigrationEngine.run(project, MigrationEngine.context(route, allowExperimental = true),
            PipelineOptions(offline = true, routeRuleInputs = inputs), dryRun = false)
        assertEquals(2, result.totalChanges)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(List(8) { profile }, result.passResults.flatMap { it.acceptedMatches })
        return paths
    }

    private fun native(label: String, jdk: Path, sdk: Path, files: List<Path>, old: Boolean): ByteArray {
        val dir = Files.createDirectory(temp.resolve(label))
        val out = Files.createDirectory(dir.resolve("classes"))
        val original = fixture("observer/ThreadMatrix.java").toString(Charsets.UTF_8)
        val observer = Files.writeString(dir.resolve("ThreadMatrix.java"), if (old) original else original.replace(
            "import net.minecraftforge.fml.common.thread.SidedThreadGroups;",
            "import net.minecraftforge.fml.util.thread.SidedThreadGroups;"))
        fun execute(tool: String, args: List<String>): Path {
            val output = dir.resolve("$tool.raw")
            val errors = dir.resolve("$tool.err")
            val exe = if (File.separatorChar == '\\') "$tool.exe" else tool
            val command = listOf(jdk.resolve("bin").resolve(exe).toString()) + args
            Files.write(dir.resolve("$tool.args"), command)
            val process = ProcessBuilder(command).directory(dir.toFile())
                .redirectError(errors.toFile()).redirectOutput(output.toFile()).start()
            if (!process.waitFor(90, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("$label/$tool timed out")
            }
            Files.writeString(dir.resolve("$tool.exit"), "${process.exitValue()}\n")
            assertEquals(0, process.exitValue()) { Files.readString(output) + Files.readString(errors) }
            return output
        }
        execute("javac", listOf("-encoding", "UTF-8", "-g:none", "-proc:none", "-Xlint:all", "-Werror",
            "-cp", sdk.toString(), "-d", out.toString()) + (files + listOf(observer)).map(Path::toString))
        val log = execute("java", listOf("-Xmx128m", "-cp", "$out${File.pathSeparator}$sdk",
            "fixture.ThreadMatrix", if (old) "1.8" else "17"))
        val rows = Files.readAllLines(log)
        assertEquals(96, rows.size)
        assertEquals(96, rows.toSet().size)
        assertTrue(rows.all { it.startsWith("THREAD|") })
        val bytes = Files.readAllBytes(log)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        println("$label: ${rows.size} rows, SHA-256 ${HexFormat.of().formatHex(digest)}")
        return bytes
    }

    @Test fun exactOwnerMovePreservesNestedLaunchAndSideAcrossBothForgeBuilds() {
        val inputs = listOf("old", "otherOld", "target", "jdk8Home").map { System.getProperty("modporter.effectiveSide.$it") }
        assumeTrue(inputs.all { it != null }, "Supply both distinct Forge universals, FMLCore and JDK 8")
        val (one, two, target, jdk8) = inputs.map { Path.of(it) }
        assertNotEquals(-1L, Files.mismatch(one, two))
        val left = proof(temp.resolve("port-one"), one, target)
        val right = proof(temp.resolve("port-two"), two, target)
        left.zip(right).forEach { (a, b) -> assertEquals(-1L, Files.mismatch(a, b)) }
        val source = restore(temp.resolve("source"))
        val control = native("first", jdk8, one, source, old = true)
        assertArrayEquals(control, native("second", jdk8, two, source, old = true))
        assertArrayEquals(control, native("target", Path.of(System.getProperty("java.home")), target, left, old = false))
    }
}

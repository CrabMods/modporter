package com.modporter.cli

import com.github.ajalt.clikt.core.UsageError
import com.modporter.AppInfo
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.*
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith

/**
 * Tests for CLI commands by invoking them programmatically.
 * We test the command logic without actually launching a process.
 */
class CliTest {

    @TempDir
    lateinit var tempDir: Path

    private fun setupMiniMod(): Path {
        val projectDir = tempDir.resolve("minimod")
        val srcDir = projectDir.resolve("src/main/java/com/example")
        srcDir.createDirectories()
        srcDir.resolve("Mini.java").writeText("""
            package com.example;
            import net.minecraftforge.common.MinecraftForge;
            public class Mini {
                void init() { MinecraftForge.EVENT_BUS.register(this); }
            }
        """.trimIndent())
        return projectDir
    }

    private fun setupMiniModWithMetadata(): Path {
        val projectDir = setupMiniMod()
        val metaInf = projectDir.resolve("src/main/resources/META-INF")
        metaInf.createDirectories()
        metaInf.resolve("mods.toml").writeText("""
            modLoader="javafml"
            loaderVersion="[47,)"
            license="MIT"
            [[mods]]
            modId="minimod"
            displayName="Mini Mod"
            authors="Original Author"
            description='''Example'''
            [[dependencies.minimod]]
            modId="forge"
            mandatory=true
            versionRange="[47,)"
        """.trimIndent())
        return projectDir
    }

    private fun setupBrokenForgeMod(): Path {
        val projectDir = tempDir.resolve("brokenmod")
        val srcDir = projectDir.resolve("src/main/java/com/example")
        srcDir.createDirectories()
        srcDir.resolve("Broken.java").writeText("""
            package com.example;
            import net.minecraftforge.common.MinecraftForge;
            public class Broken {
                void init( {
                    MinecraftForge.EVENT_BUS.register(this);
                }
            }
        """.trimIndent())
        return projectDir
    }

    @Test
    fun `application version metadata comes from Gradle project version`() {
        val buildVersion = Regex("""(?m)^version\s*=\s*"([^"]+)"""")
            .find(Paths.get("build.gradle.kts").readText())
            ?.groupValues
            ?.get(1)
            ?: error("build.gradle.kts project version not found")

        assertEquals(buildVersion, AppInfo.version)
        assertEquals("modporter/$buildVersion", AppInfo.userAgent)
    }

    @Test
    fun `production code does not hardcode rendered tool version surfaces`() {
        val hardcodedVersionSurface = Regex("""(?:ModPorter v|modporter/)\d+\.\d+\.\d+""")
        val offenders = Files.walk(Paths.get("src/main"))
            .filter { Files.isRegularFile(it) }
            .filter { it.toString().endsWith(".kt") || it.toString().endsWith(".java") }
            .filter { hardcodedVersionSurface.containsMatchIn(it.readText()) }
            .toList()

        assertTrue(offenders.isEmpty(), "Tool version surfaces must read AppInfo instead of hardcoding: $offenders")
    }

    @Test
    fun `analyze command runs without error`() {
        val projectDir = setupMiniMod()
        val reportPath = tempDir.resolve("analyze-report.md")

        val cmd = AnalyzeCommand()
        cmd.parse(listOf("--src", projectDir.toString(), "--report", reportPath.toString()))

        assertTrue(reportPath.exists(), "Analyze should produce a report")
        val content = reportPath.readText()
        assertTrue(content.contains("Migration Report"))

        // Source file should NOT be modified (analyze = dry run)
        val srcContent = projectDir.resolve("src/main/java/com/example/Mini.java").readText()
        assertTrue(srcContent.contains("net.minecraftforge"), "Analyze should not modify files")
    }

    @Test
    fun `analyze command rejects skipped source shapes after writing report`() {
        val projectDir = setupBrokenForgeMod()
        val reportPath = tempDir.resolve("broken-analyze-report.md")

        val error = assertFailsWith<UsageError> {
            AnalyzeCommand().parse(listOf("--src", projectDir.toString(), "--report", reportPath.toString()))
        }

        assertTrue(error.message?.contains("skipped source shapes") == true)
        assertTrue(reportPath.exists(), "Analyze should still write the blocking report")
        val content = reportPath.readText()
        assertTrue(content.contains("**Total skipped**:"), content)
        assertTrue(content.contains("## Skipped Source Shapes"), content)
    }

    @Test
    fun `validate command detects Forge references`() {
        val projectDir = setupMiniMod()

        val error = assertFailsWith<UsageError> {
            ValidateCommand().parse(listOf("--src", projectDir.toString()))
        }

        assertTrue(error.message?.contains("Validation failed") == true)
    }

    @Test
    fun `validate command on clean NeoForge project`() {
        val projectDir = tempDir.resolve("cleanmod")
        val srcDir = projectDir.resolve("src/main/java/com/example")
        srcDir.createDirectories()
        srcDir.resolve("Clean.java").writeText("""
            package com.example;
            import net.neoforged.neoforge.common.NeoForge;
            public class Clean {
                void init() { NeoForge.EVENT_BUS.register(this); }
            }
        """.trimIndent())

        val cmd = ValidateCommand()
        cmd.parse(listOf("--src", projectDir.toString(), "--pipeline", "forge2neo"))
        // Should complete without error — no Forge references found
    }

    @Test
    fun `auto pipeline rejects projects without detection evidence`() {
        val projectDir = tempDir.resolve("plainmod")
        val srcDir = projectDir.resolve("src/main/java/com/example")
        srcDir.createDirectories()
        srcDir.resolve("Plain.java").writeText("""
            package com.example;
            public class Plain {
                void init() {}
            }
        """.trimIndent())

        val error = assertFailsWith<UsageError> {
            AnalyzeCommand().parse(listOf("--src", projectDir.toString()))
        }

        assertTrue(error.message?.contains("No pipeline detected") == true)
    }

    @Test
    fun `auto pipeline detection ignores comments and string literals`() {
        val projectDir = tempDir.resolve("commentonly")
        val srcDir = projectDir.resolve("src/main/java/com/example")
        srcDir.createDirectories()
        srcDir.resolve("CommentOnly.java").writeText("""
            package com.example;

            public class CommentOnly {
                // import net.minecraftforge.common.MinecraftForge;
                private static final String DOC = "MinecraftForge.EVENT_BUS";
                private static final String BLOCK = ""${'"'}
                    FMLJavaModLoadingContext.get().getModEventBus()
                    ForgeRegistries.ITEMS
                ""${'"'};
            }
        """.trimIndent())

        val error = assertFailsWith<UsageError> {
            AnalyzeCommand().parse(listOf("--src", projectDir.toString()))
        }

        assertTrue(error.message?.contains("No pipeline detected") == true)
    }

    @Test
    fun `auto pipeline detection scans beyond first twenty Java files`() {
        val projectDir = tempDir.resolve("largemod")
        val srcDir = projectDir.resolve("src/main/java/com/example")
        srcDir.createDirectories()
        repeat(24) { index ->
            srcDir.resolve("Plain${index.toString().padStart(2, '0')}.java").writeText("""
                package com.example;
                public class Plain${index.toString().padStart(2, '0')} {}
            """.trimIndent())
        }
        srcDir.resolve("ForgeEvidence.java").writeText("""
            package com.example;
            import net.minecraftforge.common.MinecraftForge;
            public class ForgeEvidence {
                void init() { MinecraftForge.EVENT_BUS.register(this); }
            }
        """.trimIndent())

        val reportPath = tempDir.resolve("large-analyze-report.md")
        AnalyzeCommand().parse(listOf("--src", projectDir.toString(), "--report", reportPath.toString()))

        assertTrue(reportPath.exists(), "Analyze should detect the pipeline from evidence after the first 20 files")
    }

    @Test
    fun `port command with dry-run does not modify source`() {
        val projectDir = setupMiniMod()
        val originalContent = projectDir.resolve("src/main/java/com/example/Mini.java").readText()

        val cmd = PortCommand()
        cmd.parse(listOf("--src", projectDir.toString(), "--dry-run"))

        val currentContent = projectDir.resolve("src/main/java/com/example/Mini.java").readText()
        assertTrue(originalContent == currentContent, "Dry-run port should not modify source")
    }

    private fun directoryLink(target: Path): Path = try {
        Files.createSymbolicLink(tempDir.resolve("alias"), target)
    } catch (unsupported: UnsupportedOperationException) {
        Assumptions.abort<Path>(unsupported.toString())
    } catch (unavailable: java.io.IOException) {
        if (target.fileSystem.separator != "\\") throw unavailable
        Assumptions.abort<Path>(unavailable.toString())
    }

    @Test
    fun `port rejects a linked output ancestor before creating the missing suffix`() {
        val source = setupMiniMod()
        val physical = tempDir.resolve("physical").createDirectory()
        val existing = physical.resolve("existing").createDirectory()
        val out = directoryLink(physical).resolve("existing/new/project")

        val error = assertFailsWith<UsageError> {
            PortCommand().parse(listOf("--src", source.toString(), "--out", out.toString()))
        }
        assertEquals("Indirect output root", error.message)
        assertTrue(Files.list(existing).use { it.findAny().isEmpty })
    }

    private fun assertCompositionRejected(source: Path, expected: String) {
        val output = tempDir.resolve("rejected")
        val common = listOf("--src", source.toString(), "--from", "forge@1.18.2", "--to", "forge@1.20.1",
            "--experimental")
        for (mode in listOf(
            listOf("--plan-json", "--plan-out", output.resolve("plan.json").toString()),
            listOf("--explain-plan", "--plan-out", output.resolve("explain.json").toString()),
            listOf("--intermediate-root", output.resolve("hops").toString(),
                "--out", output.resolve("final").toString(), "--receipt", output.resolve("receipt.json").toString())
        )) {
            val error = assertFailsWith<UsageError> { MultiHopCommand().parse(common + mode) }
            assertEquals(expected, error.message)
            assertTrue(Files.notExists(output, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        }
    }

    @Test
    fun `composition rejects source traversal before inspection or output`() {
        val source = setupMiniMod()
        assertCompositionRejected(source.resolve("src/.."), "Project root contains traversal")
    }

    @Test
    fun `composition rejects a linked source ancestor before inspection or output`() {
        val physical = tempDir.resolve("physical").createDirectory()
        Files.move(setupMiniMod(), physical.resolve("project"))
        assertCompositionRejected(directoryLink(physical).resolve("project"), "Indirect project root")
    }

    @Test
    fun `port command applies transformations`() {
        val projectDir = setupMiniMod()
        val outDir = tempDir.resolve("minimod-neoforge")
        val reportPath = tempDir.resolve("port-report.md")

        val cmd = PortCommand()
        cmd.parse(listOf(
            "--src", projectDir.toString(),
            "--out", outDir.toString(),
            "--report", reportPath.toString()
        ))

        assertTrue(outDir.exists(), "Output directory should be created")
        val content = outDir.resolve("src/main/java/com/example/Mini.java").readText()
        assertTrue(content.contains("NeoForge.EVENT_BUS"), "Should transform Forge references")
        assertFalse(content.contains("MinecraftForge"), "Old references should be gone")

        assertTrue(reportPath.exists(), "Report should be generated")
    }

    @Test
    fun `port command add tool credit appends metadata credits`() {
        val projectDir = setupMiniModWithMetadata()
        val outDir = tempDir.resolve("credited-neoforge")

        PortCommand().parse(listOf(
            "--src", projectDir.toString(),
            "--out", outDir.toString(),
            "--add-tool-credit"
        ))

        val metadata = outDir.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue(metadata.contains("credits=\"Ported with ModPorter: https://github.com/CrabMods/modporter\""), metadata)
        assertTrue(metadata.contains("authors=\"Original Author\""), metadata)
    }

    @Test
    fun `port command rejects skipped source shapes after writing report`() {
        val projectDir = setupBrokenForgeMod()
        val outDir = tempDir.resolve("brokenmod-neoforge")
        val reportPath = tempDir.resolve("broken-port-report.md")

        val error = assertFailsWith<UsageError> {
            PortCommand().parse(listOf(
                "--src", projectDir.toString(),
                "--out", outDir.toString(),
                "--report", reportPath.toString()
            ))
        }

        assertTrue(error.message?.contains("skipped source shapes") == true)
        assertTrue(reportPath.exists(), "Port should still write the blocking report")
        assertTrue(reportPath.readText().contains("## Skipped Source Shapes"))
    }

    @Test
    fun `port command with confidence filter`() {
        val projectDir = setupMiniMod()

        val cmd = PortCommand()
        cmd.parse(listOf(
            "--src", projectDir.toString(),
            "--dry-run",
            "--min-confidence", "high"
        ))
        // Should complete without error
    }

    @Test
    fun `port command rejects confidence filter in apply mode`() {
        val projectDir = setupMiniMod()
        val outDir = tempDir.resolve("filtered-out")

        val error = assertFailsWith<UsageError> {
            PortCommand().parse(listOf(
                "--src", projectDir.toString(),
                "--out", outDir.toString(),
                "--min-confidence", "high"
            ))
        }

        assertTrue(error.message?.contains("--dry-run") == true)
        assertFalse(outDir.exists(), "Apply mode should fail before creating output")

        val source = projectDir.resolve("src/main/java/com/example/Mini.java").readText()
        assertTrue(source.contains("net.minecraftforge"), "Rejected apply should not modify source")
    }

    @Test
    fun `port command rejects unknown confidence level`() {
        val projectDir = setupMiniMod()

        val error = assertFailsWith<UsageError> {
            PortCommand().parse(listOf(
                "--src", projectDir.toString(),
                "--dry-run",
                "--min-confidence", "certain"
            ))
        }

        assertTrue(error.message?.contains("expected high, medium, or low") == true)
    }

    @Test
    fun `Forge2Neo parent command exists`() {
        val cmd = Forge2Neo()
        cmd.parse(emptyList())
        // Parent command should just be a container
    }

    @Test
    fun `routes command and generated migrations registry expose auto-SDK notes without mandatory sdk-lock prompts`() {
        val sdkRoutes = MigrationRoutes.all.filter { route ->
            route.rulePacks.any { RulePacks.descriptor(it).requiresSdkPair }
        }
        assertTrue(sdkRoutes.any { it.id == "fabric-1.19.2-to-fabric-1.20.1" }, "Missing Fabric 1.19.2 SDK route")
        for (route in sdkRoutes) {
            assertTrue(route.note.contains("--experimental"), "Route ${route.id} must retain --experimental: ${route.note}")
            assertFalse(
                route.note.contains("Use --experimental and --sdk-lock", ignoreCase = true),
                "Route ${route.id} must not require manual --sdk-lock: ${route.note}"
            )
            assertTrue(
                route.note.contains("optional", ignoreCase = true),
                "Route ${route.id} should note optional custom --sdk-lock: ${route.note}"
            )
        }

        val captured = ByteArrayOutputStream()
        val previousOut = System.out
        try {
            System.setOut(PrintStream(captured, true, Charsets.UTF_8))
            RoutesCommand().parse(emptyList())
        } finally {
            System.setOut(previousOut)
        }
        val rendered = captured.toString(Charsets.UTF_8)
        assertFalse(rendered.contains("Use --experimental and --sdk-lock", ignoreCase = true), rendered)
        for (route in sdkRoutes) {
            assertTrue(rendered.contains("ID: ${route.id};"), "Missing route ${route.id} in CLI output")
            assertTrue(rendered.contains("  ${route.note}"), "Missing updated note for ${route.id} in CLI output")
        }
    }

    @Test
    fun `optional custom sdk-lock flag still parses and reaches route SDK validation unchanged`() {
        val sdkDir = tempDir.resolve("custom-sdk").createDirectories()
        fun writeJar(name: String, entry: String): Pair<String, String> {
            val jar = sdkDir.resolve(name)
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(JarEntry(entry))
                out.write(name.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
            val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)))
            return name to sha
        }
        val (srcName, srcSha) = writeJar("source-1165.jar", "marker/source.txt")
        val (dstName, dstSha) = writeJar("target-1182.jar", "marker/target.txt")

        fun writeLock(fileName: String, routeId: String): Path {
            val lock = sdkDir.resolve(fileName)
            lock.writeText(
                """{
                  "schema": "modporter.sdk-pair.v1",
                  "route": "$routeId",
                  "source": {"path": "$srcName", "sha256": "$srcSha"},
                  "target": {"path": "$dstName", "sha256": "$dstSha"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }""".trimIndent()
            )
            return lock
        }

        val validLock = writeLock("valid-lock.json", "forge-1.16.5-to-forge-1.18.2")
        val wrongRouteLock = writeLock("wrong-route.json", "forge-1.18.2-to-forge-1.19.2")

        // 1. Optional --sdk-lock still parses on CLI and resolves through SdkPair on an SDK-backed route.
        val mod1165 = tempDir.resolve("mod1165").createDirectories()
        mod1165.resolve("build.gradle").writeText(
            "plugins { id 'net.minecraftforge.gradle' version '5.1.+' }\n" +
                "dependencies { minecraft 'net.minecraftforge:forge:1.16.5-36.2.34' }\n"
        )
        val req = resolveMigrationRequest(mod1165, "forge@1.16.5", "forge@1.18.2", null, allowExperimental = true)
        val resolved = SdkPair.resolve(validLock, req.context)
        assertEquals(sdkDir.resolve(srcName).toRealPath(), resolved?.source)
        assertEquals(sdkDir.resolve(dstName).toRealPath(), resolved?.target)

        // 2. CLI AnalyzeCommand and PortCommand parse --sdk-lock and enforce exact SDK lock validation.
        val mismatch = assertFailsWith<UsageError> {
            AnalyzeCommand().parse(listOf(
                "--src", mod1165.toString(),
                "--from", "forge@1.16.5",
                "--to", "forge@1.18.2",
                "--experimental",
                "--sdk-lock", wrongRouteLock.toString()
            ))
        }
        assertTrue(mismatch.message?.contains("SDK lock schema or route mismatch") == true, mismatch.message)

        val portMismatch = assertFailsWith<UsageError> {
            PortCommand().parse(listOf(
                "--src", mod1165.toString(),
                "--from", "forge@1.16.5",
                "--to", "forge@1.18.2",
                "--experimental",
                "--dry-run",
                "--sdk-lock", wrongRouteLock.toString()
            ))
        }
        assertTrue(portMismatch.message?.contains("SDK lock schema or route mismatch") == true, portMismatch.message)

        // 3. Passing --sdk-lock to a non-SDK route still produces the exact existing refusal.
        val miniMod = setupMiniMod()
        val unusedLockErr = assertFailsWith<UsageError> {
            AnalyzeCommand().parse(listOf(
                "--src", miniMod.toString(),
                "--from", "forge@1.20.1",
                "--to", "neoforge@1.21.1",
                "--sdk-lock", validLock.toString()
            ))
        }
        assertTrue(unusedLockErr.message?.contains("does not consume --sdk-lock") == true, unusedLockErr.message)
    }
}

package com.modporter.core.transforms.build

import com.modporter.core.pipeline.PassSkipReason
import com.modporter.core.pipeline.Pipeline
import com.modporter.mapping.MappingDatabase
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.legacy.Forge1201ToNeo1211RulePackProvider
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*

class DataRunInputsTest {
    @TempDir lateinit var root: Path

    private fun script(args: String, extra: String = "", insideMinecraftAfterRuns: String = "") = """
        plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
        minecraft {
            runs {
                client { args '--existing-mod', 'client_only' }
                /* data { args '--existing', file('fake') } */
                data {
                    // args '--existing-mod', 'ignored'
                    $args
                }
                server { args '--existing', file('server_only') }
            }
            $insideMinecraftAfterRuns
        }
        dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        $extra
    """.trimIndent()

    private fun snapshotProject(dir: Path): Map<String, String> {
        val result = sortedMapOf<String, String>()
        Files.walk(dir).use { stream ->
            stream.filter { it != dir }.forEach { entry ->
                val rel = dir.relativize(entry).toString().replace('\\', '/')
                when {
                    Files.isSymbolicLink(entry) -> result[rel] = "SYMLINK:${Files.readSymbolicLink(entry)}"
                    Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) -> result["$rel/"] = "DIR"
                    Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS) -> {
                        val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(entry))
                            .joinToString("") { "%02x".format(it) }
                        result[rel] = "FILE:$digest"
                    }
                }
            }
        }
        return result
    }

    private fun runFullForgePipeline(projectDir: Path, dryRun: Boolean) = run {
        val route = requireNotNull(MigrationRoutes.get("forge2neo"))
        val context = MigrationContext(
            route,
            PlatformProfiles.get(route.source),
            PlatformProfiles.get(route.target)
        )
        val passes = Forge1201ToNeo1211RulePackProvider().create(
            context,
            PipelineOptions(offline = true, resolveDeps = false),
            MappingDatabase.load("/mappings/forge2neo")
        )
        Pipeline(passes, dryRun = dryRun, migrationContext = context).run(projectDir)
    }

    private fun createMultiFileProject(buildGradle: String, includeSettings: Boolean = true): Path {
        val proj = root.resolve("proj_${System.nanoTime()}").createDirectories()
        proj.resolve("build.gradle").writeText(buildGradle)
        if (includeSettings) {
            proj.resolve("settings.gradle").writeText("""
                pluginManagement {
                    repositories {
                        gradlePluginPortal()
                        maven { url = 'https://maven.minecraftforge.net/' }
                    }
                }
            """.trimIndent())
        }
        proj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\nforge_version=47.2.0\n")
        proj.resolve("gradle/wrapper").createDirectories()
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.1.1-bin.zip\n"
        )
        proj.resolve("src/main/resources/META-INF").createDirectories()
        proj.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\n[[mods]]\nmodId=\"sample\"\n")
        proj.resolve("src/main/java/com/example/sample").createDirectories()
        proj.resolve("src/main/java/com/example/sample/SampleMod.java").writeText("""
            package com.example.sample;
            import net.minecraftforge.fml.common.Mod;
            @Mod("sample")
            public class SampleMod {}
        """.trimIndent())
        return proj
    }

    private fun assertValidGroovyAst(scriptText: String, label: String = "build.gradle") {
        val gradleHome = Path.of(
            System.getenv("GRADLE_USER_HOME")?.takeIf { it.isNotBlank() }
                ?: "${System.getProperty("user.home")}/.gradle"
        )
        val distsRoot = gradleHome.resolve("wrapper/dists")
        assertTrue(distsRoot.exists(), "Gradle wrapper dists required for Groovy AST parser check at $distsRoot")
        val groovyCore = Files.walk(distsRoot).use { stream ->
            stream.filter { it.fileName.toString().matches(Regex("""groovy-\d+\.\d+\.\d+\.jar""")) }
                .findFirst().orElse(null)
        }
        assertNotNull(groovyCore, "Gradle bundled groovy-*.jar not found under $distsRoot")
        val libDir = groovyCore.parent
        val libUrls = libDir.toFile().listFiles { f -> f.name.endsWith(".jar") }!!.map { it.toURI().toURL() }.toTypedArray()
        java.net.URLClassLoader(libUrls, ClassLoader.getPlatformClassLoader()).use { cl ->
            val shellCls = cl.loadClass("groovy.lang.GroovyShell")
            val shell = shellCls.getDeclaredConstructor().newInstance()
            val parseMethod = shellCls.getMethod("parse", String::class.java, String::class.java)
            try {
                val parsed = parseMethod.invoke(shell, scriptText, "$label.groovy")
                assertNotNull(parsed, "$label: GroovyShell.parse returned null")
            } catch (ite: java.lang.reflect.InvocationTargetException) {
                fail("$label: Groovy parser rejected generated build.gradle:\n${ite.targetException}\n--- SCRIPT ---\n$scriptText")
            }
        }
    }

    // ─── Positive Matrix ──────────────────────────────────────────────

    @Test fun defaultScenarioWithoutDataArgsUsesStandardDefaults() {
        val proj = root.resolve("default_no_args").createDirectories()
        proj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        proj.resolve("build.gradle").writeText("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft {
                runs {
                    client { workingDirectory project.file('run') }
                }
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        """.trimIndent())

        val result = BuildSystemPass().apply(proj)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = proj.resolve("build.gradle").readText()
        assertContains(
            output,
            "programArguments.addAll '--mod', project.mod_id, '--all', '--output', " +
                "file('src/generated/resources/').getAbsolutePath(), '--existing', file('src/main/resources/').getAbsolutePath()"
        )
        assertContains(output, "sourceSets.main.resources {\n    srcDir 'src/generated/resources'\n}")
    }

    @Test fun ordinaryProjectsWithoutCustomDataArgsDoNotWidenRefusalScope() {
        val ordinaryCases = listOf(
            "static srcDirs += resources" to """
                plugins { id 'net.minecraftforge.gradle' version '6.+' }
                minecraft { mappings channel: 'official', version: '1.20.1' }
                sourceSets.main.resources.srcDirs += 'resources'
                sourceSets.main.resources.srcDirs += ['extra_res', file('pack_res')]
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
            "dynamic srcDirs += without custom data args" to """
                plugins { id 'net.minecraftforge.gradle' version '6.+' }
                minecraft { mappings channel: 'official', version: '1.20.1' }
                sourceSets.main.resources.srcDirs += dynamicResDir
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
            "replacement srcDirs = without custom data args" to """
                plugins { id 'net.minecraftforge.gradle' version '6.+' }
                minecraft { mappings channel: 'official', version: '1.20.1' }
                sourceSets.main.resources.srcDirs = ['resources']
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
            "sourceSets.named('main') without custom data args" to """
                plugins { id 'net.minecraftforge.gradle' version '6.+' }
                minecraft { mappings channel: 'official', version: '1.20.1' }
                sourceSets.named('main') { resources { srcDir 'resources' } }
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
            "runs.named('client') without custom data args" to """
                plugins { id 'net.minecraftforge.gradle' version '6.+' }
                minecraft { mappings channel: 'official', version: '1.20.1' }
                minecraft.runs.named('client') { workingDirectory project.file('run') }
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
        )
        for ((label, buildGradle) in ordinaryCases) {
            val proj = root.resolve("ordinary_${System.nanoTime()}").createDirectories()
            proj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
            proj.resolve("build.gradle").writeText(buildGradle)
            val res = BuildSystemPass().apply(proj)
            assertTrue(res.errors.isEmpty(), "$label must NOT be refused without custom data args: ${res.errors}")
            val out = proj.resolve("build.gradle").readText()
            assertContains(out, "neoForge {", message = "$label missing neoForge block")
            assertValidGroovyAst(out, label)
        }
    }

    @Test fun preservesAuditReproServerValidateCustomOutputAndResourceRoot() {
        val proj = root.resolve("audit_repro").createDirectories()
        proj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        proj.resolve("build.gradle").writeText(
            script("args '--mod', mod_id, '--server', '--validate', '--output', file('src/datagen/generated'), '--existing', file('src/pack'), '--existing-mod', 'addon'")
        )

        val result = BuildSystemPass().apply(proj)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = proj.resolve("build.gradle").readText()
        assertContains(
            output,
            "programArguments.addAll '--mod', project.mod_id, '--server', '--validate', '--output', " +
                "file('src/datagen/generated').getAbsolutePath(), '--existing', file('src/pack').getAbsolutePath(), '--existing-mod', 'addon'"
        )
        assertFalse("'--all'" in output, "Must NOT widen --server to --all:\n$output")
        assertContains(output, "sourceSets.main.resources {\n    srcDir 'src/datagen/generated'\n}")
        assertFalse("src/generated/resources" in output, "Must NOT emit hardcoded src/generated/resources:\n$output")
        for (ignored in listOf("fake", "client_only", "ignored", "server_only")) assertFalse(ignored in output, output)
    }

    @Test fun preservesClientReportsDevModesAndRepeatedExistingInExactOrder() {
        for ((modeArgs, expectedArgs) in listOf(
            "args '--client', '--mod', 'custom_mod', '--output', file('src/clientgen/res')" to
                "'--client', '--mod', 'custom_mod', '--output', file('src/clientgen/res').getAbsolutePath()",
            "args '--mod', 'report_mod', '--reports', '--output', file('src/reports/out')" to
                "'--mod', 'report_mod', '--reports', '--output', file('src/reports/out').getAbsolutePath()",
            "args '--dev', '--validate', '--mod', mod_id, '--output', file('src/dev/out')" to
                "'--dev', '--validate', '--mod', project.mod_id, '--output', file('src/dev/out').getAbsolutePath()",
        )) {
            val proj = root.resolve("mode_${System.nanoTime()}").createDirectories()
            proj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
            proj.resolve("build.gradle").writeText(script(modeArgs))
            val result = BuildSystemPass().apply(proj)
            assertTrue(result.errors.isEmpty(), "$modeArgs -> ${result.errors}")
            val output = proj.resolve("build.gradle").readText()
            assertContains(output, "programArguments.addAll $expectedArgs")
            assertFalse("'--all'" in output, output)
            assertFalse("src/generated/resources" in output, output)
        }

        val repeatedProj = root.resolve("repeated_order").createDirectories()
        repeatedProj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        repeatedProj.resolve("build.gradle").writeText(
            script(
                """
                args '--mod', project.mod_id, '--all', '--output', file('src/generated/resources/'),
                    '--existing', file('src/main/resources/'), '--existing', file('src/pack_b/'),
                    '--existing-mod', 'first_mod', '--existing-mod', 'second_mod'
                args("--existing", project.file("src/pack_c/").absolutePath, "--existing-mod", "third_mod")
                mods { sample { source sourceSets.main } }
                """.trimIndent(),
                extra = "sourceSets.main.resources { srcDir 'src/generated/resources' }"
            )
        )
        val repRes = BuildSystemPass().apply(repeatedProj)
        assertTrue(repRes.errors.isEmpty(), repRes.errors.joinToString())
        val repOut = repeatedProj.resolve("build.gradle").readText()
        assertContains(
            repOut,
            "programArguments.addAll '--mod', project.mod_id, '--all', '--output', file('src/generated/resources/').getAbsolutePath(), " +
                "'--existing', file('src/main/resources/').getAbsolutePath(), '--existing', file('src/pack_b/').getAbsolutePath(), " +
                "'--existing-mod', 'first_mod', '--existing-mod', 'second_mod', " +
                "'--existing', file('src/pack_c/').getAbsolutePath(), '--existing-mod', 'third_mod'"
        )
        assertEquals(1, Regex("""srcDir\s*['"]src/generated/resources['"]""").findAll(repOut).count(), repOut)
    }

    @Test fun customResourceRootGameTestsAndRepeatedRunIdempotence() {
        val proj = root.resolve("custom_root_idempotent").createDirectories()
        proj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        proj.resolve("build.gradle").writeText(
            script(
                "args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')",
                extra = "sourceSets.main.resources { srcDir 'src/datagen/generated' }"
            )
        )
        proj.resolve("src/main/java/com/example/sample").createDirectories()
        proj.resolve("src/main/java/com/example/sample/SampleGameTests.java").writeText("""
            package com.example.sample;
            import net.minecraft.gametest.framework.GameTest;
            import net.minecraft.gametest.framework.GameTestHelper;
            public class SampleGameTests {
                @GameTest(template = "empty_room")
                public static void checkRoom(GameTestHelper helper) {}
            }
        """.trimIndent())
        val authorSnbt = proj.resolve("src/datagen/generated/gameteststructures/empty_room.snbt")
        authorSnbt.parent.createDirectories()
        authorSnbt.writeText("{size:[3,3,3],author:\"keep\"}\n")
        val dimJson = proj.resolve("src/datagen/generated/data/sample/dimension/sky.json")
        dimJson.parent.createDirectories()
        dimJson.writeText("""{"type":"sample:sky"}""")

        // Run 1
        val run1 = BuildSystemPass().apply(proj)
        assertTrue(run1.errors.isEmpty(), run1.errors.joinToString())
        val build1 = proj.resolve("build.gradle").readText()
        assertContains(build1, "file('src/datagen/generated/gameteststructures')")
        assertContains(build1, "file('src/datagen/generated/data')")
        assertFalse(proj.resolve("src/main/resources/gameteststructures/empty_room.snbt").exists())
        assertValidGroovyAst(build1, "custom_root_run1")
        val snapAfterRun1 = snapshotProject(proj)

        // Run 2 (repeated run stability / idempotence)
        val run2 = BuildSystemPass().apply(proj)
        assertTrue(run2.errors.isEmpty(), run2.errors.joinToString())
        val snapAfterRun2 = snapshotProject(proj)
        assertEquals(snapAfterRun1, snapAfterRun2, "Repeated BuildSystemPass apply must be 100% idempotent!")
        assertFalse(proj.resolve("src/main/resources/gameteststructures/empty_room.snbt").exists())
    }

    // ─── L03-02: Quoted String Examples In Gradle Must Never Be Rewritten ─

    @Test fun quotedStringExamplesInGradleAreNotRewritten_L03_02() {
        val proj = root.resolve("l03_02_quoted_examples").createDirectories()
        proj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\nforge_version=47.2.0\n")
        proj.resolve("build.gradle").writeText("""
            plugins { id 'net.minecraftforge.gradle' version '6.+' }
            def example = "minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'"
            def example2 = 'minecraft "net.minecraftforge:forge:1.20.1-47.2.0"'
            def exampleMap = "minecraft([ group: 'net.minecraftforge', name: 'forge', version: '1.20.1-47.2.0' ])"
            def exampleMappings = "mappings channel: 'official', version: '1.20.1'"
            def exampleLegacy = "legacyForge.runs.client"
            def exampleRun = "minecraft.runs['da' + 'ta'].args '--existing-mod', 'ignored'"
            minecraft {
                mappings channel: 'official', version: '1.20.1'
                runs {
                    data {
                        args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')
                    }
                }
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'; implementation 'com.example:keepme:1.0' }
        """.trimIndent())

        val res = BuildSystemPass().apply(proj)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val out = proj.resolve("build.gradle").readText()
        assertContains(out, """def example = "minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'"""")
        assertContains(out, """def example2 = 'minecraft "net.minecraftforge:forge:1.20.1-47.2.0"'""")
        assertContains(out, """def exampleMap = "minecraft([ group: 'net.minecraftforge', name: 'forge', version: '1.20.1-47.2.0' ])"""")
        assertContains(out, """def exampleMappings = "mappings channel: 'official', version: '1.20.1'"""")
        assertContains(out, """def exampleLegacy = "legacyForge.runs.client"""")
        assertContains(out, """def exampleRun = "minecraft.runs['da' + 'ta'].args '--existing-mod', 'ignored'"""")
        assertContains(out, "implementation 'com.example:keepme:1.0'")
        assertContains(out, "neoForge {")
        assertValidGroovyAst(out, "l03_02_quoted_examples")
    }

    // ─── L03-01: Dynamic Concatenated Key Must Refuse Pre-Write ────────

    @Test fun dynamicConcatenatedRunKeysRefusePreWriteWithZeroWrites_L03_01() {
        val validPrefix = "args '--mod', mod_id, '--server', '--output', file('src/generated/resources/')"
        val l0301Cases = listOf(
            "subscript concat minecraft.runs['da' + 'ta'].args" to script(
                validPrefix,
                extra = "minecraft.runs['da' + 'ta'].args '--existing-mod', 'addon'"
            ),
            "subscript concat minecraft.runs['da' + 'ta'] block" to script(
                validPrefix,
                extra = "minecraft.runs['da' + 'ta'] { args '--existing-mod', 'addon' }"
            ),
            "named concat minecraft.runs.named('da' + 'ta')" to script(
                validPrefix,
                extra = "minecraft.runs.named('da' + 'ta') { args '--existing-mod', 'addon' }"
            ),
            "getByName concat minecraft.runs.getByName('da' + 'ta')" to script(
                validPrefix,
                extra = "minecraft.runs.getByName('da' + 'ta') { args '--existing-mod', 'addon' }"
            ),
            "interpolated GString key minecraft.runs[\"da\${suffix}\"]" to script(
                validPrefix,
                extra = "minecraft.runs[\"da\${suffix}\"] { args '--existing-mod', 'addon' }"
            ),
            "inside runs named('da' + 'ta')" to """
                plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                minecraft {
                    runs {
                        named('da' + 'ta') { args '--existing-mod', 'addon' }
                        data { $validPrefix }
                    }
                }
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
            "without custom data args: external minecraft.runs['da' + 'ta']" to """
                plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                minecraft { mappings channel: 'official', version: '1.20.1' }
                minecraft.runs['da' + 'ta'] { args '--existing-mod', 'addon' }
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
        )

        for ((label, buildGradle) in l0301Cases) {
            val proj = createMultiFileProject(buildGradle, includeSettings = true)
            val before = snapshotProject(proj)
            val dry = BuildSystemPass().analyze(proj)
            assertTrue(dry.errors.any { "Cannot prove data run inputs" in it }, "$label (dry-run): ${dry.errors}")
            assertEquals(before, snapshotProject(proj), "$label (dry-run): mutated project!")

            val res = BuildSystemPass().apply(proj)
            assertTrue(res.errors.any { "Cannot prove data run inputs" in it }, "$label (apply): ${res.errors}")
            assertTrue(res.changes.isEmpty(), "$label: expected 0 changes on pre-write refusal")
            assertEquals(before, snapshotProject(proj), "$label: residual mutation detected!")
        }
    }

    // ─── Rule 4 & Rule 5: Separated Legacy No-Output Refusal + Preserved Old Negative Reasons ─

    @Test fun separatedLegacyNoOutputCaseRefusesExplicitlyWithZeroWrites() {
        val proj = createMultiFileProject(script("args '--mod', 'testmod', '--all'"), includeSettings = true)
        val before = snapshotProject(proj)
        val dry = BuildSystemPass().analyze(proj)
        val res = BuildSystemPass().apply(proj)
        assertTrue(dry.errors.any { "Cannot prove data run inputs: missing --output option" in it }, dry.errors.joinToString())
        assertEquals(dry.errors, res.errors, "dry-run and apply must match on missing --output refusal")
        assertTrue(res.changes.isEmpty(), "expected 0 changes on missing --output refusal")
        assertEquals(before, snapshotProject(proj), "missing --output refusal must assert 0 writes!")
    }

    @Test fun oldNegativeCasesWithLegalOutputPrefixPreserveOriginalRefusalReasons() {
        val validPrefix = "args '--mod', mod_id, '--server', '--output', file('src/generated/resources/')"
        val exactReasonCases: List<Triple<String, String, String>> = listOf(
            Triple(
                "dynamic --existing file(dynamicPath)",
                script("$validPrefix, '--existing', file(dynamicPath)"),
                "Cannot prove data run inputs: dynamic resource root"
            ),
            Triple(
                "parent traversal --existing file('../secret')",
                script("$validPrefix, '--existing', file('../secret')"),
                "Cannot prove data run inputs: non-project resource root '../secret'"
            ),
            Triple(
                "parent traversal --output file('../secret')",
                script("args '--mod', mod_id, '--all', '--output', file('../secret')"),
                "Cannot prove data run inputs: non-project resource root '../secret'"
            ),
            Triple(
                "duplicate --output",
                script("$validPrefix, '--output', file('src/other')"),
                "Cannot prove data run inputs: duplicate --output option"
            ),
            Triple(
                "multiple --mod",
                script("$validPrefix, '--mod', 'other'"),
                "Cannot prove data run inputs: multiple --mod options"
            ),
            Triple(
                "conflicting --all + --server",
                script("$validPrefix, '--all'"),
                "Cannot prove data run inputs: conflicting options: --all cannot be combined with --server"
            ),
            Triple(
                "concatenated --existing-mod 'a' + suffix",
                script("$validPrefix, '--existing-mod', 'a' + suffix"),
                "Cannot prove data run inputs: dynamic existing mod ID"
            ),
            Triple(
                "missing value after trailing --existing-mod",
                script("$validPrefix, '--existing-mod'"),
                "Cannot prove data run inputs: missing argument"
            ),
            Triple(
                "duplicate data block inside runs",
                """
                    plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                    minecraft {
                        runs {
                            data { $validPrefix }
                            data { $validPrefix, '--existing-mod', 'other' }
                        }
                    }
                    dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
                """.trimIndent(),
                "Cannot prove data run inputs: multiple data blocks"
            ),
            Triple(
                "runs inner configureEach appending args",
                """
                    plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                    minecraft {
                        runs {
                            configureEach { args '--existing-mod', 'maybe' }
                            data { $validPrefix }
                        }
                    }
                    dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
                """.trimIndent(),
                "Cannot prove data run inputs: shared run arguments"
            ),
            Triple(
                "mismatched custom resource root vs explicit --output",
                script(
                    "args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')",
                    extra = "sourceSets.main.resources { srcDir 'src/wrong/resources' }"
                ),
                "Cannot prove data run inputs: mismatched sourceSets.main.resources directory"
            ),
            Triple(
                "unprovable dynamic srcDir with explicit --output",
                script(
                    "args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')",
                    extra = "sourceSets.main.resources { srcDir dynamicDir }"
                ),
                "Cannot prove data run inputs: unprovable custom main.resources source directory configuration"
            ),
            Triple(
                "unknown option with explicit --output",
                script("$validPrefix, '--unknown-flag'"),
                "Cannot prove data run inputs: unknown option '--unknown-flag'"
            ),
            // P2-01: Restored legacy negative cases from parent DataRunInputsTest.kt:55,61-62,74
            // with a legal --output prefix so their original refusal reasons are preserved unmasked.
            Triple(
                "P2-01 legacy provider someProvider.get()",
                script("$validPrefix, '--existing-mod', someProvider.get()"),
                "Cannot prove data run inputs: dynamic existing mod ID"
            ),
            Triple(
                "P2-01 legacy provider modProvider.get()",
                script("$validPrefix, '--existing-mod', modProvider.get()"),
                "Cannot prove data run inputs: dynamic existing mod ID"
            ),
            Triple(
                "P2-01 legacy conditional branch inside data block",
                script("$validPrefix\nif (dev) { args '--existing-mod', 'maybe' }"),
                "Cannot prove data run inputs: conditional or indirect arguments"
            ),
            Triple(
                "P2-01 legacy variable args values",
                script("$validPrefix\nargs values"),
                "Cannot prove data run inputs: dynamic option"
            ),
        )

        for ((label, buildGradle, expectedReason) in exactReasonCases) {
            val proj = createMultiFileProject(buildGradle, includeSettings = true)
            val before = snapshotProject(proj)
            val result = BuildSystemPass().apply(proj)
            assertTrue(
                result.errors.any { expectedReason in it },
                "$label: expected '$expectedReason', got ${result.errors}"
            )
            assertFalse(
                result.errors.any { "missing --output option" in it },
                "$label: original refusal reason was masked by missing --output check: ${result.errors}"
            )
            assertTrue(result.changes.isEmpty(), "$label: expected 0 changes on atomic refusal")
            assertEquals(before, snapshotProject(proj), "$label: residual mutation detected!")
        }
    }

    // ─── L03-03: Rollback After Early Exit ─────────────────────────────

    @Test fun rollbackAfterEarlyExitRestoresAllManagedBuildFiles_L03_03() {
        val proj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')"),
            includeSettings = true
        )
        val before = snapshotProject(proj)
        val pass = BuildSystemPass()
        pass.buildFileAfterWriteHook = { writtenFile ->
            assertContains(writtenFile.readText(), "neoForge {", message = "build.gradle must have been written before early-exit fault")
            throw IOException("Simulated early-exit failure after build.gradle write")
        }

        val result = pass.apply(proj)
        assertTrue(
            result.errors.any { "Simulated early-exit failure after build.gradle write" in it },
            result.errors.joinToString("\n")
        )
        assertTrue(result.changes.isEmpty(), "Early-exit rollback must report 0 applied changes")
        assertEquals(before, snapshotProject(proj), "Rollback after early exit must restore exact full-path tree digest!")
    }

    // ─── P1-06: Project-Level Pre-Write Gate & True 0-Write Isolation Across Java/Resources/Build ─

    @Test fun fullPipelineRefusalLeavesConvertibleJavaResourcesAndBuildZeroWrite_P1_06() {
        val refusalScripts = listOf(
            "missing --output" to script("args '--mod', 'sample', '--all'"),
            "dynamic concat key" to script(
                "args '--mod', mod_id, '--server', '--output', file('src/generated/resources/')",
                extra = "minecraft.runs['da' + 'ta'].args '--existing-mod', 'addon'"
            ),
            "closure arg data({...})" to """
                plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                minecraft {
                    runs {
                        data({ args '--mod', 'sample', '--all' })
                    }
                }
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
        )
        for ((label, buildGradle) in refusalScripts) {
            val proj = createMultiFileProject(buildGradle, includeSettings = true)
            // Add realistic convertible Forge 1.20.1 Java code + pack.mcmeta so earlier passes WOULD mutate if not gated!
            proj.resolve("src/main/java/com/example/sample/SampleMod.java").writeText("""
                package com.example.sample;
                import net.minecraftforge.common.MinecraftForge;
                import net.minecraftforge.fml.common.Mod;
                @Mod("sample")
                public class SampleMod {
                    public SampleMod() {
                        MinecraftForge.EVENT_BUS.register(this);
                    }
                }
            """.trimIndent())
            proj.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"description":"Sample","pack_format":15}}""")
            val before = snapshotProject(proj)

            val dry = runFullForgePipeline(proj, dryRun = true)
            assertTrue(dry.totalErrors > 0, "$label (dry): expected pipeline error")
            assertEquals(before, snapshotProject(proj), "$label (dry): mutated project!")

            val apply = runFullForgePipeline(proj, dryRun = false)
            assertTrue(apply.totalErrors > 0, "$label (apply): expected pipeline error")
            assertTrue(
                apply.passResults.flatMap { it.errors }.any { "Cannot prove data run inputs" in it },
                "$label: missing data-contract refusal reason: ${apply.passResults.flatMap { it.errors }}"
            )
            assertEquals(
                dry.passResults.map { it.passName to it.errors },
                apply.passResults.map { it.passName to it.errors },
                "$label: dry-run vs apply mismatch!"
            )
            val unrunNames = apply.unrunPasses.filter { it.reason == PassSkipReason.EARLIER_FAILURE }.map { it.passName }.toSet()
            assertTrue("Text Replacement" in unrunNames, "$label: Text Replacement must not run after preflight refusal")
            assertTrue("Resource Migration" in unrunNames, "$label: Resource Migration must not run after preflight refusal")
            assertTrue("Build System" in unrunNames, "$label: Build System must not run after preflight refusal")
            assertEquals(before, snapshotProject(proj), "$label: full-tree 0-write violated (Java/resources/build mutated)!")
            assertTrue(proj.resolve("src/main/resources/META-INF/mods.toml").exists(), "$label: mods.toml must still exist")
            assertFalse(proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists(), "$label: neoforge.mods.toml must NOT be created")
        }
    }

    // ─── P1-01 & Static Clue 1: Closure Args, Aliased/Parenthesized Receivers, Quoted Property ─

    @Test fun refusesClosureArgsAliasedParenthesizedAndQuotedDataRunAccess_P1_01() {
        val validPrefix = "args '--mod', mod_id, '--server', '--output', file('src/generated/resources/')"
        val cases = listOf(
            "closure arg runs { data({ ... }) }" to """
                plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                minecraft {
                    runs {
                        data({ args '--mod', 'sample', '--all' })
                    }
                }
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
            "aliased receiver def r = minecraft.runs; r['da' + 'ta']" to script(
                validPrefix,
                extra = "def r = minecraft.runs\nr['da' + 'ta'].args '--existing-mod', 'addon'"
            ),
            "aliased receiver def r = minecraft.runs; r.data.args" to script(
                validPrefix,
                extra = "def r = minecraft.runs\nr.data.args '--existing-mod', 'addon'"
            ),
            "parenthesized receiver (minecraft.runs)['data'].args" to script(
                validPrefix,
                extra = "(minecraft.runs)['data'].args '--existing-mod', 'addon'"
            ),
            "parenthesized receiver (minecraft.runs)['da' + 'ta']" to script(
                validPrefix,
                extra = "(minecraft.runs)['da' + 'ta'] { args '--existing-mod', 'addon' }"
            ),
            "quoted property access minecraft.runs.'data'.args" to script(
                validPrefix,
                extra = "minecraft.runs.'data'.args '--existing-mod', 'addon'"
            ),
            "quoted property access minecraft.runs.\"data\"" to script(
                validPrefix,
                extra = "minecraft.runs.\"data\" { args '--existing-mod', 'addon' }"
            ),
            "external minecraft.runs.data with mods AND args still refuses" to script(
                validPrefix,
                extra = "minecraft.runs.data { mods { sample { source sourceSets.main } } args '--existing-mod', 'addon' }"
            ),
        )
        for ((label, buildGradle) in cases) {
            val proj = createMultiFileProject(buildGradle, includeSettings = true)
            val before = snapshotProject(proj)
            val res = runFullForgePipeline(proj, dryRun = false)
            assertTrue(
                res.passResults.flatMap { it.errors }.any { "Cannot prove data run inputs" in it },
                "$label: expected refusal, got ${res.passResults.flatMap { it.errors }}"
            )
            assertEquals(before, snapshotProject(proj), "$label: expected 0 writes across entire project!")
        }
    }

    // ─── Static Clue 2 & P1-03: Legal DSL Must NOT Be Refused ──────────

    @Test fun legalClientDataArgAndExternalModSourcesAreNotRefused_P1_03() {
        val clientDataProj = root.resolve("legal_client_data_arg").createDirectories()
        clientDataProj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        clientDataProj.resolve("build.gradle").writeText("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft {
                runs {
                    client { args '--username', 'data' }
                }
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        """.trimIndent())
        val clientRes = BuildSystemPass().apply(clientDataProj)
        assertTrue(clientRes.errors.isEmpty(), "client '--username', 'data' must NOT be refused: ${clientRes.errors}")
        val clientOut = clientDataProj.resolve("build.gradle").readText()
        assertContains(clientOut, "neoForge {")
        assertValidGroovyAst(clientOut, "legal_client_data_arg")

        val modSourcesProj = root.resolve("legal_external_mod_sources").createDirectories()
        modSourcesProj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        modSourcesProj.resolve("build.gradle").writeText("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft {
                mappings channel: 'official', version: '1.20.1'
            }
            minecraft.runs.data {
                mods {
                    sample {
                        source sourceSets.main
                    }
                }
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        """.trimIndent())
        val modSourcesRes = BuildSystemPass().apply(modSourcesProj)
        assertTrue(modSourcesRes.errors.isEmpty(), "external minecraft.runs.data mods-only must NOT be refused: ${modSourcesRes.errors}")
        val modSourcesOut = modSourcesProj.resolve("build.gradle").readText()
        assertContains(modSourcesOut, "sourceSet(sourceSets.main)")
        assertContains(modSourcesOut, "if (run.name != 'data') run.loadedMods.set(")
        assertValidGroovyAst(modSourcesOut, "legal_external_mod_sources")
    }

    // ─── P1-02: Kotlin Multi-Module configure<UserDevExtension> ────────

    @Test fun kotlinMultiModuleUserDevExtensionEnforcesDataContract_P1_02() {
        fun makeMultiModuleKotlin(runsBody: String): Path {
            val proj = root.resolve("kts_multi_${System.nanoTime()}").createDirectories()
            proj.resolve("settings.gradle.kts").writeText("""
                rootProject.name = "multi-sample"
                include("forge")
            """.trimIndent())
            val forgeMod = proj.resolve("forge").createDirectories()
            forgeMod.resolve("src/main/resources/META-INF").createDirectories()
            forgeMod.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\n[[mods]]\nmodId=\"sample\"\n")
            forgeMod.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"description":"Sample","pack_format":15}}""")
            forgeMod.resolve("src/main/java/com/example/sample").createDirectories()
            forgeMod.resolve("src/main/java/com/example/sample/SampleMod.java").writeText("""
                package com.example.sample;
                import net.minecraftforge.fml.common.Mod;
                @Mod("sample")
                public class SampleMod {}
            """.trimIndent())
            forgeMod.resolve("build.gradle.kts").writeText("""
                import net.minecraftforge.gradle.userdev.UserDevExtension
                plugins {
                    id("net.minecraftforge.gradle")
                }
                configure<UserDevExtension> {
                    runs {
                        $runsBody
                    }
                }
                dependencies {
                    "minecraft"("net.minecraftforge:forge:1.20.1-47.2.0")
                }
            """.trimIndent())
            return proj
        }

        // 1. Missing --output in Kotlin create("data") -> pre-write refusal across entire multi-module tree
        val missingOutProj = makeMultiModuleKotlin("""
            create("data") {
                args("--mod", "sample", "--all")
            }
        """.trimIndent())
        val beforeMissing = snapshotProject(missingOutProj)
        val missingRes = runFullForgePipeline(missingOutProj, dryRun = false)
        assertTrue(
            missingRes.passResults.flatMap { it.errors }.any { "Cannot prove data run inputs: missing --output option" in it },
            "Kotlin create(\"data\") missing --output must refuse pre-write: ${missingRes.passResults.flatMap { it.errors }}"
        )
        assertEquals(beforeMissing, snapshotProject(missingOutProj), "Kotlin multi-module refusal must produce 0 writes!")

        // 2. Dynamic key create("da" + "ta") -> pre-write refusal
        val dynKeyProj = makeMultiModuleKotlin("""
            create("da" + "ta") {
                args("--mod", "sample", "--all", "--output", file("src/out"))
            }
        """.trimIndent())
        val beforeDyn = snapshotProject(dynKeyProj)
        val dynRes = runFullForgePipeline(dynKeyProj, dryRun = false)
        assertTrue(
            dynRes.passResults.flatMap { it.errors }.any { "Cannot prove data run inputs: dynamic runs.create configuration" in it },
            "Kotlin dynamic create(\"da\" + \"ta\") must refuse pre-write: ${dynRes.passResults.flatMap { it.errors }}"
        )
        assertEquals(beforeDyn, snapshotProject(dynKeyProj), "Kotlin dynamic key refusal must produce 0 writes!")

        // 3. Valid Kotlin create("data") with explicit --output -> migrated and preserved (not dropped!)
        val validProj = makeMultiModuleKotlin("""
            create("client") {}
            create("data") {
                args("--mod", "sample", "--server", "--output", file("src/datagen/generated"), "--existing", file("src/main/resources"))
            }
        """.trimIndent())
        val validRes = BuildSystemPass().apply(validProj)
        assertTrue(validRes.errors.isEmpty(), "Valid Kotlin create(\"data\") should migrate cleanly: ${validRes.errors}")
        val migratedKts = validProj.resolve("forge/build.gradle.kts").readText()
        assertContains(migratedKts, "register(\"data\") {")
        assertContains(migratedKts, "data()")
        assertContains(
            migratedKts,
            "programArguments.addAll(\"--mod\", \"sample\", \"--server\", \"--output\", file(\"src/datagen/generated\").getAbsolutePath(), \"--existing\", file(\"src/main/resources\").getAbsolutePath())"
        )
        assertContains(migratedKts, "resources.srcDir(\"src/datagen/generated\")")
    }

    // ─── P1-04: sourceSets { named('main') { setSrcDirs } }, src/mc_version/out, No Default Re-Add ─

    @Test fun sourceSetsNamedMainSetSrcDirsMcVersionPathAndNoRepeatedDefaultRoot_P1_04() {
        // 1. sourceSets { named('main') { resources.setSrcDirs(['wrong']) } } with explicit data args -> REFUSE
        val namedSetSrcDirsProj = createMultiFileProject(
            script(
                "args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')",
                extra = "sourceSets { named('main') { resources.setSrcDirs(['wrong']) } }"
            ),
            includeSettings = true
        )
        val beforeNamed = snapshotProject(namedSetSrcDirsProj)
        val namedRes = runFullForgePipeline(namedSetSrcDirsProj, dryRun = false)
        assertTrue(
            namedRes.passResults.flatMap { it.errors }.any { "unprovable custom main.resources source directory configuration" in it },
            "sourceSets { named('main') { resources.setSrcDirs(['wrong']) } } must refuse: ${namedRes.passResults.flatMap { it.errors }}"
        )
        assertEquals(beforeNamed, snapshotProject(namedSetSrcDirsProj), "Refused named('main').setSrcDirs must have 0 writes!")

        // 2. Validated path file('src/mc_version/out') must NOT be corrupted to src/minecraft_version/out,
        //    and repeated runs must NOT re-add default src/generated/resources!
        val mcVerProj = root.resolve("mc_version_path_root").createDirectories()
        mcVerProj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        mcVerProj.resolve("build.gradle").writeText(
            script(
                "args '--mod', mod_id, '--server', '--output', file('src/mc_version/out')",
                extra = """version = "${'$'}{mc_version}-1.0.0""""
            )
        )
        // Put an unrelated dimension file under src/generated/resources/data to prove Run 2 does NOT re-add default root!
        val unrelatedDefaultDim = mcVerProj.resolve("src/generated/resources/data/sample/dimension/unused.json")
        unrelatedDefaultDim.parent.createDirectories()
        unrelatedDefaultDim.writeText("""{"type":"sample:unused"}""")
        val realDim = mcVerProj.resolve("src/mc_version/out/data/sample/dimension/real.json")
        realDim.parent.createDirectories()
        realDim.writeText("""{"type":"sample:real"}""")

        val run1 = BuildSystemPass().apply(mcVerProj)
        assertTrue(run1.errors.isEmpty(), run1.errors.joinToString())
        val out1 = mcVerProj.resolve("build.gradle").readText()
        assertContains(out1, "file('src/mc_version/out').getAbsolutePath()")
        assertContains(out1, "srcDir 'src/mc_version/out'")
        assertContains(out1, """version = "${'$'}{minecraft_version}-1.0.0"""")
        assertFalse("src/minecraft_version/out" in out1, "Global mc_version replacement corrupted validated path:\n$out1")
        assertFalse("src/generated/resources" in out1, "Run 1 must not add default src/generated/resources:\n$out1")
        assertValidGroovyAst(out1, "mc_version_path_run1")
        val snap1 = snapshotProject(mcVerProj)

        val run2 = BuildSystemPass().apply(mcVerProj)
        assertTrue(run2.errors.isEmpty(), run2.errors.joinToString())
        val out2 = mcVerProj.resolve("build.gradle").readText()
        assertFalse("src/generated/resources" in out2, "Repeated run re-added default src/generated/resources:\n$out2")
        assertEquals(snap1, snapshotProject(mcVerProj), "Repeated run must remain 100% idempotent!")
    }

    // ─── P1-05: Unified Rollback Across Settings/Wrapper & NOFOLLOW_LINKS Symlink Preservation ─

    @Test fun rollbackPreservesExistingSymlinkAndCoversWrapperWriteFailure_P1_05() {
        // 1. Pre-existing symlinked settings.gradle MUST NOT be deleted on rollback (NOFOLLOW_LINKS)!
        val symProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')"),
            includeSettings = false
        )
        val externalSettings = root.resolve("external_settings_${System.nanoTime()}.gradle")
        externalSettings.writeText("rootProject.name = 'external'\n")
        val symSettings = symProj.resolve("settings.gradle")
        Files.createSymbolicLink(symSettings, externalSettings)
        val beforeSym = snapshotProject(symProj)

        val pass = BuildSystemPass()
        pass.buildFileAfterWriteHook = { throw IOException("Simulated failure with symlinked settings.gradle") }
        val symRes = pass.apply(symProj)
        assertTrue(symRes.errors.any { "Simulated failure with symlinked settings.gradle" in it }, symRes.errors.joinToString())
        assertTrue(Files.isSymbolicLink(symSettings), "Rollback MUST NOT delete pre-existing symbolic link settings.gradle!")
        assertEquals(externalSettings, Files.readSymbolicLink(symSettings))
        assertEquals(beforeSym, snapshotProject(symProj), "Full tree (including symlink) must match before snapshot!")

        // 2. Wrapper write failure rolls back already-mutated build.gradle and settings.gradle cleanly
        val wrapProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')"),
            includeSettings = true
        )
        val wrapperProps = wrapProj.resolve("gradle/wrapper/gradle-wrapper.properties")
        val beforeWrap = snapshotProject(wrapProj)
        // Make wrapper file read-only on POSIX (non-root Linux) or directory-blocked to trigger real write failure
        val isPosix = wrapperProps.fileSystem.supportedFileAttributeViews().contains("posix")
        if (isPosix) {
            Files.setPosixFilePermissions(
                wrapperProps,
                java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--")
            )
            try {
                val wrapRes = BuildSystemPass().apply(wrapProj)
                assertTrue(
                    wrapRes.errors.any { "Failed to update gradle-wrapper.properties" in it },
                    "Expected wrapper write failure, got: ${wrapRes.errors}"
                )
                assertTrue(wrapRes.changes.isEmpty(), "Wrapper failure rollback must report 0 applied changes")
                assertEquals(beforeWrap, snapshotProject(wrapProj), "Wrapper write failure must roll back build.gradle & settings.gradle!")
            } finally {
                Files.setPosixFilePermissions(
                    wrapperProps,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--")
                )
            }
        }
    }
}

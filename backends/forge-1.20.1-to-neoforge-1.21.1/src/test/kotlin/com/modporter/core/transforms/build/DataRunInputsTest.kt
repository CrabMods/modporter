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

    @Test
    fun `consumed Kotlin actions preserve quoted parentheses and refuse incomplete extraction`() {
        val file = root.resolve("build.gradle.kts")
        fun scriptWithAction(body: String) = """
            import net.minecraftforge.gradle.userdev.UserDevExtension
            import net.minecraftforge.gradle.common.util.RunConfig
            plugins { id("net.minecraftforge.gradle") }
            val clientConfig = Action<RunConfig> { $body }
            configure<UserDevExtension>() {
                runs { create("client", clientConfig) }
            }
        """.trimIndent() + "\n"
        file.writeText(scriptWithAction(
            """args("--username", "Dev (local)"); property("k", "v"); jvmArg(option("a,b", ") }"))"""
        ))
        ForgeGradleKotlinModule.migrate(file, "sample", "21.1.1", dryRun = false)
        val migrated = file.readText()
        assertContains(migrated, """programArguments.addAll("--username", "Dev (local)")""")
        assertContains(migrated, """systemProperty("k", "v")""")
        assertContains(migrated, """jvmArgument(option("a,b", ") }"))""")
        assertFalse("clientConfig" in migrated)

        for (invalid in listOf(
            """args("ok"); unknown("lost")""",
            """args("one" "two")""",
            """args("ok"); source(sourceSets["other"])""",
            """args("ok"); property("missing-value")""",
            """args("ok"); arg("bad"))""",
            """args("ok"); jvmArg("bad" """,
            """args("ok"); property("k", )""",
            """args("ok").unexpected()"""
        )) {
            val original = scriptWithAction(invalid)
            file.writeText(original)
            val before = snapshotProject(root)
            for (dryRun in listOf(true, false)) {
                assertFails { ForgeGradleKotlinModule.migrate(file, "sample", "21.1.1", dryRun) }
                assertEquals(before, snapshotProject(root), invalid)
            }
        }
    }

    @Test
    fun `shared Kotlin action requires every use to be consumed before removing its declaration`() {
        val file = root.resolve("build.gradle.kts")
        fun shared(second: String, local: Boolean = false): String {
            val binding = """val common = Action<RunConfig> { arg("--shared") }"""
            return """
                import net.minecraftforge.gradle.userdev.UserDevExtension
                import net.minecraftforge.gradle.common.util.RunConfig
                import org.gradle.api.Action
                plugins { id("net.minecraftforge.gradle") }
                ${if (local) "" else binding}
                configure<UserDevExtension>() {
                    runs {
                        ${if (local) binding else ""}
                        create("client", common)
                        $second
                    }
                }
            """.trimIndent() + "\n"
        }
        for (local in listOf(false, true)) {
            val valid = shared("""create("server", common) // common""", local) + "println(\"common\")\n"
            file.writeText(valid)
            ForgeGradleKotlinModule.migrate(file, "sample", "21.1.1", dryRun = false)
            val out = file.readText()
            assertFalse("val common" in out)
            assertEquals(2, out.lines().count { it.trim() == """programArgument("--shared")""" }, out)

            for (extra in listOf(
                """create("server", (common))""",
                """create("server", this.common)""",
                """val alias = common""",
                """other.create("server", common)""",
                """other { create("server", common) }""",
                """val saved = create("server", common)""",
                """println("${'$'}common")""",
                """println("${'$'}{common.toString()}")"""
            )) {
                val original = shared(extra, local)
                file.writeText(original)
                val before = snapshotProject(root)
                val failure = assertFailsWith<IllegalArgumentException> {
                    ForgeGradleKotlinModule.preflightRunConfigs(original)
                }
                assertContains(failure.message.orEmpty(), "common")
                for (dryRun in listOf(true, false)) {
                    assertFails { ForgeGradleKotlinModule.migrate(file, "sample", "21.1.1", dryRun) }
                    assertEquals(before, snapshotProject(root), extra)
                }
            }
        }
    }

    @Test
    fun `typed and destructured lambda bindings shadow only their own property receivers`() {
        val pass = BuildSystemPass()
        val keys = mapOf("mc_version" to "minecraft_version")
        for (parameters in listOf(
            "project: Config, index: Int",
            "index: Int, project: Map<String, Any>",
            "(name, project): Pair<String, Config>, index: Int",
            "index: Int, (project, value)",
            "fn: (String) -> Unit, project: Config"
        )) {
            val script = """
                configs.forEachIndexed { $parameters ->
                    project.property("mc_version")
                    rootProject.property("mc_version")
                }
                project.property("mc_version")
            """.trimIndent()
            val expected = script.replace("""rootProject.property("mc_version")""", """rootProject.property("minecraft_version")""")
                .replace("\nproject.property(\"mc_version\")", "\nproject.property(\"minecraft_version\")")
            assertEquals(expected, pass.replaceQuotedGradlePropertyLookups(script, keys), parameters)
        }
    }

    @Test
    fun `quoted property rewrites require project or immediate run ownership`() {
        val project = root.resolve("closure-property").createDirectories()
        project.resolve("gradle.properties").writeText("mod_id=sample\nmc_version=1.20.1\nforge_version=47.2.0\n")
        val file = project.resolve("build.gradle")
        file.writeText(script(
            "args '--mod', mod_id, '--server', '--output', file('src/generated/resources')",
            extra = """
                configs.each {
                    it.property('mc_version')
                    property('mc_version')
                    other.project.property('mc_version')
                    project.property('mc_version')
                    rootProject.property('mc_version')
                }
                configs.each { project -> project.property('mc_version') }
                configs.eachWithIndex { project, i -> project.property('mc_version') }
                configs.eachWithIndex { entry, i -> project.property('mc_version') }
                configs.eachWithIndex { Map<String, Object> entry, int rootProject -> rootProject.property('mc_version') }
                configs.eachWithIndex { project, i -> nested.each { project.providers.gradleProperty('mc_version') } }
                configs.eachWithIndex { entry, i -> rootProject.property('mc_version') }
                neoForge.runs {
                    client {
                        it.property('mc_version')
                        property('mc_version')
                        configs.each { it.property('mc_version') }
                    }
                }
            """.trimIndent()
        ))
        val result = BuildSystemPass().apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val out = file.readText()
        assertContains(out, "project.property('minecraft_version')")
        assertContains(out, "rootProject.property('minecraft_version')")
        assertContains(out, "other.project.property('mc_version')")
        assertContains(out, "configs.each { project -> project.property('mc_version') }")
        assertContains(out, "configs.eachWithIndex { project, i -> project.property('mc_version') }")
        assertContains(out, "configs.eachWithIndex { entry, i -> project.property('minecraft_version') }")
        assertContains(out, "int rootProject -> rootProject.property('mc_version')")
        assertContains(out, "nested.each { project.providers.gradleProperty('mc_version') }")
        assertContains(out, "configs.eachWithIndex { entry, i -> rootProject.property('minecraft_version') }")
        assertContains(out, "configs.each { it.property('mc_version') }")
        assertEquals(2, Regex("""\bit\.property\('mc_version'\)""").findAll(out).count(), out)
        assertContains(out, "it.property('minecraft_version')")
        assertTrue(Regex("""(?m)^\s*property\('mc_version'\)""").containsMatchIn(out), out)
        assertTrue(Regex("""(?m)^\s*property\('minecraft_version'\)""").containsMatchIn(out), out)
    }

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

    // ─── P1-05 & P0-1: Symlink Preflight Refusal, External Write Prevention & Unified Rollback ─

    @Test fun symlinkedSettingsWrapperAndPropertiesRefusePreWriteWithoutExternalMutation_P0_1() {
        // 1. settings.gradle symlink targeting an external file containing net.minecraftforge.gradle ->
        //    MUST refuse pre-write, never follow symlink with writeText, and leave external target byte-identical!
        val symProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')"),
            includeSettings = false
        )
        val externalSettings = root.resolve("external_settings_${System.nanoTime()}.gradle")
        val externalSettingsContent = """
            pluginManagement {
                repositories { maven { url = 'https://maven.minecraftforge.net/' } }
            }
            // net.minecraftforge.gradle marker
        """.trimIndent() + "\n"
        externalSettings.writeText(externalSettingsContent)
        val symSettings = symProj.resolve("settings.gradle")
        Files.createSymbolicLink(symSettings, externalSettings)
        val beforeSym = snapshotProject(symProj)

        val drySym = runFullForgePipeline(symProj, dryRun = true)
        val applySym = runFullForgePipeline(symProj, dryRun = false)
        assertTrue(
            applySym.passResults.flatMap { it.errors }.any { "symbolic link" in it },
            "Expected pre-write symlink refusal for settings.gradle: ${applySym.passResults.flatMap { it.errors }}"
        )
        assertEquals(drySym.passResults.map { it.passName to it.errors }, applySym.passResults.map { it.passName to it.errors })
        assertTrue(Files.isSymbolicLink(symSettings), "Preflight refusal must preserve symbolic link settings.gradle")
        assertEquals(externalSettingsContent, externalSettings.readText(), "External settings target MUST NOT be modified!")
        assertEquals(beforeSym, snapshotProject(symProj), "Project tree must have 0 writes on symlink refusal!")

        // 2. Linked gradle/wrapper ancestor directory targeting an external wrapper dir -> REFUSE pre-write!
        val wrapSymProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')"),
            includeSettings = true
        )
        val externalWrapperDir = root.resolve("external_wrapper_${System.nanoTime()}").createDirectories()
        val externalWrapperProps = externalWrapperDir.resolve("gradle-wrapper.properties")
        val externalWrapperContent = "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.1.1-bin.zip\n"
        externalWrapperProps.writeText(externalWrapperContent)
        Files.delete(wrapSymProj.resolve("gradle/wrapper/gradle-wrapper.properties"))
        Files.delete(wrapSymProj.resolve("gradle/wrapper"))
        Files.createSymbolicLink(wrapSymProj.resolve("gradle/wrapper"), externalWrapperDir)
        val beforeWrapSym = snapshotProject(wrapSymProj)

        val applyWrapSym = runFullForgePipeline(wrapSymProj, dryRun = false)
        assertTrue(
            applyWrapSym.passResults.flatMap { it.errors }.any { "symbolic link ancestor" in it },
            "Expected pre-write symlink ancestor refusal for gradle/wrapper: ${applyWrapSym.passResults.flatMap { it.errors }}"
        )
        assertEquals(externalWrapperContent, externalWrapperProps.readText(), "External wrapper file MUST NOT be modified!")
        assertEquals(beforeWrapSym, snapshotProject(wrapSymProj), "Project tree must have 0 writes on wrapper ancestor symlink refusal!")

        // 3. Mid-run symlink appearing at an absent managed path right before failure -> rollback MUST NOT delete symlink!
        val midSymProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')"),
            includeSettings = false
        )
        val externalMid = root.resolve("external_mid_${System.nanoTime()}.gradle")
        externalMid.writeText("rootProject.name = 'external_mid'\n")
        val midLink = midSymProj.resolve("settings.gradle")
        val beforeBuildBytes = midSymProj.resolve("build.gradle").readText()
        val pass = BuildSystemPass()
        pass.buildFileAfterWriteHook = {
            Files.createSymbolicLink(midLink, externalMid)
            throw IOException("Simulated failure after mid-run symlink appeared")
        }
        val midRes = pass.apply(midSymProj)
        assertTrue(midRes.errors.any { "Simulated failure after mid-run symlink appeared" in it }, midRes.errors.joinToString())
        assertTrue(Files.isSymbolicLink(midLink), "Rollback must NEVER delete a symlink via Absent branch!")
        assertEquals(beforeBuildBytes, midSymProj.resolve("build.gradle").readText(), "build.gradle must roll back cleanly")
    }

    @Test fun wrapperAndGradlePropertiesWriteFailuresRollBackAllBuildFiles_P1_6() {
        // 1. Wrapper write failure rolls back build.gradle and settings.gradle cleanly
        val wrapProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')"),
            includeSettings = true
        )
        val wrapperProps = wrapProj.resolve("gradle/wrapper/gradle-wrapper.properties")
        val beforeWrap = snapshotProject(wrapProj)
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

        // 2. P1-6: gradle.properties write failure MUST roll back previously mutated build.gradle, settings.gradle, AND wrapper!
        val propsProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')"),
            includeSettings = true
        )
        val gradleProps = propsProj.resolve("gradle.properties")
        val beforeProps = snapshotProject(propsProj)
        if (isPosix) {
            Files.setPosixFilePermissions(
                gradleProps,
                java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--")
            )
            try {
                val propsRes = BuildSystemPass().apply(propsProj)
                assertTrue(
                    propsRes.errors.any { "Failed to transform gradle.properties" in it },
                    "Expected gradle.properties write failure, got: ${propsRes.errors}"
                )
                assertTrue(propsRes.changes.isEmpty(), "gradle.properties failure rollback must report 0 applied changes")
                assertEquals(
                    beforeProps,
                    snapshotProject(propsProj),
                    "gradle.properties write failure must roll back build.gradle, settings.gradle, and wrapper!"
                )
            } finally {
                Files.setPosixFilePermissions(
                    gradleProps,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--")
                )
            }
        }
    }

    // ─── Phase 6 P1-1: Conditional Nested Data Block, getRuns(), Multiline Alias Split ─

    @Test fun refusesNestedConditionalDataGetRunsAndMultilineAlias_Phase6_P1_1() {
        val validPrefix = "args '--mod', mod_id, '--server', '--output', file('src/generated/resources/')"
        val cases = listOf(
            "nested if(true) { data({ ... }) }" to """
                plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                minecraft {
                    runs {
                        if (true) {
                            data({ args '--mod', 'sample', '--all' })
                        }
                    }
                }
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
            "nested if(true) { data { ... } }" to """
                plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                minecraft {
                    runs {
                        if (true) {
                            data { args '--mod', 'sample', '--all' }
                        }
                    }
                }
                dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
            """.trimIndent(),
            "direct minecraft.getRuns().getByName('data').args" to script(
                validPrefix,
                extra = "minecraft.getRuns().getByName('data').args '--existing-mod', 'addon'"
            ),
            "multiline alias split after minecraft." to script(
                validPrefix,
                extra = "def r = minecraft.\n    runs\nr['da' + 'ta'].args '--existing-mod', 'addon'"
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
            assertEquals(before, snapshotProject(proj), "$label: expected 0 writes across project!")
        }
    }

    // ─── Phase 6 P1-2: Kotlin configure<UserDevExtension>() {}, Nested Conditional, Client runConfig ─

    @Test fun kotlinUserDevEmptyParensNestedConditionalAndClientRunConfig_Phase6_P1_2() {
        fun makeMultiModuleKotlin(header: String, runsBody: String): Path {
            val proj = root.resolve("kts_p6_${System.nanoTime()}").createDirectories()
            proj.resolve("settings.gradle.kts").writeText("rootProject.name = \"multi-sample\"\ninclude(\"forge\")\n")
            val forgeMod = proj.resolve("forge").createDirectories()
            forgeMod.resolve("src/main/resources/META-INF").createDirectories()
            forgeMod.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\n[[mods]]\nmodId=\"sample\"\n")
            forgeMod.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"description":"Sample","pack_format":15}}""")
            forgeMod.resolve("src/main/java/com/example/sample").createDirectories()
            forgeMod.resolve("src/main/java/com/example/sample/SampleMod.java").writeText(
                "package com.example.sample;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(\"sample\")\npublic class SampleMod {}\n"
            )
            forgeMod.resolve("build.gradle.kts").writeText("""
                import net.minecraftforge.gradle.userdev.UserDevExtension
                plugins { id("net.minecraftforge.gradle") }
                $header {
                    runs {
                        $runsBody
                    }
                }
                dependencies { "minecraft"("net.minecraftforge:forge:1.20.1-47.2.0") }
            """.trimIndent())
            return proj
        }

        // 1. configure<UserDevExtension>() { ... } with missing --output -> refuse pre-write!
        val emptyParensRefuse = makeMultiModuleKotlin(
            "configure<UserDevExtension>()",
            """create("data") { args("--mod", "sample", "--all") }"""
        )
        val beforeEmptyParens = snapshotProject(emptyParensRefuse)
        val resEmptyParens = runFullForgePipeline(emptyParensRefuse, dryRun = false)
        assertTrue(
            resEmptyParens.passResults.flatMap { it.errors }.any { "Cannot prove data run inputs: missing --output option" in it },
            "configure<UserDevExtension>() missing --output must refuse pre-write: ${resEmptyParens.passResults.flatMap { it.errors }}"
        )
        assertEquals(beforeEmptyParens, snapshotProject(emptyParensRefuse))

        // 2. Nested conditional if (true) { create("data") { ... } } -> refuse pre-write!
        val nestedCondProj = makeMultiModuleKotlin(
            "configure<UserDevExtension>",
            """if (true) { create("data") { args("--mod", "sample", "--all") } }"""
        )
        val beforeNested = snapshotProject(nestedCondProj)
        val resNested = runFullForgePipeline(nestedCondProj, dryRun = false)
        assertTrue(
            resNested.passResults.flatMap { it.errors }.any { "Cannot prove data run inputs" in it },
            "Nested conditional create(\"data\") must refuse pre-write: ${resNested.passResults.flatMap { it.errors }}"
        )
        assertEquals(beforeNested, snapshotProject(nestedCondProj))

        // 3. Static client create("client", runConfig) preserves runConfig args/properties in register("client")
        val clientConfigProj = makeMultiModuleKotlin(
            "configure<UserDevExtension>()",
            """
            val runConfig = Action<RunConfig> {
                args("--username", "dev_tester")
                property("forge.logging.markers", "REGISTRIES")
            }
            create("client", runConfig)
            create("data") {
                args("--mod", "sample", "--server", "--output", file("src/datagen/generated"))
            }
            """.trimIndent()
        )
        val clientConfigRes = BuildSystemPass().apply(clientConfigProj)
        assertTrue(clientConfigRes.errors.isEmpty(), clientConfigRes.errors.joinToString())
        val migratedKts = clientConfigProj.resolve("forge/build.gradle.kts").readText()
        assertContains(migratedKts, """programArguments.addAll("--username", "dev_tester")""")
        assertContains(migratedKts, """systemProperty("forge.logging.markers", "REGISTRIES")""")
        assertContains(migratedKts, """register("data") {""")
    }

    // ─── Phase 6 P1-3, P1-4, P1-5: Commented External Mods, No-Forge-Block Preflight, Inside-Arg Closure, Quoted Property ─

    @Test fun externalModsCommentNoPrimaryBlockInsideArgClosureAndQuotedProperty_Phase6_P1_3_4_5() {
        // P1-3a: inline comment after source sourceSets.main passes BOTH preflight AND migration cleanly
        val commentModProj = root.resolve("p6_p1_3_comment_mods").createDirectories()
        commentModProj.resolve("gradle.properties").writeText("mod_id=sample\nminecraft_version=1.20.1\n")
        commentModProj.resolve("build.gradle").writeText("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft { mappings channel: 'official', version: '1.20.1' }
            minecraft.runs.data {
                mods {
                    sample {
                        source sourceSets.main // keep main source set
                    }
                }
            }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        """.trimIndent())
        val commentRes = BuildSystemPass().apply(commentModProj)
        assertTrue(commentRes.errors.isEmpty(), "Inline comment in mods-only external block must succeed: ${commentRes.errors}")
        val commentOut = commentModProj.resolve("build.gradle").readText()
        assertContains(commentOut, "sourceSet(sourceSets.main)")
        assertValidGroovyAst(commentOut, "p6_p1_3_comment_mods")

        // P1-3b: external data run config WITHOUT primary minecraft { ... } block still refuses pre-write!
        val noPrimaryProj = createMultiFileProject("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft.runs['da' + 'ta'].args '--existing-mod', 'addon'
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        """.trimIndent(), includeSettings = true)
        val beforeNoPrimary = snapshotProject(noPrimaryProj)
        val noPrimaryRes = runFullForgePipeline(noPrimaryProj, dryRun = false)
        assertTrue(
            noPrimaryRes.passResults.flatMap { it.errors }.any { "Cannot prove data run inputs" in it },
            "External data config without primary minecraft block must refuse pre-write: ${noPrimaryRes.passResults.flatMap { it.errors }}"
        )
        assertEquals(beforeNoPrimary, snapshotProject(noPrimaryProj))

        // P1-4: sourceSets { named('main', { resources.setSrcDirs(['wrong']) }) } refuses pre-write!
        val insideArgProj = createMultiFileProject(
            script(
                "args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')",
                extra = "sourceSets { named('main', { resources.setSrcDirs(['wrong']) }) }"
            ),
            includeSettings = true
        )
        val beforeInsideArg = snapshotProject(insideArgProj)
        val insideArgRes = runFullForgePipeline(insideArgProj, dryRun = false)
        assertTrue(
            insideArgRes.passResults.flatMap { it.errors }.any { "unprovable custom main.resources source directory configuration" in it },
            "Inside-argument closure setSrcDirs must refuse pre-write: ${insideArgRes.passResults.flatMap { it.errors }}"
        )
        assertEquals(beforeInsideArg, snapshotProject(insideArgProj))

        // P1-5: project.property('mc_version') migrates alongside gradle.properties mc_version -> minecraft_version,
        //       while file('src/mc_version/out') and quoted example strings stay UNTOUCHED!
        val propProj = root.resolve("p6_p1_5_quoted_property").createDirectories()
        propProj.resolve("gradle.properties").writeText("mod_id=sample\nmc_version=1.20.1\nforge_version=47.2.0\n")
        propProj.resolve("build.gradle").writeText(
            script(
                "args '--mod', mod_id, '--server', '--output', file('src/mc_version/out')",
                extra = """
                    def v1 = project.property('mc_version')
                    def v2 = findProperty("mc_version")
                    def v3 = providers.gradleProperty('mc_version')
                    def exampleProp = "project.property('mc_version')"
                """.trimIndent()
            )
        )
        val propRes = BuildSystemPass().apply(propProj)
        assertTrue(propRes.errors.isEmpty(), propRes.errors.joinToString())
        val propOut = propProj.resolve("build.gradle").readText()
        val propsFileOut = propProj.resolve("gradle.properties").readText()
        assertContains(propsFileOut, "minecraft_version=1.21.1")
        assertContains(propOut, "def v1 = project.property('minecraft_version')")
        assertContains(propOut, """def v2 = findProperty("minecraft_version")""")
        assertContains(propOut, "def v3 = providers.gradleProperty('minecraft_version')")
        assertContains(propOut, "file('src/mc_version/out').getAbsolutePath()")
        assertContains(propOut, "srcDir 'src/mc_version/out'")
        assertContains(propOut, """def exampleProp = "project.property('mc_version')"""")
        assertFalse("src/minecraft_version/out" in propOut, propOut)
        assertValidGroovyAst(propOut, "p6_p1_5_quoted_property")
    }

    @Test
    fun `phase 8 task-10224 P0-1 and P1-6 reject symlinked extra gradle and buildSrc scripts and roll back completely`() {
        // P0-1a: extra .gradle script symlink -> external file must refuse pre-write with external untouched!
        val externalDir = root.resolve("p8_external_target").createDirectories()
        val extExtraGradle = externalDir.resolve("evil-java.gradle").apply {
            writeText("java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }\n")
        }
        val extraSymlinkProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/generated/resources')"),
            includeSettings = true
        )
        val gradleSub = extraSymlinkProj.resolve("gradle").createDirectories()
        Files.createSymbolicLink(gradleSub.resolve("java.gradle"), extExtraGradle)
        val beforeExtraProj = snapshotProject(extraSymlinkProj)
        val extraDry = runFullForgePipeline(extraSymlinkProj, dryRun = true)
        val extraApply = runFullForgePipeline(extraSymlinkProj, dryRun = false)
        assertTrue(extraDry.passResults.flatMap { it.errors }.any { "symbolic link" in it }, "${extraDry.passResults}")
        assertTrue(extraApply.passResults.flatMap { it.errors }.any { "symbolic link" in it }, "${extraApply.passResults}")
        assertEquals(beforeExtraProj, snapshotProject(extraSymlinkProj))
        assertEquals("java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }\n", extExtraGradle.readText())

        // P0-1b: buildSrc/build.gradle.kts symlink -> external file must refuse pre-write!
        val extBuildSrc = externalDir.resolve("evil-buildsrc.gradle.kts").apply {
            writeText("dependencies { implementation(\"net.minecraftforge.gradle:ForgeGradle:6.0.24\") }\n")
        }
        val buildSrcProj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/generated/resources')"),
            includeSettings = true
        )
        val buildSrcDir = buildSrcProj.resolve("buildSrc").createDirectories()
        Files.createSymbolicLink(buildSrcDir.resolve("build.gradle.kts"), extBuildSrc)
        val beforeBuildSrcProj = snapshotProject(buildSrcProj)
        val buildSrcRes = runFullForgePipeline(buildSrcProj, dryRun = false)
        assertTrue(buildSrcRes.passResults.flatMap { it.errors }.any { "symbolic link" in it }, "${buildSrcRes.passResults}")
        assertEquals(beforeBuildSrcProj, snapshotProject(buildSrcProj))
        assertEquals("dependencies { implementation(\"net.minecraftforge.gradle:ForgeGradle:6.0.24\") }\n", extBuildSrc.readText())

        // P1-6: root gradle.properties write failure must roll back BOTH buildSrc/build.gradle.kts AND extra gradle/java.gradle!
        val rollbackProj = root.resolve("p8_p1_6_rollback_buildsrc_and_extra").createDirectories()
        rollbackProj.resolve("settings.gradle").writeText("rootProject.name = 'multi'\ninclude('forge')\n")
        rollbackProj.resolve("gradle.properties").writeText("mod_id=sample\nmc_version=1.20.1\nforge_version=47.2.0\n")
        val bsDir = rollbackProj.resolve("buildSrc").createDirectories()
        val origBuildSrc = "repositories {\n    mavenCentral()\n}\ndependencies {\n    implementation(\"net.minecraftforge.gradle:ForgeGradle:6.0.24\")\n}\n"
        bsDir.resolve("build.gradle.kts").writeText(origBuildSrc)
        val extraDir = rollbackProj.resolve("forge/gradle").createDirectories()
        val origExtra = "java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }\n"
        extraDir.resolve("java.gradle").writeText(origExtra)
        val modDir = rollbackProj.resolve("forge")
        modDir.resolve("build.gradle").writeText(
            script("args '--mod', mod_id, '--server', '--output', file('src/generated/resources')")
        )
        val beforeRollback = snapshotProject(rollbackProj)
        val rootProps = rollbackProj.resolve("gradle.properties")
        val isPosix = rootProps.fileSystem.supportedFileAttributeViews().contains("posix")
        if (isPosix) {
            Files.setPosixFilePermissions(
                rootProps,
                java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--")
            )
            try {
                val rbRes = BuildSystemPass().apply(rollbackProj)
                assertTrue(rbRes.errors.any { "Failed to transform gradle.properties" in it }, "${rbRes.errors}")
                assertTrue(rbRes.changes.isEmpty(), "Failed pass must report 0 changes after rollback: ${rbRes.changes}")
                assertEquals(origBuildSrc, bsDir.resolve("build.gradle.kts").readText(), "buildSrc/build.gradle.kts must roll back!")
                assertEquals(origExtra, extraDir.resolve("java.gradle").readText(), "forge/gradle/java.gradle must roll back!")
                assertEquals(beforeRollback, snapshotProject(rollbackProj), "Complete multi-project tree must roll back cleanly!")
            } finally {
                Files.setPosixFilePermissions(
                    rootProps,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--")
                )
            }
        }
    }

    @Test
    fun `phase 8 task-10224 P1-1 through P1-5 parser, Kotlin Action, semicolon mods, conditional sourceSets, and multiline property`() {
        // P1-1: Groovy safe-navigation `minecraft.runs?.getByName('data').args '--all'` refuses pre-write!
        val safeNavProj = createMultiFileProject("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft { mappings channel: 'official', version: '1.20.1' }
            minecraft.runs?.getByName('data').args '--all'
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        """.trimIndent(), includeSettings = true)
        val beforeSafeNav = snapshotProject(safeNavProj)
        val safeNavRes = runFullForgePipeline(safeNavProj, dryRun = false)
        assertTrue(safeNavRes.passResults.flatMap { it.errors }.any { "Cannot prove data run inputs" in it }, "${safeNavRes.passResults}")
        assertEquals(beforeSafeNav, snapshotProject(safeNavProj))

        // P1-2: Kotlin Action with one-line `args(...); property(...)` AND separately declared top-level Action!
        val ktProj = root.resolve("p8_p1_2_kotlin_oneline_and_toplevel_action").createDirectories()
        val ktMod = ktProj.resolve("forge").createDirectories()
        ktProj.resolve("settings.gradle.kts").writeText("rootProject.name = \"multi\"\ninclude(\"forge\")\n")
        ktMod.resolve("src/main/resources/META-INF").createDirectories()
        ktMod.resolve("src/main/resources/META-INF/mods.toml").writeText("modLoader=\"javafml\"\n[[mods]]\nmodId=\"sample\"\n")
        ktMod.resolve("src/main/java/com/example/sample").createDirectories()
        ktMod.resolve("src/main/java/com/example/sample/SampleMod.java").writeText(
            "package com.example.sample;\nimport net.minecraftforge.fml.common.Mod;\n@Mod(\"sample\")\npublic class SampleMod {}\n"
        )
        ktMod.resolve("build.gradle.kts").writeText("""
            import net.minecraftforge.gradle.userdev.UserDevExtension
            import net.minecraftforge.gradle.common.util.RunConfig
            import org.gradle.api.Action
            plugins { id("net.minecraftforge.gradle") }
            val topLevelClientConfig = Action<RunConfig> {
                args("--username", "dev"); property("k", "v")
            }
            configure<UserDevExtension>() {
                runs {
                    create("client", topLevelClientConfig)
                }
            }
            dependencies { "minecraft"("net.minecraftforge:forge:1.20.1-47.2.0") }
        """.trimIndent() + "\n")
        val ktRes = BuildSystemPass().apply(ktProj)
        assertTrue(ktRes.errors.isEmpty(), "Kotlin one-line & top-level Action must migrate cleanly: ${ktRes.errors}")
        val ktOut = ktMod.resolve("build.gradle.kts").readText()
        assertContains(ktOut, """programArguments.addAll("--username", "dev")""")
        assertContains(ktOut, """systemProperty("k", "v")""")
        assertFalse("topLevelClientConfig" in ktOut, "Consumed top-level Action<RunConfig> should be removed: $ktOut")

        // P1-3: Semicolons surrounding mods block in `minecraft.runs.data { mods { ... }; }` admit AND migrate cleanly!
        val semiProj = root.resolve("p8_p1_3_semicolon_mods").createDirectories()
        semiProj.resolve("build.gradle").writeText("""
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft { mappings channel: 'official', version: '1.20.1' }
            minecraft.runs.data { mods { sample { source sourceSets.main } }; }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        """.trimIndent() + "\n")
        val semiRes = BuildSystemPass().apply(semiProj)
        assertTrue(semiRes.errors.isEmpty(), "Semicolon after mods block must migrate cleanly: ${semiRes.errors}")
        assertContains(semiProj.resolve("build.gradle").readText(), "sourceSet(sourceSets.main)")

        // P1-4: Conditional `if (true) { named('main', { resources.setSrcDirs(['wrong']) }) }` inside sourceSets refuses pre-write!
        val condSsProj = createMultiFileProject(
            script(
                "args '--mod', mod_id, '--server', '--output', file('src/datagen/generated')",
                extra = "sourceSets { if (true) { named('main', { resources.setSrcDirs(['wrong']) }) } }"
            ),
            includeSettings = true
        )
        val beforeCondSs = snapshotProject(condSsProj)
        val condSsRes = runFullForgePipeline(condSsProj, dryRun = false)
        assertTrue(
            condSsRes.passResults.flatMap { it.errors }.any { "conditional or nested sourceSets configuration" in it },
            "Conditional sourceSets block must refuse pre-write: ${condSsRes.passResults.flatMap { it.errors }}"
        )
        assertEquals(beforeCondSs, snapshotProject(condSsProj))

        // P1-5: Multiline `project.property(\n 'mc_version'\n)` migrates, while unrelated `myConfig.property('mc_version')` is untouched!
        val mlPropProj = root.resolve("p8_p1_5_multiline_and_receiver").createDirectories()
        mlPropProj.resolve("gradle.properties").writeText("mod_id=sample\nmc_version=1.20.1\nforge_version=47.2.0\n")
        mlPropProj.resolve("build.gradle").writeText(
            script(
                "args '--mod', mod_id, '--server', '--output', file('src/mc_version/out')",
                extra = """
                    def ml = project.property(
                        'mc_version'
                    )
                    def foreign1 = myConfig.property('mc_version')
                    def foreign2 = customMap.properties['mc_version']
                """.trimIndent()
            )
        )
        val mlRes = BuildSystemPass().apply(mlPropProj)
        assertTrue(mlRes.errors.isEmpty(), mlRes.errors.joinToString())
        val mlOut = mlPropProj.resolve("build.gradle").readText()
        assertContains(mlOut, "def ml = project.property(\n    'minecraft_version'\n)")
        assertContains(mlOut, "def foreign1 = myConfig.property('mc_version')")
        assertContains(mlOut, "def foreign2 = customMap.properties['mc_version']")
        assertValidGroovyAst(mlOut, "p8_p1_5_multiline_and_receiver")
    }

    @Test
    fun `phase 8 P2-1 DryRunSourceOverlay achieves exact all-pass dry-run and apply parity without touching Pipeline`() {
        val proj = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/generated/resources')"),
            includeSettings = true
        )
        // Forge 1.20.1 @Mod class with MinecraftForge.EVENT_BUS.register(this) + mod-bus @SubscribeEvent
        // Previously caused Structural Refactor dry=3 vs apply=1 mismatch!
        val javaDir = proj.resolve("src/main/java/com/example").createDirectories()
        javaDir.resolve("SampleMod.java").writeText("""
            package com.example;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
            @Mod("sample")
            public class SampleMod {
                public SampleMod() {
                    MinecraftForge.EVENT_BUS.register(this);
                }
                @SubscribeEvent
                public void onSetup(FMLCommonSetupEvent event) {}
            }
        """.trimIndent() + "\n")
        val before = snapshotProject(proj)

        val dry = runFullForgePipeline(proj, dryRun = true)
        assertEquals(before, snapshotProject(proj), "dry-run must perform 0 writes on disk!")
        assertTrue(dry.passResults.all { it.errors.isEmpty() }, "${dry.passResults}")

        val apply = runFullForgePipeline(proj, dryRun = false)
        assertTrue(apply.passResults.all { it.errors.isEmpty() }, "${apply.passResults}")

        val drySummary = dry.passResults.map { r ->
            Triple(r.passName, r.changes.mapNotNull { it.ruleId }.sorted(), r.errors)
        }
        val applySummary = apply.passResults.map { r ->
            Triple(r.passName, r.changes.mapNotNull { it.ruleId }.sorted(), r.errors)
        }
        assertEquals(drySummary, applySummary, "ALL passes must have exact dry-run == apply parity via DryRunSourceOverlay!")
        val structDry = dry.passResults.first { it.passName == "Structural Refactor" }
        val structApply = apply.passResults.first { it.passName == "Structural Refactor" }
        assertEquals(structApply.changeCount, structDry.changeCount, "Structural Refactor change count must match exactly")
        assertEquals(1, structApply.changes.count { it.ruleId == "struct-remove-empty-eventbus-register" })
    }

    @Test
    fun `phase 8 pre-existing non-empty independent output directory refuses copy with sentinel untouched`() {
        val src = createMultiFileProject(
            script("args '--mod', mod_id, '--server', '--output', file('src/generated/resources')"),
            includeSettings = true
        )
        val nonEmptyOut = root.resolve("p8_nonempty_output").createDirectories()
        val sentinel = nonEmptyOut.resolve("SENTINEL_DO_NOT_TOUCH.txt")
        sentinel.writeText("precious-existing-user-data\n")
        val beforeOut = snapshotProject(nonEmptyOut)
        val beforeSrc = snapshotProject(src)

        val ex = assertFailsWith<IllegalArgumentException> {
            com.modporter.core.pipeline.ProjectCopy.copy(src, nonEmptyOut)
        }
        assertContains(ex.message.orEmpty(), "Output directory must be empty")
        assertEquals(beforeOut, snapshotProject(nonEmptyOut), "Non-empty output dir & sentinel must be completely untouched!")
        assertEquals(beforeSrc, snapshotProject(src), "Source project must be untouched!")
    }
}

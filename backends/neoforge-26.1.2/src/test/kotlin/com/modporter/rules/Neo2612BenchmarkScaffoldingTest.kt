package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612BenchmarkScaffoldingPass
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BenchmarkScaffoldingTest {
    @TempDir lateinit var temp: Path

    private fun context() = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
        allowExperimental = true
    )

    private fun put(root: Path, relative: String, content: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(content.trimIndent() + "\n") }

    @Test
    fun `unstages benchmark harnesses and empty snbt while keeping generated compat sources and dry-run clean`() {
        val root = temp.resolve("single").createDirectories()
        put(root, "gradle.properties", "mod_id=example")
        val clientHarness = put(
            root,
            "src/main/java/com/modporter/generated/example/benchmark/ModPorterClientWorldHarness.java",
            "package com.modporter.generated.example.benchmark;\npublic final class ModPorterClientWorldHarness {}"
        )
        val gameTestHarness = put(
            root,
            "src/main/java/com/modporter/generated/example/benchmark/ModPorterBenchmarkGameTests.java",
            "package com.modporter.generated.example.benchmark;\npublic final class ModPorterBenchmarkGameTests {}"
        )
        val snbt = put(root, "run/gameteststructures/modporter_benchmark_empty.snbt", "{size:[1,1,1]}")
        val compat = put(
            root,
            "src/main/java/com/modporter/generated/example/compat/ModPorterRegistries.java",
            "package com.modporter.generated.example.compat;\npublic final class ModPorterRegistries {}"
        )

        val pass = Neo2612BenchmarkScaffoldingPass()
        val analysis = pass.analyze(root)
        assertTrue(analysis.errors.isEmpty())
        assertEquals(3, analysis.changeCount)
        assertTrue(clientHarness.exists())
        assertTrue(gameTestHarness.exists())
        assertTrue(snbt.exists())

        val applied = pass.apply(root)
        assertTrue(applied.errors.isEmpty())
        assertEquals(3, applied.changeCount)
        assertFalse(clientHarness.exists())
        assertFalse(gameTestHarness.exists())
        assertFalse(snbt.exists())
        assertTrue(compat.exists())
        assertFalse(root.resolve("src/main/java/com/modporter/generated/example/benchmark").exists())
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test
    fun `unstages benchmark harnesses in multi-project subproject and strips injected systemProperties`() {
        val root = temp.resolve("multi").createDirectories()
        put(root, "settings.gradle.kts", "rootProject.name = \"example\"\ninclude(\"example-neoforge\")")
        put(root, "build.gradle.kts", "println(\"root\")")
        val module = root.resolve("example-neoforge")
        val moduleBuild = put(
            module,
            "build.gradle.kts",
            """
            plugins { id("net.neoforged.moddev") version "2.0.140" }
            neoForge {
                runs {
                    register("clientWorld") {
                        client()
                        systemProperty("modporter.benchmark.clientWorld", "modporter_smoke_world")
                        systemProperty("modporter.benchmark.modId", "example")
                        systemProperty("modporter.strictSpawn.enabled", "true")
                        systemProperty("modporter.userCustom", "keep-me")
                    }
                }
            }
            """.trimIndent()
        )
        put(module, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"")
        put(module, "src/main/java/example/ExampleMod.java", "package example;\npublic class ExampleMod {}")
        val gameTestHarness = put(
            module,
            "src/main/java/com/modporter/generated/example/benchmark/ModPorterBenchmarkGameTests.java",
            "package com.modporter.generated.example.benchmark;\npublic final class ModPorterBenchmarkGameTests {}"
        )

        val scaffoldPass = Neo2612BenchmarkScaffoldingPass()
        assertEquals(1, scaffoldPass.apply(root).changeCount)
        assertFalse(gameTestHarness.exists())

        val buildPass = Neo2612BuildPass(context())
        val result = buildPass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val updated = moduleBuild.readText()
        assertFalse("modporter.benchmark." in updated, updated)
        assertFalse("modporter.strictSpawn." in updated, updated)
        assertTrue("modporter.userCustom" in updated, updated)
    }

    @Test
    fun `migrates 1_21_1 modporter_gametest_dimensions hook to 26_1_2 packs and format`() {
        val root = temp.resolve("dim-pack").createDirectories()
        put(root, "gradle.properties", "mod_id=example\nminecraft_version=1.21.1\nneo_forge_version=21.1.230")
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"")
        put(root, "src/main/java/example/ExampleMod.java", "package example;\npublic class ExampleMod {}")
        val buildGradle = put(
            root,
            "build.gradle",
            """
            plugins { id 'net.neoforged.moddev' version '2.0.140' }
            neoForge {
                version = project.neo_forge_version
                runs {
                    gameTestServer {
                        type = "gameTestServer"
                        systemProperty 'neoforge.enabledGameTestNamespaces', project.mod_id
                    }
                }
            }
            tasks.matching { it.name == 'prepareGameTestServerRun' }.configureEach {
                doLast {
                    def packRoot = file('run/world/datapacks/modporter_gametest_dimensions')
                    new File(packRoot, 'pack.mcmeta').text = groovy.json.JsonOutput.toJson([
                        pack: [pack_format: 48, description: 'ModPorter GameTest custom dimensions']
                    ])
                }
            }
            """.trimIndent()
        )

        val buildPass = Neo2612BuildPass(context())
        val first = buildPass.apply(root)
        assertTrue(first.errors.isEmpty(), first.errors.joinToString("\n"))
        val updated = buildGradle.readText()
        assertTrue("file('run/gametest-packs/modporter_gametest_dimensions')" in updated, updated)
        assertTrue("min_format: [101, 1], max_format: [101, 1]" in updated, updated)
        assertTrue("programArguments.addAll '--packs', file('run/gametest-packs').absolutePath" in updated, updated)
        assertFalse("pack_format: 48" in updated, updated)
        assertEquals(0, buildPass.apply(root).changeCount)
    }
}

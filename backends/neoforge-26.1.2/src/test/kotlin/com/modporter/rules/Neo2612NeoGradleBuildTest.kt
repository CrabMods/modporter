package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** A NeoGradle userdev build (the shape of upstream Registrate's 1.21.1 line) keeps NeoGradle on 26.1.2. */
class Neo2612NeoGradleBuildTest {
    @TempDir lateinit var temp: Path
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    @Test fun `NeoGradle keeps its plugin at the 26_1_2 version, its data run becomes clientData and parchment properties go`() {
        val root = temp.resolve("neogradle").createDirectories()
        val build = put(root, "build.gradle", """
            plugins {
                id 'net.neoforged.gradle.userdev' version '7.0.142'
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(21)
            runs {
                configureEach {
                    modSource project.sourceSets.main
                }
                client {
                    workingDirectory project.file('run')
                }
                data {
                    workingDirectory project.file('run')
                    arguments.addAll '--mod', 'testmod', '--all'
                }
            }
            // runs { data { } } in a comment stays
            def note = "data {"
            dependencies {
                implementation "net.neoforged:neoforge:${'$'}{neo_version}"
            }
        """.trimIndent())
        val properties = put(root, "gradle.properties", """
            minecraft_version=1.21.1
            neo_version=21.1.228
            neogradle.subsystems.parchment.minecraftVersion=1.21.1
            neogradle.subsystems.parchment.mappingsVersion=2024.11.17
        """.trimIndent())
        put(root, "settings.gradle", "rootProject.name = 'example'\n")

        val result = Neo2612BuildPass(context()).apply(root)

        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = build.readText()
        assertTrue(output.contains("id 'net.neoforged.gradle.userdev' version '7.1.25'"), output)
        assertTrue(output.contains("JavaLanguageVersion.of(25)"), output)
        assertTrue(Regex("""(?m)^    clientData \{$""").containsMatchIn(output), output)
        assertFalse(Regex("""(?m)^    data \{$""").containsMatchIn(output), output)
        assertTrue(output.contains("// runs { data { } } in a comment stays"), output)
        assertTrue(output.contains("def note = \"data {\""), output)
        val props = properties.readText()
        assertTrue(props.contains("minecraft_version=26.1.2"), props)
        assertTrue(props.contains("neo_version=26.1.2.126"), props)
        assertFalse(props.contains("parchment"), props)
        assertTrue(output.contains("apply from: file('gradle/modporter-neogradle-runtime.gradle')"), output)
        val runtime = root.resolve("gradle/modporter-neogradle-runtime.gradle").readText()
        assertTrue(runtime.contains("META-INF/jarjar/mixinextras-neoforge-0.5.5.jar"), runtime)
        assertTrue(runtime.contains("f0c3e3c1ad835b80e70cb3f78359b71f107f74689523b4fb391f160ee487cfbf"), runtime)
        assertTrue(runtime.contains("notCompatibleWithConfigurationCache"), runtime)
        assertTrue(runtime.contains("objects.fileCollection().from("), runtime)
        assertEquals(0, Neo2612BuildPass(context()).apply(root).changeCount)
    }

    @Test fun `a ModDevGradle build is not given NeoGradle run names`() {
        val root = temp.resolve("moddev").createDirectories()
        val build = put(root, "build.gradle", """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            neoForge {
                runs {
                    data {
                        data()
                    }
                }
            }
        """.trimIndent())
        put(root, "settings.gradle", "rootProject.name = 'example'\n")

        val result = Neo2612BuildPass(context()).apply(root)

        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = build.readText()
        assertFalse(output.contains("clientData {"), output)
        assertFalse(output.contains("net.neoforged.gradle.userdev"), output)
        assertFalse(root.resolve("gradle/modporter-neogradle-runtime.gradle").exists())
    }
}

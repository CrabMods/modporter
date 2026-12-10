package com.modporter.routes

import com.github.ajalt.clikt.core.UsageError
import com.modporter.cli.PortCommand
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.platforms.ProjectInspector
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class LegacyForgeRouteEvidenceTest {
    @TempDir lateinit var temp: Path
    private val sourceCoordinate = PlatformCoordinate.parse("forge@1.7.10")
    private val targetCoordinate = PlatformCoordinate.parse("forge@1.8.9")

    @Test fun legacyLiteralFmlSourceCanBeDetectedWithoutExecutingGradle() {
        val source = temp.resolve("legacy-input").createDirectories()
        source.resolve("build.gradle").writeText("""
            buildscript {
                dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:1.2-SNAPSHOT' }
            }
            apply plugin: 'forge'
            version = '1.8.9-99.99.99'
            minecraft {
                // version = "1.8.9-11.15.1.2318-1.8.9"
                runDir = "world"
                version = "1.7.10-10.13.2.1291"
            }
        """.trimIndent())
        assertEquals(sourceCoordinate, ProjectInspector.inspect(source).resolve())
        assertFailsWith<IllegalArgumentException> { ProjectInspector.inspect(source).resolve(targetCoordinate) }
    }

    @Test fun commentStringNestedOrWrongForgeEvidenceCannotInventAWrongSource() {
        val source = temp.resolve("not-exact").createDirectories()
        source.resolve("build.gradle").writeText("""
            apply plugin: 'net.minecraftforge.gradle.forge'
            version = '1.7.10-10.13.2.1291'
            minecraft {
                version = "1.8.9-11.15.1.2318-1.7.10"
                nested { version = "1.7.10-10.13.2.1291" }
                description "version = '1.8.9-11.15.1.2318-1.8.9'"
            }
        """.trimIndent())
        val facts = ProjectInspector.inspect(source).modules.single()
        assertEquals(setOf("forge"), facts.loaders)
        assertEquals(emptySet(), facts.minecraftVersions)
    }

    @Test fun noGradleInputStillHasForgeEvidenceButRequiresExplicitVersion() {
        val source = temp.resolve("source-only")
        val java = source.resolve("src/main/java/Demo.java")
        java.parent.createDirectories()
        java.writeText("import cpw.mods.fml.common.Mod; @Mod(modid = \"demo\") class Demo {}")
        val detection = ProjectInspector.inspect(source)
        assertEquals(sourceCoordinate, detection.resolve(sourceCoordinate))
        assertFailsWith<IllegalArgumentException> { detection.resolve() }
        assertFailsWith<IllegalArgumentException> { detection.resolve(PlatformCoordinate.parse("neoforge@1.21.1")) }
    }

    @Test fun selectsTheLiteralForgeSdkOverAnOlderResourceVersionProperty() {
        val source = temp.resolve("prepared-target").createDirectories()
        source.resolve("gradle.properties").writeText("minecraft_version=1.7.10\n")
        source.resolve("build.gradle").writeText("""
            apply plugin: 'net.minecraftforge.gradle.forge'
            minecraft {
                version = '1.8.9-11.15.1.2318-1.8.9'
                mappings = 'stable_22'
            }
        """.trimIndent())
        assertEquals(targetCoordinate, ProjectInspector.inspect(source).resolve())
    }

    @Test fun plannedLegacyRouteNeverProducesAnOutputUntilImplemented() {
        val source = temp.resolve("legacy").createDirectories()
        source.resolve("build.gradle").writeText("apply plugin: 'forge'\nminecraft { version = '1.7.10-10.13.4.1614' }\n")
        val plan = MigrationRoutes.planner.plan(sourceCoordinate, targetCoordinate)
        assertEquals(RouteStatus.PLANNED, plan.steps.single().status)
        assertEquals(8, PlatformProfiles.get(targetCoordinate).javaRelease)
        val out = temp.resolve("must-not-exist")
        assertFailsWith<UsageError> {
            PortCommand().parse(listOf("--src", "$source", "--out", "$out", "--from", "$sourceCoordinate",
                "--to", "$targetCoordinate", "--experimental"))
        }
        assertFalse(out.exists())
    }
}

package com.modporter.rules.neoforge262to2612

import com.modporter.platforms.PlatformProfiles
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class Neo262To2612BuildPassTest {

    private fun context(): MigrationContext {
        val route = requireNotNull(MigrationRoutes.get("neoforge-26.2-to-neoforge-26.1.2"))
        return MigrationContext(
            route = route,
            source = PlatformProfiles.get(route.source),
            target = PlatformProfiles.get(route.target),
        )
    }

    @Test
    fun groovyBuildScriptScopesRewritesStrictlyToNeoForgeAndPluginsBlocks(@TempDir dir: Path) {
        val build = dir.resolve("build.gradle")
        val before = """
            // id 'net.neoforged.moddev' version '2.0.151'
            /* neoForge { version = '26.2.0.95' } */
            plugins {
                // id 'net.neoforged.moddev' version '2.0.152'
                id 'net.neoforged.moddev' version '2.0.151'
            }

            version = '26.2.7'
            ext.other_version = '26.2.9'
            // version = '26.2.88'
            println("version = '26.2.1'")
            println("neoForge { version = '26.2.0.95' }")
            println("id 'net.neoforged.moddev' version '2.0.151'")
            println("unbalanced brace { inside string")

            neoForge {
                // version = '26.2.88'
                /* version = '26.2.89' */
                println("version = '26.2.1'")
                def version = '26.2.2'
                other.version = '26.2.3'
                if (version == '26.2.4') {
                    println("match")
                }
                runs {
                    client {
                        version = '26.2.3'
                    }
                }
                mods {
                    example {
                        version = '26.2.4'
                    }
                }
                version = '26.2.0.95'
            }
        """.trimIndent() + "\n"
        build.writeText(before)

        val res = Neo262To2612BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val after = build.readText()

        // Positive rewrites applied strictly to real declarations
        assertTrue(after.contains("    id 'net.neoforged.moddev' version '2.0.148'\n"), after)
        assertTrue(after.contains("    version = '26.1.2.126'\n}"), after)

        // All non-NeoForge declarations, comments, strings, nested blocks, and expressions remain byte-identical
        assertTrue(after.contains("// id 'net.neoforged.moddev' version '2.0.151'"), after)
        assertTrue(after.contains("/* neoForge { version = '26.2.0.95' } */"), after)
        assertTrue(after.contains("// id 'net.neoforged.moddev' version '2.0.152'"), after)
        assertTrue(after.contains("version = '26.2.7'"), after)
        assertTrue(after.contains("ext.other_version = '26.2.9'"), after)
        assertTrue(after.contains("// version = '26.2.88'"), after)
        assertTrue(after.contains("/* version = '26.2.89' */"), after)
        assertTrue(after.contains("println(\"version = '26.2.1'\")"), after)
        assertTrue(after.contains("println(\"neoForge { version = '26.2.0.95' }\")"), after)
        assertTrue(after.contains("println(\"id 'net.neoforged.moddev' version '2.0.151'\")"), after)
        assertTrue(after.contains("def version = '26.2.2'"), after)
        assertTrue(after.contains("other.version = '26.2.3'"), after)
        assertTrue(after.contains("if (version == '26.2.4')"), after)
        assertTrue(after.contains("client {\n            version = '26.2.3'"), after)
        assertTrue(after.contains("example {\n            version = '26.2.4'"), after)
    }

    @Test
    fun groovySingleLineAndQualifiedNeoForgeVersionRewrittenWhileAmbiguousUntouched(@TempDir dir: Path) {
        val build = dir.resolve("build.gradle")
        build.writeText(
            """
            neoForge { version = "26.2.0.95" }
            neoForge.version = '26.2.0.95'
            other.neoForge.version = '26.2.0.95'
            neoForge { version = neo_version_expr }
            neoForge { version = '26.2.0' + suffix }
            neoForge { version = '26.20.0.1' }
            neoForge { version = "${'$'}{neo_version}" }
            """.trimIndent() + "\n"
        )

        val res = Neo262To2612BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val after = build.readText()

        assertTrue(after.contains("neoForge { version = \"26.1.2.126\" }"), after)
        assertTrue(after.contains("\nneoForge.version = '26.1.2.126'\n"), after)
        assertTrue(after.contains("other.neoForge.version = '26.2.0.95'"), after)
        assertTrue(after.contains("neoForge { version = neo_version_expr }"), after)
        assertTrue(after.contains("neoForge { version = '26.2.0' + suffix }"), after)
        assertTrue(after.contains("neoForge { version = '26.20.0.1' }"), after)
        assertTrue(after.contains("neoForge { version = \"\${neo_version}\" }"), after)
    }

    @Test
    fun kotlinDslBuildScriptScopesRewritesStrictlyAndPreservesNestedCommentsAndModVersion(@TempDir dir: Path) {
        val build = dir.resolve("build.gradle.kts")
        build.writeText(
            """
            /* outer /* nested neoForge { version = "26.2.0.95" } */ comment */
            plugins {
                id("net.neoforged.moddev") version "2.0.151"
                // id("net.neoforged.moddev") version "2.0.152"
            }

            version = "26.2.7"
            val otherVersion = "26.2.9"
            println("version = \"26.2.1\"")
            val raw = ${"\"\"\""}
                neoForge {
                    version = "26.2.0.95"
                }
            ${"\"\"\""}

            neoForge {
                version = "26.2.0.95"
                runs {
                    create("client") {
                        version = "26.2.3"
                    }
                }
            }
            """.trimIndent() + "\n"
        )
        val settings = dir.resolve("settings.gradle.kts")
        settings.writeText(
            """
            pluginManagement {
                plugins {
                    id("net.neoforged.moddev.repositories").version("2.0.151")
                }
            }
            """.trimIndent() + "\n"
        )
        val setStyle = dir.resolve("extra.gradle.kts")
        setStyle.writeText(
            """
            neoForge {
                version.set("26.2.0.95")
            }
            neoForge.version.set("26.2.0.95")
            """.trimIndent() + "\n"
        )

        val res = Neo262To2612BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)

        val afterBuild = build.readText()
        assertTrue(afterBuild.contains("id(\"net.neoforged.moddev\") version \"2.0.148\""), afterBuild)
        assertTrue(afterBuild.contains("// id(\"net.neoforged.moddev\") version \"2.0.152\""), afterBuild)
        assertTrue(afterBuild.contains("/* outer /* nested neoForge { version = \"26.2.0.95\" } */ comment */"), afterBuild)
        assertTrue(afterBuild.contains("\nversion = \"26.2.7\"\n"), afterBuild)
        assertTrue(afterBuild.contains("val otherVersion = \"26.2.9\""), afterBuild)
        assertTrue(afterBuild.contains("println(\"version = \\\"26.2.1\\\"\")"), afterBuild)
        assertTrue(afterBuild.contains("val raw = \"\"\"\n    neoForge {\n        version = \"26.2.0.95\"\n    }\n\"\"\""), afterBuild)
        assertTrue(afterBuild.contains("neoForge {\n    version = \"26.1.2.126\"\n    runs {"), afterBuild)
        assertTrue(afterBuild.contains("create(\"client\") {\n            version = \"26.2.3\""), afterBuild)

        val afterSettings = settings.readText()
        assertTrue(afterSettings.contains("id(\"net.neoforged.moddev.repositories\").version(\"2.0.148\")"), afterSettings)

        val afterSetStyle = setStyle.readText()
        assertTrue(afterSetStyle.contains("    version.set(\"26.1.2.126\")"), afterSetStyle)
        assertTrue(afterSetStyle.contains("neoForge.version.set(\"26.1.2.126\")"), afterSetStyle)
    }

    @Test
    fun versionSegmentBoundariesDoNotRewrite2620Or1262AcrossPropertiesCatalogAndModsToml(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("version = '26.2.7'\n")
        val props = dir.resolve("gradle.properties")
        val propsBefore = """
            minecraft_version=26.20
            minecraft_version_range=[26.20,)
            minecraft_dependency=[26.1.2,26.2)
            neo_version=26.20.0.1
            neo_version_range=[126.2,)
            neoforge_dependency=[26.20.0.1,)
        """.trimIndent() + "\n"
        props.writeText(propsBefore)

        val catalog = dir.resolve("gradle").createDirectories().resolve("libs.versions.toml")
        val catalogBefore = """
            [versions]
            minecraft = "26.20"
            neoforge = "26.20.0.1"
            mc = "126.2"
            [libraries]
            minecraft = "26.2"
        """.trimIndent() + "\n"
        catalog.writeText(catalogBefore)

        val toml = dir.resolve("src/main/resources/META-INF").createDirectories().resolve("neoforge.mods.toml")
        val tomlBefore = """
            [[dependencies.example]]
                modId="minecraft"
                versionRange="[26.20,)"
            [[dependencies.example]]
                modId="neoforge"
                versionRange="[126.2,)"
            [[dependencies.example]]
                modId="minecraft"
                versionRange="[26.1.2,26.2)"
        """.trimIndent() + "\n"
        toml.writeText(tomlBefore)

        val res = Neo262To2612BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertEquals(0, res.changes.size, "Unexpected changes: ${res.changes}")
        assertEquals("version = '26.2.7'\n", dir.resolve("build.gradle").readText())
        assertEquals(propsBefore, props.readText())
        assertEquals(catalogBefore, catalog.readText())
        assertEquals(tomlBefore, toml.readText())
    }
}

package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189GradleBuild
import com.modporter.rules.legacy.RfWindmillFixturePackaging
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Forge1710To189GradleBuildTest {
    private val old = """
        buildscript {
            repositories {
                maven {
                    url = "http://files.minecraftforge.net/maven"
                }
            }
            dependencies {
                classpath 'net.minecraftforge.gradle:ForgeGradle:1.2-SNAPSHOT'
            }
        }
        apply plugin: 'forge'
        version = '1.7.10-0.7c'
        minecraft {
            version = '1.7.10-10.13.2.1291'
            runDir = 'eclipse'
        }
        processResources { inputs.property "version", project.version }
    """.trimIndent()

    @Test fun changesOnlyFourAuthoredSdkStatementsAndHandlesCrlf() {
        val result = Forge1710To189GradleBuild.rewrite(old)
        assertNull(result.unsupported)
        assertEquals(4, result.edits.size)
        assertTrue("ForgeGradle:${Forge1710To189GradleBuild.forgeGradleVersion}" in result.source)
        assertTrue("version = '${Forge1710To189GradleBuild.forgeVersion}'" in result.source)
        assertTrue("mappings = 'stable_22'" in result.source)
        assertTrue("apply plugin: 'net.minecraftforge.gradle.forge'" in result.source)
        assertTrue("targetCompatibility = '1.8'" in result.source)
        assertTrue("version = '1.7.10-0.7c'" in result.source)
        assertTrue("processResources { inputs.property \"version\", project.version }" in result.source)
        assertEquals(emptyList(), Forge1710To189GradleBuild.rewrite(result.source).edits)
        val crlf = Forge1710To189GradleBuild.rewrite(old.replace("\n", "\r\n"))
        assertNull(crlf.unsupported)
        assertEquals(result.source.replace("\n", "\r\n"), crlf.source)
    }

    @Test fun separatesTheExactLegacyOutputAliasWithoutSuppressingOtherPackaging() {
        val alias = "\nsourceSets {\n    main { output.resourcesDir = output.classesDir }\n}"
        val result = Forge1710To189GradleBuild.rewrite(old + alias)
        assertNull(result.unsupported)
        assertEquals(5, result.edits.size)
        assertTrue("output.resourcesDir" !in result.source)
        assertTrue("processResources { inputs.property \"version\", project.version }" in result.source)
        assertEquals(emptyList(), Forge1710To189GradleBuild.rewrite(result.source).edits)
        val extended = old + alias.replace("main {", "main { srcDir 'custom';")
        assertNotNull(Forge1710To189GradleBuild.rewrite(extended).unsupported)
    }

    @Test fun emitsTheRfApiOutputAndLicenseOnceWithoutGuessingCustomJarLayout() {
        val source = Forge1710To189GradleBuild.rewrite(old).source
        val packed = RfWindmillFixturePackaging.rfApiOutput(source)
        assertTrue("from(sourceSets.api.output)" in packed)
        assertTrue("from(\"src/api/java/buildcraft/LICENSE\")" in packed)
        assertEquals(packed, RfWindmillFixturePackaging.rfApiOutput(packed))
        assertFailsWith<IllegalArgumentException> {
            RfWindmillFixturePackaging.rfApiOutput(source + "\njar { from(custom) }")
        }
    }

    @Test fun resolvesStaticGradlePropertiesAndAnUnmodifiedLocalConstant() {
        val properties = "game_release = 1.7.10\nsdk_release = 10.13.4.1492-1.7.10"
        val basedOnProperties = old.replace("'1.7.10-10.13.2.1291'", "\"${ '$' }{game_release}-${ '$' }{sdk_release}\"")
        val result = Forge1710To189GradleBuild.rewrite(basedOnProperties, properties)
        assertNull(result.unsupported)
        assertTrue("version = '${Forge1710To189GradleBuild.forgeVersion}'" in result.source)
        assertNotNull(Forge1710To189GradleBuild.rewrite(basedOnProperties, "$properties\nsdk_release=dynamic").unsupported)

        val local = old.replace("minecraft {", "def platformRelease = '1.7.10-10.13.2.1232'\nminecraft {")
            .replace("    version = '1.7.10-10.13.2.1291'", "    version = \"${ '$' }{platformRelease}\"")
        assertNull(Forge1710To189GradleBuild.rewrite(local).unsupported)
        val overwritten = local.replace("minecraft {", "platformRelease = computeSdk()\nminecraft {")
        assertNotNull(Forge1710To189GradleBuild.rewrite(overwritten).unsupported)
    }

    @Test fun resolvesAStaticPropertiesReaderAndKeepsOtherBuildDeclarations() {
        val source = old.replace("minecraft {", """
            ext.settingsFile = file "gradle.properties"
            settingsFile.withReader {
                def values = new Properties()
                values.load(it)
                ext.coordinates = new ConfigSlurper().parse values
            }
            minecraft {
        """.trimIndent()).replace(
            "    version = '1.7.10-10.13.2.1291'",
            "    version = \"${ '$' }{coordinates.game.release}-${ '$' }{coordinates.game.forge}-${ '$' }{coordinates.game.release}\""
        )
        val properties = "game.release=1.7.10\ngame.forge=10.13.4.1614"
        val result = Forge1710To189GradleBuild.rewrite(source, properties)
        assertNull(result.unsupported)
        assertTrue("version = '${Forge1710To189GradleBuild.forgeVersion}'" in result.source)
        assertTrue("ext.coordinates = new ConfigSlurper().parse values" in result.source)
        val otherFile = source.replace("gradle.properties", "site.properties")
        assertNotNull(Forge1710To189GradleBuild.rewrite(otherFile, properties).unsupported)
    }

    @Test fun upgradesAnExplicitLegacyJavaPairWithoutAddingDuplicateSettings() {
        val source = old.replace("minecraft {", "sourceCompatibility = '1.6'\ntargetCompatibility = \"1.7\"\nminecraft {")
        val result = Forge1710To189GradleBuild.rewrite(source)
        assertNull(result.unsupported)
        assertEquals(1, Regex("sourceCompatibility").findAll(result.source).count())
        assertEquals(1, Regex("targetCompatibility").findAll(result.source).count())
        assertTrue("sourceCompatibility = '1.8'" in result.source)
        assertTrue("targetCompatibility = '1.8'" in result.source)
        assertTrue(Forge1710To189GradleBuild.rewrite(result.source).edits.isEmpty())
    }

    @Test fun removesTheObsoleteManagedAssetDirectoryAndKeepsAnExplicitRunDirectory() {
        val source = old.replace("    runDir = 'eclipse'", "    assetDir = 'eclipse/assets'\n    runDir = 'sandbox'")
        val result = Forge1710To189GradleBuild.rewrite(source)
        assertNull(result.unsupported)
        assertTrue("assetDir" !in result.source)
        assertTrue("runDir = 'sandbox'" in result.source)
        assertNotNull(Forge1710To189GradleBuild.rewrite(source + "\nprintln(minecraft.assetDir)").unsupported)
        assertNotNull(Forge1710To189GradleBuild.rewrite(source.replace("'eclipse/assets'", "customAssets()")).unsupported)
    }

    @Test fun aCommentOrAmbiguousBuildIsNotAuthorizationToReplaceIt() {
        listOf(
            old.replace("    version = '1.7.10-10.13.2.1291'", "    // version = '1.7.10-10.13.2.1291'"),
            old.replace("apply plugin: 'forge'", "// apply plugin: 'forge'"),
            old.replace("    runDir = 'eclipse'", "    mappings = 'custom'"),
            "sourceCompatibility = 7\n$old"
        ).forEach {
            val refusal = Forge1710To189GradleBuild.rewrite(it)
            assertNotNull(refusal.unsupported)
            assertEquals(it, refusal.source)
            assertTrue(refusal.edits.isEmpty())
        }
    }
}

package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189GradleBuild
import com.modporter.rules.legacy.Forge1710To189GradleBuildPass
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
        val packed = Forge1710To189GradleBuildPass.rfApiOutput(source)
        assertTrue("from(sourceSets.api.output)" in packed)
        assertTrue("from(\"src/api/java/buildcraft/LICENSE\")" in packed)
        assertEquals(packed, Forge1710To189GradleBuildPass.rfApiOutput(packed))
        assertFailsWith<IllegalArgumentException> {
            Forge1710To189GradleBuildPass.rfApiOutput(source + "\njar { from(custom) }")
        }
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

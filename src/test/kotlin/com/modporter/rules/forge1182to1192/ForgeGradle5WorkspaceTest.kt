package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.PassResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeGradle5WorkspaceTest {
    @TempDir lateinit var root: Path
    private val core = """
        buildscript {
            repositories {
                maven { url = 'https://maven.minecraftforge.net' }
                mavenCentral()
            }
            dependencies {
                classpath 'net.minecraftforge.gradle:ForgeGradle:5.1.77'
            }
        }
        apply plugin: 'net.minecraftforge.gradle'
        version = '1.18.2'
        group = 'example.pack'
        archivesBaseName = 'Wheel'
        java.toolchain.languageVersion = JavaLanguageVersion.of(17)
        minecraft {
            mappings channel: 'official', version: '1.18.2'
        }
        repositories {
            mavenCentral()
        }
        dependencies {
            // minecraft 'net.minecraftforge:forge:1.18.2-40.0.36'
            minecraft "net.minecraftforge:forge:1.18.2-40.3.0" // old 1.18.2
        }
        jar.finalizedBy('reobfJar')
    """.trimIndent() + "\n"

    private val recipe = core.replace("minecraft \"net.minecraftforge",
        "compileOnly fg.deobf('mezz.jei:jei-1.18.2:9.7.0.195')\n" +
        "    runtimeOnly fg.deobf('mezz.jei:jei-1.18.2:9.7.0.195')\n    minecraft \"net.minecraftforge")


    private fun reject(data: String, layout: Boolean = false) {
        assertThrows(IllegalArgumentException::class.java, { ForgeGradle5Model.plan(data, layout) }, data)
    }

    @Test fun updatesOnlyRolesAndLeavesTheArtifactVersionAlone() {
        val data = core.replace("Wheel", "Wheel-1.18.2").replace("\n", "\r\n")
        val plan = ForgeGradle5Model.plan(data, false)
        assertEquals(data, plan.before())
        assertEquals(data.replace("Wheel-1.18.2", "Wheel-1.19.2")
            .replace("version: '1.18.2'", "version: '1.19.2'")
            .replace("1.18.2-40.3.0", "1.19.2-43.5.0"), plan.after())
        assertEquals(setOf("forge-gradle", "userdev-40.3.0", "userdev-43.5.0"), plan.roles())
        reject(plan.after())
    }

    @Test fun pinsThePluginAndDistinguishesPublishedUserdevRevisions() {
        val data = core.replace("5.1.77", "5.1.+").replace("40.3.0", "40.0.36")
        val plan = ForgeGradle5Model.plan(data, false)
        assertTrue(plan.after().contains("ForgeGradle:5.1.77"))
        assertTrue(plan.after().contains("forge:1.19.2-43.5.0"))
        assertTrue("userdev-40.0.36" in plan.roles())
        assertFalse("userdev-40.3.0" in plan.roles())
        reject(core.replace("40.3.0", "40.0.37"))
        reject(data.replace("5.1.+", "5.+"))
    }

    @Test fun keepsRuntimeAndCompileOnlySeparateIncludingTheRequiredConfigMod() {
        val plan = ForgeGradle5Model.plan(recipe, false)
        assertEquals(listOf(
            "compileOnly fg.deobf('mezz.jei:jei-1.19.2-common-api:11.81.0.1103')",
            "compileOnly fg.deobf('mezz.jei:jei-1.19.2-forge-api:11.81.0.1103')",
            "runtimeOnly fg.deobf('mezz.jei:jei-1.19.2-forge:11.81.0.1103')",
            "runtimeOnly fg.deobf('net.mezzdev.config:mezz_config-1.19.2-forge:0.7.1')"
        ), plan.after().lines().filter { "fg.deobf" in it }.map { it.trim() })
        assertFalse("modporterLegacyJeiRepo" in plan.after())
        assertFalse("legacy-layout" in plan.roles())
        reject(recipe.replace("runtimeOnly", "implementation"))
        reject(recipe.replace("9.7.0.195", "9.7.+"))
        reject(recipe.lines().filterNot { "runtimeOnly" in it }.joinToString("\n"))
    }

    @Test fun injectsOnlyThePinnedDevelopmentDependencyForAReviewedLayout() {
        val plan = ForgeGradle5Model.plan(recipe, true)
        assertTrue("legacy-layout" in plan.roles())
        assertTrue("implementation fg.deobf('com.modporter.compat:forge1192-legacy-jei-layout:0.1.0')" in plan.after())
        assertTrue("modporterLegacyJeiRepo" in plan.after())
        assertTrue(ForgeBuildSupply.LAYOUT in plan.after())
        assertFalse("zipTree" in plan.after())
        reject(core, true)
    }

    @Test fun acceptsOnlyCompleteProcessorRolesAndPreservesTheProcessor() {
        val scripts = "com.blamejared.crafttweaker:CraftTweaker-forge-1.18.2:9.1.140"
        val docs = "com.blamejared.crafttweaker:Crafttweaker_Annotation_Processors-1.18.2:2.0.0.99"
        val start = core.substringBeforeLast("}\njar.finalizedBy(")
        val data = start + """
            implementation fg.deobf('$scripts')
            annotationProcessor '$scripts'
            annotationProcessor '$docs'
            annotationProcessor 'org.reflections:reflections:0.9.10'
            annotationProcessor 'com.google.code.gson:gson:2.8.6'
            }
            compileJava {
                options.compilerArgs << "-Acrafttweaker.processor.document.output_directory=${'$'}{file('docsOut')}"
            }
            jar.finalizedBy('reobfJar')
        """.trimIndent()
        val plan = ForgeGradle5Model.plan(data, false)
        assertTrue(plan.after().contains("annotationProcessor '$docs'"))
        assertEquals(2, plan.after().lines().count { "CraftTweaker-forge-1.19.2:10.1.56" in it })
        reject(data.replace("gson:2.8.6", "gson:2.+"))
        reject(data.replace("annotationProcessor '$scripts'", ""))
        reject(data.replace("annotationProcessor '$docs'", ""))
    }

    @Test fun refusesDynamicOrUnattributedBuildOwners() {
        listOf(
            core + "afterEvaluate {\n}\n",
            core + "apply from: 'patch.gradle'\n",
            core + "/* no end",
            core + "/* leading */ println('about')\n",
            core + "version = 'duplicate'\n",
            core.replace("official", "parchment"),
            core.replace("official", "/official/"),
            core.replace("official", "\\u006ffficial"),
            core.replace("java.toolchain", "custom.toolchain"),
            core.replace("of(17)", "of(8)"),
            core.replace("forge:1.18.2-40.3.0", "forge:${'$'}{sourceVersion}"),
            core.replace("Wheel", "1.18.2-Wheel"),
            core.replace("jar.finalizedBy('reobfJar')", ""),
            core.replace("jar.finalizedBy", "jar.finalizedBy('reobfJar'); jar.finalizedBy"),
            core.replace("buildscript {", "custom {\nbuildscript {") + "}"
        ).forEach { reject(it) }
    }

    @Test fun refusesMalformedEvidenceAndNeverOverwritesAfterAPrecedingFailure() {
        val file = Files.writeString(root.resolve("build.gradle"), core)
        val pass = ForgeGradle5Workspace("invalid", false)
        for (result in listOf(pass.preflight.analyze(root), pass.preflight.apply(root), pass.apply(root))) {
            assertEquals("forge-official-gradle-five-workspace", result.refusals.single().ruleId)
            assertTrue(result.changes.isEmpty())
        }
        val stopped = pass.apply(root, listOf(PassResult("source", emptyList(), errors = listOf("stop"))))
        assertTrue(stopped.changes.isEmpty())
        assertTrue(stopped.refusals.isEmpty())
        assertTrue(stopped.notes.single().toString().contains("preceding"))
        val missing = ForgeGradle5Workspace("invalid", true).apply(root)
        assertTrue(missing.refusals.single().toString().contains("layout"))
        assertEquals(core, Files.readString(file))
    }
}

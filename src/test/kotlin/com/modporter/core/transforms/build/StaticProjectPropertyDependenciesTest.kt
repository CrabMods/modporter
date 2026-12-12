package com.modporter.core.transforms.build

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class StaticProjectPropertyDependenciesTest {
    @TempDir lateinit var project: Path

    @Test fun `H1 reports an unverified artifact placeholder without replacing its scope`() {
        val build=project.resolve("build.gradle")
        val declaration="implementation fg.deobf(\"fixture.lib:widget-\${project.owned_project}:\${project.selected_file}\")"
        val text="plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }\n"+
            "dependencies {\n"+
            "   minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'\n"+
            "   $declaration\n"+
            "}\n"
        build.writeText(text)
        project.resolve("gradle.properties").writeText("owned_project=17\nselected_file=42\n")
        project.resolve("src/main/java").createDirectories()

        val dry=BuildSystemPass(offlineMode=true).analyze(project)
        val notes=dry.notes.map { it.text }.filter { StaticProjectPropertyDependencies.RULE_ID in it }
        assertEquals(1,notes.size)
        assertTrue(notes.single().contains("build.gradle:4"))
        assertTrue(notes.single().contains("implementation"))
        assertTrue(notes.single().contains("same configuration"))
        assertTrue(notes.single().contains("owned_project"))
        assertTrue(!notes.single().contains("fixture.lib"))
        assertEquals(text,build.readText())
        assertTrue(dry.errors.none { StaticProjectPropertyDependencies.RULE_ID in it })
        val active=BuildSystemPass(offlineMode=true).apply(project)
        assertEquals(notes,active.notes.map { it.text }.filter { StaticProjectPropertyDependencies.RULE_ID in it })
        assertTrue(build.readText().contains("implementation \"fixture.lib:widget-\${project.owned_project}:\${project.selected_file}\""))
    }

    @Test fun `neutral templated Maven runtime library remains active and diagnostics are not failures`() {
        val build=project.resolve("build.gradle")
        val authored="runtimeOnly(\"generic.jvm:utility-\${project.configuration_name}:1.0\")"
        val text="plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }\n"+
            "dependencies {\n"+
            "  minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'\n"+
            "  $authored\n"+
            "}\n"
        build.writeText(text)
        project.resolve("gradle.properties").writeText("configuration_name=any\n")
        val result=BuildSystemPass(offlineMode=true).apply(project)
        assertTrue(result.errors.none { StaticProjectPropertyDependencies.RULE_ID in it })
        assertTrue(result.notes.single { StaticProjectPropertyDependencies.RULE_ID in it.text }.text.contains("runtimeOnly"))
        assertTrue(build.readText().contains(authored))
    }

    @Test fun `missing optional local properties do not block an otherwise valid declaration`() {
        val build=project.resolve("build.gradle")
        val authored="implementation \"fixture.lib:widget-\${project.optional_id}:1.0\""
        build.writeText("plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }\n"+
            "dependencies {\n"+
            "  minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'\n"+
            "  $authored\n"+
            "}\n")
        val result=BuildSystemPass(offlineMode=true).analyze(project)
        assertTrue(result.errors.none { StaticProjectPropertyDependencies.RULE_ID in it })
        val note=result.notes.single { StaticProjectPropertyDependencies.RULE_ID in it.text }
        assertTrue(note.text.contains("literal is missing"))
        assertTrue(note.text.contains("optional_id"))
        assertTrue(build.readText().contains(authored))
    }

    @Test fun `plain and version-only syntax is not refused by the artifact identity rule`() {
        val build=project.resolve("build.gradle")
        build.writeText("plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }\n"+
            "dependencies {\n"+
            "  minecraft 'net.minecraftforge:forge:1.20.1-47.2.0'\n"+
            "  implementation 'fixture.lib:widget:1.0'\n"+
            "  runtimeOnly(\"fixture.lib:other:\${project.selected_file}\")\n"+
            "}\n")
        project.resolve("gradle.properties").writeText("selected_file=42\n")
        assertTrue(BuildSystemPass(offlineMode=true).analyze(project).notes.none {
            StaticProjectPropertyDependencies.RULE_ID in it.text
        })
    }
}

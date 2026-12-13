package com.modporter.rules.backport

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192MetadataTest {
    @TempDir lateinit var project: Path
    private val resources get() = project.resolve("src/main/resources")
    private val toml get() = resources.resolve("META-INF/mods.toml")
    private val pack get() = resources.resolve("pack.mcmeta")
    private val oldToml = """
        modLoader = "javafml"
        loaderVersion = "[46,)"
        license = "MIT License"
        [[mods]]
        modId = "example"
        description = '''
        [[dependencies.example]]
        modId = "minecraft"
        versionRange = "[1.20, 1.21)"
        '''
        [[dependencies.example]]
        modId = "forge"
        versionRange = "[46,)"
        [[dependencies.example]]
        modId = "minecraft"
        versionRange = "[1.20, 1.21)"
        [[dependencies.example]]
        modId = "jei"
        versionRange = "[15,)"
    """.trimIndent().replace("\n", "\r\n")
    private val oldPack = """{"pack":{"description":{"text":"Actual bundle"},"pack_format":15}}"""

    private fun input(packText: String = oldPack, tomlText: String = oldToml) {
        toml.parent.createDirectories()
        toml.writeText(tomlText)
        pack.writeText(packText)
    }

    @Test fun `backports only owning native TOML declarations and distinct resource and data formats`() {
        input()
        val dry = Forge1192Metadata.analyze(project)
        assertTrue(dry.errors.isEmpty(), dry.errors.toString())
        assertEquals(4, dry.changes.size)
        assertEquals(oldToml, toml.readText())
        assertEquals(oldPack, pack.readText())
        assertEquals(dry, Forge1192Metadata.apply(project))
        val replaced = oldToml.replace("[46,)", "[43,)")
        val last = replaced.lastIndexOf("[1.20, 1.21)")
        val expected = replaced.replaceRange(last, last + "[1.20, 1.21)".length, "[1.19.2]")
        assertEquals(expected, toml.readText())
        val result = Json.parseToJsonElement(pack.readText()).jsonObject.getValue("pack").jsonObject
        assertEquals(9, result.getValue("pack_format").jsonPrimitive.int)
        assertEquals(9, result.getValue("forge:resource_pack_format").jsonPrimitive.int)
        assertEquals(10, result.getValue("forge:data_pack_format").jsonPrimitive.int)
        assertEquals("Actual bundle", result.getValue("description").jsonObject.getValue("text").jsonPrimitive.content)
        val second = Forge1192Metadata.apply(project)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }

    @Test fun `rejects unsupported mixed or duplicate declarations without writing either file`() {
        val bad = listOf(oldPack.replace("15", "12"), oldPack.replace("15", "15,\"pack_format\":15"),
            oldPack.replace("15", "15,\"supported_formats\":[15,18]"))
        for (invalid in bad) {
            input(invalid)
            val result = Forge1192Metadata.apply(project)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(oldToml, toml.readText())
            assertEquals(invalid, pack.readText())
        }
    }

    private fun logoTemplate(image: String) = """
        modLoader="javafml"
        loaderVersion="${'$'}{loader_version_range}"
        license="MIT"
        [[mods]]
        modId="${'$'}{mod_id}"
        logoFile="$image"
        description='''${'$'}{mod_description}'''
        [[dependencies.${'$'}{mod_id}]]
        modId="forge"
        mandatory=true
        versionRange="${'$'}{forge_version_range}"
    """.trimIndent()

    private fun copying(image: String) = """
        // The MDK configures ProcessResources for native metadata.
        sourceSets.main.resources { srcDir 'src/generated/resources' }
        tasks.named('processResources', ProcessResources).configure {
            var replaceProperties = [
                    mod_id: mod_id, mod_description: mod_description,
                    loader_version_range: loader_version_range, forge_version_range: forge_version_range,
            ]
            inputs.properties replaceProperties
            filesMatching(['META-INF/mods.toml', 'pack.mcmeta']) {
                expand replaceProperties + [project: project]
            }
            from(project.projectDir) {
                include '$image'
            }
        }
    """.trimIndent()

    private fun prepare(image: String, text: String = copying(image)) {
        input(tomlText = logoTemplate(image))
        project.resolve("gradle.properties").writeText(
            "mod_id=sample\nmod_description=Example\nloader_version_range=[47,)\nforge_version_range=[47,)\n")
        project.resolve("build.gradle").writeText(text)
    }

    private fun held() {
        val raw = listOf(toml, pack, project.resolve("build.gradle"), project.resolve("gradle.properties"))
            .associateWith { it.readText() }
        val preview = Forge1192Metadata.analyze(project)
        assertTrue(preview.errors.any { "Unproved MDK" in it }, preview.toString())
        assertTrue(preview.changes.isEmpty())
        assertEquals(preview, Forge1192Metadata.apply(project))
        assertEquals(raw, raw.mapValues { it.key.readText() })
    }

    @Test fun retainsDisjointRootCopyAndAllTemplateFields() {
        for (image in listOf("Badge_82.png", "quartz-mark.png")) {
            val task = copying(image).replace("\n", "\r\n")
            prepare(image, task)
            val asset = project.resolve(image)
            asset.writeText("Uninterpreted resource bytes")
            val preview = Forge1192Metadata.analyze(project)
            assertTrue(preview.errors.isEmpty(), preview.toString())
            assertEquals(1, preview.changes.size)
            assertEquals(oldPack, pack.readText())
            assertEquals(preview, Forge1192Metadata.apply(project))
            assertEquals(logoTemplate(image), toml.readText())
            assertEquals(task, project.resolve("build.gradle").readText())
            assertEquals("Uninterpreted resource bytes", asset.readText())
            val plan = Json.parseToJsonElement(pack.readText()).jsonObject.getValue("pack").jsonObject
            assertEquals(9, plan.getValue("pack_format").jsonPrimitive.int)
            assertEquals(9, plan.getValue("forge:resource_pack_format").jsonPrimitive.int)
            assertEquals(10, plan.getValue("forge:data_pack_format").jsonPrimitive.int)
            val again = Forge1192Metadata.apply(project)
            assertTrue(again.errors.isEmpty() && again.changes.isEmpty(), again.toString())
        }
    }

    @Test fun rejectsAlteredSelectorsMappingsAndTaskScopes() {
        val image = "tile.png"
        project.resolve(image).writeText("fixture")
        val raw = copying(image)
        for (task in listOf(
            raw.replace("tile.png", "*.png"),
            raw.replace("tile.png", "../tile.png"),
            raw.replace("tile.png", "pack.mcmeta"),
            raw.replace("include 'tile.png'", "include selected"),
            raw.replace("include 'tile.png'", "include 'tile.png'\n        rename { 'pack.mcmeta' }"),
            raw.replace("include 'tile.png'", "include 'tile.png'\n        include 'extra.png'"),
            raw.replace("project.projectDir", "another"),
            raw.replace("mod_id: mod_id", "mod_id: other"),
            raw.replace("mod_description: mod_description", "mod_description: replacement"),
            raw.replace("src/generated/resources", "src/alternative"),
            raw.replace("META-INF/mods.toml", "META-INF/*"),
            raw + "\nprocessResources { filter { it } }",
            "if (enabled) {\n$raw\n}",
        )) {
            assertTrue(task != raw)
            prepare(image, task)
            held()
        }
    }

    @Test fun requiresAUniqueBoundLiteralInAnActiveModsTable() {
        val image = "attached.png"
        project.resolve(image).writeText("fixture")
        val body = logoTemplate(image)
        val declaration = "logoFile=\"$image\""
        for (invalid in listOf(
            body.replace(image, "elsewhere.png"),
            body.replace(declaration, "# $declaration"),
            body.replace(declaration, "description='''\n$declaration\n'''"),
            body.replace(declaration, "$declaration\n$declaration"),
            body.replace("[[mods]]", "[[other]]"),
            body.replace("${'$'}{mod_id}\"", "another\""),
        )) {
            assertTrue(invalid != body)
            prepare(image)
            toml.writeText(invalid)
            held()
        }
    }

    @Test fun requiresAnUnlinkedRootAndNoDestinationCollisions() {
        val image = "frame.png"
        prepare(image)
        held()
        project.resolve(image).writeText("fixture")
        resources.resolve("Frame.png").writeText("competing")
        held()
    }

    @Test fun rejectsGeneratedDuplicates() {
        val image = "badge.png"
        prepare(image)
        project.resolve(image).writeText("fixture")
        project.resolve("src/generated/resources").createDirectories().resolve(image).writeText("other")
        held()
    }

    @Test fun retainsOriginalExpansionWithoutAnImageCopy() {
        val image = "optional.png"
        val simple = copying(image).substringBefore("    from(project.projectDir)") + "}"
        prepare(image, simple)
        val result = Forge1192Metadata.apply(project)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(1, result.changes.size)
        assertEquals(simple, project.resolve("build.gradle").readText())
    }

    @Test fun doesNotInferATaskBoundaryFromPartialOrRepeatedResourceDeclarations() {
        val image = "wave.png"
        project.resolve(image).writeText("fixture")
        val original = copying(image)
        val declaration = "sourceSets.main.resources { srcDir 'src/generated/resources' }"
        for (script in listOf(
            "if (enabled)\n$original",
            "configure( {\n}\n$original",
            "def values = [ {\n}\n$original",
            "sourceSets.test.resources { srcDir 'more' }\nother {\n}\n$original",
            "def sourceSets = another\n$original",
            "if (enabled) {\n$original\n}",
            "$declaration\n$original",
            original.replace(declaration, "$declaration; consume()"),
            original.replace("sourceSets.main", "sourceSets.test"),
            original.replace("srcDir 'src/generated/resources'", "srcDir customRoot"),
            original + "\ntasks.withType(ProcessResources).configureEach { filter { it } }",
        )) {
            assertTrue(original != script)
            prepare(image, script)
            held()
        }
    }
}

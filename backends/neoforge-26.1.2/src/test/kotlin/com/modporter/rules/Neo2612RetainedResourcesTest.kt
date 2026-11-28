// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RetainedResourcesTest {
    @TempDir lateinit var project: Path

    private fun put(path: Path, text: String) {
        path.parent.createDirectories()
        path.writeText(text)
    }

    @Test fun `first-hop enchantments and checked-in recipe tags survive native generated resources cleanup`() {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val pass = Neo2612ResourcesPass(context)
        val build = project.resolve("build.gradle")
        put(build, "plugins { id 'java' }\nsourceSets.main.resources.srcDir('src/generated/resources')\n")
        val generated = project.resolve("src/generated/resources")
        val retained = project.resolve("src/modporter-retained/resources")
        val enchantment = "data/example/enchantment/cladding.json"
        val input = linkedMapOf(
            enchantment to """{"supported_items":"#example:cladding/tools"}""",
            "data/example/tags/item/cladding/tools.json" to """{"values":[{"id":"#example:eligible","required":false}]}""",
            "data/example/tags/item/eligible.json" to """{"values":["minecraft:stick"]}""",
            "data/c/tags/item/milk.json" to """{"values":["minecraft:milk_bucket"]}""",
            "data/minecraft/tags/enchantment/treasure.json" to """{"values":["example:cladding"]}"""
        )
        for ((path, content) in input) put(generated.resolve(path), content)
        put(project.resolve("src/main/resources/data/example/recipe/milk.json"), """{
            "type":"minecraft:crafting_shapeless","ingredients":[{"tag":"c:milk"}],"result":{"id":"minecraft:milk_bucket"}
        }""")
        val unrelated = generated.resolve("data/example/tags/item/unrelated.json")
        put(unrelated, """{"values":["minecraft:stone"]}""")

        val preview = pass.analyze(project)
        assertTrue(preview.errors.isEmpty(), preview.errors.joinToString())
        assertFalse(retained.exists())
        for (path in listOf(enchantment, "data/example/tags/item/cladding/tools.json")) {
            val destination = retained.resolve(path)
            destination.parent.createDirectories()
            Files.move(generated.resolve(path), destination)
        }
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        for ((path, content) in input) {
            assertEquals(content, retained.resolve(path).readText())
            assertFalse(generated.resolve(path).exists())
        }
        assertTrue(unrelated.exists())
        assertContains(build.readText(), "generatedResources.file(details.path).asFile.isFile()")

        val replacement = """{"supported_items":"minecraft:iron_pickaxe"}"""
        put(generated.resolve(enchantment), replacement)
        assertTrue(pass.apply(project).changes.isEmpty())
        assertEquals(replacement, generated.resolve(enchantment).readText())
        assertEquals(input.getValue(enchantment), retained.resolve(enchantment).readText())
    }
}

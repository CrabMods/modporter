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

    @Test fun `enchantments preserved in main resources still retain generated item tags`() {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val pass = Neo2612ResourcesPass(context)
        val build = project.resolve("build.gradle")
        put(build, "plugins { id 'java' }\nsourceSets.main.resources.srcDir('src/generated/resources')\n")
        val main = project.resolve("src/main/resources")
        val generated = project.resolve("src/generated/resources")
        val retained = project.resolve("src/modporter-retained/resources")
        val mainEnchantment = """{"supported_items":"#example:enchantable/tool","primary_items":"#example:enchantable/primary_tool"}"""
        val enchantmentPath = "data/example/enchantment/destruction.json"
        val supportedTagPath = "data/example/tags/item/enchantable/tool.json"
        val primaryTagPath = "data/example/tags/item/enchantable/primary_tool.json"
        val nestedTagPath = "data/example/tags/item/base_tools.json"
        put(main.resolve(enchantmentPath), mainEnchantment)
        put(generated.resolve(supportedTagPath), """{"values":["#example:base_tools"]}""")
        put(generated.resolve(primaryTagPath), """{"values":["minecraft:stick"]}""")
        put(generated.resolve(nestedTagPath), """{"values":["minecraft:iron_pickaxe"]}""")

        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(mainEnchantment, main.resolve(enchantmentPath).readText())
        assertFalse(retained.resolve(enchantmentPath).exists())
        for (path in listOf(supportedTagPath, primaryTagPath, nestedTagPath)) {
            assertTrue(retained.resolve(path).exists(), "Expected $path in retained resources")
            assertFalse(generated.resolve(path).exists(), "Expected $path moved out of generated resources")
        }
        assertContains(build.readText(), "src/modporter-retained/resources")
    }
}

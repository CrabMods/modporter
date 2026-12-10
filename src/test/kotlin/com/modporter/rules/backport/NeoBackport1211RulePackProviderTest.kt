package com.modporter.rules.backport

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePackProvider
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NeoBackport1211RulePackProviderTest {
    @TempDir lateinit var root: Path
    private val route = requireNotNull(MigrationRoutes.get("neoforge-26.1.2-to-neoforge-1.21.1"))
    private val pack = "neoforge2612-neoforge1211"
    private val recipe = """{"type":"minecraft:crafting_shapeless","category":"misc",
        "ingredients":["minecraft:oak_planks","minecraft:stick"],"result":{"id":"minecraft:stone","count":1}}"""
    private fun context() = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target))
    private fun file(name: String, data: String): Path {
        val x = root.resolve("src/main/resources/data/example/recipe/$name.json")
        Files.createDirectories(x.parent)
        return Files.writeString(x, data)
    }

    @Test fun `real provider via route pack maps native carriers without making CLI route complete`() {
        val all = ServiceLoader.load(RulePackProvider::class.java).toList()
        assertEquals(1, all.count { it.id == pack })
        assertEquals(1, all.count { it.id == "forge1201-neoforge1211" })
        assertEquals(1, all.count { it.id == "neoforge1211-neoforge2612" })
        assertEquals(listOf(pack), route.rulePacks)
        assertFailsWith<IllegalArgumentException> {
            MigrationEngine.context(MigrationRoutes.planner.plan(route.source, route.target), allowExperimental = true)
        }
        assertFailsWith<IllegalArgumentException> {
            MigrationEngine.run(root, context(), PipelineOptions(), dryRun = true)
        }
        val reverse = RulePacks.create(pack, context(), PipelineOptions()).single()
        val source = file("neutral", recipe)
        val report = reverse.analyze(root)
        assertEquals(emptyList(), report.errors)
        assertEquals(1, report.changeCount)
        assertEquals(recipe, Files.readString(source))
        val result = reverse.apply(root)
        assertEquals(emptyList(), result.errors)
        assertEquals(1, result.changeCount)
        val actual = Files.readString(source)
        assertTrue("\"item\": \"minecraft:oak_planks\"" in actual)
        assertTrue("\"item\": \"minecraft:stick\"" in actual)
        assertTrue("\"category\": \"misc\"" in actual)
        assertTrue("\"count\": 1" in actual)
    }

    @Test fun `four native cooking recipes preserve duration experience output group and category`() {
        val serializers = listOf("smelting", "blasting", "smoking", "campfire_cooking")
        val recipeText = """{"type":"minecraft:smelting","category":"food","group":"authored",
            "ingredient":"minecraft:potato","result":{"id":"minecraft:baked_potato","count":1},
            "experience":0.35,"cookingtime":163}"""
        val files = serializers.map { serializer ->
            file(serializer, recipeText.replace("minecraft:smelting", "minecraft:" + serializer))
        }
        val before = files.associateWith(Files::readString)
        val pass = RulePacks.create(pack, context(), PipelineOptions()).single()
        val analysis = pass.analyze(root)
        assertEquals(4, analysis.changeCount)
        assertTrue(analysis.errors.isEmpty())
        assertEquals(before, files.associateWith(Files::readString))
        val output = pass.apply(root)
        assertEquals(4, output.changeCount)
        assertTrue(output.errors.isEmpty())
        val reader = com.google.gson.JsonParser::parseString
        for (file in files) {
            val expected = reader(before.getValue(file)).asJsonObject
            expected.add("ingredient", reader("""{"item":"minecraft:potato"}"""))
            assertEquals(expected, reader(Files.readString(file)))
        }
    }

    @Test fun `cooking experience retains signed zero and decimal spelling`() {
        val base = """{"type":"minecraft:smelting","category":"food","ingredient":"minecraft:potato",
            "result":{"id":"minecraft:baked_potato"},"experience":NUMBER,"cookingtime":1}"""
        val pass = RulePacks.create(pack, context(), PipelineOptions()).single()
        for (num in listOf("-0", "-0.0", "0.0000001", "1000000")) {
            val item = file("signed", base.replace("NUMBER", num))
            val report = pass.apply(root)
            assertEquals(emptyList(), report.errors)
            assertEquals(1, report.changeCount)
            val experience = com.google.gson.JsonParser.parseString(Files.readString(item)).asJsonObject.get("experience")
            assertEquals(num, experience.toString())
            assertEquals(num.toFloat().toRawBits(), experience.asFloat.toRawBits())
        }
    }

    @Test fun `unsupported cooking conditions and ambiguous defaults cannot mutate a covered neighbor`() {
        val pass = RulePacks.create(pack, context(), PipelineOptions()).single()
        val ordinary = file("ordinary", recipe)
        val data = """{"type":"minecraft:smelting","category":"food","ingredient":"minecraft:potato",
            "result":{"id":"minecraft:baked_potato"},"experience":0.35,"cookingtime":163}"""
        val variants = listOf(
            data.replace(",\"cookingtime\":163", ""),
            data.replace("\"cookingtime\":163", "\"cookingtime\":1.5"),
            data.replace("\"cookingtime\":163", "\"cookingtime\":2147483648"),
            data.replace("\"experience\":0.35", "\"experience\":-0.1"),
            data.replace("minecraft:potato", "#minecraft:planks"),
            data.replace("\"ingredient\":", "\"neoforge:conditions\":[],\"ingredient\":")
        )
        for (variant in variants) {
            val blocked = file("blocked", variant)
            val result = pass.apply(root)
            assertEquals(0, result.changeCount)
            assertTrue(result.errors.single().contains("blocked.json"))
            assertEquals(recipe, Files.readString(ordinary))
            assertEquals(variant, Files.readString(blocked))
        }
    }

    @Test fun `wrong route and unsupported neighbor do not transform files`() {
        val provider = ServiceLoader.load(RulePackProvider::class.java).single { it.id == pack }
        val up = requireNotNull(MigrationRoutes.get("neoforge-1.21.1-to-neoforge-26.1.2"))
        val wrong = MigrationContext(up, PlatformProfiles.get(up.source), PlatformProfiles.get(up.target))
        assertFailsWith<IllegalArgumentException> { RulePacks.create(pack, wrong, PipelineOptions()) }
        assertFailsWith<IllegalArgumentException> { provider.create(wrong, PipelineOptions()) }
        val input = file("neutral", recipe)
        val bad = """{"type":"example:unsupported"}"""
        val unsupported = file("unsupported", bad)
        val result = RulePacks.create(pack, context(), PipelineOptions()).single().apply(root)
        assertEquals(0, result.changeCount)
        assertTrue(result.errors.single().contains("unsupported recipe serializer"))
        assertEquals(recipe, Files.readString(input))
        assertEquals(bad, Files.readString(unsupported))
    }
    @Test fun `unproven registry keys and counts refuse with no partial write`() {
        val pass = RulePacks.create(pack, context(), PipelineOptions()).single()
        val input = file("neutral", recipe)
        val blocked = mapOf(
            recipe.replace("minecraft:oak_planks", "minecraft:iron_chain") to "ingredient:",
            recipe.replace("minecraft:stone", "example:custom") to "result:",
            recipe.replace("minecraft:stick", "#minecraft:planks") to "tag membership",
            recipe.replace("minecraft:stick", "minecraft:air") to "ingredient:",
            recipe.replace("\"count\":1", "\"count\":2") to "stack-limit"
        )
        for ((body, reason) in blocked) {
            val other = file("blocked", body)
            val result = pass.apply(root)
            assertEquals(0, result.changeCount)
            assertTrue(result.errors.single().contains(reason), result.errors.toString())
            assertEquals(recipe, Files.readString(input))
            assertEquals(body, Files.readString(other))
        }
    }
}

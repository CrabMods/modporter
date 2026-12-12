package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeDataTest {
    @TempDir lateinit var temp: Path

    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun recipe(root: Path, name: String, text: String) = root.resolve("src/main/resources/data/example/recipe/$name.json").also {
        it.parent.createDirectories(); it.writeText(text.trimIndent())
    }
    private fun read(file: Path) = Json.parseToJsonElement(file.readText()).jsonObject

    @Test fun `a leading UTF8 marker never discards recipes or alters embedded text`() {
        val root = temp.resolve("bom").createDirectories()
        val original = "\uFEFF" + """{"type":"example:diy","result":{"id":"example:clock","count":1}}"""
        val unchanged = recipe(root, "diy/clock", original)
        val native = recipe(root, "ingredients", "\uFEFF" +
            """{"type":"crafting_shapeless","group":"a\uFEFFb","ingredients":[{"item":"minecraft:stone"}],"result":{"id":"example:clock"}}""")
        val pass = Neo2612ResourcesPass(context())
        val outcome = pass.apply(root)
        assertTrue(outcome.errors.isEmpty(), outcome.errors.toString())
        assertEquals(original, unchanged.readText())
        assertEquals("minecraft:stone", read(native).getValue("ingredients").jsonArray.single().jsonPrimitive.content)
        assertEquals("a\uFEFFb", read(native).getValue("group").jsonPrimitive.content)
        assertTrue(pass.apply(root).errors.isEmpty())
        val invalid = recipe(root, "invalid", "\uFEFF{broken}")
        assertTrue(pass.apply(root).errors.isNotEmpty())
        assertEquals("\uFEFF{broken}", invalid.readText())
    }

    @Test fun `vanilla recipe ingredients take the 26_1_2 holder set and compound forms`() {
        val root = temp.resolve("accepted").createDirectories()
        val shaped = recipe(root, "core_angel", """
            {"type": "minecraft:crafting_shaped", "pattern": [" #X", "#O#", "X# "],
             "key": {"O": {"tag": "c:feathers"}, "X": {"item": "minecraft:gold_ingot", "count": 3}, "#": [{"tag": "c:glass_panes"}]},
             "result": {"id": "example:core_angel"}}
        """)
        val shapeless = recipe(root, "mixed", """
            {"type": "crafting_shapeless", "ingredients": [
                [{"item": "minecraft:cod"}, {"item": "minecraft:salmon"}],
                [{"tag": "c:raw_pork"}, {"item": "minecraft:beef"}],
                [{"tag": "c:a"}, {"tag": "c:b"}],
                {"type": "neoforge:difference", "base": {"tag": "c:logs"}, "subtracted": [{"item": "minecraft:oak_log"}]},
                {"type": "neoforge:compound", "ingredients": [{"item": "minecraft:stick"}]},
                "#c:already_migrated"],
             "result": {"id": "example:mixed", "count": 2}}
        """)
        val smithing = recipe(root, "upgrade", """
            {"type": "minecraft:smithing_transform", "template": [], "base": {"item": "minecraft:iron_sword"},
             "addition": {"tag": "c:gems/diamond"}, "result": {"id": "minecraft:diamond_sword"}}
        """)
        val custom = recipe(root, "machine", """{"type": "example:machine", "input": {"tag": "c:untouched"}}""")
        val before = custom.readText()
        val result = Neo2612ResourcesPass(context()).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val key = read(shaped).getValue("key").jsonObject
        assertEquals(JsonPrimitive("#c:feathers"), key["O"])
        // 1.21.1 ItemStack.SIMPLE_ITEM_CODEC ignored the count of an ingredient value.
        assertEquals(JsonPrimitive("minecraft:gold_ingot"), key["X"])
        assertEquals(JsonPrimitive("#c:glass_panes"), key["#"])
        assertEquals(JsonObject(mapOf("id" to JsonPrimitive("example:core_angel"))), read(shaped)["result"])
        val ingredients = read(shapeless).getValue("ingredients").jsonArray
        assertEquals(buildJsonObject { put("neoforge:ingredient_type", "neoforge:compound"); putJsonArray("children") { add("minecraft:cod"); add("minecraft:salmon") } }, ingredients[0])
        assertEquals(buildJsonObject { put("neoforge:ingredient_type", "neoforge:compound"); putJsonArray("children") { add("#c:raw_pork"); add("minecraft:beef") } }, ingredients[1])
        assertEquals(buildJsonObject { put("neoforge:ingredient_type", "neoforge:compound"); putJsonArray("children") { add("#c:a"); add("#c:b") } }, ingredients[2])
        assertEquals(buildJsonObject { put("neoforge:ingredient_type", "neoforge:difference"); put("base", "#c:logs"); put("subtracted", "minecraft:oak_log") }, ingredients[3])
        assertEquals(buildJsonObject { put("neoforge:ingredient_type", "neoforge:compound"); putJsonArray("children") { add("minecraft:stick") } }, ingredients[4])
        assertEquals(JsonPrimitive("#c:already_migrated"), ingredients[5])
        val upgraded = read(smithing)
        assertFalse("template" in upgraded, upgraded.toString())
        assertEquals(JsonPrimitive("minecraft:iron_sword"), upgraded["base"])
        assertEquals(JsonPrimitive("#c:gems/diamond"), upgraded["addition"])
        // A mod serializer's fields are defined by its own codec, not by this vanilla contract.
        assertEquals(before, custom.readText())
    }

    @Test fun `vanilla chain ingredients use the renamed item without changing tag or mod ids`() {
        val root = temp.resolve("chain").createDirectories()
        val file = recipe(root, "fixture", """
            {"type":"minecraft:crafting_shapeless","ingredients":[
                {"item":"minecraft:chain"},{"item":"chain"},{"item":"example:chain"},{"tag":"minecraft:chain"}
            ],"result":{"id":"minecraft:chain"}}
        """)
        val pass = Neo2612ResourcesPass(context())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(listOf("minecraft:iron_chain", "minecraft:iron_chain", "example:chain", "#minecraft:chain"),
            read(file).getValue("ingredients").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(buildJsonObject { put("id", "minecraft:iron_chain") }, read(file)["result"])
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun `non-strict component and legacy nbt ingredients preserve semantics across 26_1_2 codecs`() {
        val root = temp.resolve("components").createDirectories()
        val file = recipe(root, "matching", """{"type":"minecraft:crafting_shapeless","ingredients":[
            {"type":"neoforge:components","items":"example:shard","components":{"minecraft:custom_data":{"challenge":7,"nested":{"list":[1,2,3]}}}},
            {"type":"neoforge:components","items":["example:shard","example:other"],"strict":false,"components":{"custom_data":{"name":"exact"}}},
            {"type":"neoforge:components","items":"example:scepter","components":{"minecraft:damage":9}},
            {"type":"neoforge:components","items":"minecraft:potion","components":{"minecraft:potion_contents":{"potion":"minecraft:strength"}}},
            {"type":"neoforge:components","items":"minecraft:chain","components":{"minecraft:potion_contents":"minecraft:water"}}
        ],"result":{"id":"example:halo"}}""")
        val difference = recipe(root, "difference_nbt", """{"type":"minecraft:smelting","ingredient":{
            "type":"neoforge:difference","base":{"item":"minecraft:water_bucket"},
            "subtracted":[
                {"type":"neoforge:nbt","item":"minecraft:water_bucket","nbt":{"Purity":-1}},
                {"type":"forge:partial_nbt","item":"minecraft:potion","nbt":{"Potion":"minecraft:awkward"}},
                {"type":"neoforge:nbt","item":"example:scepter","nbt":{"Damage":9}}
            ]},"result":{"id":"example:warm_bucket"}}""")
        val original = read(file).getValue("ingredients").jsonArray
        val pass = Neo2612ResourcesPass(context())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val converted = read(file).getValue("ingredients").jsonArray
        for (index in 0..3) {
            assertEquals(original[index].jsonObject - "type", converted[index].jsonObject - "neoforge:ingredient_type")
            assertEquals(JsonPrimitive("neoforge:components"), converted[index].jsonObject["neoforge:ingredient_type"])
        }
        assertEquals(JsonPrimitive("minecraft:iron_chain"), converted[4].jsonObject["items"])
        val migratedDiff = read(difference).getValue("ingredient").jsonObject
        assertEquals(JsonPrimitive("neoforge:difference"), migratedDiff["neoforge:ingredient_type"])
        assertEquals(JsonPrimitive("minecraft:water_bucket"), migratedDiff["base"])
        val subtracted = migratedDiff.getValue("subtracted").jsonObject
        assertEquals(JsonPrimitive("neoforge:compound"), subtracted["neoforge:ingredient_type"])
        val subChildren = subtracted.getValue("children").jsonArray
        assertEquals(JsonPrimitive("neoforge:components"), subChildren[0].jsonObject["neoforge:ingredient_type"])
        assertEquals(JsonPrimitive("minecraft:water_bucket"), subChildren[0].jsonObject["items"])
        assertEquals(-1, subChildren[0].jsonObject.getValue("components").jsonObject.getValue("minecraft:custom_data").jsonObject.getValue("Purity").jsonPrimitive.int)
        assertEquals("minecraft:awkward", subChildren[1].jsonObject.getValue("components").jsonObject.getValue("minecraft:potion_contents").jsonObject.getValue("potion").jsonPrimitive.content)
        assertEquals(9, subChildren[2].jsonObject.getValue("components").jsonObject.getValue("minecraft:damage").jsonPrimitive.int)
        assertEquals(0, pass.apply(root).changeCount)
        for ((index, custom) in listOf(
            """{"strict":true,"components":{"minecraft:custom_data":{"challenge":7}}}""",
            """{"components":{"minecraft:damage":-1}}""",
            """{"components":{"minecraft:potion_contents":{"potion":"minecraft:strength","custom_effects":[]}}}""",
            """{"components":{"minecraft:custom_data":"{challenge:7}"}}""",
            """{"components":{"minecraft:custom_name":"\"x\""}}""").withIndex()) {
            val refused = temp.resolve("component-refused-$index").createDirectories()
            val fields = Json.parseToJsonElement(custom).jsonObject + mapOf("type" to JsonPrimitive("neoforge:components"), "items" to JsonPrimitive("example:shard"))
            val bad = recipe(refused, "bad", """{"type":"minecraft:crafting_shapeless","ingredients":[${JsonObject(fields)}],"result":{"id":"example:halo"}}""")
            val before = bad.readText()
            assertTrue(Neo2612ResourcesPass(context()).apply(refused).errors.any { "field contract" in it })
            assertEquals(before, bad.readText())
        }
    }

    @Test fun `ingredients without a 26_1_2 form refuse the resources pass atomically`() {
        val cases = listOf(
            """{"type": "minecraft:crafting_shapeless", "ingredients": [[]], "result": {"id": "example:x"}}""" to "Empty ingredient",
            """{"type": "minecraft:stonecutting", "ingredient": {"item": "minecraft:air"}, "result": {"id": "example:x"}}""" to "Air ingredient",
            """{"type": "minecraft:smelting", "ingredient": {"type": "neoforge:components", "items": "minecraft:stick"}, "result": {"id": "example:x"}}""" to "field contract",
            """{"type": "minecraft:smelting", "ingredient": {"item": "minecraft:stick", "tag": "c:rods"}, "result": {"id": "example:x"}}""" to "exactly one of item or tag",
            """{"type": "minecraft:smithing_trim", "template": {"item": "a"}, "base": {"item": "b"}, "addition": {"item": "c"}}""" to "trim pattern")
        for ((index, case) in cases.withIndex()) {
            val (text, expected) = case
            val root = temp.resolve("refused-$index").createDirectories()
            val file = recipe(root, "bad", text)
            val untouched = recipe(root, "good", """{"type": "minecraft:smelting", "ingredient": {"tag": "c:ores"}, "result": {"id": "example:y"}}""")
            val before = file.readText() to untouched.readText()
            val result = Neo2612ResourcesPass(context()).apply(root)
            assertTrue(result.errors.any { it.contains(expected) }, result.errors.joinToString())
            assertEquals(before, file.readText() to untouched.readText())
        }
    }
}

package com.modporter.rules

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.MethodDeclaration
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeData
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeJsonFields
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeStackFieldsTest {
    @TempDir lateinit var temp: Path
    private fun put(path: String, text: String) = temp.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun project(change: (String) -> String = { it }): Neo2612RecipeJsonFields {
        put("gradle.properties", "mod_id=example\n")
        put("src/main/java/example/Registry.java", """
            package example;
            class Registry {
                static final Object SERIALIZERS = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "example");
                static final Object TEST = SERIALIZERS.register("machine", () -> new Serializer<Recipe>(Recipe.class));
            }
        """)
        put("src/main/java/example/Recipe.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            class Recipe {
                @Expose Ingredient input;
                @Expose @SerializedName("prizes") NonNullList<ItemStack> outputs;
                @Expose ItemStack bonus;
                ItemStack hidden;
                @Expose Object metadata;
            }
        """)
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemStackJsonAdapter.java.contract"))
            .bufferedReader().use { it.readText() }
        val shapes = StaticJavaParser.parse(source).findAll(MethodDeclaration::class.java).associateBy { it.nameAsString }
        fun body(name: String) = shapes.getValue(name).body.orElseThrow().toString()
        put("src/main/java/example/Serializer.java", change("""
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            class Serializer<T> {
                Serializer(Class<T> type) {
                    new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
                        .registerTypeHierarchyAdapter(Ingredient.class, new IngredientAdapter())
                        .registerTypeHierarchyAdapter(ItemStack.class, new StackAdapter())
                        .registerTypeAdapter(new TypeToken<NonNullList<ItemStack>>(){}.getType(), new StackListAdapter()).create();
                }
                static class IngredientAdapter {
                    Ingredient deserialize(JsonElement json, Type type, Context context) { return Ingredient.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow(); }
                }
                static class StackAdapter {
                    JsonElement serialize(ItemStack stack, Type type, Context context) ${body("serialize")}
                    ItemStack deserialize(JsonElement json, Type type, Context context) ${body("deserialize")}
                }
                static JsonElement decode(JsonElement json, String label) ${body("decode")}
                static JsonElement normalize(JsonElement json) ${body("normalize")}
                static void copy(JsonObject from, JsonObject to, String key) ${body("copy")}
                static class StackListAdapter {
                    Object deserialize(JsonElement json, Type type, Context context) {
                        NonNullList<ItemStack> result = NonNullList.create();
                        for (JsonElement element : json.getAsJsonArray()) result.add(context.deserialize(element, ItemStack.class));
                        return result;
                    }
                }
            }
        """.trimIndent()))
        return Neo2612RecipeJsonFields(temp)
    }
    @Test fun `source stack aliases normalize only exposed named stack fields using the native writer grammar`() {
        val fields = project()
        assertEquals(Neo2612RecipeJsonFields.Contract(listOf("input"), emptyList(), stacks = listOf("bonus"), stackLists = listOf("prizes")), fields.contracts["example:machine"], fields.unbound.toString())
        val recipe = Json.parseToJsonElement("""
            {"type":"example:machine", "input":{"item":"minecraft:stone"},
             "prizes":[{"item":"minecraft:diamond"},{"item":"minecraft:stick","count":3,"nbt":{"tag":1}},null],
             "bonus":"minecraft:coal", "metadata":{"item":"unchanged"}}
        """).jsonObject
        val actual = Neo2612RecipeData.migrate(recipe, "fixture.json", fields)!!
        assertEquals(JsonPrimitive("minecraft:stone"), actual["input"])
        val prizes = actual.getValue("prizes").jsonArray
        assertEquals(Json.parseToJsonElement("""{"id":"minecraft:diamond","count":1}"""), prizes[0])
        assertEquals(Json.parseToJsonElement("""{"id":"minecraft:stick","count":3,"components":{"minecraft:custom_data":{"tag":1}}}"""), prizes[1])
        assertEquals(JsonNull, prizes[2])
        assertEquals(Json.parseToJsonElement("""{"id":"minecraft:coal","count":1}"""), actual["bonus"])
        assertEquals(recipe["metadata"], actual["metadata"])
        assertEquals(actual, Neo2612RecipeData.migrate(actual, "fixture.json", fields))
    }
    @Test fun `changed source alias reader cannot authorize rewriting a custom recipe`() {
        val fields = project { it.replace("obj.get(\"item\")", "obj.get(\"other\")") }
        assertTrue("example:machine" in fields.unbound, fields.contracts.toString())
        val recipe = Json.parseToJsonElement("""{"type":"example:machine","input":{"item":"minecraft:stone"},"prizes":[{"item":"minecraft:diamond"}]}""").jsonObject
        assertFailsWith<IllegalArgumentException> { Neo2612RecipeData.migrate(recipe, "fixture.json", fields) }
    }
}

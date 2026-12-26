package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612DimensionTypes
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyClock
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeData
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeJsonFields
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA19ContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    @Test fun `enum codec registration binds checked-in shaped recipe data`() {
        val project = temp.resolve("enum-recipes").createDirectories()
        put(project, "gradle.properties", "mod_id=example")
        put(project, "src/main/java/example/Serializers.java", """
            package example;
            import java.util.function.Supplier;
            import net.createmod.catnip.api.lang.Lang;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.ShapedRecipe;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            enum Serializers {
                SPECIAL_SHAPED(() -> new SpecialSerializer().modporterNativeSerializer());
                Serializers(Supplier<RecipeSerializer<?>> factory) {
                    String id = Lang.asId(name());
                    Registers.REGISTER.register(id, factory);
                }
                private static class Registers {
                    static final DeferredRegister<RecipeSerializer<?>> REGISTER =
                        DeferredRegister.create(Registries.RECIPE_SERIALIZER, "example");
                }
                private static class SpecialSerializer {
                    static final Object CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                        ShapedRecipe.MAP_CODEC.forGetter(value -> value)
                    ).apply(i, value -> value));
                }
            }
        """)
        val fields = Neo2612RecipeJsonFields(project)
        val source = Json.parseToJsonElement("""
            {"type":"example:special_shaped","key":{"A":{"item":"minecraft:apple"}},"result":{"id":"minecraft:chain","count":2}}
        """).jsonObject
        val expected = Json.parseToJsonElement("""
            {"type":"example:special_shaped","key":{"A":"minecraft:apple"},"result":{"id":"minecraft:iron_chain","count":2}}
        """).jsonObject
        assertEquals(expected, Neo2612RecipeData.migrate(source, "recipe/special.json", fields))
    }

    @Test fun `recipe fields support serializer superclasses, unboundedMap with LegacyEmptyIngredient, and non-item BlockStateIngredient`() {
        val project = temp.resolve("recipes-a19").createDirectories()
        val mod = "example"
        put(project, "gradle.properties", "mod_id=$mod\n")
        val emptyBridgeText = requireNotNull(Neo2612RecipeJsonFields::class.java.getResourceAsStream("/rules/neoforge1211to2612/LegacyEmptyIngredient.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", "com.modporter.generated.$mod.v2612.recipes")
            .replace("@MODID@", mod)
        put(project, "src/main/java/com/modporter/generated/$mod/v2612/recipes/LegacyEmptyIngredient.java", "")
            .writeText(emptyBridgeText)

        put(project, "src/main/java/example/BaseCookingSerializer.java", """
            package example;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class BaseCookingSerializer<T> implements RecipeSerializer<T> {
                private final MapCodec<T> codec = RecordCodecBuilder.mapCodec(inst -> inst.group(
                    Ingredient.CODEC_NONEMPTY.fieldOf("ingredient").forGetter(r -> null),
                    BlockStateIngredient.CODEC.optionalFieldOf("bypass").forGetter(r -> null)
                ).apply(inst, null));
            }
        """)
        put(project, "src/main/java/example/ChildSerializer.java", """
            package example;
            public class ChildSerializer extends BaseCookingSerializer<Object> {}
        """)
        put(project, "src/main/java/example/BlockBanSerializer.java", """
            package example;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class BlockBanSerializer implements RecipeSerializer<Object> {
                public static final MapCodec<Object> CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
                    BlockStateIngredient.CODEC.fieldOf("ingredient").forGetter(r -> null)
                ).apply(inst, null));
            }
        """)
        put(project, "src/main/java/example/BenchSerializer.java", """
            package example;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class BenchSerializer implements RecipeSerializer<Object> {
                public static final MapCodec<Object> CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
                    Codec.unboundedMap(Codec.STRING, com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient.CODEC_NONEMPTY).fieldOf("key").forGetter(r -> null),
                    Ingredient.CODEC.fieldOf("input").forGetter(r -> null)
                ).apply(inst, null));
            }
        """)
        put(project, "src/main/java/example/BlockStateIngredient.java", "package example; public class BlockStateIngredient { public static final Object CODEC = null; }")
        put(project, "src/main/java/example/ModSerializers.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModSerializers {
                public static final DeferredRegister<Object> REG = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "example");
                static {
                    REG.register("cooking", ChildSerializer::new);
                    REG.register("block_ban", BlockBanSerializer::new);
                    REG.register("bench", BenchSerializer::new);
                }
            }
        """)

        val fields = Neo2612RecipeJsonFields(project)
        assertTrue(fields.unbound.isEmpty(), fields.unbound.toString())
        assertEquals(listOf("ingredient"), fields.contracts.getValue("example:cooking").single)
        assertEquals(emptyList(), fields.contracts.getValue("example:block_ban").single)
        val bench = fields.contracts.getValue("example:bench")
        assertEquals(listOf("key"), bench.map)
        assertEquals(setOf("key"), bench.legacyIngredientFields)

        val benchJson = Json.parseToJsonElement("""{"type":"example:bench","key":{"A":{"item":"minecraft:diamond"}},"input":{"item":"minecraft:apple"}}""").jsonObject
        val migratedBench = assertNotNull(Neo2612RecipeData.migrate(benchJson, "test", fields))
        assertEquals("{\"item\":\"minecraft:diamond\"}", migratedBench.getValue("key").jsonObject.getValue("A").toString())
        assertEquals("\"minecraft:apple\"", migratedBench.getValue("input").toString())

        val cookJson = Json.parseToJsonElement("""{"type":"example:cooking","ingredient":{"item":"minecraft:apple"}}""").jsonObject
        val migratedCook = assertNotNull(Neo2612RecipeData.migrate(cookJson, "test", fields))
        assertEquals("\"minecraft:apple\"", migratedCook.getValue("ingredient").toString())
    }

    @Test fun `nested serializers bind only the enclosing codec their getter returns`() {
        val project = temp.resolve("enclosing-codec").createDirectories()
        put(project, "src/main/java/example/Registry.java", """
            package example;
            class Registry {
                static final Object REG = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "example");
                static final Object VALUE = REG.register("recipe", () -> new Recipe.Serializer().modporterNativeSerializer());
            }
        """)
        val source = """
            package example;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.crafting.Ingredient;
            class Recipe {
                static final MapCodec<Recipe> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                    Ingredient.CODEC.fieldOf("input").forGetter(r -> null)).apply(i, null));
                static final MapCodec<Recipe> OTHER = RecordCodecBuilder.mapCodec(i -> i.group(
                    Ingredient.CODEC.fieldOf("unrelated").forGetter(r -> null)).apply(i, null));
                static class Serializer {
                    public MapCodec<Recipe> codec() { return CODEC; }
                    public Object modporterNativeSerializer() { return null; }
                }
            }
        """.trimIndent()
        val recipe = put(project, "src/main/java/example/Recipe.java", source)
        val fields = Neo2612RecipeJsonFields(project)
        assertEquals(listOf("input"), fields.contracts.getValue("example:recipe").single)
        val json = Json.parseToJsonElement("""{"type":"example:recipe","input":{"item":"minecraft:stone"},"unrelated":{"item":"example:preserve"}}""").jsonObject
        val migrated = assertNotNull(Neo2612RecipeData.migrate(json, "fixture.json", fields))
        assertEquals("\"minecraft:stone\"", migrated.getValue("input").toString())
        assertEquals(json.getValue("unrelated"), migrated.getValue("unrelated"))

        recipe.writeText(source.replace("public MapCodec<Recipe> codec()", "static final MapCodec<Recipe> CODEC = null; public MapCodec<Recipe> codec()"))
        assertTrue("example:recipe" in Neo2612RecipeJsonFields(project).unbound)
    }

    @Test fun `dimension types migrate default_clock and RegistrySetBuilder registers LegacyClocks bootstrap methods`() {
        val clock = Neo2612LegacyClock.Clock("example:sky", "example:sky", "example.SkyData", setOf(1, 3), "1")
        val legacyJson = Json.parseToJsonElement("""
            {
              "effects": "example:sky",
              "has_skylight": true, "has_ceiling": false, "ultrawarm": false, "natural": false,
              "coordinate_scale": 1.0, "bed_works": false, "respawn_anchor_works": false,
              "min_y": 0, "height": 256, "logical_height": 256,
              "infiniburn": "#minecraft:infiniburn_overworld", "ambient_light": 0.0,
              "piglin_safe": false, "has_raids": false, "monster_spawn_light_level": 0, "monster_spawn_block_light_limit": 0
            }
        """.trimIndent()).jsonObject
        val plan = Neo2612DimensionTypes.plan("example:sky", legacyJson, { null }, { "unproven" },
            customEffects = mapOf("example:sky" to Neo2612DimensionTypes.Companion.CustomEffectsSpec("example:sky", "SkyEffects", 9.5f, "OVERWORLD", "DEFAULT", true, "overworld", false, false, false)),
            legacyClocks = mapOf("example:sky" to clock))
        assertEquals("example:modporter_legacy/sky", plan.json["default_clock"]?.toString()?.trim('"'))
        assertEquals(6, plan.json["timelines"]?.let { (it as kotlinx.serialization.json.JsonArray).size })
    }

    @Test fun `recipe codecs unwrap xmap and flatXmap around Ingredient LIST_CODEC_NONEMPTY and stack STRICT_CODEC`() {
        val project = temp.resolve("list-codec-recipes").createDirectories()
        val mod = "example"
        put(project, "gradle.properties", "mod_id=$mod\n")
        val emptyBridgeText = requireNotNull(Neo2612RecipeJsonFields::class.java.getResourceAsStream("/rules/neoforge1211to2612/LegacyEmptyIngredient.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", "com.modporter.generated.$mod.v2612.recipes")
            .replace("@MODID@", mod)
        put(project, "src/main/java/com/modporter/generated/$mod/v2612/recipes/LegacyEmptyIngredient.java", "")
            .writeText(emptyBridgeText)
        put(project, "src/main/java/com/modporter/generated/$mod/v2612/recipes/LegacyRecipeStacks.java", "")
            .writeText(com.modporter.rules.neoforge1211to2612.Neo2612RecipeStacks.supportSource(project))

        put(project, "src/main/java/example/CookingSerializer.java", """
            package example;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class CookingSerializer implements RecipeSerializer<Object> {
                public static final MapCodec<Object> CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
                    Ingredient.LIST_CODEC_NONEMPTY.fieldOf("ingredients").xmap(list -> list, list -> list).forGetter(r -> null),
                    com.modporter.generated.example.v2612.recipes.LegacyRecipeStacks.STRICT_CODEC.fieldOf("result").forGetter(r -> null)
                ).apply(inst, null));
            }
        """)
        put(project, "src/main/java/example/CuttingSerializer.java", """
            package example;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class CuttingSerializer implements RecipeSerializer<Object> {
                public static final MapCodec<Object> CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
                    com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient.LIST_CODEC_NONEMPTY.fieldOf("ingredients").flatXmap(list -> null, ing -> null).forGetter(r -> null),
                    com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient.CODEC.fieldOf("tool").forGetter(r -> null)
                ).apply(inst, null));
            }
        """)
        put(project, "src/main/java/example/ModSerializers.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModSerializers {
                public static final DeferredRegister<Object> REG = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "example");
                static {
                    REG.register("cooking", CookingSerializer::new);
                    REG.register("cutting", CuttingSerializer::new);
                }
            }
        """)

        val fields = Neo2612RecipeJsonFields(project)
        assertTrue(fields.unbound.isEmpty(), fields.unbound.toString())
        val cooking = fields.contracts.getValue("example:cooking")
        assertEquals(listOf("ingredients"), cooking.list)
        assertEquals(listOf("result"), cooking.stacks)
        assertEquals(emptySet(), cooking.legacyIngredientFields)

        val cutting = fields.contracts.getValue("example:cutting")
        assertEquals(listOf("ingredients"), cutting.list)
        assertEquals(listOf("tool"), cutting.single)
        assertEquals(setOf("ingredients", "tool"), cutting.legacyIngredientFields)

        val cookJson = Json.parseToJsonElement("""{"type":"example:cooking","ingredients":[{"item":"minecraft:apple"}],"result":{"item":"minecraft:bread"}}""").jsonObject
        val migratedCook = assertNotNull(Neo2612RecipeData.migrate(cookJson, "cook.json", fields))
        assertEquals(Json.parseToJsonElement("""["minecraft:apple"]"""), migratedCook["ingredients"])
        assertEquals(Json.parseToJsonElement("""{"id":"minecraft:bread","count":1}"""), migratedCook["result"])

        val cutJson = Json.parseToJsonElement("""{"type":"example:cutting","ingredients":[{"item":"minecraft:oak_log"}],"tool":{"type":"example:tool_action","action":"axe_strip"}}""").jsonObject
        val migratedCut = assertNotNull(Neo2612RecipeData.migrate(cutJson, "cut.json", fields))
        assertEquals(cutJson["ingredients"], migratedCut["ingredients"])
        assertEquals(cutJson["tool"], migratedCut["tool"])
    }

    @Test fun `hop-1 LegacyRecipeCodecs fromJson serializers bind direct and inherited array keys and fail closed on dynamic input`() {
        val project = temp.resolve("legacy-json-reader").createDirectories()
        val mod = "example"
        put(project, "gradle.properties", "mod_id=$mod\n")
        val emptyBridgeText = requireNotNull(Neo2612RecipeJsonFields::class.java.getResourceAsStream("/rules/neoforge1211to2612/LegacyEmptyIngredient.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", "com.modporter.generated.$mod.v2612.recipes")
            .replace("@MODID@", mod)
        put(project, "src/main/java/com/modporter/generated/$mod/v2612/recipes/LegacyEmptyIngredient.java", "")
            .writeText(emptyBridgeText)
        val opsBridgeText = requireNotNull(Neo2612RecipeJsonFields::class.java.getResourceAsStream("/rules/neoforge1211to2612/LegacyRecipeOps.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", "com.modporter.generated.$mod.v2612.recipes")
        put(project, "src/main/java/com/modporter/generated/$mod/v2612/recipes/LegacyRecipeOps.java", "")
            .writeText(opsBridgeText)
        put(project, "src/main/java/com/modporter/generated/$mod/compat/LegacyRecipeCodecs.java", """
            package com.modporter.generated.$mod.compat;
            import com.google.gson.JsonObject;
            import com.mojang.serialization.DataResult;
            import com.mojang.serialization.DynamicOps;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.MapLike;
            import net.minecraft.resources.Identifier;
            public final class LegacyRecipeCodecs {
                public interface JsonReader<T> { T read(Identifier id, JsonObject json); }
                public static <T> MapCodec<T> codec(JsonReader<T> reader, Object writer) {
                    try (var scope = com.modporter.generated.$mod.v2612.recipes.LegacyRecipeOps.push(ops)) {
                        return reader.read(null, null);
                    }
                }
            }
        """)
        put(project, "src/main/java/example/BaseRecipe.java", """
            package example;
            import com.google.gson.JsonArray;
            import com.mojang.serialization.JsonOps;
            import net.minecraft.core.NonNullList;
            import net.minecraft.world.item.crafting.Ingredient;
            public abstract class BaseRecipe {
                public static NonNullList<Ingredient> itemsFromJson(JsonArray arr) {
                    NonNullList<Ingredient> out = NonNullList.create();
                    for (int i = 0; i < arr.size(); ++i) {
                        Ingredient ing = com.modporter.generated.$mod.v2612.recipes.LegacyEmptyIngredient.CODEC.parse(
                            com.modporter.generated.$mod.v2612.recipes.LegacyRecipeOps.context(JsonOps.INSTANCE), arr.get(i)).getOrThrow();
                        out.add(ing);
                    }
                    return out;
                }
            }
        """)
        put(project, "src/main/java/example/DirectRecipe.java", """
            package example;
            import com.google.gson.JsonArray;
            import com.google.gson.JsonObject;
            import com.mojang.serialization.JsonOps;
            import com.mojang.serialization.MapCodec;
            import com.modporter.generated.$mod.compat.LegacyRecipeCodecs;
            import net.minecraft.resources.Identifier;
            import net.minecraft.util.GsonHelper;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class DirectRecipe {
                public static class DirectSerializer<T extends DirectRecipe> {
                    public MapCodec<DirectRecipe> codec() {
                        return LegacyRecipeCodecs.codec(this::fromJson, null);
                    }
                    public DirectRecipe fromJson(Identifier location, JsonObject json) {
                        JsonArray ingredient = GsonHelper.getAsJsonArray(json, "ingredients");
                        com.modporter.generated.$mod.v2612.recipes.LegacyEmptyIngredient.CODEC_NONEMPTY.parse(
                            com.modporter.generated.$mod.v2612.recipes.LegacyRecipeOps.context(JsonOps.INSTANCE), ingredient.get(0)).getOrThrow();
                        return new DirectRecipe();
                    }
                    public RecipeSerializer<DirectRecipe> modporterNativeSerializer() { return null; }
                }
            }
        """)
        put(project, "src/main/java/example/InheritedRecipe.java", """
            package example;
            import com.google.gson.JsonObject;
            import com.mojang.serialization.MapCodec;
            import com.modporter.generated.$mod.compat.LegacyRecipeCodecs;
            import net.minecraft.resources.Identifier;
            import net.minecraft.util.GsonHelper;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class InheritedRecipe extends BaseRecipe {
                public static class InheritedSerializer<T extends InheritedRecipe> {
                    public MapCodec<InheritedRecipe> codec() {
                        return LegacyRecipeCodecs.codec(this::fromJson, null);
                    }
                    public InheritedRecipe fromJson(Identifier location, JsonObject json) {
                        itemsFromJson(GsonHelper.getAsJsonArray(json, "ingredients"));
                        return new InheritedRecipe();
                    }
                    public RecipeSerializer<InheritedRecipe> modporterNativeSerializer() { return null; }
                }
            }
        """)
        put(project, "src/main/java/example/UnboundRecipe.java", """
            package example;
            import com.google.gson.JsonObject;
            import com.mojang.serialization.JsonOps;
            import com.mojang.serialization.MapCodec;
            import com.modporter.generated.$mod.compat.LegacyRecipeCodecs;
            import net.minecraft.resources.Identifier;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class UnboundRecipe {
                public static class UnboundSerializer<T extends UnboundRecipe> {
                    public MapCodec<UnboundRecipe> codec() {
                        return LegacyRecipeCodecs.codec(this::fromJson, null);
                    }
                    public UnboundRecipe fromJson(Identifier location, JsonObject json) {
                        com.modporter.generated.$mod.v2612.recipes.LegacyEmptyIngredient.CODEC_NONEMPTY.parse(
                            com.modporter.generated.$mod.v2612.recipes.LegacyRecipeOps.context(JsonOps.INSTANCE), dynamicExpr(json)).getOrThrow();
                        return new UnboundRecipe();
                    }
                    private com.google.gson.JsonElement dynamicExpr(JsonObject json) { return json; }
                    public RecipeSerializer<UnboundRecipe> modporterNativeSerializer() { return null; }
                }
            }
        """)
        put(project, "src/main/java/example/ModSerializers.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModSerializers {
                public static final DeferredRegister<Object> REG = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "example");
                static {
                    REG.register("direct", () -> new DirectRecipe.DirectSerializer<DirectRecipe>().modporterNativeSerializer());
                    REG.register("inherited", () -> new InheritedRecipe.InheritedSerializer<InheritedRecipe>().modporterNativeSerializer());
                    REG.register("unbound", () -> new UnboundRecipe.UnboundSerializer<UnboundRecipe>().modporterNativeSerializer());
                }
            }
        """)

        val fields = Neo2612RecipeJsonFields(project)
        assertEquals(
            Neo2612RecipeJsonFields.Contract(emptyList(), listOf("ingredients"), legacyIngredientFields = setOf("ingredients")),
            fields.contracts["example:direct"],
            fields.unbound.toString()
        )
        assertEquals(
            Neo2612RecipeJsonFields.Contract(emptyList(), listOf("ingredients"), legacyIngredientFields = setOf("ingredients")),
            fields.contracts["example:inherited"],
            fields.unbound.toString()
        )
        assertTrue("example:unbound" in fields.unbound, fields.unbound.toString())

        val directJson = Json.parseToJsonElement("""{"type":"example:direct","ingredients":[{"tag":"c:flour"}],"result":{"item":"example:bread"}}""").jsonObject
        val migrated = assertNotNull(Neo2612RecipeData.migrate(directJson, "direct.json", fields))
        assertEquals(directJson["ingredients"], migrated["ingredients"])
        val tags = Neo2612RecipeData.referencedTags(migrated, fields, includeExternalStandard = false)
        assertEquals(listOf(kotlinx.serialization.json.JsonPrimitive("#c:flour")), tags)

        val unboundJson = Json.parseToJsonElement("""{"type":"example:unbound","ingredients":[{"tag":"c:flour"}],"result":{"item":"example:bread"}}""").jsonObject
        assertFailsWith<IllegalArgumentException> {
            Neo2612RecipeData.migrate(unboundJson, "unbound.json", fields)
        }
    }
}

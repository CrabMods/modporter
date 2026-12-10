package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612EmptyIngredients
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeJsonFields
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612EmptyIngredientsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, code: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(code.trimIndent()) }
    private fun run(text: String, other: String = "", planLater: (CompilationUnit) -> (() -> Unit) = { {} }): Pair<String, Map<Path, String>> {
        val project = temp.resolve("project").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public static final Ingredient EMPTY = new Ingredient();
                public static final Object CODEC = new Object(), CODEC_NONEMPTY = new Object(), CONTENTS_STREAM_CODEC = new Object();
                public static Ingredient of() { return EMPTY; }
                public static Ingredient of(Object... items) { return items.length == 0 ? EMPTY : new Ingredient(); }
                public boolean isEmpty() { return this == EMPTY; }
                public boolean isCustom() { return false; }
                public Object getCustomIngredient() { return null; }
            }
        """)
        put(project, "src/main/java/example/Use.java", text)
        if (other.isNotEmpty()) put(project, "src/main/java/example/Other.java", other)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val units = listOfNotNull(text, other.takeIf { it.isNotEmpty() }).map { LexicalPreservingPrinter.setup(JavaParser(config).parse(it).result.orElseThrow()) }
        val rule = Neo2612EmptyIngredients(project, units, solver)
        units.forEach { unit ->
            val later = planLater(unit)
            rule.plan(unit).forEach { it() }
            later()
        }
        val output = units.joinToString("\n") { unit ->
            val printed = LexicalPreservingPrinter.print(unit)
            assertEquals(JavaParser().parse(unit.toString()).result.orElseThrow(), JavaParser().parse(printed).result.orElseThrow(), printed)
            printed
        }
        return output to rule.generated()
    }

    @Test fun `an ingredient metadata rewrite keeps the receiver for later input edits`() {
        val (source, _) = run("""
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            class Use {
                Ingredient read() { return Ingredient.EMPTY; }
                boolean test() { return read().isEmpty(); }
            }
        """.trimIndent()) { unit ->
            val original = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "read" }
            val rewrite: () -> Unit = { original.setName("adaptedRead") }
            rewrite
        }
        assertContains(source, "LegacyEmptyIngredient.isEmpty(adaptedRead())")
    }

    @Test fun `reflection stream factories remain outside ingredient migration`() {
        val (source, files) = run("""
            package example;
            import java.lang.reflect.Method;
            import java.util.List;
            import java.util.stream.Stream;
            class Use {
                static List<Method> tests(Class<?>... classes) {
                    return Stream.of(classes).map(Class::getDeclaredMethods).flatMap(Stream::of).map(Use::of).toList();
                }
                static Method of(Method method) { return method; }
            }
        """.trimIndent())
        assertContains(source, ".map(Use::of)")
        assertTrue(files.isEmpty())
    }

    @Test fun `empty fields factories source metadata and codecs transport across compilation units`() {
        val (output, helpers) = run("""
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            import static net.minecraft.world.item.crafting.Ingredient.EMPTY;
            class Use {
                Ingredient field = EMPTY;
                Ingredient factory() { return Ingredient.of(); }
                boolean custom() { return Ingredient.EMPTY.isCustom(); }
                Object metadata() { return Ingredient.EMPTY.getCustomIngredient(); }
            }
        """.trimIndent(), """
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            class Other {
                Object codec = Ingredient.CODEC;
                Object nonempty = Ingredient.CODEC_NONEMPTY;
                Object stream = Ingredient.CONTENTS_STREAM_CODEC;
                static final Object EMPTY = new Object();
                Object unrelated = EMPTY;
            }
        """.trimIndent())
        val target = "com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient"
        assertTrue(output.contains("Ingredient field = $target.EMPTY"), output)
        assertTrue(output.contains("return $target.empty();"), output)
        assertTrue(output.contains("$target.isCustom($target.EMPTY)"), output)
        assertTrue(output.contains("$target.getCustomIngredient($target.EMPTY)"), output)
        assertTrue(output.contains("Object codec = $target.CODEC;"), output)
        assertTrue(output.contains("Object nonempty = $target.CODEC_NONEMPTY;"), output)
        assertTrue(output.contains("Object stream = $target.CONTENTS_STREAM_CODEC;"), output)
        assertTrue(output.contains("Object unrelated = EMPTY;"), output)
        assertFalse(output.contains("import static net.minecraft.world.item.crafting.Ingredient.EMPTY"), output)
        assertEquals(1, helpers.size)
        assertTrue(helpers.values.single().contains("@EventBusSubscriber(modid = \"example\")"))
    }

    @Test fun `static field and factory expression qualifiers keep their evaluation including nested empties`() {
        val (output, _) = run("""
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            class Use {
                static Ingredient receiver(Ingredient ingredient) { return ingredient; }
                Ingredient field() { return receiver(Ingredient.EMPTY).EMPTY; }
                Ingredient factory() { return receiver(Ingredient.EMPTY).of(); }
            }
        """.trimIndent())
        val target = "com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient"
        assertTrue(output.contains("return $target.empty(receiver($target.EMPTY));"), output)
        assertEquals(2, Regex("empty\\(receiver\\(").findAll(output).count())
    }

    @Test fun `an unrelated EMPTY does not activate generated support or change codecs`() {
        val text = """
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            class Use { static final Object EMPTY = new Object(); Object empty = EMPTY; Object codec = Ingredient.CODEC; }
        """.trimIndent()
        val (output, helpers) = run(text)
        assertEquals(text, output)
        assertTrue(helpers.isEmpty())
    }

    @Test fun `method references preserve empty factories and bound receiver capture`() {
        val (output, _) = run("""
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            class Use {
                Ingredient value = Ingredient.EMPTY;
                static Ingredient receiver() { return null; }
                java.util.function.Supplier<Ingredient> factory = Ingredient::of;
                java.util.function.Predicate<Ingredient> custom = Ingredient::isCustom;
                java.util.function.Supplier<Boolean> bound = receiver()::isEmpty;
                java.util.function.Supplier<Object> nested = Ingredient.EMPTY::getCustomIngredient;
                java.util.function.Supplier<String> codec = Ingredient.CODEC::toString;
            }
        """.trimIndent())
        val target = "com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient"
        assertTrue(output.contains("$target::empty"), output)
        assertTrue(output.contains("$target::isCustom"), output)
        assertTrue(output.contains("new $target.Bound(receiver())::isEmpty"), output)
        assertTrue(output.contains("new $target.Bound($target.EMPTY)::getCustomIngredient"), output)
        assertTrue(output.contains("$target.CODEC::toString"), output)
    }

    @Test fun `recipe resource analysis accepts the exact generated codec and refuses changed lookalikes`() {
        val project = temp.resolve("recipe-project").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/example/Registry.java", """
            package example;
            class Registry {
                static final Object SERIALIZERS = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "example");
                static final Object TEST = SERIALIZERS.register("cooking", () -> new Serializer<Recipe>(Recipe.class));
            }
        """)
        put(project, "src/main/java/example/Recipe.java", """
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            class Recipe { Ingredient input; }
        """)
        put(project, "src/main/java/example/Serializer.java", """
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            class Serializer<T> {
                Serializer(Class<T> type) { new GsonBuilder().registerTypeHierarchyAdapter(Ingredient.class, new Adapter()).create(); }
                static class Adapter {
                    Ingredient deserialize(JsonElement json, Type type, Context context) {
                        return com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
                    }
                }
            }
        """)
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyEmptyIngredient.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", "com.modporter.generated.example.v2612.recipes").replace("@MODID@", "example")
        val helper = put(project, "src/main/java/com/modporter/generated/example/v2612/recipes/LegacyEmptyIngredient.java", template)
        helper.writeText(template)
        val fields = Neo2612RecipeJsonFields(project)
        assertEquals(Neo2612RecipeJsonFields.Contract(listOf("input"), emptyList(), legacyIngredientFields = setOf("input")), fields.contracts["example:cooking"])
        val recipe = Json.parseToJsonElement("""{"type":"example:cooking","input":{"item":"minecraft:stone"}}""").jsonObject
        assertEquals(recipe["input"], Neo2612RecipeData.migrate(recipe, "recipe.json", fields)!!["input"])
        helper.appendText("\n// changed implementation\n")
        assertTrue("example:cooking" in Neo2612RecipeJsonFields(project).unbound)
    }
}

package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612SpecialRecipeContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }
    private val base = """
        package example;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.core.HolderLookup;
        import net.minecraft.world.item.crafting.Recipe;
        abstract class BaseRecipe implements Recipe<Input> {
            int groupReads;
            @Override public String getGroup() { groupReads++; return "source-group"; }
            @Override public boolean isSpecial() { return true; }
            @Override public abstract ItemStack getResultItem(HolderLookup.Provider registries);
        }
    """.trimIndent()
    private val recipe = """
        package example;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.core.HolderLookup;
        import net.minecraft.world.item.crafting.RecipeSerializer;
        import net.minecraft.world.item.crafting.RecipeType;
        class SampleRecipe extends BaseRecipe {
            int calls; int ingredientReads;
            final ItemStack output = new ItemStack(7);
            @Override public net.minecraft.core.NonNullList<net.minecraft.world.item.crafting.Ingredient> getIngredients() {
                ingredientReads++;
                var result = net.minecraft.core.NonNullList.<net.minecraft.world.item.crafting.Ingredient>create();
                result.add(new net.minecraft.world.item.crafting.Ingredient());
                return result;
            }
            @Override public boolean matches(Input input, net.minecraft.world.level.Level level) { return input.size() == 0; }
            @Override public ItemStack assemble(Input input, HolderLookup.Provider registries) { calls++; return output.copy(); }
            @Override public ItemStack getResultItem(HolderLookup.Provider registries) { return output; }
            @Override public boolean canCraftInDimensions(int width, int height) { return width * height >= 2; }
            @Override public RecipeSerializer<?> getSerializer() { return Types.SERIALIZER; }
            @Override public RecipeType<?> getType() { return Types.TYPE; }
        }
        class Types {
            static RecipeSerializer<SampleRecipe> SERIALIZER;
            static RecipeType<SampleRecipe> TYPE;
        }
    """.trimIndent()

    private fun fixture(name: String, baseText: String = base, recipeText: String = recipe): Pair<Path, Path> {
        val root = temp.resolve(name).createDirectories()
        val api = temp.resolve("api")
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/BaseRecipe.java", baseText)
        put(root, "src/main/java/example/SampleRecipe.java", recipeText)
        put(root, "src/main/java/example/Input.java", """
            package example;
            public class Input implements net.minecraft.world.item.crafting.RecipeInput {
                public int sizeReads;
                public int size() { sizeReads++; return 0; }
                public net.minecraft.world.item.ItemStack getItem(int slot) { return null; }
            }
        """)
        val stubs = mapOf(
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/core/NonNullList.java" to """
                package net.minecraft.core;
                public class NonNullList<T> extends java.util.ArrayList<T> {
                    public static <T> NonNullList<T> create() { return new NonNullList<>(); }
                    public static <T> NonNullList<T> withSize(int size, T value) { var result = new NonNullList<T>(); for(int i=0;i<size;i++) result.add(value); return result; }
                }
            """,
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public class ItemStack {
                    public static final ItemStack EMPTY = new ItemStack(0); public final int count;
                    public ItemStack(int count) { this.count=count; } public ItemStack(Object block) { this(1); }
                    public ItemStack copy() { return new ItemStack(count); }
                    public ItemStackTemplate getCraftingRemainder() { return null; }
                }
            """,
            "net/minecraft/world/item/ItemStackTemplate.java" to "package net.minecraft.world.item; public class ItemStackTemplate { public ItemStack create() { return ItemStack.EMPTY; } }",
            "net/minecraft/world/level/block/Blocks.java" to "package net.minecraft.world.level.block; public class Blocks { public static Object CRAFTING_TABLE = new Object(); }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient { public boolean isEmpty() { return false; } }",
            "net/minecraft/world/item/crafting/RecipeInput.java" to "package net.minecraft.world.item.crafting; public interface RecipeInput { int size(); net.minecraft.world.item.ItemStack getItem(int slot); }",
            "net/minecraft/world/item/crafting/RecipeSerializer.java" to "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T extends Recipe<?>> {}",
            "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T extends Recipe<?>> {}",
            "net/minecraft/world/item/crafting/RecipeBookCategory.java" to "package net.minecraft.world.item.crafting; public class RecipeBookCategory {}",
            "net/minecraft/world/item/crafting/RecipeBookCategories.java" to "package net.minecraft.world.item.crafting; public class RecipeBookCategories { public static final RecipeBookCategory CRAFTING_MISC = new RecipeBookCategory(); }",
            "net/minecraft/world/item/crafting/PlacementInfo.java" to "package net.minecraft.world.item.crafting; public class PlacementInfo { public static final PlacementInfo NOT_PLACEABLE = new PlacementInfo(); }"
        )
        stubs.forEach { (path, text) -> put(api, path, text) }
        put(api, "net/minecraft/world/item/crafting/Recipe.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.core.HolderLookup;
            public interface Recipe<I extends RecipeInput> {
                boolean matches(I input, net.minecraft.world.level.Level level);
                ItemStack assemble(I input, HolderLookup.Provider registries);
                ItemStack getResultItem(HolderLookup.Provider registries);
                boolean canCraftInDimensions(int width, int height);
                default boolean isSpecial() { return false; }
                default String getGroup() { return ""; }
                default boolean showNotification() { return true; }
                default net.minecraft.core.NonNullList<Ingredient> getIngredients() { return net.minecraft.core.NonNullList.create(); }
                RecipeSerializer<?> getSerializer(); RecipeType<?> getType();
            }
        """)
        return root to api
    }

    private fun run(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }
    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText() } }

    @Test fun `a source registered machine recipe keeps its item result outside grid placement`() {
        val (root, api) = fixture("station-policy", "package example;", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.neoforged.neoforge.registries.DeferredHolder;

            class SampleRecipe implements Recipe<Input> {
                private static final DeferredRegister<RecipeType<?>> TYPES = DeferredRegister.create(Registries.RECIPE_TYPE, "example");
                private static final DeferredHolder<RecipeType<?>, RecipeType<SampleRecipe>> PRESS =
                    TYPES.register("press", () -> new RecipeType<SampleRecipe>() {});
                public boolean matches(Input input, net.minecraft.world.level.Level world) { return input.size() == 1; }
                public boolean canCraftInDimensions(int width, int height) { return true; }
                public ItemStack getResultItem(HolderLookup.Provider registries) { return new ItemStack(3); }
                public ItemStack assemble(Input input, HolderLookup.Provider registries) { return getResultItem(registries); }
                public RecipeSerializer<?> getSerializer() { return null; }
                public RecipeType<?> getType() { return PRESS.get(); }
            }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public class Registries { public static final Object RECIPE_TYPE = new Object(); }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredHolder<R, T extends R> { public T get() { return null; } }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public static <T> DeferredRegister<T> create(Object type, String namespace) { return null; }
                public <V extends T> DeferredHolder<T,V> register(String name, java.util.function.Supplier<V> value) { return null; }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/SampleRecipe.java").readText()
        assertContains(output, "boolean isSpecial()")
        assertContains(output, "return true;")
        assertContains(output, "new ItemStack(3)")
        assertFalse(output.contains("PlacementInfo placementInfo()"), output)
    }

    @Test fun `emitted special recipes retain SDK ABI old helpers group dispatch and both assembly entry points`() {
        val (root, api) = fixture("accepted")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/BaseRecipe.java").readText()
        assertTrue(output.contains("implements Recipe<Input>, com.modporter.generated.example.v2612.recipes.LegacySpecialRecipe<Input>"), output)
        put(api, "net/minecraft/world/item/crafting/Recipe.java", """
            package net.minecraft.world.item.crafting;
            public interface Recipe<I extends RecipeInput> {
                boolean matches(I input, net.minecraft.world.level.Level level);
                net.minecraft.world.item.ItemStack assemble(I input);
                default boolean isSpecial() { return false; }
                String group(); boolean showNotification(); PlacementInfo placementInfo(); RecipeBookCategory recipeBookCategory();
                RecipeSerializer<? extends Recipe<I>> getSerializer(); RecipeType<? extends Recipe<I>> getType();
            }
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static void verify() {
                    SampleRecipe source = new SampleRecipe(); Input input = new Input();
                    net.minecraft.world.item.crafting.Recipe<Input> sdk = source;
                    if (!sdk.isSpecial() || !sdk.showNotification()) throw new AssertionError("legacy special/notification defaults changed");
                    if (!"source-group".equals(sdk.group()) || !"source-group".equals(source.getGroup()) || source.groupReads != 2) throw new AssertionError("group dispatch lost");
                    if (sdk.assemble(input).count != 7 || source.assemble(input,null).count != 7 || source.calls != 2) throw new AssertionError("assembly body changed");
                    if (source.getResultItem(null) != source.output || source.canCraftInDimensions(1,1) || !source.canCraftInDimensions(2,2)) throw new AssertionError("legacy helpers lost");
                    int reads = source.ingredientReads;
                    if (source.isIncomplete() || source.ingredientReads != reads + 2) throw new AssertionError("ingredient getter evaluation count changed");
                    int sizeReads = input.sizeReads;
                    if (source.getRemainingItems(input).size()!=0 || input.sizeReads != sizeReads + 1) throw new AssertionError("input size evaluation count changed");
                    if (sdk.placementInfo() != net.minecraft.world.item.crafting.PlacementInfo.NOT_PLACEABLE) throw new AssertionError("hidden recipe placement changed");
                }
            }
        """)
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        val classes = temp.resolve("classes").createDirectories()
        val files = listOf(root.resolve("src/main/java"), api).flatMap { dir -> Files.walk(dir).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val errors = java.io.ByteArrayOutputStream()
        assertEquals(0, compiler.run(null, errors, errors, *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()), errors.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { it.loadClass("example.Probe").getMethod("verify").invoke(null) }
    }

    @Test fun `recipes used only as policies require no crafting grid placement`() {
        val source = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            abstract class BaseRecipe implements Recipe<Input> {
                @Override public boolean matches(Input input, Level level) { return false; }
                @Override public boolean canCraftInDimensions(int width, int height) { return false; }
                @Override public ItemStack assemble(Input input, HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                @Override public ItemStack getResultItem(HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                public boolean blocks(int input) { return input == 7; }
            }
        """.trimIndent()
        for (craftingSubtype in listOf(false, true)) {
            val subtype = if (craftingSubtype) """
                package example;
                abstract class SampleRecipe extends BaseRecipe {
                    @Override public boolean matches(Input input, net.minecraft.world.level.Level level) { return true; }
                }
            """ else "package example; abstract class SampleRecipe extends BaseRecipe {}"
            val (root, api) = fixture("non-crafting-$craftingSubtype", source, subtype)
            val result = run(root, api)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val migrated = root.resolve("src/main/java/example/BaseRecipe.java").readText()
            assertEquals(!craftingSubtype, "boolean isSpecial()" in migrated, migrated)
            assertEquals(craftingSubtype, "PlacementInfo.createFromOptionals" in migrated, migrated)
            assertContains(migrated, "return input == 7;")
        }
        val action = source.replace("abstract class BaseRecipe", "record BaseRecipe()")
            .replace("return false;", "return true;")
        val (root, api) = fixture("empty-item-action-record", action, "package example; class SampleRecipe {}")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val migrated = root.resolve("src/main/java/example/BaseRecipe.java").readText()
        assertContains(migrated, "boolean isSpecial()")
        assertContains(migrated, "return ItemStack.EMPTY")
        assertFalse("PlacementInfo.createFromOptionals" in migrated, migrated)
    }

    @Test fun `a registry context only passed to project parameters nothing reads becomes null in the one-argument assembly`() {
        val passing = recipe.replace("calls++; return output.copy();", "calls++; return getResultItem(registries).copy();")
        val (root, api) = fixture("passed-on", recipeText = passing)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/SampleRecipe.java").readText()
        assertTrue("return getResultItem((net.minecraft.core.HolderLookup.Provider) null).copy();" in output, output)
        assertTrue("return getResultItem(registries).copy();" in output, output)
        // A project override reading the context it is passed refuses, as does a callee reading it.
        val reading = passing.replace("public ItemStack getResultItem(HolderLookup.Provider registries) { return output; }",
            "public ItemStack getResultItem(HolderLookup.Provider registries) { registries.toString(); return output; }")
        val (refusedRoot, refusedApi) = fixture("passed-on-read", recipeText = reading)
        val before = snapshot(refusedRoot)
        assertTrue(run(refusedRoot, refusedApi).errors.any { "consumes a registry context" in it })
        assertEquals(before, snapshot(refusedRoot))
        val subclass = passing + "\nclass Reader extends SampleRecipe { @Override public ItemStack getResultItem(HolderLookup.Provider registries) { registries.hashCode(); return output; } }"
        val (subRoot, subApi) = fixture("passed-on-override", recipeText = subclass)
        assertTrue(run(subRoot, subApi).errors.any { "consumes a registry context" in it })
    }

    @Test fun `workstation placement follows every proven static ingredient slot without hiding the recipe`() {
        for (all in listOf(true, false)) {
            val recipe = """
                package example;
                import net.minecraft.core.HolderLookup;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.item.crafting.*;
                class PlainRecipe implements Recipe<Input> {
                    public boolean matches(Input in, net.minecraft.world.level.Level level) {
                        for (int i = 0; i < ${if (all) 2 else 1}; i++) {
                            Ingredient part = Station.SLOTS[i];
                            ItemStack stack = in.getItem(i);
                            if (!part.test(stack)) { return false; }
                        }
                        return true;
                    }
                    public ItemStack assemble(Input in, HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                    public ItemStack getResultItem(HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                    public boolean canCraftInDimensions(int width, int height) { return width * height >= 2; }
                    public RecipeSerializer<?> getSerializer() { return null; }
                    public RecipeType<?> getType() { return null; }
                }
            """.trimIndent()
            val (root, api) = fixture("slots-$all", recipeText = recipe)
            put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
                package net.minecraft.world.item.crafting;
                public class Ingredient { public boolean test(net.minecraft.world.item.ItemStack s) { return false; } }
            """)
            put(root, "src/main/java/example/Station.java", """
                package example;
                import net.minecraft.world.item.crafting.Ingredient;
                class Station {
                    static final Ingredient[] SLOTS = new Ingredient[]{new Ingredient(), new Ingredient()};
                }
            """)
            val result = run(root, api)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val output = root.resolve("src/main/java/example/SampleRecipe.java").readText()
            assertEquals(all, "java.util.Arrays.stream(example.Station.SLOTS)" in output, output)
            assertFalse("boolean isSpecial()" in output, output)
            assertTrue("if (!part.test(stack))" in output, output)
        }
    }

    @Test fun `plain non-special recipe generates ingredient-backed placementInfo instead of NOT_PLACEABLE`() {
        val plain = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.NonNullList;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.RecipeType;
            class PlainRecipe implements Recipe<Input> {
                @Override public boolean matches(Input input, net.minecraft.world.level.Level level) { return false; }
                @Override public ItemStack assemble(Input input, HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                @Override public ItemStack getResultItem(HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                @Override public boolean canCraftInDimensions(int width, int height) { return true; }
                @Override public NonNullList<Ingredient> getIngredients() { return NonNullList.create(); }
                @Override public RecipeSerializer<?> getSerializer() { return null; }
                @Override public RecipeType<?> getType() { return null; }
            }
        """.trimIndent()
        val (root, api) = fixture("plain-placement", recipeText = plain)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/SampleRecipe.java").readText()
        assertTrue(output.contains("public net.minecraft.world.item.crafting.PlacementInfo placementInfo()"), output)
        assertTrue(output.contains("PlacementInfo.createFromOptionals("), output)
    }

    @Test fun `registry consumption visibility overrides and target metadata collisions refuse all Java writes`() {
        val variants = listOf(
            recipe.replace("calls++;", "registries.toString(); calls++;"),
            recipe.replace("int calls;", "int calls; @Override public boolean isSpecial() { return false; }"),
            recipe.replace("int calls;", "int calls; public String group() { return \"other\"; }"),
            recipe.replace("int calls;", "int calls; public ItemStack assemble(Input input) { return output; }"))
        for ((index, text) in variants.withIndex()) {
            val (root, api) = fixture("refused-$index", recipeText=text)
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.isNotEmpty(), "unsupported recipe accepted")
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun `special recipe with non-null wildcard getSerializer return adds unchecked cast and SuppressWarnings`() {
        val special = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.RecipeType;
            class WildcardSpecialRecipe implements Recipe<Input> {
                static final RecipeSerializer<?> SERIALIZER = null;
                static final RecipeType<?> TYPE = null;
                @Override public boolean isSpecial() { return true; }
                @Override public boolean matches(Input input, net.minecraft.world.level.Level level) { return false; }
                @Override public ItemStack assemble(Input input, HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                @Override public ItemStack getResultItem(HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                @Override public boolean canCraftInDimensions(int width, int height) { return true; }
                @Override public RecipeSerializer<?> getSerializer() { return SERIALIZER; }
                @Override public RecipeType<?> getType() { return TYPE; }
            }
        """.trimIndent()
        val (root, api) = fixture("wildcard-special", recipeText = special)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/SampleRecipe.java").readText()
        assertTrue(output.contains("@SuppressWarnings(\"unchecked\")"), output)
        assertTrue(output.contains("(net.minecraft.world.item.crafting.RecipeSerializer<? extends"), output)
        assertTrue(output.contains("(SERIALIZER)"), output)
        assertTrue(output.contains("(net.minecraft.world.item.crafting.RecipeType<? extends"), output)
        assertTrue(output.contains("(TYPE)"), output)
    }

    @Test fun `special recipe getSerializer widens RecipeSerializer of Recipe wildcard before narrowing`() {
        val special = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.RecipeType;
            class InvariantSerializerRecipe implements Recipe<Input> {
                static RecipeSerializer<Recipe<?>> registered(Object s) { return null; }
                static final Object SERIALIZER = new Object();
                static final RecipeType<?> TYPE = null;
                @Override public boolean isSpecial() { return true; }
                @Override public boolean matches(Input input, net.minecraft.world.level.Level level) { return false; }
                @Override public ItemStack assemble(Input input, HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                @Override public ItemStack getResultItem(HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                @Override public boolean canCraftInDimensions(int width, int height) { return true; }
                @Override public RecipeSerializer<?> getSerializer() { return registered(SERIALIZER); }
                @Override public RecipeType<?> getType() { return TYPE; }
            }
        """.trimIndent()
        val (root, api) = fixture("invariant-serializer-special", recipeText = special)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/SampleRecipe.java").readText()
        assertTrue(output.contains("(net.minecraft.world.item.crafting.RecipeSerializer<?>) (registered(SERIALIZER))"), output)

        // Verify the rewritten cast compiles cleanly with real javac against invariant RecipeSerializer<T>.
        val javac = assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        val classes = temp.resolve("invariant-serializer-classes").createDirectories()
        val targetApi = temp.resolve("invariant-serializer-target-api").createDirectories()
        put(targetApi, "net/minecraft/world/item/crafting/RecipeInput.java", "package net.minecraft.world.item.crafting; public interface RecipeInput {}")
        put(targetApi, "net/minecraft/world/item/crafting/Recipe.java", "package net.minecraft.world.item.crafting; public interface Recipe<I extends RecipeInput> { RecipeSerializer<? extends Recipe<I>> getSerializer(); }")
        put(targetApi, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T extends Recipe<?>> {}")
        val checkFile = put(targetApi, "example/CastCheck.java", """
            package example;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeInput;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class CastCheck implements Recipe<RecipeInput> {
                static RecipeSerializer<Recipe<?>> registered(Object s) { return null; }
                @Override @SuppressWarnings("unchecked")
                public RecipeSerializer<? extends Recipe<RecipeInput>> getSerializer() {
                    return (RecipeSerializer<? extends Recipe<RecipeInput>>) (RecipeSerializer<?>) (registered(this));
                }
            }
        """.trimIndent())
        val diag = java.io.ByteArrayOutputStream()
        val allFiles = java.nio.file.Files.walk(targetApi).use { s -> s.filter { it.extension == "java" }.map { it.toString() }.toList() }
        assertTrue(checkFile.exists())
        assertEquals(0, javac.run(null, diag, diag, *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + allFiles).toTypedArray()),
            diag.toString("UTF-8"))
    }
}

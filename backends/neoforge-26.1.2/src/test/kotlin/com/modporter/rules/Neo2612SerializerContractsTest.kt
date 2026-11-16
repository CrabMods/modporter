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

class Neo2612SerializerContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(text.trimIndent())
    }
    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }
    private val serializer = """
        package example.codec;
        import com.mojang.serialization.MapCodec;
        import net.minecraft.network.RegistryFriendlyByteBuf;
        import net.minecraft.network.codec.StreamCodec;
        import net.minecraft.world.item.crafting.Recipe;
        import net.minecraft.world.item.crafting.RecipeSerializer;
        public class SourceSerializer<T extends Recipe<?>> implements RecipeSerializer<T> {
            public static int instances;
            private int calls;
            private final MapCodec<T> map;
            private final StreamCodec<RegistryFriendlyByteBuf, T> stream;
            public SourceSerializer(Class<T> type) { instances++; map = new MapCodec<>(); stream = new StreamCodec<>(); }
            @Override public MapCodec<T> codec() { return map; }
            @Override public StreamCodec<RegistryFriendlyByteBuf, T> streamCodec() { return stream; }
            public String toJson(Object recipe) { return "source-" + instances + "-" + (++calls); }
        }
    """.trimIndent()

    private fun fixture(label: String, helper: String = serializer, escape: String = ""): Pair<Path, Path> {
        val root = temp.resolve(label).createDirectories()
        val api = temp.resolve("api")
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "com/mojang/serialization/MapCodec.java", "package com.mojang.serialization; public class MapCodec<T> {}")
        put(api, "net/minecraft/network/codec/StreamCodec.java", "package net.minecraft.network.codec; public class StreamCodec<B,T> {}")
        put(api, "net/minecraft/network/RegistryFriendlyByteBuf.java", "package net.minecraft.network; public class RegistryFriendlyByteBuf {}")
        put(api, "net/minecraft/world/item/crafting/Recipe.java", "package net.minecraft.world.item.crafting; public interface Recipe<T> {}")
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public interface RecipeSerializer<T extends Recipe<?>> {
                com.mojang.serialization.MapCodec<T> codec();
                net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf,T> streamCodec();
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredHolder<R,I extends R> implements java.util.function.Supplier<I> {
                private java.util.function.Supplier<I> factory; private I value;
                public DeferredHolder(java.util.function.Supplier<I> factory) { this.factory=factory; }
                public I get() { if (factory != null) { value=factory.get(); factory=null; } return value; }
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<R> {
                public <I extends R> DeferredHolder<R,I> register(String name, java.util.function.Supplier<I> factory) { return new DeferredHolder<>(factory); }
            }
        """)
        put(root, "src/main/java/example/codec/SourceSerializer.java", helper)
        put(root, "src/main/java/example/recipe/ExampleRecipe.java", "package example.recipe; public class ExampleRecipe implements net.minecraft.world.item.crafting.Recipe<Object> {}")
        put(root, "src/main/java/example/Registry.java", """
            package example;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import example.codec.SourceSerializer;
            import example.recipe.ExampleRecipe;
            public class Registry {
                static final DeferredRegister<RecipeSerializer<?>> REG = new DeferredRegister<>();
                public static final DeferredHolder<RecipeSerializer<?>, SourceSerializer<ExampleRecipe>> VALUE = REG.register("example", () -> new SourceSerializer<ExampleRecipe>(ExampleRecipe.class));
                public static RecipeSerializer<?> value() { return VALUE.get(); }
                $escape
            }
        """)
        put(root, "src/main/java/example/client/Caller.java", """
            package example.client;
            import example.Registry;
            public class Caller { public static String dump(Object data) { return Registry.VALUE.get().toJson(data); } }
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

    @Test fun `native record keeps one original helper and cross-file custom codec methods`() {
        val (root, api) = fixture("accepted")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val caller = root.resolve("src/main/java/example/client/Caller.java").readText()
        assertTrue(caller.contains("example.codec.SourceSerializer<example.recipe.ExampleRecipe>"), caller)
        // Compile and execute the emitted source against the changed record ABI.
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public record RecipeSerializer<T extends Recipe<?>>(com.mojang.serialization.MapCodec<T> codec,
                net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf,T> streamCodec) {}
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static void verify() {
                    if (example.codec.SourceSerializer.instances != 0) throw new AssertionError("eager factory");
                    Object first = Registry.value();
                    if (first != Registry.value() || example.codec.SourceSerializer.instances != 1) throw new AssertionError("constructor or record identity");
                    if (!"source-1-1".equals(example.client.Caller.dump(null)) || !"source-1-2".equals(example.client.Caller.dump(null))) throw new AssertionError("helper identity or custom method lost");
                    var source = com.modporter.generated.example.v2612.recipes.LegacyRecipeBindings.<example.codec.SourceSerializer<?>>source(Registry.value());
                    if (Registry.value().codec() != source.codec() || Registry.value().streamCodec() != source.streamCodec()) throw new AssertionError("codec identity changed");
                }
            }
        """)
        val classes = temp.resolve("classes").createDirectories()
        val files = listOf(root.resolve("src/main/java"), api).flatMap { dir -> Files.walk(dir).use { it.filter { path -> path.extension == "java" }.toList() } }
        val compiler = ToolProvider.getSystemJavaCompiler()
        assertNotNull(compiler)
        val diagnostics = java.io.ByteArrayOutputStream()
        val args = listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }
        assertEquals(0, compiler.run(null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null)
        }
    }

    @Test fun `dynamic codec getters unregistered construction and escaped helper types refuse atomically`() {
        val cases = listOf(
            serializer.replace("return map;", "return new MapCodec<>();") to "",
            serializer to "static Object escaped() { return new SourceSerializer<ExampleRecipe>(ExampleRecipe.class); }",
            serializer to "static SourceSerializer<ExampleRecipe> escaped;")
        for ((index, value) in cases.withIndex()) {
            val (root, api) = fixture("refused-$index", value.first, value.second)
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.isNotEmpty(), "unsupported serializer shape accepted")
            assertEquals(before, snapshot(root))
        }
    }
}

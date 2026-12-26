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

    private fun run(root: Path, api: Path, closure: (Path) -> List<Path> = { error("no 26.1.2 runtime closure in this test") }): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        // The pipeline order: the API pass records static field obligations, the proof pass resolves the closure later.
        val obligations = com.modporter.rules.neoforge1211to2612.Neo2612StaticFieldObligations()
        val api = Neo2612ApiTypesPass(context, { config }, { solver }, staticFields = obligations).apply(root)
        if (api.errors.isNotEmpty()) return api
        val proof = com.modporter.rules.neoforge1211to2612.Neo2612StaticFieldProofPass(obligations, closure).apply(root)
        return api.copy(errors = api.errors + proof.errors, notes = api.notes + proof.notes)
    }

    private fun javac(sources: List<Path>, classes: Path) {
        classes.createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        val args = listOf("-encoding", "UTF-8", "-d", classes.toString()) + sources.map { it.toString() }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString("UTF-8"))
    }
    private fun javaFiles(vararg dirs: Path) = dirs.flatMap { dir -> Files.walk(dir).use { it.filter { path -> path.extension == "java" }.toList() } }

    /**
     * An abstract root without getters (its SDK interface declared them), a subclass whose getters build a new codec
     * on every call from a library's non-final static field, a `this` getter of a final field, bound method
     * references and a builder lambda; the holder names the root with the subclass's arguments.
     */
    private fun hierarchy(label: String, codec: String = "RecordCodecBuilder.mapCodec(inst -> inst.group(Keys.KEY_CODEC.fieldOf(\"biome\")).apply(inst, this.getFactory()))"): Pair<Path, Path> {
        val (root, api) = fixture(label)
        root.resolve("src/main/java/example/client/Caller.java").deleteExisting()
        root.resolve("src/main/java/example/codec/SourceSerializer.java").deleteExisting()
        put(api, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public class Codec<A> { public MapCodec<A> fieldOf(String name) { return new MapCodec<>(); } }")
        put(api, "com/mojang/serialization/codecs/RecordCodecBuilder.java", """
            package com.mojang.serialization.codecs;
            public final class RecordCodecBuilder {
                public static final class Instance<O> { public <A> com.mojang.datafixers.Products.P1<A> group(com.mojang.serialization.MapCodec<A> first) { return new com.mojang.datafixers.Products.P1<>(); } }
                public static <O> com.mojang.serialization.MapCodec<O> mapCodec(java.util.function.Function<Instance<O>, com.mojang.serialization.MapCodec<O>> builder) { return builder.apply(new Instance<>()); }
            }
        """)
        put(api, "com/mojang/datafixers/Products.java", """
            package com.mojang.datafixers;
            public final class Products { public static final class P1<A> {
                public <O> com.mojang.serialization.MapCodec<O> apply(Object instance, java.util.function.Function<A, O> factory) { return new com.mojang.serialization.MapCodec<>(); } } }
        """)
        put(api, "net/minecraft/network/codec/StreamCodec.java", """
            package net.minecraft.network.codec;
            public class StreamCodec<B,T> { public static <B,T> StreamCodec<B,T> of(java.util.function.BiConsumer<B,T> encoder, java.util.function.Function<B,T> decoder) { return new StreamCodec<>(); } }
        """)
        put(api, "example/lib/Keys.java", "package example.lib; public class Keys { public static com.mojang.serialization.Codec<String> KEY_CODEC = new com.mojang.serialization.Codec<>(); }")
        put(root, "src/main/java/example/codec/BanSerializer.java", """
            package example.codec;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public abstract class BanSerializer<T, F extends Recipe<?>> implements RecipeSerializer<F> {
                public static int instances;
                private final java.util.function.Function<T, F> factory;
                public BanSerializer(java.util.function.Function<T, F> factory) { this.factory = factory; instances++; }
                public java.util.function.Function<T, F> getFactory() { return this.factory; }
                public void toNetwork(RegistryFriendlyByteBuf buffer, F recipe) {}
                public interface Baker<T> {}
            }
        """)
        put(root, "src/main/java/example/recipe/BanRecipe.java", """
            package example.recipe;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import example.codec.BanSerializer;
            import example.lib.Keys;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            public class BanRecipe implements net.minecraft.world.item.crafting.Recipe<Object> {
                public static class Serializer extends BanSerializer<String, BanRecipe> {
                    public Serializer() { super(value -> new BanRecipe()); }
                    @Override public MapCodec<BanRecipe> codec() { return $codec; }
                    @Override public StreamCodec<RegistryFriendlyByteBuf, BanRecipe> streamCodec() { return StreamCodec.of(this::toNetwork, this::fromNetwork); }
                    public BanRecipe fromNetwork(RegistryFriendlyByteBuf buffer) { return new BanRecipe(); }
                }
            }
        """)
        put(root, "src/main/java/example/Registry.java", """
            package example;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import example.codec.BanSerializer;
            import example.recipe.BanRecipe;
            public class Registry {
                static final DeferredRegister<RecipeSerializer<?>> REG = new DeferredRegister<>();
                public static final DeferredHolder<RecipeSerializer<?>, BanSerializer<String, BanRecipe>> BAN = REG.register("ban", BanRecipe.Serializer::new);
                static BanSerializer.Baker<String> baker;
                public static RecipeSerializer<?> value() { return BAN.get(); }
                public static boolean same(RecipeSerializer<?> other) { return other == BAN.get(); }
                public static boolean passed() { return same(BAN.get()); }
            }
        """)
        return root to api
    }

    @Test fun `subclass hierarchy with pure per-call getters registers one native record from the registered object`() {
        val (root, api) = hierarchy("hierarchy")
        val runtime = temp.resolve("hierarchy-runtime")
        javac(javaFiles(api), runtime)
        val result = run(root, api) { listOf(runtime) }
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val registry = root.resolve("src/main/java/example/Registry.java").readText()
        assertTrue(registry.contains("() -> new BanRecipe.Serializer().modporterNativeSerializer()"), registry)
        assertTrue(registry.contains("DeferredHolder<RecipeSerializer<?>, net.minecraft.world.item.crafting.RecipeSerializer<example.recipe.BanRecipe>>"), registry)
        val base = root.resolve("src/main/java/example/codec/BanSerializer.java").readText()
        assertFalse(base.contains("implements RecipeSerializer"), base)
        assertTrue(base.contains("public abstract com.mojang.serialization.MapCodec<F> codec();"), base)
        assertTrue(result.notes.any { it.section == "Static field immutability" && it.text.startsWith("example.lib.Keys.KEY_CODEC: no putstatic") }, result.notes.toString())
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public record RecipeSerializer<T extends Recipe<?>>(com.mojang.serialization.MapCodec<T> codec,
                net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf,T> streamCodec) {}
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static void verify() {
                    if (example.codec.BanSerializer.instances != 0) throw new AssertionError("eager factory");
                    Object first = Registry.value();
                    if (first != Registry.value() || example.codec.BanSerializer.instances != 1) throw new AssertionError("constructor or record identity");
                    var source = com.modporter.generated.example.v2612.recipes.LegacyRecipeBindings.<example.recipe.BanRecipe.Serializer>source(Registry.value());
                    if (source.getFactory().apply("x") == null || Registry.value().codec() == null || Registry.value().streamCodec() == null) throw new AssertionError("codecs");
                    if (!Registry.passed()) throw new AssertionError("identity comparison");
                }
            }
        """)
        val classes = temp.resolve("hierarchy-classes")
        javac(javaFiles(root.resolve("src/main/java"), api), classes)
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null)
        }
    }

    @Test fun `a library write of the static field or an impure getter refuses atomically`() {
        // A library method that reassigns the field after class initialization.
        val (written, writtenApi) = hierarchy("written")
        put(writtenApi, "example/lib/Reset.java", "package example.lib; public class Reset { public static void reset() { Keys.KEY_CODEC = null; } }")
        val runtime = temp.resolve("written-runtime")
        javac(javaFiles(writtenApi), runtime)
        val refused = run(written, writtenApi) { listOf(runtime) }
        assertTrue(refused.errors.any { it.contains("may be written after class initialization") && it.contains("Reset") }, refused.errors.joinToString())
        // A project source write refuses before the API pass changes anything.
        val (sourced, sourcedApi) = hierarchy("sourced")
        put(sourced, "src/main/java/example/Reset.java", "package example; public class Reset { static void reset() { example.lib.Keys.KEY_CODEC = null; } }")
        val before = snapshot(sourced)
        assertTrue(run(sourced, sourcedApi) { error("not reached") }.errors.any { it.contains("example.Reset:1") && it.contains("assigns example.lib.Keys.KEY_CODEC") })
        assertEquals(before, snapshot(sourced))
        // Reflection: the field name as a string next to a reflective write API.
        val (reflected, reflectedApi) = hierarchy("reflected")
        put(reflectedApi, "example/lib/Hack.java", """
            package example.lib;
            public class Hack { public static void reset(Class<?> owner) throws Exception { var field = owner.getDeclaredField("KEY_CODEC"); field.setAccessible(true); field.set(null, null); } }
        """)
        val reflectedRuntime = temp.resolve("reflected-runtime")
        javac(javaFiles(reflectedApi), reflectedRuntime)
        assertTrue(run(reflected, reflectedApi) { listOf(reflectedRuntime) }.errors.any { it.contains("reflective write API") })
        // Without a resolvable 26.1.2 runtime closure nothing is proven.
        val (unresolved, unresolvedApi) = hierarchy("unresolved")
        assertTrue(run(unresolved, unresolvedApi).errors.any { it.contains("no 26.1.2 runtime closure") })
        // A getter that calls outside the codec library.
        val (impure, impureApi) = hierarchy("impure", "example.lib.Keys.make()")
        put(impureApi, "example/lib/Keys.java", "package example.lib; public class Keys { public static com.mojang.serialization.MapCodec<example.recipe.BanRecipe> make() { return null; } }")
        val impureBefore = snapshot(impure)
        assertTrue(run(impure, impureApi).errors.any { it.contains("is not a pure function of immutable state") && it.contains("make()") })
        assertEquals(impureBefore, snapshot(impure))
    }

    @Test fun `a source pure codec factory over this method references is one codec per registered object`() {
        val codecs = """
            package example.codec;
            public final class Codecs {
                private Codecs() {}
                public static <T> com.mojang.serialization.MapCodec<T> codec(java.util.function.BiConsumer<net.minecraft.network.RegistryFriendlyByteBuf, T> writer) {
                    return new com.mojang.serialization.MapCodec<>() {
                        public void write(net.minecraft.network.RegistryFriendlyByteBuf buffer, T value) { writer.accept(buffer, value); }
                    };
                }
                public static <T> net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, T> stream(
                        java.util.function.BiConsumer<net.minecraft.network.RegistryFriendlyByteBuf, T> writer,
                        java.util.function.Function<net.minecraft.network.RegistryFriendlyByteBuf, T> reader) {
                    return net.minecraft.network.codec.StreamCodec.of(writer::accept, buffer -> reader.apply(buffer));
                }
                public static <T> com.mojang.serialization.MapCodec<T> counted(java.util.function.BiConsumer<net.minecraft.network.RegistryFriendlyByteBuf, T> writer) {
                    calls++;
                    return null;
                }
                static int calls;
            }
        """
        val (root, api) = hierarchy("factory", "example.codec.Codecs.codec(this::toNetwork)")
        put(root, "src/main/java/example/codec/Codecs.java", codecs)
        val recipe = root.resolve("src/main/java/example/recipe/BanRecipe.java")
        recipe.writeText(recipe.readText().replace("return StreamCodec.of(this::toNetwork, this::fromNetwork);",
            "return example.codec.Codecs.stream(this::toNetwork, this::fromNetwork);"))
        val runtime = temp.resolve("factory-runtime")
        javac(javaFiles(api), runtime)
        val result = run(root, api) { listOf(runtime) }
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        // A factory with an effect, and a bound method reading a non-final field of this, refuse.
        val (effect, effectApi) = hierarchy("factoryEffect", "example.codec.Codecs.counted(this::toNetwork)")
        put(effect, "src/main/java/example/codec/Codecs.java", codecs)
        assertTrue(run(effect, effectApi) { listOf(runtime) }.errors.any { it.contains("is not a pure creation: a body that is not one return") })
        val (bound, boundApi) = hierarchy("factoryBound", "example.codec.Codecs.codec(this::toNetwork)")
        put(bound, "src/main/java/example/codec/Codecs.java", codecs)
        val serializer = bound.resolve("src/main/java/example/codec/BanSerializer.java")
        serializer.writeText(serializer.readText().replace("public void toNetwork(RegistryFriendlyByteBuf buffer, F recipe) {}",
            "private int written; public void toNetwork(RegistryFriendlyByteBuf buffer, F recipe) { buffer.hashCode(); if (written > 0) {} }"))
        val before = snapshot(bound)
        assertTrue(run(bound, boundApi) { listOf(runtime) }.errors.any { it.contains("reading the non-final field `written`") })
        assertEquals(before, snapshot(bound))
    }

    @Test fun `a removed library serializer base becomes the generated legacy base of its subclasses`() {
        val (root, api) = fixture("legacy")
        root.resolve("src/main/java/example/client/Caller.java").deleteExisting()
        root.resolve("src/main/java/example/codec/SourceSerializer.java").deleteExisting()
        put(api, "com/aetherteam/nitrogen/recipe/serializer/BlockStateRecipeSerializer.java", """
            package com.aetherteam.nitrogen.recipe.serializer;
            import net.minecraft.world.item.crafting.Recipe;
            public class BlockStateRecipeSerializer<T extends Recipe<?>> implements net.minecraft.world.item.crafting.RecipeSerializer<T> {
                private final com.mojang.serialization.MapCodec<T> mapCodec = new com.mojang.serialization.MapCodec<>();
                private final net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, T> streamCodec = new net.minecraft.network.codec.StreamCodec<>();
                public BlockStateRecipeSerializer(java.util.function.Supplier<T> factory) {}
                public com.mojang.serialization.MapCodec<T> codec() { return mapCodec; }
                public net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, T> streamCodec() { return streamCodec; }
            }
        """)
        put(root, "src/main/java/example/recipe/ExampleRecipe.java", """
            package example.recipe;
            import com.aetherteam.nitrogen.recipe.serializer.BlockStateRecipeSerializer;
            public class ExampleRecipe implements net.minecraft.world.item.crafting.Recipe<Object> {
                public static class Serializer extends BlockStateRecipeSerializer<ExampleRecipe> {
                    public Serializer() { super(ExampleRecipe::new); }
                }
            }
        """)
        put(root, "src/main/java/example/Registry.java", """
            package example;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import com.aetherteam.nitrogen.recipe.serializer.BlockStateRecipeSerializer;
            import example.recipe.ExampleRecipe;
            public class Registry {
                static final DeferredRegister<RecipeSerializer<?>> REG = new DeferredRegister<>();
                public static final DeferredHolder<RecipeSerializer<?>, BlockStateRecipeSerializer<ExampleRecipe>> VALUE = REG.register("example", ExampleRecipe.Serializer::new);
                public static RecipeSerializer<?> value() { return VALUE.get(); }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val recipe = root.resolve("src/main/java/example/recipe/ExampleRecipe.java").readText()
        assertTrue(recipe.contains("import com.modporter.generated.example.v2612.recipes.LegacyBlockStateRecipeSerializer;") &&
            recipe.contains("extends LegacyBlockStateRecipeSerializer<ExampleRecipe>"), recipe)
        val registry = root.resolve("src/main/java/example/Registry.java").readText()
        assertTrue(registry.contains("() -> new ExampleRecipe.Serializer().modporterNativeSerializer()") &&
            registry.contains("DeferredHolder<RecipeSerializer<?>, net.minecraft.world.item.crafting.RecipeSerializer<example.recipe.ExampleRecipe>>"), registry)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyBlockStateRecipeSerializer.java")
        assertTrue(generated.readText().startsWith("// SPDX-License-Identifier: Apache-2.0\npackage com.modporter.generated.example.v2612.recipes;"))
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeBindings.java").exists())
        // The api-types.json rename cites the template this contract emits.
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockStateRecipeSerializer.java.template")).readBytes()
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(template).joinToString("") { "%02x".format(it) }
        val delta = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/api-types.json")).bufferedReader().readText()
        assertTrue(delta.contains("\"to\": \"com.modporter.generated.@MODID@.v2612.recipes.LegacyBlockStateRecipeSerializer\"") && delta.contains(sha), sha)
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

    @Test fun `a registered serializer singleton binds once after its codecs initialize and rejects escaped values`() {
        val (root, api) = fixture("singleton", """
            package example.codec;
            import example.recipe.ExampleRecipe;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import com.mojang.serialization.MapCodec;
            public class SourceSerializer implements RecipeSerializer<ExampleRecipe> {
                public static final SourceSerializer INSTANCE = new SourceSerializer();
                public static final MapCodec<ExampleRecipe> MAP = new MapCodec<>();
                public static final StreamCodec<RegistryFriendlyByteBuf, ExampleRecipe> STREAM = new StreamCodec<>();
                @Override public MapCodec<ExampleRecipe> codec() { return MAP; }
                @Override public StreamCodec<RegistryFriendlyByteBuf, ExampleRecipe> streamCodec() { return STREAM; }
            }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public class Registries { public static final Object RECIPE_SERIALIZER = new Object(); }
        """)
        put(api, "net/neoforged/neoforge/registries/RegisterEvent.java", """
            package net.neoforged.neoforge.registries;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class RegisterEvent {
                public RecipeSerializer<?> stored;
                public interface RegisterHelper { void register(String id, RecipeSerializer<?> value); }
                public void register(Object key, java.util.function.Consumer<RegisterHelper> action) {
                    action.accept((id, value) -> stored = value);
                }
            }
        """)
        put(root, "src/main/java/example/Registry.java", """
            package example;
            import example.codec.SourceSerializer;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.RegisterEvent;
            public class Registry {
                public static void bind(RegisterEvent event) {
                    event.register(Registries.RECIPE_SERIALIZER, helper -> {
                        helper.register("demo", SourceSerializer.INSTANCE);
                    });
                }
            }
        """)
        put(root, "src/main/java/example/recipe/ExampleRecipe.java", """
            package example.recipe;
            import example.codec.SourceSerializer;
            import net.minecraft.world.item.crafting.*;
            public class ExampleRecipe implements Recipe<Object> {
                public RecipeSerializer<?> getSerializer() { return SourceSerializer.INSTANCE; }
            }
        """)
        val caller = put(root, "src/main/java/example/client/Caller.java", """
            package example.client;
            import example.codec.SourceSerializer;
            public class Caller { Object leak() { return SourceSerializer.INSTANCE; } }
        """)
        val before = snapshot(root)
        val refused = run(root, api)
        assertTrue(refused.errors.any { "directly registered source factory" in it }, refused.errors.joinToString())
        assertEquals(before, snapshot(root))
        caller.writeText("package example.client; public class Caller {}")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public record RecipeSerializer<T extends Recipe<?>>(com.mojang.serialization.MapCodec<T> codec,
                net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf,T> streamCodec) {}
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static void verify() {
                    var event = new net.neoforged.neoforge.registries.RegisterEvent();
                    Registry.bind(event);
                    var record = new example.recipe.ExampleRecipe().getSerializer();
                    if (record != event.stored || record.codec() == null || record.streamCodec() == null)
                        throw new AssertionError("early codec access or multiple records");
                    if (record.codec() != example.codec.SourceSerializer.MAP ||
                        record.streamCodec() != example.codec.SourceSerializer.STREAM)
                        throw new AssertionError("different codecs");
                }
            }
        """)
        val classes = temp.resolve("singleton-classes")
        javac(javaFiles(api, root.resolve("src/main/java")), classes)
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null)
        }
    }

    @Test fun `nested serializer with static codecs registered by constructor reference keeps codec identity`() =
        staticReference(false)

    @Test fun `SDK serializer supplier still exposes the exact registered native serializer`() =
        staticReference(true)

    private fun staticReference(supplierView: Boolean) {
        val (root, api) = fixture("static-reference-$supplierView")
        // Replace the generic helper registration with a nested static helper registered by `Helper::new`.
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<R> {
                public <I extends R> DeferredHolder<R,I> register(String name, java.util.function.Supplier<I> factory) { return new DeferredHolder<>(factory); }
                public <I extends R> DeferredHolder<R,I> register(String name, java.util.function.Function<String, ? extends I> factory) { return new DeferredHolder<>(() -> factory.apply(name)); }
            }
        """)
        root.resolve("src/main/java/example/client/Caller.java").deleteExisting()
        root.resolve("src/main/java/example/codec/SourceSerializer.java").deleteExisting()
        put(root, "src/main/java/example/recipe/ExampleRecipe.java", """
            package example.recipe;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class ExampleRecipe implements net.minecraft.world.item.crafting.Recipe<Object> {
                public static int instances;
                public static class Serializer implements RecipeSerializer<ExampleRecipe> {
                    private static final MapCodec<ExampleRecipe> CODEC = make(Serializer::decode);
                    private static final StreamCodec<RegistryFriendlyByteBuf, ExampleRecipe> STREAM_CODEC = new StreamCodec<>();
                    public Serializer() { instances++; }
                    @Override public MapCodec<ExampleRecipe> codec() { return CODEC; }
                    @Override public StreamCodec<RegistryFriendlyByteBuf, ExampleRecipe> streamCodec() { return Serializer.STREAM_CODEC; }
                    private static ExampleRecipe decode(String value) { return new ExampleRecipe(); }
                    private static MapCodec<ExampleRecipe> make(java.util.function.Function<String, ExampleRecipe> decoder) { return new MapCodec<>(); }
                }
            }
        """)
        put(root, "src/main/java/example/Registry.java", """
            package example;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import example.recipe.ExampleRecipe;
            public class Registry {
                static final DeferredRegister<RecipeSerializer<?>> REG = new DeferredRegister<>();
                public static final ${if (supplierView) "java.util.function.Supplier<RecipeSerializer<?>>" else "DeferredHolder<RecipeSerializer<?>, ExampleRecipe.Serializer>"} VALUE = REG.register("example", ExampleRecipe.Serializer::new);
                public static RecipeSerializer<?> value() { return VALUE.get(); }
                public static Object key() { return net.minecraft.core.registries.BuiltInRegistries.RECIPE_SERIALIZER.getKey(VALUE.get()); }
            }
        """)
        put(api, "net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> { Object getKey(T value); }")
        put(api, "net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            public class BuiltInRegistries { public static net.minecraft.core.Registry<net.minecraft.world.item.crafting.RecipeSerializer<?>> RECIPE_SERIALIZER; }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val registry = root.resolve("src/main/java/example/Registry.java").readText()
        assertTrue(registry.contains("() -> new ExampleRecipe.Serializer().modporterNativeSerializer()"), registry)
        val holder = if (supplierView) "java.util.function.Supplier<RecipeSerializer<?>>"
                     else "DeferredHolder<RecipeSerializer<?>, net.minecraft.world.item.crafting.RecipeSerializer<example.recipe.ExampleRecipe>>"
        assertTrue(registry.contains(holder), registry)
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public record RecipeSerializer<T extends Recipe<?>>(com.mojang.serialization.MapCodec<T> codec,
                net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf,T> streamCodec) {}
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static void verify() {
                    if (example.recipe.ExampleRecipe.instances != 0) throw new AssertionError("eager factory");
                    Object first = Registry.value();
                    if (first != Registry.value() || example.recipe.ExampleRecipe.instances != 1) throw new AssertionError("constructor or record identity");
                    var source = com.modporter.generated.example.v2612.recipes.LegacyRecipeBindings.<example.recipe.ExampleRecipe.Serializer>source(Registry.value());
                    if (Registry.value().codec() != source.codec() || Registry.value().streamCodec() != source.streamCodec()) throw new AssertionError("codec identity changed");
                }
            }
        """)
        val classes = temp.resolve("static-classes").createDirectories()
        val files = listOf(root.resolve("src/main/java"), api).flatMap { dir -> Files.walk(dir).use { it.filter { path -> path.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        val args = listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null)
        }
    }

    /**
     * An enum registering in its constructor: a factory constructor hands a supplier lambda to the registering constructor
     * through `this(...)`, and an enum constant passes a constructor reference; the holder field is SDK-typed.
     */
    private fun enumRegistration(label: String, register: String = "serializerObject = Registers.REG.register(name, supplier);", extra: String = ""): Pair<Path, Path> {
        val (root, api) = fixture(label)
        root.resolve("src/main/java/example/client/Caller.java").deleteExisting()
        put(root, "src/main/java/example/Registry.java", "package example; public class Registry {}")
        put(root, "src/main/java/example/codec/Plain.java", """
            package example.codec;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import example.recipe.ExampleRecipe;
            public class Plain implements RecipeSerializer<ExampleRecipe> {
                public static int instances;
                private final MapCodec<ExampleRecipe> map = new MapCodec<>();
                private final StreamCodec<RegistryFriendlyByteBuf, ExampleRecipe> stream = new StreamCodec<>();
                public Plain() { instances++; }
                @Override public MapCodec<ExampleRecipe> codec() { return map; }
                @Override public StreamCodec<RegistryFriendlyByteBuf, ExampleRecipe> streamCodec() { return stream; }
            }
        """)
        put(root, "src/main/java/example/Types.java", """
            package example;
            import java.util.function.Supplier;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import example.codec.Plain;
            import example.codec.SourceSerializer;
            import example.recipe.ExampleRecipe;
            public enum Types {
                FIRST(ExampleRecipe.class),
                SECOND(Plain::new);
                private final DeferredHolder<RecipeSerializer<?>, RecipeSerializer<?>> serializerObject;
                Types(Supplier<RecipeSerializer<?>> supplier) {
                    String name = name().toLowerCase();
                    $register
                }
                Types(Class<ExampleRecipe> type) {
                    this(() -> new SourceSerializer<>(type));
                }
                public RecipeSerializer<?> serializer() { return serializerObject.get(); }
                $extra
                private static class Registers { static final DeferredRegister<RecipeSerializer<?>> REG = new DeferredRegister<>(); }
            }
        """)
        return root to api
    }

    @Test fun `a supplier reaching the register through enum constructors registers the native record`() {
        val (root, api) = enumRegistration("enum-flow")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val types = root.resolve("src/main/java/example/Types.java").readText()
        assertTrue(types.contains("this(() -> new SourceSerializer<>(type).modporterNativeSerializer());"), types)
        assertTrue(types.contains("SECOND(() -> new Plain().modporterNativeSerializer())"), types)
        assertTrue(types.contains("private final DeferredHolder<RecipeSerializer<?>, RecipeSerializer<?>> serializerObject;"), types)
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public record RecipeSerializer<T extends Recipe<?>>(com.mojang.serialization.MapCodec<T> codec,
                net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf,T> streamCodec) {}
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            import com.modporter.generated.example.v2612.recipes.LegacyRecipeBindings;
            public class Probe {
                public static void verify() {
                    if (example.codec.Plain.instances != 0 || example.codec.SourceSerializer.instances != 0) throw new AssertionError("eager factory");
                    Object first = Types.FIRST.serializer();
                    if (first != Types.FIRST.serializer() || example.codec.SourceSerializer.instances != 1) throw new AssertionError("registered identity");
                    example.codec.SourceSerializer<?> source = LegacyRecipeBindings.<example.codec.SourceSerializer<?>>source(Types.FIRST.serializer());
                    if (Types.FIRST.serializer().codec() != source.codec() || Types.FIRST.serializer().streamCodec() != source.streamCodec()) throw new AssertionError("source codecs");
                    example.codec.Plain plain = LegacyRecipeBindings.<example.codec.Plain>source(Types.SECOND.serializer());
                    if (Types.SECOND.serializer().codec() != plain.codec() || example.codec.Plain.instances != 1) throw new AssertionError("plain codecs");
                }
            }
        """)
        val classes = temp.resolve("enum-classes")
        javac(javaFiles(root.resolve("src/main/java"), api), classes)
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null)
        }
    }

    /**
     * Create's shapes of a registered serializer seen as its source class: a generic `(T) holder.get()` getter, a source-
     * typed result inferring T from its return type, a cast of a recipe's serializer followed by a registry lookup, an
     * instanceof, a source object returned as RecipeSerializer, and an argument narrowing into a source-typed parameter.
     * The original compiled against the 1.21.1 interface and the port compiled against the 26.1.2 record give the same
     * observations, including each ClassCastException's message (failing class and cast class) at the same call.
     */
    @Test fun `source views of registered serializers keep 1_21_1 identity and cast semantics`() {
        val (root, api) = enumRegistration("enum-views",
            extra = "@SuppressWarnings(\"unchecked\") public <T extends RecipeSerializer<?>> T typed() { return (T) serializerObject.get(); }")
        put(root, "src/main/java/example/Keys.java", """
            package example;
            public class Keys {
                public static final java.util.Map<Object, String> NAMES = new java.util.IdentityHashMap<>();
                public static String key(net.minecraft.world.item.crafting.RecipeSerializer<?> serializer) { return NAMES.get(serializer); }
            }
        """)
        put(root, "src/main/java/example/Holder.java", """
            package example;
            import example.codec.Plain;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class Holder {
                private final Plain plain;
                public Holder(Plain plain) { this.plain = plain; }
                public RecipeSerializer<?> getSerializer() { return plain; }
            }
        """)
        put(root, "src/main/java/example/Views.java", """
            package example;
            import example.codec.SourceSerializer;
            import example.recipe.ExampleRecipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class Views {
                public static SourceSerializer<ExampleRecipe> generated(Types type) { return type.typed(); }
                public static String keyed(RecipeSerializer<?> serializer) {
                    @SuppressWarnings("unchecked") SourceSerializer<ExampleRecipe> source = (SourceSerializer<ExampleRecipe>) serializer;
                    return Keys.key(source) + ":" + source.toJson(null);
                }
                public static boolean isSource(Object serializer) { return serializer instanceof SourceSerializer; }
                public static String narrowed(Types type) { SourceSerializer<?> source = type.typed(); return source.toJson(null); }
                public static RecipeSerializer<?> back(SourceSerializer<?> source) { return source; }
                public static Holder hold(Types type) { return new Holder(type.typed()); }
            }
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                private static String cce(Runnable action) {
                    try { action.run(); return "no-cce"; } catch (ClassCastException failure) { return failure.getMessage().replaceAll(" \\(.*", ""); }
                }
                public static String verify() {
                    StringBuilder out = new StringBuilder();
                    Keys.NAMES.put(Types.FIRST.serializer(), "first");
                    Keys.NAMES.put(Types.SECOND.serializer(), "second");
                    out.append(Types.FIRST.typed() == Types.FIRST.serializer()).append(';');
                    out.append(Views.keyed(Types.FIRST.serializer())).append(';');
                    out.append(Views.generated(Types.FIRST).toJson(null)).append(';');
                    out.append(Views.isSource(Types.FIRST.serializer())).append(Views.isSource(Types.SECOND.serializer())).append(Views.isSource(null)).append(';');
                    out.append(Views.back(Views.generated(Types.FIRST)) == Types.FIRST.serializer()).append(Views.back(null) == null).append(';');
                    out.append(Views.hold(Types.SECOND).getSerializer() == Types.SECOND.serializer()).append(';');
                    out.append(cce(() -> Views.keyed(Types.SECOND.serializer()))).append(';');
                    out.append(cce(() -> Views.narrowed(Types.SECOND))).append(';');
                    out.append(cce(() -> Views.hold(Types.FIRST))).append(';');
                    out.append(example.codec.SourceSerializer.instances).append(example.codec.Plain.instances);
                    return out.toString();
                }
            }
        """)
        // The 1.21.1 observations: the original sources against the 1.21.1 interface.
        val original = temp.resolve("enum-views-original")
        javac(javaFiles(root.resolve("src/main/java"), api), original)
        val expected = java.net.URLClassLoader(arrayOf(original.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null) as String
        }
        assertEquals("true;first:source-1-1;source-1-2;truefalsefalse;truetrue;true;" +
            "class example.codec.Plain cannot be cast to class example.codec.SourceSerializer;" +
            "class example.codec.Plain cannot be cast to class example.codec.SourceSerializer;" +
            "class example.codec.SourceSerializer cannot be cast to class example.codec.Plain;11", expected)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val views = root.resolve("src/main/java/example/Views.java").readText()
        val bindings = "com.modporter.generated.example.v2612.recipes.LegacyRecipeBindings"
        assertTrue(views.contains("return (SourceSerializer<ExampleRecipe>) $bindings.view(type.typed());"), views)
        assertTrue(views.contains("(SourceSerializer<ExampleRecipe>) $bindings.view(serializer);"), views)
        assertTrue(views.contains("Keys.key($bindings.registered(source))"), views)
        assertTrue(views.contains("return $bindings.view(serializer) instanceof SourceSerializer;"), views)
        assertTrue(views.contains("new Holder((example.codec.Plain) $bindings.view(type.typed()))"), views)
        assertTrue(root.resolve("src/main/java/example/Holder.java").readText().contains("return $bindings.registered(plain);"))
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public record RecipeSerializer<T extends Recipe<?>>(com.mojang.serialization.MapCodec<T> codec,
                net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf,T> streamCodec) {}
        """)
        val ported = temp.resolve("enum-views-ported")
        javac(javaFiles(root.resolve("src/main/java"), api), ported)
        val actual = java.net.URLClassLoader(arrayOf(ported.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null) as String
        }
        assertEquals(expected, actual)
    }

    @Test fun `a supplier with another use or an escaping holder refuses atomically`() {
        val cases = listOf(
            enumRegistration("enum-copy", register = "serializerObject = Registers.REG.register(name, supplier); Supplier<RecipeSerializer<?>> copy = supplier;")
                to "directly registered source factory",
            enumRegistration("enum-holder", extra = "public Supplier<RecipeSerializer<?>> holder() { return serializerObject; }")
                to "holder escapes its registered field",
            enumRegistration("enum-cast", extra = "public Object typed() { return (Object) serializerObject.get(); }")
                to "value escapes its native registry return")
        for ((fixture, expected) in cases) {
            val (root, api) = fixture
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.any { expected in it }, result.errors.joinToString())
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun `mutable static codecs refuse atomically`() {
        val mutable = serializer.replace("private final MapCodec<T> map;", "private static MapCodec map = new MapCodec<>();")
            .replace("map = new MapCodec<>(); ", "")
        val (root, api) = fixture("mutable-static", mutable)
        val before = snapshot(root)
        assertTrue(run(root, api).errors.any { it.contains("immutable source field ownership") })
        assertEquals(before, snapshot(root))
    }

    @Test fun `nested recipe serializer singleton with unqualified return and 3-arg registration binds once and rejects leaks`() {
        val (root, api) = fixture("nested-singleton", """
            package example.codec;
            public class SourceSerializer {}
        """)
        root.resolve("src/main/java/example/client/Caller.java").deleteExisting()
        root.resolve("src/main/java/example/codec/SourceSerializer.java").deleteExisting()
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public class Registries { public static final Object RECIPE_SERIALIZER = new Object(); }
        """)
        put(api, "example/lib/CustomRegistry.java", """
            package example.lib;
            public class CustomRegistry {
                public Object stored;
                public <T> void register(T value, String name, Object registryKey) { stored = value; }
            }
        """)
        put(root, "src/main/java/example/recipe/ExampleRecipe.java", """
            package example.recipe;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class ExampleRecipe implements Recipe<Object> {
                public static final Serializer SERIALIZER = new Serializer();
                public RecipeSerializer<?> getSerializer() { return SERIALIZER; }
                public static class Serializer implements RecipeSerializer<ExampleRecipe> {
                    public static final MapCodec<ExampleRecipe> CODEC = new MapCodec<>();
                    public static final StreamCodec<RegistryFriendlyByteBuf, ExampleRecipe> STREAM_CODEC = new StreamCodec<>();
                    @Override public MapCodec<ExampleRecipe> codec() { return CODEC; }
                    @Override public StreamCodec<RegistryFriendlyByteBuf, ExampleRecipe> streamCodec() { return STREAM_CODEC; }
                }
            }
        """)
        put(root, "src/main/java/example/Registry.java", """
            package example;
            import example.lib.CustomRegistry;
            import example.recipe.ExampleRecipe;
            import net.minecraft.core.registries.Registries;
            public class Registry {
                public static void bind(CustomRegistry registry) {
                    registry.register(ExampleRecipe.SERIALIZER, "example", Registries.RECIPE_SERIALIZER);
                }
            }
        """)
        val leak = put(root, "src/main/java/example/Leak.java", """
            package example;
            import example.recipe.ExampleRecipe;
            public class Leak { Object escaped() { return ExampleRecipe.SERIALIZER; } }
        """)
        val before = snapshot(root)
        val refused = run(root, api)
        assertTrue(refused.errors.any { "directly registered source factory" in it }, refused.errors.joinToString())
        assertEquals(before, snapshot(root))

        leak.writeText("package example; public class Leak {}")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public record RecipeSerializer<T extends Recipe<?>>(com.mojang.serialization.MapCodec<T> codec,
                net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf,T> streamCodec) {}
        """)
        put(root, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static void verify() {
                    var reg = new example.lib.CustomRegistry();
                    Registry.bind(reg);
                    var record = new example.recipe.ExampleRecipe().getSerializer();
                    if (record != reg.stored || record.codec() != example.recipe.ExampleRecipe.Serializer.CODEC ||
                        record.streamCodec() != example.recipe.ExampleRecipe.Serializer.STREAM_CODEC)
                        throw new AssertionError("mismatch");
                }
            }
        """)
        val classes = temp.resolve("nested-singleton-classes")
        javac(javaFiles(api, root.resolve("src/main/java")), classes)
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null)
        }
    }

    @Test fun `dynamic codec getters unregistered construction and escaped helper types refuse atomically`() {
        val cases = listOf(
            serializer.replace("return map;", "return new MapCodec<>();") to "",
            serializer to "static Object escaped() { return new SourceSerializer<ExampleRecipe>(ExampleRecipe.class); }",
            serializer to "static Object escaped(SourceSerializer<ExampleRecipe> source) { return source; }")
        for ((index, value) in cases.withIndex()) {
            val (root, api) = fixture("refused-$index", value.first, value.second)
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.isNotEmpty(), "unsupported serializer shape accepted")
            assertEquals(before, snapshot(root))
        }
    }
}

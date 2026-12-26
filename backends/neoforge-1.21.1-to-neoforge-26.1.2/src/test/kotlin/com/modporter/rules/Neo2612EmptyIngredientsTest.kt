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
                public static final Object CODEC = new Object(), CODEC_NONEMPTY = new Object(),
                    MAP_CODEC_NONEMPTY = new Object(), LIST_CODEC = new Object(), LIST_CODEC_NONEMPTY = new Object(),
                    CONTENTS_STREAM_CODEC = new Object();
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

    @Test fun `removed 1_21_1 ingredient list and map codecs activate helper generation and preserve custom ingredient decoding`() {
        val (output, helpers) = run("""
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            import static net.minecraft.world.item.crafting.Ingredient.LIST_CODEC_NONEMPTY;
            class Use {
                Object list = LIST_CODEC_NONEMPTY;
                Object emptyAllowed = Ingredient.LIST_CODEC;
                Object mapCodec = Ingredient.MAP_CODEC_NONEMPTY;
            }
        """.trimIndent())
        val target = "com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient"
        assertTrue(output.contains("Object list = $target.LIST_CODEC_NONEMPTY;"), output)
        assertTrue(output.contains("Object emptyAllowed = $target.LIST_CODEC;"), output)
        assertTrue(output.contains("Object mapCodec = $target.MAP_CODEC_NONEMPTY;"), output)
        assertFalse(output.contains("import static net.minecraft.world.item.crafting.Ingredient.LIST_CODEC_NONEMPTY"), output)
        val helper = helpers.values.single()
        assertTrue(helper.contains("public static final MapCodec<Ingredient> MAP_CODEC_NONEMPTY = MapCodec.assumeMapUnsafe(LIST_ELEMENT_CODEC);"), helper)
        assertTrue(helper.contains("public static final Codec<List<Ingredient>> LIST_CODEC = LIST_ELEMENT_CODEC.listOf();"), helper)
        assertTrue(helper.contains("public static final Codec<List<Ingredient>> LIST_CODEC_NONEMPTY = LIST_CODEC.validate("), helper)
        assertTrue(helper.contains("encodeMap("), helper)
        assertTrue(helper.contains("encodeCustomMap("), helper)
        assertTrue(helper.contains("Cannot serialize empty ingredient using the map codec"), helper)
        assertTrue(helper.contains("\"neoforge:ingredient_type\""), helper)
        assertTrue(helper.startsWith("// SPDX-License-Identifier: Apache-2.0"), helper)
        assertTrue(helper.contains("Compound ingredient cannot specify both children and ingredients"), helper)
        assertTrue(helper.contains("\"neoforge:compound\""), helper)
        assertTrue(helper.contains("\"neoforge:intersection\".equals(typeId)"), helper)
        assertTrue(helper.contains("IntersectionIngredient.of("), helper)
        assertTrue(helper.contains("\"neoforge:difference\".equals(typeId)"), helper)
        assertTrue(helper.contains("DifferenceIngredient.of(baseIngredient, subtractedIngredient)"), helper)
        assertTrue(helper.contains(".add(\"type\", ops.createString(\"neoforge:difference\"))"), helper)
        assertTrue(helper.contains("builder.add(\"type\", ingredientType);"), helper)
    }

    @Test fun `encodeCustomMap converts valid 26_1_2 string holder sets and custom maps while rejecting invalid encodings`() {
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyEmptyIngredient.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", "com.modporter.generated.example.v2612.recipes")
            .replace("@MODID@", "example")
        val work = temp.resolve("compile-empty-ingredient").createDirectories()
        val src = work.resolve("src")
        val classes = work.resolve("classes").createDirectories()
        put(src, "com/modporter/generated/example/v2612/recipes/LegacyEmptyIngredient.java", template)
        put(src, "com/mojang/datafixers/util/Pair.java", """
            package com.mojang.datafixers.util;
            import java.util.function.Function;
            public final class Pair<F, S> {
                private final F first; private final S second;
                private Pair(F first, S second) { this.first = first; this.second = second; }
                public static <F, S> Pair<F, S> of(F first, S second) { return new Pair<>(first, second); }
                public F getFirst() { return first; }
                public S getSecond() { return second; }
                public <F2> Pair<F2, S> mapFirst(Function<? super F, ? extends F2> f) { return of(f.apply(first), second); }
            }
        """)
        put(src, "com/mojang/serialization/DataResult.java", """
            package com.mojang.serialization;
            import java.util.Optional;
            import java.util.function.Function;
            import java.util.function.Supplier;
            public final class DataResult<R> {
                private final R value; private final String error;
                private DataResult(R value, String error) { this.value = value; this.error = error; }
                public static <R> DataResult<R> success(R value) { return new DataResult<>(value, null); }
                public static <R> DataResult<R> error(Supplier<String> message) { return new DataResult<>(null, message.get()); }
                public Optional<R> result() { return Optional.ofNullable(value); }
                public Optional<Error<R>> error() { return error == null ? Optional.empty() : Optional.of(new Error<>(error)); }
                public R getOrThrow() { if (error != null) throw new IllegalStateException(error); return value; }
                public <R2> DataResult<R2> map(Function<? super R, ? extends R2> f) {
                    return error != null ? DataResult.error(() -> error) : DataResult.success(f.apply(value));
                }
                public <R2> DataResult<R2> flatMap(Function<? super R, ? extends DataResult<R2>> f) {
                    return error != null ? DataResult.error(() -> error) : f.apply(value);
                }
                public static final class Error<R> {
                    private final String message;
                    Error(String message) { this.message = message; }
                    public String message() { return message; }
                }
            }
        """)
        put(src, "com/mojang/serialization/MapLike.java", """
            package com.mojang.serialization;
            import com.mojang.datafixers.util.Pair;
            import java.util.stream.Stream;
            public interface MapLike<T> {
                T get(String key);
                Stream<Pair<T, T>> entries();
            }
        """)
        put(src, "com/mojang/serialization/RecordBuilder.java", """
            package com.mojang.serialization;
            public interface RecordBuilder<T> {
                RecordBuilder<T> add(String key, T value);
                RecordBuilder<T> add(T key, T value);
                DataResult<T> build(T prefix);
            }
        """)
        put(src, "com/mojang/serialization/DynamicOps.java", """
            package com.mojang.serialization;
            import com.mojang.datafixers.util.Pair;
            import java.util.List;
            import java.util.stream.Stream;
            public interface DynamicOps<T> {
                T empty();
                T createString(String value);
                T createList(Stream<T> input);
                T createMap(Stream<Pair<T, T>> map);
                DataResult<String> getStringValue(T input);
                DataResult<Stream<T>> getStream(T input);
                DataResult<MapLike<T>> getMap(T input);
                DataResult<T> mergeToList(T list, List<T> values);
                DataResult<T> mergeToMap(T map, MapLike<T> values);
                RecordBuilder<T> mapBuilder();
            }
        """)
        put(src, "com/mojang/serialization/Codec.java", """
            package com.mojang.serialization;
            import com.mojang.datafixers.util.Pair;
            import java.util.List;
            import java.util.function.Function;
            public interface Codec<A> {
                <T> DataResult<Pair<A, T>> decode(DynamicOps<T> ops, T input);
                <T> DataResult<T> encode(A input, DynamicOps<T> ops, T prefix);
                default <T> DataResult<A> parse(DynamicOps<T> ops, T input) { return decode(ops, input).map(Pair::getFirst); }
                default <T> DataResult<T> encodeStart(DynamicOps<T> ops, A input) { return encode(input, ops, ops.empty()); }
                default Codec<A> validate(Function<A, DataResult<A>> checker) {
                    Codec<A> self = this;
                    return new Codec<>() {
                        public <T> DataResult<Pair<A, T>> decode(DynamicOps<T> ops, T input) {
                            return self.decode(ops, input).flatMap(p -> checker.apply(p.getFirst()).map(v -> Pair.of(v, p.getSecond())));
                        }
                        public <T> DataResult<T> encode(A input, DynamicOps<T> ops, T prefix) {
                            return checker.apply(input).flatMap(v -> self.encode(v, ops, prefix));
                        }
                    };
                }
                default Codec<List<A>> listOf() {
                    Codec<A> self = this;
                    return new Codec<>() {
                        public <T> DataResult<Pair<List<A>, T>> decode(DynamicOps<T> ops, T input) {
                            return DataResult.error(() -> "unused");
                        }
                        public <T> DataResult<T> encode(List<A> input, DynamicOps<T> ops, T prefix) {
                            java.util.List<T> items = new java.util.ArrayList<>();
                            for (A elem : input) {
                                DataResult<T> r = self.encodeStart(ops, elem);
                                if (r.error().isPresent()) return DataResult.error(() -> r.error().get().message());
                                items.add(r.getOrThrow());
                            }
                            return ops.mergeToList(prefix, items);
                        }
                    };
                }
            }
        """)
        put(src, "com/mojang/serialization/MapCodec.java", """
            package com.mojang.serialization;
            public class MapCodec<A> {
                public static <A> MapCodec<A> unit(A value) { return new MapCodec<>(); }
                public static <A> MapCodec<A> assumeMapUnsafe(Codec<A> codec) { return new MapCodec<>(); }
            }
        """)
        put(src, "net/minecraft/resources/Identifier.java", """
            package net.minecraft.resources;
            public final class Identifier {
                private final String namespace, path;
                private Identifier(String namespace, String path) { this.namespace = namespace; this.path = path; }
                public String getNamespace() { return namespace; }
                public String getPath() { return path; }
                public static boolean validNamespaceChar(char c) { return c == '_' || c == '-' || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.'; }
                public static boolean validPathChar(char c) { return validNamespaceChar(c) || c == '/'; }
                public static boolean isValidNamespace(String s) { for (int i = 0; i < s.length(); i++) if (!validNamespaceChar(s.charAt(i))) return false; return true; }
                public static boolean isValidPath(String s) { for (int i = 0; i < s.length(); i++) if (!validPathChar(s.charAt(i))) return false; return true; }
                public static Identifier fromNamespaceAndPath(String ns, String path) {
                    if (!isValidNamespace(ns) || !isValidPath(path)) throw new IllegalArgumentException("Invalid id: " + ns + ":" + path);
                    return new Identifier(ns, path);
                }
                public static Identifier tryParse(String text) {
                    if (text == null) return null;
                    int idx = text.indexOf(':');
                    String ns = idx >= 0 ? text.substring(0, idx) : "minecraft";
                    String path = idx >= 0 ? text.substring(idx + 1) : text;
                    if (ns.isEmpty()) ns = "minecraft";
                    return isValidNamespace(ns) && isValidPath(path) ? new Identifier(ns, path) : null;
                }
                @Override public String toString() { return namespace + ":" + path; }
            }
        """)
        put(src, "net/minecraft/core/Holder.java", "package net.minecraft.core; public interface Holder<T> { T value(); }")
        put(src, "net/minecraft/core/HolderSet.java", """
            package net.minecraft.core;
            import java.util.Optional;
            import java.util.stream.Stream;
            public interface HolderSet<T> {
                Optional<Key<T>> unwrapKey();
                int size();
                boolean contains(Holder<T> value);
                Stream<Holder<T>> stream();
                static <T> HolderSet<T> direct(Holder<T> value) { throw new UnsupportedOperationException(); }
                interface Key<T> { net.minecraft.resources.Identifier location(); }
            }
        """)
        put(src, "net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            import net.minecraft.resources.Identifier;
            import net.minecraft.world.item.Item;
            public final class BuiltInRegistries {
                public static final Reg ITEM = new Reg();
                public static final class Reg { public Identifier getKey(Item item) { return Identifier.fromNamespaceAndPath("example", "item"); } }
            }
        """)
        put(src, "net/minecraft/network/RegistryFriendlyByteBuf.java", """
            package net.minecraft.network;
            public class RegistryFriendlyByteBuf {
                public ConnectionType getConnectionType() { return new ConnectionType(); }
                public static class ConnectionType { public boolean isNeoForge() { return true; } }
            }
        """)
        put(src, "net/minecraft/network/codec/StreamCodec.java", """
            package net.minecraft.network.codec;
            public interface StreamCodec<B, V> {
                V decode(B buffer);
                void encode(B buffer, V value);
                static <B, V> StreamCodec<B, V> unit(V value) { return new StreamCodec<>() { public V decode(B b) { return value; } public void encode(B b, V v) {} }; }
            }
        """)
        put(src, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(src, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public boolean isEmpty() { return true; } }")
        put(src, "net/minecraft/world/item/ItemStackTemplate.java", "package net.minecraft.world.item; public class ItemStackTemplate { public net.minecraft.core.Holder<Item> item() { return null; } }")
        put(src, "net/minecraft/world/item/crafting/display/SlotDisplay.java", """
            package net.minecraft.world.item.crafting.display;
            import net.minecraft.world.item.ItemStackTemplate;
            public interface SlotDisplay { class ItemStackSlotDisplay implements SlotDisplay { public ItemStackTemplate stack() { return null; } } }
        """)
        put(src, "net/neoforged/bus/api/SubscribeEvent.java", "package net.neoforged.bus.api; public @interface SubscribeEvent {}")
        put(src, "net/neoforged/fml/common/EventBusSubscriber.java", "package net.neoforged.fml.common; public @interface EventBusSubscriber { String modid(); }")
        put(src, "net/neoforged/neoforge/common/crafting/IngredientType.java", """
            package net.neoforged.neoforge.common.crafting;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            public class IngredientType<T extends ICustomIngredient> { public IngredientType(MapCodec<T> c, StreamCodec<RegistryFriendlyByteBuf, T> s) {} }
        """)
        put(src, "net/neoforged/neoforge/common/crafting/ICustomIngredient.java", """
            package net.neoforged.neoforge.common.crafting;
            import java.util.stream.Stream;
            import net.minecraft.core.Holder;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public interface ICustomIngredient {
                boolean test(ItemStack stack);
                Stream<Holder<Item>> items();
                boolean isSimple();
                IngredientType<?> getType();
            }
        """)
        put(src, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            import com.mojang.datafixers.util.Pair;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.DataResult;
            import com.mojang.serialization.DynamicOps;
            import net.minecraft.core.Holder;
            import net.minecraft.core.HolderSet;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.neoforged.neoforge.common.crafting.ICustomIngredient;
            public class Ingredient {
                private final ICustomIngredient custom;
                public static java.util.function.Function<Ingredient, Object> ENCODER = i -> null;
                public static final Codec<Ingredient> CODEC = new Codec<>() {
                    public <T> DataResult<Pair<Ingredient, T>> decode(DynamicOps<T> ops, T input) { return DataResult.error(() -> "unused"); }
                    @SuppressWarnings("unchecked")
                    public <T> DataResult<T> encode(Ingredient input, DynamicOps<T> ops, T prefix) {
                        Object out = ENCODER.apply(input);
                        if (out instanceof String s) return DataResult.success(ops.createString(s));
                        if (out instanceof java.util.Map<?, ?> m) {
                            var entries = ((java.util.Map<String, Object>) m).entrySet().stream()
                                .map(e -> Pair.of(ops.createString(e.getKey()), (T) e.getValue())).toList();
                            return DataResult.success(ops.createMap(entries.stream()));
                        }
                        return DataResult.success((T) out);
                    }
                };
                public static final StreamCodec<RegistryFriendlyByteBuf, Ingredient> CONTENTS_STREAM_CODEC = StreamCodec.unit(null);
                public Ingredient(ICustomIngredient custom) { this.custom = custom; }
                public boolean isCustom() { return custom != null; }
                public ICustomIngredient getCustomIngredient() { return custom; }
                public HolderSet<net.minecraft.world.item.Item> getValues() { throw new UnsupportedOperationException(); }
            }
        """)
        put(src, "net/neoforged/neoforge/common/crafting/CompoundIngredient.java", """
            package net.neoforged.neoforge.common.crafting;
            import java.util.List;
            import net.minecraft.world.item.crafting.Ingredient;
            public abstract class CompoundIngredient implements ICustomIngredient {
                public abstract List<Ingredient> children();
                public static Ingredient of(Ingredient... children) { throw new UnsupportedOperationException(); }
            }
        """)
        put(src, "net/neoforged/neoforge/common/crafting/IntersectionIngredient.java", """
            package net.neoforged.neoforge.common.crafting;
            import java.util.List;
            import net.minecraft.world.item.crafting.Ingredient;
            public abstract class IntersectionIngredient implements ICustomIngredient {
                public abstract List<Ingredient> children();
                public static Ingredient of(Ingredient... children) { throw new UnsupportedOperationException(); }
            }
        """)
        put(src, "net/neoforged/neoforge/common/crafting/DifferenceIngredient.java", """
            package net.neoforged.neoforge.common.crafting;
            import net.minecraft.world.item.crafting.Ingredient;
            public abstract class DifferenceIngredient implements ICustomIngredient {
                public abstract Ingredient base();
                public abstract Ingredient subtracted();
                public static Ingredient of(Ingredient base, Ingredient subtracted) { throw new UnsupportedOperationException(); }
            }
        """)
        put(src, "net/neoforged/neoforge/common/crafting/CustomDisplayIngredient.java", """
            package net.neoforged.neoforge.common.crafting;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.display.SlotDisplay;
            public abstract class CustomDisplayIngredient implements ICustomIngredient {
                public abstract SlotDisplay display();
                public abstract Ingredient base();
            }
        """)
        put(src, "net/neoforged/neoforge/registries/NeoForgeRegistries.java", """
            package net.neoforged.neoforge.registries;
            public class NeoForgeRegistries { public static class Keys { public static final Object INGREDIENT_TYPES = new Object(); } }
        """)
        put(src, "net/neoforged/neoforge/registries/RegisterEvent.java", """
            package net.neoforged.neoforge.registries;
            import java.util.function.Consumer;
            import net.minecraft.resources.Identifier;
            public class RegisterEvent {
                public void register(Object key, Consumer<Helper> action) {}
                public interface Helper { void register(Identifier id, Object value); }
            }
        """)
        put(src, "TestDriver.java", """
            import com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient;
            import com.mojang.datafixers.util.Pair;
            import com.mojang.serialization.*;
            import java.util.*;
            import java.util.stream.*;
            import net.minecraft.core.Holder;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.common.crafting.*;

            public class TestDriver {
                static final class SimpleOps implements DynamicOps<Object> {
                    static final Object EMPTY = new Object();
                    public Object empty() { return EMPTY; }
                    public Object createString(String value) { return value; }
                    public Object createList(Stream<Object> input) { return input.toList(); }
                    public Object createMap(Stream<Pair<Object, Object>> map) {
                        Map<Object, Object> out = new LinkedHashMap<>();
                        map.forEach(p -> out.put(p.getFirst(), p.getSecond()));
                        return out;
                    }
                    public DataResult<String> getStringValue(Object input) {
                        return input instanceof String s ? DataResult.success(s) : DataResult.error(() -> "Not a string: " + input);
                    }
                    @SuppressWarnings("unchecked")
                    public DataResult<Stream<Object>> getStream(Object input) {
                        return input instanceof List<?> l ? DataResult.success(((List<Object>) l).stream()) : DataResult.error(() -> "Not a list: " + input);
                    }
                    @SuppressWarnings("unchecked")
                    public DataResult<MapLike<Object>> getMap(Object input) {
                        if (!(input instanceof Map<?, ?> m)) return DataResult.error(() -> "Not a map: " + input);
                        Map<Object, Object> cast = (Map<Object, Object>) m;
                        return DataResult.success(new MapLike<>() {
                            public Object get(String key) { return cast.get(key); }
                            public Stream<Pair<Object, Object>> entries() { return cast.entrySet().stream().map(e -> Pair.of(e.getKey(), e.getValue())); }
                        });
                    }
                    @SuppressWarnings("unchecked")
                    public DataResult<Object> mergeToList(Object list, List<Object> values) {
                        List<Object> out = new ArrayList<>();
                        if (list != EMPTY) out.addAll((List<Object>) list);
                        out.addAll(values);
                        return DataResult.success(out);
                    }
                    @SuppressWarnings("unchecked")
                    public DataResult<Object> mergeToMap(Object map, MapLike<Object> values) {
                        Map<Object, Object> out = new LinkedHashMap<>();
                        if (map != EMPTY) out.putAll((Map<Object, Object>) map);
                        values.entries().forEach(p -> out.put(p.getFirst(), p.getSecond()));
                        return DataResult.success(out);
                    }
                    public RecordBuilder<Object> mapBuilder() {
                        Map<Object, Object> map = new LinkedHashMap<>();
                        return new RecordBuilder<>() {
                            public RecordBuilder<Object> add(String key, Object value) { map.put(key, value); return this; }
                            public RecordBuilder<Object> add(Object key, Object value) { map.put(key, value); return this; }
                            @SuppressWarnings("unchecked")
                            public DataResult<Object> build(Object prefix) {
                                Map<Object, Object> out = new LinkedHashMap<>();
                                if (prefix != EMPTY) out.putAll((Map<Object, Object>) prefix);
                                out.putAll(map);
                                return DataResult.success(out);
                            }
                        };
                    }
                }

                static Ingredient dummyCustom() {
                    return new Ingredient(new ICustomIngredient() {
                        public boolean test(ItemStack stack) { return false; }
                        public Stream<Holder<Item>> items() { return Stream.empty(); }
                        public boolean isSimple() { return false; }
                        public IngredientType<?> getType() { throw new UnsupportedOperationException(); }
                    });
                }

                public static void main(String[] args) {
                    runAll();
                }

                public static void runAll() {
                    SimpleOps ops = new SimpleOps();
                    Ingredient ing = dummyCustom();

                    // Positive: item string
                    Ingredient.ENCODER = i -> "example:optional_ore";
                    Object itemMap = LegacyEmptyIngredient.CODEC.encodeStart(ops, ing).getOrThrow();
                    if (!Map.of("item", "example:optional_ore").equals(itemMap)) throw new AssertionError("itemMap=" + itemMap);
                    Object itemList = LegacyEmptyIngredient.LIST_CODEC_NONEMPTY.encodeStart(ops, List.of(ing)).getOrThrow();
                    if (!List.of(Map.of("item", "example:optional_ore")).equals(itemList)) throw new AssertionError("itemList=" + itemList);

                    // Positive: tag string
                    Ingredient.ENCODER = i -> "#example:optional_ores";
                    Object tagMap = LegacyEmptyIngredient.CODEC.encodeStart(ops, ing).getOrThrow();
                    if (!Map.of("tag", "example:optional_ores").equals(tagMap)) throw new AssertionError("tagMap=" + tagMap);

                    // Positive: custom map
                    Map<String, Object> custom = new LinkedHashMap<>();
                    custom.put("neoforge:ingredient_type", "example:custom");
                    custom.put("flag", "yes");
                    Ingredient.ENCODER = i -> custom;
                    Object customMap = LegacyEmptyIngredient.CODEC.encodeStart(ops, ing).getOrThrow();
                    if (!Map.of("type", "example:custom", "flag", "yes").equals(customMap)) throw new AssertionError("customMap=" + customMap);

                    // Negative: invalid strings
                    for (String bad : List.of("", "#", "example:", "#example:", "not a valid id!", "#bad tag", "##example:tag", "BadCase:item")) {
                        Ingredient.ENCODER = i -> bad;
                        DataResult<Object> res = LegacyEmptyIngredient.CODEC.encodeStart(ops, ing);
                        if (res.error().isEmpty()) throw new AssertionError("Expected error for '" + bad + "' but got: " + res.result().orElse(null));
                    }

                    // Negative: non-map non-string
                    Ingredient.ENCODER = i -> 42;
                    DataResult<Object> numRes = LegacyEmptyIngredient.CODEC.encodeStart(ops, ing);
                    if (numRes.error().isEmpty()) throw new AssertionError("Expected error for 42 but got: " + numRes.result().orElse(null));
                }
            }
        """)
        val files = java.nio.file.Files.walk(src).use { stream -> stream.filter { it.extension == "java" }.map { it.toString() }.toList() }
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val exe = if (isWindows) ".exe" else ""
        val javaHome = Path.of(System.getenv("JAVA_HOME")?.takeIf { it.isNotBlank() } ?: System.getProperty("java.home"))
        val javacBin = javaHome.resolve("bin/javac$exe")
        val javaBin = javaHome.resolve("bin/java$exe")
        assertTrue(javacBin.isRegularFile(), "Expected JDK 21+ javac at $javacBin")
        val compileProc = ProcessBuilder(listOf(javacBin.toString(), "-encoding", "UTF-8", "-d", classes.toString()) + files)
            .redirectErrorStream(true).start()
        val compileOut = compileProc.inputStream.bufferedReader(Charsets.UTF_8).readText()
        assertEquals(0, compileProc.waitFor(), compileOut)
        val runProc = ProcessBuilder(javaBin.toString(), "-cp", classes.toString(), "TestDriver")
            .redirectErrorStream(true).start()
        val runOut = runProc.inputStream.bufferedReader(Charsets.UTF_8).readText()
        assertEquals(0, runProc.waitFor(), runOut)
    }
}

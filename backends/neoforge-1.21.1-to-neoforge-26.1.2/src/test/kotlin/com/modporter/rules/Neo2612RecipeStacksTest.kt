package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeStacks
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeStacksTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, code: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(code.trimIndent()) }
    private val helper = "com.modporter.generated.example.v2612.recipes.LegacyRecipeStacks"
    private fun runFiles(sources: Map<String, String>, order: List<String> = sources.keys.toList()): Triple<Map<String, String>, Map<Path, String>, Neo2612GeneratedMixins> {
        val project = temp.resolve("project-${System.nanoTime()}").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = project.resolve("api")
        put(api, "com/mojang/serialization/Codec.java", """
            package com.mojang.serialization;
            public class Codec<T> {
                public Object decode(Object ops, Object input) { return input; }
                public Object parse(Object ops, Object input) { return input; }
                public Codec<T> fieldOf(String name) { return this; }
                public Codec<T> optionalFieldOf(String name) { return this; }
                public Codec<T> optionalFieldOf(String name, T fallback) { return this; }
                public static <T> Codec<T> list(Codec<T> element) { return element; }
                public <R> Codec<R> apply(Object inst, Object fn) { return new Codec<>(); }
            }
        """)
        put(api, "com/mojang/serialization/MapCodec.java", "package com.mojang.serialization; public class MapCodec<T> extends Codec<T> {}")
        put(api, "com/mojang/serialization/codecs/RecordCodecBuilder.java", """
            package com.mojang.serialization.codecs;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.MapCodec;
            public class RecordCodecBuilder<T, O> {
                public static <T> Codec<T> create(java.util.function.Function<RecordCodecBuilder<T, T>, Object> fn) { return new Codec<>(); }
                public static <T> MapCodec<T> mapCodec(java.util.function.Function<RecordCodecBuilder<T, T>, Object> fn) { return new MapCodec<>(); }
                public Codec<T> group(Object... members) { return new Codec<>(); }
            }
        """)
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}")
        put(api, "net/minecraft/core/component/DataComponentType.java", "package net.minecraft.core.component; public interface DataComponentType<T> {}")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public static final com.mojang.serialization.Codec<ItemStack> CODEC = new com.mojang.serialization.Codec<>();
                public static final com.mojang.serialization.Codec<ItemStack> STRICT_CODEC = new com.mojang.serialization.Codec<>();
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
                public ItemStack(net.minecraft.world.level.ItemLike item, int count) {}
                public <T> T set(net.minecraft.core.component.DataComponentType<T> type, T value) { return value; }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}")
        sources.forEach { (rel, code) -> put(project, "src/main/java/$rel", code) }
        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(api, config)); types.add(JavaParserTypeSolver(project.resolve("src/main/java"), config)); types.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val parsed = order.associateWith { rel ->
            LexicalPreservingPrinter.setup(parser.parse(sources.getValue(rel).trimIndent()).result.orElseThrow())
        }
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612RecipeStacks(project, parsed.values.toList(), types, mixins)
        val actions = parsed.values.flatMap { rule.plan(it) }
        actions.forEach { it() }
        val outputs = parsed.mapValues { (_, unit) ->
            val printed = LexicalPreservingPrinter.print(unit)
            assertEquals(JavaParser().parse(unit.toString()).result.orElseThrow(), JavaParser().parse(printed).result.orElseThrow(), printed)
            printed
        }
        return Triple(outputs, rule.generated(), mixins)
    }
    private fun run(text: String): Triple<String, Map<Path, String>, Neo2612GeneratedMixins> {
        val project = temp.resolve("project").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public class Codec<T> { public Object decode(Object ops,Object input){return input;} public Object parse(Object ops,Object input){return input;} public Object fieldOf(String name){return this;} public Object optionalFieldOf(String name){return this;} }")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public static final com.mojang.serialization.Codec<ItemStack> CODEC = new com.mojang.serialization.Codec<>();
                public static final com.mojang.serialization.Codec<ItemStack> STRICT_CODEC = new com.mojang.serialization.Codec<>();
            }
        """)
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}")
        put(project, "src/main/java/example/Use.java", text)
        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(api, config)); types.add(JavaParserTypeSolver(project.resolve("src/main/java"), config)); types.add(ReflectionTypeSolver())
        val unit = LexicalPreservingPrinter.setup(JavaParser(config).parse(text).result.orElseThrow())
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612RecipeStacks(project, listOf(unit), types, mixins)
        rule.plan(unit).forEach { it() }
        val output = LexicalPreservingPrinter.print(unit)
        assertEquals(JavaParser().parse(unit.toString()).result.orElseThrow(), JavaParser().parse(output).result.orElseThrow(), output)
        return Triple(output, rule.generated(), mixins)
    }
    @Test fun `only recipe serializer decode calls and its nested adapters use the native binding fence codec`() {
        val (output, files, mixins) = run("""
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import static net.minecraft.world.item.ItemStack.CODEC;
            class Use implements RecipeSerializer<Object> {
                Object read(Object ops,Object input) { return CODEC.decode(ops,input); }
                static class Adapter { Object parse(Object ops,Object input) { return ItemStack.CODEC.parse(ops,input); } }
            }
            class Save { Object parse(Object ops,Object input) { return ItemStack.CODEC.parse(ops,input); } }
        """.trimIndent())
        assertTrue(output.contains("$helper.CODEC.decode(ops,input)"), output)
        assertTrue(output.contains("$helper.CODEC.parse(ops,input)"), output)
        assertTrue(output.contains("class Save { Object parse(Object ops,Object input) { return ItemStack.CODEC.parse(ops,input); } }"), output)
        assertEquals(1, files.size)
        assertTrue(files.values.single().contains("DataComponentPatch patch = map.asPatch();"))
        assertEquals(setOf("LegacyRecipeStackConstructor", "LegacyRecipeComponentMapAccess", "LegacyRecipeComponentMapCopies"), mixins.registered(temp.resolve("project")).map { it.name }.toSet())
        assertTrue(mixins.javaSources(temp.resolve("project")).values.all { "@MAP_ACCESS@" !in it && "@HELPER@" !in it })
    }
    @Test fun `recipe classes keep deferred stack fields when their source serializer owns the codec`() {
        val (output, _, _) = run("""
            package example;
            import com.mojang.serialization.Codec;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            class Use {
                private static final Codec<ItemStack> DIRECT = CodecHolder.make(ItemStack.CODEC);
                private static final Codec<ItemStack> PROPERTY = ItemStack.CODEC;
                static class Serializer implements RecipeSerializer<Use> {}
                static Codec<ItemStack> ordinarySave() { return ItemStack.CODEC; }
            }
            class CodecHolder {
                static <T> Codec<T> make(Codec<T> value) { return value; }
            }
        """.trimIndent())
        assertContains(output, "CodecHolder.make($helper.CODEC)")
        assertContains(output, "PROPERTY = $helper.CODEC")
        assertContains(output, "ordinarySave() { return ItemStack.CODEC; }")
        assertEquals(1, Regex(Regex.escape("$helper.install()")).findAll(output).count())
    }

    @Test fun `ordinary save codec operations add no binding hooks`() {
        val text = "package example; import net.minecraft.world.item.ItemStack; class Use { Object read(Object ops,Object input) { return ItemStack.CODEC.decode(ops,input); } }"
        val (output, files, mixins) = run(text)
        assertEquals(text, output); assertTrue(files.isEmpty()); assertTrue(mixins.registered(temp.resolve("project")).isEmpty())
    }
    @Test fun `recipe serializer fieldOf optionalFieldOf and list codec use binding fence codec`() {
        val (output, files, _) = run("""
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import static net.minecraft.world.item.ItemStack.CODEC;
            class Use implements RecipeSerializer<Object> {
                static Object codecOf(Object codec) { return codec; }
                final Object result = ItemStack.CODEC.fieldOf("result");
                final Object extra = CODEC.optionalFieldOf("extra");
                final Object list = codecOf(ItemStack.CODEC);
            }
        """.trimIndent())
        assertTrue(output.contains("$helper.CODEC.fieldOf(\"result\")"), output)
        assertTrue(output.contains("$helper.CODEC.optionalFieldOf(\"extra\")"), output)
        assertTrue(output.contains("codecOf($helper.CODEC)"), output)
        assertTrue(output.contains("$helper.install()"), output)
        assertEquals(1, files.size)
    }
    @Test fun `effectful static codec qualifier refuses before mutating source`() {
        val error = assertFailsWith<IllegalArgumentException> { run("""
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            class Use implements RecipeSerializer<Object> {
                ItemStack receiver() { return null; }
                Object read(Object ops,Object input) { return receiver().CODEC.decode(ops,input); }
            }
        """.trimIndent()) }
        assertTrue(error.message!!.contains("evaluation-preserving"), error.message)
    }

    @Test fun `recipe serializer ItemStack STRICT_CODEC uses binding fence STRICT_CODEC while ordinary callers stay untouched`() {
        val (output, files, _) = run("""
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import static net.minecraft.world.item.ItemStack.STRICT_CODEC;
            class Use implements RecipeSerializer<Object> {
                final Object result = STRICT_CODEC.fieldOf("result");
                final Object container = ItemStack.STRICT_CODEC.optionalFieldOf("container");
            }
            class Save {
                Object write() { return ItemStack.STRICT_CODEC; }
            }
        """.trimIndent())
        assertTrue(output.contains("$helper.STRICT_CODEC.fieldOf(\"result\")"), output)
        assertTrue(output.contains("$helper.STRICT_CODEC.optionalFieldOf(\"container\")"), output)
        assertTrue(output.contains("class Save {\n    Object write() { return ItemStack.STRICT_CODEC; }\n}"), output)
        assertTrue(files.values.single().contains("public static final Codec<ItemStack> STRICT_CODEC = CODEC;"), files.values.single())
    }

    @Test fun `cross-file helper record and transitive helper codecs referenced by a serializer rewrite while unrelated records stay untouched`() {
        val sources = mapOf(
            "example/helper/ChanceResult.java" to """
                package example.helper;
                import com.mojang.serialization.Codec;
                import com.mojang.serialization.codecs.RecordCodecBuilder;
                import net.minecraft.world.item.ItemStack;
                public record ChanceResult(ItemStack stack, float chance) {
                    public static final Codec<ChanceResult> CODEC = RecordCodecBuilder.create(inst -> inst.group(
                        ItemStack.CODEC.fieldOf("item"),
                        ItemStack.STRICT_CODEC.optionalFieldOf("extra", ItemStack.CODEC.fieldOf("fallback"))
                    ));
                }
            """,
            "example/helper/WrapperCodec.java" to """
                package example.helper;
                import com.mojang.serialization.Codec;
                import com.mojang.serialization.codecs.RecordCodecBuilder;
                public class WrapperCodec {
                    public static final Codec<Object> CODEC = RecordCodecBuilder.create(inst -> inst.group(
                        Codec.list(ChanceResult.CODEC).fieldOf("results")
                    ));
                }
            """,
            "example/CuttingSerializer.java" to """
                package example;
                import com.mojang.serialization.MapCodec;
                import com.mojang.serialization.codecs.RecordCodecBuilder;
                import example.helper.WrapperCodec;
                import net.minecraft.world.item.crafting.RecipeSerializer;
                public class CuttingSerializer implements RecipeSerializer<Object> {
                    private static final MapCodec<Object> CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
                        WrapperCodec.CODEC.fieldOf("wrapped")
                    ));
                }
            """,
            "example/SaveResult.java" to """
                package example;
                import com.mojang.serialization.Codec;
                import com.mojang.serialization.codecs.RecordCodecBuilder;
                import net.minecraft.world.item.ItemStack;
                public record SaveResult(ItemStack stack) {
                    public static final Codec<SaveResult> CODEC = RecordCodecBuilder.create(inst -> inst.group(
                        ItemStack.CODEC.fieldOf("item")
                    ));
                }
            """
        )
        val forward = runFiles(sources, sources.keys.toList())
        val reverse = runFiles(sources, sources.keys.reversed())
        assertEquals(forward.first, reverse.first)
        val (outputs, files, mixins) = forward
        val chance = outputs.getValue("example/helper/ChanceResult.java")
        assertContains(chance, "$helper.CODEC.fieldOf(\"item\")")
        assertContains(chance, "$helper.STRICT_CODEC.optionalFieldOf(\"extra\", $helper.CODEC.fieldOf(\"fallback\"))")
        assertFalse(chance.contains("$helper.install()"), chance)
        val serializer = outputs.getValue("example/CuttingSerializer.java")
        assertContains(serializer, "$helper.install();")
        val save = outputs.getValue("example/SaveResult.java")
        assertContains(save, "ItemStack.CODEC.fieldOf(\"item\")")
        assertFalse(save.contains("$helper."), save)
        assertEquals(1, files.size)
    }

    @Test fun `interface serializer or effectful qualifier inside reachable helper record fails loudly before mutating`() {
        val interfaceFailure = assertFailsWith<IllegalArgumentException> {
            runFiles(mapOf(
                "example/ChanceResult.java" to """
                    package example;
                    import com.mojang.serialization.Codec;
                    import com.mojang.serialization.codecs.RecordCodecBuilder;
                    import net.minecraft.world.item.ItemStack;
                    public record ChanceResult(ItemStack stack) {
                        public static final Codec<ChanceResult> CODEC = RecordCodecBuilder.create(inst -> inst.group(
                            ItemStack.CODEC.fieldOf("item")
                        ));
                    }
                """,
                "example/InterfaceSerializer.java" to """
                    package example;
                    import com.mojang.serialization.MapCodec;
                    import com.mojang.serialization.codecs.RecordCodecBuilder;
                    import net.minecraft.world.item.crafting.RecipeSerializer;
                    public interface InterfaceSerializer extends RecipeSerializer<Object> {
                        MapCodec<Object> CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
                            ChanceResult.CODEC.fieldOf("result")
                        ));
                    }
                """
            ))
        }
        assertTrue(interfaceFailure.message!!.contains("concrete source serializer initializer"), interfaceFailure.message)

        val qualifierFailure = assertFailsWith<IllegalArgumentException> {
            runFiles(mapOf(
                "example/BadResult.java" to """
                    package example;
                    import com.mojang.serialization.Codec;
                    import com.mojang.serialization.codecs.RecordCodecBuilder;
                    import net.minecraft.world.item.ItemStack;
                    public record BadResult(ItemStack stack) {
                        static ItemStack receiver() { return null; }
                        public static final Codec<BadResult> CODEC = RecordCodecBuilder.create(inst -> inst.group(
                            receiver().CODEC.fieldOf("item")
                        ));
                    }
                """,
                "example/CuttingSerializer.java" to """
                    package example;
                    import com.mojang.serialization.MapCodec;
                    import com.mojang.serialization.codecs.RecordCodecBuilder;
                    import net.minecraft.world.item.crafting.RecipeSerializer;
                    public class CuttingSerializer implements RecipeSerializer<Object> {
                        private static final MapCodec<Object> CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
                            BadResult.CODEC.fieldOf("result")
                        ));
                    }
                """
            ))
        }
        assertTrue(qualifierFailure.message!!.contains("evaluation-preserving"), qualifierFailure.message)
    }

    @Test fun `LegacyRecipeCodecs ItemStack constructors and set route through LegacyRecipeStacks while ordinary classes stay untouched`() {
        val (outputs, files, _) = runFiles(mapOf(
            "com/modporter/generated/example/compat/LegacyRecipeCodecs.java" to """
                package com.modporter.generated.example.compat;
                import net.minecraft.core.component.DataComponentType;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                public final class LegacyRecipeCodecs {
                    public static ItemStack build(Item item, int count, DataComponentType<String> type, String value) {
                        ItemStack stack = new ItemStack(item, count);
                        ItemStack single = new ItemStack(item);
                        stack.set(type, value);
                        return single;
                    }
                }
            """,
            "example/OrdinaryHelper.java" to """
                package example;
                import net.minecraft.core.component.DataComponentType;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                public final class OrdinaryHelper {
                    public static ItemStack build(Item item, int count, DataComponentType<String> type, String value) {
                        ItemStack stack = new ItemStack(item, count);
                        ItemStack single = new ItemStack(item);
                        stack.set(type, value);
                        return single;
                    }
                }
            """
        ))
        val legacy = outputs.getValue("com/modporter/generated/example/compat/LegacyRecipeCodecs.java")
        assertContains(legacy, "$helper.create(item, count)")
        assertContains(legacy, "$helper.create(item, 1)")
        assertContains(legacy, "$helper.set(stack, type, value)")
        assertFalse(legacy.contains("new ItemStack("), legacy)
        assertEquals(1, Regex(Regex.escape("$helper.install()")).findAll(legacy).count())

        val ordinary = outputs.getValue("example/OrdinaryHelper.java")
        assertContains(ordinary, "new ItemStack(item, count)")
        assertContains(ordinary, "new ItemStack(item)")
        assertContains(ordinary, "stack.set(type, value)")
        assertFalse(ordinary.contains("$helper."), ordinary)

        val support = files.values.single()
        assertContains(support, "public static ItemStack create(ItemLike item, int count)")
        assertContains(support, "public static <T> T set(ItemStack stack, DataComponentType<T> type, T value)")
        assertContains(support, "map.restorePatch(builder.build());")
    }
}

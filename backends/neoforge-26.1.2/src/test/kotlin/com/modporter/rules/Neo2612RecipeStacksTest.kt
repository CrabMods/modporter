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
    private fun run(text: String): Triple<String, Map<Path, String>, Neo2612GeneratedMixins> {
        val project = temp.resolve("project").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public class Codec<T> { public Object decode(Object ops,Object input){return input;} public Object parse(Object ops,Object input){return input;} public Object fieldOf(String name){return this;} public Object optionalFieldOf(String name){return this;} }")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack { public static final com.mojang.serialization.Codec<ItemStack> CODEC = new com.mojang.serialization.Codec<>(); }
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
}

package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportSpecialRecipeTest {
    @TempDir lateinit var root: Path
    private val pass = BackportIdentifierPass()
    private val native = "net.minecraft.world.item.crafting.CraftingBookCategory"
    private val builder = "net.minecraft.data.recipes.SpecialRecipeBuilder"
    private val modern = "() -> make.apply($native.MISC)"
    private val target = "(modporterNativeCategory) -> make.apply($native.MISC)"
    private val input = """
        package sample;
        import $builder;
        import net.minecraft.data.recipes.RecipeOutput;
        import net.minecraft.data.recipes.RecipeProvider;
        import net.minecraft.resources.Identifier;
        class Catalog extends RecipeProvider {
            private void emit(RecipeOutput out, java.util.function.Function<$native, net.minecraft.world.item.crafting.Recipe<?>> make, Identifier id) {
                SpecialRecipeBuilder.special($modern).save(out, id.toString());
            }
        }
    """.trimIndent()

    private fun put(s: String, name: String = "Catalog") =
        root.resolve("src/main/java/sample/$name.java").also {
            Files.createDirectories(it.parent)
            Files.writeString(it, s)
        }

    @Test fun factoryStillCallsTheCapturedFunctionOnceAtSave() {
        for (ending in listOf("\n", "\r\n", "\r")) {
            val source = input.replace("    ", "\t").replace("\n", ending)
            val file = put(source)
            val first = pass.analyze(root)
            assertTrue(first.errors.isEmpty(), first.errors.toString())
            assertEquals(source.replace(modern, target).replace("Identifier", "ResourceLocation"),
                first.changes.single().after)
            assertEquals(source, Files.readString(file))
            assertEquals(first.changes.single().after, pass.apply(root).changes.single().after)
            assertTrue(pass.analyze(root).let { it.errors.isEmpty() && it.changes.isEmpty() })
        }
    }

    @Test fun avoidsCaptureAndPreservesCategoryAndComments() {
        val call = "() -> /* do not evaluate yet */ make.apply($native.MISC)"
        val source = input.replace(modern, call).replace("Identifier id", "Identifier modporterNativeCategory")
            .replace("id.toString()", "modporterNativeCategory.toString()")
        put(source)
        val plan = pass.analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.errors.toString())
        assertEquals(source.replace("() ->", "(modporterNativeCategory1) ->").replace("Identifier", "ResourceLocation"),
            plan.changes.single().after)
    }

    @Test fun forgedSignaturesEscapesAndShadowsFailClosed() {
        for (s in listOf(
            input.replace("java.util.function.Function", "example.Function"),
            input.replace("net.minecraft.data.recipes.RecipeOutput", "other.RecipeOutput"),
            input.replace("extends RecipeProvider", "extends Other"),
            input.replace("class Catalog", "class Catalog<SpecialRecipeBuilder>"),
            input.replace("private void emit", "int net; private void emit"),
            input.replace("private void emit", "int SpecialRecipeBuilder; private void emit"),
            input.replace("SpecialRecipeBuilder.special", "log(); SpecialRecipeBuilder.special"),
            input.replace(").save(out", ").other(out"),
            input.replace("make.apply", "factory().apply"),
            input.replace(".save(out", ".save(other"),
            input.replace("() ->", "(/*do not drop*/) ->"),
            input.replace("class Catalog", "import foo.*; class Catalog")
        )) {
            val file = put(s)
            val result = pass.apply(root)
            assertTrue(result.errors.isNotEmpty(), s)
            assertEquals(s, Files.readString(file))
        }
    }

    @Test fun nonNativeOrUncoveredOperationsDoNotChange() {
        for (s in listOf(input.replace(builder, "example.SpecialRecipeBuilder"),
            input.replace(modern, "() -> make.apply($native.BUILDING)"),
            input.replace(modern, "make"),
            input.replace(modern, "() -> new Custom()"),
            input.replace(modern, "() -> apply($native.MISC)"))) {
            put(s)
            val plan = pass.analyze(root)
            assertTrue(plan.errors.isEmpty(), s)
            assertEquals(s.replace("Identifier", "ResourceLocation"), plan.changes.single().after)
        }
    }

    @Test fun foreignFactoriesAndUnaccountedMixinsCannotAuthorize() {
        val file = put(input)
        for (s in listOf("class SpecialRecipeBuilder {}", "@Mixin(SpecialRecipeBuilder.class) class Hook {}",
            "@Mixin(targets = \"a.b.C\") class Hook {}", "class RecipeProvider {}")) {
            put("package sample; $s", "Other")
            assertTrue(pass.apply(root).errors.isNotEmpty(), s)
            assertEquals(input, Files.readString(file))
        }
    }
}

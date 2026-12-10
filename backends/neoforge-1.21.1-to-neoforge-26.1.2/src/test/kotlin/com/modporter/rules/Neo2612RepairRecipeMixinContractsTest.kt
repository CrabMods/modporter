// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612Recipes
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Neo2612RepairRecipeMixinContractsTest {
    @TempDir
    lateinit var temp: Path

    private val oldSelector =
        "assemble(Lnet/minecraft/world/item/crafting/CraftingInput;Lnet/minecraft/core/HolderLookup\$Provider;)Lnet/minecraft/world/item/ItemStack;"
    private val newSelector =
        "assemble(Lnet/minecraft/world/item/crafting/CraftingInput;)Lnet/minecraft/world/item/ItemStack;"
    private val helperName = "com.modporter.generated.example.v2612.recipes.LegacyRecipeRegistries"

    @Test
    fun `repair HEAD injector keeps its body and restores the source provider through the emitted helper`() {
        val fixture = fixture("positive", repairMixinSource())
        val beforeUnit = fixture.unit.toString()
        val beforeSource = fixture.source.readText()

        val actions = fixture.recipes.plan(fixture.project, fixture.unit)

        assertTrue(actions.isNotEmpty())
        assertEquals(beforeUnit, fixture.unit.toString())
        assertEquals(beforeSource, fixture.source.readText())
        actions.forEach { it() }
        val printed = fixture.unit.toString()
        val handler = fixture.unit.findFirst(com.github.javaparser.ast.body.MethodDeclaration::class.java) {
            it.nameAsString == "repair"
        }.orElseThrow()

        assertEquals(2, handler.parameters.size)
        assertEquals("net.minecraft.world.item.crafting.CraftingInput", handler.getParameter(0).type.resolve().describe())
        assertEquals(
            "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.world.item.ItemStack>",
            handler.getParameter(1).type.resolve().describe()
        )
        assertContains(printed, "method = \"$newSelector\"")
        assertContains(
            printed,
            "final net.minecraft.core.HolderLookup.Provider registries = $helperName.current();"
        )
        assertContains(printed, "// preserve the source body")
        assertContains(printed, "String literal = \"registries.toString()\";")
        assertContains(printed, "if (registries.toString().isEmpty())")
        assertTrue(parseable(printed), printed)

        val generated = fixture.recipes.generated(fixture.project)
        assertEquals(1, generated.size)
        val (helperPath, helperSource) = generated.entries.single()
        assertEquals(
            fixture.project.resolve("src/main/java/${helperName.replace('.', '/')}.java"),
            helperPath
        )
        assertContains(helperSource, "private record Context(HolderLookup.Provider registries)")
        assertContains(helperSource, "CONTEXT.set(new Context(registries));")
        assertContains(helperSource, "return context.registries();")
        assertTrue(parseable(helperSource), helperSource)

        val stable = fixture.unit.toString()
        assertTrue(fixture.recipes.plan(fixture.project, fixture.unit).isEmpty())
        assertEquals(stable, fixture.unit.toString())
    }

    @Test
    fun `unused repair provider is removed without emitting a registry helper`() {
        val source = repairMixinSource(
            selectorExpression = "{\"$oldSelector\"}",
            body = """
                // the source parameter is intentionally unused
                cir.setReturnValue(new ItemStack());
            """.trimIndent()
        )
        val fixture = fixture("unused-provider", source)

        fixture.recipes.plan(fixture.project, fixture.unit).forEach { it() }
        val printed = fixture.unit.toString()
        val handler = fixture.unit.findFirst(com.github.javaparser.ast.body.MethodDeclaration::class.java) {
            it.nameAsString == "repair"
        }.orElseThrow()

        assertEquals(2, handler.parameters.size)
        assertContains(printed, newSelector)
        assertFalse(printed.contains(oldSelector), printed)
        assertFalse(printed.contains("LegacyRecipeRegistries.current()"), printed)
        assertContains(printed, "cir.setReturnValue(new ItemStack());")
        assertTrue(fixture.recipes.generated(fixture.project).isEmpty())
        assertTrue(parseable(printed), printed)
        val stable = fixture.unit.toString()
        assertTrue(fixture.recipes.plan(fixture.project, fixture.unit).isEmpty())
        assertEquals(stable, fixture.unit.toString())
    }

    @Test
    fun `project RepairItemRecipe lookalike remains outside the vanilla injector family`() {
        val source = """
            package example;

            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.CraftingInput;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            class RepairItemRecipe {
                ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) {
                    return new ItemStack();
                }
            }

            @Mixin(RepairItemRecipe.class)
            abstract class ProjectRepairMixin {
                @Inject(method = "$oldSelector", at = @At("HEAD"), cancellable = true)
                private void repair(
                        CraftingInput input,
                        HolderLookup.Provider registries,
                        CallbackInfoReturnable<ItemStack> cir) {
                    registries.toString();
                }
            }
        """.trimIndent()
        val fixture = fixture("lookalike", source)
        val before = fixture.unit.toString()

        assertTrue(fixture.recipes.plan(fixture.project, fixture.unit).isEmpty())
        assertEquals(before, fixture.unit.toString())
        assertTrue(fixture.recipes.generated(fixture.project).isEmpty())
    }

    @Test
    fun `unsupported repair injector selectors targets and callback shapes refuse before mutation`() {
        val cases = listOf(
            Refusal(
                "wrong-descriptor",
                repairMixinSource().replace(
                    oldSelector,
                    "assemble(Lnet/minecraft/world/item/crafting/CraftingInput;I)Lnet/minecraft/world/item/ItemStack;"
                ),
                "one supported @Inject selector"
            ),
            Refusal(
                "plain-selector",
                repairMixinSource(selectorExpression = "\"assemble\""),
                "one supported @Inject selector"
            ),
            Refusal(
                "nonliteral-selector",
                repairMixinSource(
                    selectorExpression = "SELECTOR",
                    extraMembers = "private static final String SELECTOR = \"$oldSelector\";"
                ),
                "literal @Inject selector"
            ),
            Refusal(
                "wildcard-selector",
                repairMixinSource(selectorExpression = "\"assemble*\""),
                "one supported @Inject selector"
            ),
            Refusal(
                "ambiguous-selector",
                repairMixinSource().replace(
                    "method = \"$oldSelector\"",
                    "method = {\"assemble\", \"$oldSelector\"}"
                ),
                "one supported @Inject selector"
            ),
            Refusal(
                "non-head",
                repairMixinSource().replace("@At(\"HEAD\")", "@At(\"RETURN\")"),
                "cancellable HEAD callback"
            ),
            Refusal(
                "locals-wrapper",
                repairMixinSource().replace(
                    "cancellable = true",
                    "cancellable = true, locals = 1"
                ),
                "cancellable HEAD callback"
            ),
            Refusal(
                "slice-wrapper",
                repairMixinSource().replace(
                    "cancellable = true",
                    "cancellable = true, slice = \"legacy\""
                ),
                "cancellable HEAD callback"
            ),
            Refusal(
                "wrong-callback-result",
                repairMixinSource().replace(
                    "CallbackInfoReturnable<ItemStack>",
                    "CallbackInfoReturnable<String>"
                ),
                "cancellable HEAD callback"
            ),
            Refusal(
                "multi-target-wrapper",
                repairMixinSource(
                    mixinTarget = "{RepairItemRecipe.class, OtherTarget.class}",
                    extraTypes = "final class OtherTarget {}"
                ),
                "one exact native target"
            ),
            Refusal(
                "callback-overload-collision",
                repairMixinSource(
                    extraMembers = """
                        private void repair(
                                CraftingInput input,
                                CallbackInfoReturnable<ItemStack> cir) {
                            cir.setReturnValue(new ItemStack());
                        }
                    """.trimIndent()
                ),
                "callback collides after removing the registry parameter"
            ),
            Refusal(
                "provider-reassignment",
                repairMixinSource(
                    body = """
                        registries = null;
                        cir.setReturnValue(new ItemStack());
                    """.trimIndent()
                ),
                "reassigns its 1.21.1 registry context"
            )
        )

        cases.forEach { case ->
            val fixture = fixture(case.name, case.source)
            val beforeUnit = fixture.unit.toString()
            val beforeSource = fixture.source.readText()

            val failure = assertFailsWith<IllegalArgumentException> {
                fixture.recipes.plan(fixture.project, fixture.unit)
            }

            assertContains(failure.message.orEmpty(), case.message)
            assertEquals(beforeUnit, fixture.unit.toString(), case.name)
            assertEquals(beforeSource, fixture.source.readText(), case.name)
            assertTrue(fixture.recipes.generated(fixture.project).isEmpty(), case.name)
        }
    }

    @Test
    fun `repair injector requires the exact old native assemble declaration`() {
        val fixture = fixture(
            "missing-old-native",
            repairMixinSource(),
            repairDeclaration = "public ItemStack assemble(CraftingInput input) { return new ItemStack(); }"
        )
        val before = fixture.unit.toString()

        val failure = assertFailsWith<IllegalArgumentException> {
            fixture.recipes.plan(fixture.project, fixture.unit)
        }

        assertContains(failure.message.orEmpty(), "no exact 1.21.1 native declaration")
        assertEquals(before, fixture.unit.toString())
        assertTrue(fixture.recipes.generated(fixture.project).isEmpty())
    }

    @Test
    fun `registry helper distinguishes explicit null and restores nested and exceptional contexts`() {
        val fixture = fixture("helper-execution", repairMixinSource())
        fixture.recipes.plan(fixture.project, fixture.unit).forEach { it() }
        val helperSource = fixture.recipes.generated(fixture.project).values.single()
        val runtime = temp.resolve("helper-runtime").createDirectories()
        put(
            runtime,
            "com/modporter/generated/example/v2612/recipes/LegacyRecipeRegistries.java",
            helperSource
        )
        runtimeStubs(runtime)
        put(runtime, "example/RegistryContextProbe.java", registryContextProbe())

        val result = compileAndInvoke(runtime)

        assertEquals(
            "explicit-null|fallback|outer|inner|outer-after-inner|null|outer-after-null|" +
                "throw|outer-after-throw|fallback-after-outer|fallback-after-top-throw|cleared",
            result
        )
    }

    private fun fixture(
        name: String,
        sourceText: String,
        repairDeclaration: String =
            "public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) { return new ItemStack(); }"
    ): Fixture {
        val project = temp.resolve(name).createDirectories()
        put(project, "gradle.properties", "mod_id=example\nminecraft_version=1.21.1")
        val sourceRoot = project.resolve("src/main/java").createDirectories()
        val source = put(sourceRoot, "example/RepairMixin.java", sourceText)
        val api = project.resolve("api").createDirectories()
        val stubs = mapOf(
            "net/minecraft/core/HolderLookup.java" to
                "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/world/item/ItemStack.java" to
                "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/crafting/CraftingInput.java" to
                "package net.minecraft.world.item.crafting; public class CraftingInput {}",
            "net/minecraft/world/item/crafting/RepairItemRecipe.java" to """
                package net.minecraft.world.item.crafting;
                import net.minecraft.core.HolderLookup;
                import net.minecraft.world.item.ItemStack;
                public class RepairItemRecipe {
                    $repairDeclaration
                }
            """,
            "org/spongepowered/asm/mixin/Mixin.java" to
                "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/injection/At.java" to
                "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to """
                package org.spongepowered.asm.mixin.injection;
                public @interface Inject {
                    String[] method();
                    At at();
                    boolean cancellable() default false;
                    int locals() default 0;
                    String slice() default "";
                }
            """,
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to
                "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<T> { public void setReturnValue(T value) {} }"
        )
        stubs.forEach { (path, value) -> put(api, path, value) }

        val solver = CombinedTypeSolver()
        solver.add(JavaParserTypeSolver(api))
        solver.add(JavaParserTypeSolver(sourceRoot))
        solver.add(ReflectionTypeSolver())
        val configuration = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        val parsed = JavaParser(configuration).parse(source)
        assertTrue(parsed.isSuccessful, parsed.problems.joinToString())
        return Fixture(project, source, parsed.result.orElseThrow(), Neo2612Recipes())
    }

    private fun repairMixinSource(
        selectorExpression: String = "\"$oldSelector\"",
        mixinTarget: String = "RepairItemRecipe.class",
        body: String = """
            // preserve the source body
            String literal = "registries.toString()";
            if (registries.toString().isEmpty()) {
                cir.setReturnValue(new ItemStack());
            }
        """.trimIndent(),
        extraTypes: String = "",
        extraMembers: String = ""
    ) = """
        package example;

        import net.minecraft.core.HolderLookup;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.crafting.CraftingInput;
        import net.minecraft.world.item.crafting.RepairItemRecipe;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

        @Mixin($mixinTarget)
        abstract class RepairItemRecipeMixin {
            @Inject(method = $selectorExpression, at = @At("HEAD"), cancellable = true)
            private void repair(
                    CraftingInput input,
                    HolderLookup.Provider registries,
                    CallbackInfoReturnable<ItemStack> cir) {
                $body
            }

            $extraMembers
        }

        $extraTypes
    """.trimIndent()

    private fun parseable(source: String): Boolean {
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        return JavaParser(configuration).parse(source).isSuccessful
    }

    private fun runtimeStubs(root: Path) {
        put(
            root,
            "net/minecraft/core/HolderLookup.java",
            "package net.minecraft.core; public interface HolderLookup { interface Provider {} }"
        )
        put(
            root,
            "net/minecraft/server/MinecraftServer.java",
            """
                package net.minecraft.server;
                import net.minecraft.core.HolderLookup;
                public final class MinecraftServer {
                    private final boolean sameThread;
                    private final HolderLookup.Provider registries;
                    public MinecraftServer(boolean sameThread, HolderLookup.Provider registries) {
                        this.sameThread = sameThread;
                        this.registries = registries;
                    }
                    public boolean isSameThread() { return sameThread; }
                    public HolderLookup.Provider registryAccess() { return registries; }
                }
            """
        )
        put(
            root,
            "net/neoforged/neoforge/server/ServerLifecycleHooks.java",
            """
                package net.neoforged.neoforge.server;
                import net.minecraft.server.MinecraftServer;
                public final class ServerLifecycleHooks {
                    private static MinecraftServer current;
                    public static MinecraftServer getCurrentServer() { return current; }
                    public static void setCurrentServer(MinecraftServer server) { current = server; }
                }
            """
        )
        put(
            root,
            "net/minecraft/world/item/ItemStack.java",
            "package net.minecraft.world.item; public class ItemStack {}"
        )
        put(
            root,
            "net/minecraft/world/item/crafting/RecipeInput.java",
            "package net.minecraft.world.item.crafting; public interface RecipeInput {}"
        )
        put(
            root,
            "net/minecraft/world/item/crafting/Recipe.java",
            """
                package net.minecraft.world.item.crafting;
                import net.minecraft.world.item.ItemStack;
                public interface Recipe<I extends RecipeInput> { ItemStack assemble(I input); }
            """
        )
    }

    private fun registryContextProbe() = """
        package example;

        import com.modporter.generated.example.v2612.recipes.LegacyRecipeRegistries;
        import net.minecraft.core.HolderLookup;
        import net.minecraft.server.MinecraftServer;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.crafting.Recipe;
        import net.minecraft.world.item.crafting.RecipeInput;
        import net.neoforged.neoforge.server.ServerLifecycleHooks;

        public final class RegistryContextProbe {
            private static final Input INPUT = new Input();
            private static final ItemStack RESULT = new ItemStack();

            private record NamedProvider(String name) implements HolderLookup.Provider {}
            private static final class Input implements RecipeInput {}
            private static final class Marker extends RuntimeException {}
            private static final class Capture implements Recipe<Input> {
                HolderLookup.Provider observed;
                int calls;
                @Override public ItemStack assemble(Input input) {
                    calls++;
                    observed = LegacyRecipeRegistries.current();
                    return RESULT;
                }
            }

            private static void check(boolean condition, String message) {
                if (!condition) throw new AssertionError(message);
            }

            public static String verify() {
                StringBuilder trace = new StringBuilder();
                NamedProvider fallback = new NamedProvider("fallback");
                NamedProvider outer = new NamedProvider("outer");
                NamedProvider inner = new NamedProvider("inner");
                ServerLifecycleHooks.setCurrentServer(new MinecraftServer(true, fallback));

                Capture explicitNull = new Capture();
                LegacyRecipeRegistries.assemble(explicitNull, INPUT, null);
                check(explicitNull.calls == 1 && explicitNull.observed == null, "explicit null fell through to server fallback");
                trace.append("explicit-null|");
                check(LegacyRecipeRegistries.current() == fallback, "fallback was not restored after explicit null");
                trace.append("fallback|");

                Recipe<Input> nested = input -> {
                    check(LegacyRecipeRegistries.current() == inner, "inner frame missing");
                    trace.append("inner|");
                    return RESULT;
                };
                Recipe<Input> nestedThrow = input -> {
                    check(LegacyRecipeRegistries.current() == inner, "throwing inner frame missing");
                    trace.append("throw|");
                    throw new Marker();
                };
                Recipe<Input> outerRecipe = input -> {
                    check(LegacyRecipeRegistries.current() == outer, "outer frame missing");
                    trace.append("outer|");
                    LegacyRecipeRegistries.assemble(nested, input, inner);
                    check(LegacyRecipeRegistries.current() == outer, "outer frame not restored after inner");
                    trace.append("outer-after-inner|");
                    Capture nestedNull = new Capture();
                    LegacyRecipeRegistries.assemble(nestedNull, input, null);
                    check(nestedNull.calls == 1 && nestedNull.observed == null, "nested null frame missing");
                    trace.append("null|");
                    check(LegacyRecipeRegistries.current() == outer, "outer frame not restored after nested null");
                    trace.append("outer-after-null|");
                    try {
                        LegacyRecipeRegistries.assemble(nestedThrow, input, inner);
                        throw new AssertionError("nested exception did not escape");
                    } catch (Marker expected) {
                        // expected
                    }
                    check(LegacyRecipeRegistries.current() == outer, "outer frame not restored after exception");
                    trace.append("outer-after-throw|");
                    return RESULT;
                };
                LegacyRecipeRegistries.assemble(outerRecipe, INPUT, outer);
                check(LegacyRecipeRegistries.current() == fallback, "fallback not restored after outer frame");
                trace.append("fallback-after-outer|");

                Recipe<Input> topThrow = input -> {
                    check(LegacyRecipeRegistries.current() == outer, "top throwing frame missing");
                    throw new Marker();
                };
                try {
                    LegacyRecipeRegistries.assemble(topThrow, INPUT, outer);
                    throw new AssertionError("top exception did not escape");
                } catch (Marker expected) {
                    // expected
                }
                check(LegacyRecipeRegistries.current() == fallback, "fallback not restored after top exception");
                trace.append("fallback-after-top-throw|");

                ServerLifecycleHooks.setCurrentServer(null);
                try {
                    LegacyRecipeRegistries.current();
                    throw new AssertionError("cleared context remained visible");
                } catch (IllegalStateException expected) {
                    trace.append("cleared");
                }
                return trace.toString();
            }
        }
    """.trimIndent()

    private fun compileAndInvoke(sourceRoot: Path): String {
        val classes = temp.resolve("helper-classes").createDirectories()
        val sources = Files.walk(sourceRoot).use { paths ->
            paths.filter { it.toString().endsWith(".java") }.sorted().toList()
        }
        val diagnostics = ByteArrayOutputStream()
        val arguments = listOf(
            "--release",
            "17",
            "-encoding",
            "UTF-8",
            "-d",
            classes.toString()
        ) + sources.map(Path::toString)
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(
            0,
            compiler.run(null, diagnostics, diagnostics, *arguments.toTypedArray()),
            diagnostics.toString("UTF-8")
        )
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.RegistryContextProbe").getMethod("verify").invoke(null) as String
        }
    }

    private fun put(root: Path, relative: String, source: String): Path {
        val file = root.resolve(relative)
        file.parent.createDirectories()
        file.writeText(source.trimIndent() + "\n")
        return file
    }

    private data class Fixture(
        val project: Path,
        val source: Path,
        val unit: CompilationUnit,
        val recipes: Neo2612Recipes
    )

    private data class Refusal(val name: String, val source: String, val message: String)
}

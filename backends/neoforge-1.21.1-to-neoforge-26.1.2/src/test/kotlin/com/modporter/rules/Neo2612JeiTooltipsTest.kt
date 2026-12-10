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
import kotlin.io.path.*
import kotlin.test.*

class Neo2612JeiTooltipsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun pass(source: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("source").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/network/chat/FormattedText.java" to "package net.minecraft.network.chat; public interface FormattedText {}",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public record Component(String text) implements FormattedText {}",
            "net/minecraft/world/inventory/tooltip/TooltipComponent.java" to "package net.minecraft.world.inventory.tooltip; public interface TooltipComponent {}",
            "com/mojang/datafixers/util/Either.java" to """
                package com.mojang.datafixers.util;
                public record Either<L, R>(L leftValue, R rightValue) {
                    public static <L,R> Either<L,R> left(L value) { return new Either<>(value, null); }
                    public static <L,R> Either<L,R> right(R value) { return new Either<>(null, value); }
                    public java.util.Optional<L> left() { return java.util.Optional.ofNullable(leftValue); }
                }
            """,
            "mezz/jei/api/gui/ingredient/IRecipeSlotView.java" to "package mezz.jei.api.gui.ingredient; public interface IRecipeSlotView { java.util.Optional<Object> getDisplayedIngredient(); }",
            "mezz/jei/api/gui/builder/ITooltipBuilder.java" to """
                package mezz.jei.api.gui.builder;
                import com.mojang.datafixers.util.Either;
                import net.minecraft.network.chat.FormattedText;
                import net.minecraft.world.inventory.tooltip.TooltipComponent;
                public interface ITooltipBuilder {
                    java.util.List<Either<FormattedText, TooltipComponent>> getLines();
                    void addAll(java.util.Collection<? extends FormattedText> text);
                }
            """,
            "mezz/jei/api/gui/ingredient/IRecipeSlotRichTooltipCallback.java" to """
                package mezz.jei.api.gui.ingredient;
                public interface IRecipeSlotRichTooltipCallback { void onRichTooltip(IRecipeSlotView view, mezz.jei.api.gui.builder.ITooltipBuilder tooltip); }
            """,
            "mezz/jei/api/gui/ingredient/IRecipeSlotTooltipCallback.java" to """
                package mezz.jei.api.gui.ingredient;
                import net.minecraft.network.chat.Component;
                import com.mojang.datafixers.util.Either;
                public interface IRecipeSlotTooltipCallback {
                    void onTooltip(IRecipeSlotView view, java.util.List<Component> text);
                    default void onRichTooltip(IRecipeSlotView view, mezz.jei.api.gui.builder.ITooltipBuilder tooltip) {
                        java.util.List<Component> before = new java.util.ArrayList<>();
                        tooltip.getLines().forEach(e -> e.left().ifPresent(f -> { if (f instanceof Component c) before.add(c); }));
                        java.util.List<Component> changed = new java.util.ArrayList<>(before);
                        onTooltip(view, changed);
                        if (!before.equals(changed)) {
                            before.forEach(c -> tooltip.getLines().remove(Either.left(c)));
                            tooltip.addAll(changed);
                        }
                    }
                }
            """,
            "mezz/jei/api/gui/builder/IRecipeSlotBuilder.java" to oldBuilder
        ).forEach { (name, text) -> put(api, name, text) }
        return source to api
    }

    private val oldBuilder = """
        package mezz.jei.api.gui.builder;
        public interface IRecipeSlotBuilder {
            IRecipeSlotBuilder addTooltipCallback(mezz.jei.api.gui.ingredient.IRecipeSlotTooltipCallback callback);
        }
    """

    private fun verify(source: Path, api: Path, name: String) {
        val classes = temp.resolve(name).createDirectories()
        val files = listOf(source.resolve("src/main/java"), api).flatMap { root -> Files.walk(root).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        val args = listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader -> loader.loadClass("example.Probe").getMethod("verify").invoke(null) }
    }

    @Test fun `compiled callbacks keep list edits rich line ordering empty slots and receiver evaluation`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Registration.java", """
            package example;
            import mezz.jei.api.gui.builder.IRecipeSlotBuilder;
            import mezz.jei.api.gui.ingredient.IRecipeSlotView;
            import net.minecraft.network.chat.Component;
            public class Registration {
                public static int receivers, callbacks;
                static IRecipeSlotBuilder receiver(IRecipeSlotBuilder slot) { receivers++; return slot; }
                public static IRecipeSlotBuilder register(IRecipeSlotBuilder slot, boolean edit) {
                    return receiver(
                        slot
                    ).addTooltipCallback(
                        edit ? Registration::editTooltip : (view, text) -> callbacks++
                    );
                }
                private static void editTooltip(IRecipeSlotView view, java.util.List<Component> text) {
                    callbacks++;
                    text.remove(0);
                    text.add(new Component("tail"));
                }
            }
        """)
        val builderFile = put(api, "example/Builder.java", """
            package example;
            public class Builder implements mezz.jei.api.gui.builder.IRecipeSlotBuilder {
                mezz.jei.api.gui.ingredient.IRecipeSlotRichTooltipCallback callback;
                public Builder addTooltipCallback(mezz.jei.api.gui.ingredient.IRecipeSlotTooltipCallback legacy) {
                    this.callback = legacy::onRichTooltip; return this;
                }
                public void show(boolean present, mezz.jei.api.gui.builder.ITooltipBuilder tooltip) {
                    if (present) callback.onRichTooltip(() -> java.util.Optional.of(new Object()), tooltip);
                }
            }
        """)
        put(source, "src/main/java/example/Probe.java", """
            package example;
            import com.mojang.datafixers.util.Either;
            import net.minecraft.network.chat.*;
            import net.minecraft.world.inventory.tooltip.TooltipComponent;
            import java.util.*;
            public class Probe {
                static class Tooltip implements mezz.jei.api.gui.builder.ITooltipBuilder {
                    final List<Either<FormattedText, TooltipComponent>> lines = new ArrayList<>();
                    public List<Either<FormattedText, TooltipComponent>> getLines() { return lines; }
                    public void addAll(Collection<? extends FormattedText> values) { values.forEach(c -> lines.add(Either.left(c))); }
                }
                public static void verify() {
                    for (boolean edit : new boolean[]{false, true}) {
                        Builder builder = new Builder();
                        int receivers = Registration.receivers, callbacks = Registration.callbacks;
                        if (Registration.register(builder, edit) != builder || Registration.receivers != receivers + 1) throw new AssertionError("registration");
                        Tooltip tooltip = new Tooltip();
                        Component a = new Component("a"), b = new Component("b");
                        FormattedText formatted = new FormattedText() {};
                        TooltipComponent image = new TooltipComponent() {};
                        var before = List.<Either<FormattedText, TooltipComponent>>of(Either.left(a), Either.left(formatted), Either.right(image), Either.left(b), Either.left(a));
                        tooltip.lines.addAll(before);
                        builder.show(false, tooltip);
                        if (Registration.callbacks != callbacks || !tooltip.lines.equals(before)) throw new AssertionError("empty slot");
                        builder.show(true, tooltip);
                        if (Registration.callbacks != callbacks + 1) throw new AssertionError("callback count");
                        var expected = edit ? List.<Either<FormattedText, TooltipComponent>>of(Either.left(formatted), Either.right(image), Either.left(b), Either.left(a), Either.left(new Component("tail"))) : before;
                        if (!tooltip.lines.equals(expected)) throw new AssertionError("line order:" + tooltip.lines);
                    }
                }
            }
        """)
        verify(source, api, "source-classes")
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        val callback = com.github.javaparser.StaticJavaParser.parse(text)
            .findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java)
            .single { it.nameAsString == "addTooltipCallback" }
        assertTrue(callback.scope.orElseThrow().toString().endsWith(".LegacyJeiTooltips"), text)
        assertEquals("receiver(slot)", callback.getArgument(0).toString())
        assertContains(callback.getArgument(1).toString(), "edit ? Registration::editTooltip")
        put(api, "mezz/jei/api/gui/builder/IRecipeSlotBuilder.java", """
            package mezz.jei.api.gui.builder;
            public interface IRecipeSlotBuilder { IRecipeSlotBuilder addRichTooltipCallback(mezz.jei.api.gui.ingredient.IRecipeSlotRichTooltipCallback callback); }
        """)
        builderFile.writeText("""
            package example;
            public class Builder implements mezz.jei.api.gui.builder.IRecipeSlotBuilder {
                mezz.jei.api.gui.ingredient.IRecipeSlotRichTooltipCallback callback;
                public Builder addRichTooltipCallback(mezz.jei.api.gui.ingredient.IRecipeSlotRichTooltipCallback callback) { this.callback = callback; return this; }
                public void show(boolean present, mezz.jei.api.gui.builder.ITooltipBuilder tooltip) {
                    callback.onRichTooltip(() -> present ? java.util.Optional.of(new Object()) : java.util.Optional.empty(), tooltip);
                }
            }
        """.trimIndent())
        verify(source, api, "target-classes")
    }

    @Test fun `a callback value needs explicit interface transport and refuses all Java writes`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Registration.java", """
            package example;
            class Registration {
                void register(mezz.jei.api.gui.builder.IRecipeSlotBuilder slot, mezz.jei.api.gui.ingredient.IRecipeSlotTooltipCallback callback) {
                    slot.addTooltipCallback(callback);
                }
            }
        """)
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "inline lambda or a source-bound static callback" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }
}

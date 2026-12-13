package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyGuiFinish
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 AbstractButton#onPress() presses and overrides on 26.1.2 AbstractButton#onPress(InputWithModifiers). */
class Neo2612ButtonContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    @Test fun `loading overlay defers only the unbound registered icon before stack construction`() {
        fun render(entry: String): String {
            val parser = com.github.javaparser.JavaParser()
            val registry = parser.parse("""
                package sample;
                import $entry;
                class Icons { public static final ItemEntry<Item> HAT = register(); }
            """.trimIndent()).result.orElseThrow()
            val file = put(temp, "HatButton.java", """
                package sample.ui;
                import sample.Icons;
                class HatButton extends Button {
                    public void renderString(GuiGraphics graphics, Font pFont, int pColor) {
                        ItemStack icon = Icons.HAT.asStack();
                        graphics.renderItem(icon, getX() + 2, getY() + 2);
                    }
                }
            """)
            val unit = parser.parse(file).result.orElseThrow()
            val rule = Neo2612LegacyGuiFinish(temp, units = listOf(registry, unit))
            rule.plan(unit).single().invoke()
            assertTrue(rule.plan(unit).isEmpty())
            return unit.toString()
        }
        val text = render("com.tterrag.registrate.util.entry.ItemEntry")
        val guard = "getOverlay() instanceof net.minecraft.client.gui.screens.LoadingOverlay && " +
            "!Icons.HAT.get().builtInRegistryHolder().areComponentsBound()"
        assertContains(text, guard)
        assertTrue(text.indexOf("extractDefaultSprite") < text.indexOf(guard))
        assertTrue(text.indexOf(guard) < text.indexOf("Icons.HAT.asStack()"))
        assertContains(text, "graphics.renderItem(icon")
        assertFalse("areComponentsBound" in render("other.ItemEntry"))
    }

    private fun pass(source: Path): com.modporter.core.pipeline.PassResult {
        val api = temp.resolve("api")
        if (!api.exists()) mapOf(
            "com/mojang/blaze3d/platform/Window.java" to "package com.mojang.blaze3d.platform; public class Window { public void setGuiScale(double scale) {} }",
            "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics {}",
            "net/minecraft/client/gui/components/AbstractButton.java" to "package net.minecraft.client.gui.components; public abstract class AbstractButton { public final void render(net.minecraft.client.gui.GuiGraphics g, int x, int y, float p) { renderWidget(g, x, y, p); } public abstract void onPress(); protected void renderWidget(net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {} }",
            "net/minecraft/client/gui/components/Button.java" to "package net.minecraft.client.gui.components; public class Button extends AbstractButton { public void onPress() {} @Override protected void renderWidget(net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {} }",
            "net/minecraft/client/gui/components/CycleButton.java" to "package net.minecraft.client.gui.components; public class CycleButton extends AbstractButton { public void onPress() {} }"
        ).forEach { (path, code) -> put(api, path, code) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun project(name: String, code: String): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/Gate.java", code)
    }

    private val gate = """
        package example;
        import net.minecraft.client.gui.components.*;
        public class Gate {
            static int count;
            static class Counting extends Button {
                @Override public void onPress() { super.onPress(); count++; }
            }
            Button find() { return null; }
            Counting counting() { return null; }
            @SuppressWarnings("unchecked") static <T> T unchecked(Object value) { return (T) value; }
            void run(java.util.List<Button> buttons) {
                find().onPress();
                buttons.get(0).onPress();
                counting().onPress();
                Button anonymous = new Button() { @Override public void onPress() { count--; } };
                anonymous.onPress();
                java.util.List<Object> children = new java.util.ArrayList<>();
                children.stream().filter(Button.class::isInstance).map(Button.class::cast).filter(button -> button != null).findFirst().orElseThrow().onPress();
            }
        }
    """

    @Test fun `button presses take a neutral input and overrides take the input parameter`() {
        val root = project("accepted", gate)
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Gate.java").readText()
        assertEquals(5, Regex(Regex.escape("onPress(new net.minecraft.client.input.KeyEvent(-1, 0, 0))")).findAll(output).count(), output)
        assertEquals(2, Regex(Regex.escape("public void onPress(net.minecraft.client.input.InputWithModifiers modporter\$input)")).findAll(output).count(), output)
        assertTrue(output.contains("super.onPress(modporter\$input);"), output)
        assertFalse(output.contains("onPress()"), output)
    }

    @Test fun `a press through a receiver typed above Button or not typable refuses atomically`() {
        val cases = mapOf(
            "above" to gate.replace("Button find()", "AbstractButton find()"),
            // A generic method reference result (`map(Gate::unchecked)`) is not typed; the press may or may not reach a button.
            "untyped" to gate.replace("anonymous.onPress();", "anonymous.onPress();\n        java.util.List<Object> children = new java.util.ArrayList<>();\n" +
                "        children.stream().filter(Button.class::isInstance).map(Gate::unchecked).findFirst().orElseThrow().onPress();"))
        for ((name, code) in cases) {
            val root = project("refused-$name", code)
            val before = root.resolve("src/main/java/example/Gate.java").readText()
            val result = pass(root)
            val expected = if (name == "above") listOf("typed above Button", "CycleButton") else listOf("Cannot type the receiver", "Gate::unchecked")
            assertTrue(result.errors.any { error -> expected.all { it in error } }, result.errors.joinToString())
            assertEquals(before, root.resolve("src/main/java/example/Gate.java").readText(), name)
        }
    }

    @Test fun `an old super render call cannot recursively dispatch through the final widget hook`() {
        val root = project("parent-dispatch", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            public class Gate extends Button {
                @Override public void renderWidget(GuiGraphics g, int x, int y, float partial) {
                    if (x > 0) {
                        super.render(g, x, y, partial);
                    }
                }
            }
        """)
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Gate.java").readText()
        val body = com.github.javaparser.StaticJavaParser.parse(output).getClassByName("Gate").get()
            .getMethodsByName("extractContents").single().body.get().toString()
        assertContains(body, "if (x > 0)")
        assertContains(body, "this.extractDefaultSprite(g)")
        assertContains(body, "this.extractDefaultLabel(")
        assertFalse(body.contains("super."), body)
    }

    @Test fun `AbstractButton renderWidget migrates to extractContents and Window setGuiScale rounds to int`() {
        val root = project("widget-and-scale", """
            package example;
            import com.mojang.blaze3d.platform.Window;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            public class CustomButton extends Button {
                @Override protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
                    super.renderWidget(guiGraphics, mouseX, mouseY, partialTick);
                }
                void scale(Window w, double d) {
                    w.setGuiScale(d);
                }
            }
        """)
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Gate.java").readText()
        assertTrue(output.contains("void extractContents(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick)"), output)
        assertTrue(output.contains("this.extractDefaultSprite(guiGraphics);"), output)
        assertTrue(output.contains("this.extractDefaultLabel(guiGraphics.textRendererForWidget(this, net.minecraft.client.gui.GuiGraphicsExtractor.HoveredTextEffects.NONE));"), output)
        assertTrue(output.contains("w.setGuiScale((int) Math.max(1L, Math.round(d)));"), output)
    }
}

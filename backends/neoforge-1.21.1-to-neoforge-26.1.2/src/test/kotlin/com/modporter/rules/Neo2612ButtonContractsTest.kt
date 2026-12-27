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
            "net/minecraft/client/gui/components/AbstractWidget.java" to "package net.minecraft.client.gui.components; public abstract class AbstractWidget { public final void render(net.minecraft.client.gui.GuiGraphics g, int x, int y, float p) { renderWidget(g, x, y, p); } protected abstract void renderWidget(net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick); public void setX(int x) {} public void setY(int y) {} }",
            "net/minecraft/client/gui/components/AbstractButton.java" to "package net.minecraft.client.gui.components; public abstract class AbstractButton extends AbstractWidget { public abstract void onPress(); @Override protected void renderWidget(net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {} }",
            "net/minecraft/client/gui/components/Button.java" to "package net.minecraft.client.gui.components; public class Button extends AbstractButton { public void onPress() {} @Override protected void renderWidget(net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {} }",
            "net/minecraft/client/gui/components/ImageButton.java" to "package net.minecraft.client.gui.components; public class ImageButton extends Button { @Override public void renderWidget(net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {} }",
            "net/minecraft/client/gui/components/AbstractSliderButton.java" to "package net.minecraft.client.gui.components; public abstract class AbstractSliderButton extends AbstractWidget { @Override public void renderWidget(net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {} }",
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

    @Test fun `anonymous subclasses of concrete button and widget bases migrate renderWidget and super calls without recursion`() {
        val root = project("anonymous-concrete-bases", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.AbstractSliderButton;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.ImageButton;
            public class ScreenButtons {
                static class CustomImageButton extends ImageButton {
                    @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                }
                boolean recipeOpen;
                ImageButton makeFirst() {
                    return new CustomImageButton() {
                        @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                            super.renderWidget(g, mx, my, pt);
                            setX(recipeOpen ? 2 : -22);
                            setY(recipeOpen ? -22 : 2);
                        }
                    };
                }
                ImageButton makeSecondStaleSuper() {
                    return new CustomImageButton() {
                        @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                            super.render(g, mx, my, pt);
                            setX(recipeOpen ? 24 : -22);
                        }
                    };
                }
                static class NamedChild extends CustomImageButton {
                    @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                        if (mx > 0) {
                            super.render(g, mx, my, pt);
                        } else {
                            super.renderWidget(g, mx, my, pt);
                        }
                    }
                }
                Button makePlainButton(boolean visible) {
                    return new Button() {
                        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                            if (visible) super.renderWidget(g, mx, my, pt);
                        }
                    };
                }
                AbstractSliderButton makeSlider() {
                    return new AbstractSliderButton() {
                        @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                            super.renderWidget(g, mx, my, pt);
                        }
                    };
                }
            }
        """)
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Gate.java").readText()
        assertFalse("renderWidget" in output, output)
        assertFalse("extractRenderState" in output, output)
        assertEquals(4, Regex(Regex.escape("super.extractContents(g, mx, my, pt);")).findAll(output).count(), output)
        assertEquals(1, Regex(Regex.escape("this.extractDefaultSprite(g);")).findAll(output).count(), output)
        assertEquals(1, Regex(Regex.escape("this.extractDefaultLabel(")).findAll(output).count(), output)
        assertContains(output, "public void extractWidgetRenderState(GuiGraphicsExtractor g, int mx, int my, float pt)")
        assertContains(output, "super.extractWidgetRenderState(g, mx, my, pt);")
        assertContains(output, "setX(recipeOpen ? 2 : -22);")
        assertContains(output, "setY(recipeOpen ? -22 : 2);")
    }

    @Test fun `nested anonymous classes keep independent super bindings and leave unrelated renderWidget intact`() {
        val root = project("nested-anonymous", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.ImageButton;
            public class Nested {
                static class Plain {
                    public void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                }
                Button outer() {
                    return new Button() {
                        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                            super.renderWidget(g, mx, my, pt);
                            ImageButton inner = new ImageButton() {
                                @Override public void renderWidget(GuiGraphics g2, int x2, int y2, float p2) {
                                    super.renderWidget(g2, x2, y2, p2);
                                }
                            };
                            Plain unrelated = new Plain() {
                                @Override public void renderWidget(GuiGraphics g3, int x3, int y3, float p3) {
                                    super.renderWidget(g3, x3, y3, p3);
                                }
                            };
                        }
                    };
                }
            }
        """)
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Gate.java").readText()
        assertContains(output, "this.extractDefaultSprite(g);")
        assertContains(output, "super.extractContents(g2, x2, y2, p2);")
        assertContains(output, "public void renderWidget(GuiGraphicsExtractor g3, int x3, int y3, float p3)")
        assertContains(output, "super.renderWidget(g3, x3, y3, p3);")
        assertFalse("extractRenderState" in output, output)
    }

    @Test fun `ordinary same-name methods, unrelated superclasses, and other overloads remain untouched`() {
        val root = project("negative-non-overrides", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.ImageButton;
            public class Negatives {
                static class Ordinary {
                    public void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                }
                static class UnrelatedBase {
                    protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                }
                static class UnrelatedSub extends UnrelatedBase {
                    @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                        super.renderWidget(g, mx, my, pt);
                    }
                }
                UnrelatedBase anonUnrelated() {
                    return new UnrelatedBase() {
                        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                            super.renderWidget(g, mx, my, pt);
                        }
                    };
                }
                Runnable ifaceAnon() {
                    return new Runnable() {
                        @Override public void run() {}
                        void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                    };
                }
                static class Overloads extends Button {
                    public void renderWidget(GuiGraphics g, int mx, int my) {}
                    public void renderWidget(GuiGraphics g, int mx, int my, double pt) {}
                    public int renderWidget(GuiGraphics g, int mx, int my, float pt) { return 0; }
                }
                static class StaticOverload extends Button {
                    public static void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                }
                ImageButton anonOverloads() {
                    return new ImageButton() {
                        public void renderWidget(GuiGraphics g, int mx, int my) {}
                        public void renderWidget(GuiGraphics g, int mx, int my, double pt) {}
                    };
                }
            }
        """)
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Gate.java").readText()
        assertFalse("extractContents" in output, output)
        assertFalse("extractWidgetRenderState" in output, output)
        assertEquals(13, Regex("""\brenderWidget\b""").findAll(output).count(), output)
    }

    @Test fun `conflicting targets and unprovable hierarchies refuse conservatively without editing`() {
        val cases = mapOf(
            "conflicting-named" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.client.gui.components.Button;
                public class Conflict extends Button {
                    @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                    protected void extractContents(GuiGraphics g, int mx, int my, float pt) {}
                }
            """ to "Conflicting widget render target"),
            "conflicting-anon" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.client.gui.components.ImageButton;
                public class ConflictAnon {
                    ImageButton make() {
                        return new ImageButton() {
                            @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                            public void extractWidgetRenderState(GuiGraphics g, int mx, int my, float pt) {}
                        };
                    }
                }
            """ to "Conflicting widget render target"),
            "unprovable-named-super" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                public class Mystery extends UnknownExternalButton {
                    @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                }
            """ to "UnknownExternalButton"),
            "unprovable-anon-super" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                public class MysteryAnon {
                    Object make() {
                        return new UnknownExternalButton() {
                            @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                        };
                    }
                }
            """ to "Unsolved symbol"),
            "unprovable-transitive-super" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                public class Transitive {
                    static class Mid extends UnknownExternalBase {}
                    Object make() {
                        return new Mid() {
                            @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {}
                        };
                    }
                }
            """ to "UnknownExternalBase"),
            "abstract-widget-super-render" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.client.gui.components.AbstractWidget;
                public class DirectWidget {
                    AbstractWidget make() {
                        return new AbstractWidget() {
                            @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                                super.render(g, mx, my, pt);
                            }
                        };
                    }
                }
            """ to "without a concrete superclass widget render implementation"),
            "qualified-super" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.client.gui.components.ImageButton;
                public class Qualified extends ImageButton {
                    @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                        Qualified.super.renderWidget(g, mx, my, pt);
                    }
                }
            """ to "Qualified super"),
            "side-effect-default-button-super-args" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.client.gui.components.Button;
                public class SideEffectArgs extends Button {
                    int nextX() { return 1; }
                    @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                        super.renderWidget(g, nextX(), my++, pt);
                    }
                }
            """ to "side-effecting arguments"),
            "side-effect-default-button-anon-super-args" to ("""
                package example;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.client.gui.components.Button;
                public class SideEffectAnonArgs {
                    int nextX() { return 1; }
                    Button make() {
                        return new Button() {
                            @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                                super.render(g, nextX(), my++, pt);
                            }
                        };
                    }
                }
            """ to "side-effecting arguments")
        )
        for ((name, pair) in cases) {
            val (code, expected) = pair
            val root = project("refused-widget-$name", code)
            val file = root.resolve("src/main/java/example/Gate.java")
            val before = file.readText()
            val result = pass(root)
            assertTrue(result.errors.any { expected in it }, "$name: ${result.errors.joinToString()}")
            assertEquals(before, file.readText(), name)
        }
        // Directly exercise Neo2612ButtonContracts.plan on unprovable named/transitive hierarchies (independent of earlier passes).
        val api = temp.resolve("api")
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api), ReflectionTypeSolver())
        val cfg = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        val parser = com.github.javaparser.JavaParser(cfg)
        for (unprovable in listOf(
            "package example; import net.minecraft.client.gui.GuiGraphics; public class M extends UnknownExternalButton { public void renderWidget(GuiGraphics g, int x, int y, float p) {} }",
            "package example; import net.minecraft.client.gui.GuiGraphics; public class A { Object f() { return new UnknownExternalButton() { public void renderWidget(GuiGraphics g, int x, int y, float p) {} }; } }",
            "package example; import net.minecraft.client.gui.GuiGraphics; public class T { static class Mid extends UnknownExternalBase {} Object f() { return new Mid() { public void renderWidget(GuiGraphics g, int x, int y, float p) {} }; } }"
        )) {
            val cu = parser.parse(unprovable).result.orElseThrow()
            val err = assertFailsWith<IllegalArgumentException> {
                com.modporter.rules.neoforge1211to2612.Neo2612ButtonContracts.plan(cu, solver)
            }
            assertContains(err.message.orEmpty(), "Cannot prove widget/button hierarchy")
        }
    }

    @Test fun `same-name 4-arg super overloads stay untouched while real widget super calls migrate`() {
        val root = project("super-overload-precision", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.ImageButton;
            public class OverloadPrecision {
                static class CustomBaseButton extends Button {
                    protected void renderWidget(GuiGraphics g, int x, int y, double scale) {}
                    protected void render(GuiGraphics g, int x, int y, double scale) {}
                }
                static class NamedSub extends CustomBaseButton {
                    @Override protected void renderWidget(GuiGraphics g, int x, int y, float pt) {
                        super.renderWidget(g, x, y, (double) pt);
                        super.render(g, x, y, (double) pt);
                        super.renderWidget(g, x, y, pt);
                    }
                    void helper(GuiGraphics g, int x, int y, double scale) {
                        super.renderWidget(g, x, y, scale);
                    }
                }
                static class CustomImageBase extends ImageButton {
                    protected void renderWidget(GuiGraphics g, int x, int y, double scale) {}
                }
                int nextX() { return 1; }
                ImageButton anonSub() {
                    return new CustomImageBase() {
                        @Override public void renderWidget(GuiGraphics g, int x, int y, float pt) {
                            super.renderWidget(g, x, y, (double) pt);
                            super.renderWidget(g, nextX(), y++, pt);
                        }
                    };
                }
            }
        """)
        val result = pass(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Gate.java").readText()
        assertContains(output, "protected void renderWidget(GuiGraphicsExtractor g, int x, int y, double scale)")
        assertContains(output, "protected void render(GuiGraphicsExtractor g, int x, int y, double scale)")
        assertContains(output, "super.renderWidget(g, x, y, (double) pt);")
        assertContains(output, "super.render(g, x, y, (double) pt);")
        assertContains(output, "super.renderWidget(g, x, y, scale);")
        assertContains(output, "this.extractDefaultSprite(g);")
        assertContains(output, "this.extractDefaultLabel(")
        assertContains(output, "super.extractContents(g, nextX(), y++, pt);")
        assertFalse("extractRenderState" in output, output)
    }
}

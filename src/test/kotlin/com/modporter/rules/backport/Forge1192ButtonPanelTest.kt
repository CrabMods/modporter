package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ButtonPanelTest {
    @TempDir lateinit var root: Path
    private val dir get() = root.resolve("src/main/java/palette").createDirectories()
    private val panel get() = dir.resolve("Picker.java")
    private val options get() = dir.resolve("Shade.java")
    private val extra get() = dir.resolve("Caller.java")
    private val pass = Forge1192ScreenFrame
    private val screen = """
        package palette;

        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.client.gui.components.Tooltip;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.network.chat.Component;

        public class Picker extends Screen {
            private static final int CELL = 80;
            public Picker(Component text) { super(text); }

            @Override protected void init() {
                tile(0, 0, Shade.FIRST);
                tile(1, 0, Shade.SECOND);
                tile(0, 1, Shade.THIRD);
                tile(1, 1, Shade.FOURTH);
            }

            @Override public void render(GuiGraphics canvas, int a, int b, float tick) {
                renderBackground(canvas);
                canvas.drawCenteredString(font, title, width / 2, height / 2 - 50, 0xff22ee33);
                super.render(canvas, a, b, tick);
            }

            @Override public boolean keyPressed(int key, int scancode, int flags) {
                return super.keyPressed(key, scancode, flags);
            }

            private void tile(int x, int y, Shade shade) {
                Button cell = Button.builder(caption(shade), value -> choose(value, shade))
                        .pos(left(x), top(y)).size(CELL, 20)
                        .tooltip(explain(shade)).build();
                cell.active = shade.enabled;
                addRenderableWidget(cell);
            }

            private void choose(Button widget, Shade shade) {
                shade.step();
                widget.setMessage(caption(shade));
                widget.setTooltip(explain(shade));
            }

            private int left(int x) { Shade.trace("x"); return x * 90 + 10; }
            private int top(int y) { Shade.trace("y"); return y * 28 + 10; }
            private Component caption(Shade shade) { return Component.literal(shade.label()); }
            private Tooltip explain(Shade shade) { return Tooltip.create(Component.literal(shade.hint())); }
        }
    """.trimIndent()
    private val input = """
        package palette;

        public enum Shade {
            FIRST(true), SECOND(false), THIRD(true), FOURTH(true);
            public static final IllegalStateException ERROR = new IllegalStateException("hint");
            public static final java.util.List<String> events = new java.util.ArrayList<>();
            public final boolean enabled;
            public boolean fail;
            private int index, reads;
            Shade(boolean enabled) { this.enabled = enabled; }
            static void trace(String value) { events.add(value); }
            String label() { trace("caption" + index); return "L" + index; }
            String hint() {
                trace("hint" + index + ":" + (++reads));
                if (fail) throw ERROR;
                return "H" + index + "." + reads;
            }
            void step() { trace("press" + (++index)); }
        }
    """.trimIndent()
    private val launch = """
        package palette;
        import net.minecraft.client.Minecraft;
        import net.minecraft.network.chat.Component;
        final class Caller {
            void show(Component title) { Minecraft.getInstance().setScreen(new Picker(title)); }
        }
    """.trimIndent()

    private fun install(src: String = screen) {
        panel.writeText(src)
        options.writeText(input)
    }

    private fun hold(src: String, note: String) {
        install(src)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val check = pass.analyze(root)
        assertTrue(check.refusals.isNotEmpty() && check.changes.isEmpty(), note)
        assertEquals(check, pass.apply(root))
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root), note)
    }

    @Test fun privatePressAndDeferredQueuePreserveAuthoredControlFlow() {
        install(screen.replace("\n", "\r\n"))
        extra.writeText(launch)
        val dry = pass.analyze(root)
        assertEquals(1, dry.changeCount, dry.toString())
        assertEquals(screen.replace("\n", "\r\n"), panel.readText())
        assertEquals(dry, pass.apply(root))
        assertEquals(0, pass.apply(root).changeCount)
        val text = panel.readText()
        assertContains(text, "modporterButton(caption(shade), value -> choose(value, shade), left(x), top(y), CELL, 20, explain(shade))")
        assertContains(text, "((ModPortButton) widget).modporterHint(explain(shade))")
        assertContains(text, "new ModPortHint(Component.literal(shade.hint()))")
        assertContains(text, "net.minecraft.client.gui.narration.NarratedElementType.HINT")
        assertContains(text, "now && net.minecraft.Util.getMillis() - start > 0L")
        assertContains(text, "face.split(text, 170)")
        assertContains(text, "pre.isCanceled()")
        assertContains(text, "onRenderTooltipColor(")
        assertContains(text, "super.render(canvas, a, b, tick);\r\n        modporterFlush(canvas, a, b);")
        assertContains(text, "shade.step();\r\n        widget.setMessage(caption(shade));")
        assertFalse(text.contains("Button.OnTooltip"))
        assertFalse(text.replace("\r\n", "").contains('\n'))
        assertEquals(launch, extra.readText())
        assertEquals(input, options.readText())
    }

    @Test fun rejectUnprovenDimensionsBuildersAndEscapedPressTargets() {
        for ((old, new) in listOf(
            "CELL = 80" to "CELL = 250",
            ".size(CELL, 20)" to ".size(CELL, 18)",
            ".size(CELL, 20)" to ".size(cellWidth(), 20)",
            ".tooltip(explain(shade))" to ".tooltip(explain(shade)).createNarration(x -> x.get())",
            "value -> choose(value, shade)" to "value -> register(value, shade)",
            "private void choose" to "public void choose",
            "shade.step();" to "keep(widget); shade.step();",
            "shade.step();" to "choose(null, shade); shade.step();",
            "widget.setTooltip(explain(shade))" to "widget.setTooltip(explain(Shade.FIRST))",
            "Tooltip.create(Component.literal(shade.hint()))" to "Tooltip.create(Component.literal(shade.hint()), title)",
            "cell.active = shade.enabled;" to "cell.active = shade.enabled; cell.setTooltipDelay(50);",
            "addRenderableWidget(cell)" to "capture(cell)",
            "renderBackground(canvas);" to "renderBackground(canvas); consume(canvas);",
            "class Picker extends Screen {" to "class Picker extends Screen { Object modporterPending;",
            "private int left" to "private void setFocused(Object value) {} private int left"
        )) {
            assertContains(screen, old)
            hold(screen.replace(old, new), new)
        }
    }

    @Test fun permitImmediateInstallationButNeverAReaderSubclassOrForgedOwner() {
        for (body in listOf(
            launch.replace("Minecraft.getInstance().setScreen(new Picker(title));", "Picker p = new Picker(title);"),
            launch.replace("new Picker(title)", "new Picker(title) {}"),
            launch.replace("Minecraft.getInstance()", "other"),
            launch.replace("setScreen", "install"),
            "package palette; class Sub extends Picker { Sub(net.minecraft.network.chat.Component x) { super(x); } }",
            "package net.minecraft.client.gui.components; class Button {}",
            "package net.minecraft.client; class Minecraft {}",
            "package net.minecraftforge.client; class ForgeHooksClient {}",
            "package palette; class Caller { Object x = Picker::new; }"
        )) {
            extra.writeText(body)
            hold(screen, body)
        }
    }
}

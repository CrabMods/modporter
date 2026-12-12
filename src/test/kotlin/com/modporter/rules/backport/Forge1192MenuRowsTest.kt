package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192MenuRowsTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192MenuRows
    private val input = """
        package action;

        import java.util.ArrayList;
        import java.util.List;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.components.Button;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.network.chat.Component;
        import net.minecraft.util.FormattedCharSequence;

        public class Panel extends Screen {
            private static final int SIZE = 20;
            private final Input model;
            private final List<FormattedCharSequence> lines = List.of();
            private int available;
            public Panel(Input model) {
                super(Component.literal("Jobs"));
                this.model = model;
            }
            public static void open(Input input) {
                Minecraft.getInstance().setScreen(new Panel(input));
            }
            @Override protected void init() {
                this.available = Math.max(146, Math.min(520, this.width - 48));
                addRenderableWidget(Button.builder(Component.literal("\u00D7"), b -> model.tap("x"))
                    .bounds(available - 24, 3, 16, 16).build());
                row(28, model.first(), model.next(), model.last());
                Button beta = Button.builder(Component.literal("β"), b -> model.tap("beta"))
                    .bounds(0, 54, 44, SIZE).build();
                beta.active = model.ready(0);
                addRenderableWidget(beta);
                Button gamma = addRenderableWidget(Button.builder(Component.literal("gamma"), b -> model.tap("gamma"))
                    .bounds(48, 54, 43, SIZE).build());
                gamma.active = model.ready(1);
            }
            private void row(int y, boolean first, boolean next, boolean last) {
                List<Button> buttons = new ArrayList<>();
                if (first) {
                    buttons.add(Button.builder(Component.literal("alpha"), b -> model.tap("a")).bounds(0, y, 0, SIZE).build());
                }
                if (next) {
                    buttons.add(Button.builder(Component.literal("second"), b -> model.tap("b")).bounds(0, y, 0, SIZE).build());
                }
                if (last) {
                    buttons.add(Button.builder(Component.literal("last"), b -> model.tap("c")).bounds(0, y, 0, SIZE).build());
                }
                if (buttons.isEmpty()) { return; }
                int gap = 8;
                int span = (available - gap * (buttons.size() - 1)) / buttons.size();
                int x = 7;
                for (Button control : buttons) {
                    control.setX(x);
                    control.setY(y);
                    control.setWidth(span);
                    addRenderableWidget(control);
                    x += span + gap;
                }
            }
            @Override public void render(GuiGraphics gui, int mx, int my, float delta) {
                gui.fill(0, 0, this.width, this.height, 0x88000000);
                gui.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xffffff);
                int top = 32;
                for (FormattedCharSequence text : lines) {
                    gui.drawCenteredString(this.font, text, this.width / 2, top, 0xffffff);
                    top += 12;
                }
                super.render(gui, mx, my, delta);
            }
        }
    """.trimIndent()
    private fun put(path: String, code: String) = dir.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(code)
    }
    private fun panel(text: String = input) = put("src/main/java/action/Panel.java", text)
    private fun peer(text: String) = put("src/aux/java/app/Peer.java", text)

    @Test fun registrationAndEffectsStayOnTheirOwnSideOfThePress() {
        val before = input.replace("    ", "\t").replace("\n", "\r\n")
        val file = panel(before)
        val external = peer("package app; import action.Panel; class Peer { void on(Input v){ Panel.open(v); } }")
        val context = external.readText()
        val dry = pass.analyze(dir)
        assertEquals(1, dry.changeCount, dry.toString())
        assertEquals(before, file.readText())
        assertEquals(dry, pass.apply(dir))
        assertEquals(context, external.readText())
        val out = file.readText()
        assertTrue("modporterButton(Component.literal(\"\\u00D7\"), b -> model.tap(\"x\"), available - 24, 3, 16, 16)" in out)
        assertTrue("private Button modporterButton" in out)
        assertTrue("control.x = x;" in out && "control.y = y;" in out)
        assertTrue("control.setWidth(span);" in out)
        assertTrue(out.indexOf("beta.active = model.ready(0)") < out.indexOf("addRenderableWidget(beta)"))
        assertTrue(out.indexOf("Button gamma = addRenderableWidget") < out.indexOf("gamma.active = model.ready(1)"))
        assertTrue("GuiComponent.fill(gui, 0, 0" in out)
        assertTrue("GuiComponent.drawCenteredString(gui, this.font, text" in out)
        assertTrue("super.render(gui, mx, my, delta)" in out)
        assertFalse("GuiGraphics" in out)
        assertFalse("Button.builder" in out)
        assertFalse("\n" in out.replace("\r\n", ""))
        assertEquals(0, pass.apply(dir).changeCount)
    }

    private fun hold(code: String, reason: String) {
        val path = panel(code)
        val dry = pass.analyze(dir)
        assertEquals(0, dry.changeCount, reason)
        assertEquals(dry, pass.apply(dir), reason)
        assertEquals("forge1192-menu-action-rows", dry.refusals.single().ruleId, reason)
        assertEquals(code, path.readText(), reason)
    }

    @Test fun neitherAShadowedHeightNorAnArbitraryNarrowGridCanUseTheSquareCaps() {
        for ((from, to) in listOf(
            "this.available =" to "int SIZE = 16; this.available =",
            "int y, boolean first" to "int y, int SIZE, boolean first",
            "3, 16, 16" to "3, 11, 16",
            "int SIZE = 20" to "int SIZE = 16",
            "int SIZE = 20" to "int SIZE = 020",
            "control.setWidth(span)" to "control.setWidth(widen(span))",
            "\\u00D7" to "\\u0078",
        )) {
            assertTrue(from in input)
            hold(input.replace(from, to), to)
        }
    }

    @Test fun theRowOwnsItsControlsAndCannotPublishBeforeBothCoordinates() {
        for ((from, to) in listOf(
            "new ArrayList<>()" to "provider.get()",
            "int gap = 8" to "record(buttons); int gap = 8",
            "control.setX(x)" to "control = foreign(); control.setX(x)",
            "control.setY(y)" to "keep(control); control.setY(y)",
            "control.setX(x)" to "control.setX(x); sink(control::getX)",
            "control.setY(y)" to "control.setY(/* keep */ y)",
            "beta.active =" to "consume(beta); beta.active =",
            "gamma.active =" to "gamma.visible =",
            "b -> model.tap(\"x\")" to "b -> send(b)",
            ".bounds(available" to ".tooltip(null).bounds(available",
            "super.render(gui, mx, my" to "super.render(gui, my, mx",
            "gui.fill(" to "overlay.fill(",
            "text, this.width" to "title, this.width",
            "components.Button;" to "components.local.Button;",
            "private int available;" to "private int available; private int net;",
        )) {
            assertTrue(from in input, from)
            hold(input.replace(from, to), to)
        }
    }

    @Test fun peerDispatchAndClassObservationAreAuditedBeforePublishingAnyMenu() {
        val other = input.replace("Panel", "Overlay")
        val second = put("src/main/java/action/Overlay.java", other)
        for (source in listOf(
            "package action; class Peer extends Panel { Peer(Input data){ super(data); } }",
            "package action; class Peer { Object f(){ return new Panel(null){}; } }",
            "package action; class Math {}",
            "package net.minecraft.client.gui; class GuiComponent {}",
            "package effect; @Mixin(Screen.class) class Peer {}",
            "package effect; @Mixin(targets=\"action.Panel\") class Peer {}",
            "package effect; class Peer { void draw(Screen s){ s.render(g, 2, 3, 0F); } }",
            "package effect; class Peer { Object fn(Screen s) { return s::render; } }",
            "package effect; class Peer { Object observe(Button b){return b.getClass();} }",
            "package effect; class Peer { void scale(Screen s){ ((Button)s.children().get(0)).setWidth(25); } }",
            "package effect; class Peer { Object mutator(Button b){ return b::setWidth; } }",
            "package effect; class Peer { void change(Button b) { b.setTooltip(hint); } }",
            "package effect; class Peer {",
        )) {
            val external = peer(source)
            hold(input, source)
            assertEquals(source, external.readText())
            assertEquals(other, second.readText())
        }
        peer("package effect; @Mixin(Chunk.class) class Peer {}")
        assertEquals(2, pass.apply(dir).changeCount)
    }

    @Test fun unrelatedHintRequiresAnUninterruptedFreshControl() {
        panel()
        val other = """
            package display;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.gui.components.Button;
            class Help extends Screen {
                @Override protected void init() {
                    Button c = addRenderableWidget(Button.builder(label, b -> close()).bounds(28, 3, 45, 20).build());
                    c.active = allowed;
                    c.setTooltip(hint);
                }
            }
        """.trimIndent()
        for (bad in listOf(other.replace("c.active = allowed", "c = external()"),
                other.replace("allowed", "allowed(c)"), other.replace("c.setTooltip", "other.setTooltip"),
                other.replace("c.active = allowed;", "record(c);"))) {
            peer(bad)
            hold(input, bad)
        }
        peer(other)
        assertEquals(1, pass.apply(dir).changeCount)
    }

    @Test fun plainSettingsAndRowsHaveIndependentGeometryContracts() {
        val plain = Forge1192ButtonPanelBridge.plain
        val rows = Forge1192ButtonPanelBridge.rows
        assertTrue("private ModPortButton modporterButton" in plain)
        assertTrue("ModPortLayout.slices(x, y, width, v," in plain)
        assertFalse("if (height == 16)" in plain)
        assertTrue("ModPortLayout.slices(x, y, width, height, v," in rows)
        assertTrue("int cap = Math.min(20, width / 2)" in rows)
        assertTrue("if (height == 16)" in rows)
    }
}

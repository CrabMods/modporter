package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ScreenFrameTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192ScreenFrame
    private val title = """
        package test;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.network.chat.Component;
        public class View extends Screen {
            public View(Component text) { super(text); }
            @Override public void render(GuiGraphics canvas, int a, int b, float tick) {
                canvas /* keep */ .drawCenteredString(font, title, width / 2, height / 2 - 7, 0xff11cc33);
                super.render(canvas, a, b, tick);
            }
        }
    """.trimIndent()
    private val item = """
        package test;
        import net.minecraft.client.gui.GuiGraphics;
        import net.minecraft.client.gui.screens.Screen;
        import net.minecraft.network.chat.Component;
        import net.minecraft.world.item.ItemStack;
        import javax.annotation.Nonnull;
        public class ItemView extends Screen {
            private final ItemStack stack;
            private static final int CELL = 9;
            public ItemView(ItemStack value) { super(Component.literal("Preview")); this.stack = value; }
            @Override public void render(@Nonnull GuiGraphics context, int x, int y, float delta) {
                renderBackground(context);
                context.drawCenteredString(font, stack.getDisplayName(), width / 2, height / 2 - CELL, 16777215);
                super.render(context, x, y, delta);
            }
        }
    """.trimIndent()

    private fun put(name: String, text: String): Path =
        dir.resolve("src/main/java/test/$name.java").also { it.parent.createDirectories(); it.writeText(text) }

    @Test fun titleAndItemKeepTheirExactEvaluationAndSourceTrivia() {
        val text = title.replace("    ", "\t").replace("\n", "\r\n")
        val file = put("View", text)
        val dry = pass.analyze(dir)
        assertEquals(1, dry.changeCount, dry.toString())
        assertEquals(text, file.readText())
        assertEquals(dry, pass.apply(dir))
        val expected = text.replace("net.minecraft.client.gui.GuiGraphics", "com.mojang.blaze3d.vertex.PoseStack")
            .replace("GuiGraphics canvas", "PoseStack canvas")
            .replace("canvas /* keep */ .drawCenteredString(font",
                "net.minecraft.client.gui.GuiComponent /* keep */ .drawCenteredString(canvas, font")
        assertEquals(expected, file.readText())
        assertEquals(0, pass.apply(dir).changeCount)
        file.writeText("package test; class Other {}")
        val itemPath = put("ItemView", item)
        assertEquals(1, pass.apply(dir).changeCount)
        assertTrue("renderBackground(context);" in itemPath.readText())
        assertTrue(".drawCenteredString(context, font, stack.getDisplayName()," in itemPath.readText())
        assertTrue("super.render(context, x, y, delta);" in itemPath.readText())
    }

    @Test fun tooltipIsNotALazyDrawAndBlocksAllPendingEdits() {
        val first = put("ItemView", item)
        val dynamic = title.replace("public class View", "import net.minecraft.client.gui.components.Tooltip;\npublic class View")
            .replace("    @Override", "    void update(Widget w) { w.setTooltip(Tooltip.create(title)); }\n    @Override")
        val file = put("View", dynamic)
        val dry = pass.analyze(dir)
        assertEquals(dry, pass.apply(dir))
        assertEquals("forge1192-screen-tooltip-contract", dry.refusals.single().ruleId)
        assertEquals(0, dry.changeCount)
        assertEquals(item, first.readText())
        assertEquals(dynamic, file.readText())
    }

    @Test fun neverGuessAnOverloadOrDropAGraphicsUse() {
        for (body in listOf(
            title.replace("font, title,", "font, \"text\","),
            title.replace("canvas, a, b,", "canvas, b, a,"),
            title.replace("width / 2", "position()"),
            title.replace("super.render(", "consume(canvas); super.render("),
            title.replace("extends Screen {", "extends Screen { Object net;"),
            item.replace("stack.getDisplayName()", "read(stack)"),
            item.replace("private final ItemStack", "private ItemStack"),
            item.replace("int CELL = 9", "int CELL = read()"),
            item.replace("renderBackground(context)", "renderBackground(other)"),
        )) {
            val file = put(if ("class ItemView" in body) "ItemView" else "View", body)
            val dry = pass.analyze(dir)
            assertEquals(dry, pass.apply(dir))
            assertEquals(0, dry.changeCount)
            assertEquals(1, dry.refusals.size)
            assertEquals(body, file.readText())
            file.writeText("package test; class Other {}")
        }
    }

    @Test fun independentFramesAndTextMentionsAreNotCallers() {
        val first = put("ItemView", item)
        val second = put("View", title)
        val note = put("Views", "package test; class Views { String s = \"View\"; } // ItemView::render")
        val dry = pass.analyze(dir)
        assertEquals(2, dry.changeCount)
        assertEquals(dry, pass.apply(dir))
        assertTrue("PoseStack context" in first.readText())
        assertTrue("PoseStack canvas" in second.readText())
        assertTrue("ItemView::render" in note.readText())
    }

    @Test fun baseTypedAndInferredConsumersDoNotSpellTheClassName() {
        val first = put("ItemView", item)
        val second = put("View", title)
        for (use in listOf("s.render(g, 0, 0, 0F);", "take(s::render);", "var v = s; v.render(g, 0, 0, 0F);")) {
            put("Peer", """
                package test;
                import net.minecraft.client.gui.screens.Screen;
                import net.minecraft.client.gui.GuiGraphics;
                class Peer { void preview(Screen s, GuiGraphics g) { $use } }
            """.trimIndent())
            val dry = pass.analyze(dir)
            assertEquals(0, dry.changeCount)
            assertEquals(dry, pass.apply(dir))
            assertTrue(dry.refusals.single().reason.contains("consumers"))
            assertEquals(item, first.readText())
            assertEquals(title, second.readText())
        }
    }

    @Test fun otherOwnerAndCrossSourcePoseReplacementAreNotNative() {
        val foreign = put("View", title.replace("net.minecraft.client.gui.screens.Screen", "other.Screen"))
        assertEquals(0, pass.apply(dir).changeCount)
        foreign.writeText(title)
        val peer = put("Peer", "package com.mojang.blaze3d.vertex; class PoseStack {}")
        assertTrue(pass.apply(dir).refusals.single().reason.contains("PoseStack"))
        assertEquals(title, foreign.readText())
        peer.writeText("package test; abstract class Leaf extends View {}")
        assertTrue(pass.apply(dir).refusals.single().reason.contains("consumers"))
        assertEquals(title, foreign.readText())
    }
}

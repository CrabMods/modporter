package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ScreenWidgetsTest {
    @TempDir lateinit var root: Path
    private fun source() = Files.createDirectories(root.resolve("src/main/java/example")).resolve("Example.java").also {
        it.writeText("""
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.Button;
            import net.minecraft.client.gui.components.Tooltip;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.network.chat.Component;
            class Example extends Screen {
                @Override public void render(GuiGraphics g, int mx, int my, float tick) {
                    renderBackground(g);
                    g.drawCenteredString(font, title, x, y, color);
                    super.render(g, mx, my, tick);
                }
                void create(Option option) {
                    Button button = Button.builder(label(option), bt -> click(bt, option))
                            .pos(x, y).size(W, H).tooltip(tip(option)).build();
                    button.active = option.isEnabled();
                    addRenderableWidget(button);
                }
                void click(Button button, Option option) {
                    option.next();
                    send(option);
                    button.setMessage(label(option));
                    button.setTooltip(tip(option));
                }
                Tooltip tip(Option option) {
                    return Tooltip.create(Component.translatable(option.getDescTranslation()));
                }
            }
        """.trimIndent())
    }

    @Test fun `preserves drawing action and dynamic hover plus narration`() {
        val path = source()
        val before = path.readText()
        assertEquals(1,Forge1192ScreenWidgets.analyze(root).changes.size)
        assertEquals(before,path.readText())
        val result = Forge1192ScreenWidgets.apply(root)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        val after = path.readText()
        assertTrue("render(PoseStack g" in after && "GuiComponent.drawCenteredString(g, font," in after)
        assertTrue("new Button(x, y, W, H, label(option), bt -> click(bt, option)" in after)
        assertTrue("renderTooltip(poseStack, tip(option), tooltipX, tooltipY)" in after)
        assertTrue("nativeTooltipNarration.accept(tip(option))" in after)
        assertTrue("option.next();" in after && "send(option);" in after && "button.setMessage(label(option));" in after)
        assertTrue("setTooltip" !in after)
        assertTrue(Forge1192ScreenWidgets.apply(root).changes.isEmpty())
    }

    @Test fun `refuses foreign tooltip option atomically`() {
        val path = source()
        val before = path.readText().replace("button.setTooltip(tip(option));","button.setTooltip(tip(other));")
        path.writeText(before)
        val result = Forge1192ScreenWidgets.apply(root)
        assertTrue(result.errors.isNotEmpty())
        assertTrue(result.changes.isEmpty())
        assertEquals(before,path.readText())
    }
}

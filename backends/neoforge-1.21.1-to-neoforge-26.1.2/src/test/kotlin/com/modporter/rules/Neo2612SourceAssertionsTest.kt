package com.modporter.rules

import com.github.javaparser.JavaParser
import com.modporter.core.pipeline.Change
import com.modporter.rules.neoforge1211to2612.Neo2612SourceAssertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612SourceAssertionsTest {
    @TempDir lateinit var project: Path

    @Test
    fun `translated probes still test exact API calls and ignore unrelated and negative assertions`() {
        val main = project.resolve("src/main/java/example/Renderer.java")
        val test = project.resolve("src/test/java/example/Contract.java")
        test.parent.createDirectories()
        val before = """
            package example;
            import net.minecraft.client.renderer.LightTexture;
            import net.minecraft.client.renderer.Sheets;
            import net.minecraft.client.gui.GuiGraphics;
            class Renderer {
                void draw(GuiGraphics graphics) {
                    int value = LightTexture.FULL_BRIGHT;
                    graphics.renderItem(this.icon, x + 8, y + 6);
                    Sheets.translucentCullBlockSheet();
                }
            }
        """.trimIndent()
        val generated = "com.modporter.generated.demo.v2612.client.model.LegacyRenderTypes.translucentCullBlockSheet()"
        val target = before.replace("LightTexture.FULL_BRIGHT", "net.minecraft.util.LightCoordsUtil.FULL_BRIGHT")
            .replace("graphics.renderItem(", "graphics.item(").replace("Sheets.translucentCullBlockSheet()", generated)
        val assertion = """
            package example;
            import org.junit.jupiter.api.Test;
            class Contract {
                static final Path SOURCE = Paths.get("src","main","java","example","Renderer.java");
                static final Pattern SHEET = Pattern.compile("Sheets\\.translucentCullBlockSheet\\(\\)");
                @Test void verify() {
                    String code = TestSourceUtils.readSource(SOURCE);
                    String text = TestSourceUtils.readSource("unrelated/Renderer.java");
                    assertTrue(code.contains("LightTexture.FULL_BRIGHT"));
                    assertTrue(code.contains("graphics.renderItem(this.icon, x + 8, y + 6)"));
                    assertTrue(SHEET.matcher(code).find());
                    assertFalse(code.contains("LightTexture.FULL_BRIGHT"));
                    assertTrue(text.contains("LightTexture.FULL_BRIGHT"));
                }
            }
        """.trimIndent()
        test.writeText(assertion)
        val parser = JavaParser()
        val input = mapOf(main to (before to parser.parse(before).result.get()))
        val changes = mutableListOf<Change>()
        val updates = mutableMapOf(main to target)
        Neo2612SourceAssertions.plan(project, parser, input, updates, changes)
        assertEquals(3, changes.size)
        val out = updates.getValue(test)
        assertTrue("code.contains(\"graphics.item(this.icon, x + 8, y + 6)\")" in out)
        assertTrue("code.contains(\"net.minecraft.util.LightCoordsUtil.FULL_BRIGHT\")" in out)
        assertTrue("assertFalse(code.contains(\"LightTexture.FULL_BRIGHT\"))" in out)
        assertTrue("text.contains(\"LightTexture.FULL_BRIGHT\")" in out)
        val pattern = parser.parse(out).result.get().findAll(com.github.javaparser.ast.expr.StringLiteralExpr::class.java)
            .single { "LegacyRenderTypes" in it.asString() }.asString().toRegex()
        assertTrue(pattern.containsMatchIn(target))
        assertTrue(!pattern.containsMatchIn(before))
        val wrong = mutableMapOf(main to target.replace("x + 8", "x + 9"))
        Neo2612SourceAssertions.plan(project, parser, input, wrong, mutableListOf())
        assertTrue("graphics.renderItem(this.icon, x + 8, y + 6)" in wrong.getValue(test))
    }
}

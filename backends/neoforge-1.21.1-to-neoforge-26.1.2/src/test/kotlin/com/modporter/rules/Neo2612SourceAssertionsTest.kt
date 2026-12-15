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
    fun `initial value and game registrations come from the original input`() {
        project.resolve("gradle.properties").writeText("mod_id=demo\n")
        val main = project.resolve("src/main/java/example/Tests.java")
        val registrar = project.resolve("src/main/java/com/modporter/generated/demo/v2612/gametest/LegacyGameTests.java")
        val test = project.resolve("src/test/java/example/SourceChecks.java")
        test.parent.createDirectories()
        val original = """
            package example;
            import net.minecraft.gametest.framework.GameTest;
            import net.minecraft.client.gui.components.CycleButton;
            class Tests {
                static final int LIMIT = 5_000;
                static final String TEMPLATE = "empty";
                @GameTest(template = TEMPLATE, timeoutTicks = LIMIT, batch = "slow")
                public static void slow_case() {
                    CycleButton.builder(Names::display).withValues(values).withInitialValue(current);
                }
            }
        """.trimIndent()
        val registration = """
            Holder<?> batch2 =
                event.registerEnvironment(net.minecraft.resources.Identifier.parse("demo:slow"));
            test(event, "demo:slow_case", batch2, "demo:empty", 5000, 0, true);
        """.trimIndent()
        test.writeText("""
            import org.junit.jupiter.api.Test;
            class SourceChecks {
                @Test void verify() {
                    String java = read("src/main/java/example/Tests.java");
                    assertContains(java, "timeoutTicks = LIMIT");
                    assertContains(java, "batch = \"slow\"");
                    assertTrue(java.contains("CycleButton.builder(Names::display)"));
                }
            }
        """.trimIndent())
        val parser = JavaParser()
        val inputs = mapOf(main to (original to parser.parse(original).result.get()))
        fun transform(reg: String): String {
            val outputs = mutableMapOf(main to "CycleButton.builder(Names::display, current);", registrar to reg)
            Neo2612SourceAssertions.plan(project, parser, inputs, outputs, mutableListOf())
            return outputs.getValue(test)
        }
        val translated = transform(registration)
        assertTrue("CycleButton.builder(Names::display, current)" in translated)
        assertTrue("LegacyGameTests.java" in translated && "5000," in translated, translated)
        assertTrue("timeoutTicks = LIMIT" !in translated && parser.parse(translated).isSuccessful)
        assertTrue("timeoutTicks = LIMIT" in transform(registration.replace("5000", "50")))
        assertTrue("batch = " in transform(registration.replace("demo:slow\"", "demo:other\"")))
    }

    @Test
    fun `model contracts inspect runtime selectors without changing their expected models`() {
        val test = project.resolve("src/test/java/example/ModelChecks.java")
        test.parent.createDirectories()
        test.writeText("""
            import org.junit.jupiter.api.Test;
            class ModelChecks {
                static final Path MODELS = ROOT.resolve("assets").resolve("demo").resolve("models").resolve("item");
                @Test void verify() {
                    JsonObject input = readObject(MODELS.resolve(id + ".json"));
                    JsonArray rows = array(input, "overrides", "models");
                    for (JsonElement value : rows) {
                        JsonObject predicate = object(value, "predicate", "key");
                        int number = predicate.get("custom_model_data").getAsInt();
                        assertEquals(expected.get(number), string(value, "model", "model"));
                    }
                }
            }
        """.trimIndent())
        val parser = JavaParser()
        val out = mutableMapOf<Path,String>()
        Neo2612SourceAssertions.plan(project, parser, emptyMap(), out, mutableListOf())
        val translated = out.getValue(test)
        assertTrue(parser.parse(translated).isSuccessful, translated)
        assertTrue("modporterReadModelWithOverrides(MODELS.resolve(id" in translated)
        assertTrue("assertEquals(expected.get(number), string(value, \"model\", \"model\"))" in translated)
        assertTrue("minecraft:range_dispatch" in translated && "intValueExact()" in translated)
    }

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

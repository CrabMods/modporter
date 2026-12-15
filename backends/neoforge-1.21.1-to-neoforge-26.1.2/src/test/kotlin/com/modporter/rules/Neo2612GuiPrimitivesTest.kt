package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GuiPrimitives
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612GuiPrimitivesTest {
    @TempDir lateinit var temp: Path

    private val source = """
        package sample;
        import com.mojang.blaze3d.systems.RenderSystem;
        import com.mojang.blaze3d.vertex.*;
        import net.minecraft.client.renderer.GameRenderer;
        import net.minecraft.client.gui.GuiGraphics;
        import com.mojang.blaze3d.platform.Window;
        class Bar {
            int x, y, w, h;
            Window window;
            void draw(GuiGraphics g) {
                Tesselator t = Tesselator.getInstance();
                RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
                paint(t);
            }
            private void paint(Tesselator tess) {
                if (w > 0) {
                    RenderSystem.setShader(GameRenderer::getPositionColorShader);
                    BufferBuilder b = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
                    b.addVertex(x, y+h, 0).setColor(240, 36, 7, 128);
                    b.addVertex(x+w, y+h, 0).setColor(240, 36, 7, 128);
                    b.addVertex(x+w, y, 0).setColor(240, 36, 7, 128);
                    b.addVertex(x, y, 0).setColor(240, 36, 7, 128);
                    BufferUploader.drawWithShader(b.buildOrThrow());
                }
            }
            void children(GuiGraphics g) {
                double scale = window.getGuiScale();
                RenderSystem.enableScissor((int)(scale*x), (int)(scale*(window.getGuiScaledHeight()-h-y)), (int)(scale*w), (int)(scale*h));
                draw(g);
                RenderSystem.disableScissor();
            }
            void icon(GuiGraphics g) {
                RenderSystem.setShader(GameRenderer::getPositionTexShader);
                RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
                RenderSystem.setShaderTexture(0, Icons.BACK);
                boolean flag = w > 0;
                g.blit(Icons.BACK, flag);
            }
        }
    """.trimIndent()

    private fun applyTo(text: String): String {
        fun put(name: String, body: String) {
            val file = temp.resolve(name.replace('.', '/') + ".java")
            file.parent.createDirectories()
            file.writeText("package ${name.substringBeforeLast('.')}; $body")
        }
        val vertex = "com.mojang.blaze3d.vertex."
        put(vertex + "VertexFormat", "public class VertexFormat { public enum Mode { QUADS } }")
        put(vertex + "DefaultVertexFormat", "public class DefaultVertexFormat { public static VertexFormat POSITION_COLOR; }")
        put(vertex + "VertexConsumer", "public interface VertexConsumer { VertexConsumer setColor(int r,int g,int b,int a); }")
        put(vertex + "Tesselator", "public class Tesselator { public static Tesselator getInstance(){return null;} public BufferBuilder begin(VertexFormat.Mode m,VertexFormat f){return null;} }")
        put(vertex + "BufferBuilder", "public class BufferBuilder { public VertexConsumer addVertex(float a,float b,float c){return null;} public Object buildOrThrow(){return null;} }")
        put(vertex + "BufferUploader", "public class BufferUploader { public static void drawWithShader(Object mesh) {} }")
        put("net.minecraft.resources.ResourceLocation", "public class ResourceLocation {}")
        put("net.minecraft.client.gui.GuiGraphics", "public class GuiGraphics { public void blit(net.minecraft.resources.ResourceLocation id, boolean flag) {} }")
        put("net.minecraft.client.renderer.GameRenderer", """
            public class GameRenderer {
                public static Object getPositionTexColorShader(){return null;}
                public static Object getPositionColorShader(){return null;}
                public static Object getPositionTexShader(){return null;}
            }
        """)
        put("sample.Icons", "public class Icons { public static final net.minecraft.resources.ResourceLocation BACK = null; }")
        put("com.mojang.blaze3d.platform.Window", "public class Window { public int getGuiScaledHeight(){return 0;} public double getGuiScale(){return 1;} }")
        put("com.mojang.blaze3d.systems.RenderSystem", """
            public class RenderSystem {
                public static void setShader(java.util.function.Supplier<Object> s) {}
                public static void setShaderColor(float a,float b,float c,float d) {}
                public static void setShaderTexture(int slot,net.minecraft.resources.ResourceLocation id) {}
                public static void enableScissor(int x,int y,int w,int h) {}
                public static void disableScissor() {}
            }
        """)
        put("sample.Bar", text.substringAfter("package sample;"))
        val types = CombinedTypeSolver()
        val cfg = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(temp, cfg))
        types.add(ReflectionTypeSolver())
        val unit = JavaParser(cfg).parse(temp.resolve("sample/Bar.java")).result.orElseThrow()
        Neo2612GuiPrimitives.plan(unit).forEach { it() }
        return unit.toString()
    }

    @Test fun `flat scrollbar rectangles keep bounds color clip and texture`() {
        val actual = applyTo(source)
        assertContains(actual, "paint(g)")
        assertContains(actual, "modporterGraphics.fill(x, y, x + w, y + h, 0x80f02407)")
        assertContains(actual, "g.enableScissor(x, y, x + w, y + h)")
        assertContains(actual, "g.disableScissor()")
        assertContains(actual, "g.blit(Icons.BACK, flag)")
        assertFalse("drawWithShader" in actual || "setShaderTexture" in actual)
    }

    @Test fun `unmatched state and nonrectangular or shaded geometry do not collapse into fills`() {
        for (invalid in listOf(
            source.replace("x+w, y, 0", "x+w+1, y, 0"),
            source.replaceFirst("240, 36", "239, 36"),
            source.replaceFirst("x, y+h, 0", "x++, y+h, 0"),
            source.replace("paint(t);", "paint(t); paint(t);")
        )) {
            val actual = applyTo(invalid)
            assertContains(actual, "BufferUploader.drawWithShader")
            assertFalse("modporterGraphics.fill" in actual)
        }
        val foreign = applyTo(source.replace("g.blit(Icons.BACK", "g.blit(null")
            .replace("window.getGuiScaledHeight()-h-y", "window.getGuiScaledHeight()-y"))
        assertContains(foreign, "RenderSystem.setShaderTexture")
        assertContains(foreign, "RenderSystem.enableScissor")
    }
}

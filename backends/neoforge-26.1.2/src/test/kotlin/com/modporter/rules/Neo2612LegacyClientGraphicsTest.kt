package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertTrue

class Neo2612LegacyClientGraphicsTest {
    @TempDir lateinit var project: Path

    @Test fun `screen initialization keeps both dimensions when another rule owns its client argument`() {
        project.resolve("gradle.properties").writeText("mod_id=example\n")
        val sdk = project.resolve("sdk")
        val netClient = sdk.resolve("net/minecraft/client").createDirectories()
        netClient.resolve("Minecraft.java").writeText("package net.minecraft.client; public class Minecraft {}")
        netClient.resolve("gui/screens").createDirectories().resolve("Screen.java").writeText("""
            package net.minecraft.client.gui.screens;
            import net.minecraft.client.Minecraft;
            public class Screen {
                protected Minecraft minecraft;
                protected void init(Minecraft client, int width, int height) {}
            }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(sdk), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = LexicalPreservingPrinter.setup(parser.parse("""
            package example;
            import net.minecraft.client.gui.screens.Screen;
            class Probe extends Screen {
                void draw() {
                    init(minecraft, 100, 200);
                    init(minecraft, 300, 400);
                }
            }
        """.trimIndent()).result.orElseThrow())
        val claimed = unit.findAll(MethodCallExpr::class.java).first()
        val generalActions = Neo2612LegacyClientGraphics(project).plan(unit, types, ownsScreenInit = { it === claimed })
        claimed.arguments.removeAt(0)
        assertTrue(generalActions.size == 1)
        generalActions.forEach { it() }
        val output = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
        assertContains(output, "init(100, 200);")
        assertContains(output, "init(300, 400);")
    }

    @Test fun `client graphics calls preserve receiver and argument order`() {
        project.resolve("gradle.properties").writeText("mod_id=example\n")
        val sdk = project.resolve("sdk")
        fun source(path: String, text: String) = sdk.resolve(path).also {
            it.parent.createDirectories()
            it.writeText(text)
        }
        source("com/mojang/blaze3d/pipeline/RenderTarget.java", "package com.mojang.blaze3d.pipeline; public class RenderTarget {}")
        source("com/mojang/blaze3d/platform/NativeImage.java", "package com.mojang.blaze3d.platform; public class NativeImage {}")
        source("net/minecraft/client/Minecraft.java", "package net.minecraft.client; public class Minecraft { public void resizeDisplay() {} }")
        source("net/minecraft/client/Screenshot.java", """
            package net.minecraft.client;
            public class Screenshot {
                public static com.mojang.blaze3d.platform.NativeImage takeScreenshot(com.mojang.blaze3d.pipeline.RenderTarget target) { return null; }
            }
        """.trimIndent())
        source("net/minecraft/client/renderer/texture/DynamicTexture.java", "package net.minecraft.client.renderer.texture; public class DynamicTexture {}")
        source("net/minecraft/client/renderer/texture/TextureManager.java", """
            package net.minecraft.client.renderer.texture;
            public class TextureManager {
                public Object register(String prefix, DynamicTexture texture) { return null; }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(sdk), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = LexicalPreservingPrinter.setup(parser.parse("""
            package example;
            import com.mojang.blaze3d.pipeline.RenderTarget;
            import com.mojang.blaze3d.platform.NativeImage;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.Screenshot;
            import net.minecraft.client.renderer.texture.*;
            class Probe {
                NativeImage capture(RenderTarget target) { return Screenshot.takeScreenshot(target); }
                void resize(Minecraft client) { client.resizeDisplay(); }
                Object upload(TextureManager textures, DynamicTexture texture) { return textures.register("probe", texture); }
                void unrelated(Other other) { other.resizeDisplay(); }
                static class Other { void resizeDisplay() {} }
            }
        """.trimIndent()).result.orElseThrow())
        val rule = Neo2612LegacyClientGraphics(project)
        rule.plan(unit, types).forEach { it() }
        val output = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
        assertContains(output, "LegacyClientGraphics.takeScreenshot(target)")
        assertContains(output, "LegacyClientGraphics.resizeDisplay(client)")
        assertContains(output, "LegacyClientGraphics.registerTexture(textures, \"probe\", texture)")
        assertContains(output, "other.resizeDisplay();")
        assertContains(rule.generated().values.single(), "fence.awaitCompletion")
    }

    @Test fun `cycle button builder starts from a selected member of its own choices`() {
        project.resolve("gradle.properties").writeText("mod_id=example\n")
        val sdk = project.resolve("sdk/net/minecraft/client/gui/components").createDirectories()
        sdk.resolve("CycleButton.java").writeText("""
            package net.minecraft.client.gui.components;
            public class CycleButton<T> {
                public static <T> Builder<T> builder(java.util.function.Function<T, String> labels) { return null; }
                public static class Builder<T> {
                    public Builder<T> withValues(java.util.Collection<T> choices) { return this; }
                    public Builder<T> withInitialValue(T value) { return this; }
                    public Builder<T> displayOnlyValue() { return this; }
                    public CycleButton<T> create(String title) { return null; }
                }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(project.resolve("sdk")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val input = """
            package example;
            import java.util.List;
            import net.minecraft.client.gui.components.CycleButton;
            class Probe {
                CycleButton<String> button(List<String> source, String preferred) {
                    List<String> choices = List.copyOf(source);
                    String value = choices.get(0);
                    for (String choice : choices) {
                        if (choice.equals(preferred)) {
                            value = choice;
                            break;
                        }
                    }
                    final String initial = value;
                    return CycleButton.builder(String::toString).displayOnlyValue().withValues(choices).withInitialValue(initial).create("");
                }
            }
        """.trimIndent()
        val unit = LexicalPreservingPrinter.setup(parser.parse(input).result.orElseThrow())
        val rule = Neo2612LegacyClientGraphics(project)
        rule.plan(unit, types).forEach { it() }
        val result = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
        assertContains(result, "builder(String::toString, initial).displayOnlyValue().withValues(choices).create")
        val notBound = parser.parse(input.replace("final String initial = value;", "final String initial = preferred;")).result.orElseThrow()
        assertTrue(Neo2612LegacyClientGraphics(project).plan(notBound, types).isEmpty())
    }
}

package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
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
import kotlin.test.assertFailsWith

class Neo2612ObjectSelectionListsTest {
    @TempDir lateinit var project: Path

    @Test fun `fixed-height list and its entry use the same compatibility class`() {
        project.resolve("gradle.properties").writeText("mod_id=example\n")
        val sdk = project.resolve("sdk/net/minecraft/client/gui/components").createDirectories()
        sdk.resolve("ObjectSelectionList.java").writeText("""
            package net.minecraft.client.gui.components;
            public abstract class ObjectSelectionList<E extends ObjectSelectionList.Entry<E>> {
                public abstract static class Entry<E extends Entry<E>> {}
            }
        """.trimIndent())
        val sources = project.resolve("src/main/java").createDirectories()
        val input = sources.resolve("example/Panel.java")
        input.parent.createDirectories()
        val original = """
            package example;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            class Panel extends ObjectSelectionList<Panel.Row> {
                static class Row extends ObjectSelectionList.Entry<Row> {
                    public void render(Object graphics, int index, int top, int left, int width, int height,
                                       int mouseX, int mouseY, boolean hovered, float partialTick) {}
                }
            }
        """.trimIndent()
        input.writeText(original)
        val types = CombinedTypeSolver(JavaParserTypeSolver(project.resolve("sdk")), JavaParserTypeSolver(sources), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = LexicalPreservingPrinter.setup(parser.parse(input).result.orElseThrow())
        val rule = Neo2612ObjectSelectionLists(project, listOf(unit))
        rule.plan(unit).forEach { it() }
        val output = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
        assertContains(output, "extends com.modporter.generated.example.v2612.client.gui.LegacyObjectSelectionList<Panel.Row>")
        assertContains(output, "extends com.modporter.generated.example.v2612.client.gui.LegacyObjectSelectionList.Entry<Row>")
        assertContains(rule.generated().values.single(), "int height = defaultEntryHeight - 4;")

        input.writeText(original.replace("static class Row", "void enableHeader() { setRenderHeader(true, 14); }\n    static class Row"))
        val withHeader = parser.parse(input).result.orElseThrow()
        assertFailsWith<IllegalArgumentException> { Neo2612ObjectSelectionLists(project, listOf(withHeader)) }
    }
}

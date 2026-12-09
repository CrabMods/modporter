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

class Neo2612CustomModelDataTest {
    @TempDir lateinit var project: Path

    @Test fun `constructor and value read retain the legacy int type on the native component`() {
        project.resolve("gradle.properties").writeText("mod_id=example\n")
        val api = project.resolve("sdk/net/minecraft/world/item/component").createDirectories()
        api.resolve("CustomModelData.java").writeText("""
            package net.minecraft.world.item.component;
            public record CustomModelData(int value) {
                public static final CustomModelData DEFAULT = new CustomModelData(0);
            }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(project.resolve("sdk")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = LexicalPreservingPrinter.setup(parser.parse("""
            package example;
            import net.minecraft.world.item.component.CustomModelData;
            class Probe {
                static int read(CustomModelData component) { return component.value(); }
                static int roundTrip(int value) { return new CustomModelData(value).value(); }
                static CustomModelData base() { return CustomModelData.DEFAULT; }
                static java.util.function.IntFunction<CustomModelData> factory() { return CustomModelData::new; }
                static java.util.function.ToIntFunction<CustomModelData> accessor() { return CustomModelData::value; }
                static int unrelated(Other other) { return other.value(); }
                record Other(int value) {}
            }
        """.trimIndent()).result.orElseThrow())
        val rule = Neo2612CustomModelData(project)
        rule.plan(unit, types).forEach { it() }
        val output = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
        val helper = "com.modporter.generated.example.v2612.items.LegacyCustomModelData"
        assertContains(output, "return $helper.value(component);")
        assertContains(output, "return $helper.value($helper.create(value));")
        assertContains(output, "return $helper.DEFAULT;")
        assertContains(output, "return $helper::create;")
        assertContains(output, "return $helper::value;")
        assertContains(output, "return other.value();")
    }
}

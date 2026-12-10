package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeSnbt
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeSnbtTest {
    @TempDir lateinit var temp: Path

    @Test fun `legacy SNBT calls and method references bind one shared grammar into the port`() {
        val project = temp.resolve("project").createDirectories()
        project.resolve("gradle.properties").writeText("mod_id=example\n")
        val api = temp.resolve("api/net/minecraft/nbt").createDirectories()
        api.resolve("TagParser.java").writeText("""
            package net.minecraft.nbt;
            public class TagParser {
                public static CompoundTag parseTag(String text) { return new CompoundTag(); }
            }
        """.trimIndent())
        api.resolve("CompoundTag.java").writeText("package net.minecraft.nbt; public class CompoundTag {}")
        val types = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(temp.resolve("api")))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = LexicalPreservingPrinter.setup(parser.parse("""
            import net.minecraft.nbt.TagParser;
            import net.minecraft.nbt.CompoundTag;
            import static net.minecraft.nbt.TagParser.parseTag;
            import java.util.function.Function;

            class RecipeInput {
                CompoundTag read(String first, String second) {
                    TagParser.parseTag(first);
                    return parseTag(second);
                }
                Function<String, CompoundTag> parser() { return TagParser::parseTag; }
            }
        """.trimIndent()).result.orElseThrow())
        val rule = Neo2612RecipeSnbt()
        rule.plan(project, unit, types).forEach { it() }

        val source = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
        val pkg = "com.modporter.generated.example.v2612.nbt"
        assertContains(source, "$pkg.LegacyRecipeSnbt.parseTag(first)")
        assertContains(source, "$pkg.LegacyRecipeSnbt.parseTag(second)")
        assertContains(source, "$pkg.LegacyRecipeSnbt::parseTag")
        assertFalse(source.contains("import net.minecraft.nbt.TagParser"), source)
        assertFalse(source.contains("import static net.minecraft.nbt.TagParser.parseTag"), source)

        val generated = rule.generated(project)
        assertEquals(setOf("LegacyRecipeSnbt.java", "LegacySnbtGrammar.java"), generated.keys.map { it.name }.toSet())
        for ((path, java) in generated) {
            assertTrue(path.startsWith(project.resolve("src/main/java/com/modporter/generated/example/v2612/nbt")), path.toString())
            val parsed = parser.parse(java)
            assertTrue(parsed.isSuccessful, parsed.problems.joinToString())
            assertEquals(pkg, parsed.result.orElseThrow().packageDeclaration.orElseThrow().nameAsString)
        }
    }
}

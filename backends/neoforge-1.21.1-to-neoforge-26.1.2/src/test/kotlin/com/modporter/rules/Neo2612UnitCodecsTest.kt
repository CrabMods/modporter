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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612UnitCodecsTest {
    @TempDir lateinit var project: Path

    @Test fun `codec unit calls and references migrate while unrelated factories retain their owner`() {
        project.resolve("gradle.properties").writeText("mod_id=example\n")
        val api = project.resolve("sdk/com/mojang/serialization").createDirectories()
        api.resolve("Codec.java").writeText("""
            package com.mojang.serialization;
            import java.util.function.Supplier;
            public interface Codec<A> {
                static <A> Codec<A> unit(A value) { return null; }
                static <A> Codec<A> unit(Supplier<A> supplier) { return null; }
            }
        """.trimIndent())
        val types = CombinedTypeSolver(JavaParserTypeSolver(project.resolve("sdk")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = LexicalPreservingPrinter.setup(parser.parse("""
            package example;
            import com.mojang.serialization.Codec;
            import static com.mojang.serialization.Codec.unit;
            class Probe {
                Codec<String> value = unit("value");
                Codec<String> lazy = Codec.unit(() -> "lazy");
                java.util.function.Function<String, Codec<String>> factory = Codec::unit;
                int unrelated = Other.unit(2);
                static class Other { static int unit(int value) { return value; } }
            }
        """.trimIndent()).result.orElseThrow())
        val rule = Neo2612UnitCodecs(project)
        rule.plan(unit, types).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        Neo2612PrintedSource.verify(unit, printed, parser)
        val helper = "com.modporter.generated.example.v2612.codecs.LegacyUnitCodec"
        assertTrue(printed.contains("$helper.unit(\"value\")"), printed)
        assertTrue(printed.contains("$helper.unit(() -> \"lazy\")"), printed)
        assertTrue(printed.contains("$helper::unit"), printed)
        assertTrue(printed.contains("Other.unit(2)"), printed)
        assertFalse(printed.contains("import static"), printed)
        assertEquals(1, rule.generated().size)
    }
}

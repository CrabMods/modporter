package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BlockStatePropertyCallsTest {
    @Test fun ownCanvasWithSameNamesDoesNotChange() {
        val parser = createParser(CombinedTypeSolver(ReflectionTypeSolver()))
        val unit = parser.parse("""
            class Canvas {
                int getValue(String key) { return key.length(); }
                Canvas withProperty(String key, int n) { return this; }
                int test() { return this.getValue("unchanged"); }
                Canvas edit() { return this.withProperty("unchanged", 1); }
            }
        """.trimIndent()).result.orElseThrow()
        val before = LexicalPreservingPrinter.print(LexicalPreservingPrinter.setup(unit))
        val result = BlockStatePropertyCalls.inspect(unit)
        assertTrue(result.edits.isEmpty())
        assertTrue(result.unresolved.isEmpty())
        BlockStatePropertyCalls.apply(result)
        assertEquals(before, LexicalPreservingPrinter.print(unit))
    }

    @Test fun missingNativeJarDoesNotGuess() {
        val parser = createParser(CombinedTypeSolver(ReflectionTypeSolver()))
        val unit = parser.parse("class Example { void example(Unknown state) { state.getValue(null); } }")
            .result.orElseThrow()
        val result = BlockStatePropertyCalls.inspect(unit)
        assertTrue(result.edits.isEmpty())
        assertEquals(1, result.unresolved.size)
    }

    companion object {
        fun createParser(solver: CombinedTypeSolver): JavaParser = JavaParser(
            ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver))
        )
    }
}

package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.comments.Comment
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Neo2612PrintedSourceTest {
    private val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
    private val source = """
        class Features {
            static Object KEY = create(// The registry this key is for
                REGISTRY, id("example", "add_features"));
        }
    """.trimIndent()

    @Test fun `a comment the lexical printer drops next to a rewritten argument is restored before its statement`() {
        val original = """
            class A {
                void f() {
                    g(1, // first
                      2, // second
                      3);
                }
            }
        """.trimIndent() + "\n"
        val unit = com.github.javaparser.StaticJavaParser.parse(original)
        com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(unit)
        val call = unit.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).first { it.nameAsString == "g" }
        val third = call.arguments[2]
        call.arguments.removeAt(2)
        call.arguments.add(com.github.javaparser.ast.expr.MethodCallExpr(null, "wrap", com.github.javaparser.ast.NodeList(third)))
        val lossy = com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.print(unit)
        assertFailsWith<IllegalArgumentException> { Neo2612PrintedSource.verify(unit, lossy, parser) }
        val (restored, moved) = Neo2612PrintedSource.restoreLostComments(unit, lossy, parser)
        Neo2612PrintedSource.verify(unit, restored, parser)
        kotlin.test.assertEquals(1, moved.size, moved.toString())
        kotlin.test.assertTrue(restored.contains("// second\n        g(1,"), restored)
    }

    @Test fun `inline argument comments retain their contents across canonical parser attachment`() {
        Neo2612PrintedSource.verify(parser.parse(source).result.orElseThrow(), source, parser)
    }

    @Test fun `canonical comments cannot hide a changed executable identifier`() {
        assertFailsWith<IllegalArgumentException> {
            Neo2612PrintedSource.verify(parser.parse(source).result.orElseThrow(),
                source.replace("REGISTRY", "OTHER_REGISTRY"), parser)
        }
    }

    @Test fun `canonical formatting preserves the planned method and its javadoc after a lexical mismatch`() {
        val source = "class Example { /** Bound result. */ int result() { return 2; } }"
        val unit = parser.parse(source).result.orElseThrow()
        val rendered = Neo2612PrintedSource.printVerified(unit, parser) { "class Example { int result() { return 1; } }" }
        assertTrue(rendered.canonicalFormatting)
        assertContains(rendered.source, "Bound result.")
        assertContains(rendered.source, "return 2;")
        Neo2612PrintedSource.verify(unit, rendered.source, parser)
    }

    @Test fun `large source printing can bypass the lexical index with the same verification`() {
        val unit = parser.parse(source).result.orElseThrow()
        val rendered = Neo2612PrintedSource.printVerified(unit, parser, preferCanonical = true) {
            error("The lexical printer must not be entered")
        }
        assertTrue(rendered.canonicalFormatting)
        assertContains(rendered.source, "The registry this key is for")
        Neo2612PrintedSource.verify(unit, rendered.source, parser)
    }

    @Test fun `a comment retained by the typed printer still counts when generic traversal misses it`() {
        val text = "class Example { void run() {\n// kept by the typed printer\nwork();\n} }"
        val unit = object : CompilationUnit() {
            override fun getAllContainedComments(): MutableList<Comment> = mutableListOf()
        }
        unit.addType(parser.parse(text).result.orElseThrow().getType(0))
        Neo2612PrintedSource.verify(unit, text, parser)
        assertFailsWith<IllegalArgumentException> {
            Neo2612PrintedSource.verify(unit, text.replace("// kept by the typed printer\n", ""), parser)
        }
    }

    @Test fun `deleted and edited comments are still rejected`() {
        for (printed in listOf(source.replace("// The registry this key is for", ""),
            source.replace("The registry", "A different registry"))) {
            assertFailsWith<IllegalArgumentException> {
                Neo2612PrintedSource.verify(parser.parse(source).result.orElseThrow(), printed, parser)
            }
        }
    }

    @Test fun `two literal repeated comments cannot collapse into one`() {
        val repeated = "class Example { int first; // same\n int second; // same\n }"
        assertFailsWith<IllegalArgumentException> {
            Neo2612PrintedSource.verify(parser.parse(repeated).result.orElseThrow(),
                repeated.replaceFirst("// same", ""), parser)
        }
    }

    @Test fun `a phantom type attachment does not invent another lexical comment`() {
        val unit = parser.parse(source).result.orElseThrow()
        val original = unit.allContainedComments.single()
        unit.findAll(VariableDeclarator::class.java).single().type.setComment(original.clone())
        Neo2612PrintedSource.verify(unit, source, parser)
    }
}

package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.VariableDeclarator
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

class Neo2612PrintedSourceTest {
    private val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
    private val source = """
        class Features {
            static Object KEY = create(// The registry this key is for
                REGISTRY, id("example", "add_features"));
        }
    """.trimIndent()

    @Test fun `inline argument comments retain their contents across canonical parser attachment`() {
        Neo2612PrintedSource.verify(parser.parse(source).result.orElseThrow(), source, parser)
    }

    @Test fun `canonical comments cannot hide a changed executable identifier`() {
        assertFailsWith<IllegalArgumentException> {
            Neo2612PrintedSource.verify(parser.parse(source).result.orElseThrow(),
                source.replace("REGISTRY", "OTHER_REGISTRY"), parser)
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

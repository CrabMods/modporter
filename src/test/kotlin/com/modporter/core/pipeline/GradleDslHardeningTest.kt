package com.modporter.core.pipeline

import com.modporter.core.pipeline.GradleDslDialect.KOTLIN
import com.modporter.core.pipeline.GradleDslReference.Kind
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class GradleDslHardeningTest {
    @Test
    fun `groovy slashy and dollar slashy patterns hide decoys while division stays code`() {
        val text = """
            outer {
                def path = ~/^a\/b[}]{1,3}$/
                def matched = text ==~ /plugins { id 'fake'/
                def message = $/unmatched } and $/${'$'}${'$'} plus ${'$'}{items.collect { it.name }} /$
                def count = amount /* ignored } */ / 2 / divisor
                def suffix = "${'$'}{ (name =~ /[}]/) ? "${'$'}{index}" : '}' }"
                plugins { id 'real' }
            }
        """.trimIndent().replace("\n", "\r\n")
        val doc = GradleDslParser.parse(text).requireBalanced()
        assertEquals(listOf("plugins"), doc.blocks("outer").single().childBlocks.map { it.name })
        assertEquals("id 'real'", doc.statementsIn("outer", "plugins").single().rawText)
        assertEquals(2, doc.tokens.count { it.text == "/" })
        val patterns = doc.tokens.filter { it.quoteStyle == GradleStringQuoteStyle.SLASHY }
        assertEquals(2, patterns.size)
        assertNull(patterns.first().unquotedLiteralOrNull())
        val dollar = doc.tokens.single { it.quoteStyle == GradleStringQuoteStyle.DOLLAR_SLASHY }
        assertEquals("${'$'}{items.collect { it.name }}", dollar.interpolations.single().slice(text))
        val masked = GradleDslParser.maskCode(text)
        assertEquals(text.length, masked.length)
        assertEquals(text.indices.filter { text[it] in "\r\n" }, masked.indices.filter { masked[it] in "\r\n" })
        assertFalse("fake" in masked)
        assertEquals(text.lastIndexOf("plugins"), masked.indexOf("plugins"))
    }

    @Test
    fun `nested Kotlin templates raw quotes and comments retain only real owners and offsets`() {
        val q = "\"\"\""
        val text = """
            pluginManagement /* outer /* } */ */ {
                repositories {
                    val example = ${q}plugins { ${'$'}{xs.map { "${'$'}{it["}"]}" }} \$q
                    val escaped = "\"} // {"
                    val pattern = Regex(${q}[}]{2,3}$q)
                    maven { url = uri("https://repo.invalid") }
                }
                plugins { id("visible") }
            }
        """.trimIndent()
        val doc = GradleDslParser.parse(text, KOTLIN).requireBalanced()
        assertEquals(4, doc.allBlocks.size)
        assertEquals(1, doc.blocks("pluginManagement", "repositories", "maven").size)
        assertEquals("id(\"visible\")", doc.statementsIn("pluginManagement", "plugins").single().rawText)
        assertEquals(1, doc.tokens.count { it.hasInterpolation })
        for (block in doc.allBlocks) {
            assertEquals(block.bodyText, block.bodySpan.slice(text))
            assertEquals(block.rawText, block.span.slice(text))
        }
    }

    @Test
    fun `crossed or missing delimiters including embedded templates invalidate the whole index`() {
        for ((bad, expected) in mapOf(
            "foo([1)]" to GradleDslDiagnosticKind.MISMATCHED_DELIMITER,
            "foo({ x -> it[0 })" to GradleDslDiagnosticKind.MISMATCHED_DELIMITER,
            "x = \"\${listOf(1]}\"" to GradleDslDiagnosticKind.MISMATCHED_DELIMITER,
            "f(a" to GradleDslDiagnosticKind.UNCLOSED_DELIMITER,
            "items[0" to GradleDslDiagnosticKind.UNCLOSED_DELIMITER,
            "x)" to GradleDslDiagnosticKind.UNMATCHED_CLOSING_DELIMITER,
            "x]" to GradleDslDiagnosticKind.UNMATCHED_CLOSING_DELIMITER,
            "outer { inner {}" to GradleDslDiagnosticKind.UNCLOSED_BLOCK,
            "}" to GradleDslDiagnosticKind.UNMATCHED_CLOSING_BRACE,
            "def re = /foo\\/" to GradleDslDiagnosticKind.UNTERMINATED_STRING,
            "def re = $/foo }" to GradleDslDiagnosticKind.UNTERMINATED_STRING,
            "x = '''oops" to GradleDslDiagnosticKind.UNTERMINATED_STRING,
            "(".repeat(257) to GradleDslDiagnosticKind.NESTING_LIMIT
        )) {
            val prefix = "plugins { id 'early' }\n"
            val doc = GradleDslParser.parse(prefix + bad)
            assertTrue(doc.diagnostics.any { it.kind == expected && it.offset >= prefix.length }, bad)
            assertTrue(doc.allBlocks.isEmpty() && doc.allStatements.isEmpty() && doc.allQualifiedNames.isEmpty())
            assertFailsWith<IllegalArgumentException> { doc.requireBalanced() }
            assertFailsWith<IllegalArgumentException> { GradleDslParser.maskCode(prefix + bad) }
        }
        val badName = GradleDslParser.parse("val `unfinished = 1", KOTLIN)
        assertEquals(GradleDslDiagnosticKind.UNTERMINATED_IDENTIFIER, badName.diagnostics.single().kind)
        assertEquals(4, badName.diagnostics.single().offset)
    }

    @Test
    fun `version spans retain entire provider property extra and catalog expressions`() {
        for ((expression, expected) in mapOf(
            """providers /* comment */ .gradleProperty("tool").get()""" to Kind.GRADLE_PROPERTY,
            """providers.gradleProperty("tool")""" to Kind.GRADLE_PROPERTY,
            """findProperty("tool")""" to Kind.FIND_PROPERTY,
            """project.findProperty("tool")""" to Kind.FIND_PROPERTY,
            """extra["tool"]""" to Kind.EXTRA,
            "ext.tool" to Kind.EXTRA,
            "libs.versions.tool.get()" to Kind.CATALOG_VERSION,
            "\"1.2\"" to Kind.LITERAL
        )) {
            val text = """plugins { id("demo") version $expression apply false }"""
            val doc = GradleDslParser.parse(text, KOTLIN).requireBalanced()
            val call = doc.calls(target = "id").single()
            val span = requireNotNull(call.clauseValueSpan("version"))
            assertEquals(expression, span.slice(text))
            val ref = doc.versionReference(span)
            assertEquals(expected, ref.kind)
            assertEquals(if (expected == Kind.LITERAL) "1.2" else "tool", ref.key)
            assertTrue(call.hasClause(text, "apply", "false"))
        }
        val alias = GradleDslParser.parse("plugins { alias(libs.plugins.tool.chain) }").requireBalanced()
        val ref = alias.versionReference(requireNotNull(alias.calls(target = "alias").single().callArgumentsSpan))
        assertEquals(Kind.CATALOG_PLUGIN, ref.kind)
        assertEquals("tool.chain", ref.key)
    }

    @Test
    fun `direct extra definitions preserve nested decoys and refuse collisions`() {
        val text = """
            ext { a = '1'; b = providers.gradleProperty('b').get() }
            extra { c = '3' }
            extra["d"] = '4'
            ext.e = '5'
            tasks.register('fake') { ext { a = 'shadow' }; extra['d'] = 'shadow' }
        """.trimIndent()
        val doc = GradleDslParser.parse(text)
        val extras = doc.extraProperties()
        assertEquals(setOf("a", "b", "c", "d", "e"), extras.keys)
        assertEquals("1", doc.versionReference(extras.getValue("a")).key)
        assertEquals(Kind.GRADLE_PROPERTY, doc.versionReference(extras.getValue("b")).kind)
        assertFailsWith<IllegalArgumentException> { GradleDslParser.parse("$text\nextra['a'] = 'same'").extraProperties() }
        assertFailsWith<IllegalArgumentException> { GradleDslParser.parse("extra[key] = 'computed'").extraProperties() }
    }

    @Test
    fun `dynamic names defaults duplicate clauses and ambiguous inserts are refused`() {
        for (expression in listOf("providers.gradleProperty(key)", "findProperty('x') ?: 'default'",
            "extra[foo()]", "providers.gradleProperty('x').orElse('y')", "libs.versions.x.map { it }",
            "\"\${key}\"", "findProperty('x','y')")) {
            val doc = GradleDslParser.parse(expression).requireBalanced()
            assertFailsWith<IllegalArgumentException>(expression) {
                doc.versionReference(GradleDslSpan(0, expression.length))
            }
        }
        for (call in listOf("id('a').version('a').version('b')", "f(version: 'x', version: 'y')")) {
            val statement = GradleDslParser.parse(call).calls().single()
            assertFailsWith<IllegalArgumentException> { statement.clauseValueSpan("version") }
        }
        assertFailsWith<IllegalArgumentException> {
            GradleDslParser.applyEdits("ab", listOf(GradleDslTextEdit(1, 1, "x"), GradleDslTextEdit(1, 1, "y")))
        }
    }
}

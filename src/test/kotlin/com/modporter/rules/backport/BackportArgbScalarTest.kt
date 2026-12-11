package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportArgbScalarTest {
    @TempDir lateinit var root: Path

    private fun fixture(name: String, text: String): Path = root.resolve("src/main/java/demo/$name.java").also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    private val before = """
        package demo;
        import net.minecraft.util.ARGB;
        class Sample {
            int color(float a, float r, float g, float b) {
                return 2 * ARGB.colorFromFloat(a, r, g, b);
            }
        }
    """.trimIndent().replace("\n", "\r\n")

    @Test fun `native float packing composes in the reverse token pass and keeps CRLF and precedence`() {
        val sample = fixture("Sample", before)
        val unrelated = fixture("Unrelated", """
            package demo;
            import unrelated.ARGB;
            class Unrelated {
                int color(float a, float r, float g, float b) {
                    return ARGB.colorFromFloat(a, r, g, b);
                }
            }
        """.trimIndent())
        val otherBefore = unrelated.readText()
        val pass = BackportIdentifierPass()
        val preview = pass.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.errors.joinToString())
        val edit = preview.changes.single()
        assertEquals(sample, edit.file)
        assertEquals(before, sample.readText())
        assertTrue(edit.after.contains("import java.lang.Math;"))
        assertTrue(edit.after.contains("return 2 * ((((int) Math.floor((a) * 255.0F) & 255) << 24) | "))
        assertTrue(edit.after.contains("((int) Math.floor((b) * 255.0F) & 255));"))
        assertEquals(before.count { it == '\r' }, edit.after.count { it == '\r' })
        assertTrue(pass.apply(root).errors.isEmpty())
        assertEquals(edit.after, sample.readText())
        assertTrue(pass.analyze(root).changes.isEmpty())
        assertEquals(otherBefore, unrelated.readText())
    }

    @Test fun `refuse ambiguous lexical ownership without an unrelated partial write`() {
        val sample = fixture("Sample", before)
        val other = fixture("Other", """
            package demo;
            import net.minecraft.resources.Identifier;
            class Other { Identifier id; }
        """.trimIndent())
        val otherBefore = other.readText()
        val negatives = listOf(
            before.replace("class Sample {", "class Sample { class Math {}") to "ARGB or Math binding",
            before.replace("class Sample {", "@vendor.Math class Sample {") to "ARGB or Math binding",
            before.replace("2 *", "vendor.Math.FACTOR *") to "ARGB or Math binding",
            before.replace("float a,", "Float a,") to "exact float parameter",
            before.replace("a, r, g, b);", "pick(a), r, g, b);") to "minimally typed float",
            before.replace("class Sample {", "class Sample extends Parent {") to "nested or deferred"
        )
        for ((text, expected) in negatives) {
            sample.writeText(text)
            val result = BackportIdentifierPass().apply(root)
            assertTrue(result.errors.any { expected in it }, result.errors.joinToString())
            assertEquals(text, sample.readText())
            assertEquals(otherBefore, other.readText())
        }
    }
}

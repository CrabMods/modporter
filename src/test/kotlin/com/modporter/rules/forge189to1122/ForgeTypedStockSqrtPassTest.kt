package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedStockSqrtPassTest {
    @TempDir lateinit var temp: Path

    @Test fun nestedImportedPrimitiveOverloadsKeepEachDescriptor() {
        val (pass, root) = fixture()
        val before = """
            package alpha;
            import net.minecraft.util.MathHelper;
            final class Sample {
                float evaluate(float x, double y) { return MathHelper.sqrt_float(MathHelper.sqrt_double(y) + x); }
            }
        """.trimIndent()
        val file = source(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(2, result.acceptedMatches.size, result.toString())
        val expected = before.replace("net.minecraft.util.MathHelper", "net.minecraft.util.math.MathHelper")
            .replace("sqrt_float", "sqrt").replace("sqrt_double", "sqrt")
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun exactFullyQualifiedOwnerDoesNotTouchAuthorHomonym() {
        val (pass, root) = fixture()
        val before = """
            package beta;
            final class Sample {
                static class MathHelper { static float sqrt_double(double y) { return 7; } }
                float evaluate(double y) { return net.minecraft.util.MathHelper.sqrt_double(y) + MathHelper.sqrt_double(y); }
            }
        """.trimIndent()
        val file = source(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.acceptedMatches.size, result.toString())
        assertEquals(before.replace("net.minecraft.util.MathHelper.sqrt_double", "net.minecraft.util.math.MathHelper.sqrt"), Files.readString(file))
    }

    @Test fun implicitIntAndOtherStockOwnerUsesRefusedBeforeWrite() {
        val (pass, root) = fixture()
        val prefix = "package gamma; import net.minecraft.util.MathHelper; final class Sample { "
        for ((body, reason) in listOf(
            "float evaluate(){return MathHelper.sqrt_double(182027912);}" to "implicit conversion",
            "float evaluate(float x){return MathHelper.sqrt_float(x) + MathHelper.sin(x);}" to "Other native MathHelper",
            "java.util.function.DoubleFunction<Float> f = MathHelper::sqrt_double;" to "other usage"
        )) {
            val before = prefix + body + " }"
            val file = source(root, before)
            val result = pass.apply(root)
            assertTrue(result.refusals.any { reason in it.reason }, result.toString())
            assertEquals(0, result.changeCount)
            assertEquals(before, Files.readString(file))
        }
    }

    private fun source(root: Path, bytes: String): Path = root.resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, bytes)
    }

    private fun fixture(): Pair<ForgeTypedStockSqrtPass, Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named SDKs not configured")
        val sel = temp.resolve("profile")
        Files.writeString(sel, "${ForgeTypedStockSqrtPass.profile}\n$old\n$target\n")
        return ForgeTypedStockSqrtPass(sel) to temp.resolve("project").toAbsolutePath()
    }
}

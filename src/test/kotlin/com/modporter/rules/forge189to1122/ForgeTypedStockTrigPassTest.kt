package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedStockTrigPassTest {
    @TempDir lateinit var temp: Path

    @Test fun nestedFloatSqrtAndSinKeepExactOwners() {
        val (pass, root) = fixture()
        val before = """package alpha;
            |import net.minecraft.util.MathHelper;
            |final class Sample {
            |    float v(float x){return MathHelper.sin(MathHelper.sqrt_float(x) * 2F);}
            |}
        """.trimMargin().trim()
        val source = write(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(2, result.acceptedMatches.size, result.toString())
        assertEquals(before.replace("net.minecraft.util.MathHelper", "net.minecraft.util.math.MathHelper")
            .replace("sqrt_float", "sqrt"), Files.readString(source))
    }

    @Test fun fqCosKeepsAuthorHomonymAndExactDoubleNestedSqrt() {
        val (pass, root) = fixture()
        val before = """package beta;
            |final class Sample {
            |    static class MathHelper { static float cos(float f){return 2F+f;} }
            |    float v(double y){return net.minecraft.util.MathHelper.cos(net.minecraft.util.MathHelper.sqrt_double(y))
            |        + MathHelper.cos(1F);}
            |}
        """.trimMargin().trim()
        val source = write(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(2, result.acceptedMatches.size, result.toString())
        assertEquals(before.replace("net.minecraft.util.MathHelper", "net.minecraft.util.math.MathHelper")
            .replace("sqrt_double", "sqrt"), Files.readString(source))
    }

    @Test fun invalidArgAndOpenStockUseStayHeld() {
        val (pass, root) = fixture()
        val prefix = "package gamma; import net.minecraft.util.MathHelper; final class Sample { "
        for ((body, reason) in listOf(
            "float v(){return MathHelper.cos(42);}" to "implicit conversion",
            "float v(){return MathHelper.sin(MathHelper.sqrt_double(182027912));}" to "implicit conversion",
            "float v(float x){return MathHelper.sin(x)+MathHelper.abs(x);}" to "Other native MathHelper",
            "java.util.function.Function<Float,Float> f=MathHelper::sin;" to "other usage"
        )) {
            val input = prefix + body + " }"
            val source = write(root, input)
            val result = pass.apply(root)
            assertEquals(0, result.changeCount, result.toString())
            assertTrue(result.refusals.any { reason in it.reason }, result.toString())
            assertEquals(input, Files.readString(source))
        }
    }

    private fun write(root: Path, text: String): Path = root.resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, text)
    }

    private fun fixture(): Pair<ForgeTypedStockTrigPass, Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named SDKs not configured")
        val manifest = temp.resolve("profile")
        Files.writeString(manifest, "${ForgeTypedStockTrigPass.profile}\n$old\n$target\n")
        return ForgeTypedStockTrigPass(manifest) to temp.resolve("project").toAbsolutePath()
    }
}

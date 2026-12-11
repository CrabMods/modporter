package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedStockClampPassTest {
    @TempDir lateinit var temp: Path

    @Test fun nestedPrimitiveRootsAndThreeFloatClampArguments() {
        val (pass, root) = fixture()
        val before = """
            package alpha;
            import net.minecraft.util.MathHelper;
            final class Sample {
                float bounded(double x,float low,float high){return MathHelper.clamp_float(MathHelper.sqrt_double(x),low,high);}
            }
        """.trimIndent()
        val unit = write(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(2, result.acceptedMatches.size, result.toString())
        assertEquals(before.replace("net.minecraft.util.MathHelper", "net.minecraft.util.math.MathHelper")
            .replace("sqrt_double", "sqrt").replace("clamp_float", "clamp"), Files.readString(unit))
    }

    @Test fun doesNotTouchAuthorHomonymOrReorderArguments() {
        val (pass, root) = fixture()
        val before = """
            package beta;
            final class Sample {
                static class MathHelper { static float clamp_float(float a,float b,float c){return a+b+c;} }
                float computed(float f){return f*2F;}
                float bounded(float a,float b,float c){return net.minecraft.util.MathHelper.clamp_float(a,computed(b),c)
                    + MathHelper.clamp_float(a,b,c);}
            }
        """.trimIndent()
        val unit = write(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.acceptedMatches.size, result.toString())
        assertEquals(before.replace("net.minecraft.util.MathHelper.clamp_float", "net.minecraft.util.math.MathHelper.clamp"), Files.readString(unit))
    }

    @Test fun protectsEveryArgumentFromImplicitPromotionAndOpenOtherCall() {
        val (pass, root) = fixture()
        val prefix = "package gamma; import net.minecraft.util.MathHelper; final class Sample { "
        for ((body, reason) in listOf(
            "float v(){return MathHelper.clamp_float(1,0,4)/2;}" to "three already exact float",
            "float v(float x){return MathHelper.clamp_float(x,0,4F);}" to "three already exact float",
            "float v(float x){return MathHelper.clamp_float(x,0F,4);}" to "three already exact float",
            "float v(float x){return MathHelper.clamp_float(x,0F,4F)+MathHelper.sin(x);}" to "Other native MathHelper"
        )) {
            val input = prefix + body + " }"
            val unit = write(root, input)
            val result = pass.apply(root)
            assertEquals(0, result.changeCount, result.toString())
            assertTrue(result.refusals.any { reason in it.reason }, result.toString())
            assertEquals(input, Files.readString(unit))
        }
    }

    private fun write(root: Path, input: String): Path = root.resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, input)
    }

    private fun fixture(): Pair<ForgeTypedStockClampPass, Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named SDKs not configured")
        val manifest = temp.resolve("profile")
        Files.writeString(manifest, "${ForgeTypedStockClampPass.profile}\n$old\n$target\n")
        return ForgeTypedStockClampPass(manifest) to temp.resolve("project").toAbsolutePath()
    }
}

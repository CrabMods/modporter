package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedStockAngularRandomPassTest {
    @TempDir lateinit var temp: Path
    private val original = "net.minecraft.util.MathHelper"
    private val modern = "net.minecraft.util.math.MathHelper"

    @Test fun acceptsMixedExactStaticDescriptorsWithoutChangingArguments() {
        val pass = pass()
        val old = """
            import $original;
            import java.util.Random;
            class Probe {
                float a(float x, float y) { return MathHelper.wrapAngleTo180_float(x-y); }
                int b(Random rng, int lo, int hi) { return $original.getRandomIntegerInRange(rng,lo,hi); }
                int c() { return MathHelper.getRandomIntegerInRange((Random)null,5,3); }
            }
        """.trimIndent()
        val f = source(old)
        assertEquals(3,pass.analyze(root()).acceptedMatches.size)
        assertEquals(old,Files.readString(f))
        val applied = pass.apply(root())
        assertEquals(3, applied.acceptedMatches.size, applied.toString())
        assertEquals(old.replace(original,modern).replace("wrapAngleTo180_float","wrapDegrees")
            .replace("getRandomIntegerInRange","getInt"), Files.readString(f))
        assertEquals(0,pass.apply(root()).changeCount)
    }

    @Test fun holdsWideningBoxedBoundsUnrelatedOperationsAndEvaluatedQualifiers() {
        val pass = pass()
        for (s in listOf(
            "float f(int x){return MathHelper.wrapAngleTo180_float(x);}",
            "int f(Random r, Integer x){return MathHelper.getRandomIntegerInRange(r,x,10);}",
            "int f(){return MathHelper.getRandomIntegerInRange(null,5,3);}",
            "double f(double x){return MathHelper.wrapAngleTo180_double(x);}",
            "float f(MathHelper h,float x){return h.wrapAngleTo180_float(x);}",
            "float f(float x){return MathHelper.sin(x)+MathHelper.wrapAngleTo180_float(x);}"
        )) {
            val old = "import $original; import java.util.Random; class Probe { $s }"
            val f = source(old)
            val outcome = pass.apply(root())
            assertTrue(outcome.refusals.isNotEmpty(),outcome.toString())
            assertEquals(old,Files.readString(f))
        }
    }

    @Test fun leavesForeignOwnerAndRejectsWrongSdk() {
        val old = "class Probe { static float wrapAngleTo180_float(float x){return x;} float f(){return Probe.wrapAngleTo180_float(1f);} }"
        val f = source(old)
        assertEquals(0,pass().apply(root()).changeCount)
        assertEquals(old,Files.readString(f))
        val native = "class Probe { float f(float x){return $original.wrapAngleTo180_float(x);} }"
        source(native)
        val wrong = pass(wrong = true).apply(root())
        assertTrue(wrong.errors.any { "pin mismatch" in it },wrong.toString())
        assertEquals(native,Files.readString(f))
    }

    private fun root() = temp.resolve("project")
    private fun source(text: String) = root().resolve("src/main/java/Probe.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
    private fun pass(wrong: Boolean = false): ForgeTypedStockAngularRandomPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact named SDKs required")
        val p = temp.resolve("profile")
        Files.writeString(p,"${ForgeTypedStockAngularRandomPass.profile}\n$old\n${if (wrong) old else target}\n")
        return ForgeTypedStockAngularRandomPass(p)
    }
}


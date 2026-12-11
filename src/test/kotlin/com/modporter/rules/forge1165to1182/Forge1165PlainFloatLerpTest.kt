package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165PlainFloatLerpTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165PlainFloatLerpPass {
        val pins = listOf(old, "target").map { System.getProperty("modporter.forgePlainFloatLerp.$it") }
        assumeTrue(pins.all { it != null }, "Pinned plain float lerp SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("float-lerp-proof")
        Files.writeString(marker, (listOf(Forge1165PlainFloatLerpPass.profile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165PlainFloatLerpPass(marker)
    }

    private fun source(expression: String = "MathHelper.lerp((float)t, -0.0F, a)", extra: String = ""): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.util.math.MathHelper;
            |class Proof {
            | static float interpolate(int t,int a){
            |  return $expression;
            | }
            | $extra
            |}
            |""".trimMargin())
        return p
    }

    @Test fun keepsKnownFiniteOperandsAndExactFloatOverload() {
        val p=source(); val before=Files.readString(p); val pass=rule()
        assertEquals(1,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(1,pass.apply(temp).acceptedMatches.size)
        assertTrue("net.minecraft.util.Mth.lerp((float)t, -0.0F, a)" in Files.readString(p))
    }

    @Test fun officialOldAcceptsCompileTimeFloatEndpoints() {
        val p=source("MathHelper.lerp(middle, 0.0f, 0.005f)","static final float middle=0.25F;")
        assertEquals(1,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("net.minecraft.util.Mth.lerp(middle, 0.0f, 0.005f)" in Files.readString(p))
    }

    @Test fun refusesOpenAndDifferentArithmeticContracts() {
        for (expression in listOf(
            "MathHelper.lerp(0.25F,0.005F,Float.NaN)",
            "MathHelper.lerp(t / 3.0F, 0.0F, a)",
            "MathHelper.lerp(1.0E-30F, -0.0F, a)",
            "MathHelper.lerp(1.0E30F, -0.0F, a)",
            "(float)MathHelper.lerp((double)t,0.0F,a)",
            "(float)MathHelper.clampedLerp(0.0F, a, t)",
            "MathHelper.rotLerp(0.25F,0.005F,0.01F)"
        )) {
            val p=source(expression); val before=Files.readString(p)
            val r=rule("official").apply(temp)
            assertTrue(r.refusals.isNotEmpty())
            assertTrue(r.acceptedMatches.isEmpty())
            assertEquals(before,Files.readString(p))
        }
    }

    @Test fun refusesEvaluatedTypeReceiverAndWrongSdkRole() {
        val p=source("helper().lerp(0.5F,0.0F,a)","static MathHelper helper(){throw new AssertionError();}")
        val before=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}

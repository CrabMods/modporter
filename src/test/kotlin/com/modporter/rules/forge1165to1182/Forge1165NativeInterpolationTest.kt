package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeInterpolationTest {
    @TempDir lateinit var tmp: Path

    private fun apply(source:String, wrongRoles:Boolean=false):Pair<PassResult,String> {
        val pins=listOf("old","target","tsrg","moj").map {
            System.getProperty("modporter.native.interpolation.$it")
        }.toMutableList()
        assumeTrue(pins.all { it!=null },"Supply independently pinned native interpolation inputs")
        if(wrongRoles) { val old=pins[0]; pins[0]=pins[1]; pins[1]=old }
        val file=tmp.resolve("src/main/java/example/Interpolation.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,source)
        val marker=Files.writeString(tmp.resolve("interpolation.marker"),
            (listOf(Forge1165NativeNamespacePass.interpolationProfile)+pins).joinToString("\n",postfix="\n"))
        val pass=requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectInterpolation=true))
        return pass.apply(tmp) to Files.readString(file)
    }

    @Test fun exactlyRebindsThreeIndependentNativeDoubleDescriptorsWithoutRewritingOperands() {
        val input="""
            package example;
            import net.minecraft.util.math.MathHelper;
            final class Interpolation {
                double op(double value){ return value; }
                double sample(double a, double b, double c) {
                    return MathHelper.clampedLerp(op(a),op(b),op(c))
                         + MathHelper.lerp2(a,b,c,a,b,c)
                         + MathHelper.lerp3(a,b,c,a,b,c,a,b,c,a,b);
                }
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.errorCount,r.toString())
        assertEquals(0,r.skipped.size,r.toString())
        assertEquals(1,r.changeCount,r.toString())
        assertEquals(3,r.ruleOutcomes().single().accepted)
        assertTrue("net.minecraft.util.Mth.clampedLerp(op(a),op(b),op(c))" in out,out)
        assertTrue("net.minecraft.util.Mth.lerp2(a,b,c,a,b,c)" in out,out)
        assertTrue("net.minecraft.util.Mth.lerp3(a,b,c,a,b,c,a,b,c,a,b)" in out,out)
        assertFalse("import net.minecraft.util.math.MathHelper;" in out,out)
    }

    @Test fun floatOverloadBlocksWholeMixedFile() {
        val input="""
            package example;
            import net.minecraft.util.math.MathHelper;
            final class Interpolation {
                double proven(double a,double b,double c){return MathHelper.clampedLerp(a,b,c);}
                double floatOverload(){return MathHelper.clampedLerp(16777216f, 16777218f, .5f);}
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(input,out)
        assertEquals(0,r.changeCount,r.toString())
        assertEquals(2,r.refusals.size,r.toString())
        assertTrue(r.refusals.any { it.reason.contains("target float overload") },r.toString())
    }

    @Test fun differentRotLerpContractCannotRideAlongWithProvenInterpolation() {
        val input="""
            package example;
            import net.minecraft.util.math.MathHelper;
            final class Interpolation {
                double proven(double a,double b,double c){return MathHelper.clampedLerp(a,b,c);}
                float changed(){return MathHelper.rotLerp(20f,60f,.5f);}
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(input,out)
        assertEquals(0,r.changeCount,r.toString())
        assertEquals(1,r.refusals.size,r.toString())
    }

    @Test fun wrongProducerRoleCannotChangeSource() {
        val input="package example; final class Interpolation {}"
        val (r,out)=apply(input,wrongRoles=true)
        assertEquals(input,out)
        assertEquals(0,r.changeCount)
        assertTrue(r.errors.any { it.contains("Not the expected physical named Forge producer artifact") },r.toString())
    }
}

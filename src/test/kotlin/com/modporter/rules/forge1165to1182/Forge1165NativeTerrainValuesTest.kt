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

class Forge1165NativeTerrainValuesTest {
    @TempDir lateinit var tmp:Path

    private fun apply(source:String):Pair<PassResult,String> {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.terrain.$it") }
        assumeTrue(pins.all { it!=null },"Provide independently pinned native terrain inputs")
        val file=tmp.resolve("src/main/java/example/Terrain.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,source)
        val marker=Files.writeString(tmp.resolve("terrain.marker"),
            (listOf(Forge1165NativeNamespacePass.terrainProfile)+pins).joinToString("\n",postfix="\n"))
        val pass=requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectTerrain=true))
        return pass.apply(tmp) to Files.readString(file)
    }

    @Test fun composesAllSixExactSignaturesInOneOwnerScope() {
        val original="""
            package example;
            import net.minecraft.util.math.MathHelper;
            final class Terrain {
                static double sample(float x,double a,double b,double c) {
                    return MathHelper.sqrt(x) + MathHelper.fastInvSqrt(a) +
                        MathHelper.lerp(a,b,c) + MathHelper.clamp(a,b,c) +
                        MathHelper.clampedLerp(a,b,c) +
                        MathHelper.lerp3(a,b,c,a,b,c,a,b,c,a,b);
                }
            }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(0,r.errorCount,r.toString())
        assertEquals(1,r.changeCount,r.toString())
        assertEquals(6,r.ruleOutcomes().single().accepted)
        assertTrue("net.minecraft.util.Mth.sqrt(x) + net.minecraft.util.Mth.fastInvSqrt(a)" in out,out)
        assertFalse("import net.minecraft.util.math.MathHelper;" in out,out)
    }

    @Test fun doubleSqrtStillRefusesTheOtherwiseSupportedSibling() {
        val original="""
            package example; import net.minecraft.util.math.MathHelper;
            final class Terrain {
                float old(double x){return MathHelper.sqrt(x);}
                double stillSafe(double x){return MathHelper.fastInvSqrt(x);}
            }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(0,r.changeCount)
        assertEquals(2,r.refusals.size,r.toString())
        assertTrue(r.refusals.any { "float narrowing changes results" in it.reason },r.toString())
        assertEquals(original,out)
    }

    @Test fun floatClampedLerpDoesNotPickTargetFloatOverload() {
        val original="""
            package example; import net.minecraft.util.math.MathHelper;
            final class Terrain { double bad(float x){return MathHelper.clampedLerp(x,2f,.5f);} }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(0,r.changeCount)
        assertTrue(r.refusals.any { "exact primitive operand widths" in it.reason },r.toString())
        assertEquals(original,out)
    }

    @Test fun wildcardAndNonMathUserAreNotRemoved() {
        val original="""
            package example; import net.minecraft.util.math.*;
            final class Terrain {
                int field(BlockPos p){ return p.getX(); }
                double f(double a){return MathHelper.fastInvSqrt(a);}
            }
        """.trimIndent()
        val (r,out)=apply(original)
        assertEquals(0,r.changeCount)
        assertTrue(r.refusals.any { "legacy wildcard import" in it.reason },r.toString())
        assertEquals(original,out)
    }
}

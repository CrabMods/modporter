package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeStaticScalarTest {
    @TempDir lateinit var root: Path
    private fun selected(): com.modporter.core.pipeline.Pass {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.namespace.$it") }
        assumeTrue(pins.all { it!=null },"Supply four independently pinned Forge namespace inputs")
        val marker=Files.writeString(root.resolve("scalar.marker"),
            (listOf(Forge1165NativeNamespacePass.scalarProfile)+pins).joinToString("\n",postfix="\n"))
        return requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectScalars=true))
    }
    private fun install(file:String,text:String):Path {
        val p=root.resolve("src/main/java/geometry").resolve(file)
        Files.createDirectories(p.parent)
        return Files.writeString(p,text)
    }
    @Test fun mixedNativeScalarCallsRetainDifferentResultShapesAndOperandOrder() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Scalar {
                private double preserved(double a,double b,double c) { return a + b + c; }
                int oldFloor(float x){return MathHelper.floor(x);}
                int oldCeil(double x){return net.minecraft.util.math.MathHelper.ceil(x);}
                double f(double a,double b,double c){
                    return preserved(MathHelper.lerp(a,b,c),MathHelper.frac(c),MathHelper.wrapDegrees(a));
                }
                int nested(double x){return MathHelper.clamp(MathHelper.floor(x),-32,32);}
            }
        """.trimIndent()+"\n"
        val file=install("Scalar.java",raw)
        val plan=pass.analyze(root)
        assertEquals(0,plan.errorCount)
        assertEquals(1,plan.changeCount)
        assertEquals(7,plan.acceptedMatches.size)
        assertEquals(raw,Files.readString(file))
        val done=pass.apply(root)
        assertEquals(0,done.errorCount)
        assertEquals(7,done.acceptedMatches.size)
        assertTrue(done.fallbacks.isEmpty())
        val t=Files.readString(file)
        assertTrue("preserved(net.minecraft.util.Mth.lerp(a,b,c),net.minecraft.util.Mth.frac(c),net.minecraft.util.Mth.wrapDegrees(a))" in t)
        assertTrue("net.minecraft.util.Mth.clamp(net.minecraft.util.Mth.floor(x),-32,32)" in t)
    }

    @Test fun noSilentFloatNarrowingForRemovedDoubleSqrtWhenAnotherUseMatches() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Open {
                static int safe(double a){return MathHelper.floor(a);}
                static float oldSqrt(double a){return MathHelper.sqrt(a);}
            }
        """.trimIndent()+"\n"
        val file=install("Open.java",raw)
        val result=pass.apply(root)
        assertEquals(2,result.errorCount)
        assertEquals(0,result.changeCount)
        assertEquals(2,result.refusals.size)
        assertTrue(result.refusals.any { "float narrowing changes results" in it.reason })
        assertTrue(result.fallbacks.isEmpty())
        assertEquals(raw,Files.readString(file))
    }
}

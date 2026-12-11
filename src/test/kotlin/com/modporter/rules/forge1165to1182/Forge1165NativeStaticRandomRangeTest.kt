package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeStaticRandomRangeTest {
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
    @Test fun jdkRandomSubclassAndNullAreBoundToRealNativeRangeSignatures() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Draw {
                private static class Traced extends java.util.Random {
                    @Override public int nextInt(int n){ return n; }
                }
                static int i(Traced rand){return MathHelper.nextInt(rand,2,7);}
                static float f(java.util.Random rand){return MathHelper.nextFloat(rand,-0f,1f);}
                static double d(){return net.minecraft.util.math.MathHelper.nextDouble(null,2d,1d);}
            }
        """.trimIndent()+"\n"
        val file=install("Draw.java",raw)
        val dry=pass.analyze(root)
        assertEquals(0,dry.errorCount)
        assertEquals(1,dry.changeCount)
        assertEquals(3,dry.acceptedMatches.size)
        assertEquals(raw,Files.readString(file))
        val done=pass.apply(root)
        assertEquals(0,done.errorCount)
        assertEquals(3,done.acceptedMatches.size)
        assertTrue(done.fallbacks.isEmpty())
        val text=Files.readString(file)
        assertTrue("net.minecraft.util.Mth.nextInt(rand,2,7)" in text)
        assertTrue("net.minecraft.util.Mth.nextFloat(rand,-0f,1f)" in text)
        assertTrue("net.minecraft.util.Mth.nextDouble(null,2d,1d)" in text)
        assertTrue("@Override public int nextInt(int n)" in text)
    }

    @Test fun unrelatedRandomIsNotErasedOrRetypedToJdkRandom() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Open {
                static final class Random { int nextInt(int n){return n;} }
                static int invalid(Random rand){return MathHelper.nextInt(rand,1,7);}
            }
        """.trimIndent()+"\n"
        val file=install("Open.java",raw)
        val result=pass.apply(root)
        assertEquals(1,result.errorCount)
        assertEquals(0,result.changeCount)
        assertEquals(1,result.refusals.size)
        assertTrue(result.fallbacks.isEmpty())
        assertEquals(raw,Files.readString(file))
    }
}

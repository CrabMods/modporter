package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeStaticTrigonometryTest {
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
    @Test fun nestedNativeTrigAndIntegerAbsCanShareOneClosedFile() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Trig {
                float argument(float x){return x;}
                float turn(float x){return MathHelper.sin(MathHelper.cos(argument(x)));}
                int integerMagnitude(int x){return net.minecraft.util.math.MathHelper.abs(x);}
            }
        """.trimIndent()+"\n"
        val file=install("Trig.java",raw)
        val plan=pass.analyze(root)
        assertEquals(0,plan.errorCount)
        assertEquals(1,plan.changeCount)
        assertEquals(3,plan.acceptedMatches.size)
        assertEquals(raw,Files.readString(file))
        val done=pass.apply(root)
        assertEquals(0,done.errorCount)
        assertEquals(3,done.acceptedMatches.size)
        assertTrue(done.fallbacks.isEmpty())
        val t=Files.readString(file)
        assertTrue("net.minecraft.util.Mth.sin(net.minecraft.util.Mth.cos(argument(x)))" in t)
        assertTrue("net.minecraft.util.Mth.abs(x)" in t)
    }

    @Test fun nativeFloatAbsWithUnprovenRawBitsRefusesEntireMixedFile() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class FloatOpen {
                static float safe(float x){return MathHelper.sin(x);}
                static float held(float x){return MathHelper.abs(x);}
            }
        """.trimIndent()+"\n"
        val file=install("FloatOpen.java",raw)
        val result=pass.apply(root)
        assertEquals(2,result.errorCount)
        assertEquals(0,result.changeCount)
        assertEquals(2,result.refusals.size)
        assertTrue(result.refusals.any { "raw-bit equivalence" in it.reason })
        assertTrue(result.fallbacks.isEmpty())
        assertEquals(raw,Files.readString(file))
    }
}

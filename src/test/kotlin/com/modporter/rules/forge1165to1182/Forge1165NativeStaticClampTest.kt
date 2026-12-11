package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeStaticClampTest {
    @TempDir lateinit var root: Path
    private fun selected(): com.modporter.core.pipeline.Pass {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.namespace.$it") }
        assumeTrue(pins.all { it!=null },"Supply four independently pinned Forge namespace inputs")
        val marker=Files.writeString(root.resolve("clamp.marker"),
            (listOf(Forge1165NativeNamespacePass.clampProfile)+pins).joinToString("\n",postfix="\n"))
        return requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectClamps=true))
    }
    private fun install(file:String,text:String):Path {
        val p=root.resolve("src/main/java/geometry").resolve(file)
        Files.createDirectories(p.parent)
        return Files.writeString(p,text)
    }
    @Test fun fourExactOriginalPrimitiveSignaturesKeepBoundEvaluation() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Clamp {
                int operand(){return 180;}
                int i(){return MathHelper.clamp(operand(), -5, 5);}
                long l(){return MathHelper.clamp(Long.MIN_VALUE, -5L, 5L);}
                float f(){return MathHelper.clamp(-0f, 0f, Float.POSITIVE_INFINITY);}
                double d(){return net.minecraft.util.math.MathHelper.clamp(-0d, Double.NaN, 4d);}
            }
        """.trimIndent()+"\n"
        val file=install("Clamp.java",raw)
        val replay=pass.analyze(root)
        assertEquals(0,replay.errorCount)
        assertEquals(1,replay.changeCount)
        assertEquals(4,replay.acceptedMatches.size)
        assertEquals(raw,Files.readString(file))
        val done=pass.apply(root)
        assertEquals(0,done.errorCount)
        assertEquals(1,done.changeCount)
        assertEquals(4,done.acceptedMatches.size)
        assertTrue(done.fallbacks.isEmpty())
        val text=Files.readString(file)
        assertTrue("net.minecraft.util.Mth.clamp(operand(), -5, 5)" in text)
        assertTrue("net.minecraft.util.Mth.clamp(Long.MIN_VALUE, -5L, 5L)" in text)
        assertTrue("net.minecraft.util.Mth.clamp(-0f, 0f, Float.POSITIVE_INFINITY)" in text)
        assertTrue("net.minecraft.util.Mth.clamp(-0d, Double.NaN, 4d)" in text)
        assertTrue("import net.minecraft.util.math.MathHelper;" !in text)
    }
    @Test fun newByteOverloadRefusesTheOriginalIntegerBoxingWithoutWritingFile() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Open {
                static Object oldIntBox(byte a,byte b,byte c){return MathHelper.clamp(a,b,c);}
            }
        """.trimIndent()+"\n"
        val file=install("Open.java",raw)
        val replay=pass.apply(root)
        assertEquals(1,replay.errorCount)
        assertEquals(0,replay.changeCount)
        assertEquals(1,replay.refusals.size)
        assertTrue("exact independently verified native static signature" in replay.refusals.single().reason)
        assertTrue(replay.fallbacks.isEmpty())
        assertEquals(raw,Files.readString(file))
    }
}

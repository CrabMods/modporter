package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeStaticAngleTest {
    @TempDir lateinit var root: Path
    private fun selected(): com.modporter.core.pipeline.Pass {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.namespace.$it") }
        assumeTrue(pins.all { it!=null },"Supply four independently pinned Forge namespace inputs")
        val marker=Files.writeString(root.resolve("angle.marker"),
            (listOf(Forge1165NativeNamespacePass.angleProfile)+pins).joinToString("\n",postfix="\n"))
        return requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectAngles=true))
    }
    private fun install(file:String,text:String):Path {
        val p=root.resolve("src/main/java/geometry").resolve(file)
        Files.createDirectories(p.parent)
        return Files.writeString(p,text)
    }
    @Test fun exactStaticOverloadsPreserveOperandsAndDoNotUseFallback() {
        val pass=selected()
        val raw=""" 
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Angles {
                int operand(){return 180;}
                int intAngle(){return MathHelper.wrapDegrees(operand());}
                float floatAngle(){return MathHelper.wrapDegrees(-0.0f);}
                double doubleAngle(){return net.minecraft.util.math.MathHelper.wrapDegrees(Double.POSITIVE_INFINITY);}
            }
        """.trimIndent()+"\n"
        val file=install("Angles.java",raw)
        val replay=pass.analyze(root)
        assertEquals(0,replay.errorCount)
        assertEquals(1,replay.changeCount)
        assertEquals(3,replay.acceptedMatches.size)
        assertEquals(raw,Files.readString(file))
        val done=pass.apply(root)
        assertEquals(0,done.errorCount)
        assertEquals(1,done.changeCount)
        assertEquals(3,done.acceptedMatches.size)
        assertTrue(done.fallbacks.isEmpty())
        val text=Files.readString(file)
        assertTrue("net.minecraft.util.Mth.wrapDegrees(operand())" in text)
        assertTrue("net.minecraft.util.Mth.wrapDegrees(-0.0f)" in text)
        assertTrue("net.minecraft.util.Mth.wrapDegrees(Double.POSITIVE_INFINITY)" in text)
        assertTrue("import net.minecraft.util.math.MathHelper;" !in text)
    }
    @Test fun invalidReceiverOrUnmigratedOwnerUseKeepsTheEntireSourceUnchanged() {
        val pass=selected()
        val raw="""
            package geometry;
            import net.minecraft.util.math.MathHelper;
            final class Open {
                int effects;
                MathHelper receiver(){effects++;return null;}
                int hold(){return receiver().wrapDegrees(180);}
                int good(){return MathHelper.wrapDegrees(-180);}
            }
        """.trimIndent()+"\n"
        val file=install("Open.java",raw)
        val replay=pass.apply(root)
        assertEquals(2,replay.errorCount)
        assertEquals(0,replay.changeCount)
        assertEquals(2,replay.refusals.size)
        assertTrue(replay.fallbacks.isEmpty())
        assertEquals(raw,Files.readString(file))
    }
}

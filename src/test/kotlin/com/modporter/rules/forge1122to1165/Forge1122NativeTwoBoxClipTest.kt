package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeTwoBoxClipTest {
    @TempDir lateinit var root: Path

    @Test fun `known local stock boxes clip without migrating borrowed boxes`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeTwoBoxClipPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeTwoBoxClipPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.util.math.AxisAlignedBB;
            class Probe {
              double f(double delta) {
                AxisAlignedBB a=new AxisAlignedBB(0,0,0,1,1,1);
                AxisAlignedBB b=new AxisAlignedBB(-1,0,0,0,1,1);
                return a.calculateXOffset(b,delta);
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue(Files.readString(f).contains("b.maxY <= a.minY"))
        val bad=raw.replace("f(double delta)", "f(AxisAlignedBB a,double delta)")
            .replace("AxisAlignedBB a=new AxisAlignedBB(0,0,0,1,1,1);","")
        Files.writeString(f,bad)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(bad,Files.readString(f))
    }
}

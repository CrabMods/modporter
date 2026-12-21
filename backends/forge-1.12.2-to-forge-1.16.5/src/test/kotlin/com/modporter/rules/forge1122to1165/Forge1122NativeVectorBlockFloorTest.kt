package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeVectorBlockFloorTest {
    @TempDir lateinit var root: Path

    @Test fun `fresh vector can enter exact BlockPos floor but not a raw consumer`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeVectorBlockFloorPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeVectorBlockFloorPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.util.math.Vec3d;
            import net.minecraft.util.math.BlockPos;
            class Probe {
              BlockPos f(double x, double y, double z) {
                Vec3d v=new Vec3d(x,y,z);
                return new BlockPos(v);
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertEquals(raw.replace("net.minecraft.util.math.Vec3d","Vec3d")
            .replace("Vec3d","net.minecraft.util.math.vector.Vector3d"),Files.readString(f))
        val invalid=raw.replace("return new BlockPos(v);",
            "if(Double.doubleToRawLongBits(v.x)==0L)return new BlockPos(v);return null;")
        Files.writeString(f,invalid)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(invalid,Files.readString(f))
    }
}

package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeVectorRotatePitchTest {
    @TempDir lateinit var root: Path

    @Test fun `fresh pitch keeps float angle and original zero normalization but rejects borrowed vector`() {
        val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeVectorRotatePitchPass.TARGET_ENV)
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeVectorRotatePitchPass(source,target,null)
        val f=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(f.parent)
        val raw="""
            import net.minecraft.util.math.Vec3d;
            class Probe {
              double f(float angle) {
                Vec3d v=(new Vec3d(0.0F, -0.5F, -0.0F)).rotatePitch(angle);
                return v.x+v.y+v.z;
              }
            }
        """.trimIndent()
        Files.writeString(f,raw)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue(Files.readString(f).contains("net.minecraft.util.math.MathHelper.cos(angle)"))
        val invalid=raw.replace("f(float angle)","f(Vec3d input,float angle)")
            .replace("(new Vec3d(0.0F, -0.5F, -0.0F))","input")
        Files.writeString(f,invalid)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(invalid,Files.readString(f))
    }
}

package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeFastInverseSqrtTest {
    @TempDir lateinit var root: Path

    @Test fun `preserve float evaluation before widening to the old double overload`() {
        val source = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target = System.getenv(Forge1122NativeFastInverseSqrtPass.TARGET_ENV)
        assumeTrue(source != null && target != null)
        val pass = Forge1122NativeFastInverseSqrtPass(source,target,null)
        val path = root.resolve("src/main/java/Probe.java")
        Files.createDirectories(path.parent)
        val before = """
            import net.minecraft.util.math.MathHelper;
            class Probe { double f(float x,float y,float z) {
                return MathHelper.fastInvSqrt(x*x+y*y+z*z);
            }}
        """.trimIndent()
        Files.writeString(path,before)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(before,Files.readString(path))
        assertEquals(1,pass.apply(root).changes.size)
        assertEquals(before.replace("x*x+y*y+z*z","(double) (x*x+y*y+z*z)"),Files.readString(path))
        val boxed = before.replace("float x,float y,float z","Float x").replace("x*x+y*y+z*z","x")
        Files.writeString(path,boxed)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(boxed,Files.readString(path))
    }
}

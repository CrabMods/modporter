package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeFreshYawPassTest {
    @TempDir lateinit var root:Path
    @Test fun boundedCoordinatesKeepOrderAndUnprovenDataflowDoesNotWrite() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeFreshYawPass.TARGET_ENV)
        assumeTrue(old!=null&&target!=null)
        val pass=Forge1122NativeFreshYawPass(old,target,null)
        val source=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(source.parent)
        val bounded="""
            import net.minecraft.util.math.Vec3d;
            class Carrier {
                static float turn(float input){ return input; }
                static double x(float a, boolean enabled) {
                    float offset=-0.2F;
                    if (enabled) {
                        offset=0.3F;
                        offset=(float)((double)offset+0.2D);
                    }
                    Vec3d result=(new Vec3d((double)offset,0.0D,0.0D)).rotateYaw(turn(a));
                    return result.x;
                }
            }
        """.trimIndent()
        for(unsupported in listOf(
            bounded.replace("if (enabled)", "while (enabled)"),
            bounded.replace("offset=0.3F", "offset=Float.NaN"),
            bounded.replace("return result.x", "Object alias=result; return result.x"),
            bounded.replace("(double)offset", "(double)a")
        )){
            Files.writeString(source,unsupported)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(unsupported,Files.readString(source))
        }
        Files.writeString(source,bounded)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(bounded,Files.readString(source))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(source)
        assertTrue("Vector3d" in after)
        assertTrue(".rotateYaw(turn(a))" in after)
        assertTrue("(result.x + 0.0D)" in after)
    }
}

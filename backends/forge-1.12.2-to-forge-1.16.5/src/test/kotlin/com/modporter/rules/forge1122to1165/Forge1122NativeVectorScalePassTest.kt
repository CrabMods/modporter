package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeVectorScalePassTest {
    @TempDir lateinit var project: Path
    @Test fun scalesFreshVectorsWithoutPublishingAnEscapingType() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeVectorScalePass.TARGET_ENV)
        assumeTrue(old!=null&&target!=null)
        val unit=project.resolve("src/main/java/Carrier.java")
        Files.createDirectories(unit.parent)
        val before="""
            import net.minecraft.util.math.Vec3d;
            class Carrier {
                static double scaled(double x,double s) {
                    Vec3d v = new Vec3d(x,0,1).scale(s);
                    return v.x + new Vec3d(0,x,1).scale(-s).z;
                }
            }
        """.trimIndent()
        val pass=Forge1122NativeVectorScalePass(old,target,null)
        Files.writeString(unit,before)
        assertEquals(1,pass.analyze(project).changes.size)
        assertEquals(before,Files.readString(unit))
        assertEquals(1,pass.apply(project).changes.size)
        assertTrue("a.x * s, a.y * s, a.z * s" in Files.readString(unit))
        for (held in listOf(
            before.replace("double x,double s","Vec3d p,double s").replace("new Vec3d(x,0,1)", "p").replace("new Vec3d(0,x,1).scale(-s).z","0"),
            before.replace("static double scaled","static Object scaled").replace("v.x + new Vec3d(0,x,1).scale(-s).z","v"),
            before.replace("return v.x", "return ((java.util.function.DoubleSupplier) () -> v.x).getAsDouble()"),
            before.replace("class Carrier {","class Carrier { static class net {}")
        )) {
            Files.writeString(unit,held)
            assertTrue(pass.apply(project).changes.isEmpty())
            assertEquals(held,Files.readString(unit))
        }
    }
}

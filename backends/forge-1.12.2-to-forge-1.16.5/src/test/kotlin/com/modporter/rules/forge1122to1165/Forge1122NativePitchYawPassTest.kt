package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativePitchYawPassTest {
    @TempDir lateinit var root: Path
    private val old = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target = System.getenv(Forge1122NativePitchYawPass.TARGET_ENV)
    private val header = "import net.minecraft.util.math.Vec3d;\n"
    private fun pins() = assumeTrue(old != null && target != null)
    private fun put(raw: String): Path {
        val f = root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f, raw)
    }

    @Test fun freshScalarAndSingleScaleBothRetainLegacyBoundaries() {
        pins()
        val raw = header + """
            class Carrier {
                double f(float pitch,float yaw,double scale) {
                    Vec3d a=Vec3d.fromPitchYaw(pitch,yaw);
                    Vec3d b=Vec3d.fromPitchYaw(yaw,pitch).scale(scale);
                    return a.x+a.z+b.y;
                }
            }
        """.trimIndent()
        val file = put(raw)
        val pass = Forge1122NativePitchYawPass(old, target, null)
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(raw, Files.readString(file))
        assertEquals(1, pass.apply(root).changes.size)
        val text=Files.readString(file)
        assertTrue(text.contains("modporter\$legacyPitchYaw(pitch,yaw)"))
        assertTrue(text.contains("modporter\$legacyVectorZeros(modporter\$legacyPitchYaw(yaw,pitch).scale(scale))"))
        assertTrue(text.contains("value.x == -0.0D ? 0.0D : value.x"))
        assertTrue(text.contains("return a.x+a.z+b.y;"))
    }

    @Test fun escapeAliasLambdaAndOtherOperationsAreUnchanged() {
        pins()
        val pass = Forge1122NativePitchYawPass(old, target, null)
        val fresh="Vec3d v=Vec3d.fromPitchYaw(p,y);"
        for (body in listOf(
            "class Carrier { Object f(float p,float y){$fresh return v;} }",
            "class Carrier { double f(Vec3d borrowed,float p,float y){$fresh return v.x+borrowed.y;} }",
            "class Carrier { java.util.function.DoubleSupplier f(float p,float y){$fresh return () -> v.x;} }",
            "class Carrier { double f(float p,float y){$fresh return v.lengthVector();} }",
            "class Carrier { double f(float p,float y){Vec3d v=Vec3d.fromPitchYaw(p,y).scale(1D).scale(2D);return v.x;} }"
        )){
            val text=header+body
            val file=put(text)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(text, Files.readString(file))
        }
    }

    @Test fun disabledAndWrongAbiKeepExactSource() {
        val text=header+"class Carrier { double f(float p,float y){Vec3d v=Vec3d.fromPitchYaw(p,y);return v.x;} }"
        val file=put(text)
        assertTrue(Forge1122NativePitchYawPass(old,null,null).apply(root).changes.isEmpty())
        if (old != null) assertTrue(Forge1122NativePitchYawPass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(text,Files.readString(file))
    }
}

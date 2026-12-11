package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeFreshNormalizePassTest {
    @TempDir lateinit var root: Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeFreshNormalizePass.TARGET_ENV)
    private val header="import net.minecraft.util.math.Vec3d;\n"
    private fun pins()=assumeTrue(old!=null && target!=null)
    private fun put(raw:String):Path {
        val p=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(p.parent)
        return Files.writeString(p,raw)
    }

    @Test fun freshScalarAndOwnedDotRetainTheLegacyZeroBoundaries() {
        pins()
        val raw=header+"""
            class Carrier {
                double f(double x,double y,double z) {
                    Vec3d a=new Vec3d(x,y,z).normalize();
                    Vec3d b=(new Vec3d(y,z,x)).normalize();
                    return a.x+b.z+a.dotProduct(b);
                }
            }
        """.trimIndent()
        val f=put(raw)
        val pass=Forge1122NativeFreshNormalizePass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val text=Files.readString(f)
        assertTrue(text.contains("modporter\$legacyNormalize(x, y, z)"))
        assertTrue(text.contains("modporter\$legacyNormalize(y, z, x)"))
        assertTrue(text.contains("result == net.minecraft.util.math.vector.Vector3d.ZERO"))
        assertTrue(text.contains("return a.x+b.z+a.dotProduct(b);"))
    }

    @Test fun borrowedAliasOtherVirtualCallAndEscapingClosureDoNotWrite() {
        pins()
        val pass=Forge1122NativeFreshNormalizePass(old,target,null)
        val fresh="Vec3d a=new Vec3d(x,0,0).normalize();"
        for (body in listOf(
            "class Carrier {double f(Vec3d p){Vec3d a=p.normalize();return a.x;}}",
            "class Carrier {Object f(double x){$fresh return a;}}",
            "class Carrier {double f(double x){$fresh Vec3d b=a;return b.x;}}",
            "class Carrier {double f(double x){$fresh return a.lengthVector();}}",
            "class Carrier {java.util.function.DoubleSupplier f(double x){$fresh return () -> a.x;}}",
            "class Carrier {double f(double x){Vec3d a=new Vec3d(x,0,0){}.normalize();return a.x;}}"
        )){
            val raw=header+body
            val f=put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }

    @Test fun wrongOrAbsentOptInCannotWrite() {
        val raw=header+"class Carrier {double f(double x){Vec3d a=new Vec3d(x,0,0).normalize();return a.x;}}"
        val f=put(raw)
        assertTrue(Forge1122NativeFreshNormalizePass(old,null,null).apply(root).changes.isEmpty())
        if(old!=null)assertTrue(Forge1122NativeFreshNormalizePass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}

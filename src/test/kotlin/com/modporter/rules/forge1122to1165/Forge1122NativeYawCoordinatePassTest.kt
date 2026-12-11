package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeYawCoordinatePassTest {
    @TempDir lateinit var root: Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeYawCoordinatePass.TARGET_ENV)
    private val path get()=root.resolve("src/main/java/Carrier.java")
    private fun install(code:String)=("import net.minecraft.util.math.Vec3d;\nclass Carrier { $code }\n").also {
        Files.createDirectories(path.parent); Files.writeString(path,it)
    }
    private fun ready()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())

    @Test fun onlyCoordinatesAreObservedAndDynamicAngleStaysOnce() {
        ready()
        val text=install("""
            float next(float a){return a;}
            double f(float offset,float angle){
                Vec3d rotated=(new Vec3d((double)offset,0.0D,0.0D)).rotateYaw(-next(angle));
                return rotated.x+rotated.z;
            }
        """.trimIndent())
        val pass=Forge1122NativeYawCoordinatePass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(text,Files.readString(path))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(path)
        assertEquals(1,Regex("rotateYaw").findAll(after).count())
        assertTrue("rotateYaw(-next(angle))" in after)
        assertTrue("(rotated.x == 0.0D ? 0.0D : rotated.x)" in after)
        assertTrue("(rotated.z == 0.0D ? 0.0D : rotated.z)" in after)
    }

    @Test fun referencesWithIdentityMutationOrSideEffectsAreNotOpened() {
        ready()
        val samples=listOf(
            "Object f(float a){Vec3d v=new Vec3d(1,2,3).rotateYaw(a);double x=v.x;return v;}",
            "double f(float a){Vec3d v=new Vec3d(1,2,3).rotateYaw(a);v=new Vec3d(0,0,0);return v.x;}",
            "double f(Vec3d input,float a){Vec3d v=input.rotateYaw(a);return v.x;}",
            "double next(){return 0;} double f(float a){Vec3d v=new Vec3d(next(),2,3).rotateYaw(a);return v.x;}",
            "volatile double x;double f(float a){Vec3d v=new Vec3d(x,2,3).rotateYaw(a);return v.x;}",
            "static class Vector3d { final double x=1;Vector3d(double a,double b,double c){}Vector3d rotateYaw(float a){return this;} }double f(float a){Vec3d v=new Vec3d(1,2,3).rotateYaw(a);return v.x;}",
        )
        for (sample in samples) {
            val original=install(sample)
            assertTrue(Forge1122NativeYawCoordinatePass(old,target,null).apply(root).changes.isEmpty())
            assertEquals(original,Files.readString(path))
        }
    }

    @Test fun noFlagAndWrongPinWithholdTheExactShape() {
        ready()
        val original=install("double f(float a){Vec3d v=new Vec3d(1,2,3).rotateYaw(a);return v.x;}")
        for(pin in listOf(null,old)) {
            val r=Forge1122NativeYawCoordinatePass(old,pin,null).apply(root)
            assertTrue(r.changes.isEmpty())
            assertEquals(original,Files.readString(path))
        }
    }
}

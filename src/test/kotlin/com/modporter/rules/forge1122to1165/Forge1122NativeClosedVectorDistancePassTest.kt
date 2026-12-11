package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeClosedVectorDistancePassTest {
    @TempDir lateinit var root: Path
    private val old get() = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get() = System.getenv(Forge1122NativeClosedVectorDistancePass.TARGET_ENV)
    private val path get() = root.resolve("src/main/java/Carrier.java")
    private fun install(code: String) = ("import net.minecraft.util.math.Vec3d;\nclass Carrier { $code }\n").also {
        Files.createDirectories(path.parent)
        Files.writeString(path, it)
    }
    private fun pinned() = assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank())

    @Test fun shortCircuitAndScalarDistancesPreserveOperandAndCallSpellings() {
        pinned()
        val text = install("""
            double d(double x,double y,double z) { return new Vec3d(x,y,z).squareDistanceTo(z,y,x); }
            boolean a(boolean run){return run && new Vec3d(1,2,3).squareDistanceTo(new Vec3d(4,5,6)) > 0;}
        """.trimIndent())
        val pass = Forge1122NativeClosedVectorDistancePass(old, target, null)
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(text, Files.readString(path))
        assertEquals(1, pass.apply(root).changes.size)
        assertEquals(text.replace("net.minecraft.util.math.Vec3d","net.minecraft.util.math.vector.Vector3d").replace("Vec3d","Vector3d"), Files.readString(path))
    }

    @Test fun leavesNativeBlockPosVirtualGettersAndShortCircuitUnchanged() {
        pinned()
        val text=install("""
            boolean gate(boolean ready,net.minecraft.util.math.BlockPos pos,int x,int z) {
                return ready && new Vec3d(pos.getX()+.5,0,pos.getZ()+.5).squareDistanceTo(x+1.,0,z+1.) >= 9;
            }
        """.trimIndent())
        assertEquals(1,Forge1122NativeClosedVectorDistancePass(old,target,null).apply(root).changes.size)
        assertEquals(text.replace("net.minecraft.util.math.Vec3d","net.minecraft.util.math.vector.Vector3d").replace("Vec3d","Vector3d"),Files.readString(path))
    }

    @Test fun admitsSingleYawAllocationOnlyWhenTheLocalsStayClosed() {
        pinned()
        install("float arc(float width,float a) {Vec3d start=new Vec3d(0.,0.,width); Vec3d end=start.rotateYaw(a); return (float) start.distanceTo(end);}")
        val pass = Forge1122NativeClosedVectorDistancePass(old,target,null)
        assertEquals(1,pass.apply(root).changes.size)
        assertTrue("Vector3d end=start.rotateYaw(a)" in Files.readString(path))
        val original = install("Object arc(float width,float a) {Vec3d start=new Vec3d(0.,0.,width); Vec3d end=start.rotateYaw(a); start.distanceTo(end); return end;}")
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(original, Files.readString(path))
    }

    @Test fun holdsForeignOverloadsPositionEscapesAndWrongAbiWithoutAWrite() {
        pinned()
        val pass = Forge1122NativeClosedVectorDistancePass(old,target,null)
        val candidates=listOf(
            "double d(Vec3d p){return p.squareDistanceTo(1,2,3);}",
            "double d(){Vec3d p=new Vec3d(-0.0,2,3);return p.x+p.squareDistanceTo(1,2,3);}",
            "double d(){Vec3d p=new Vec3d(1,2,3) { @Override public double squareDistanceTo(double x,double y,double z){return 5;} };return p.squareDistanceTo(1,2,3);}",
            "static class Vector3d { Vector3d(double x,double y,double z){} double squareDistanceTo(double x,double y,double z){return 5;} } double d(){return new Vec3d(1,2,3).squareDistanceTo(1,2,3);}",
        )
        candidates.forEach { code ->
            val original=install(code)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(original, Files.readString(path))
        }
        val original=install("double d(){return new Vec3d(1,2,3).squareDistanceTo(1,2,3);}")
        for (pin in listOf(null,old)) {
            assertTrue(Forge1122NativeClosedVectorDistancePass(old,pin,null).apply(root).changes.isEmpty())
            assertEquals(original, Files.readString(path))
        }
    }
}

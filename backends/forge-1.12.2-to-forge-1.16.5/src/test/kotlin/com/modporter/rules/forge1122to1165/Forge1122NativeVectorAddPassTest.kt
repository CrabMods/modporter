package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeVectorAddPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeVectorAddPass.TARGET_ENV)
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw="import net.minecraft.util.math.Vec3d;\nclass Carrier {"+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun exactLocalAddOwnsBothConstructorsAndKeepsRawArgumentOrder() {
        assumeTrue(source!=null&&target!=null)
        val (f,raw)=write("""
            static double step(int direction, double value) {return value;}
            double f(double value) {
                Vec3d p = new Vec3d(step(1,value),step(2,-0.0),step(3,7));
                return p.addVector(step(4,-0.0),step(5,p.x),step(6,p.y)).z;
            }
        """.trimIndent())
        val pass=Forge1122NativeVectorAddPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue(after.contains("modporter\$legacyAddVectorCreate(step(1,value),step(2,-0.0),step(3,7))"))
        assertTrue(after.contains("modporter\$legacyAddVector(p, step(4,-0.0), step(5,p.x), step(6,p.y)).z"))
        assertTrue(after.contains("return modporter\$legacyAddVectorCreate(a.x + x, a.y + y, a.z + z);"))
        assertTrue(after.contains("x == 0.0D ? 0.0D : x"))
    }
    @Test fun escapingBorrowedAndNonScalarCasesCannotApply() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeVectorAddPass(source,target,null)
        for(body in listOf(
            "Object f(double a){Vec3d p=new Vec3d(a,a,a);return p.addVector(a,a,a);}",
            "double f(Vec3d p){return p.addVector(1,1,1).z;}",
            "double f(){Vec3d p=new Vec3d(1,1,1){};return p.addVector(0,0,0).x;}",
            "double f(){Vec3d p=new Vec3d(1,1,1);p=new Vec3d(2,2,2);return p.addVector(0,0,0).x;}",
            "double f(){Vec3d p=new Vec3d(1,1,1);return p.addVector(0,0,0).x+Carrier.class.getDeclaredMethods().length;}",
            "double f(){Vec3d p=new Vec3d(1,1,1);java.util.function.Supplier<java.lang.reflect.Method[]> r=Carrier.class::getDeclaredMethods;return p.addVector(0,0,0).x+r.get().length;}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty(),body)
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun wrongOrMissingTargetDoesNotWrite() {
        val (f,raw)=write("double f(){Vec3d p=new Vec3d(1,1,1);return p.addVector(0,0,0).x;}")
        assertTrue(Forge1122NativeVectorAddPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeVectorAddPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}

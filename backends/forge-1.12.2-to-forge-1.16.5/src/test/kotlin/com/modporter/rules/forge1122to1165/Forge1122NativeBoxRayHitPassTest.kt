package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeBoxRayHitPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeBoxRayHitPass.TARGET_ENV)
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw="import net.minecraft.util.math.AxisAlignedBB;\nimport net.minecraft.util.math.Vec3d;\n"+
            "import net.minecraft.util.math.RayTraceResult;\nclass Carrier {"+body+"}"
        return Files.writeString(f,raw) to raw
    }
    private val hit="RayTraceResult r=q.calculateIntercept(new Vec3d(.5,.5,.5),new Vec3d(2,.5,.5));"
    private val box="AxisAlignedBB q=new AxisAlignedBB(0,0,0,1,1,1);"
    @Test fun freshGeometryKeepsBothNullOperatorsAndLegacyClosedPlanes() {
        assumeTrue(source!=null&&target!=null)
        val (f,raw)=write("boolean f(){"+box+hit+"if(null==r)return false;return r!=null;}")
        val pass=Forge1122NativeBoxRayHitPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue(after.contains("java.lang.Boolean r=modporter\$legacyBoxBoundary(q, "))
        assertTrue(after.contains("if(null==r)return false;return r!=null;"))
        assertTrue(after.contains("delta * delta < 1.0000000116860974E-7D"))
        assertTrue(after.contains("phase >= 0.0D && phase <= 1.0D"))
        assertFalse(after.contains("calculateIntercept"))
        assertFalse(after.contains(".rayTrace("))
    }
    @Test fun borrowedGeometryAndEscapingHitAndSideStayUnchanged() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeBoxRayHitPass(source,target,null)
        for(body in listOf(
            "boolean f(AxisAlignedBB q){"+hit+"return r!=null;}",
            "Object f(){"+box+hit+"return r;}",
            "double f(){"+box+hit+"return r==null?0:r.hitVec.x;}",
            "String f(){"+box+hit+"return r==null?\"\":r.sideHit.name();}",
            "boolean f(){"+box+hit+"return r==r;}",
            "boolean f(){"+box+"q=new AxisAlignedBB(0,0,0,1,1,1);"+hit+"return r!=null;}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty(),body)
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun wrongAndUnconfiguredPinsCannotWrite() {
        val (f,raw)=write("boolean f(){"+box+hit+"return r!=null;}")
        assertTrue(Forge1122NativeBoxRayHitPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeBoxRayHitPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}

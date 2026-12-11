package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165BoxOverlapTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.boxOverlap."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165BoxOverlapPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165BoxOverlapPass.profile,old,target,"").joinToString("\n"))
        return Forge1165BoxOverlapPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.math.AxisAlignedBB; import net.minecraft.util.math.vector.Vector3d; class W { "+code+" }")
        return f
    }

    @Test fun preservesRawDescendingArgumentsWithoutSorting() {
        val f=source("boolean f(double a,double b){AxisAlignedBB box=new AxisAlignedBB(0,0,0,1,1,1); return box.intersects(a,.5,.5,b,.5,.5);}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.world.phys.AABB box=new net.minecraft.world.phys.AABB(0,0,0,1,1,1); return box.intersects(a,.5,.5,b,.5,.5);" in Files.readString(f))
    }

    @Test fun pointsAndBoxRemainDifferentNativeOverloads() {
        val f=source("boolean f(){AxisAlignedBB b=new AxisAlignedBB(0,0,0,1,1,1); Vector3d p=new Vector3d(1,.5,.5); return b.intersects(p,new Vector3d(0,.5,.5)) && b.intersects(new AxisAlignedBB(1,.5,.5,0,.5,.5));}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        val out=Files.readString(f)
        assertTrue("b.intersects(p,new net.minecraft.world.phys.Vec3(" in out)
        assertTrue("b.intersects(new net.minecraft.world.phys.AABB(" in out)
    }

    @Test fun openAndNullDoNotWrite() {
        val f=source("boolean f(AxisAlignedBB x){return new AxisAlignedBB(0,0,0,1,1,1).intersects(x) || x.intersects((AxisAlignedBB)null);}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("boolean f(){return new AxisAlignedBB(0,0,0,1,1,1).intersects(new AxisAlignedBB(0,0,0,1,1,1));}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}

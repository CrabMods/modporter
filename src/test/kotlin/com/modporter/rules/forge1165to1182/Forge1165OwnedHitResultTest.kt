package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedHitResultTest {
    @TempDir lateinit var root:Path
    private val fields="""
        import net.minecraft.util.math.BlockRayTraceResult;
        import net.minecraft.util.math.RayTraceResult;
        import net.minecraft.util.math.BlockPos;
        import net.minecraft.util.math.vector.Vector3d;
        import net.minecraft.util.Direction;
    """.trimIndent()
    private val arguments="new Vector3d(-0.0,2.0,3.0),Direction.NORTH,new BlockPos(4,5,6)"
    private fun sdk(role:String):String {
        val x=System.getProperty("modporter.ownedHitResult."+role)
        assumeTrue(x!=null,"Provide stock named SDK for $role")
        return requireNotNull(x)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedHitResultPass {
        val p=root.resolve("route-inputs")
        Files.writeString(p,listOf(Forge1165OwnedHitResultPass.profile,old,target,"").joinToString("\n"))
        return Forge1165OwnedHitResultPass(p)
    }
    private fun source(s:String):Path {
        val p=root.resolve("src/main/java/W.java");Files.createDirectories(p.parent)
        return Files.writeString(p,fields+"\nclass W { "+s+" }")
    }
    @Test fun nativeMissRetainsItsTypeAfterDirectionCopy() {
        val f=source("boolean f(){return BlockRayTraceResult.createMiss($arguments).withFace(Direction.UP).getType()==RayTraceResult.Type.MISS;}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("net.minecraft.world.phys.BlockHitResult.miss(" in after && "net.minecraft.world.phys.HitResult.Type.MISS" in after)
    }
    @Test fun exactOfficialVectorFieldPreservesRawBits() {
        val f=source("double f(){return new BlockRayTraceResult($arguments,true).getLocation().x;}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue(".getLocation().x" in Files.readString(f) && "net.minecraft.world.phys.Vec3(-0.0" in Files.readString(f))
    }
    @Test fun oldMetadataIsNotSilentlyLost() {
        val f=source("Object f(){return new BlockRayTraceResult($arguments,true).hitInfo;}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun openResultsAndWrongSdkCannotBeProjected() {
        val f=source("boolean f(BlockRayTraceResult h){return h.isInside();}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}

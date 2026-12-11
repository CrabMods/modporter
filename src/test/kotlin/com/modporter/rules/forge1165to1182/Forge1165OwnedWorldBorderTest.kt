package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedWorldBorderTest {
    @TempDir lateinit var root:Path
    private val body="""String f(){
        WorldBorder b=new WorldBorder();
        b.setCenter(3.5,-4.5);
        b.setSize(256);
        b.setTransition(129.0);
        return b.getSize()+":"+b.getDiameter()+":"+b.minX()+":"+b.contains(new BlockPos(0,384,0));
    }"""
    private fun sdk(role:String):String {
        val value=System.getProperty("modporter.ownedWorldBorder."+role)
        assumeTrue(value!=null,"Provide real pinned SDK role $role")
        return requireNotNull(value)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedWorldBorderPass {
        val f=root.resolve("route-inputs")
        Files.writeString(f,listOf(Forge1165OwnedWorldBorderPass.profile,old,target,"").joinToString("\n"))
        return Forge1165OwnedWorldBorderPass(f)
    }
    private fun source(s:String=body):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.world.border.WorldBorder; import net.minecraft.util.math.BlockPos; class W { "+s+" }")
    }
    @Test fun oldIdenticalNamesDoNotMergeCapAndDiameterRoles() {
        val f=source();val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("b.setAbsoluteMaxSize(256)" in after && "b.setSize(129.0)" in after)
        assertTrue("b.getAbsoluteMaxSize()" in after && "b.getSize()" in after)
    }
    @Test fun officialOldNamesAreVerifiedByDescriptor() {
        val f=source(body.replace("b.setSize(256)","b.setAbsoluteMaxSize(256)").replace("b.setTransition","b.setSize")
            .replace("b.getSize()","b.getAbsoluteMaxSize()").replace("b.getDiameter()","b.getSize()")
            .replace("b.minX()","b.getMinX()").replace("b.contains(","b.isWithinBounds("))
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.world.level.border.WorldBorder" in Files.readString(f))
    }
    @Test fun clippedAndSwappedAuthorityAreNeverWritten() {
        val f=source(body.replace("3.5,-4.5","258.5,-4.5"))
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun borrowedLifecycleStaysHeld() {
        val f=source(body.replace("f()","f(WorldBorder b)").replace("WorldBorder b=new WorldBorder();",""))
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}

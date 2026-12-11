package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165PackedPositionBufferTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.packedPositionBuffer."+role)
        assumeTrue(path!=null,"Provide exact SDK role $role")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target"),netty:String=sdk("oldNetty")):Forge1165OwnedPacketPass {
        val m=root.resolve("route-inputs")
        Files.writeString(m,listOf(Forge1165OwnedPacketPass.positionProfile,old,target,netty,sdk("targetNetty"),"").joinToString("\n"))
        return Forge1165OwnedPacketPass(m,position=true)
    }
    private fun source(s:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.network.PacketBuffer; import net.minecraft.util.math.BlockPos; import io.netty.buffer.Unpooled; class W { "+s+" }")
    }
    private val body="""int f(int x,int y,int z){PacketBuffer buf=new PacketBuffer(Unpooled.buffer());
        try {buf.writeBlockPos(new BlockPos(x,y,z));BlockPos v=buf.readBlockPos();return v.getX()+v.getY()+v.getZ();}
        finally {buf.release();}}"""
    @Test fun codecAndReleaseRebindWithoutReplacingPacking() {
        val f=source(body);val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("buf.writeBlockPos(new net.minecraft.core.BlockPos(x,y,z))" in after)
        assertTrue("net.minecraft.core.BlockPos v=buf.readBlockPos()" in after && "finally {buf.release();}" in after)
    }
    @Test fun officialLegacyStockCoordinatesRebind() {
        val f=source(body)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.core.BlockPos v=buf.readBlockPos()" in Files.readString(f))
    }
    @Test fun noPublicBlockPosEscape() {
        val f=source(body.replace("int f(","BlockPos f(").replace("v.getX()+v.getY()+v.getZ()","v"))
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun wrongSdkOrNettyRolesCannotWrite() {
        val f=source(body);val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertTrue(pass(netty=sdk("targetNetty")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}

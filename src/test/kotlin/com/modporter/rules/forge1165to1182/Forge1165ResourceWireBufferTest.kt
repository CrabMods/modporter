package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ResourceWireBufferTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.resourceWireBuffer."+role)
        assumeTrue(path!=null,"Provide exact SDK role $role")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target"),netty:String=sdk("oldNetty")):Forge1165OwnedPacketPass {
        val m=root.resolve("route-inputs")
        Files.writeString(m,listOf(Forge1165OwnedPacketPass.resourceProfile,old,target,netty,sdk("targetNetty"),"").joinToString("\n"))
        return Forge1165OwnedPacketPass(m,resource=true)
    }
    private fun source(s:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.network.PacketBuffer; import net.minecraft.util.ResourceLocation; import io.netty.buffer.Unpooled; class W { "+s+" }")
    }
    private val body="""String f(){PacketBuffer buf=new PacketBuffer(Unpooled.buffer());
        try {buf.writeResourceLocation(new ResourceLocation("mod:x"));ResourceLocation v=buf.readResourceLocation();return v.toString();}
        finally {buf.release();}}"""
    @Test fun codecAndReleaseRebindWithoutReplacingFormat() {
        val f=source(body);val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("buf.writeResourceLocation(new net.minecraft.resources.ResourceLocation(\"mod:x\"))" in after)
        assertTrue("net.minecraft.resources.ResourceLocation v=buf.readResourceLocation()" in after && "finally {buf.release();}" in after)
    }
    @Test fun officialLegacyNativeIdRebind() {
        val f=source(body)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.resources.ResourceLocation v=buf.readResourceLocation()" in Files.readString(f))
    }
    @Test fun noPublicResourceLocationEscape() {
        val f=source(body.replace("String f(","ResourceLocation f(").replace("v.toString()","v"))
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

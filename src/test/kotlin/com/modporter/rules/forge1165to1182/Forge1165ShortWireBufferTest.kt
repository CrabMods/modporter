package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ShortWireBufferTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.shortWireBuffer."+role)
        assumeTrue(path!=null,"Provide exact SDK role $role")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target"),netty:String=sdk("oldNetty")):Forge1165OwnedPacketPass {
        val m=root.resolve("route-inputs")
        Files.writeString(m,listOf(Forge1165OwnedPacketPass.shortProfile,old,target,netty,sdk("targetNetty"),"").joinToString("\n"))
        return Forge1165OwnedPacketPass(m,shorts=true)
    }
    private fun source(s:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.network.PacketBuffer; import io.netty.buffer.Unpooled; class W { "+s+" }")
    }
    private val body="""int f(int x){PacketBuffer buf=new PacketBuffer(Unpooled.buffer());
        try {buf.writeShort(x);buf.writeShort(x);short signed=buf.readShort();int unsigned=buf.readUnsignedShort();return signed+unsigned;}
        finally {buf.release();}}"""
    @Test fun signedAndUnsignedReadsRemainDistinct() {
        val f=source(body);val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("short signed=buf.readShort();int unsigned=buf.readUnsignedShort();" in after)
        assertTrue("finally {buf.release();}" in after)
    }
    @Test fun officialSourceKeepsTheOriginalWireWidth() {
        val f=source(body)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("buf.writeShort(x);buf.writeShort(x);" in Files.readString(f))
    }
    @Test fun otherEndianAndRawDelegateEscapeStayReadOnly() {
        val f=source(body.replace("buf.writeShort(x);buf.writeShort(x);",
            "io.netty.buffer.ByteBuf raw=buf.writeShort(x);buf.writeShortLE(x);"))
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun wrongPhysicalRolesCannotWrite() {
        val f=source(body);val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertTrue(pass(netty=sdk("targetNetty")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}

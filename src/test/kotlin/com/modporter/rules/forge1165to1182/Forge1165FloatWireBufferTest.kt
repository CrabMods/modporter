package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165FloatWireBufferTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.floatWireBuffer."+role)
        assumeTrue(path!=null,"Provide exact SDK role $role")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target"),netty:String=sdk("oldNetty")):Forge1165OwnedPacketPass {
        val m=root.resolve("route-inputs")
        Files.writeString(m,listOf(Forge1165OwnedPacketPass.floatProfile,old,target,netty,sdk("targetNetty"),"").joinToString("\n"))
        return Forge1165OwnedPacketPass(m,floats=true)
    }
    private fun source(s:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.network.PacketBuffer; import io.netty.buffer.Unpooled; class W { "+s+" }")
    }
    private val body="""float f(float x){PacketBuffer buf=new PacketBuffer(Unpooled.buffer());
        try {buf.writeFloat(x);buf.writeFloat(x);float first=buf.readFloat();float second=buf.readFloat();return first+second;}
        finally {buf.release();}}"""
    @Test fun orderedPrimitiveReadsArePreserved() {
        val f=source(body);val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("float first=buf.readFloat();float second=buf.readFloat();" in after)
        assertTrue("finally {buf.release();}" in after)
    }
    @Test fun officialSourceKeepsTheOriginalWireWidth() {
        val f=source(body)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("buf.writeFloat(x);buf.writeFloat(x);" in Files.readString(f))
    }
    @Test fun otherEndianAndRawDelegateEscapeStayReadOnly() {
        val f=source(body.replace("buf.writeFloat(x);buf.writeFloat(x);",
            "io.netty.buffer.ByteBuf raw=buf.writeFloat(x);buf.writeFloatLE(x);"))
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

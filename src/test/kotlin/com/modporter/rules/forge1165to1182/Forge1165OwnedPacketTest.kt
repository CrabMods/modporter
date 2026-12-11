package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedPacketTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.ownedPacket."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target"), oldNetty:String=sdk("oldNetty"), targetNetty:String=sdk("targetNetty")):Forge1165OwnedPacketPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165OwnedPacketPass.profile,old,target,oldNetty,targetNetty,"").joinToString("\n"))
        return Forge1165OwnedPacketPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.network.PacketBuffer; import io.netty.buffer.Unpooled; import java.util.UUID; class W { "+code+" }")
        return f
    }

    @Test fun preservesMatchedVarIntAndUuidPlusFinally() {
        val f=source("""int f(int v){PacketBuffer p=new PacketBuffer(Unpooled.buffer(32));
            try{p.writeVarInt(v);p.writeUniqueId(new UUID(1L,2L));int a=p.readVarInt();UUID b=p.readUniqueId();return a+b.hashCode();}
            finally{p.release();}}""")
        val before=Files.readString(f)
        val pass=pass()
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("new net.minecraft.network.FriendlyByteBuf(Unpooled.buffer(32))" in after)
        assertTrue("p.writeUUID" in after && "p.readUUID" in after && "finally{p.release();}" in after)
    }

    @Test fun officialOriginUsesTheSameOrderedCodecWithoutGuessingLayout() {
        val f=source("""UUID f(){PacketBuffer p=new PacketBuffer(Unpooled.buffer());
            try{p.writeUUID(new UUID(1L,2L));UUID a=p.readUUID();return a;}finally{p.release();}}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("p.writeUUID(new UUID(1L,2L));UUID a=p.readUUID();" in Files.readString(f))
    }

    @Test fun noWritesIfBufferEscapesOrReadOrderDiffers() {
        val f=source("""Object f(){PacketBuffer p=new PacketBuffer(Unpooled.buffer());
            try{p.writeVarInt(1);p.writeUniqueId(new UUID(0L,0L));UUID a=p.readUniqueId();return p;}finally{p.release();}}""")
        val before=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun swappedNettyRolesRefuse() {
        val f=source("""int f(){PacketBuffer p=new PacketBuffer(Unpooled.buffer());
            try{p.writeVarInt(1);int i=p.readVarInt();return i;}finally{p.release();}}""")
        val before=Files.readString(f)
        val r=pass(oldNetty=sdk("targetNetty"),targetNetty=sdk("oldNetty")).apply(root)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}

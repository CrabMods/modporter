package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedVelocityPacketPassTest {
    @TempDir lateinit var temp: Path

    @Test fun directStockSendChangesOnlyThePacketAndConnectionNames() {
        val old = java("void emit(EntityPlayerMP to, Entity moving){to.playerNetServerHandler.sendPacket(new S12PacketEntityVelocity(moving));}")
        val (root,file) = source("direct",old)
        val pass = pass("direct")
        assertEquals(3,pass.analyze(root).acceptedMatches.size)
        assertEquals(old,Files.readString(file))
        assertEquals(3,pass.apply(root).acceptedMatches.size)
        assertEquals(old.replace("playerNetServerHandler","connection")
            .replace("S12PacketEntityVelocity","SPacketEntityVelocity"),Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun escapedOrAuthorConsumedPacketsRemainUnchanged() {
        for ((i,body) in listOf(
            "Object emit(Entity moving){return new S12PacketEntityVelocity(moving);}",
            "void sendPacket(Object packet){} void emit(Entity moving){this.sendPacket(new S12PacketEntityVelocity(moving));}"
        ).withIndex()) {
            val old=java(body)
            val (root,file)=source("held-$i",old)
            val result=pass("held-$i").apply(root)
            assertEquals(0,result.changeCount)
            assertTrue(result.refusals.isNotEmpty())
            assertEquals(old,Files.readString(file))
        }
    }

    private fun java(body:String) = """
        import net.minecraft.network.play.server.S12PacketEntityVelocity;
        import net.minecraft.entity.Entity;
        import net.minecraft.entity.player.EntityPlayerMP;
        class Use { $body }
    """.trimIndent()

    private fun source(name:String,text:String):Pair<Path,Path> {
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/Use.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return root to file
    }

    private fun pass(name:String):ForgeTypedVelocityPacketPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val profile=temp.resolve("$name.profile")
        Files.writeString(profile,"${ForgeTypedVelocityPacketPass.profile}\n$old\n$target\n")
        return ForgeTypedVelocityPacketPass(profile)
    }
}

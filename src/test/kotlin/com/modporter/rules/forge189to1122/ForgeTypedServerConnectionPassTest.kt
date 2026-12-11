package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedServerConnectionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesReceiverAndAuthoredHomonymInRead() {
        val (p, root) = setup()
        val before = """
            package amber;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.network.NetHandlerPlayServer;
            final class Proof {
                static class Own { NetHandlerPlayServer playerNetServerHandler; }
                static EntityPlayerMP keep(EntityPlayerMP p) { return p; }
                static NetHandlerPlayServer read(EntityPlayerMP p) { return keep(p).playerNetServerHandler; }
                static NetHandlerPlayServer unrelated(Own p) { return p.playerNetServerHandler; }
            }
        """.trimIndent()
        val unit=source(root,"amber",before)
        val result=p.apply(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.acceptedMatches.size)
        assertEquals(before.replace("keep(p).playerNetServerHandler","keep(p).connection"),Files.readString(unit))
    }

    @Test fun preservesWriteAndAssignmentValue() {
        val (p, root) = setup()
        val before = """
            package cedar;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.network.NetHandlerPlayServer;
            final class Proof {
                static NetHandlerPlayServer write(EntityPlayerMP p, NetHandlerPlayServer next) {
                    return p.playerNetServerHandler = next;
                }
            }
        """.trimIndent()
        val unit=source(root,"cedar",before)
        val result=p.apply(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.acceptedMatches.size)
        assertEquals(before.replace("p.playerNetServerHandler","p.connection"),Files.readString(unit))
    }

    @Test fun refusesAuthoredStockOwnerAndAnUnportedPacketGraph() {
        val (p, root) = setup()
        val shadow = """
            package net.minecraft.entity.player;
            import net.minecraft.network.NetHandlerPlayServer;
            final class EntityPlayerMP { NetHandlerPlayServer playerNetServerHandler; }
            final class Proof { Object read(EntityPlayerMP p){return p.playerNetServerHandler;} }
        """.trimIndent()
        val first=source(root,"held",shadow)
        val a=p.apply(root)
        assertTrue(a.errors.any { "Authored stock namespace" in it },a.toString())
        assertEquals(0,a.changeCount)
        assertEquals(shadow,Files.readString(first))
        val unresolved = """
            package held;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.network.play.server.S1FPacketSetExperience;
            final class Proof {
                Object read(EntityPlayerMP p) {
                    return p.playerNetServerHandler == null ? new S1FPacketSetExperience(0.5F,42,5) : p.playerNetServerHandler;
                }
            }
        """.trimIndent()
        Files.writeString(first,unresolved)
        val b=p.apply(root)
        assertEquals(0,b.changeCount)
        assertTrue(b.errors.any { "target javac attribution rejected" in it },b.toString())
        assertEquals(unresolved,Files.readString(first))
    }

    private fun setup(): Pair<ForgeTypedServerConnectionPass,Path> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact named server SDKs not configured")
        val file=temp.resolve("selector")
        Files.writeString(file,"${ForgeTypedServerConnectionPass.profile}\n$old\n$target\n")
        return ForgeTypedServerConnectionPass(file) to temp.resolve("project").toAbsolutePath()
    }
    private fun source(root:Path,pkg:String,text:String)=root.resolve("src/main/java/$pkg/Proof.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
}

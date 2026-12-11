package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedEntityVelocityPassTest {
    @TempDir lateinit var temp: Path

    @Test fun portsImportedNativeEntityConstructorAndConnectionTogether() {
        val (p,r)=fixture()
        val before="""
            package alpha;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.network.play.server.S12PacketEntityVelocity;
            final class Case {
                static void sync(EntityPlayerMP p, Entity e) {
                    p.playerNetServerHandler.sendPacket(new S12PacketEntityVelocity(e));
                }
            }
        """.trimIndent()
        val unit=source(r,before)
        val result=p.apply(r)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(3,result.acceptedMatches.size)
        assertEquals(before.replace("S12PacketEntityVelocity","SPacketEntityVelocity")
            .replace("p.playerNetServerHandler","p.connection"),Files.readString(unit))
    }

    @Test fun exactFullyQualifiedConstructorDoesNotChangeAnAuthorHomonym() {
        val (p,r)=fixture()
        val before="""
            package beta;
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.player.EntityPlayerMP;
            final class Case {
                static class S12PacketEntityVelocity { S12PacketEntityVelocity(Entity value) {} }
                static Object own(Entity e) {return new S12PacketEntityVelocity(e);}
                static void sync(EntityPlayerMP p, Entity e) {
                    p.playerNetServerHandler.sendPacket(new net.minecraft.network.play.server.S12PacketEntityVelocity(e));
                }
            }
        """.trimIndent()
        val unit=source(r,before)
        val result=p.apply(r)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(2,result.acceptedMatches.size)
        assertEquals(before.replace("net.minecraft.network.play.server.S12PacketEntityVelocity",
            "net.minecraft.network.play.server.SPacketEntityVelocity").replace("p.playerNetServerHandler","p.connection"),
            Files.readString(unit))
    }

    @Test fun refusesEscapesAndOtherStockConstructorsWithoutTouchingSource() {
        val (p,r)=fixture()
        val header="package negative; import net.minecraft.entity.Entity; " +
            "import net.minecraft.entity.player.EntityPlayerMP; " +
            "import net.minecraft.network.play.server.S12PacketEntityVelocity; final class Case {"
        for ((body,reason) in listOf(
            "Object read(Entity e){return new S12PacketEntityVelocity(e);}" to "sole direct argument",
            "void direct(EntityPlayerMP p){p.playerNetServerHandler.sendPacket(new S12PacketEntityVelocity(7,1D,2D,3D));}" to "Only the public stock"
        )) {
            val before=header+body+"}"
            val unit=source(r,before)
            val result=p.apply(r)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.any { reason in it.reason },result.toString())
            assertEquals(before,Files.readString(unit))
        }
    }

    private fun source(root:Path,text:String):Path=root.resolve("src/main/java/Case.java").also{
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
    private fun fixture():Pair<ForgeTypedEntityVelocityPass,Path>{
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old and target server SDKs not configured")
        val sel=temp.resolve("profile")
        Files.writeString(sel,"${ForgeTypedEntityVelocityPass.profile}\n$old\n$target\n")
        return ForgeTypedEntityVelocityPass(sel) to temp.resolve("project").toAbsolutePath()
    }
}

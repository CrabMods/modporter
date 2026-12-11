package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedExperienceSyncPassTest {
    @TempDir lateinit var temp: Path

    @Test fun stagedImportConstructionAndConnectionCloseTogether() {
        val (p,r)=setup()
        val before="""
            package first;
            import net.minecraft.entity.player.EntityPlayerMP;
            import net.minecraft.network.play.server.S1FPacketSetExperience;
            class Sample {
                static void send(EntityPlayerMP p,float f,int t,int l) {
                    p.playerNetServerHandler.sendPacket(new S1FPacketSetExperience(f,t,l));
                }
            }
        """.trimIndent()
        val source=write(r,"first",before)
        val result=p.apply(r)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(3,result.acceptedMatches.size)
        assertEquals(before.replace("S1FPacketSetExperience","SPacketSetExperience")
            .replace("p.playerNetServerHandler","p.connection"),Files.readString(source))
        assertEquals(0,p.apply(r).changeCount)
    }

    @Test fun qualifiedConstructionIsIndependentOfAnAuthorHomonym() {
        val (p,r)=setup()
        val before="""
            package second;
            import net.minecraft.entity.player.EntityPlayerMP;
            final class Sample {
                static class S1FPacketSetExperience {}
                Object own(){return new S1FPacketSetExperience();}
                void nativePacket(EntityPlayerMP p) {
                    p.playerNetServerHandler.sendPacket(new net.minecraft.network.play.server.S1FPacketSetExperience(0.125F,999,12));
                }
            }
        """.trimIndent()
        val source=write(r,"second",before)
        val result=p.apply(r)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(2,result.acceptedMatches.size)
        assertEquals(before.replace("net.minecraft.network.play.server.S1FPacketSetExperience",
            "net.minecraft.network.play.server.SPacketSetExperience")
            .replace("p.playerNetServerHandler", "p.connection"),Files.readString(source))
    }

    @Test fun holdsOtherConstructorsEscapedObjectsAndAuthorOverloadsBeforeWriting() {
        val (p,r)=setup()
        val header="package third; import net.minecraft.network.play.server.S1FPacketSetExperience; " +
            "import net.minecraft.entity.player.EntityPlayerMP; final class Sample {"
        for ((case, reason) in listOf(
            "Object make(){return new S1FPacketSetExperience();}" to "Only the public stock",
            "S1FPacketSetExperience field; void make(EntityPlayerMP p){p.playerNetServerHandler.sendPacket(new S1FPacketSetExperience(0F,0,0));}" to "Non-construction",
            "Object escape(){return new S1FPacketSetExperience(0F,0,0);}" to "sole direct argument",
            "static class SPacketSetExperience {} Object accept(Object x){return x;} Object accept(SPacketSetExperience x){return null;} Object bypass(){return accept(new S1FPacketSetExperience(0F,0,0));}" to "sole direct argument",
            "void make(EntityPlayerMP p){p.playerNetServerHandler.sendPacket(pass(new S1FPacketSetExperience(0F,0,0)));} " +
                "net.minecraft.network.Packet<?> pass(net.minecraft.network.Packet<?> p){return p;}" to "sole direct argument"
        )) {
            val before=header+case+"}"
            val source=write(r,"third",before)
            val result=p.apply(r)
            val diagnostics=(result.errors+result.refusals.map{it.reason}).joinToString()
            assertTrue(reason in diagnostics,result.toString())
            assertEquals(0,result.changeCount)
            assertEquals(before,Files.readString(source))
        }
    }

    private fun setup(): Pair<ForgeTypedExperienceSyncPass,Path> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old and target server SDKs not configured")
        val profile=temp.resolve("selection")
        Files.writeString(profile,"${ForgeTypedExperienceSyncPass.profile}\n$old\n$target\n")
        return ForgeTypedExperienceSyncPass(profile) to temp.resolve("project").toAbsolutePath()
    }

    private fun write(root:Path,pkg:String,text:String):Path=root.resolve("src/main/java/$pkg/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
}

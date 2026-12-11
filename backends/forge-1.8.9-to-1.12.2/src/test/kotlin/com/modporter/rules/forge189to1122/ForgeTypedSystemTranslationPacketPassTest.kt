package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedSystemTranslationPacketPassTest {
    @TempDir lateinit var temp: Path

    @Test fun leavesOneNativeStyledTranslationMessageInTheSameSourceOrder() {
        val pass = pass()
        val text = program("""
            ChatComponentTranslation c = new ChatComponentTranslation("example.key", amount);
            c.getChatStyle().setColor(EnumChatFormatting.RED);
            player.playerNetServerHandler.sendPacket(new S02PacketChat(c));
        """.trimIndent())
        val root = temp.resolve("styled")
        val source = put(root,text)
        assertEquals(9,pass.analyze(root).acceptedMatches.size)
        assertEquals(text,Files.readString(source))
        assertEquals(9,pass.apply(root).acceptedMatches.size)
        val expected = text.replace("util.ChatComponentTranslation","util.text.TextComponentTranslation")
            .replace("util.EnumChatFormatting","util.text.TextFormatting")
            .replace("ChatComponentTranslation","TextComponentTranslation").replace("EnumChatFormatting","TextFormatting")
            .replace("getChatStyle","getStyle").replace("S02PacketChat","SPacketChat")
            .replace("playerNetServerHandler","connection")
        assertEquals(expected,Files.readString(source))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun refusesExplicitChannelsAndObservedComponentsWithoutEditing() {
        val pass = pass()
        val decl = "ChatComponentTranslation c = new ChatComponentTranslation(\"example.key\",amount);"
        val send = "player.playerNetServerHandler.sendPacket(new S02PacketChat(c));"
        val unsafe = listOf(
            "$decl player.playerNetServerHandler.sendPacket(new S02PacketChat(c,channel));",
            "$decl c.getChatStyle().setColor(EnumChatFormatting.AQUA); $send",
            "$decl Object observer = c; $send",
            "$decl Runnable observer = () -> { $send };",
            "$decl Object observer = new Object() { { $send } };",
            "ChatComponentTranslation c = new ChatComponentTranslation(\"example.key\",(long)amount); $send",
            "ChatComponentTranslation c = new ChatComponentTranslation(dynamic,amount); $send",
            "$decl Object packet = new S02PacketChat(c);",
            "$decl c.getChatStyle().setColor(EnumChatFormatting.RED); c.getChatStyle().setColor(EnumChatFormatting.WHITE); $send"
        )
        for ((i,body) in unsafe.withIndex()) {
            val root = temp.resolve("held-$i")
            val text = program(body)
            val source = put(root,text)
            val result = pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.isNotEmpty(),result.toString())
            assertEquals(text,Files.readString(source))
        }
    }

    @Test fun foreignTypeWithTheSameSimpleNameIsNotAStockPacket() {
        val pass = pass()
        val unrelated = "final class Example { static class S02PacketChat {} Object r(){return new S02PacketChat();} }"
        val root = temp.resolve("unrelated")
        val source = put(root,unrelated)
        assertEquals(0,pass.apply(root).changeCount)
        assertEquals(unrelated,Files.readString(source))
    }

    private fun pass(): ForgeTypedSystemTranslationPacketPass {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"the exact Forge compiler authorities are required")
        val selector = temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedSystemTranslationPacketPass.profile}\n$old\n$target\n")
        return ForgeTypedSystemTranslationPacketPass(selector)
    }

    private fun put(dir: Path,text: String) = dir.resolve("src/main/java/Example.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun program(body: String) = """
        import net.minecraft.network.play.server.S02PacketChat;
        import net.minecraft.util.ChatComponentTranslation;
        import net.minecraft.util.EnumChatFormatting;
        import net.minecraft.entity.player.EntityPlayerMP;
        final class Example {
            void send(EntityPlayerMP player, int amount, byte channel, String dynamic) {
                $body
            }
        }
    """.trimIndent()
}

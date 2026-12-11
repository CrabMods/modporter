package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedBlockUpdatePacketPassTest {
    @TempDir lateinit var temp: Path

    @Test fun closedLocalFeedsOnlyTheTwoNativeUpdates() {
        val pass = pass()
        val text = program("""
            BlockPos pos = new BlockPos(x,64,-x);
            player.playerNetServerHandler.sendPacket(new S23PacketBlockChange(world,pos));
            player.playerNetServerHandler.sendPacket(new S23PacketBlockChange(world,pos.offset(face)));
        """.trimIndent())
        val root = temp.resolve("local")
        val file = source(root,text)
        assertEquals(8,pass.analyze(root).acceptedMatches.size)
        assertEquals(text,Files.readString(file))
        assertEquals(8,pass.apply(root).acceptedMatches.size)
        val expected = text.replace("net.minecraft.util.BlockPos","net.minecraft.util.math.BlockPos")
            .replace("S23PacketBlockChange","SPacketBlockChange").replace("playerNetServerHandler","connection")
        assertEquals(expected,Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun noPublicPositionOrPacketEscapeAndNoCoordinateWidening() {
        val pass = pass()
        val send = "player.playerNetServerHandler.sendPacket(new S23PacketBlockChange(world,pos));"
        val cases = listOf(
            "BlockPos pos = new BlockPos(x,64,-x); Object visible = pos; $send",
            "BlockPos pos = new BlockPos(x,64,-x); pos = new BlockPos(x,65,-x); $send",
            "BlockPos pos = new BlockPos((double)x,64,-x); $send",
            "BlockPos pos = new BlockPos(x,64,-x); Object packet = new S23PacketBlockChange(world,pos);",
            "BlockPos pos = new BlockPos(x,64,-x); java.util.function.Consumer<S23PacketBlockChange> custom = q -> {}; custom.accept(new S23PacketBlockChange(world,pos));",
            "BlockPos pos = new BlockPos(x,64,-x); Runnable captured = () -> { $send };",
            "BlockPos pos = new BlockPos(x,64,-x); Object capture = new Object() { { $send } };"
        )
        for ((i,body) in cases.withIndex()) {
            val root = temp.resolve("unsupported-$i")
            val text = program(body)
            val file = source(root,text)
            val result = pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.isNotEmpty(),result.toString())
            assertEquals(text,Files.readString(file))
        }
    }

    @Test fun doesNotEditTheForeignPacketClass() {
        val pass = pass()
        val text = """
            package example;
            final class Host {
                static final class S23PacketBlockChange {}
                Object read() { return new S23PacketBlockChange(); }
            }
        """.trimIndent()
        val root = temp.resolve("foreign")
        val file = source(root,text)
        assertEquals(0,pass.apply(root).changeCount)
        assertEquals(text,Files.readString(file))
    }

    private fun source(dir: Path,text: String) = dir.resolve("src/main/java/Host.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun pass(): ForgeTypedBlockUpdatePacketPass {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"the exact Forge compiler authorities are required")
        val selector = temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedBlockUpdatePacketPass.profile}\n$old\n$target\n")
        return ForgeTypedBlockUpdatePacketPass(selector)
    }

    private fun program(body: String) = """
        package example;
        import net.minecraft.util.BlockPos;
        import net.minecraft.util.EnumFacing;
        import net.minecraft.entity.player.EntityPlayerMP;
        import net.minecraft.network.play.server.S23PacketBlockChange;
        import net.minecraft.world.World;
        final class Host {
            void send(EntityPlayerMP player, World world, EnumFacing face, int x) {
                $body
            }
        }
    """.trimIndent()
}

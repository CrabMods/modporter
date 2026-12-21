package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122PacketItemWireGuardTest {
    @TempDir lateinit var root: Path
    @Test fun holdsBothLegacyOwnerShapesButOnlyTheirActualArityWithoutWrites() {
        val file=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(file.parent)
        val input="""
            import java.io.IOException;
            import io.netty.buffer.ByteBuf;
            import net.minecraft.item.ItemStack;
            import net.minecraft.network.PacketBuffer;
            import net.minecraftforge.fml.common.network.ByteBufUtils;
            class Carrier {
                void write(PacketBuffer buf, ItemStack item) { buf.writeItemStack(item); buf.writeInt(42); }
                ItemStack read(PacketBuffer buf) throws IOException { return buf.readItemStack(); }
                void helper(ByteBuf buf, ItemStack item) { ByteBufUtils.writeItemStack(buf,item); }
                ItemStack helperRead(ByteBuf buf) { return ByteBufUtils.readItemStack(buf); }
            }
        """.trimIndent()
        val guard=Forge1122PacketItemWireGuard()
        Files.writeString(file,input)
        assertEquals(4,guard.analyze(root).refusals.size)
        val held=guard.apply(root)
        assertEquals(4,held.refusals.size)
        assertTrue(held.changes.isEmpty())
        assertEquals(input,Files.readString(file))
        for(other in listOf(
            "class C { static class PacketBuffer { int readItemStack(){return 0;} } int x(PacketBuffer p){return p.readItemStack();} }",
            "class C { static class ByteBufUtils { static int readItemStack(Object p){return 0;} } int x(Object p){return ByteBufUtils.readItemStack(p);} }",
            "import net.minecraft.network.PacketBuffer; class C { void x(PacketBuffer p, net.minecraft.item.ItemStack q){p.writeItemStack(q,false);} }"
        )){
            Files.writeString(file,other)
            assertTrue(guard.apply(root).refusals.isEmpty())
            assertEquals(other,Files.readString(file))
        }
    }
}

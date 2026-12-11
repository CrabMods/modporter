package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativePackedPositionPassTest {
    @TempDir lateinit var tmp:Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativePackedPositionPass.TARGET_ENV)
    private fun pins()=assumeTrue(old!=null && target!=null &&
        System.getenv(Forge1122NativePackedPositionPass.OLD_NETTY)!=null &&
        System.getenv(Forge1122NativePackedPositionPass.NEW_NETTY)!=null)
    private val original="""
        package fixture;
        import io.netty.buffer.ByteBuf;
        import net.minecraft.network.PacketBuffer;
        import net.minecraft.util.math.BlockPos;
        public class Probe {
            public static void write(ByteBuf supplied,int x,int y,int z) {
                PacketBuffer packet=new PacketBuffer(supplied);
                packet.writeBlockPos(new BlockPos(x,y,z));
            }
            public static BlockPos read(ByteBuf supplied) {
                PacketBuffer packet=new PacketBuffer(supplied);
                return packet.readBlockPos();
            }
        }
    """.trimIndent()
    private fun put(root:Path,raw:String):Path {
        val p=root.resolve("src/main/java/fixture/Probe.java")
        Files.createDirectories(p.parent);Files.writeString(p,raw);return p
    }
    @Test fun `fresh packet position projections preserve class signatures and layout`() {
        pins()
        val p=put(tmp,original)
        val pass=Forge1122NativePackedPositionPass(old,target,null)
        assertEquals(1,pass.analyze(tmp).changes.size)
        assertEquals(original,Files.readString(p))
        assertEquals(1,pass.apply(tmp).changes.size)
        val text=Files.readString(p)
        assertTrue("writeBlockPos(" !in text && "readBlockPos(" !in text)
        assertTrue("getY() & 0xfffL) << 26" in text)
        assertTrue("packet.readLong()" in text && "__modporterPackedWord << 26 >> 52" in text)
        assertTrue("public static BlockPos read(ByteBuf supplied)" in text)
    }
    @Test fun `buffer escape and fluent receiver and virtual position remain unmodified`() {
        pins()
        val pass=Forge1122NativePackedPositionPass(old,target,null)
        val variants=listOf(
            original.replace("packet.writeBlockPos","Object alias=packet; packet.writeBlockPos"),
            original.replace("new BlockPos(x,y,z));","new BlockPos(x,y,z)).writeByte(1);"),
            original.replace("new BlockPos(x,y,z));","new BlockPos(x,y,z){});"),
            original.replace("return packet.readBlockPos();","BlockPos result=packet.readBlockPos(); return result;"),
            original.replace("packet.writeBlockPos", "packet.writeLong(1); packet.writeBlockPos")
        )
        variants.forEachIndexed { i, raw ->
            val dir=tmp.resolve("case"+i);val p=put(dir,raw)
            assertTrue(pass.apply(dir).changes.isEmpty())
            assertEquals(raw,Files.readString(p))
        }
    }
    @Test fun `wrong exact target and default profile make no writes`() {
        pins()
        val p=put(tmp,original)
        assertTrue(Forge1122NativePackedPositionPass(old,old,null).apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativePackedPositionPass(old,null,null).apply(tmp).changes.isEmpty())
        assertEquals(original,Files.readString(p))
    }
}

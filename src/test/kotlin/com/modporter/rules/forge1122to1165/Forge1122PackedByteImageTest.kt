package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122PackedByteImageTest {
    @TempDir lateinit var root: Path
    private val base get() = root.resolve("src/main/java/other")
    private val key get() = root.resolve("src/main/resources/assets/other/lang/en_us.lang")
    private val target get() = key.resolveSibling("en_us.json")
    private val header = """
        package other;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.network.PacketBuffer;
    """.trimIndent() + "\n"
    private val image = header + """
        import java.io.IOException;
        import java.io.DataInput;
        import java.io.DataOutput;
        public final class Payload {
            private byte[] payload;
            public Payload() { payload = new byte[1]; }
            public boolean hot(int index) { return (payload[index >> 3] & (1 << (index & 7))) != 0; }
            public void mark(int index) { payload[index >> 3] |= (1 << (index & 7)); }
            public void fromPacket(PacketBuffer src) { payload = src.readByteArray(); }
            public void toPacket(PacketBuffer dst) { dst.writeByteArray(payload); }
            public void toTag(NBTTagCompound save) { save.setByteArray("records", payload); }
            public void fromTag(NBTTagCompound load) { payload = load.getByteArray("records").clone(); }
            public void toStream(DataOutput dst) throws IOException {
                Width.send(dst, payload.length);
                dst.write(payload);
            }
            public void fromStream(DataInput src) throws IOException {
                int n = Width.receive(src);
                payload = new byte[n];
                src.readFully(payload);
            }
        }
    """.trimIndent()

    private val width = """
        package other;
        import java.io.*;
        public final class Width {
            public static int receive(DataInput src) throws IOException { return src.readInt(); }
            public static void send(DataOutput dst, int n) throws IOException { dst.writeInt(n); }
        }
    """.trimIndent()

    private fun put(name: String, body: String) = Files.writeString(base.resolve("$name.java"), body)
    private fun text(name: String) = Files.readString(base.resolve("$name.java"))
    private fun migrate(value: String) = value.replace("NBTTagCompound", "CompoundNBT")
        .replace("setByteArray", "putByteArray")
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass("integral-tag-frames"), Forge1122ProjectLanguagesPass("closed")
    ))

    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.slot=Slot\n")
        put("Width", width)
        put("Payload", image)
    }

    @Test fun preserveASeparateFixedWidthStreamAndIndependentNativePacket() {
        val scan = pass().analyze(root)
        assertTrue(scan.refusals.isEmpty(), scan.toString())
        assertEquals(image, text("Payload"))
        assertFalse(Files.exists(target))
        val port = pass().apply(root)
        assertTrue(port.refusals.isEmpty(), port.toString())
        assertEquals(scan.changes.size, port.changes.size)
        assertEquals(migrate(image), text("Payload"))
        assertEquals(width, text("Width"))
        assertTrue(Files.exists(target))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
    }

    private fun refuse(before: String, after: String) {
        val changed = image.replace(before, after)
        assertNotEquals(image, changed)
        put("Payload", changed)
        val port = pass().apply(root)
        assertTrue(port.refusals.isNotEmpty() && port.changes.isEmpty(), port.toString())
        assertEquals(changed, text("Payload"))
        assertEquals(width, text("Width"))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(target))
    }

    @Test fun borrowTheLiveWriteAndCloneOnlyTheRead() {
        refuse(".clone()", "")
        refuse("getByteArray(\"records\")", "getByteArray(\"other\")")
        refuse("\"records\", payload", "\"records\", payload.clone()")
        refuse("dst.writeByteArray(payload)", "dst.writeBytes(payload)")
        refuse("readByteArray()", "readByteArray(16)")
    }

    @Test fun retainTheExactStreamLengthAndFailurePath() {
        refuse("payload.length", "payload.length + 1")
        refuse("Width.send(dst, payload.length)", "dst.writeInt(payload.length)")
        refuse("Width.receive(src)", "src.readInt()")
        refuse("new byte[n]", "new byte[n+1]")
        refuse("src.readFully(payload)", "src.readFully(payload, 0, payload.length)")
        refuse("dst.write(payload)", "dst.write(payload.clone())")
    }

    @Test fun withholdOpenStorageAndUnknownConsumers() {
        refuse("private byte[]", "protected byte[]")
        refuse("public Payload()", "public byte[] expose() { return payload; } public Payload()")
        put("Payload", image)
        put("Call", "package other; public class Call { Payload target; }")
        val port = pass().apply(root)
        assertTrue(port.changes.isEmpty() && port.refusals.isNotEmpty(), port.toString())
        assertEquals(image, text("Payload"))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(target))
    }
}

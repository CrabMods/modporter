package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122InheritedFrameTest {
    @TempDir lateinit var root: Path
    private val base get() = root.resolve("src/main/java/other")
    private val key get() = root.resolve("src/main/resources/assets/other/lang/en_us.lang")
    private val target get() = key.resolveSibling("en_us.json")
    private val header = """
        package other;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.network.PacketBuffer;
    """.trimIndent() + "\n"
    private val contract = header + """
        public interface Codec {
            void store(NBTTagCompound data, String id);
            void load(NBTTagCompound data, String id);
            void send(PacketBuffer wire);
            void receive(PacketBuffer wire);
        }
    """.trimIndent()
    private val parent = header + """
        public abstract class Owner implements Codec {
            protected int live;
            private int seen;
            protected Owner() {}
            public void snapshot() { seen = live; }
            public int previous() { return seen; }
            public static Owner make(boolean small) {
                if (small) return new Narrow();
                return new Medium();
            }
            public static class Narrow extends Owner {
                @Override public void store(NBTTagCompound data, String id) { data.setByte(id, (byte)live); }
                @Override public void load(NBTTagCompound data, String id) { live = data.getByte(id); }
                @Override public void send(PacketBuffer out) { out.writeByte(live); }
                @Override public void receive(PacketBuffer in) { live = in.readByte(); }
            }
            public static class Medium extends Owner {
                @Override public void store(NBTTagCompound data, String id) { data.setShort(id, (short)live); }
                @Override public void load(NBTTagCompound data, String id) { live = data.getShort(id); }
                @Override public void send(PacketBuffer out) { out.writeShort(live); }
                @Override public void receive(PacketBuffer in) { live = in.readShort(); }
            }
        }
    """.trimIndent()

    private fun file(name: String) = base.resolve("$name.java")
    private fun pass() = Forge1122ProjectResourcesPass.combine(
        listOf(Forge1122StableProducerPass(Forge1122StableProducerPass.INTEGRAL_MODE), Forge1122ProjectLanguagesPass("closed"))
    )
    private fun put(name: String, body: String) = Files.writeString(file(name), body)
    private fun projected(body: String) = body.replace("NBTTagCompound", "CompoundNBT")
        .replace("setByte", "putByte").replace("setShort", "putShort")

    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.count=Count\n")
        put("Codec", contract)
        put("Owner", parent)
    }

    @Test fun nestedCodecsPreserveTheirOwnSignedWidthsAndOneStateCell() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(11, preview.changes.size)
        assertEquals(parent, Files.readString(file("Owner")))
        assertFalse(Files.exists(target))
        val applied = pass().apply(root)
        assertTrue(applied.refusals.isEmpty(), applied.refusals.toString())
        assertEquals(10, applied.changes.count { it.ruleId == Forge1122StableProducerPass.INTEGRAL })
        assertEquals(projected(parent), Files.readString(file("Owner")))
        assertEquals(projected(contract), Files.readString(file("Codec")))
        assertTrue(Files.exists(target))
        val repeat = pass().apply(root)
        assertTrue(repeat.changes.isEmpty() && repeat.refusals.isEmpty())
    }

    @Test fun theParentAndAlternativeNamesAreNotAProtocol() {
        val renamed = parent.replace("live", "mask").replace("seen", "prior")
            .replace("Narrow", "Alpha").replace("Medium", "Beta")
            .replace("setShort(id, (short)mask)", "setInteger(id, mask)")
            .replace("getShort", "getInteger").replace("writeShort", "writeInt").replace("readShort", "readInt")
        put("Owner", renamed)
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty() && result.changes.isNotEmpty(), result.refusals.toString())
        assertEquals(projected(renamed).replace("setInteger", "putInt").replace("getInteger", "getInt"),
            Files.readString(file("Owner")))
    }

    private fun refuse(body: String) {
        assertNotEquals(parent, body)
        put("Owner", body)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(body, Files.readString(file("Owner")))
        assertEquals(contract, Files.readString(file("Codec")))
        assertEquals("other.count=Count\n", Files.readString(key))
        assertFalse(Files.exists(target))
    }

    @Test fun signedDecodeAndFixedCursorAreIndependentChecks() {
        for (changed in listOf(
            parent.replace("in.readByte()", "in.readUnsignedByte()"),
            parent.replace("out.writeByte", "out.writeShort"),
            parent.replace("in.readShort()", "in.readVarInt()"),
            parent.replace("getByte(id)", "getByte(id + id)"),
            parent.replace("setByte(id, (byte)live)", "setShort(id, (short)live)"),
            parent.replace("live = in.readShort();", "in.readByte(); live = in.readShort();"),
        )) refuse(changed)
    }

    @Test fun neitherASecondCellNorAReceiverSwapIsSafe() {
        for (changed in listOf(
            parent.replace("Narrow extends Owner {", "Narrow extends Owner { int live;"),
            parent.replace("private int seen;", "protected int seen;"),
            parent.replace("live = data.getShort", "live = 3 + data.getShort"),
            parent.replace("out.writeByte(live)", "out.writeByte(previous())"),
            parent.replace("data.getByte(id)", "new NBTTagCompound().getByte(id)"),
            parent.replace("return new Medium();", "return new Medium() {};"),
            parent.replace("public static class Medium", "public static final class Medium"),
        )) refuse(changed)
    }
}

package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122ArrayFrameTest {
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
    private val octets = header + """
        public class Octets implements Codec {
            private byte[] payload = new byte[0];
            @Override public void store(NBTTagCompound data, String id) { data.setByteArray(id, payload); }
            @Override public void load(NBTTagCompound data, String id) { data.getByteArray(id); }
            @Override public void send(PacketBuffer out) {
                if (payload == null) { out.writeInt(0); } else { out.writeByteArray(payload); }
            }
            @Override public void receive(PacketBuffer in) { payload = in.readByteArray(); }
        }
    """.trimIndent()
    private val columns = header + """
        public class Columns implements Codec {
            private int[] fields;
            public int total() { if (fields == null) { return 0; } return fields.length; }
            @Override public void store(NBTTagCompound data, String id) { data.setIntArray(id, fields); }
            @Override public void load(NBTTagCompound data, String id) { fields = data.getIntArray(id); }
            @Override public void send(PacketBuffer out) {
                out.writeVarInt(total());
                for (int p = 0; p < total(); p++) out.writeInt(fields[p]);
            }
            @Override public void receive(PacketBuffer in) {
                final int width = in.readVarInt();
                fields = new int[width];
                for (int p = 0; p < width; p++) fields[p] = in.readInt();
            }
        }
    """.trimIndent()

    private fun file(name: String) = base.resolve("$name.java")
    private fun pass() = Forge1122ProjectResourcesPass.combine(
        listOf(Forge1122StableProducerPass(Forge1122StableProducerPass.INTEGRAL_MODE), Forge1122ProjectLanguagesPass("closed"))
    )
    private fun put(name: String, body: String) = Files.writeString(file(name), body)
    private fun projected(s: String) = s.replace("NBTTagCompound", "CompoundNBT")
        .replace("setIntArray", "putIntArray").replace("setByteArray", "putByteArray")

    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.count=Count\n")
        put("Codec", contract)
        put("Octets", octets)
        put("Columns", columns)
    }

    @Test fun arrayFramesKeepOwnershipReferenceAndNullMarker() {
        val plan = pass().analyze(root)
        assertTrue(plan.refusals.isEmpty(), plan.refusals.toString())
        assertEquals(12, plan.changes.size)
        assertEquals(octets, Files.readString(file("Octets")))
        assertFalse(Files.exists(target))
        val result = pass().apply(root)
        assertEquals(11, result.changes.count { it.ruleId == Forge1122StableProducerPass.INTEGRAL })
        assertEquals(projected(columns), Files.readString(file("Columns")))
        assertEquals(projected(octets), Files.readString(file("Octets")))
        assertTrue(Files.exists(target))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty())
    }

    @Test fun assignedAndDiscardedReadsAreNotInterchangeable() {
        val assigned = octets.replace("data.getByteArray(id);", "payload = data.getByteArray(id);")
        put("Octets", assigned)
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty() && result.changes.isNotEmpty(), result.refusals.toString())
        assertEquals(projected(assigned), Files.readString(file("Octets")))
        assertNotEquals(projected(octets), Files.readString(file("Octets")))
    }

    private fun refuse(name: String, body: String) {
        put(name, body)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(contract, Files.readString(file("Codec")))
        assertEquals(body, Files.readString(file(name)))
        assertFalse(Files.exists(target))
    }

    @Test fun aFrameIsNotAnArrayOfVarInts() {
        for (changed in listOf(
            columns.replace("writeInt", "writeVarInt"),
            columns.replace("readInt", "readVarInt"),
            columns.replace("return 0;", "return 1;"),
            columns.replace("width];", "width+1];"),
            columns.replace("fields[p]);", "fields[0]);"),
            columns.replace("p < total()", "p <= total()"),
        )) refuse("Columns", changed)
    }

    @Test fun changingTheMarkerOrTakingACopyHoldsTheGraph() {
        for (changed in listOf(
            octets.replace("writeInt(0)", "writeVarInt(0)"),
            octets.replace("payload == null", "payload != null"),
            octets.replace("id, payload", "id, payload.clone()"),
            octets.replace("getByteArray(id)", "getByteArray(id.trim())"),
            octets.replace("readByteArray()", "readByteArray(1024)"),
            octets.replace("payload = in.", "in."),
        )) refuse("Octets", changed)
    }
}

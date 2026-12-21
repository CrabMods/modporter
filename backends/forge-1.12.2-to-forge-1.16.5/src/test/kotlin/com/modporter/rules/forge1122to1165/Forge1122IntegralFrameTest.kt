package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122IntegralFrameTest {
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
    private val variable = header + """
        public class Counter implements Codec {
            private int count;
            @Override public void store(NBTTagCompound data, String id) { data.setInteger(id, count); }
            @Override public void load(NBTTagCompound data, String id) {
                if (data.hasKey(id)) { count = data.getInteger(id); }
            }
            @Override public void send(PacketBuffer out) { out.writeVarInt(count); }
            @Override public void receive(PacketBuffer in) { count = in.readVarInt(); }
        }
    """.trimIndent()

    private fun file(name: String) = base.resolve("$name.java")
    private fun profile() = Forge1122StableProducerPass(Forge1122StableProducerPass.INTEGRAL_MODE)
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(profile(), Forge1122ProjectLanguagesPass("closed")))
    private fun put(name: String, body: String) = Files.writeString(file(name), body)
    private fun translated(s: String) = s.replace("NBTTagCompound", "CompoundNBT").replace("setInteger", "putInt")
        .replace("getInteger", "getInt").replace("hasKey", "contains").replace("setByte", "putByte")

    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.count=Count\n")
        put("Codec", contract)
        put("Counter", variable)
    }

    @Test fun tagWidthDoesNotSelectWireFormatAndMissingIsNotZero() {
        val fixed = variable.replace("Counter", "Fixed").replace("VarInt", "Int")
        put("Fixed", fixed)
        val early = Forge1122NbtCompoundPass(stableProducers = profile()).apply(root)
        assertTrue(early.changes.isEmpty() && early.skipped.isEmpty() && early.errors.isEmpty())
        assertEquals(variable, Files.readString(file("Counter")))
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(16, preview.changes.size)
        assertFalse(Files.exists(target))
        val result = pass().apply(root)
        assertEquals(15, result.changes.count { it.ruleId == Forge1122StableProducerPass.INTEGRAL })
        assertEquals(translated(variable), Files.readString(file("Counter")))
        assertEquals(translated(fixed), Files.readString(file("Fixed")))
        assertTrue(Files.exists(target))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty())
    }

    @Test fun preservingTheUnsignedMaskIsPartOfTheProof() {
        val unsigned = variable.replace("setInteger(id, count)", "setByte(id, (byte)(count & 255))")
            .replace("data.getInteger(id)", "data.getByte(id) & 0xFF")
            .replace("out.writeVarInt", "out.writeByte").replace("in.readVarInt", "in.readUnsignedByte")
        put("Counter", unsigned)
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty() && result.changes.isNotEmpty(), result.refusals.toString())
        assertEquals(translated(unsigned), Files.readString(file("Counter")))
    }

    private fun refuse() {
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(contract, Files.readString(file("Codec")))
        assertFalse(Files.exists(target))
    }

    @Test fun mixedRepresentationsAndHiddenSideEffectsDoNotWrite() {
        for (changed in listOf(
            variable.replace("writeVarInt", "writeInt"),
            variable.replace("readVarInt", "readShort"),
            variable.replace("hasKey(id)", "hasKey(id, 3)"),
            variable.replace("count = data", "count++; count = data"),
            variable.replace("id, count", "id, count + 1"),
            variable.replace("getInteger(id)", "getInteger(\"other\")"),
        )) {
            put("Counter", changed)
            refuse()
            assertEquals(changed, Files.readString(file("Counter")))
        }
    }

    @Test fun undeclaredConsumersAndConflictingOverridesAreHeld() {
        put("Peer", "package other; class Peer { Codec codec; }")
        refuse()
        put("Peer", variable.replace("Counter", "Peer").replace("send(", "TEMP(")
            .replace("receive(", "send(").replace("TEMP(", "receive("))
        refuse()
    }
}

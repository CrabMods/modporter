package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122UuidFrameTest {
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
    private val identity = header + """
        import java.util.UUID;
        import net.minecraftforge.common.util.Constants;
        public class Owner implements Codec {
            private UUID handle;
            @Override public void store(NBTTagCompound data, String id) {
                if (handle != null) {
                    NBTTagCompound child = new NBTTagCompound();
                    child.setLong("top", handle.getMostSignificantBits());
                    child.setLong("tail", handle.getLeastSignificantBits());
                    data.setTag(id, child);
                }
            }
            @Override public void load(NBTTagCompound data, String id) {
                if (data.hasKey(id, Constants.NBT.TAG_COMPOUND)) {
                    NBTTagCompound child = data.getCompoundTag(id);
                    long high = child.getLong("top");
                    long low = child.getLong("tail");
                    handle = new UUID(high, low);
                } else { handle = null; }
            }
            @Override public void send(PacketBuffer out) {
                if (handle != null) {
                    out.writeBoolean(true);
                    out.writeUniqueId(handle);
                } else { out.writeBoolean(false); }
            }
            @Override public void receive(PacketBuffer in) {
                if (in.readBoolean()) { handle = in.readUniqueId(); } else { handle = null; }
            }
        }
    """.trimIndent()

    private fun file(name: String) = base.resolve("$name.java")
    private fun pass() = Forge1122ProjectResourcesPass.combine(
        listOf(Forge1122StableProducerPass(Forge1122StableProducerPass.INTEGRAL_MODE), Forge1122ProjectLanguagesPass("closed"))
    )
    private fun put(name: String, body: String) = Files.writeString(file(name), body)
    private fun projected(s: String) = s.replace("NBTTagCompound", "CompoundNBT")
        .replace("import net.minecraftforge.common.util.Constants;", "")
        .replace("Constants.NBT.TAG_COMPOUND", "10").replace("setLong", "putLong")
        .replace("data.hasKey", "data.contains").replace("data.setTag", "data.put")
        .replace("data.getCompoundTag", "data.getCompound")

    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.count=Count\n")
        put("Codec", contract)
        put("Owner", identity)
    }

    @Test fun aChildWithTwoLongsIsNotANativeUuidTag() {
        val result = pass().analyze(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(17, result.changes.size)
        assertFalse(Files.exists(target))
        assertEquals(identity, Files.readString(file("Owner")))
        val applied = pass().apply(root)
        assertEquals(16, applied.changes.count { it.ruleId == Forge1122StableProducerPass.INTEGRAL })
        assertTrue(Files.exists(target))
        assertEquals(projected(identity), Files.readString(file("Owner")))
        val repeat = pass().apply(root)
        assertTrue(repeat.refusals.isEmpty() && repeat.changes.isEmpty())
    }

    @Test fun keysComeFromTheTwoTransfersNotANameConvention() {
        val names = identity.replace("top", "upper-word").replace("tail", "lower word")
        put("Owner", names)
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty() && result.changes.isNotEmpty())
        assertEquals(projected(names), Files.readString(file("Owner")))
    }

    private fun refuse(body: String) {
        put("Owner", body)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(body, Files.readString(file("Owner")))
        assertEquals(contract, Files.readString(file("Codec")))
        assertFalse(Files.exists(target))
    }

    @Test fun keepChildIdentityTypeAndHalfOrder() {
        for (changed in listOf(
            identity.replace("getLong(\"top\")", "getLong(\"tail\")"),
            identity.replace("getLeastSignificantBits", "getMostSignificantBits"),
            identity.replace("high, low", "low, high"),
            identity.replace("TAG_COMPOUND", "TAG_STRING"),
            identity.replace("new NBTTagCompound()", "data"),
            identity.replace("setTag(id, child)", "setTag(id, data)"),
        )) refuse(changed)
    }

    @Test fun keepPresenceAndAbsentValueSemantics() {
        for (changed in listOf(
            identity.replace("writeBoolean(false)", "writeBoolean(true)"),
            identity.replace("in.readBoolean()", "!in.readBoolean()"),
            identity.replace("handle = null;", "handle = handle;"),
            identity.replace("handle = in.readUniqueId()", "in.readUniqueId()"),
        )) refuse(changed)
    }
}

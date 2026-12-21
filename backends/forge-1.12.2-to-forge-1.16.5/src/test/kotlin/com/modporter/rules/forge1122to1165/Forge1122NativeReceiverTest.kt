package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeReceiverTest {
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
    private val owner = header + """
        public class Owner implements Codec {
            private byte value;
            @Override public void store(NBTTagCompound data, String id) { data.setByte(id, value); }
            @Override public void load(NBTTagCompound data, String id) { value = data.getByte(id); }
            @Override public void send(PacketBuffer wire) { wire.writeByte(value); }
            @Override public void receive(PacketBuffer wire) { value = wire.readByte(); }
        }
    """.trimIndent()
    private val incoming = "net.minecraft.network.PacketBuffer"
    private val source = "io.netty.buffer.ByteBuf"
    private val read = "@Override public byte readByte() { super.readByte(); return super.readByte(); }"
    private val derived = "class Extra extends $incoming { Extra($source s) { super(s); } $read }"

    private fun file(name: String) = base.resolve("$name.java")
    private fun pass() = Forge1122ProjectResourcesPass.combine(
        listOf(Forge1122StableProducerPass(Forge1122StableProducerPass.INTEGRAL_MODE), Forge1122ProjectLanguagesPass("closed"))
    )
    private fun put(name: String, body: String) = Files.writeString(file(name), body)
    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.count=Count\n")
        put("Codec", contract)
        put("Owner", owner)
    }

    private fun blocked(body: String) {
        val untouched = "package other; public class Factory { $body }"
        put("Factory", untouched)
        val analyzed = pass().analyze(root)
        assertTrue(analyzed.refusals.any { "source-defined tag or packet subclasses" in it.reason }, analyzed.toString())
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(untouched, Files.readString(file("Factory")))
        assertEquals(contract, Files.readString(file("Codec")))
        assertEquals(owner, Files.readString(file("Owner")))
        assertEquals("other.count=Count\n", Files.readString(key))
        assertFalse(Files.exists(target))
    }

    @Test fun blockMembersEvenWhenTheyNeverReferenceTheSourceCodec() {
        blocked("static $derived")
        blocked("static class Inner { static $derived }")
    }

    @Test fun blockLocalAndAnonymousReceivers() {
        blocked("$incoming open($source s) { $derived return new Extra(s); }")
        blocked("$incoming open($source s) { return new $incoming(s) { $read }; }")
    }

    @Test fun blockIndirectInheritanceEvenBehindAnAbstractClass() {
        blocked("""
            abstract static class Layer extends $incoming { Layer($source s) { super(s); } }
            static class Extra extends Layer { Extra($source s) { super(s); } $read }
        """.trimIndent())
    }

    @Test fun unrelatedMemberSpellingIsNotAnOwner() {
        val other = "package other; public class Factory { static class View { byte readByte() { return 9; } } }"
        put("Factory", other)
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(7, result.changes.count { it.ruleId == Forge1122StableProducerPass.INTEGRAL })
        assertEquals(owner.replace("NBTTagCompound", "CompoundNBT").replace("setByte", "putByte"),
            Files.readString(file("Owner")))
        assertEquals(other, Files.readString(file("Factory")))
        assertTrue(Files.exists(target))
        assertTrue(pass().apply(root).changes.isEmpty())
    }
}

package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122CallbackCohortTest {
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
    private val carrier = header + """
        public class Gauge implements Codec {
            private int level;
            @Override public void store(NBTTagCompound data, String key) { data.setInteger(key, level); }
            @Override public void load(NBTTagCompound data, String key) { level = data.getInteger(key); }
            @Override public void send(PacketBuffer buf) { buf.writeInt(level); }
            @Override public void receive(PacketBuffer buf) { level = buf.readInt(); }
        }
    """.trimIndent()
    private val listener = """
        package other;
        import java.util.Set;
        public interface Sink { void changed(Set<Codec> records); }
    """.trimIndent()
    private val factory = "package other; public interface Handle { Hub instance(); }"
    private val relay = header + """
        import java.util.Collection;
        import java.util.Set;
        import java.io.IOException;
        public abstract class Hub {
            public abstract void restore(NBTTagCompound tree);
            public abstract void snapshot(NBTTagCompound tree);
            public abstract boolean safeRestore(NBTTagCompound tree);
            public abstract boolean safeSnapshot(NBTTagCompound tree);
            public abstract void send(PacketBuffer packet) throws IOException;
            public abstract void accept(PacketBuffer packet) throws IOException;
            public abstract void watch(Sink listener);
            protected static void publish(Collection<Sink> observers, Set<Codec> batch) {
                for (Sink target : observers) { target.changed(batch); }
            }
        }
    """.trimIndent()
    private fun put(name: String, body: String) = Files.writeString(base.resolve("$name.java"), body)
    private fun text(name: String) = Files.readString(base.resolve("$name.java"))
    private fun migrate(value: String) = value.replace("NBTTagCompound", "CompoundNBT")
        .replace("setInteger", "putInt").replace("getInteger", "getInt")
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass("integral-tag-frames"), Forge1122ProjectLanguagesPass("closed")
    ))

    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.bits=Bits\n")
        put("Codec", contract)
        put("Gauge", carrier)
        put("Sink", listener)
        put("Handle", factory)
        put("Hub", relay)
    }

    @Test fun relayIsProvenButNotRewritten() {
        val scan = pass().analyze(root)
        assertTrue(scan.refusals.isEmpty(), scan.toString())
        assertEquals(relay, text("Hub"))
        assertFalse(Files.exists(target))
        val port = pass().apply(root)
        assertTrue(port.refusals.isEmpty(), port.toString())
        assertEquals(scan.changes.size, port.changes.size)
        assertEquals(migrate(carrier), text("Gauge"))
        assertEquals(migrate(contract), text("Codec"))
        assertEquals(migrate(relay), text("Hub"))
        assertEquals(listener, text("Sink"))
        assertEquals(factory, text("Handle"))
        assertTrue(Files.exists(target))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
    }

    private fun refuse(name: String, original: String, revised: String) {
        assertNotEquals(original, revised)
        put(name, revised)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(revised, text(name))
        assertEquals(contract, text("Codec"))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(target))
        put(name, original)
    }

    @Test fun preserveMultiplicityTheOriginalSetAndExceptionPropagation() {
        for (body in listOf(
            "target.changed(new java.util.LinkedHashSet<>(batch));",
            "target.changed(batch); target.changed(batch);",
            "if (!batch.isEmpty()) target.changed(batch);",
            "try { target.changed(batch); } catch (RuntimeException ignored) {}",
            "batch.clear(); target.changed(batch);"
        )) refuse("Hub", relay, relay.replace("target.changed(batch);", body))
    }

    @Test fun checkSignaturesWithoutFollowingExternalImplementations() {
        refuse("Hub", relay, relay.replace("boolean safeSnapshot", "void safeSnapshot"))
        refuse("Hub", relay, relay.replace("accept(PacketBuffer packet) throws IOException", "accept(PacketBuffer packet)"))
        refuse("Handle", factory, factory.replace("instance()", "instance(int i)"))
        refuse("Sink", listener, listener.replace("void changed(Set<Codec> records);",
            "default void changed(Set<Codec> records) {}"))
        put("Subscriber", "package other; public abstract class Subscriber implements Sink {}")
        val blocked = pass().apply(root)
        assertTrue(blocked.refusals.isNotEmpty() && blocked.changes.isEmpty())
        assertEquals(relay, text("Hub"))
        assertEquals(carrier, text("Gauge"))
        assertFalse(Files.exists(target))
    }
}

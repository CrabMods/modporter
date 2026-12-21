package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122ObserverForwarderTest {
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
        put("Receiver", receiver)
        put("Adapter", adapter)
    }

    private val receiver = """
        package other;
        public class Receiver {
            public void publishToAll(Iterable<?> changes) {
                for (Object change : changes) {
                    if (change == null) throw new IllegalStateException();
                }
            }
        }
    """.trimIndent()
    private val adapter = """
        package other;
        import java.util.Set;
        public final class Adapter extends Receiver implements Sink {
            @Override public void changed(Set<Codec> events) {
                publishToAll(events);
            }
        }
    """.trimIndent()

    @Test fun keepTheSourceAdapterAndTheIndependentSinkByteForByte() {
        val scan = pass().analyze(root)
        assertTrue(scan.refusals.isEmpty(), scan.toString())
        assertEquals(relay, text("Hub"))
        assertFalse(Files.exists(target))
        val port = pass().apply(root)
        assertTrue(port.refusals.isEmpty(), port.toString())
        assertEquals(scan.changes.size, port.changes.size)
        assertEquals(migrate(contract), text("Codec"))
        assertEquals(migrate(carrier), text("Gauge"))
        assertEquals(migrate(relay), text("Hub"))
        assertEquals(adapter, text("Adapter"))
        assertEquals(receiver, text("Receiver"))
        assertTrue(Files.exists(target))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
    }

    private fun refuse(name: String, source: String, mutation: String) {
        assertNotEquals(source, mutation)
        put(name, mutation)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(mutation, text(name))
        assertEquals(contract, text("Codec"))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(target))
        put(name, source)
    }

    @Test fun receivingTheSameErasedTypeIsNotEnough() {
        for (statement in listOf(
            "publishToAll(new java.util.HashSet<>(events));",
            "publishToAll(events); publishToAll(events);",
            "if (!events.isEmpty()) publishToAll(events);",
            "publishToAll(java.util.Collections.emptySet());",
            "new Receiver().publishToAll(events);",
            "events.clear(); publishToAll(events);"
        )) refuse("Adapter", adapter, adapter.replace("publishToAll(events);", statement))
    }

    @Test fun refuseOverloadDriftAndOpenAdapters() {
        refuse("Receiver", receiver, receiver.replace("Iterable<?> changes", "Iterable changes"))
        refuse("Receiver", receiver, receiver.replace("Iterable<?> changes", "java.util.Collection<?> changes"))
        refuse("Receiver", receiver, receiver.replace("public void", "public static void"))
        refuse("Adapter", adapter, adapter.replace("@Override", "private final Object key = new Object(); @Override"))
        refuse("Adapter", adapter, adapter.replace("@Override", "public Adapter() {} @Override"))
        put("Other", "package other; public class Other { Adapter holder; }")
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty())
        assertEquals(adapter, text("Adapter"))
        assertFalse(Files.exists(target))
    }
}

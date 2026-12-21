package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122DirectionSetFrameTest {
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
    private val directives get() = root.resolve("src/main/resources/META-INF/accesstransformer.cfg")
    private val face = "import net.minecraft.util.EnumFacing;\n"
    private val commands = "package other;\n" + face + """
        public interface Commands {
            void include(EnumFacing key);
            void exclude(EnumFacing key);
            void flip(EnumFacing key);
            void allow(EnumFacing key, boolean selected);
            void forget();
        }
    """.trimIndent()
    private val table = "package other;\n" + face + """
        import java.util.Iterator;
        public class Decoder {
            private static class Reader extends Cursor<EnumFacing> {
                Reader(int start) { super(start); }
                @Override protected EnumFacing decode(int i) { return EnumFacing.VALUES[i]; }
            }
            public static Iterator<EnumFacing> trusted(int all) { return new Reader(all & 63); }
            public static Iterator<EnumFacing> broader(int all) { return new Reader(all & 127); }
        }
    """.trimIndent()
    private val writer = """
        package other;
        import java.util.Set;
        public class Encoder {
            public static int bits(Set<? extends Enum<?>> values) {
                int out = 0;
                for (Enum<?> entry : values) { out |= 1 << entry.ordinal(); }
                return out;
            }
        }
    """.trimIndent()
    private val state = header + face + """
        import java.util.Set;
        import java.util.Collections;
        import java.util.EnumSet;
        import com.google.common.collect.Iterators;
        public class Record extends Tracking implements Commands, Snapshot<Set<EnumFacing>>, Query<EnumFacing> {
            private Set<EnumFacing> current = EnumSet.noneOf(EnumFacing.class);
            private int pack() { return Encoder.bits(current); }
            private void unpack(int x) {
                current.clear();
                Iterators.addAll(current, Decoder.trusted(x));
            }
            @Override public void store(NBTTagCompound n, String key) { n.setByte(key, (byte)pack()); }
            @Override public void load(NBTTagCompound n, String key) { unpack(n.getByte(key)); }
            @Override public void send(PacketBuffer wire) { wire.writeByte(pack()); }
            @Override public void receive(PacketBuffer wire) { unpack(wire.readByte()); }
            @Override public Set<EnumFacing> snapshot() { return Collections.unmodifiableSet(current); }
            @Override public boolean present(EnumFacing k) { return current.contains(k); }
            @Override public void include(EnumFacing k) { if (current.add(k)) changed(); }
            @Override public void exclude(EnumFacing k) { if (current.remove(k)) changed(); }
            @Override public void flip(EnumFacing k) { if (!current.remove(k)) current.add(k); changed(); }
            @Override public void forget() { current.clear(); changed(); }
            @Override public void allow(EnumFacing k, boolean b) {
                if (b) current.add(k); else current.remove(k);
                changed();
            }
        }
    """.trimIndent()

    private fun put(name: String, body: String) = Files.writeString(base.resolve("$name.java"), body)
    private fun text(name: String) = Files.readString(base.resolve("$name.java"))
    private fun migrate(value: String) = value.replace("EnumFacing.VALUES", "Direction.BY_INDEX")
        .replace("EnumFacing", "Direction").replace("NBTTagCompound", "CompoundNBT").replace("setByte", "putByte")
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass("integral-tag-frames,direction-bitsets"), Forge1122ProjectLanguagesPass("closed")
    ))

    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER,
            StockDirectionAccess.CLIENT, StockDirectionAccess.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.bits=Bits\n")
        put("Codec", contract)
        put("Commands", commands)
        put("Decoder", table)
        put("Encoder", writer)
        put("Record", state)
        put("Snapshot", "package other; public interface Snapshot<T> { T snapshot(); }")
        put("Query", "package other; public interface Query<T> { boolean present(T key); }")
        put("Tracking", """
            package other;
            public abstract class Tracking implements Codec {
                protected boolean modified = false;
                public void changed() { modified = true; }
            }
        """.trimIndent())
        put("Cursor", """
            package other;
            public abstract class Cursor<T> implements java.util.Iterator<T> {
                private int rest;
                private int index;
                protected Cursor(int bits) { rest = bits; }
                protected abstract T decode(int bit);
                public boolean hasNext() { return rest != 0; }
                public T next() {
                    while (rest != 0) {
                        int low = rest & 1;
                        rest >>= 1;
                        if (low != 0) return decode(index++);
                        index++;
                    }
                    throw new java.util.NoSuchElementException();
                }
            }
        """.trimIndent())
    }

    @Test fun keepLiveViewsWireWidthsAndTableAccessInOneCommit() {
        val scan = pass().analyze(root)
        assertTrue(scan.refusals.isEmpty(), scan.toString())
        assertEquals(table, text("Decoder"))
        assertFalse(Files.exists(target) || Files.exists(directives))
        val port = pass().apply(root)
        assertTrue(port.refusals.isEmpty(), port.toString())
        assertEquals(scan.changes.size, port.changes.size)
        assertEquals(1, port.changes.count { it.ruleId == StockDirectionDirective.RULE })
        assertEquals(StockDirectionDirective.TEXT, Files.readString(directives))
        assertTrue(Files.exists(target))
        assertEquals(migrate(commands), text("Commands"))
        assertEquals(migrate(contract), text("Codec"))
        assertEquals(migrate(table), text("Decoder"))
        assertEquals(migrate(state), text("Record"))
        assertEquals(writer, text("Encoder"))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
    }

    private fun refuse(file: String, original: String, changed: String) {
        assertNotEquals(original, changed)
        put(file, changed)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(changed, text(file))
        assertEquals(contract, text("Codec"))
        assertFalse(Files.exists(target) || Files.exists(directives))
        put(file, original)
    }

    @Test fun aValidTableIsNotSufficientForAnUnsafeCodec() {
        for (change in listOf(
            state.replace("Decoder.trusted(x)", "Decoder.broader(x)"),
            state.replace("current.clear();\n", "current = EnumSet.noneOf(EnumFacing.class);\n"),
            state.replace("unmodifiableSet(current)", "unmodifiableSet(EnumSet.copyOf(current))"),
            state.replace("wire.writeByte(pack())", "wire.writeShort(pack())"),
            state.replace("wire.readByte()", "wire.readUnsignedByte()"),
            state.replace("n.getByte(key)", "n.getByte(key + key)")
        )) refuse("Record", state, change)
    }

    @Test fun inspectTheBoundHelpersInsteadOfTrustingTheCallSite() {
        refuse("Decoder", table, table.replace("all & 63", "all & 127"))
        refuse("Decoder", table, table.replace("EnumFacing.VALUES", "EnumFacing.values()"))
        refuse("Encoder", writer, writer.replace("1 <<", "2 <<"))
        refuse("Encoder", writer, writer.replace("entry.ordinal()", "entry.ordinal()+1"))
    }

    @Test fun conflictingAccessPreventsAllJavaAndLanguageChanges() {
        Files.createDirectories(directives.parent)
        val previous = "public net.minecraft.util.Direction field_00000_a\n"
        Files.writeString(directives, previous)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(previous, Files.readString(directives))
        assertEquals(table, text("Decoder"))
        assertEquals(state, text("Record"))
        assertFalse(Files.exists(target))
    }
}

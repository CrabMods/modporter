package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122StringFrameTest {
    @TempDir lateinit var root: Path
    private val pkg get() = root.resolve("src/main/java/other")
    private val source get() = pkg.resolve("Title.java")
    private val api get() = pkg.resolve("Exchange.java")
    private val key get() = root.resolve("src/main/resources/assets/sample/lang/en_us.lang")
    private val at get() = root.resolve("src/main/resources/META-INF/accesstransformer.cfg")
    private val exposure = "public net.minecraft.nbt.StringNBT <init>(Ljava/lang/String;)V\n"
    private val exchange = """
        package other;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.network.PacketBuffer;
        public interface Exchange {
            void save(NBTTagCompound out, String id);
            void load(NBTTagCompound in, String id);
            void send(PacketBuffer channel);
            void accept(PacketBuffer channel);
        }
    """.trimIndent()
    private val label = """
        package other;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.network.PacketBuffer;
        public final class Title implements Exchange {
            private String text;
            public Title(String initial) { text = initial; }
            public String current() { return text; }
            @Override public void save(NBTTagCompound out, String id) { out.setString(id, text); }
            @Override public void load(NBTTagCompound in, String id) { text = in.getString(id); }
            @Override public void send(PacketBuffer channel) { channel.writeString(text); }
            @Override public void accept(PacketBuffer channel) { text = channel.readString(Short.MAX_VALUE); }
        }
    """.trimIndent()
    private val expected = label.replace("NBTTagCompound", "CompoundNBT").replace("out.setString(id, text)",
        "java.util.Objects.requireNonNull(out).put(id, new net.minecraft.nbt.StringNBT(text))")

    @BeforeEach fun prepare() {
        Files.createDirectories(pkg)
        Files.createDirectories(key.parent)
        Files.writeString(api, exchange)
        Files.writeString(source, label)
        Files.writeString(key, "sample.text=Text\n")
    }

    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass("integral-tag-frames,string-frames"), Forge1122ProjectLanguagesPass("closed")
    ))
    private fun controls() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StableProducerPass.STRING_AT,
            Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122StableProducerPass.OLD_NETTY,
            Forge1122StableProducerPass.STOCK_NETTY, Forge1122StockGeometryPass.GUAVA,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
    }

    @Test fun keepTheFieldAndTheLimitButNotThePoolingFactory() {
        controls()
        val scan = pass().analyze(root)
        assertTrue(scan.refusals.isEmpty() && scan.changes.isNotEmpty(), scan.toString())
        assertFalse(Files.exists(at))
        assertEquals(label, Files.readString(source))
        val port = pass().apply(root)
        assertTrue(port.refusals.isEmpty(), port.toString())
        assertEquals(scan.changes.size, port.changes.size)
        assertEquals(expected, Files.readString(source))
        assertEquals(exchange.replace("NBTTagCompound", "CompoundNBT"), Files.readString(api))
        assertEquals(exposure, Files.readString(at))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
    }

    private fun refuse(before: String, after: String) {
        val changed = label.replace(before, after)
        assertNotEquals(label, changed)
        Files.writeString(source, changed)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(changed, Files.readString(source))
        assertEquals(exchange, Files.readString(api))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(at))
    }

    @Test fun rejectConversionsAndAlternatePacketPolicy() {
        controls()
        refuse("Short.MAX_VALUE", "65535")
        refuse("Short.MAX_VALUE", "127")
        refuse("writeString(text)", "writeString(text.trim())")
        refuse("getString(id)", "getString(text)")
        refuse("setString(id, text)", "setString(text, id)")
        refuse("setString(id, text)", "setString(id, current())")
    }

    @Test fun mappedReadbackCannotSilentlyUsePooledValues() {
        controls()
        Files.writeString(api, exchange.replace("NBTTagCompound", "CompoundNBT"))
        val modified = expected.replace("java.util.Objects.requireNonNull(out).put(id, new net.minecraft.nbt.StringNBT(text))",
            "out.putString(id, text)")
        Files.writeString(source, modified)
        Files.createDirectories(at.parent)
        Files.writeString(at, exposure)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(modified, Files.readString(source))
        assertTrue(Files.exists(key))
        assertEquals(exposure, Files.readString(at))
    }

    @Test fun noStandaloneAuthorizationFromAnUnrelatedFrame() {
        controls()
        val number = label.replace("String text", "int text").replace("String initial", "int initial")
            .replace("String current", "int current").replace("setString", "setInteger").replace("getString", "getInteger")
            .replace("writeString", "writeInt").replace("readString(Short.MAX_VALUE)", "readInt()")
        Files.writeString(source, number)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertFalse(Files.exists(at))
        assertEquals(number, Files.readString(source))
        assertTrue(Files.exists(key))
    }

    @Test fun refusedFinalCheckRemovesOnlyTheFreshDeclaration() {
        for (profile in listOf(StockDirectionDirective.Profile.STRINGS, StockDirectionDirective.Profile.BOTH)) {
            val draft = StockDirectionDirective(root, profile)
            val error = assertThrows(IllegalStateException::class.java) {
                draft.install {
                    assertEquals(if (profile == StockDirectionDirective.Profile.BOTH)
                        StockDirectionDirective.TEXT + exposure else exposure, Files.readString(at))
                    error("Stop after the independent install check")
                }
            }
            assertEquals("Stop after the independent install check", error.message)
            assertFalse(Files.exists(at.parent))
            assertTrue(Files.exists(key))
        }
    }

    @Test fun neverReplaceAnExistingAccessDeclaration() {
        controls()
        Files.createDirectories(at.parent)
        Files.writeString(at, StockDirectionDirective.TEXT)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(StockDirectionDirective.TEXT, Files.readString(at))
        assertEquals(label, Files.readString(source))
        assertTrue(Files.exists(key))
    }
}

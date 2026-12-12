package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122PersistenceOwnershipTest {
    @TempDir lateinit var root: Path
    private val type get() = root.resolve("src/main/java/sample/Sink.java")
    private val source get() = root.resolve("src/main/resources/assets/sample/lang/en_us.lang")
    private val target get() = source.resolveSibling("en_us.json")

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(type.parent)
        Files.createDirectories(source.parent)
        Files.writeString(source, "sample.test=Hello\n")
    }

    private fun verify(body: String, implicit: Boolean) {
        Files.writeString(type, body)
        val profile = Forge1122StableProducerPass(Forge1122StableProducerPass.CALLBACKS_MODE)
        val early = Forge1122NbtCompoundPass(stableProducers = profile).apply(root)
        assertTrue(early.changes.isEmpty() && early.errors.isEmpty(), early.toString())
        assertEquals(implicit, early.skipped.any { "implicit compound" in it })
        val later = Forge1122ProjectResourcesPass.combine(listOf(profile, Forge1122ProjectLanguagesPass("closed")))
        val result = later.apply(root, listOf(early))
        assertTrue(result.changes.isEmpty())
        if (!implicit) assertTrue(result.refusals.isNotEmpty())
        assertEquals(body, Files.readString(type))
        assertEquals("sample.test=Hello\n", Files.readString(source))
        assertFalse(Files.exists(target))
    }

    @Test fun doNotPrecommitARewrittenSetterBeforeARejectedCallback() {
        verify("""
            package sample;
            import net.minecraft.nbt.NBTTagCompound;
            public interface Sink {
                default void consume(NBTTagCompound data) { data.setInteger("n", 1); }
            }
        """.trimIndent(), false)
    }

    @Test fun anImplicitCompoundOutsideTheGraphMustHoldTheProject() {
        verify("""
            package sample;
            public class Sink {
                void receive(net.minecraft.item.ItemStack value) { value.getTagCompound().setInteger("n", 1); }
            }
        """.trimIndent(), true)
    }
}

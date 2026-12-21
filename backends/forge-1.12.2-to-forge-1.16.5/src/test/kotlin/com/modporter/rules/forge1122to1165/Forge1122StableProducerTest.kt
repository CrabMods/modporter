package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122StableProducerTest {
    @TempDir lateinit var root: Path
    private val source get() = root.resolve("src/main/java/spi/Snapshot.java")
    private val consumer get() = source.resolveSibling("Observer.java")
    private val lang get() = root.resolve("src/main/resources/assets/company/lang/en_us.lang")
    private val output get() = lang.resolveSibling("en_us.json")
    private val defaults = """
        package spi;

        import net.minecraft.network.datasync.DataSerializer;
        import net.minecraft.network.datasync.DataParameter;
        public interface Snapshot<V> extends DataSerializer<V> {
            // DataSerializer remains unchanged in documentation.
            @Override default V copyValue(V reference) { return reference; }
            @Override default DataParameter<V> createKey(int slot) {
                return new DataParameter<V>(slot, this);
            }
        }
    """.trimIndent()
    private val result = defaults.replace(".DataSerializer;", ".IDataSerializer;")
        .replace("extends DataSerializer<", "extends IDataSerializer<")
    private fun set(path: Path, text: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }
    private class Late(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val name = "Check producer peers at the final boundary"
        override val order = 180
        override val scopes = listOf(Scope("test.late") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }
    private fun roles(late: (() -> Unit)? = null) = Forge1122ProjectResourcesPass.combine(listOfNotNull(
        Forge1122StableProducerPass(Forge1122StableProducerPass.MODE), Forge1122ProjectLanguagesPass("closed"),
        late?.let(::Late)))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null },
            "The stable-39 client, resource reader and stock MCP controls are required")
        set(source, defaults)
        set(lang, "company.value=Value\n")
    }

    @Test fun preserveBothOverridesEvenWhenTheTargetAlreadyProvidesAKeyFactory() {
        val pass = roles()
        val preview = pass.analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(3, preview.changes.size)
        assertFalse(Files.exists(output))
        assertEquals(defaults, Files.readString(source))
        val installed = pass.apply(root)
        assertEquals(2, installed.changes.count { it.file == source })
        assertEquals(result, Files.readString(source))
        assertTrue(Files.exists(output))
        val next = pass.apply(root)
        assertTrue(next.changes.isEmpty() && next.refusals.isEmpty(), next.refusals.toString())
    }

    @Test fun editedIdsCopiesOwnersAndAdditionalBehaviorHoldEveryWriter() {
        for (code in listOf(
            defaults.replace("slot, this", "slot & 255, this"),
            defaults.replace("slot, this", "slot, null"),
            defaults.replace("return reference;", "return null;"),
            defaults.replace("return reference;", "reference.hashCode(); return reference;"),
            defaults.replace("Snapshot<V>", "Snapshot<V extends Number>"),
            defaults.replace("DataParameter;", "*;"),
            defaults.replace("@Override default V", "@Deprecated default V"),
        )) {
            set(source, code)
            val held = roles().apply(root)
            assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), code)
            assertEquals(code, Files.readString(source))
            assertFalse(Files.exists(output))
        }
    }

    @Test fun inheritedDefaultsStringificationAndUnresolvedTargetPeersAreNotProducerOnly() {
        for (body in listOf(
            "interface Observer<T> extends Snapshot<T> {}",
            "class Observer { String label(Snapshot<?> c) { return c.createKey(2).toString(); } }",
            "class Observer { Class<?> owner = Snapshot.class; }",
            "class Observer { net.minecraft.util.math.Vec3d oldOnly; }",
        )) {
            set(consumer, "package spi; " + body)
            val held = roles().apply(root)
            assertTrue(held.refusals.isNotEmpty() && held.changes.isEmpty(), body)
            assertEquals(defaults, Files.readString(source))
            assertFalse(Files.exists(output))
        }
    }

    @Test fun eachSideAndTheExactStableReleaseAreSeparateInputs() {
        val prior = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val client = System.getenv(Forge1122StockGeometryPass.CLIENT)
        val mode = Forge1122StableProducerPass.MODE
        for (pass in listOf(
            Forge1122StableProducerPass(mode, source = prior),
            Forge1122StableProducerPass(mode, server = client),
            Forge1122StableProducerPass(mode, source = null),
            Forge1122StableProducerPass("any"),
        )) {
            val held = pass.apply(root)
            assertTrue(held.refusals.isNotEmpty() && held.changes.isEmpty())
            assertEquals(defaults, Files.readString(source))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Forge1122StableProducerPass.requireOneWriterProfile(
                setOf(Forge1122StableProducerPass.ENV, Forge1122StockGeometryPass.ENV))
        }
    }

    @Test fun lateConsumerRestoresAllOwnedBytesWithoutErasingTheExternalChange() {
        val extra = "package spi; class Observer { Class<?> key = Snapshot.class; }"
        val held = roles {
            assertEquals(result, Files.readString(source))
            assertTrue(Files.exists(output))
            set(consumer, extra)
        }.apply(root)
        assertTrue(held.refusals.isNotEmpty() && held.changes.isEmpty())
        assertEquals(defaults, Files.readString(source))
        assertEquals(extra, Files.readString(consumer))
        assertFalse(Files.exists(output))
    }
}

package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122OpaqueCallbackTest {
    @TempDir lateinit var root: Path
    private val folder get() = root.resolve("src/main/java/sample")
    private val language get() = root.resolve("src/main/resources/assets/sample/lang/en_us.lang")
    private val json get() = language.resolveSibling("en_us.json")
    private val contract = mapOf(
        "Load" to "public interface Load<V> { V take(NBTTagCompound t, String key); }",
        "Save" to "public interface Save<V> { void put(V v, NBTTagCompound t, String key); }",
        "Accept" to "public interface Accept { boolean test(NBTBase t); }",
        "Codec" to "public interface Codec<V> extends Load<V>, Save<V>, Accept {}",
        "Joined" to "public interface Joined<V> extends Codec<V> {}",
        "Entry" to "public interface Entry { void read(NBTTagCompound data); void write(NBTTagCompound data); }",
        "Store" to """
            public class Store<V> implements Entry {
                public V current;
                private final String key;
                private final Load<V> loader;
                private final Save<V> saver;
                public Store(V initial, String key, Joined<V> io) {
                    this.current = initial;
                    this.key = key;
                    this.loader = io;
                    this.saver = io;
                }
                @Override public void read(NBTTagCompound data) { current = loader.take(data, key); }
                @Override public void write(NBTTagCompound data) { saver.put(current, data, key); }
            }
        """.trimIndent(),
    ).mapValues { (_, body) ->
        val type = when {
            "NBTTagCompound" in body -> "NBTTagCompound"
            "NBTBase" in body -> "NBTBase"
            else -> null
        }
        "package sample;\n" + (type?.let { "import net.minecraft.nbt.$it;\n" } ?: "") + body
    }
    private fun path(name: String) = folder.resolve("$name.java")
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass(Forge1122StableProducerPass.CALLBACKS_MODE), Forge1122ProjectLanguagesPass("closed")))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(folder)
        Files.createDirectories(language.parent)
        Files.writeString(language, "sample.key=Saved\n")
        contract.forEach { (name, text) -> Files.writeString(path(name), text) }
    }

    @Test fun verifiesTheInheritedContractAsOneGraph() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(13, preview.changes.size)
        assertFalse(Files.exists(json))
        val applied = pass().apply(root)
        assertEquals(12, applied.changes.count { it.ruleId == Forge1122StableProducerPass.CALLBACKS })
        contract.forEach { (name, text) -> assertEquals(text.replace("NBTTagCompound", "CompoundNBT")
            .replace("NBTBase", "INBT"), Files.readString(path(name))) }
        assertTrue(Files.exists(json))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty())
    }

    private fun refuse() {
        val held = pass().apply(root)
        assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), held.refusals.toString())
        assertFalse(Files.exists(json))
        assertEquals("sample.key=Saved\n", Files.readString(language))
        assertEquals(contract.getValue("Entry"), Files.readString(path("Entry")))
    }

    @Test fun hiddenConsumersOfAnAliasNeverAuthorizeAWrite() {
        for (body in listOf("Joined<V> value;", "Codec<V> value;", "Store<V> value;")) {
            Files.writeString(path("Peer"), "package sample; class Peer<V> { $body }")
            refuse()
        }
    }

    @Test fun rejectStorageSideEffectsAndReroutingBeforeAnyWrite() {
        val body = contract.getValue("Store")
        for (changed in listOf(
            body.replace("current, data, key", "current, null, key"),
            body.replace("current = loader", "loader"),
            body.replace("loader.take(data", "loader.take(new NBTTagCompound()"),
            body.replace("this.key = key", "this.key = null"),
            body.replace("public V current;", "public V current; private NBTTagCompound last;"),
            body.replace("saver.put", "data.toString(); saver.put"),
        )) {
            Files.writeString(path("Store"), changed)
            refuse()
            assertEquals(changed, Files.readString(path("Store")))
        }
    }

    @Test fun holdNonAbstractImplementationsAndUnprovenGenericParents() {
        val marker = contract.getValue("Joined")
        for (changed in listOf(marker.replace("{}", "{ default int id() { return 1; } }"),
            marker.replace("Codec<V>", "Codec<V>, java.io.Serializable"),
            marker.replace("Codec<V>", "Codec"))) {
            Files.writeString(path("Joined"), changed)
            refuse()
        }
    }
}

package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192DeferredGeneratorKeyTest {
    @TempDir lateinit var root: Path
    private val gate = Forge1192DeferredGeneratorKey
    private val src get() = root.resolve("src/main/java")
    private val first get() = src.resolve("bridge/Codecs.java")
    private val entry get() = src.resolve("start/App.java")
    private val holder = """
        package bridge;
        import start.App;
        import generators.Terrain;
        import com.mojang.serialization.Codec;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.world.level.chunk.ChunkGenerator;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.RegistryObject;
        public final class Codecs {
            public static final DeferredRegister<Codec<? extends ChunkGenerator>> GENERATORS =
                    DeferredRegister.create(Registries.CHUNK_GENERATOR, App.ID);
            public static final RegistryObject<Codec<Terrain>> FLAT =
                    GENERATORS.register("flat", () -> Terrain.CODEC);
        }
    """.trimIndent()
    private val app = """
        package start;
        import bridge.Codecs;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.eventbus.api.IEventBus;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        @Mod(App.ID)
        public class App {
            public static final String ID = "example";
            public App() {
                IEventBus init = FMLJavaModLoadingContext.get().getModEventBus();
                Codecs.GENERATORS.register(init);
            }
        }
    """.trimIndent()

    private fun setup(h: String, e: String) {
        first.parent.createDirectories()
        entry.parent.createDirectories()
        first.writeText(h)
        entry.writeText(e)
    }

    private fun unchanged(h: String = holder, e: String = app) {
        setup(h, e)
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = gate.analyze(root)
        val wet = gate.apply(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), h + e)
        assertEquals(dry.refusals, wet.refusals)
        assertTrue(wet.changes.isEmpty())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    @Test fun preservesExistingDeferredSupplierAndRegistration() {
        val code = holder.replace("    ", "\t").replace("\n", "\r\n")
        setup(code, app)
        val dry = gate.analyze(root)
        assertEquals(code, first.readText())
        assertEquals(1, dry.changes.size, dry.refusals.toString())
        val result = gate.apply(root)
        assertEquals(dry.changes, result.changes)
        assertEquals(code.replace("core.registries.Registries", "core.Registry")
            .replace("Registries.CHUNK_GENERATOR", "Registry.CHUNK_GENERATOR_REGISTRY"), first.readText())
        assertEquals(app, entry.readText())
        assertTrue(gate.apply(root).changes.isEmpty())
    }

    @Test fun restrictsExactKeyAndExplicitTypedOwner() {
        for ((a, b) in listOf("extends ChunkGenerator" to "super ChunkGenerator",
            "net.minecraftforge.registries.DeferredRegister" to "foreign.DeferredRegister",
            "create(" to "createOptional(", "Registries.CHUNK_GENERATOR," to "other.CHUNK_GENERATOR,",
            "App.ID);" to "getId());", "App.ID);" to "App.ID); static Object Registry;",
            "() -> Terrain.CODEC" to "() -> choose(Terrain.CODEC)",
            "CHUNK_GENERATOR," to "CHUNK_GENERATOR.name(),",
            "GENERATORS.register" to "someOther.register",
            "public final class Codecs" to "public class Codecs extends Unknown",
            "import generators.Terrain;" to "import generators.*;"))
            unchanged(h = holder.replace(a, b))
    }

    @Test fun blocksEarlyReadsAndForgedBus() {
        for ((a, b) in listOf("App.ID" to "Alias.ID", "start;" to "start; import fake.Mod;",
            "public App()" to "static Object early = Codecs.GENERATORS; public App()",
            "init = FMLJavaModLoadingContext.get().getModEventBus()" to "init = elsewhere()",
            "Codecs.GENERATORS" to "init = other; Codecs.GENERATORS",
            "Codecs.GENERATORS" to "if (false) Codecs.GENERATORS",
            "Codecs.GENERATORS" to "entry.OTHER",
            "register(init)" to "register(other)"))
            unchanged(e = app.replace(a, b))
    }

    @Test fun rejectsSplitBindingsIncludingPeerSourceRoots() {
        val peer = root.resolve("src/test/java/Other.java")
        peer.parent.createDirectories()
        for (collision in listOf("package net.minecraft.core; class Registry {}",
            "package net.minecraft.core.registries; class Registries {}",
            "package net.minecraftforge.registries; class DeferredRegister {}",
            "package start; class String {}", "class Broken {",
            "package elsewhere; class Cold { Object r=bridge.Codecs.GENERATORS; }",
            "package elsewhere; class Cold { Object r=bridge.\\u0043odecs.GENERATORS; }",
            "package elsewhere; import static bridge.Codecs.*; class Other {}")) {
            peer.writeText(collision)
            unchanged()
            peer.deleteIfExists()
        }
    }

    @Test fun changesOnlyTheOwnerAndKeyTokens() {
        val text = holder.replace("Registries.CHUNK_GENERATOR", "Registries /* note */ . CHUNK_GENERATOR") + "\n// Registries.CHUNK_GENERATOR"
        setup(text, app)
        assertEquals(1, gate.apply(root).changes.size)
        assertEquals(text.replace("core.registries.Registries", "core.Registry")
            .replace("Registries /* note */ . CHUNK_GENERATOR", "Registry /* note */ . CHUNK_GENERATOR_REGISTRY"),
            first.readText())
        unchanged(h = holder.replace("core.registries", "core. /* preserve */ registries"))
    }

    @Test fun ignoresUnrelatedTextAndLongerKeys() {
        for (h in listOf(holder.replace("Registries.CHUNK_GENERATOR", "Registries.CHUNK_GENERATOR_OTHER"),
            "package local; class Notes { /* " + holder + " */ }",
            holder.replace("Registries.CHUNK_GENERATOR", "make(\"Registries.CHUNK_GENERATOR\")"))) {
            setup(h, app)
            val before = Forge1192JavaSources.snapshotWithPeers(root)
            val result = gate.apply(root)
            assertTrue(result.refusals.isEmpty() && result.changes.isEmpty(), h)
            assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        }
    }
}

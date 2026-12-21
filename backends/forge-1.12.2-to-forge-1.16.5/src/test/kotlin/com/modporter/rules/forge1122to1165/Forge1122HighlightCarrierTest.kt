package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The event remains an opaque callback parameter. No subscriptions, use sites or side rules. */
class Forge1122HighlightCarrierTest {
    @TempDir lateinit var root: Path
    private val file get() = root.resolve("src/main/java/example/Selector.java")
    private val lang get() = root.resolve("src/main/resources/assets/example/lang/en_us.lang")
    private val translated get() = lang.resolveSibling("en_us.json")
    private val body = """
        package example;
        import net.minecraft.world.World;
        import net.minecraft.util.math.BlockPos;
        import net.minecraftforge.client.event.DrawBlockHighlightEvent;
        public interface Selector {
            // DrawBlockHighlightEvent is deliberately mentioned in plain text.
            boolean inspect(World w, BlockPos p, DrawBlockHighlightEvent input);
        }
    """.trimIndent()

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StableProducerPass.API_ANNOTATIONS,
            Forge1122StableProducerPass.HIGHLIGHT_FORGE, Forge1122StableProducerPass.HIGHLIGHT_BUS,
            Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null },
            "Needs exact named SDKs, Forge universal, event bus and annotations")
        Files.createDirectories(file.parent)
        Files.createDirectories(lang.parent)
        Files.writeString(file, body)
        Files.writeString(lang, "example.block=Fixed\n")
    }

    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass(Forge1122StableProducerPass.DESCRIPTORS_MODE),
        Forge1122ProjectLanguagesPass("closed")))

    private fun reject(candidate: String) {
        Files.writeString(file, candidate)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), candidate)
        assertEquals(candidate, Files.readString(file))
        assertFalse(Files.exists(translated))
        assertTrue(Files.exists(lang))
    }

    @Test fun onlyDescriptorTypesChangeAndCommentsArePreserved() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(2, preview.changes.count { it.file == file })
        assertEquals(body, Files.readString(file))
        assertFalse(Files.exists(translated))
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(2, result.changes.count { it.file == file })
        assertTrue(Files.isRegularFile(translated))
        val expected = body.replace("event.DrawBlockHighlightEvent;", "event.DrawHighlightEvent;")
            .replace("DrawBlockHighlightEvent input", "DrawHighlightEvent input")
        assertEquals(expected, Files.readString(file))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
    }

    @Test fun notAnEventMigrationOrImplementationRule() {
        for (changed in listOf(
            body.replace("boolean inspect", "default boolean inspect").replace("input);", "input) { return true; }"),
            body.replace("boolean inspect", "static boolean inspect").replace("input);", "input) { return true; }"),
            body.replace("boolean inspect", "void inspect"),
            body.replace("boolean inspect", "DrawBlockHighlightEvent inspect"),
            body.replace("boolean inspect", "@Deprecated boolean inspect"),
            body.replace("public interface", "@Deprecated public interface"),
            body.replace("input);", "input); boolean enabled();"),
            body.replace("input);", "input) throws Exception;"),
            body.replace("Selector {", "Selector extends java.io.Serializable {")
        )) reject(changed)
    }

    @Test fun theCarrierCannotBeWidenedNarrowedOrReordered() {
        for (changed in listOf(
            body.replace("World w, BlockPos p", "BlockPos p, World w"),
            body.replace("World w, ", ""),
            body.replace("BlockPos p, ", ""),
            body.replace("input);", "input, int flags);"),
            body.replace("Event input", "Event[] input"),
            body.replace("Event input", "Event... input"),
            body.replace("DrawBlockHighlightEvent input", "Object input"),
            body.replace("DrawBlockHighlightEvent", "DrawHighlightEvent.HighlightBlock"),
            body.replace("DrawBlockHighlightEvent", "DrawHighlightEvent.HighlightEntity"),
            body.replace("World w", "@Deprecated World w"),
            body.replace("package example;", "package example; import javax.annotation.Nonnull;")
                .replace("World w", "@Nonnull World w")
        )) reject(changed)
    }

    @Test fun noAliasThroughAnotherCompilationUnit() {
        val sibling = file.parent.parent.resolve("net/minecraftforge/client/event/DrawHighlightEvent.java")
        Files.createDirectories(sibling.parent)
        Files.writeString(sibling, "package net.minecraftforge.client.event; public class DrawHighlightEvent {}")
        reject(body)
    }
}

package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122EnumDirectionTest {
    @TempDir lateinit var root: Path
    private val file get() = root.resolve("src/main/java/local/MapCode.java")
    private val lang get() = root.resolve("src/main/resources/assets/local/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val body = """
        package local;
        import net.minecraft.util.EnumFacing;
        public enum MapCode {
            FRONT, LATERAL, OTHER;
            public static MapCode from(EnumFacing face) {
                switch (face) {
                case WEST: return LATERAL;
                case NORTH: return FRONT;
                case EAST: return LATERAL;
                case DOWN: return null;
                default: return OTHER;
                }
            }
            public MapCode cycle() {
                switch (this) {
                case OTHER: return FRONT;
                default: return OTHER;
                }
            }
        }
    """.trimIndent()
    private val next = body.replace("EnumFacing", "Direction")
    private fun set(path: Path, source: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, source)
    }
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass(Forge1122StableProducerPass.FINITE_MODE), Forge1122ProjectLanguagesPass("closed")))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null },
            "Stable-39 source, both target projections and previous resource ABI required")
        set(file, body)
        set(lang, "local.map=Facing\n")
    }

    @Test fun preserveNonidenticalLabelsSharedReturnValuesAndExplicitFallback() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(body, Files.readString(file))
        assertFalse(Files.exists(json))
        val installed = pass().apply(root)
        assertEquals(2, installed.changes.count { it.file == file })
        assertEquals(next, Files.readString(file))
        assertTrue(Files.exists(json))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty(), again.refusals.toString())
    }

    @Test fun receiversComputationsAndFallThroughAreNotLiteralMaps() {
        for (candidate in listOf(
            body.replace("switch (face)", "switch (face.getOpposite())"),
            body.replace("switch (face)", "switch (EnumFacing.values()[face.ordinal()])"),
            body.replace("case WEST: return LATERAL;", "case WEST:"),
            body.replace("case EAST: return LATERAL;", "case EAST: return OTHER.cycle();"),
            body.replace("switch (this)", "switch (cycle())"),
            body.replace("FRONT, LATERAL, OTHER;", "FRONT, LATERAL, OTHER; private static int state;"),
            body.replace("import net.minecraft.util.EnumFacing;", "import net.minecraft.util.*;"),
        )) {
            set(file, candidate)
            val held = pass().apply(root)
            assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), candidate)
            assertEquals(candidate, Files.readString(file))
            assertFalse(Files.exists(json))
        }
    }

    @Test fun aPeerCanUseTheChangedDescriptorWithoutMentioningNativeNames() {
        set(file.resolveSibling("Observer.java"),
            "package local; class Observer { Object select() { return MapCode.from(null); } }")
        val held = pass().apply(root)
        assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), held.refusals.toString())
        assertFalse(Files.exists(json))
        assertEquals(body, Files.readString(file))
    }
}

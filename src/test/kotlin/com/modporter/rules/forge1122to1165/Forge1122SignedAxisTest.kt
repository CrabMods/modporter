package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A second declaration order proves local ordinal tables and native selectors independently. */
class Forge1122SignedAxisTest {
    @TempDir lateinit var root: Path
    private val frame get() = root.resolve("src/main/java/sample/axis/Pole.java")
    private val language get() = root.resolve("src/main/resources/assets/demo/lang/en_us.lang")
    private val converted get() = language.resolveSibling("en_us.json")
    private val original = """
        package sample.axis;
        import net.minecraft.util.EnumFacing;
        public enum Pole {
            TOP("u", EnumFacing.UP),
            RIGHT("e", EnumFacing.EAST),
            NEAR("n", EnumFacing.NORTH),
            BOTTOM("d", EnumFacing.DOWN),
            LEFT("w", EnumFacing.WEST),
            FAR("s", EnumFacing.SOUTH);
            public final String label;
            public final int h;
            public final int v;
            public final int depth;
            public final EnumFacing direction;
            private Pole(String code, EnumFacing face) {
                this.direction = face;
                this.label = code;
                this.h = face.getFrontOffsetX();
                this.depth = face.getFrontOffsetZ();
                this.v = face.getFrontOffsetY();
            }
            public static final Pole[] INDEX = values();
            private static final Pole[] INVERTED = { BOTTOM, LEFT, FAR, TOP, RIGHT, NEAR };
            private static final Pole[][] NORMAL = {
                        { null, NEAR, LEFT, null, FAR, RIGHT },
                        { FAR, null, TOP, NEAR, null, BOTTOM },
                        { RIGHT, BOTTOM, null, LEFT, TOP, null },
                        { null, FAR, RIGHT, null, NEAR, LEFT },
                        { NEAR, null, BOTTOM, FAR, null, TOP },
                        { LEFT, TOP, null, RIGHT, BOTTOM, null }
            };
            public static Pole normal(Pole a, Pole b) {
                return NORMAL[a.ordinal()][b.ordinal()];
            }
            public Pole normal(Pole other) { return normal(this, other); }
            public static Pole flip(Pole a) { return INVERTED[a.ordinal()]; }
            public Pole flip() { return flip(this); }
            public static Pole decode(EnumFacing input) {
                switch (input) {
                    case UP: return TOP;
                    case EAST: return RIGHT;
                    case NORTH: return NEAR;
                    case DOWN: return BOTTOM;
                    case WEST: return LEFT;
                    case SOUTH: return FAR;
                    default: throw new IllegalArgumentException(input.toString());
                }
            }
        }
    """.trimIndent() + "\n"

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.SERVER,
            Forge1122StockGeometryPass.CLIENT, Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
            .all { System.getenv(it) != null }, "Requires the named 2859 binary and both stock-side MCP projections")
        for (file in listOf(frame, language)) Files.createDirectories(file.parent)
        Files.writeString(frame, original)
        Files.writeString(language, "demo.pole=Pole\n")
    }

    private fun pass(mode: String = Forge1122StockGeometryPass.AXIS_MODE) =
        Forge1122ProjectResourcesPass.combine(listOf(
            Forge1122StockGeometryPass(mode), Forge1122ProjectLanguagesPass("closed")))

    private fun projected() = original.replace("EnumFacing", "Direction")
        .replace("getFrontOffsetX", "getXOffset")
        .replace("getFrontOffsetY", "getYOffset")
        .replace("getFrontOffsetZ", "getZOffset")

    private fun held(source: String) {
        Files.writeString(frame, source)
        val result = pass().apply(root)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(source, Files.readString(frame))
        assertEquals("demo.pole=Pole\n", Files.readString(language))
        assertFalse(Files.exists(converted))
    }

    @Test fun namedDirectionsAndAuthoredOrderSurviveBothSides() {
        val before = pass().analyze(root)
        assertTrue(before.refusals.isEmpty(), before.refusals.toString())
        assertEquals(13, before.changes.count { it.file == frame })
        assertEquals(original, Files.readString(frame))
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(projected(), Files.readString(frame))
        assertTrue(Files.isRegularFile(converted))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
        assertEquals(projected(), Files.readString(frame))
    }

    @Test fun zeroAndHandednessAreNotInterchangeable() {
        for ((before, after) in listOf(
            "{ null, NEAR, LEFT" to "{ NEAR, NEAR, LEFT",
            "{ null, NEAR, LEFT" to "{ null, FAR, LEFT",
            "{ BOTTOM, LEFT, FAR" to "{ TOP, LEFT, FAR",
            "private static final Pole[][]" to "public static final Pole[][]",
            "a.ordinal()][b.ordinal()" to "b.ordinal()][a.ordinal()",
            "normal(this, other)" to "normal(other, this)"
        )) held(original.replace(before, after))
    }

    @Test fun onlyDirectCompleteCoordinates() {
        for ((before, after) in listOf(
            "face.getFrontOffsetZ()" to "face.getFrontOffsetX()",
            "face.getFrontOffsetY()" to "face.getFrontOffsetY() * -1",
            "face.getFrontOffsetX()" to "EnumFacing.WEST.getFrontOffsetX()",
            "this.direction = face;" to "this.direction = face.getOpposite();",
            "face.getFrontOffsetX()" to "face./* source anchor */getFrontOffsetX()"
        )) held(original.replace(before, after))
    }

    @Test fun decoderMustInvertAllSixConstructorBindings() {
        for ((before, after) in listOf(
            "case UP: return TOP;" to "case UP: return BOTTOM;",
            "case DOWN: return BOTTOM;" to "",
            "switch (input)" to "switch (input.getOpposite())",
            "IllegalArgumentException" to "RuntimeException",
            "EnumFacing.SOUTH" to "EnumFacing.NORTH"
        )) held(original.replace(before, after))
    }

    @Test fun externalAndDynamicConsumersAreNotSilentlyPorted() {
        val consumer = frame.resolveSibling("Read.java")
        for (field in listOf(
            "Object selected = Pole.TOP.direction;",
            "int coordinate = Pole.FAR.depth;",
            "Class<?> type() throws Exception { return Class.forName(\"sample.axis.Pole\"); }",
            "native String identify();"
        )) {
            val input = "package sample.axis; class Read { $field }"
            Files.writeString(consumer, input)
            held(original)
            assertEquals(input, Files.readString(consumer))
        }
    }

    @Test fun targetOnlyGraphStillProvesTheTables() {
        held(projected().replace("face.getXOffset()", "face.getYOffset()"))
        held(projected().replace("{ null, NEAR, LEFT", "{ null, RIGHT, LEFT"))
    }
}

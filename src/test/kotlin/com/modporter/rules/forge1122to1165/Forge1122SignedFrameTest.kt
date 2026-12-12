package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122SignedFrameTest {
    @TempDir lateinit var root: Path
    private val axis get() = root.resolve("src/main/java/local/Polar.java")
    private val plane get() = axis.resolveSibling("Basis.java")
    private val resources get() = root.resolve("src/main/resources")
    private val at get() = resources.resolve("META-INF/accesstransformer.cfg")
    private val client get() = System.getProperty("modporter.test.direction.client")
    private val server get() = System.getProperty("modporter.test.direction.server")
    private val original = """
        package local;
        import net.minecraft.util.EnumFacing;
        public enum Polar {
            D("d", EnumFacing.DOWN), U("u", EnumFacing.UP),
            N("n", EnumFacing.NORTH), S("s", EnumFacing.SOUTH),
            W("w", EnumFacing.WEST), E("e", EnumFacing.EAST);
            public final String title;
            public final int a;
            public final int b;
            public final int c;
            public final EnumFacing nativeAxis;
            private Polar(String title, EnumFacing input) {
                this.title = title;
                this.nativeAxis = input;
                this.b = input.getFrontOffsetY();
                this.a = input.getFrontOffsetX();
                this.c = input.getFrontOffsetZ();
            }
            private static final Polar[][] PRODUCT = {
                { null, null, E, W, N, S },
                { null, null, W, E, S, N },
                { W, E, null, null, U, D },
                { E, W, null, null, D, U },
                { S, N, D, U, null, null },
                { N, S, U, D, null, null }
            };
            public static Polar vector(Polar u, Polar v) { return PRODUCT[u.ordinal()][v.ordinal()]; }
            public Polar normal(Polar v) { return vector(this, v); }
            public static Polar of(EnumFacing d) {
                switch (d) {
                    case NORTH: return N;
                    case WEST: return W;
                    case SOUTH: return S;
                    case EAST: return E;
                    case DOWN: return D;
                    case UP: return U;
                    default: throw new IllegalArgumentException(d.toString());
                }
            }
        }
    """.trimIndent() + "\n"
    private val basis = """
        package local;
        import com.google.common.collect.Table;
        import net.minecraft.util.EnumFacing;
        import com.google.common.collect.HashBasedTable;
        public final class Basis {
            public final EnumFacing a;
            public final EnumFacing aPrime;
            public final EnumFacing b;
            public final EnumFacing bPrime;
            public final EnumFacing c;
            public final EnumFacing cPrime;
            private Basis(EnumFacing x, EnumFacing y) {
                this.a = x;
                this.aPrime = x.getOpposite();
                this.b = y;
                this.bPrime = y.getOpposite();
                final Polar h = Polar.of(x);
                final Polar v = Polar.of(y);
                this.c = h.normal(v).nativeAxis;
                this.cPrime = v.normal(h).nativeAxis;
            }
            private static final Table<EnumFacing, EnumFacing, Basis> T = HashBasedTable.create();
            static {
                for (EnumFacing u : EnumFacing.VALUES) {
                    for (EnumFacing v : EnumFacing.VALUES) {
                        if (v.getAxis() != u.getAxis()) {
                            T.put(u, v, new Basis(u, v));
                        }
                    }
                }
            }
            public static Basis lookup(EnumFacing u, EnumFacing v) { return T.get(u, v); }
        }
    """.trimIndent() + "\n"

    @BeforeEach fun setup() {
        val paths = listOf(Forge1122StockGeometryPass.SERVER, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.GUAVA, Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(client != null && server != null && paths.all { System.getenv(it) != null },
            "Requires real 2859, stock MCP, Guava 21 and both native direction transforms")
        Files.createDirectories(axis.parent)
        Files.createDirectories(resources)
        Files.writeString(axis, original)
        Files.writeString(plane, basis)
    }

    private fun mapped(s: String) = s.replace("EnumFacing.VALUES", "Direction.BY_INDEX")
        .replace("EnumFacing", "Direction").replace("getFrontOffsetX", "getXOffset")
        .replace("getFrontOffsetY", "getYOffset").replace("getFrontOffsetZ", "getZOffset")

    private fun pass(oneSide: Boolean = false) = Forge1122StockGeometryPass(
        Forge1122StockGeometryPass.FRAME_MODE, atClient = client, atServer = if (oneSide) null else server)

    private fun reject(rules: Forge1122StockGeometryPass = pass()) {
        val before = listOf(axis, plane, at).associateWith { if (Files.exists(it)) Files.readString(it) else null }
        val result = rules.apply(root)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), result.toString())
        before.forEach { (p, contents) ->
            if (contents == null) assertFalse(Files.exists(p)) else assertEquals(contents, Files.readString(p))
        }
    }

    @Test fun nativeTableAndTwoOwnersCommitTogether() {
        val preview = pass().analyze(root)
        assertEquals(31, preview.changes.size, preview.refusals.toString())
        assertFalse(Files.exists(at.parent))
        assertEquals(original, Files.readString(axis))
        assertEquals(basis, Files.readString(plane))
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(13, result.changes.count { it.file == axis })
        assertEquals(17, result.changes.count { it.file == plane })
        assertEquals(mapped(original), Files.readString(axis))
        assertEquals(mapped(basis), Files.readString(plane))
        assertEquals(StockDirectionDirective.TEXT, Files.readString(at))
        val repeat = pass().apply(root)
        assertTrue(repeat.changes.isEmpty() && repeat.refusals.isEmpty(), repeat.toString())
    }

    @Test fun aDetachedAliasOrWrongOrientationRefusesTheWholeSet() {
        for ((before, after) in listOf(
            "EnumFacing.VALUES" to "EnumFacing.values()",
            "h.normal(v)" to "v.normal(h)",
            "Polar.of(y)" to "Polar.of(x)",
            "this.bPrime = y" to "this.bPrime = x",
            "new Basis(u, v)" to "new Basis(v, u)",
            "T.get(u, v)" to "T.get(v, u)",
            "v.getAxis() !=" to "v.getAxis() =="
        )) {
            Files.writeString(plane, basis.replace(before, after))
            reject()
        }
    }

    @Test fun aBadProducerOrOpaqueConsumerCannotLeakAnAccessChange() {
        Files.writeString(axis, original.replace("return E;", "return W;"))
        reject()
        Files.writeString(axis, original)
        Files.writeString(plane.resolveSibling("Read.java"),
            "package local; class Read { Object read(Basis m) { return m.c; } }")
        reject()
    }

    @Test fun requireBothTransformedInputsAndAnExactResource() {
        reject(pass(oneSide = true))
        Files.createDirectories(at.parent)
        Files.writeString(at, StockDirectionDirective.TEXT + "# hand edits\n")
        reject()
    }

    @Test fun mappedInputsCannotAcquireAccessOrHideAnEditedTable() {
        Files.writeString(axis, mapped(original))
        Files.writeString(plane, mapped(basis))
        reject()
        Files.createDirectories(at.parent)
        Files.writeString(at, StockDirectionDirective.TEXT)
        Files.writeString(plane, mapped(basis).replace("Direction.BY_INDEX", "Direction.values()"))
        reject()
    }
}

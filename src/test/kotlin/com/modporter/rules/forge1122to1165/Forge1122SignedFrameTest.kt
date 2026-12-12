package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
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

    private class Late(private val afterWrite: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val name = "Read-only rotation companion"
        override val order = 180
        override val scopes = listOf(Scope("test.after-rotation") {
            Plan(emptyList(), null, { installed, _ -> if (installed) afterWrite() }, { it() })
        })
    }

    @Nested
    inner class Rotation {
        private val path get() = axis.resolveSibling("Pose.java")
        private val constants = listOf("UD", "NS", "EW").flatMap { u ->
            u.flatMap { i ->
                listOf("UD", "NS", "EW").filterNot { it == u }.flatMap { v ->
                    v.map { j -> "$i$j(Polar.$i, Polar.$j)" }
                }
            }
        }.joinToString(", ")
        private val pose = """
            package local;
            import java.util.Locale;
            import net.minecraft.util.IStringSerializable;
            import net.minecraft.util.EnumFacing;
            import com.google.common.base.Preconditions;
            import javax.vecmath.Matrix4f;
            import javax.vecmath.Matrix3f;
            import gnu.trove.map.TIntObjectMap;
            import gnu.trove.map.hash.TIntObjectHashMap;
            public enum Pose implements IStringSerializable {
                $constants;
                public final Polar u, v, w;
                private final EnumFacing[] out = new EnumFacing[EnumFacing.values().length];
                private final EnumFacing[] in = new EnumFacing[EnumFacing.values().length];
                private final String id;
                private final Matrix3f center;
                private final Matrix4f corner;
                private static final TIntObjectMap<Pose> all = new TIntObjectHashMap<>();
                static {
                    for (Pose a : values()) Preconditions.checkState(all.put(a.ordinal(), a) == null);
                }
                private Pose(Polar s, Polar t) {
                    this.u = s;
                    this.v = t;
                    this.w = s.normal(t);
                    pair(EnumFacing.EAST, s.nativeAxis);
                    pair(EnumFacing.UP, t.nativeAxis);
                    pair(EnumFacing.SOUTH, w.nativeAxis);
                    this.id = name().toLowerCase(Locale.ROOT);
                    this.center = new Matrix3f(u.a, v.a, w.a, u.b, v.b, w.b, u.c, v.c, w.c);
                    this.corner = new Matrix4f();
                    this.corner.set(this.center);
                }
                private void entry(EnumFacing a, EnumFacing b) {
                    out[a.ordinal()] = b;
                    in[b.ordinal()] = a;
                }
                private void pair(EnumFacing a, EnumFacing b) {
                    entry(a, b);
                    entry(a.getOpposite(), b.getOpposite());
                }
                public EnumFacing toWorld(EnumFacing x) { return out[x.ordinal()]; }
                public EnumFacing toLocal(EnumFacing x) { return in[x.ordinal()]; }
                public EnumFacing plusX() { return toWorld(EnumFacing.EAST); }
                public EnumFacing plusY() { return toWorld(EnumFacing.UP); }
                public EnumFacing plusZ() { return toWorld(EnumFacing.SOUTH); }
                public EnumFacing minusX() { return toWorld(EnumFacing.WEST); }
                public EnumFacing minusY() { return toWorld(EnumFacing.DOWN); }
                public EnumFacing minusZ() { return toWorld(EnumFacing.NORTH); }
                @Override
                public String getName() { return id; }
            }
        """.trimIndent() + "\n"

        private fun all() = Forge1122StockGeometryPass(
            Forge1122StockGeometryPass.ROTATION_AT, atClient = client, atServer = server)
        private fun only() = Forge1122StockGeometryPass(
            Forge1122StockGeometryPass.ROTATION, atClient = null, atServer = null)
        private fun mappedPose() = mapped(pose).replace("    public String getName()",
            "    public String getString() { return getName(); }\n    public String getName()")

        @BeforeEach fun writePose() {
            assumeTrue(listOf(Forge1122StockGeometryPass.TROVE, Forge1122StockGeometryPass.VECMATH)
                .all { System.getenv(it) != null }, "Requires pinned Trove 3.0.3 and Vecmath 1.5.2")
            Files.writeString(path, pose)
        }

        @Test fun retainTheOldPublicGetterAndImplementTheNewOne() {
            val preview = all().analyze(root)
            assertTrue(preview.refusals.isEmpty() && preview.changes.size == 62, preview.toString())
            assertEquals(pose, Files.readString(path))
            assertFalse(Files.exists(at))
            val result = all().apply(root)
            assertEquals(31, result.changes.count { it.file == path }, result.toString())
            assertTrue(result.refusals.isEmpty())
            assertEquals(mappedPose(), Files.readString(path))
            assertEquals(mapped(original), Files.readString(axis))
            assertEquals(mapped(basis), Files.readString(plane))
            assertEquals(StockDirectionDirective.TEXT, Files.readString(at))
            val second = all().apply(root)
            assertTrue(second.refusals.isEmpty() && second.changes.isEmpty(), second.toString())
        }

        @Test fun standaloneRotationDoesNotChangeResources() {
            reject(only())
            assertEquals(pose, Files.readString(path))
            Files.delete(plane)
            reject(all())
            val result = only().apply(root)
            assertTrue(result.refusals.isEmpty() && result.changes.size == 44, result.toString())
            assertEquals(mappedPose(), Files.readString(path))
            assertFalse(Files.exists(at.parent))
        }

        @Test fun requireAllTwentyFourDistinctPerpendicularPairs() {
            for (value in listOf("Polar.U, Polar.D", "Polar.U, Polar.S", "Polar.U, Polar.U")) {
                val bad = pose.replace("UN(Polar.U, Polar.N)", "UN($value)")
                assertNotEquals(bad, pose)
                Files.writeString(path, bad)
                reject(all())
                assertEquals(bad, Files.readString(path))
            }
        }

        @Test fun unprovedIndicesOppositesSerializersAndConsumersPreventEveryEdit() {
            for ((before, after) in listOf(
                "s.normal(t)" to "t.normal(s)",
                "t.nativeAxis" to "s.nativeAxis",
                "entry(a, b)" to "entry(b, a)",
                "a.getOpposite(), b.getOpposite()" to "b.getOpposite(), a.getOpposite()",
                "in[b.ordinal()]" to "in[a.ordinal()]",
                "new EnumFacing[EnumFacing.values().length]" to "new EnumFacing[6]",
                "return in[x.ordinal()];" to "return out[x.ordinal()];",
                "return toWorld(EnumFacing.NORTH);" to "return toLocal(EnumFacing.NORTH);",
                "return toWorld(EnumFacing.WEST);" to "return toWorld(EnumFacing.EAST);",
                "return id;" to "return id + name();",
                "this.corner.set(this.center);" to "this.corner.set(this.center); plusX();",
                "@Override" to "public String getString() { return id; } @Override"
            )) {
                val bad = pose.replace(before, after)
                assertNotEquals(bad, pose)
                Files.writeString(path, bad)
                reject(all())
                assertEquals(bad, Files.readString(path))
            }
        }

        @Test fun rejectAFalseForwarderEvenInAnAlreadyTranslatedGraph() {
            Files.createDirectories(at.parent)
            Files.writeString(at, StockDirectionDirective.TEXT)
            Files.writeString(axis, mapped(original))
            Files.writeString(plane, mapped(basis))
            val bad = mappedPose().replace("return getName();", "return name();")
            Files.writeString(path, bad)
            reject(all())
            assertEquals(bad, Files.readString(path))
        }

        @Test fun rollbackEveryWriteIfTheRestOfTheModuleChanged() {
            val peer = axis.resolveSibling("Other.java")
            val revised = "package local; final class Other { int revised; }"
            Files.writeString(peer, "package local; final class Other {}")
            var written = false
            val check = Late {
                assertEquals(mappedPose(), Files.readString(path))
                assertEquals(mapped(original), Files.readString(axis))
                assertEquals(mapped(basis), Files.readString(plane))
                assertEquals(StockDirectionDirective.TEXT, Files.readString(at))
                Files.writeString(peer, revised)
                written = true
            }
            val result = Forge1122ProjectResourcesPass.combine(listOf(all(), check)).apply(root)
            assertTrue(written && result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
            assertEquals(pose, Files.readString(path))
            assertEquals(original, Files.readString(axis))
            assertEquals(basis, Files.readString(plane))
            assertEquals(revised, Files.readString(peer))
            assertFalse(Files.exists(at))
        }
    }
}

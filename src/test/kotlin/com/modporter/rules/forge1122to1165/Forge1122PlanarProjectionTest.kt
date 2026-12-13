package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122PlanarProjectionTest {
    @TempDir lateinit var root: Path
    private val uv get() = root.resolve("src/main/java/local/Patch.java")
    private val matrix get() = uv.resolveSibling("Linear.java")
    private val at get() = root.resolve("src/main/resources/META-INF/accesstransformer.cfg")
    private val client get() = System.getProperty("modporter.test.direction.client")
    private val server get() = System.getProperty("modporter.test.direction.server")
    private val linear = """
        package local;
        class Linear {
            double a = 1, b, c, d = 1;
            static Linear eye() { return new Linear(); }
            double x(double s, double t) { return a*s + b*t; }
            double y(double s, double t) { return c*s + d*t; }
        }
    """.trimIndent() + "\n"
    private val original = """
        package local;
        import com.google.common.collect.Maps;
        import java.util.EnumMap;
        import java.util.Map;
        import net.minecraft.util.EnumFacing;
        import net.minecraft.util.math.Vec3d;
        public final class Patch {
            public static class Sample {
                public final double a, b, n;
                Sample(double a, double b, double n) { this.a=a; this.b=b; this.n=n; }
            }
            public static class Setup {
                private final Map<EnumFacing, Linear> maps = Maps.newEnumMap(EnumFacing.class);
                private Setup() {
                    for (EnumFacing axis : EnumFacing.VALUES) maps.put(axis, Linear.eye());
                }
                public Patch snapshot() {
                    final EnumMap<EnumFacing, Linear> back = Maps.newEnumMap(maps);
                    return new Patch(maps, back);
                }
            }
            private final Map<EnumFacing, Linear> fwd, rev;
            private Patch(Map<EnumFacing, Linear> p, Map<EnumFacing, Linear> q) {
                this.fwd=p;
                this.rev=q;
            }
            public static Setup start() { return new Setup(); }
            public Sample sample(EnumFacing axis, double i, double j, double k) {
                final double u, v, h;
                switch (axis) {
                    case NORTH: u=i; v=j; h=-k; break;
                    case SOUTH: u=i; v=j; h=k; break;
                    case DOWN: u=i; v=k; h=-j; break;
                    case UP: u=i; v=k; h=j; break;
                    case WEST: u=k; v=j; h=-i; break;
                    case EAST: u=k; v=j; h=i; break;
                    default: throw new IllegalArgumentException(axis.toString());
                }
                final Linear m = fwd.get(axis);
                return new Sample(m.x(u,v), m.y(u,v), h);
            }
            public Vec3d make(EnumFacing axis, double u, double v, double h) {
                final Linear m = rev.get(axis);
                final double s = m.x(u,v), t = m.y(u,v);
                final double i, j, k;
                switch (axis) {
                    case EAST: i=h; j=t; k=s; break;
                    case NORTH: i=s; j=t; k=-h; break;
                    case SOUTH: i=s; j=t; k=h; break;
                    case WEST: i=-h; j=t; k=s; break;
                    case DOWN: i=s; j=-h; k=t; break;
                    case UP: i=s; j=h; k=t; break;
                    default: throw new IllegalArgumentException(axis.toString());
                }
                return new Vec3d(i, j, k);
            }
        }
    """.trimIndent() + "\n"

    @BeforeEach fun setup() {
        val pins = listOf(Forge1122StockGeometryPass.SERVER, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.GUAVA, Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(client != null && server != null && pins.all { System.getenv(it) != null },
            "Requires real 2859, stock MCP, Guava 21 and both native direction transforms")
        Files.createDirectories(uv.parent)
        Files.createDirectories(at.parent.parent)
        Files.writeString(uv, original)
        Files.writeString(matrix, linear)
    }

    private fun pass() = Forge1122StockGeometryPass(Forge1122StockGeometryPass.PLANAR_MODE,
        atClient = client, atServer = server)

    private fun reject() {
        val before = listOf(uv, matrix, at).associateWith { if (Files.exists(it)) Files.readString(it) else null }
        val result = pass().apply(root)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), result.toString())
        before.forEach { (path, data) ->
            if (data == null) assertFalse(Files.exists(path)) else assertEquals(data, Files.readString(path))
        }
    }

    private fun mapped(): String = original.replace("EnumFacing.VALUES", "Direction.BY_INDEX")
        .replace("EnumFacing", "Direction").replace("math.Vec3d", "math.vector.Vector3d")
        .replace("Vec3d", "Vector3d").replace("Vector3d(i, j, k)",
            "Vector3d(i == 0.0D ? 0.0D : i, j == 0.0D ? 0.0D : j, k == 0.0D ? 0.0D : k)")

    @Test fun projectionIsAtomicAndIdempotent() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertFalse(Files.exists(at))
        assertEquals(original, Files.readString(uv))
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(preview.changes.size, result.changes.size)
        assertEquals(StockDirectionDirective.TEXT, Files.readString(at))
        assertEquals(mapped(), Files.readString(uv))
        assertEquals(linear, Files.readString(matrix))
        val second = pass().apply(root)
        assertTrue(second.refusals.isEmpty() && second.changes.isEmpty(), second.toString())
    }
    @Test fun preserveTheSharedArrayAndTotalSwitch() {
        for ((before, after) in listOf(
            "EnumFacing.VALUES" to "EnumFacing.values()",
            "EnumFacing.VALUES" to "EnumFacing.VALUES.clone()",
            "case NORTH: u=i; v=j; h=-k; break;" to "",
            "case EAST: i=h; j=t; k=s; break;" to "",
            "return new Vec3d(i, j, k)" to "return new Vec3d(i, i, k)"
        )) {
            Files.writeString(uv, original.replace(before, after))
            reject()
        }
    }

    @Test fun noImplicitArgumentDuplication() {
        for (input in listOf("i + 0.0", "Math.abs(i)", "(i)", "i /* leave */ + Math.ulp(i)", "u", "new Double(u)")) {
            Files.writeString(uv, original.replace("Vec3d(i,", "Vec3d($input,"))
            reject()
        }
    }

    @Test fun canonicalizationIsRecheckedOnRerun() {
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        for (replacement in listOf("i", "i == 0.0D ? -0.0D : i", "i == 0.0D ? 0.0D : u")) {
            Files.writeString(uv, mapped().replace("i == 0.0D ? 0.0D : i", replacement))
            reject()
        }
    }

    @Test fun unknownCompanionAndClientCodeAreNotSilentlyRebound() {
        Files.writeString(matrix, linear.replace("return new Linear();", "System.nanoTime(); return new Linear();"))
        reject()
        Files.writeString(matrix, linear)
        Files.writeString(uv.resolveSibling("Consumer.java"),
            "package local; class Consumer { Object read() { return Patch.start(); } }")
        reject()
    }
}

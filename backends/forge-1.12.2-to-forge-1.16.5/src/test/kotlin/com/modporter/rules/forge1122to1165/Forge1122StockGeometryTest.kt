package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122StockGeometryTest {
    @TempDir lateinit var root: Path
    private val java get() = root.resolve("src/main/java/sample")
    private val carrier get() = java.resolve("Point.java")
    private val heading get() = java.resolve("Heading.java")
    private val helper get() = java.resolve("Messages.java")
    private val other get() = java.resolve("Child.java")
    private val language get() = root.resolve("src/main/resources/assets/sample/lang/en_us.lang")
    private val json get() = language.resolveSibling("en_us.json")
    private val point = """
        package sample;
        import net.minecraft.util.math.MathHelper;
        import net.minecraft.util.math.Vec3d;
        public final class Point {
            final int first, middle, last;
            public Point(Vec3d input) { this(input.x, input.y, input.z); }
            Point(double a, double b, double c) {
                this.first = MathHelper.floor(a);
                this.middle = MathHelper.floor(b);
                this.last = MathHelper.floor(c);
            }
            public Vec3d fresh() { return new Vec3d(first, middle, last); }
        }
    """.trimIndent()
    private val direction = """
        package sample;
        import net.minecraft.util.EnumFacing;
        import net.minecraft.util.math.Vec3i;
        enum Heading {
            ABOVE(EnumFacing.UP), BELOW(EnumFacing.DOWN);
            final int height;
            Heading(EnumFacing facing) {
                final Vec3i offset = facing.getDirectionVec();
                height = offset.getY();
            }
        }
    """.trimIndent()
    private val messages = """
        package sample;
        import net.minecraft.util.text.translation.I18n;
        public final class Messages {
            public static String text(String key) { return I18n.translateToLocal(key); }
        }
    """.trimIndent()
    private fun write(path: Path, text: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }
    private fun stock() = Forge1122StockGeometryPass(Forge1122StockGeometryPass.MODE)
    private class Late(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val name = "Change a read-only peer"
        override val order = 180
        override val scopes = listOf(Scope("test.late-peer") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }
    private fun together(labels: Boolean = true, late: (() -> Unit)? = null) =
        Forge1122ProjectResourcesPass.combine(listOfNotNull(stock(),
            if (labels) Forge1122CommonTranslationPass(Forge1122CommonTranslationPass.MODE) else null,
            Forge1122ProjectLanguagesPass("closed"), late?.let(::Late)))

    @BeforeEach fun setup() {
        val pins = listOf(Forge1122StockGeometryPass.SERVER, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.GUAVA, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            CommonTranslationAbi.SERVER, Forge1122ProjectVariantsPass.NEW_CLIENT)
        assumeTrue(pins.all { System.getenv(it) != null }, "Pinned original and unpatched stock projections required")
        write(carrier, point)
        write(heading, direction)
        write(other, "package sample; class Child {}")
        write(helper, messages)
        write(language, "sample.test=Sample\n")
    }

    @Test fun eachCompilerSeesTheWholeProjectionBeforeTheSharedTransaction() {
        val gated = together(labels = false).apply(root)
        assertTrue(gated.refusals.any { it.reason.contains("Target geometry attribution") })
        assertEquals(point, Files.readString(carrier))
        assertFalse(Files.exists(json))
        val roles = together()
        val preview = roles.analyze(root)
        assertEquals(13, preview.changes.size, preview.refusals.toString())
        assertEquals(messages, Files.readString(helper))
        assertFalse(Files.exists(json))
        val result = roles.apply(root)
        assertTrue(result.refusals.isEmpty())
        assertEquals(4, result.changes.count { it.file == carrier })
        assertEquals(6, result.changes.count { it.file == heading })
        assertEquals(point.replace(".math.Vec3d", ".math.vector.Vector3d").replace("Vec3d", "Vector3d"),
            Files.readString(carrier))
        assertEquals(direction.replace(".math.Vec3i", ".math.vector.Vector3i").replace("EnumFacing", "Direction")
            .replace("Vec3i", "Vector3i"), Files.readString(heading))
        assertTrue(Files.readString(helper).contains("LanguageMap.getInstance()"))
        assertTrue(Files.exists(json))
        val next = roles.apply(root)
        assertTrue(next.changes.isEmpty() && next.refusals.isEmpty())
    }

    @Test fun latePeerMutationUndoesEveryOwnedJavaAndResourcePath() {
        var entered = false
        val revised = "package sample; class Child { int fresh; }"
        val result = together {
            assertTrue(Files.readString(carrier).contains(".vector.Vector3d"))
            assertTrue(Files.readString(heading).contains("Direction.DOWN"))
            assertTrue(Files.readString(helper).contains("LanguageMap.getInstance()"))
            assertTrue(Files.exists(json))
            write(other, revised)
            entered = true
        }.apply(root)
        assertTrue(entered && result.changes.isEmpty() && result.refusals.isNotEmpty())
        assertEquals(revised, Files.readString(other))
        assertEquals(point, Files.readString(carrier))
        assertEquals(direction, Files.readString(heading))
        assertEquals(messages, Files.readString(helper))
        assertFalse(Files.exists(json))
    }

    private fun hold(path: Path, code: String) {
        write(path, code)
        val result = together().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), code)
        assertEquals(code, Files.readString(path))
        assertEquals(messages, Files.readString(helper))
        assertFalse(Files.exists(json))
    }

    @Test fun floatingArgumentsReorderedReadersAndUnprovedFloorDelegationAreNotTokenRenames() {
        for (bad in listOf(
            point.replace("Vec3d(first,", "Vec3d(-0.0,"),
            point.replace("Vec3d(first,", "Vec3d((double) first,"),
            point.replace("input.x, input.y", "input.y, input.x"),
            point.replace("MathHelper.floor(a)", "(int) Math.floor(a)"),
            point.replace("MathHelper.floor(c)", "MathHelper.floor(a)"),
            point.replace("input.x,", "-input.x,"),
            point.replace("public Vec3d fresh", "public Object another() { return fresh().getClass(); } public Vec3d fresh"),
        )) hold(carrier, bad)
    }

    @Test fun enumConstructionAndBorrowedVectorRemainLocalAndLiteral() {
        for (bad in listOf(
            direction.replace("EnumFacing.DOWN", "null"),
            direction.replace("final Vec3i", "Vec3i"),
            direction.replace("height =", "Object escape = offset; height ="),
            direction.replace("height =", "Object escape = facing.getDirectionVec(); height ="),
            direction.replace("height =", "Object escape = facing; height ="),
            direction.replace("height =", "int hash = offset.hashCode(); height ="),
        )) hold(heading, bad)
    }

    @Test fun markerlessPeersMustNotObserveAChangedGeometryBoundary() {
        for (body in listOf(
            "Object use(Point p) { return p.fresh(); }",
            "String name(Point p) { return p.fresh().getClass().getName(); }",
            "Point read() { return new Point(null); }",
            "java.util.function.Function<Point,Object> get() { return Point::fresh; }",
        )) hold(other, "package sample; class Child { " + body + " }")
    }

    @Test fun exactBindingsExcludeShadowOwnersAndDifferentArtifacts() {
        for (name in listOf("net.minecraft.util.math.Vec3d", "net.minecraft.util.math.vector.Vector3d",
            "net.minecraft.util.Direction", "com.google.common.collect.Maps")) {
            hold(other, "package " + name.substringBeforeLast('.') + "; class " + name.substringAfterLast('.') + " {}")
        }
        val swapped = Forge1122StockGeometryPass(Forge1122StockGeometryPass.MODE,
            server = System.getenv(Forge1122StockGeometryPass.CLIENT))
        assertTrue(swapped.apply(root).refusals.isNotEmpty())
        assertEquals(point, Files.readString(carrier))
    }

    @Test fun earlierForgeWritersRemainSeparateFromTheClosedProfile() {
        val geometry = Forge1122StockGeometryPass.ENV
        val named = Forge1122NativeVectorBlockFloorPass.TARGET_ENV
        Forge1122StockGeometryPass.requireOneWriterProfile(setOf(named))
        Forge1122StockGeometryPass.requireOneWriterProfile(setOf(geometry, Forge1122CommonTranslationPass.ENV))
        assertThrows(IllegalArgumentException::class.java) {
            Forge1122StockGeometryPass.requireOneWriterProfile(setOf(geometry, named))
        }
    }
}

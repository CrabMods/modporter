package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192PoseMatrixFlowTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192PoseMatrixFlow
    private val from = "org.joml.Matrix4f"
    private val target = "com.mojang.math.Matrix4f"
    private val route = """
        package draw;
        import com.mojang.blaze3d.vertex.VertexConsumer;
        import org.joml.Matrix4f; // preserve this
        import com.mojang.blaze3d.vertex.PoseStack;
        public final class Line {
            public static void submit(PoseStack stack, VertexConsumer writer, float u, float v) {
                final Matrix4f m = stack.last().pose();
                relay(writer, m, v, u);
                point(writer, m, u, v);
            }
            private static void relay(VertexConsumer sink, Matrix4f value, float a, float b) {
                point(sink, value, b, a);
            }
            private static void point(VertexConsumer sink, Matrix4f frame, float x, float y) {
                sink.vertex(frame, y, x, x).endVertex();
            }
        }
    """.trimIndent()
    private fun file(path: String, content: String): Path = root.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(content)
    }

    private fun check(source: String, accept: Boolean = false, unrelated: Boolean = false) {
        val path = file("src/main/java/draw/Line.java", source)
        val preview = pass.analyze(root)
        assertEquals(source, path.readText())
        val applied = pass.apply(root)
        assertEquals(preview.refusals, applied.refusals)
        assertEquals(preview.changes, applied.changes)
        if (accept) {
            assertTrue(applied.refusals.isEmpty())
            val edit = applied.changes.single()
            assertEquals(from to target, edit.before to edit.after)
            assertEquals(source.replace(from, target), path.readText())
            assertTrue(pass.apply(root).changes.isEmpty())
        } else {
            assertTrue(applied.changes.isEmpty())
            assertEquals(source, path.readText())
            if (unrelated) assertTrue(applied.refusals.isEmpty())
            else assertEquals(pass.registeredRuleIds.single(), applied.refusals.single().ruleId)
        }
    }

    @Test fun importOnlyDespiteRelaysAndRepeatedCoordinates() {
        check(route.replace("\n", "\r\n"), accept = true)
    }

    @Test fun directOnly() {
        val direct = route.substringBefore("relay(writer") +
            "writer.vertex(m, u, v, u).endVertex();\n    }\n}"
        check(direct, accept = true)
    }

    @Test fun noExternalUseOrArithmetic() {
        for (extra in listOf("keep(m);", "Object copy = m;", "m.identity();", "m = stack.last().pose();"))
            check(route.replace("relay(writer", "$extra relay(writer"))
        check(route.replace("y, x, x", "y, x, x + y"))
        check(route.replace("y, x, x", "y, x, nested()"))
        check(route.replace(".endVertex()", ".color(0).endVertex()"))
        check(route.replace("point(sink, value", "point(sink, null"))
    }

    @Test fun inheritanceTypeVariablesAndNestedDeclarations() {
        for (suffix in listOf(" extends Base", " implements Runnable", "<Matrix4f>"))
            check(route.replace("class Line", "class Line$suffix"))
        check(route.replace("void relay", "<VertexConsumer> void relay"))
        check(route.replace("class Line {", "class Line { static class Matrix4f {}"))
        check(route.replace("private static void point", "public static void point"))
        check(route.replace("float x, float y", "float x, double y"))
        check(route.replace("import org.joml", "import other.*;\nimport org.joml"))
    }

    @Test fun cyclesOrUnresolvedHelperOverloads() {
        check(route.replace("point(sink, value", "relay(sink, value"))
        check(route.replace("relay(writer, m", "point(writer, m"))
        check(route.replace("void relay", "void point"))
        check(route.replace("point(sink, value, b, a)", "point(sink, value, b)"))
        check(route.replace("point(sink, value", "Line.point(sink, value"))
    }

    @Test fun sourceAndDestinationMustBothBelongToTheSdk() {
        for (owner in listOf("com.mojang.math", "org.joml")) {
            file("src/test/java/Elsewhere.java", "package $owner; class Matrix4f {}")
            check(route)
        }
    }

    @Test fun peerDispatchIsNotProvenByImports() {
        file("src/test/java/Adapter.java", """
            package other;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import org.joml.Matrix4f;
            abstract class Adapter implements VertexConsumer {
                public VertexConsumer vertex(Matrix4f p, float a, float b, float c) { return this; }
            }
        """.trimIndent())
        check(route)
    }

    private fun nestedRelay(): Path {
        file("src/support/lines/settings.gradle", "rootProject.name = 'lines'")
        file("src/support/lines/build.gradle", "// witness only")
        return file("src/support/lines/src/main/java/draw/Relay.java", route.replace("class Line", "class Relay"))
    }

    @Test fun equallyTypedNestedRelayIsReadOnly() {
        val relay = nestedRelay()
        val before = relay.readText()
        check(route, accept = true)
        assertEquals(before, relay.readText())
    }

    @Test fun nestedTestAncestorDispatchHoldsTheWholeFamily() {
        val relay = nestedRelay()
        val before = relay.readText()
        val source = """
            package other;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import org.joml.Matrix4f;
            abstract class Parent implements VertexConsumer {
                public VertexConsumer vertex(Matrix4f f, float x, float y, float z) { return this; }
            }
            abstract class Child extends Parent {}
        """.trimIndent()
        val peer = file("src/support/lines/src/test/java/other/Child.java", source)
        check(route)
        assertEquals(source, peer.readText())
        assertEquals(before, relay.readText())
    }

    @Test fun nestedOwnerConflictsAreNotProvedByFilenames() {
        nestedRelay()
        for (owner in listOf("com.mojang.math", "org.joml")) {
            val source = "package $owner; class Matrix4f {}"
            val peer = file("src/support/lines/src/test/java/other/Decoy.java", source)
            check(route)
            assertEquals(source, peer.readText())
        }
    }

    @Test fun anUnwitnessedNestedLanguageNeverOpensTheGraph() {
        val relay = nestedRelay()
        val before = relay.readText()
        file("src/support/lines/src/test/kotlin/Extra.kt", "class Extra")
        check(route, unrelated = true)
        assertEquals(before, relay.readText())
    }

    @Test fun oneOpenOwnerStopsTheWholeEdit() {
        val open = route.replace("class Line", "class Open extends Parent")
        val other = file("src/main/java/draw/Open.java", open)
        check(route)
        assertEquals(open, other.readText())
    }

    @Test fun commentsAmbiguousImportTextAndUntypedLocals() {
        check(route.replace("org.joml.Matrix4f;", "org.joml.Matrix4f; // org.joml.Matrix4f"))
        check(route.replace("Matrix4f m =", "var m ="), unrelated = true)
        check(route.replace("stack.last().pose()", "arbitrary()"), unrelated = true)
        check("package draw; /* $from vertex pose */ class Line {}", unrelated = true)
    }
}

package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192GameTestAssertionsTest {
    @TempDir lateinit var root: Path
    private val gate = Forge1192GameTestAssertions
    private val source get() = root.resolve("src/main/java")
    private val file get() = source.resolve("sample/Checks.java")
    private val call = "context.assertTrue(condition(), describe());"
    private val code = """
        package sample;
        import net.minecraft.gametest.framework.GameTest;
        import net.minecraft.gametest.framework.GameTestHelper;
        import net.minecraftforge.gametest.GameTestHolder;
        @GameTestHolder("sample")
        public final class Checks {
            static boolean condition() { return true; }
            static String describe() { throw new IllegalStateException(); }
            @GameTest(template = "empty")
            public static void runCheck(GameTestHelper context) {
                $call
                relay(context);
            }
            private static void relay(GameTestHelper resource) {
                if (condition()) resource.assertFalse(false, "text");
            }
        }
    """.trimIndent()

    private fun put(path: Path, value: String) {
        path.parent.createDirectories()
        path.writeText(value)
    }

    private fun reject(value: String) {
        put(file, value)
        val before = Forge1192JavaSources.readSources(root)
        val dry = gate.analyze(root)
        val wet = gate.apply(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), value)
        assertEquals(dry.refusals, wet.refusals)
        assertTrue(wet.changes.isEmpty())
        assertEquals(before, Forge1192JavaSources.readSources(root))
    }

    @Test fun preservesExpressionsAndPublishesOneTypedCheckPerOwner() {
        val before = code.replace("    ", "\t").replace("\n", "\r\n")
        put(file, before)
        val dry = gate.analyze(root)
        assertEquals(before, file.readText())
        assertEquals(3, dry.changes.size)
        val result = gate.apply(root)
        assertEquals(dry.changes, result.changes)
        val changed = file.readText()
        assertTrue("modporter\$checkGameTest(context, true, condition(), describe());" in changed)
        assertTrue("if (condition()) modporter\$checkGameTest(resource, false, false, \"text\");" in changed)
        assertTrue("throw new net.minecraft.gametest.framework.GameTestAssertException(message)" in changed)
        assertFalse("receiver.fail(" in changed)
        assertFalse("reflect" in changed)
        assertEquals(1, changed.split("private static void modporter\$checkGameTest(").size - 1)
        assertFalse('\n' in changed.replace("\r\n", ""))
        assertTrue(gate.apply(root).let { it.changes.isEmpty() && it.refusals.isEmpty() })
        assertEquals(changed, file.readText())
    }

    @Test fun untrustedOwnersAndEscapesNeverReceiveTheBridge() {
        listOf(
            code.replace("@GameTest(", "@user.GameTest("),
            code.replace("@GameTestHolder(", "@user.GameTestHolder("),
            code.replace("public final class", "public class"),
            code.replace("class Checks {", "class Checks extends Base {"),
            code.replace("public static void", "public void"),
            code.replace("private static void relay", "public static void relay"),
            code.replace("relay(context)", "relay(null)"),
            code.replace("relay(context)", "GameTestHelper other = context; relay(other)"),
            code.replace(call, "context = null; $call"),
            code.replace(call, "(context) = null; $call"),
            code.replace(call, "java.util.function.Consumer<GameTestHelper> other = Checks::relay; $call"),
            code.replace(call, "java.util.function.BiConsumer<Boolean, String> f = context::assertTrue;"),
            code.replace(call, "java.util.function.Consumer<GameTestHelper> f = child -> child.assertTrue(true, \"x\");"),
            code.replace(call, "context.assertTrue(condition(), describe(), 1);"),
            code.replace("relay(context);", ""),
            code.replace("relay(context);", "relay(context); runCheck(context);"),
            code.replace("class Checks {", "class Checks { class GameTestHelper { }"),
            code.replace(call, "int modporter\$checkGameTest = 0; $call"),
            code.replace("class Checks {", "class Checks { static void relay(Object ignored) {}"),
            code.replace("if (condition())", "relay(resource); if (condition())"),
            code.replace("private static void relay", "private static <GameTestHelper> void relay")
        ).forEach(::reject)
    }

    @Test fun secondOwnerCanInvalidateTheWholeGraph() {
        val peer = source.resolve("elsewhere/Peer.java")
        for (body in listOf(
            "package elsewhere; class Peer { void test() { sample.Checks.runCheck(null); } }",
            "package elsewhere; class Peer { Object f = sample.Checks::runCheck; }",
            "package net.minecraft.gametest.framework; class GameTestHelper { }",
            "package net.minecraft.gametest.framework; class GameTestHel\\u0070er { }",
            "package net.minecraft.gametest.framework; class GameTestAssertException { }",
            "package elsewhere; class Peer extends net.minecraft.gametest.framework.GameTestHelper { }",
            "package sample; class java { }"
        )) {
            put(peer, body)
            reject(code)
        }
        peer.deleteIfExists()
        val second = source.resolve("sample/More.java")
        put(second, code.replace("class Checks", "class More").replace("runCheck", "another")
            .replace("relay(context);", "relay(null);"))
        reject(code)
    }

    @Test fun otherLibrariesAndLocalAssertionsRemainAuthorOwned() {
        val ordinary = code.replace("net.minecraft.gametest.framework.GameTestHelper", "other.GameTestHelper")
        put(file, ordinary)
        assertTrue(gate.apply(root).let { it.changes.isEmpty() && it.refusals.isEmpty() })
        assertEquals(ordinary, file.readText())
        val ui = source.resolve("sample/Ui.java")
        val local = "package sample; class Ui { void assertTrue(boolean value, String msg) {} }"
        put(file, code)
        put(ui, local)
        assertEquals(3, gate.apply(root).changes.size)
        assertEquals(local, ui.readText())
    }

    @Test fun sourcePublicationRechecksPeersBeforeAnyWrite() {
        put(file, code)
        val peer = source.resolve("other/Peer.java")
        put(peer, "package other; class Peer {}")
        val before = Forge1192JavaSources.readSources(root)
        val next = mapOf(file to code.replace("describe()", "message()"))
        put(peer, "package other; class Peer { void mutate(){} }")
        assertFalse(Forge1192JavaSources.publish(root, before, next))
        assertEquals(code, file.readText())
        val changed = Forge1192JavaSources.readSources(root)
        assertFalse(Forge1192JavaSources.publish(root, changed, next + (source.resolve("new/Unknown.java") to "new")))
        assertEquals(code, file.readText())
        put(root.resolve("src/other/java/Peer.java"), "package custom; class Peer {}")
        reject(code)
    }

    private fun witness(): Path {
        val project = root.resolve("src/fixtures/foreign-project")
        put(project.resolve("build.gradle"), "// Never evaluated")
        put(project.resolve("settings.gradle"), "// No parent relation assumed")
        return project.resolve("src/main/java/peer/Marker.java").also {
            put(it, "package peer; final class Marker {}")
        }
    }

    private fun qualified(source: String = code) = source
        .replace("import net.minecraft.gametest.framework.GameTest;", "")
        .replace("@GameTest(", "@net.minecraft.gametest.framework.GameTest(")

    private val record = """
        private record Stamp(String value) {
            void clear(GameTestHelper other) { other.toString(); }
        }
    """.trimIndent()

    @Test fun anIndependentRecordDoesNotBecomeAnotherTestEntry() {
        val peer = witness()
        val marker = peer.readText()
        val before = code.replace("class Checks {", "class Checks {\n$record")
        put(file, before)
        val dry = gate.analyze(root)
        assertEquals(3, dry.changes.size)
        assertTrue(dry.refusals.isEmpty())
        assertEquals(before, file.readText())
        val applied = gate.apply(root)
        assertEquals(dry.changes, applied.changes)
        assertTrue(record in file.readText())
        assertTrue("modporter\$checkGameTest(context, true, condition(), describe())" in file.readText())
        assertEquals(marker, peer.readText())
        assertTrue(gate.apply(root).changes.isEmpty())
    }

    @Test fun resolveOnlyTheExactFullyQualifiedAnnotationInWitnessedLayouts() {
        reject(qualified()) // unchanged strict single-root path
        witness()
        put(file, qualified())
        assertEquals(3, gate.apply(root).changes.size)
        assertTrue("@net.minecraft.gametest.framework.GameTest(" in file.readText())
        reject(qualified().replace("@net.minecraft.gametest.framework.GameTest(", "@external.GameTest("))
        reject(qualified().replace("package sample;", "package sample; import external.GameTest;"))
        reject(qualified().replace("class Checks", "class Checks<net>"))
        reject(qualified().replace("public final class Checks", "@local.Mixin public final class Checks"))
        reject(qualified().replace("@GameTestHolder(", "@other.GameTestHolder("))
    }

    @Test fun allEntriesMustStillBeClosedOverEveryPeer() {
        witness()
        val location = root.resolve("src/fixtures/foreign-project/src/test/java/peer/Indirect.java")
        for (text in listOf(
            "package peer; class Indirect { void use() { sample.Checks.runCheck(null); } }",
            "package peer; class Indirect { Object use = sample.Checks::runCheck; }",
            "package peer; class Indirect extends net.minecraft.gametest.framework.GameTestHelper {}",
            "package peer; class GameTestHel\\u0070er {}",
            "package peer; class GameTestAssertException {}",
            "package peer; class Unparseable { ",
            "package peer; class net {}",
            "package peer; class java {}"
        )) {
            put(location, text)
            reject(code)
            assertEquals(text, location.readText())
        }
    }

    @Test fun implicitRecordScopesAreNeverAdditionalAssertionOwners() {
        witness()
        for (invalid in listOf(
            record.replace("private record", "public record"),
            record.replace("Stamp(", "Stamp<GameTestHelper>("),
            record.replace("other.toString();", "other.assertTrue(true, \"message\");"),
            record.replace("void clear", "@GameTest void clear"),
            record.replace("other.toString();", "Checks.runCheck(other);"),
            "private static class Stamp { }"
        )) reject(code.replace("class Checks {", "class Checks {\n$invalid"))
    }

    @Test fun aWildcardSuiteIsHeldWithoutOwningTheExplicitSuite() {
        witness()
        val other = source.resolve("sample/Loose.java")
        val unknown = code.replace("class Checks", "class Loose").replace("runCheck", "different")
            .replace("import net.minecraft.gametest.framework.GameTest;", "")
            .replace("import net.minecraft.gametest.framework.GameTestHelper;",
                "import net.minecraft.gametest.framework.*;")
        put(file, code)
        put(other, unknown)
        val an = gate.analyze(root)
        assertEquals(3, an.changes.size)
        assertEquals(1, an.refusals.size)
        assertEquals(code, file.readText())
        val applied = gate.apply(root)
        assertEquals(an.changes, applied.changes)
        assertEquals(an.refusals, applied.refusals)
        assertEquals(unknown, other.readText())
        assertEquals(1, gate.apply(root).refusals.size)
    }

    @Test fun unrelatedWildcardOrLocalAssertionDoesNotTriggerThePass() {
        witness()
        val foreign = code.replace("import net.minecraft.gametest.framework.GameTestHelper;", "import other.*;")
        put(file, foreign)
        val result = gate.apply(root)
        assertTrue(result.refusals.isEmpty() && result.changes.isEmpty())
        assertEquals(foreign, file.readText())
    }

    @Test fun aNestedSuiteCannotMaskAnUnprovenDirectTransfer() {
        witness()
        put(source.resolve("sample/Peer.java"), code.replace("class Checks", "class Peer")
            .replace("runCheck", "different").replace("relay(context);", "relay(null);"))
        reject(code)
    }

    private val local = """
        package sample;
        import net.minecraft.gametest.framework.GameTestHelper;
        import net.minecraft.gametest.framework.GameTestAssertException;
        public final class Local {
            private static void assertFalse(boolean value, String message) {
                if (value) throw new GameTestAssertException(message);
            }
            static void inspect(GameTestHelper argument) {
                assertFalse(false, "local");
            }
        }
    """.trimIndent()

    private fun leaveLocalAlone(value: String) {
        witness()
        val other = source.resolve("sample/Local.java")
        put(other, value)
        put(file, code)
        val before = Forge1192JavaSources.readSources(root)
        val dry = gate.analyze(root)
        assertTrue(dry.refusals.isEmpty())
        assertEquals(3, dry.changes.size)
        assertEquals(before, Forge1192JavaSources.readSources(root))
        val wet = gate.apply(root)
        assertEquals(dry.changes, wet.changes)
        assertTrue(wet.refusals.isEmpty())
        assertEquals(value, other.readText())
        assertTrue("modporter\$checkGameTest(context, true, condition(), describe())" in file.readText())
    }

    @Test fun aPrivateStaticCheckIsNotANativeReceiver() {
        leaveLocalAlone(local)
        leaveLocalAlone(local.replace("assertFalse", "assertTrue").replace("String message", "java.lang.String message"))
    }

    @Test fun unrelatedAnonymousCodeDoesNotBecomeAHelperOwner() {
        leaveLocalAlone(local.replace("assertFalse(false", "Runnable unused = new Runnable() { public void run() {} }; assertFalse(false"))
    }

    @Test fun anIgnoredLocalClassStillParticipatesInTheWholeGraph() {
        witness()
        val other = source.resolve("sample/Local.java")
        for (edge in listOf("Checks.runCheck(argument);",
                "java.util.function.Consumer<GameTestHelper> b = Checks::runCheck;")) {
            put(other, local.replace("assertFalse(false", "$edge assertFalse(false"))
            reject(code)
        }
    }

    @Test fun mixedReceiverOrUnresolvedBindingIsNotExempt() {
        witness()
        val other = source.resolve("sample/Local.java")
        for (body in listOf(
            "argument.assertFalse(false, \"native\");",
            "Local.assertFalse(false, \"qualified\");",
            "java.util.function.BiConsumer<Boolean, String> cb = Local::assertFalse;",
            "Runnable x = new Runnable() { public void run() { assertFalse(false, \"other\"); } };",
            "Object x = new Object() { { assertFalse(false, \"initializer\"); } };"
        )) {
            put(other, local.replace("assertFalse(false", "$body assertFalse(false"))
            reject(code)
        }
    }

    @Test fun closedLocalChecksRequireUnambiguousStaticOwnership() {
        witness()
        val other = source.resolve("sample/Local.java")
        for (value in listOf(
            local.replace("private static void assertFalse", "public static void assertFalse"),
            local.replace("static void inspect", "void inspect"),
            local.replace("String message", "String... message").replace("Exception(message)", "Exception(message[0])"),
            local.replace("boolean value", "Boolean value"),
            local.replace("class Local {", "class Local extends Parent {"),
            local.replace("class Local {", "class Local { private static void assertFalse(int n, String s) {}"),
            local.replace("class Local {", "class Local { static class Shadow {}"),
            local.replace("package sample;", "package sample; import static sample.Imported.*;")
        )) {
            put(other, value)
            reject(code)
        }
    }
}

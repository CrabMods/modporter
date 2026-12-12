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
}

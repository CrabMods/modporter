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

    private val stars = code.replace("import net.minecraft.gametest.framework.GameTest;", "")
        .replace("import net.minecraft.gametest.framework.GameTestHelper;", "import net.minecraft.gametest.framework.*;")
        .replace("import net.minecraftforge.gametest.GameTestHolder;", "import net.minecraftforge.gametest.*;")
    private val checkName = "modporter\$checkGameTest"

    private fun migrateStars(text: String): String {
        put(file, text)
        val dry = gate.analyze(root)
        assertTrue(dry.refusals.isEmpty())
        assertEquals(3, dry.changes.size)
        assertEquals(text, file.readText())
        val actual = gate.apply(root)
        assertEquals(dry.changes, actual.changes)
        assertTrue(actual.refusals.isEmpty())
        val changed = file.readText()
        assertEquals(1, changed.split("private static void $checkName(").size - 1)
        assertTrue("if (receiver == null) throw new java.lang.NullPointerException();" in changed)
        assertTrue("throw new net.minecraft.gametest.framework.GameTestAssertException(message);" in changed)
        assertFalse("receiver.fail(" in changed)
        assertTrue(gate.apply(root).changes.isEmpty())
        return changed
    }

    @Test fun witnessedDualStarsKeepTheMessageAndForwardedReceiver() {
        witness()
        val result = migrateStars(stars)
        assertTrue("$checkName(context, true, condition(), describe());" in result)
        assertTrue("if (condition()) $checkName(resource, false, false, \"text\");" in result)
    }

    @Test fun nativeAndJavaOnDemandImportsPreserveCallbacksAndLineEndings() {
        witness()
        val input = stars.replace("package sample;", """
            package sample;
            import net.minecraft.core.*;
            import net.minecraft.world.*;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.*;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.phys.*;
            import java.util.*;
        """.trimIndent()).replace("@GameTestHolder", "@PrefixGameTestTemplate(false) @GameTestHolder")
            .replace(call, "Runnable r = () -> { $call }; r.run();").replace("\n", "\r\n")
        val result = migrateStars(input)
        assertFalse("\n" in result.replace("\r\n", ""))
        assertTrue("() -> { $checkName(context, true, condition(), describe()); }" in result)
    }

    @Test fun onlySameParentWitnessedPublicPackagesCanExtendTheImportSet() {
        witness()
        val leaf = source.resolve("sample/geometry/Shape.java")
        val input = stars.replace("package sample;", "package sample.tests; import sample.geometry.*;")
        val suite = source.resolve("sample/tests/Checks.java")
        put(suite, input)
        assertEquals(1, gate.apply(root).refusals.size)
        put(leaf, "package sample.geometry; class Shape {}")
        assertEquals(1, gate.apply(root).refusals.size)
        assertEquals(input, suite.readText())
        put(leaf, "package sample.geometry; public class Shape {}")
        assertEquals(3, gate.apply(root).changes.size)
        assertTrue(checkName in suite.readText())
        assertEquals("package sample.geometry; public class Shape {}", leaf.readText())
    }

    @Test fun duplicateForeignAndStaticStarsStayUnproved() {
        witness()
        for (extra in listOf("other.*", "static other.Table.*",
            "net.minecraft.gametest.framework.*", "java.util.concurrent.*", "net.minecraft.world.entity.*",
            "foreign.GameTest", "foreign.GameTestHolder", "foreign.net", "foreign.java", "foreign.PrefixGameTestTemplate"
        )) reject(stars.replace("package sample;", "package sample; import $extra;"))
    }

    @Test fun aSourceOwnedConstructorOrPackageCannotBeAStarWitness() {
        val peer = witness()
        for (owner in listOf(
            "package sample; class GameTestHelper {}",
            "package net.minecraft.gametest.framework; class GameTestAssertException {}",
            "package net.minecraftforge.gametest; @interface GameTestHolder {}",
            "package net.minecraft.gametest; class framework {}",
            "package net.minecraft; class gametest {}",
            "package java.lang; class String {}",
            "package java.lang; class NullPointerException {}"
        )) {
            put(peer, owner)
            reject(stars)
        }
    }

    @Test fun inheritedOrUnregisteredEntryTypesCannotAcquireNativeDispatch() {
        witness()
        for (changed in listOf(
            stars.replace("class Checks", "class Checks<GameTestHelper>"),
            stars.replace("class Checks", "class Checks extends Parent"),
            stars.replace("class Checks", "class Checks implements Other"),
            stars.replace("@GameTestHolder(", "@external.GameTestHolder("),
            stars.replace("@GameTest(", "@external.GameTest("),
            stars.replace("public final class", "@external.Mixin public final class"),
            stars.replace("public static void", "public void"),
            stars.replace("public static void", "private static void"),
            stars.replace("private static void relay", "@Custom private static void relay"),
            stars.replace("class Checks {", "class Checks { private static class Nested {}")
        )) reject(changed)
    }

    @Test fun starsRequireEveryForwardingEdgeAndNoParameterMutation() {
        witness()
        for (value in listOf(
            stars.replace(call, "context = null; $call"),
            stars.replace(call, "(context) = null; $call"),
            stars.replace("relay(context)", "relay(null)"),
            stars.replace("relay(context)", "GameTestHelper alias = context; relay(alias)"),
            stars.replace("relay(context);", ""),
            stars.replace("relay(context);", "java.util.function.Consumer<GameTestHelper> c = Checks::relay;"),
            stars.replace(call, "java.util.function.BiConsumer<Boolean, String> c = context::assertTrue;"),
            stars.replace("private static void relay", "public static void relay"),
            stars.replace(call, "Runnable r = () -> { context = null; $call };"),
            stars.replace(call, "context .assertTrue(condition(), describe());")
        )) reject(value)
    }

    @Test fun externalEntryCallsAndReferencesRemainUnresolved() {
        val peer = witness()
        for (link in listOf(
            "void invoke() { sample.Checks.runCheck(null); }", "Object caller = sample.Checks::runCheck;"
        )) {
            put(peer, "package peer; class Link { $link }")
            reject(stars)
        }
    }

    @Test fun unknownExternalStarDoesNotConsumeAnIndependentDirectPlan() {
        witness()
        val peer = source.resolve("sample/Different.java")
        val unknown = stars.replace("class Checks", "class Different").replace("runCheck", "other")
            .replace("package sample;", "package sample; import external.unavailable.*;")
        put(peer, unknown)
        put(file, code)
        val dry = gate.analyze(root)
        val wet = gate.apply(root)
        assertEquals(dry.changes, wet.changes)
        assertEquals(dry.refusals, wet.refusals)
        assertEquals(3, wet.changes.size)
        assertEquals(1, wet.refusals.size)
        assertTrue(checkName in file.readText())
        assertEquals(unknown, peer.readText())
    }

    @Test fun anExplicitProjectHelperRemainsAProjectHelper() {
        witness()
        val project = stars.replace("package sample;", "package sample; import other.GameTestHelper;")
        put(file, project)
        val answer = gate.apply(root)
        assertTrue(answer.refusals.isEmpty() && answer.changes.isEmpty())
        assertEquals(project, file.readText())
    }

    @Test fun noWitnessNoNewStarClaim() {
        put(file, stars)
        val answer = gate.apply(root)
        assertTrue(answer.refusals.isEmpty() && answer.changes.isEmpty())
        assertEquals(stars, file.readText())
    }

    private val monitor = """
        private static final class Gauge extends sample.Observer {
            int pulses;
            Gauge() { super(7); }
            @Override public void update() { pulses++; super.update(); }
        }
    """.trimIndent()

    private fun siblingObserver() {
        witness()
        put(source.resolve("sample/Observer.java"), """
            package sample;
            public class Observer {
                private int index;
                public Observer(int value) { index = value; }
                public void update() { index++; }
                public int relay(int a, int b) { return a + b + index++; }
                public static int relay() { return 5; }
            }
        """.trimIndent())
    }

    private fun includeMember(member: String) =
        stars.replace("class Checks {", "class Checks {\n$member")

    @Test fun differentArityCallsCannotSupplyThePrivateHelper() {
        siblingObserver()
        val condition = "new Observer(3).relay(4, 5) == Observer.relay()"
        val input = stars.replace(call, "context.assertTrue($condition, describe());")
        val result = migrateStars(input)
        assertTrue("$checkName(context, true, $condition, describe());" in result)
        assertTrue("relay(context);" in result)
    }

    @Test fun aPrivateStaticObserverIsNotAHelperConsumer() {
        siblingObserver()
        val input = includeMember(monitor).replace(call, "Gauge gauge = new Gauge(); gauge.update(); $call")
        val result = migrateStars(input)
        assertTrue(monitor in result)
        assertTrue("gauge.update(); $checkName(context, true," in result)
    }

    @Test fun anOverriddenObserverAndUnrelatedOverloadLeaveTheCallInItsOriginalBranch() {
        siblingObserver()
        val body = "context.assertTrue(new Gauge().relay(8, 9) < 16, describe());"
        val result = migrateStars(includeMember(monitor).replace(call, "if (condition()) $body"))
        assertTrue("if (condition()) $checkName(context, true, new Gauge().relay(8, 9) < 16, describe());" in result)
        assertTrue(monitor in result)
    }

    @Test fun abstractSiblingSignaturesDoNotBreakVerifiedLambdaCaptures() {
        witness()
        val declaration = "public interface Decision { void store(boolean condition); }"
        val statement = "Decision run = ok -> { context.assertTrue(ok, describe()); }; run.store(condition());"
        val result = migrateStars(includeMember(declaration).replace(call, statement))
        assertTrue(declaration in result)
        assertTrue("ok -> { $checkName(context, true, ok, describe()); }" in result)
    }

    @Test fun inertSignaturesDoNotIncludeDefaultsFieldsOrInheritedOwners() {
        witness()
        for (member in listOf(
            "public interface Side { int VALUE = 2; }",
            "public interface Side { default boolean test() { return true; } }",
            "public interface Side { static void invoke() {} }",
            "public interface Side { void read(GameTestHelper value); }",
            "public interface Side<T> { T get(); }",
            "public interface Side extends Other { void store(boolean v); }",
            "public interface Side { interface Nested {} }"
        )) reject(includeMember(member))
    }

    @Test fun helperSignaturesCannotHideInAnyObserverScope() {
        siblingObserver()
        for (extra in listOf(
            "GameTestHelper context;",
            "void test(GameTestHelper h) { h.assertFalse(false, \"message\"); }",
            "void test() { Checks.relay(null); }",
            "void test() { Object usage = Checks::relay; }",
            "void test() { Checks.runCheck(null); }",
            "@GameTest void test() {}",
            "private static class More {}"
        )) reject(includeMember(monitor.replace("int pulses;", "int pulses; $extra")))
    }

    @Test fun visibilityAndOwnershipArePartOfTheMemberProof() {
        siblingObserver()
        for (scope in listOf(
            monitor.replace("private ", "public "),
            monitor.replace("static ", ""),
            monitor.replace("final ", ""),
            monitor.replace("Gauge extends", "Gauge<T> extends"),
            monitor.replace("sample.Observer", "sample.Observer implements Comparable<Gauge>"),
            "@GameTestHolder(\"other\") $monitor",
            monitor.replace("@Override", "@Custom")
        )) reject(includeMember(scope))
    }

    @Test fun matchingArityAndUnscopedEdgesNeverBypassTheOriginalFlowCheck() {
        siblingObserver()
        for (use in listOf("Checks.relay(null);", "relay(null);", "relay();",
            "Checks.runCheck(null);", "Object c = Observer::relay;"
        )) reject(stars.replace(call, "$use $call"))
    }

    @Test fun aVarargCanStillReceiveTheCallerSelectedReceiver() {
        witness()
        val variable = stars.replace("relay(GameTestHelper resource)", "relay(GameTestHelper resource, int... flags)")
            .replace("relay(context);", "relay(context, 1); Checks.relay(null, 2, 3);")
        reject(variable)
    }

    @Test fun explicitImportsKeepTheirExistingProofBoundary() {
        siblingObserver()
        reject(code.replace(call, "Observer.relay(); $call"))
        reject(code.replace("class Checks {", "class Checks {\n$monitor"))
    }
}

package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeScrollCallbackTest {
    @TempDir lateinit var root: Path

    private val outer = """
        package orchard;

        import net.minecraftforge.client.event.InputEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class ScrollHints {
            static double delta, x, y;
            static boolean held;

            @SubscribeEvent
            public static void observe(InputEvent.MouseScrollEvent event) {
                delta = event.getScrollDelta();
                x = event.getMouseX();
                y = event.getMouseY();
                held = event.isLeftDown() || event.isMiddleDown() || event.isRightDown();
            }
        }
    """.trimIndent() + "\n"
    private val direct = outer.replace("import net.minecraftforge.client.event.InputEvent;",
        "import net.minecraftforge.client.event.InputEvent.MouseScrollEvent;")
        .replace("observe(InputEvent.MouseScrollEvent event)", "observe(MouseScrollEvent event)")

    private fun write(text: String, path: String = "src/main/java/orchard/ScrollHints.java"): Path {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun route(source: String, expected: String, lines: List<Int>) {
        val file = write(source)
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val preview = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(source, Files.readString(file))
        val applied = MigrationEngine.run(root, context, options)
        for (run in listOf(preview, applied)) {
            assertEquals(0, run.totalErrors)
            assertEquals(0, run.totalSkipped)
            assertEquals(lines.size, run.totalChanges)
            val changes = run.passResults.flatMap { it.changes }
            assertEquals(lines, changes.map { it.line }.sorted())
            assertTrue(changes.all { it.ruleId == "forge-native-event-type" })
        }
        assertEquals(expected, Files.readString(file))
        val again = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(0, again.totalChanges + again.totalSkipped + again.totalErrors)
    }

    private fun hold(source: String, why: String = "unsupported MouseScrollEvent binding") {
        val file = write(source)
        val pass = ForgeEventAccessors().withInputCallbacks()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertTrue(preview.skipped.single().contains(why), source)
        assertEquals(source, Files.readString(file))
    }

    @Test fun oneMemberTokenKeepsAllSixObservationsInOrder() =
        route(outer, outer.replace("MouseScrollEvent", "MouseScrollingEvent"), listOf(11))

    @Test fun directImportAndParameterMigrateTogether() =
        route(direct, direct.replace("MouseScrollEvent", "MouseScrollingEvent"), listOf(3, 11))

    @Test fun twoSubscribersCanShareTheOuterImport() {
        val both = outer.substringBeforeLast("}") +
            "    @SubscribeEvent(receiveCanceled = true)\n    public static void observeKey(InputEvent.KeyInputEvent key) {\n" +
            "        held = key.getModifiers() != 0;\n    }\n}\n"
        route(both, both.replace("MouseScrollEvent", "MouseScrollingEvent").replace("KeyInputEvent", "Key"),
            listOf(11, 18))
    }

    @Test fun commentsLiteralsAndLineEndingsStayPut() {
        fun decorate(text: String) = text.replace("static boolean held;",
            "static boolean held; // MouseScrollEvent\n    static final String LABEL = \"MouseScrollEvent\";")
            .replace("event.getMouseX()", "event /* units */ .getMouseX()")
            .replace("\n", "\r\n")
        route(decorate(direct), decorate(direct.replace("MouseScrollEvent", "MouseScrollingEvent")),
            listOf(3, 12))
    }

    @Test fun cancellationOtherUsesAndEscapesStayWhole() {
        for (statement in listOf(
            "Object retained = event;", "if (event.isCanceled()) return;", "event.setCanceled(true);",
            "java.util.function.DoubleSupplier later = event::getScrollDelta;",
            "java.util.function.BooleanSupplier cancelled = event::isCanceled;", "event.toString();"
        )) hold(direct.replace("delta = ", statement + "\n        delta = "))
    }

    @Test fun onlyTheBoundSubscriberIsEligible() {
        hold(outer.replace("@SubscribeEvent", ""))
        hold(direct.replace("net.minecraftforge.eventbus.api.SubscribeEvent", "other.SubscribeEvent"))
        hold(outer.replace("public static void", "public void"))
        hold(outer.replace("class ScrollHints", "class ScrollHints extends Base"))
        hold(direct.replace("static boolean held;", "static boolean held; static MouseScrollEvent last;"))
        hold(outer.replace("observe(", "observe(int other, "))
    }

    @Test fun conflictingNamesAndOtherScreenEventsAreNotRetargeted() {
        hold(direct.replace("static boolean held;", "static boolean held; static class MouseScrollingEvent {}"))
        hold(outer.replace("import net.minecraftforge.eventbus", "import other.*;\nimport net.minecraftforge.eventbus"))
        val pass = ForgeEventAccessors().withInputCallbacks()
        for (other in listOf("other.InputEvent.MouseScrollEvent", "net.minecraftforge.client.event.ScreenEvent.MouseScrollEvent.Pre")) {
            val text = direct.replace("net.minecraftforge.client.event.InputEvent.MouseScrollEvent", other)
                .replace("observe(MouseScrollEvent", "observe(" + other.substringAfterLast('.'))
                .replace("event.isLeftDown() || event.isMiddleDown() || event.isRightDown()", "delta > 0")
            val file = write(text)
            val result = pass.apply(root)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertEquals(text, Files.readString(file))
        }
    }

    @Test fun authoredOwnerOrUnavailableCensusHoldsBothEdits() {
        val path = "src/generated/java/other/Claim.java"
        for (decl in listOf(
            "package net.minecraftforge.client.event; class InputEvent {}",
            "package net.minecraftforge.eventbus.api; @interface SubscribeEvent {}"
        )) {
            write(decl, path)
            hold(direct, "authored source declares")
        }
        write("package other; class Incomplete {", path)
        hold(outer, "event source-owner census unavailable")
    }

    @Test fun possibleEventSubtypesKeepTheirDispatch() {
        for (name in listOf("MouseScrollEvent", "MouseScrollingEvent")) {
            write("package other; class Derived extends $name {}",
                "src/generated/java/other/Derived.java")
            hold(outer, "possible authored MouseScrollEvent subtype")
        }
    }

    @Test fun explicitAndKeyOnlyProfilesStaySeparate() {
        val file = write(direct)
        val restricted = ForgeEventAccessors(setOf("net.minecraftforge.client.event.InputEvent"))
        val typed = ForgeEventAccessors.withPrivateCallbackProfiles(true, false)
        for (pass in listOf(ForgeEventAccessors(), ForgeEventAccessors().withInputKeyCallbacks(), restricted, typed)) {
            val result = pass.apply(root)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertEquals(direct, Files.readString(file))
        }
        assertThrows(IllegalStateException::class.java) { restricted.withInputCallbacks() }
        assertThrows(IllegalStateException::class.java) { typed.withInputCallbacks() }
    }
}

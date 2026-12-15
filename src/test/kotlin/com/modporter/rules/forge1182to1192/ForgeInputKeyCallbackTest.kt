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

class ForgeInputKeyCallbackTest {
    @TempDir lateinit var root: Path

    private val outer = """
        package orchard;

        import net.minecraftforge.client.event.InputEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class HintRefresh {
            static boolean redraw;

            @SubscribeEvent(receiveCanceled = true)
            public static void refresh(InputEvent.KeyInputEvent event) {
                if (event.getAction() == 1) redraw = true;
            }
        }
    """.trimIndent()
    private val direct = outer.replace("import net.minecraftforge.client.event.InputEvent;",
        "import net.minecraftforge.client.event.InputEvent.KeyInputEvent;")
        .replace("refresh(InputEvent.KeyInputEvent event)", "refresh(KeyInputEvent event)")

    private fun write(text: String, path: String = "src/main/java/orchard/HintRefresh.java"): Path {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun route(source: String, lines: List<Int>) {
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
        assertEquals(source.replace("KeyInputEvent", "Key"), Files.readString(file))
        val again = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(0, again.totalChanges)
        assertEquals(0, again.totalSkipped)
        assertEquals(0, again.totalErrors)
    }

    private fun hold(source: String, why: String = "unsupported KeyInputEvent binding") {
        val file = write(source)
        val pass = ForgeEventAccessors().withInputKeyCallbacks()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(0, preview.errorCount)
        assertTrue(preview.skipped.single().contains(why))
        assertEquals(source, Files.readString(file))
    }

    @Test fun cancellationDeliveryMustBeExplicitOnEveryAffectedSubscriber() {
        val explicit = "@SubscribeEvent(receiveCanceled = true)"
        val why = "unverified canceled-event delivery for KeyInputEvent"
        for (subscription in listOf("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = false)",
            "@SubscribeEvent(receiveCanceled = FLAG)", "@SubscribeEvent(receiveCanceled = true, priority = HIGH)")) {
            hold(outer.replaceFirst(explicit, subscription), why)
            hold(direct.replaceFirst(explicit, subscription), why)
        }
    }

    @Test fun ownerImportKeepsBothTheOwnerAndMethodBody() = route(outer, listOf(10))

    @Test fun directTypeImportAndItsParameterMoveTogether() = route(direct, listOf(3, 10))

    @Test fun commentsStringLiteralsAndUnchangedGetterTokensAreNotEdits() {
        fun decorated(text: String) = text.replace("static boolean redraw;",
            "static boolean redraw;\n    static final String NOTE = \"KeyInputEvent\";")
            .replace("if (event.getAction()", "// KeyInputEvent\n        event.getModifiers();\n        if (event.getAction()")
            .replace("\n", "\r\n")
        val file = write(decorated(direct))
        val pass = ForgeEventAccessors().withInputKeyCallbacks()
        val preview = pass.analyze(root)
        assertEquals(2, preview.changes.size)
        assertEquals(preview, pass.apply(root))
        assertEquals(decorated(direct.replace("KeyInputEvent", "Key")), Files.readString(file))
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @Test fun anAliasOrReferenceHoldsBothSites() {
        for (other in listOf("java.util.Objects.requireNonNull(event);", "Object copy = event;",
                "java.util.function.IntSupplier supplier = event::getAction;", "event.toString();")) {
            hold(direct.replace("if (event.getAction()", other + "\n        if (event.getAction()"))
        }
        hold(direct.replace("static boolean redraw;", "static boolean redraw; static KeyInputEvent last;"))
    }

    @Test fun aSubscriberIsNotAnArbitraryMethodWithTheSameParameter() {
        hold(outer.replace("@SubscribeEvent(receiveCanceled = true)", ""))
        hold(direct.replace("net.minecraftforge.eventbus.api.SubscribeEvent", "other.SubscribeEvent"))
        hold(outer.replace("static void refresh(", "static void refresh(int other, "))
        hold(direct.replace("if (event.getAction() == 1) ", ""))
        hold(direct.replace("class HintRefresh", "class HintRefresh extends Base"))
    }

    @Test fun conflictingImportsAndTargetDeclarationsAreNotRebound() {
        hold(direct.replace("import net.minecraftforge.eventbus", "import other.Key;\nimport net.minecraftforge.eventbus"))
        hold(outer.replace("static boolean redraw;", "static boolean redraw; static class InputEvent {}"))
        hold(direct.replace("static boolean redraw;", "static boolean redraw; static class Key {}"))
        hold(outer.replace("import net.minecraftforge.eventbus", "import other.*;\nimport net.minecraftforge.eventbus"))
    }

    @Test fun unrelatedInputEventNamesAreIgnored() {
        val pass = ForgeEventAccessors().withInputKeyCallbacks()
        for (text in listOf(direct.replace("net.minecraftforge.client.event.InputEvent", "other.InputEvent"),
                outer.replace("InputEvent.KeyInputEvent", "other.KeyInputEvent"))) {
            val file = write(text)
            val result = pass.apply(root)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertEquals(text, Files.readString(file))
        }
    }

    @Test fun generatedEventOwnerIsNotTheForgeClass() {
        write("package net.minecraftforge.client.event; public class InputEvent {}",
            "src/generated/java/other/InputEvent.java")
        hold(outer, "authored source declares")
        hold(direct, "authored source declares")
    }

    @Test fun anAuthoredSubscriptionAnnotationIsNotTheBusContract() {
        write("package net.minecraftforge.eventbus.api; public @interface SubscribeEvent {}",
            "src/generated/java/other/SubscribeEvent.java")
        hold(direct, "authored source declares")
    }

    @Test fun unverifiedOwnerCensusHoldsTheInput() {
        write("class Incomplete {", "src/generated/java/other/Incomplete.java")
        hold(outer, "event source-owner census unavailable")
    }

    @Test fun explicitProfilesDoNotSilentlyAcquireTheOrdinaryRule() {
        val file = write(direct)
        val restricted = ForgeEventAccessors(setOf("net.minecraftforge.client.event.InputEvent"))
        val typed = ForgeEventAccessors.withPrivateCallbackProfiles(true, false)
        for (pass in listOf(ForgeEventAccessors(), restricted, typed)) {
            val result = pass.apply(root)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertEquals(direct, Files.readString(file))
        }
        assertThrows(IllegalStateException::class.java) { restricted.withInputKeyCallbacks() }
        assertThrows(IllegalStateException::class.java) { typed.withInputKeyCallbacks() }
    }
}

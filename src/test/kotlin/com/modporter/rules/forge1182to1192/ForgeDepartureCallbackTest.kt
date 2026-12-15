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

class ForgeDepartureCallbackTest {
    @TempDir lateinit var root: Path
    private val before = """
        package orchard;

        import java.util.IdentityHashMap;
        import java.util.Map;
        import java.util.Set;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.level.Level;
        import net.minecraftforge.event.entity.EntityLeaveWorldEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class Departures {
            static final Map<Level, Set<Entity>> tracked = new IdentityHashMap<>();

            @SubscribeEvent(receiveCanceled = true)
            public static void onLeave(EntityLeaveWorldEvent event) {
                Set<Entity> active = tracked.get(event.getWorld());
                if (active != null) active.remove(event.getEntity());
            }
        }
    """.trimIndent() + "\n"
    private val after = before.replace("EntityLeaveWorldEvent", "EntityLeaveLevelEvent")
        .replace("event.getWorld()", "event.getLevel()")
    private val type = "forge-native-event-type"
    private val getter = "forge-typed-event-accessor"

    private fun write(text: String, path: String = "src/main/java/orchard/Departures.java"): Path {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun checkRoute(source: String, expected: String, vararg edits: Pair<Int, String>) {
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
            assertEquals(edits.size, run.totalChanges)
            val changes = run.passResults.flatMap { it.changes }.sortedBy { it.line }
            assertEquals(edits.toList(), changes.map { it.line to it.ruleId })
            assertTrue(changes.none { it.before == it.after })
        }
        assertEquals(expected, Files.readString(file))
        val done = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(0, done.totalChanges + done.totalSkipped + done.totalErrors)
    }

    private fun hold(text: String, reason: String = "unsupported EntityLeaveWorldEvent binding") {
        val file = write(text)
        val pass = ForgeEventAccessors().withDepartureCallbacks()
        val preview = pass.analyze(root)
        assertEquals(text, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertTrue(preview.skipped.single().contains(reason), text)
        assertEquals(text, Files.readString(file))
    }

    @Test fun cancellationDeliveryMustBeExplicitOnEveryAffectedSubscriber() {
        val explicit = "@SubscribeEvent(receiveCanceled = true)"
        val why = "unverified canceled-event delivery for EntityLeaveWorldEvent"
        for (subscription in listOf("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = false)",
            "@SubscribeEvent(receiveCanceled = FLAG)", "@SubscribeEvent(receiveCanceled = true, priority = HIGH)")) {
            hold(before.replaceFirst(explicit, subscription), why)
        }
    }

    @Test fun leaveObservationPreservesTheLookupAndShortCircuit() =
        checkRoute(before, after, 8 to type, 15 to type, 16 to getter)

    @Test fun entityPayloadIsNotAnAccessorEdit() {
        fun entityOnly(text: String) = text.substringBefore("        Set<Entity> active") +
            "        Entity removed = event.getEntity();\n    }\n}\n"
        checkRoute(entityOnly(before), entityOnly(after), 8 to type, 15 to type)
    }

    @Test fun twoSubscribersShareOneImportWithoutSharingReceivers() {
        fun both(text: String, event: String, method: String) = text.substringBeforeLast("}") +
            "    @SubscribeEvent(receiveCanceled = true)\n    public static void another($event outgoing) {\n" +
            "        Level origin = outgoing.$method();\n    }\n}\n"
        checkRoute(both(before, "EntityLeaveWorldEvent", "getWorld"),
            both(after, "EntityLeaveLevelEvent", "getLevel"),
            8 to type, 15 to type, 16 to getter, 20 to type, 21 to getter)
    }

    @Test fun commentsLiteralsAndOtherReceiversDoNotMove() {
        fun decorated(text: String) = text
            .replace("event.get", "event /* payload */ .get")
            .replace("    @SubscribeEvent(receiveCanceled = true)", "    // EntityLeaveWorldEvent\n    @SubscribeEvent(receiveCanceled = true)")
            .replace("        if (active", "        String note = \"event.getWorld()\";\n" +
                "        Level other = new Other().getWorld();\n        if (active")
            .replace("    static final Map", "    static class Other { Level getWorld() { return null; } }\n    static final Map")
            .replace("\n", "\r\n")
        checkRoute(decorated(before), decorated(after), 8 to type, 17 to type, 18 to getter)
    }

    @Test fun onlyAnExactPublicSubscriberCanMove() {
        hold(before.replace("@SubscribeEvent(receiveCanceled = true)", ""))
        hold(before.replace("net.minecraftforge.eventbus.api.SubscribeEvent", "other.SubscribeEvent"))
        hold(before.replace("public static void", "private static void"))
        hold(before.replace("public static void", "public void"))
        hold(before.replace("onLeave(", "onLeave(Object other, "))
        hold(before.replace("class Departures {", "class Departures extends Base {"))
        hold(before.replace("import java.util.Map;", "import java.util.*;"))
        hold(before.replace("class Departures {", "class Departures { static class EntityLeaveLevelEvent {}"))
    }

    @Test fun aSingleEscapeOrDeferredReadWithholdsTheWholeBinding() {
        for (use in listOf(
            "Object captured = event;", "event.toString();", "event.getWorld(1);",
            "java.util.function.Supplier<Level> later = event::getWorld;",
            "java.util.function.Supplier<Entity> later = () -> event.getEntity();",
            "Object deferred = new Object() { Object value = event.getWorld(); };"
        )) hold(before.replace("        Set<Entity> active", "        $use\n        Set<Entity> active"))
        hold(before.replace("    @SubscribeEvent(receiveCanceled = true)", "    static EntityLeaveWorldEvent stored;\n    @SubscribeEvent(receiveCanceled = true)"))
    }

    @Test fun authoredOldNewParentAndAnnotationTypesAreNotStock() {
        val path = "src/generated/java/local/Claim.java"
        for (name in listOf("EntityLeaveWorldEvent", "EntityLeaveLevelEvent", "EntityEvent")) {
            write("package net.minecraftforge.event.entity; class $name {}", path)
            hold(before, "authored source declares")
        }
        for (declaration in listOf(
            "package net.minecraftforge.eventbus.api; @interface SubscribeEvent {}",
            "package net.minecraft.world.entity; class Entity {}",
            "package net.minecraft.world.level; class Level {}"
        )) {
            write(declaration, path)
            hold(before, "authored source declares")
        }
        write("package local; class Incomplete {", path)
        hold(before, "event source-owner census unavailable")
    }

    @Test fun oldAndNewSubtypesDoNotAcquireNewDispatch() {
        for (name in listOf("EntityLeaveWorldEvent", "EntityLeaveLevelEvent")) {
            write("package local; import net.minecraftforge.event.entity.$name; " +
                "class Derived extends $name { Derived() { super(null, null); } }",
                "src/generated/java/local/Derived.java")
            hold(before, "possible authored EntityLeaveWorldEvent subtype")
        }
    }

    @Test fun constructedEventsAreNotStockNotifications() {
        for (name in listOf("EntityLeaveWorldEvent", "EntityLeaveLevelEvent")) {
            for (field in listOf(
                "$name event = new $name(null, null);",
                "java.util.function.BiFunction<net.minecraft.world.entity.Entity, " +
                    "net.minecraft.world.level.Level, $name> factory = $name::new;"
            )) {
                write("package local; import net.minecraftforge.event.entity.$name; class Factory { $field }",
                    "src/generated/java/local/Factory.java")
                hold(before, "authored departure event construction")
            }
        }
    }

    @Test fun sameNamedForeignObserverRemainsUntouched() {
        val foreign = before.replace("net.minecraftforge.event.entity.EntityLeaveWorldEvent", "other.EntityLeaveWorldEvent")
        val file = write(foreign)
        val result = ForgeEventAccessors().withDepartureCallbacks().apply(root)
        assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
        assertEquals(foreign, Files.readString(file))
    }

    @Test fun directClientAndAttributedProfilesDoNotSelectDepartures() {
        val file = write(before)
        val limited = ForgeEventAccessors(setOf("net.minecraftforge.event.entity.EntityLeaveWorldEvent"))
        val attributed = ForgeEventAccessors.withPrivateCallbackProfiles(true, false)
        for (pass in listOf(ForgeEventAccessors(), ForgeEventAccessors().withInputCallbacks(), limited, attributed)) {
            val result = pass.apply(root)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertEquals(before, Files.readString(file))
        }
        assertThrows(IllegalStateException::class.java) { limited.withDepartureCallbacks() }
        assertThrows(IllegalStateException::class.java) { attributed.withDepartureCallbacks() }
    }
}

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

class ForgeDirectBlockEventImportTest {
    @TempDir lateinit var root: Path

    private val simple = """
        package sky;
        import net.minecraftforge.event.world.BlockEvent.BreakEvent;
        final class Snapshot {
            static Object read(BreakEvent event) { return event.getWorld(); }
        }
    """.trimIndent()

    private fun write(text: String, path: String = "src/main/java/sky/Snapshot.java"): Path {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun held(text: String, reason: String = "unsupported BreakEvent binding") {
        val input = write(text)
        val pass = ForgeEventAccessors()
        val preview = pass.analyze(root)
        assertEquals(text, Files.readString(input))
        assertEquals(preview, pass.apply(root))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty())
        assertTrue(preview.acceptedMatches.isEmpty())
        assertTrue(preview.skipped.single().contains(reason))
        assertEquals(text, Files.readString(input))
    }

    @Test fun bothNestedImportsMigrateThroughTheOrdinaryRoute() {
        val source = """
            package sky;
            import net.minecraftforge.event.world.BlockEvent.BreakEvent;
            import net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            final class TerrainEvents {
                private static Object lastLevel;
                @SubscribeEvent public static void broken(BreakEvent event) {
                    lastLevel = event.getWorld();
                }
                @SubscribeEvent public static void placed(EntityPlaceEvent event) {
                    lastLevel = event.getWorld();
                }
            }
        """.trimIndent()
        val output = write(source, "src/main/java/sky/TerrainEvents.java")
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val preview = MigrationEngine.run(root, context, options, dryRun = true)
        assertEquals(source, Files.readString(output))
        val applied = MigrationEngine.run(root, context, options)
        for (run in listOf(preview, applied)) {
            assertEquals(0, run.totalErrors)
            assertEquals(0, run.totalSkipped)
            assertEquals(4, run.totalChanges)
            val edits = run.passResults.flatMap { it.changes }
            assertEquals(listOf(2, 3), edits.filter { it.ruleId == "forge-native-event-type" }.map { it.line }.sorted())
            assertEquals(listOf(8, 11), edits.filter { it.ruleId == "forge-typed-event-accessor" }.map { it.line }.sorted())
        }
        assertEquals(source.replace("event.world.BlockEvent", "event.level.BlockEvent")
            .replace("event.getWorld()", "event.getLevel()"), Files.readString(output))
        assertEquals(0, MigrationEngine.run(root, context, options, dryRun = true).totalChanges)
    }

    @Test fun changesOnlyTheImportedMemberAndItsBoundGetter() {
        val source = simple.replace("static Object read(BreakEvent event) { return event.getWorld(); }",
            "Object getWorld() { return \"event.getWorld()\"; }\n" +
            "    Object read(BreakEvent event) { return choose(getWorld(), event./* payload */getWorld()); }\n" +
            "    Object choose(Object a, Object b) { return b; }").replace("\n", "\r\n")
        val input = write(source)
        val pass = ForgeEventAccessors()
        val preview = pass.analyze(root)
        assertEquals(preview, pass.apply(root))
        assertEquals(0, preview.errorCount)
        assertEquals(2, preview.changes.size)
        assertTrue(preview.skipped.isEmpty())
        assertEquals(source.replace("event.world.BlockEvent", "event.level.BlockEvent")
            .replace("/* payload */getWorld()", "/* payload */getLevel()"), Files.readString(input))
    }

    @Test fun anEscapingEventDoesNotGetAPartialImportRewrite() = held("""
        package sky;
        import net.minecraftforge.event.world.BlockEvent.BreakEvent;
        final class Snapshot {
            private static Object lastLevel;
            static Object capture(BreakEvent event) {
                lastLevel = event.getWorld();
                return event;
            }
        }
    """.trimIndent())

    @Test fun retainedMemberTypeOutsideCallbackHoldsTheImport() =
        held(simple.replace("static Object read", "BreakEvent pending; static Object read"))

    @Test fun aBoundMethodReferenceAlsoHoldsTheDirectRead() = held(simple.replace("return event.getWorld();",
        "java.util.function.Supplier<Object> later = event::getWorld; return event.getWorld();"))

    @Test fun inheritedMemberTypeDoesNotBorrowTheImport() {
        write("package sky; class Parent { static class BreakEvent { Object getWorld() { return this; } } }",
            "src/main/java/sky/Parent.java")
        held(simple.replace("final class Snapshot {", "final class Snapshot extends Parent {"))
    }

    @Test fun projectDeclaredHistoricalOwnerPreventsRelocation() {
        write("package net.minecraftforge.event.world; public class BlockEvent { " +
            "public static class BreakEvent { public Object getWorld() { return this; } } }",
            "src/generated/java/offset/BlockEvent.java")
        held(simple, "authored source declares")
    }

    @Test fun projectDeclaredDestinationOwnerPreventsRelocation() {
        write("package net.minecraftforge.event.level; public class BlockEvent { " +
            "public static class BreakEvent { public Object getLevel() { return this; } } }",
            "src/generated/java/offset/BlockEvent.java")
        held(simple, "authored source declares")
    }

    @Test fun stockOuterImportStillUsesTheOriginalCallbackBinding() {
        val old = simple.replace("world.BlockEvent.BreakEvent;", "world.BlockEvent;")
            .replace("read(BreakEvent ", "read(BlockEvent.BreakEvent ")
        val input = write(old)
        val pass = ForgeEventAccessors()
        val preview = pass.analyze(root)
        assertEquals(preview, pass.apply(root))
        assertEquals(2, preview.changes.size)
        assertTrue(preview.skipped.isEmpty())
        assertEquals(old.replace("event.world.BlockEvent", "event.level.BlockEvent")
            .replace("event.getWorld()", "event.getLevel()"), Files.readString(input))
    }

    @Test fun unrelatedPackageIsNotAStockEvent() {
        val text = simple.replace("net.minecraftforge.event.world", "sky.vendor")
        val input = write(text)
        val result = ForgeEventAccessors().apply(root)
        assertEquals(0, result.errorCount)
        assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
        assertEquals(text, Files.readString(input))
    }

    @Test fun privateAndRestrictedProfilesDoNotAcquireTheNewBinding() {
        val source = simple.replace("BreakEvent", "EntityPlaceEvent")
        val input = write(source)
        for (pass in listOf(
            ForgeEventAccessors.withPrivateCallbackProfiles(false, true),
            ForgeEventAccessors.excludingTypedEntityJoin(),
            ForgeEventAccessors(setOf("net.minecraftforge.event.entity.EntityJoinWorldEvent"))
        )) {
            val result = pass.analyze(root)
            assertEquals(result, pass.apply(root))
            assertEquals(0, result.errorCount)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertEquals(source, Files.readString(input))
        }
    }
}

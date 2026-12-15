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

class ForgeLevelNotificationTest {
    @TempDir lateinit var root: Path
    private val before = """
        package orchard;

        import java.util.IdentityHashMap;
        import java.util.Map;
        import net.minecraft.world.level.LevelAccessor;
        import net.minecraftforge.event.world.WorldEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class LevelSessions {
            static final Map<LevelAccessor, Integer> saves = new IdentityHashMap<>();

            @SubscribeEvent(receiveCanceled = true)
            public static void opened(WorldEvent.Load event) {
                LevelAccessor world = event.getWorld();
                if (world != null) saves.putIfAbsent(world, 0);
            }

            @SubscribeEvent(receiveCanceled = true)
            public static void written(WorldEvent.Save event) {
                LevelAccessor world = event.getWorld();
                if (saves.containsKey(world)) saves.put(world, saves.get(world) + 1);
            }

            @SubscribeEvent(receiveCanceled = true)
            public static void closed(WorldEvent.Unload event) {
                saves.remove(event.getWorld());
            }
        }
    """.trimIndent() + "\n"
    private val after = before.replace("event.world.WorldEvent", "event.level.LevelEvent")
        .replace("WorldEvent.", "LevelEvent.")
        .replace("event.getWorld()", "event.getLevel()")
    private val regions = """
        package orchard;

        import java.util.IdentityHashMap;
        import java.util.Map;
        import net.minecraft.world.level.LevelAccessor;
        import net.minecraft.world.level.chunk.ChunkAccess;
        import net.minecraftforge.event.world.ChunkEvent;
        import net.minecraftforge.event.world.WorldEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class RegionLedger {
            static final Map<LevelAccessor, Map<ChunkAccess, Boolean>> live = new IdentityHashMap<>();

            @SubscribeEvent(receiveCanceled = true)
            public static void arrived(ChunkEvent.Load added) {
                LevelAccessor level = added.getWorld();
                if (level != null) {
                    live.computeIfAbsent(level, key -> new IdentityHashMap<>()).put(added.getChunk(), true);
                }
            }

            @SubscribeEvent(receiveCanceled = true)
            public static void departed(ChunkEvent.Unload removed) {
                Map<ChunkAccess, Boolean> chunks = live.get(removed.getWorld());
                if (chunks != null) chunks.remove(removed.getChunk());
            }

            @SubscribeEvent(receiveCanceled = true)
            public static void clear(WorldEvent.Unload event) {
                live.remove(event.getWorld());
            }
        }
    """.trimIndent() + "\n"
    private val tracked = regions.replace("event.world.", "event.level.")
        .replace("WorldEvent", "LevelEvent").replace(".getWorld()", ".getLevel()")
    private val type = "forge-native-event-type"
    private val getter = "forge-typed-event-accessor"

    private fun write(text: String, path: String = if ("class RegionLedger" in text)
        "src/main/java/orchard/RegionLedger.java" else "src/main/java/orchard/LevelSessions.java"): Path {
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

    private fun hold(text: String, reason: String = "unsupported WorldEvent binding") {
        val file = write(text)
        val pass = ForgeEventAccessors().withLevelNotifications()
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
        val why = "unverified canceled-event delivery for WorldEvent"
        for (subscription in listOf("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = false)",
            "@SubscribeEvent(receiveCanceled = FLAG)", "@SubscribeEvent(receiveCanceled = true, priority = HIGH)")) {
            hold(before.replaceFirst(explicit, subscription), why)
        }
    }

    @Test fun saveNotificationRequiresItsOwnDeliveryProof() {
        val explicit = "@SubscribeEvent(receiveCanceled = true)"
        hold(before.replace("$explicit\n    public static void written",
            "@SubscribeEvent\n    public static void written"), "unverified canceled-event delivery for WorldEvent")
    }

    @Test fun chunkNotificationsRequireTheirOwnDeliveryProof() {
        val explicit = "@SubscribeEvent(receiveCanceled = true)"
        for (name in listOf("arrived", "departed"))
            hold(chunksOnly().replace("$explicit\n    public static void $name",
                "@SubscribeEvent\n    public static void $name"), "unverified canceled-event delivery for ChunkEvent")
    }

    @Test fun oneImportOwnsAllThreeLevelNotifications() =
        checkRoute(before, after, 6 to type, 13 to type, 14 to getter, 19 to type, 20 to getter,
            25 to type, 26 to getter)

    @Test fun saveAloneUsesTheExistingLevelAccessorIdentity() {
        fun saveOnly(text: String) = text.substringBefore("    @SubscribeEvent(receiveCanceled = true)") +
            "    @SubscribeEvent(receiveCanceled = true)\n    public static void written" +
            text.substringAfter("    public static void written").substringBefore("    @SubscribeEvent(receiveCanceled = true)") + "}\n"
        checkRoute(saveOnly(before), saveOnly(after), 6 to type, 13 to type, 14 to getter)
    }

    @Test fun onlyTheRealReceiverAndQualifierAreEdited() {
        fun decorated(text: String) = text
            .replace("    @SubscribeEvent(receiveCanceled = true)\n    public static void opened",
                "    static class Other { LevelAccessor getWorld() { return null; } }\n" +
                    "    @SubscribeEvent(receiveCanceled = true)\n    public static void opened")
            .replace("event.get", "event /* local */ .get")
            .replace("        saves.remove", "        // WorldEvent.Load\n" +
                "        String literal = \"WorldEvent.Save event.getWorld()\";\n" +
                "        LevelAccessor other = new Other().getWorld();\n        saves.remove")
            .replace("\n", "\r\n")
        checkRoute(decorated(before), decorated(after), 6 to type, 14 to type, 15 to getter,
            20 to type, 21 to getter, 26 to type, 30 to getter)
    }

    @Test fun aDifferentNestedNotificationBlocksTheSharedImport() {
        val mixed = before.dropLast(2) + "\n    @SubscribeEvent(receiveCanceled = true)\n" +
            "    public static void spawning(WorldEvent.CreateSpawnPosition event) {\n" +
            "        if (event.getWorld() == null) return;\n    }\n}\n"
        hold(mixed)
        hold(before.replace("WorldEvent.Load", "WorldEvent"))
        hold(before.replace("WorldEvent.Load", "WorldEvent.Unsupported"))
        hold(before.replace("    static final Map", "    static WorldEvent.Load cached;\n    static final Map"))
        hold(before.replace("    static final Map", "    static class LevelEvent {}\n    static final Map"))
    }

    @Test fun anyUnprovedSubscriberBlocksTheOtherTwo() {
        hold(before.replaceFirst("@SubscribeEvent(receiveCanceled = true)", ""))
        hold(before.replace("net.minecraftforge.eventbus.api.SubscribeEvent", "external.SubscribeEvent"))
        hold(before.replace("public static void written", "private static void written"))
        hold(before.replace("public static void written", "public void written"))
        hold(before.replace("closed(", "closed(Object extra, "))
        hold(before.replace("class LevelSessions {", "class LevelSessions extends Owner {"))
        hold(before.replace("import java.util.Map;", "import java.util.*;"))
    }

    @Test fun aliasExtraUseAndDeferredReadsHoldAllEdits() {
        for (use in listOf(
            "Object kept = event;", "event.toString();", "event.getWorld(1);",
            "java.util.function.Supplier<LevelAccessor> later = event::getWorld;",
            "java.util.function.Supplier<LevelAccessor> later = () -> event.getWorld();",
            "Object observer = new Object() { Object level = event.getWorld(); };"
        )) hold(before.replace("        saves.remove", "        $use\n        saves.remove"))
        hold(before.replace("saves.remove(event.getWorld());", "saves.clear();"))
    }

    @Test fun sourceOwnedTypesAndUnclosedSourcesDoNotMove() {
        val path = "src/generated/java/local/Claim.java"
        for (declaration in listOf(
            "package net.minecraftforge.event.world; class WorldEvent {}",
            "package net.minecraftforge.event.level; class LevelEvent {}",
            "package net.minecraft.world.level; interface LevelAccessor {}",
            "package net.minecraftforge.eventbus.api; @interface SubscribeEvent {}"
        )) {
            write(declaration, path)
            hold(before, "authored source declares")
        }
        write("package local; class Incomplete {", path)
        hold(before, "event source-owner census unavailable")
    }

    @Test fun constructedNotificationsAreNotEvidenceOfNativeDispatch() {
        val path = "src/generated/java/local/Factory.java"
        for (owner in listOf("net.minecraftforge.event.world.WorldEvent", "net.minecraftforge.event.level.LevelEvent")) {
            for (leaf in listOf("Load", "Save", "Unload")) {
                val type = "$owner.$leaf"
                write("package local; class Factory { Object make() { return new $type(null); } }", path)
                hold(before, "authored WorldEvent construction")
                write("package local; class Factory { java.util.function.Function<" +
                    "net.minecraft.world.level.LevelAccessor, $type> make = $type::new; }", path)
                hold(before, "authored WorldEvent construction")
            }
        }
    }

    @Test fun oldAndNewLeafSubtypesDoNotChangeDispatch() {
        for (owner in listOf("net.minecraftforge.event.world.WorldEvent", "net.minecraftforge.event.level.LevelEvent")) {
            for (leaf in listOf("Load", "Save", "Unload")) {
                write("package local; class Child extends $owner.$leaf { Child() { super(null); } }",
                    "src/main/java/local/Child.java")
                hold(before, "possible authored WorldEvent subtype")
            }
        }
    }

    @Test fun unrelatedOwnersAndLeafOnlyImportsAreNotRewritten() {
        for (source in listOf(
            before.replace("net.minecraftforge.event.world.WorldEvent", "other.WorldEvent"),
            before.replace("import net.minecraftforge.event.world.WorldEvent;",
                "import net.minecraftforge.event.world.WorldEvent.Load;\n" +
                    "import net.minecraftforge.event.world.WorldEvent.Save;\n" +
                    "import net.minecraftforge.event.world.WorldEvent.Unload;").replace("(WorldEvent.", "(")
        )) {
            val file = write(source)
            val result = ForgeEventAccessors().withLevelNotifications().apply(root)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertEquals(source, Files.readString(file))
        }
    }

    @Test fun memberNamesSharedByTheTwoFamiliesRetainTheirOwners() {
        // Each family gets one import edit. The ChunkEvent qualifier and getChunk are unchanged.
        checkRoute(regions, tracked, 7 to type, 8 to type, 16 to getter,
            24 to getter, 29 to type, 30 to getter)
    }

    @Test fun chunkOnlyAccessStillNeedsTheNewPackageButNoGetterEdit() {
        val source = regions.substringBefore("    @SubscribeEvent(receiveCanceled = true)")
            .replace("import net.minecraftforge.event.world.WorldEvent;\n", "") +
            "    @SubscribeEvent(receiveCanceled = true)\n    public static void unload(ChunkEvent.Unload event) {\n" +
            "        ChunkAccess removed = event.getChunk();\n    }\n}\n"
        checkRoute(source, source.replace("event.world.ChunkEvent", "event.level.ChunkEvent"), 7 to type)
    }

    private fun chunksOnly() = regions.substringBefore("    @SubscribeEvent(receiveCanceled = true)\n    public static void clear")
        .trimEnd().replace("import net.minecraftforge.event.world.WorldEvent;\n", "") + "\n}\n"

    @Test fun chunkCallbacksCannotEscapeOrBePartiallyRewritten() {
        val text = chunksOnly()
        val why = "unsupported ChunkEvent binding"
        hold(text.replace("        if (chunks != null) chunks.remove(removed.getChunk());",
            "        java.util.function.Supplier<ChunkAccess> later = removed::getChunk;\n" +
                "        if (chunks != null) chunks.remove(later.get());"), why)
        hold(text.replace("added.getChunk()", "added.getChunk(1)"), why)
        hold(text.replace("added.getWorld()", "added.getLevel()"), why)
        hold(text.replace("ChunkEvent.Unload removed", "ChunkEvent removed"), why)
        hold(text.replace("        if (level != null)", "        Object retained = added;\n        if (level != null)"), why)
        hold(text.replace("    static final Map", "    static class ChunkEvent {}\n    static final Map"), why)
    }

    @Test fun chunkLeafAndItsInheritedOwnersNeedStockSources() {
        val path = "src/generated/java/local/Claim.java"
        val text = chunksOnly()
        for (declaration in listOf(
            "package net.minecraftforge.event.world; class ChunkEvent {}",
            "package net.minecraftforge.event.level; class ChunkEvent {}",
            "package net.minecraftforge.event.world; class WorldEvent {}",
            "package net.minecraftforge.event.level; class LevelEvent {}",
            "package net.minecraft.world.level; interface LevelAccessor {}",
            "package net.minecraft.world.level.chunk; class ChunkAccess {}"
        )) {
            write(declaration, path)
            hold(text, "authored source declares")
        }
        for (segment in listOf("world", "level")) {
            val owner = "net.minecraftforge.event.$segment.ChunkEvent"
            write("package local; class Child extends $owner.Load { Child() { super(null); } }", path)
            hold(text, "possible authored ChunkEvent subtype")
            write("package local; class Factory { Object value = new $owner.Unload(null); }", path)
            hold(text, "authored ChunkEvent construction")
        }
    }

    @Test fun independentlyBoundFamiliesDoNotShareTheSameReceiver() {
        val source = regions.replace("        if (level != null)", "        Object retained = added;\n        if (level != null)")
        val expected = source.replace("event.world.WorldEvent", "event.level.LevelEvent")
            .replace("WorldEvent.Unload", "LevelEvent.Unload").replace("event.getWorld()", "event.getLevel()")
        val file = write(source)
        val pass = ForgeEventAccessors().withLevelNotifications()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertTrue(preview.skipped.single().contains("unsupported ChunkEvent binding"))
        assertEquals(listOf(8, 30, 31), preview.changes.map { it.line }.sorted())
        assertEquals(expected, Files.readString(file))
    }

    @Test fun unrelatedProfilesRemainSeparate() {
        val file = write(before)
        val restricted = ForgeEventAccessors(setOf("net.minecraftforge.event.world.WorldEvent"))
        val attributed = ForgeEventAccessors.withPrivateCallbackProfiles(true, false)
        for (pass in listOf(ForgeEventAccessors(), ForgeEventAccessors().withInputCallbacks().withDepartureCallbacks(),
            restricted, attributed)) {
            val result = pass.apply(root)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertEquals(before, Files.readString(file))
        }
        assertThrows(IllegalStateException::class.java) { restricted.withLevelNotifications() }
        assertThrows(IllegalStateException::class.java) { attributed.withLevelNotifications() }
    }
}

package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

class Forge1165SlotRecordsTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("records")
    private val path get() = project.resolve("src/main/java/readers")
    private val device get() = path.resolve("Device.java")
    private val weight get() = path.resolve("Weight.java")
    private val marker get() = root.resolve("evidence")
    private val profile = Forge1165SlotRecordsPass.profile
    private val row = """
        package readers;
        import java.util.Set;
        import java.util.EnumSet;
        import net.minecraft.inventory.EquipmentSlotType;
        import net.minecraft.util.ResourceLocation;
        public final class Device {
            public final ResourceLocation type;
            public final Set<EquipmentSlotType> accepted;
            public final int limit;
            public Device(ResourceLocation key, Set<EquipmentSlotType> values, int limit) {
                this.type = key;
                this.accepted = EnumSet.copyOf(values);
                this.limit = limit;
            }
            public boolean canAttach(EquipmentSlotType point) { return this.accepted.contains(point); }
            private static Set<EquipmentSlotType> read(String[] entries, int start) {
                Set<EquipmentSlotType> result = EnumSet.noneOf(EquipmentSlotType.class);
                for (int ix = 0; ix < EquipmentSlotType.values().length; ++ix) {
                    if (Boolean.parseBoolean(entries[start + ix])) result.add(EquipmentSlotType.values()[ix]);
                }
                return result;
            }
            public static Device decode(String row) {
                try {
                    String[] entries = row.split(",");
                    ResourceLocation name = new ResourceLocation(entries[0]);
                    Set<EquipmentSlotType> places = read(entries, 1);
                    int rate = Integer.parseInt(entries[7]);
                    return new Device(name, places, rate);
                } catch (Exception ignored) { return null; }
            }
        }
    """.trimIndent()
    private val peer = """
        package readers;
        import net.minecraft.util.ResourceLocation;
        public final class Weight {
            public final ResourceLocation key;
            public final double mass;
            public Weight(ResourceLocation key, double units) {
                this.key = key;
                this.mass = units;
            }
            public static Weight read(String pair) {
                try {
                    String[] words = pair.split(",");
                    ResourceLocation key = new ResourceLocation(words[0]);
                    double units = Double.parseDouble(words[1]);
                    return new Weight(key, units);
                } catch (Exception invalid) { return null; }
            }
        }
    """.trimIndent()

    private fun paths(): List<String> {
        val keys = listOf("client", "server", "userdev", "target", "annotations")
        val values = keys.map { System.getProperty("modporter.slotRecords." + it) }
        assumeTrue(values.all { it != null }, "Both stock projections, matching userdev, named target and jsr305 are required")
        return values.map { requireNotNull(it) }
    }
    private fun install() {
        Files.createDirectories(path)
        Files.writeString(device, row)
        Files.writeString(weight, peer)
        writeMarker(paths())
    }
    private fun writeMarker(archives: List<String>) =
        Files.writeString(marker, (listOf(profile) + archives + "").joinToString("\n"))
    private fun run(preview: Boolean = false) =
        MigrationEngine.run(project, MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true), PipelineOptions(offline = true, routeRuleInputs = marker), dryRun = preview)
    private fun snapshot() = Files.walk(project).use { entries ->
        entries.filter { Files.isRegularFile(it) }.toList().associateWith { Files.readString(it) }
    }
    private fun hold() {
        val before = snapshot()
        val result = run()
        assertEquals(0, result.totalChanges)
        assertTrue(result.totalErrors + result.totalSkipped > 0)
        assertTrue(result.passResults.flatMap { it.acceptedMatches }.isEmpty())
        assertEquals(before, snapshot())
    }

    @Test fun ordinaryPreviewAndPortPreserveTheSlotSequenceAndGuardOnlyIntegers() {
        install()
        val crlf = row.replace("\n", "\r\n")
        Files.writeString(device, crlf)
        val before = snapshot()
        val preview = run(true)
        assertEquals(before, snapshot())
        val result = run()
        assertEquals(preview.passResults.flatMap { it.changes }, result.passResults.flatMap { it.changes })
        assertEquals(2, result.totalChanges)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        val rule = result.passResults.flatMap { it.ruleOutcomes() }.single { it.changes > 0 }
        assertEquals(profile, rule.ruleId)
        assertTrue(rule.registered && rule.accepted == 2 && rule.refused + rule.fallbacks == 0)
        val body = Files.readString(device)
        assertTrue("import net.minecraft.world.entity.EquipmentSlot;" in body && "EquipmentSlotType" !in body)
        assertTrue("rate = __mpParseInt8(entries[7]);" in body)
        assertTrue("0x0DE6" in body && "0xA9F9" in body && "Integer.parseInt(value)" in body)
        assertFalse('\n' in body.replace("\r\n", ""))
        assertEquals(peer.replace("minecraft.util.", "minecraft.resources."), Files.readString(weight))
        val after = snapshot()
        val again = run()
        assertEquals(0, again.totalChanges + again.totalErrors + again.totalSkipped)
        assertEquals(after, snapshot())
    }

    @Test fun openConsumersAndDifferentNumberContractsKeepBothOriginals() {
        install()
        for ((needle, edit) in listOf(
            "row.split(\",\")" to "row.split(\";\")",
            "Integer.parseInt(entries[7])" to "Integer.parseInt(entries[7], 16)",
            "Integer.parseInt(entries[7])" to "Integer.valueOf(entries[7])",
            "Integer.parseInt(entries[7])" to "Integer.parseInt(entries[7].trim())",
            "return null;" to "throw new IllegalStateException(ignored);",
            "return null;" to "System.out.println(ignored.getMessage()); return null;",
            "EquipmentSlotType.values()[ix]" to "EquipmentSlotType.valueOf(entries[ix])",
            "this.accepted.contains(point)" to "point.ordinal() == 0",
            "int rate =" to "String name2 = name.getClass().getName(); int rate =",
            "int rate =" to "String other = EquipmentSlotType.class.getName(); int rate =",
            "int rate =" to "String __mpParseInt8 = row; int rate =",
            "public final class Device" to
                "class Integer { static int parseInt(String a) { return 3; } } public final class Device",
            "EnumSet.copyOf(values)" to "values",
            "new Device(name, places, rate)" to "new Device(name, null, rate)",
            "new Device(name, places, rate)" to "new Device(null, places, rate)",
            "public final int limit" to "public int limit"
        )) {
            val mixed = row.replace(needle, edit)
            assertNotEquals(row, mixed)
            Files.writeString(device, mixed)
            hold()
        }
    }

    @Test fun oldAndNewProducersCannotBeMixedOrSelectedByTheProject() {
        install()
        val p = paths()
        for (bad in listOf(p.reversed(), listOf(p[1], p[0]) + p.drop(2), p.dropLast(1),
            p + p.last(), p.take(2) + p.first() + p.drop(3), p.dropLast(1) + p[3])) {
            writeMarker(bad)
            hold()
        }
        writeMarker(p)
        for (relative in listOf("src/main/resources/pack.mcmeta", "src/main/kotlin/Peer.kt",
            "src/generated/java/Future.java", "lib/ext.jar", "src/main/java/readers/Twin.class")) {
            val extra = project.resolve(relative)
            Files.createDirectories(extra.parent)
            Files.writeString(extra, "other producer")
            hold()
            Files.delete(extra)
        }
    }

    @Test fun aStaleHelperOrUnprotectedTargetCannotPassAsAReplay() {
        install()
        assertEquals(2, run().totalChanges)
        val target = Files.readString(device)
        for (bad in listOf(
            target.replace("0xA9F9", "0xA9F8"),
            target.replace("int rate = __mpParseInt8", "int rate = Integer.parseInt"),
            target.replace("NumberFormatException", "IllegalArgumentException")
        )) {
            assertNotEquals(target, bad)
            Files.writeString(device, bad)
            hold()
        }
        Files.writeString(device, row)
        hold()
    }

    @Test fun postimageInsertionRollsBackEveryOwnedSource() {
        install()
        val original = snapshot()
        val late = path.resolve("Late.java")
        var moved = 0
        val writer = Forge1165NamespaceWriteback { a, b ->
            Files.move(a, b, ATOMIC_MOVE, REPLACE_EXISTING)
            if (++moved == 2) Files.writeString(late, "package readers; class Late {}")
        }
        val rejected = Forge1165SlotRecordsPass(marker, writer).apply(project)
        assertTrue(rejected.errorCount > 0)
        assertTrue(rejected.changes.isEmpty() && rejected.acceptedMatches.isEmpty())
        assertEquals(4, moved)
        assertEquals(original + (late to "package readers; class Late {}"), snapshot())
        assertEquals("package readers; class Late {}", Files.readString(late))
    }

    @Test fun sameInodeEditsWinEvenOnAnInterruptedInstall() {
        install()
        var count = 0
        val writer = Forge1165NamespaceWriteback { a, b ->
            if (++count == 2) {
                Files.writeString(device, "// owner edit")
                throw IOException("interrupted")
            }
            Files.move(a, b, ATOMIC_MOVE, REPLACE_EXISTING)
        }
        val rejected = Forge1165SlotRecordsPass(marker, writer).apply(project)
        assertTrue(rejected.errorCount > 0)
        assertTrue(rejected.changes.isEmpty())
        assertEquals("// owner edit", Files.readString(device))
        assertEquals(peer, Files.readString(weight))
        assertEquals(row, snapshot().filterKeys { it != device && it != weight }.values.single())
    }
}

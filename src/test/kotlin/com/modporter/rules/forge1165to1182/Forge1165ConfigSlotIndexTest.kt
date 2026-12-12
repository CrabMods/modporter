package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

class Forge1165ConfigSlotIndexTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val folder get() = project.resolve("src/main/java/shelter")
    private val marker get() = root.resolve("marker")
    private val index get() = folder.resolve("Catalog.java")
    private val cfg get() = folder.resolve("Options.java")
    private val item get() = folder.resolve("Suit.java")
    private val mob get() = folder.resolve("Habitat.java")
    private val profile = Forge1165ConfigSlotIndex.profile
    private val database = """
        package shelter;
        import java.util.HashMap;
        import java.util.Map;
        import javax.annotation.Nullable;
        import net.minecraft.entity.Entity;
        import net.minecraft.item.ItemStack;
        import net.minecraft.util.ResourceLocation;
        public final class Catalog {
            private static final Map<ResourceLocation, Habitat> fauna = new HashMap<>();
            private static final Map<ResourceLocation, Suit> armor = new HashMap<>();

            public static void refresh() {
                fauna.clear();
                for (String key : Options.ROOT.habitats.get()) {
                    Habitat area = Habitat.deserialize(key);
                    if (area != null) { fauna.computeIfAbsent(area.id, ignored -> area); }
                }
                armor.clear();
                for (String entry : Options.ROOT.suits.get()) {
                    Suit garment = Suit.decode(entry);
                    if (garment != null) { armor.computeIfAbsent(garment.key, id -> garment); }
                }
            }
            @Nullable public static Habitat forCreature(Entity creature) {
                return fauna.get(creature.getType().getRegistryName());
            }
            @Nullable public static Suit forItem(ItemStack bundle) {
                if (bundle.isEmpty()) { return null; }
                return armor.get(bundle.getItem().getRegistryName());
            }
        }
    """.trimIndent()
    private val declaration = """
        package shelter;
        import java.util.List;
        import org.apache.commons.lang3.tuple.Pair;
        import com.google.common.collect.Lists;
        import net.minecraftforge.common.ForgeConfigSpec;
        public final class Options {
            public static final Definitions ROOT;
            public static final ForgeConfigSpec SPEC;
            static {
                final Pair<Definitions, ForgeConfigSpec> pair = new ForgeConfigSpec.Builder().configure(Definitions::new);
                ROOT = pair.getLeft();
                SPEC = pair.getRight();
            }
            public static class Definitions {
                public final ForgeConfigSpec.ConfigValue<List<? extends String>> suits;
                public final ForgeConfigSpec.ConfigValue<List<? extends String>> habitats;
                public Definitions(ForgeConfigSpec.Builder builder) {
                    this.suits = builder.comment("").defineList("suits", Lists.newArrayList(), s -> true);
                    this.habitats = builder.comment("sizes").defineList("habitats", Lists.newArrayList("base:x,50"), s -> true);
                }
            }
        }
    """.trimIndent()
    private val coat = """
        package shelter;
        import java.util.Set;
        import java.util.EnumSet;
        import net.minecraft.inventory.EquipmentSlotType;
        import net.minecraft.util.ResourceLocation;
        public final class Suit {
            public final ResourceLocation key;
            public final Set<EquipmentSlotType> sites;
            public final int thickness;
            public Suit(ResourceLocation key, Set<EquipmentSlotType> values, int thickness) {
                this.key = key;
                this.sites = EnumSet.copyOf(values);
                this.thickness = thickness;
            }
            public boolean fits(EquipmentSlotType site) { return this.sites.contains(site); }
            private static Set<EquipmentSlotType> unpack(String[] cells, int offset) {
                Set<EquipmentSlotType> out = EnumSet.noneOf(EquipmentSlotType.class);
                for (int slot = 0; slot < EquipmentSlotType.values().length; ++slot) {
                    if (Boolean.parseBoolean(cells[offset + slot])) out.add(EquipmentSlotType.values()[slot]);
                }
                return out;
            }
            public static Suit decode(String raw) {
                try {
                    String[] columns = raw.split(",");
                    ResourceLocation id = new ResourceLocation(columns[0]);
                    Set<EquipmentSlotType> shape = unpack(columns, 1);
                    int layers = Integer.parseInt(columns[7]);
                    return new Suit(id, shape, layers);
                } catch (Exception ignored) { return null; }
            }
        }
    """.trimIndent()
    private val habitat = """
        package shelter;
        import net.minecraft.util.ResourceLocation;
        public class Habitat {
            public final ResourceLocation id;
            public final double distance;
            public Habitat(ResourceLocation name, double radius) {
                this.id = name;
                this.distance = radius;
            }
            public static Habitat deserialize(String text) {
                try {
                    String[] cells = text.split(",");
                    ResourceLocation who = new ResourceLocation(cells[0]);
                    double radius = Double.parseDouble(cells[1]);
                    return new Habitat(who, radius);
                } catch (Exception ignored) { return null; }
            }
        }
    """.trimIndent()

    private fun install() {
        val supplied = System.getProperty("modporter.configSlotIndex.marker")
        assumeTrue(supplied != null, "Requires exact physical .31 and named target compiler class paths")
        Files.createDirectories(folder)
        Files.writeString(item, coat)
        Files.writeString(mob, habitat)
        Files.writeString(cfg, declaration)
        Files.writeString(index, database)
        Files.copy(Path.of(requireNotNull(supplied)), marker)
        assertEquals(profile, Files.readAllLines(marker).first())
    }
    private fun run(preview: Boolean = false) =
        MigrationEngine.run(project, MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true), PipelineOptions(offline = true, routeRuleInputs = marker), dryRun = preview)
    private fun snapshot() = Files.walk(project).use { files ->
        files.filter { Files.isRegularFile(it) }.toList().associateWith { Files.readString(it) }
    }
    private fun hold() {
        val before = snapshot()
        val result = run()
        assertEquals(0, result.totalChanges)
        assertTrue(result.totalErrors + result.totalSkipped > 0)
        assertTrue(result.passResults.flatMap { it.acceptedMatches }.isEmpty())
        assertEquals(before, snapshot())
    }

    @Test fun wholeSourcePreviewPortAndReplayBindTwoDifferentRegistryConsumers() {
        install()
        val raw = database.replace("\n", "\r\n")
        Files.writeString(index, raw)
        val before = snapshot()
        val preview = run(true)
        assertEquals(before, snapshot())
        val result = run()
        assertEquals(preview.passResults.flatMap { it.changes }, result.passResults.flatMap { it.changes })
        assertEquals(4, result.totalChanges, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, result.totalErrors + result.totalSkipped)
        val rule = result.passResults.flatMap { it.ruleOutcomes() }.single { it.changes > 0 }
        assertEquals(profile, rule.ruleId)
        assertTrue(rule.registered && rule.accepted == 4 && rule.refused + rule.fallbacks == 0)
        assertEquals(raw.replace("minecraft.entity.", "minecraft.world.entity.")
            .replace("minecraft.item.", "minecraft.world.item.")
            .replace("minecraft.util.", "minecraft.resources."), Files.readString(index))
        assertTrue("int layers = __mpParseInt8(columns[7]);" in Files.readString(item))
        assertTrue("__mpConfigComment" in Files.readString(cfg))
        assertEquals(habitat.replace("minecraft.util.", "minecraft.resources."), Files.readString(mob))
        val after = snapshot()
        val again = run()
        assertEquals(0, again.totalChanges + again.totalErrors + again.totalSkipped)
        assertEquals(after, snapshot())
    }

    @Test fun noLastWinsNoDroppedClearNoAlternativeGetter() {
        install()
        for ((from, to) in listOf(
            "armor.clear();" to "",
            "armor.clear();" to "fauna.clear();",
            "if (garment != null)" to "if (garment == null)",
            "armor.computeIfAbsent(garment.key, id -> garment)" to "armor.put(garment.key, garment)",
            "ignored -> area" to "ignored -> null",
            "Options.ROOT.suits.get()" to "Options.ROOT.habitats.get()",
            "Suit.decode(entry)" to "Suit.decode(entry.trim())",
            "if (bundle.isEmpty()) { return null; }" to "",
            "if (bundle.isEmpty())" to "if (!bundle.isEmpty())",
            "armor.get(bundle.getItem().getRegistryName())" to "armor.get(null)",
            "private static final Map" to "public static final Map",
            "fauna.clear();" to "fauna.clear(); armor.values().clear();"
        )) {
            val variant = database.replace(from, to)
            assertNotEquals(database, variant)
            Files.writeString(index, variant)
            hold()
        }
    }

    @Test fun stockConstructionOwnershipAndConfigurationEditsAreOneObligation() {
        install()
        for ((from, to) in listOf(
            "final Pair" to "Pair",
            "Definitions::new" to "b -> new Definitions(b)",
            "new ForgeConfigSpec.Builder()" to "new ForgeConfigSpec.Builder() {}",
            "s -> true" to "s -> false",
            "s -> true" to "s -> s != null",
            "ROOT = pair.getLeft();" to "ROOT = null;",
            "SPEC = pair.getRight();" to "SPEC = null;",
            "this.suits =" to "System.out.println(1); this.suits ="
        )) {
            val variant = declaration.replace(from, to)
            assertNotEquals(declaration, variant)
            Files.writeString(cfg, variant)
            hold()
        }
        Files.writeString(cfg, declaration)
        Files.writeString(item, coat.replace("Integer.parseInt(columns[7])", "Integer.valueOf(columns[7])"))
        hold()
    }

    @Test fun mixedSdkPeersResourcesAndIndependentConsumersDoNotEnter() {
        install()
        val lines = Files.readAllLines(marker)
        for (v in listOf(lines.dropLast(1), lines + lines.last(), lines.take(1) + lines[2] + lines[1] + lines.drop(3),
            lines.take(4) + lines[9] + lines.drop(5), lines.take(2) + lines[3] + lines.drop(3))) {
            Files.writeString(marker, (v + "").joinToString("\n"))
            hold()
        }
        Files.writeString(marker, (lines + "").joinToString("\n"))
        val peer = folder.resolve("Other.java")
        Files.writeString(peer, "package shelter; public class Other { public static Object escape() { return null; } }")
        hold()
        Files.delete(peer)
        val file = project.resolve("src/main/resources/data/independent.json")
        Files.createDirectories(file.parent)
        Files.writeString(file, "{}")
        hold()
    }

    @Test fun onlyTheExactConsumerAndGuardCanBeReplayed() {
        install()
        assertEquals(4, run().totalChanges)
        val output = snapshot()
        fun reject(file: Path, old: String, new: String) {
            val text = output.getValue(file)
            assertTrue(old in text)
            Files.writeString(file, text.replace(old, new))
            hold()
            Files.writeString(file, text)
        }
        reject(cfg, "No comment", "changed")
        reject(item, "0xA9F9", "0xA9F8")
        reject(index, "id -> garment", "id -> null")
        Files.writeString(index, database)
        hold()
    }

    @Test fun lateOwnerWriteRollsBackAllFourOutputsWithoutTouchingTheEdit() {
        install()
        val before = snapshot()
        val addition = folder.resolve("Peer.java")
        var moved = 0
        val writer = Forge1165NamespaceWriteback { a, b ->
            Files.move(a, b, ATOMIC_MOVE, REPLACE_EXISTING)
            if (++moved == 4) Files.writeString(addition, "package shelter; class Peer {}")
        }
        val result = Forge1165SlotRecordsPass(marker, writer, configIndex = true).apply(project)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(8, moved)
        assertEquals(before + (addition to "package shelter; class Peer {}"), snapshot())
    }
}

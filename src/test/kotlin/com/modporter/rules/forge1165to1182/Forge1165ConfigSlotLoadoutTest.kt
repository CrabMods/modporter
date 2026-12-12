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

class Forge1165ConfigSlotLoadoutTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val folder get() = project.resolve("src/main/java/shelter")
    private val marker get() = root.resolve("marker")
    private val index get() = folder.resolve("Catalog.java")
    private val cfg get() = folder.resolve("Options.java")
    private val item get() = folder.resolve("Suit.java")
    private val mob get() = folder.resolve("Habitat.java")
    private val profile = Forge1165ConfigSlotLoadout.profile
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
                public final Climate climate;
                public static final class Climate {
                    public final ForgeConfigSpec.IntValue minimum;
                    public Climate(ForgeConfigSpec.Builder builder) {
                        this.minimum = builder.defineInRange("floor", 6, 0, 40);
                    }
                }
                public final ForgeConfigSpec.ConfigValue<List<? extends String>> suits;
                public final ForgeConfigSpec.ConfigValue<List<? extends String>> habitats;
                public Definitions(ForgeConfigSpec.Builder builder) {
                    this.climate = new Climate(builder);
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
            public final double mass;
            public Suit(ResourceLocation key, Set<EquipmentSlotType> values, int thickness, double mass) {
                this.key = key;
                this.sites = EnumSet.copyOf(values);
                this.thickness = thickness;
                this.mass = mass;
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
                    double mass = Double.parseDouble(columns[8]);
                    return new Suit(id, shape, layers, mass);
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

    private val helper get() = folder.resolve("Observer.java")
    private val reader = """
        package shelter;
        import net.minecraft.entity.player.PlayerEntity;
        import net.minecraft.inventory.EquipmentSlotType;
        import net.minecraft.item.ItemStack;
        // PlayerEntity and EquipmentSlotType here denote legacy spellings.
        public final class Observer {
            public static double weight(PlayerEntity actor) {
                double sum = 0.0D;
                for (EquipmentSlotType where : EquipmentSlotType.values()) {
                    sum += weight(actor.getItemBySlot(where));
                }
                return sum;
            }
            public static double weight(ItemStack part) {
                Suit selection = Catalog.forItem(part);
                return selection != null ? selection.mass : 0.0D;
            }
            public static boolean insulated(PlayerEntity actor) {
                ItemStack part = actor.getItemBySlot(EquipmentSlotType.HEAD);
                Suit chosen = Catalog.forItem(part);
                return chosen != null;
            }
            public static int rating(PlayerEntity actor) {
                ItemStack shell = actor.getItemBySlot(EquipmentSlotType.HEAD);
                Suit selected = Catalog.forItem(shell);
                int minimum = Options.ROOT.climate.minimum.get();
                return selected != null ? Math.max(minimum, selected.thickness) : minimum;
            }
        }
    """.trimIndent()

    private fun install() {
        val supplied = System.getProperty("modporter.configSlotLoadout.marker")
        assumeTrue(supplied != null, "Requires exact physical .31 and named target compiler class paths")
        Files.createDirectories(folder)
        Files.writeString(helper, reader)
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

    private fun reject(file: Path, find: String, replace: String) {
        val original = Files.readString(file)
        assertTrue(find in original)
        Files.writeString(file, original.replace(find, replace))
        hold()
        Files.writeString(file, original)
    }

    @Test fun allSlotsAreReadInOrderWithoutChangingNullabilityOrOverloadChoice() {
        install()
        val before = snapshot()
        val preview = run(true)
        assertEquals(before, snapshot())
        val result = run()
        assertEquals(5, result.totalChanges, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(preview.passResults.flatMap { it.changes }, result.passResults.flatMap { it.changes })
        assertEquals(0, result.totalErrors + result.totalSkipped)
        val rule = result.passResults.flatMap { it.ruleOutcomes() }.single { it.changes > 0 }
        assertEquals(profile, rule.ruleId)
        assertTrue(rule.registered && rule.accepted == 5 && rule.refused + rule.fallbacks == 0)
        val expected = reader.replace("minecraft.entity.player.", "minecraft.world.entity.player.")
            .replace("minecraft.inventory.", "minecraft.world.entity.")
            .replace("minecraft.item.", "minecraft.world.item.")
            .replace("PlayerEntity", "Player").replace("EquipmentSlotType", "EquipmentSlot")
            .replace("// Player and EquipmentSlot ", "// PlayerEntity and EquipmentSlotType ")
        assertEquals(expected, Files.readString(helper))
        assertTrue("__mpParseInt8(columns[7])" in Files.readString(item))
        assertTrue("__mpConfigComment" in Files.readString(cfg))
        val after = snapshot()
        val replay = run()
        assertEquals(0, replay.totalChanges + replay.totalErrors + replay.totalSkipped)
        assertEquals(after, snapshot())
    }

    @Test fun neitherSlotFilteringNorReassociationIsAnEquipmentIdentity() {
        install()
        reject(helper, "where : EquipmentSlotType.values()", "where : new EquipmentSlotType[] {EquipmentSlotType.HEAD}")
        reject(helper, "sum += weight", "if (where != EquipmentSlotType.MAINHAND) sum += weight")
        reject(helper, "sum += weight", "sum = weight")
        reject(helper, "sum += weight", "sum += 2 * weight")
        reject(helper, "getItemBySlot(where)", "getItemBySlot(EquipmentSlotType.CHEST)")
        reject(helper, "double sum = 0.0D", "double sum = -0.0D")
        reject(helper, "sum += weight", "sum += Observer.weight")
    }

    @Test fun headBaseFallbackAndNonnullProjectionAreNotInterchangeable() {
        install()
        reject(helper, "EquipmentSlotType.HEAD", "EquipmentSlotType.CHEST")
        reject(helper, "selection != null ?", "selection == null ?")
        reject(helper, "selection.mass : 0.0D", "selection.thickness : 0.0D")
        reject(helper, "selection.mass : 0.0D", "selection.mass : -0.0D")
        reject(helper, "Math.max", "Math.min")
        reject(helper, ": minimum;", ": 0;")
        reject(helper, "Options.ROOT.climate.minimum.get()", "20")
        reject(cfg, "new Climate(builder)", "null")
        reject(cfg, "builder.defineInRange(\"floor\", 6, 0, 40)", "null")
    }

    @Test fun auxiliaryClassesPublicAbiAndEarlierProfilesStayClosed() {
        install()
        reject(helper, "double weight(ItemStack", "double read(ItemStack")
        reject(helper, "class Observer {", "class Observer { static { System.out.println(1); }")
        reject(helper, "return sum;", "return weight(actor);")
        reject(helper, "public static int rating", "public static synchronized int rating")
        reject(helper, "import net.minecraft.item.", "import net.minecraft.world.item.")
        reject(marker, profile, Forge1165ConfigSlotIndex.profile)
        Files.delete(helper)
        hold()
    }

    @Test fun alreadyMigratedCallerStillHasToMeetTheEntireProgramContract() {
        install()
        assertEquals(5, run().totalChanges)
        reject(helper, "EquipmentSlot.HEAD", "EquipmentSlot.OFFHAND")
        reject(helper, "weight(actor.getItemBySlot(where))", "weight(actor)")
        reject(item, "0x0DEF", "0x0DEE")
        reject(index, "armor.clear();", "")
        reject(cfg, "new Climate(builder, __mpConfigComment)", "new Climate(builder)")
        reject(helper, "int minimum =", "int minimum = 1 +")
    }

    @Test fun aPeerAppearingAtTheLastWritePreventsAllFivePublications() {
        install()
        val before = snapshot()
        val peer = folder.resolve("Racing.java")
        var moved = 0
        val writer = Forge1165NamespaceWriteback { a, b ->
            Files.move(a, b, ATOMIC_MOVE, REPLACE_EXISTING)
            if (++moved == 5) Files.writeString(peer, "package shelter; class Racing {}")
        }
        val result = Forge1165SlotRecordsPass(marker, writer, configIndex = true, loadout = true).apply(project)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(10, moved)
        assertEquals(before + (peer to "package shelter; class Racing {}"), snapshot())
    }
}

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

class Forge1165EquippedStateTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val folder get() = project.resolve("src/main/java/shelter")
    private val marker get() = root.resolve("marker")
    private val index get() = folder.resolve("Catalog.java")
    private val cfg get() = folder.resolve("Options.java")
    private val item get() = folder.resolve("Suit.java")
    private val mob get() = folder.resolve("Habitat.java")
    private val profile = Forge1165EquippedState.profile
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
                    public final ForgeConfigSpec.IntValue step;
                    public Climate(ForgeConfigSpec.Builder builder) {
                        this.minimum = builder.defineInRange("floor", 6, 0, 40);
                        this.step = builder.defineInRange("step", 3, 0, 18);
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

    private val helper get() = folder.resolve("Observed.java")
    private val api get() = folder.resolve("Rating.java")
    private val contract = """
        package shelter;
        public interface Rating {
            int ceiling();
            int current();
            void set(int n);
        }
    """.trimIndent()
    private val reader = """
        package shelter;
        import net.minecraft.enchantment.EnchantmentHelper;
        import net.minecraft.enchantment.Enchantments;
        import net.minecraft.inventory.EquipmentSlotType;
        import net.minecraft.entity.player.PlayerEntity;
        import net.minecraft.item.ItemStack;
        import net.minecraft.util.math.MathHelper;
        // PlayerEntity and EquipmentSlotType are not rewritten here.
        public final class Observed implements Rating {
            private int reading;
            private final PlayerEntity wearer;
            public Observed(PlayerEntity visitor) {
                this.wearer = visitor;
                this.set(this.ceiling());
            }
            @Override public void set(int n) {
                this.reading = MathHelper.clamp(n, -7, this.ceiling());
            }
            @Override public int current() { return this.reading; }
            @Override public int ceiling() {
                int limit = Options.ROOT.climate.minimum.get();
                ItemStack boots = this.wearer.getItemBySlot(EquipmentSlotType.FEET);
                if (!boots.isEmpty()) {
                    int level = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.DEPTH_STRIDER, boots);
                    if (level > 0) {
                        limit += Options.ROOT.climate.step.get() * level;
                    }
                }
                return limit;
            }
        }
    """.trimIndent()

    private fun install() {
        val supplied = System.getProperty("modporter.equippedState.marker")
        assumeTrue(supplied != null, "Requires exact physical .31 and named target compiler class paths")
        Files.createDirectories(folder)
        Files.writeString(helper, reader)
        Files.writeString(api, contract)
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

    @Test fun liveSingleSlotAndConfigReadsHaveTheSameRolesOnBothSides() {
        install()
        val original = snapshot()
        val plan = run(true)
        assertEquals(original, snapshot())
        val apply = run()
        assertEquals(5, apply.totalChanges, apply.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, apply.totalErrors + apply.totalSkipped)
        assertEquals(plan.passResults.flatMap { it.changes }, apply.passResults.flatMap { it.changes })
        val active = apply.passResults.flatMap { it.ruleOutcomes() }.single { it.changes > 0 }
        assertTrue(active.registered && active.ruleId == profile && active.accepted == 5)
        assertEquals(0, active.fallbacks + active.refused)
        val body = Files.readString(helper)
        assertTrue(body.contains("import net.minecraft.world.item.enchantment.EnchantmentHelper;"))
        assertTrue(body.contains("getItemBySlot(EquipmentSlot.FEET)"))
        assertTrue(body.contains("getItemEnchantmentLevel(Enchantments.DEPTH_STRIDER, boots)"))
        assertTrue(body.contains("Mth.clamp(n, -7, this.ceiling())"))
        assertTrue(body.contains("// PlayerEntity and EquipmentSlotType "))
        assertEquals(contract, Files.readString(api))
        val after = snapshot()
        val again = run()
        assertEquals(0, again.totalChanges + again.totalErrors + again.totalSkipped)
        assertEquals(after, snapshot())
    }

    @Test fun untrustedWearersAndDifferentLookupInputsCannotEnter() {
        install()
        reject(helper, "this.wearer = visitor;", "this.wearer = null;")
        reject(helper, "private final PlayerEntity", "private PlayerEntity")
        reject(helper, "this.wearer.getItemBySlot(EquipmentSlotType.FEET)", "ItemStack.EMPTY")
        reject(helper, "STRIDER, boots", "STRIDER, boots.copy()")
        reject(helper, "STRIDER, boots", "STRIDER, ItemStack.EMPTY")
        reject(helper, "getItemBySlot(EquipmentSlotType.FEET)", "getItemBySlot(EquipmentSlotType.values()[2])")
    }

    @Test fun guardAndProductEdgesStayInTheProvedOrder() {
        install()
        reject(helper, "!boots.isEmpty()", "boots.isEmpty()")
        reject(helper, "level > 0", "level >= 0")
        reject(helper, "level > 0", "level > 1")
        reject(helper, "limit +=", "limit -=")
        reject(helper, "step.get() * level", "step.get() * Math.max(level, 1)")
        reject(helper, "limit += Options.ROOT.climate.step.get() * level;", "limit += level * Options.ROOT.climate.step.get();")
        reject(helper, "return limit;", "return limit + 1;")
    }

    @Test fun bothReadSitesAndTheOriginalDefinitionMustSurvive() {
        install()
        reject(helper, "climate.step.get()", "climate.minimum.get()")
        reject(helper, "Options.ROOT.climate.minimum.get()", "6")
        reject(helper, "Options.ROOT.climate.step.get()", "3")
        reject(cfg, "new Climate(builder)", "null")
        reject(marker, profile, Forge1165PlayerStateBindings.profile)
        reject(marker, profile, Forge1165CapabilityViews.profile)
        Files.delete(api)
        hold()
    }

    @Test fun theTargetAlsoRequiresTypedStockSemantics() {
        install()
        assertEquals(5, run().totalChanges)
        reject(helper, "STRIDER, boots", "STRIDER, ItemStack.EMPTY")
        reject(helper, "level > 0", "level == 0")
        reject(helper, "this.wearer = visitor;", "this.wearer = null;")
        reject(helper, "ItemStack boots", "final Object unused = null; ItemStack boots")
        reject(index, "armor.clear();", "")
        reject(item, "0x0DEF", "0x0DEE")
    }

    @Test fun aNewPeerIsNotOverwrittenByAStaleWholeGraph() {
        install()
        val before = snapshot()
        val peer = folder.resolve("Later.java")
        var moved = 0
        val writer = Forge1165NamespaceWriteback { src, dest ->
            Files.move(src, dest, ATOMIC_MOVE, REPLACE_EXISTING)
            if (++moved == 5) Files.writeString(peer, "package shelter; class Later {}")
        }
        val result = Forge1165SlotRecordsPass(marker, writer, configIndex = true, loadout = true,
            playerModel = true, providerView = true, equippedState = true).apply(project)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(10, moved)
        assertEquals(before + (peer to "package shelter; class Later {}"), snapshot())
    }
}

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

class Forge1165StatePackageTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val folder get() = project.resolve("src/main/java/shelter")
    private val marker get() = root.resolve("marker")
    private val index get() = folder.resolve("Catalog.java")
    private val cfg get() = folder.resolve("Options.java")
    private val item get() = folder.resolve("Suit.java")
    private val mob get() = folder.resolve("Habitat.java")
    private val profile = Forge1165StatePackage.profile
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

    private val owner get() = folder.resolve("Panel.java")
    private val resources get() = project.resolve("src/main/resources")
    private val manifest get() = resources.resolve("META-INF/mods.toml")
    private val pack get() = resources.resolve("pack.mcmeta")
    private val language get() = resources.resolve("assets/haven/lang/en_us.json")
    private val entry = """
        package shelter;
        import net.minecraftforge.fml.ModLoadingContext;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.config.ModConfig;
        import net.minecraftforge.fml.config.ModConfig.Type;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        @Mod(Panel.ID)
        public final class Panel {
            public static final String ID = "haven";
            public Panel() {
                ModLoadingContext.get().registerConfig(Type.SERVER, Options.SPEC);
                FMLJavaModLoadingContext.get().getModEventBus().addListener(this::sync);
            }
            private void sync(ModConfig.ModConfigEvent msg) {
                if (msg.getConfig().getModId().equals(ID)) {
                    Catalog.refresh();
                }
            }
        }
    """.trimIndent()
    private val descriptor = """
        modLoader="javafml"
        loaderVersion="[36,41)"
        license="MIT"
        [[mods]]
        modId="haven"
        version="1.2.1"
        displayName="Haven"
    """.trimIndent()
    private val pack6 = """{"pack":{"description":"Haven","pack_format":6}}"""
    private val entryText = """{"tooltip.haven.ceiling":"Warmth: %s"}"""
    private fun install() {
        val supplied = System.getProperty("modporter.equippedPackage.marker")
        assumeTrue(supplied != null, "Requires exact physical .31 and named target compiler class paths")
        Files.createDirectories(folder)
        Files.createDirectories(language.parent)
        Files.createDirectories(manifest.parent)
        Files.writeString(owner, entry)
        Files.writeString(manifest, descriptor)
        Files.writeString(language, entryText)
        Files.writeString(pack, pack6)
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

    @Test fun twoRegisteredRolesPublishTheEntireCohortOnce() {
        install()
        val original = snapshot()
        val plan = run(true)
        assertEquals(original, snapshot())
        val apply = run()
        assertEquals(7, apply.totalChanges, apply.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, apply.totalErrors + apply.totalSkipped)
        assertEquals(plan.passResults.flatMap { it.changes }, apply.passResults.flatMap { it.changes })
        val active = apply.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(profile to 6, Forge1165ConfigPackage.rule to 1), active.associate { it.ruleId to it.accepted })
        assertTrue(active.all { it.registered && it.fallbacks + it.refused == 0 })
        assertEquals(pack6.replace(":6", ":8"), Files.readString(pack))
        assertEquals(descriptor, Files.readString(manifest))
        assertEquals(entryText, Files.readString(language))
        assertEquals(entry.replace("ModConfig.ModConfigEvent", "net.minecraftforge.fml.event.config.ModConfigEvent"), Files.readString(owner))
        assertTrue(Files.readString(helper).contains("getItemBySlot(EquipmentSlot.FEET)"))
        val after = snapshot()
        val again = run()
        assertEquals(0, again.totalChanges + again.totalErrors + again.totalSkipped)
        assertEquals(after, snapshot())
        reject(pack, ":8", ":6")
    }

    @Test fun watchDeliveryIsNotAUserVisibleCounter() {
        install()
        reject(owner, "Catalog.refresh();", "Catalog.refresh(); Catalog.refresh();")
        reject(owner, "Catalog.refresh();", "System.out.println(msg); Catalog.refresh();")
        reject(owner, "public Panel()", "public static int count; public Panel()")
        Files.writeString(owner, entry.replace("public Panel()", "public static int count; public Panel()")
            .replace("Catalog.refresh();", "count++; Catalog.refresh();"))
        hold()
    }

    @Test fun onlyMatchingMetadataAndAnExactlyBoundOwnerCanProceed() {
        install()
        reject(pack, ":6", ":8")
        reject(language, "}", """, "tooltip.haven.ceiling":"bad"}""")
        reject(manifest, "haven", "haven2")
        reject(manifest, "[36,41)", "[36,40)")
        reject(owner, "Type.SERVER, Options.SPEC", "Type.SERVER, null")
        reject(owner, "msg.getConfig().getModId().equals(ID)", "true")
        reject(owner, "Catalog.refresh();", "")
        reject(marker, profile, Forge1165EquippedState.profile)
        Files.writeString(resources.resolve("data.json"), "{}")
        hold()
    }

    private fun transactional(writer: Forge1165NamespaceWriteback) {
        val pass = Forge1165SlotRecordsPass(marker, writer, configIndex = true, loadout = true,
            playerModel = true, providerView = true, equippedState = true, packaged = true)
        assertTrue(pass.apply(project).errorCount > 0)
        val route = pass.route(emptyList(), Forge1165ConfigPackage.stage(6, 8), true)
        val prior = route.dropLast(1).map { it.apply(project) }
        assertTrue(prior.all { it.errorCount == 0 && it.changes.isEmpty() }, prior.flatMap { it.errors }.joinToString())
        val result = pass.apply(project, prior)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
    }

    @Test fun metadataMoveFailureRestoresAllJava() {
        install()
        val before = snapshot()
        var moved = 0
        transactional(Forge1165NamespaceWriteback { from, to ->
            if (to == pack) throw java.io.IOException("metadata interrupted")
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            ++moved
        })
        assertEquals(12, moved)
        assertEquals(before, snapshot())
    }

    @Test fun lateTranslationChangeRollsBackBothRolesWithoutOverwritingTheEditor() {
        install()
        val before = snapshot()
        var moved = 0
        transactional(Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            if (++moved == 7) Files.writeString(language, "{}")
        })
        assertEquals(14, moved)
        assertEquals(before + (language to "{}"), snapshot())
    }
}

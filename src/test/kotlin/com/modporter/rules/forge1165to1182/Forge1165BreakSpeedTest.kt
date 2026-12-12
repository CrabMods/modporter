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

class Forge1165BreakSpeedTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val folder get() = project.resolve("src/main/java/shelter")
    private val marker get() = root.resolve("marker")
    private val index get() = folder.resolve("Catalog.java")
    private val cfg get() = folder.resolve("Options.java")
    private val item get() = folder.resolve("Suit.java")
    private val mob get() = folder.resolve("Habitat.java")
    private val profile = Forge1165BreakSpeed.profile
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
                public final ForgeConfigSpec.BooleanValue enabled;
                public static final class Climate {
                    public final ForgeConfigSpec.IntValue minimum;
                    public final ForgeConfigSpec.IntValue step;
                    public final ForgeConfigSpec.DoubleValue base;
                    public final ForgeConfigSpec.DoubleValue coefficient;
                    public Climate(ForgeConfigSpec.Builder builder) {
                        this.minimum = builder.defineInRange("floor", 6, 0, 40);
                        this.step = builder.defineInRange("step", 3, 0, 18);
                        this.base = builder.defineInRange("base", 1.6D, 0.0D, 10.0D);
                        this.coefficient = builder.defineInRange("coefficient", 1.04D, 0.0D, 10.0D);
                    }
                }
                public final ForgeConfigSpec.ConfigValue<List<? extends String>> suits;
                public final ForgeConfigSpec.ConfigValue<List<? extends String>> habitats;
                public Definitions(ForgeConfigSpec.Builder builder) {
                    this.climate = new Climate(builder);
                    this.enabled = builder.comment("rate adjustment").define("enabled", true);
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
    private val accumulator = """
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

    private val callback get() = project.resolve("src/main/java/hills/Surface.java")
    private val published get() = root.resolve("vendor/legacy/Identity.class")
    private val subscriber = """
        package hills;
        import legacy.Identity; // do not eat this note
        import shelter.Options;
        import shelter.Observer;
        import net.minecraft.enchantment.EnchantmentHelper;
        import net.minecraft.enchantment.Enchantments;
        import net.minecraft.entity.player.PlayerEntity;
        import net.minecraft.inventory.EquipmentSlotType;
        import net.minecraft.item.ItemStack;
        import net.minecraft.tags.FluidTags;
        import net.minecraftforge.event.entity.player.PlayerEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        @Mod.EventBusSubscriber(modid = Identity.CODE)
        public final class Surface {
            @SubscribeEvent
            public static void rate(PlayerEvent.BreakSpeed packet) {
                if (!Options.ROOT.enabled.get()) { return; }
                final PlayerEntity actor = packet.getPlayer();
                if (actor.isInWater()) {
                    float scale = 1f + (float) Observer.weight(actor);
                    if (actor.isEyeInFluid(FluidTags.WATER)) {
                        final ItemStack worn = actor.getItemBySlot(EquipmentSlotType.HEAD);
                        final int tier = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.AQUA_AFFINITY, worn);
                        scale *= Options.ROOT.climate.base.get();
                        if (tier > 0) {
                            scale *= Options.ROOT.climate.coefficient.get() * tier;
                        } else { scale *= 5F; }
                    }
                    if (!actor.isOnGround()) { scale *= 5f; }
                    packet.setNewSpeed(packet.getNewSpeed() * scale);
                }
            }
        }
    """.trimIndent()
    private fun digest(bytes: ByteArray) = java.util.HexFormat.of().formatHex(
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun compileOwner(rows: List<String>, annotation: String, field: String) {
        val source = Files.createDirectories(root.resolve("src/legacy")).resolve("Identity.java")
        Files.writeString(source, """
            package legacy;
            import net.minecraftforge.fml.common.Mod;
            @Mod("$annotation")
            public final class Identity { public static final String CODE = "$field"; }
        """.trimIndent())
        val sdk = (rows.slice(1..1) + rows.slice(4..9) + rows[16]).joinToString(java.io.File.pathSeparator)
        val result = javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "--release", "8", "-proc:none", "-implicit:none", "-sourcepath", "", "-classpath", sdk,
            "-d", root.resolve("vendor").toString(), source.toString())
        assertEquals(0, result)
        Files.write(marker, listOf(profile) + rows.drop(1) +
            listOf("legacy.Identity", published.toString(), digest(Files.readAllBytes(published))))
    }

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
        Files.writeString(folder.resolve("Observer.java"), accumulator)
        Files.createDirectories(callback.parent)
        Files.writeString(callback, subscriber)
        val rows = Files.readAllLines(Path.of(requireNotNull(supplied)))
        assertEquals(19, rows.size)
        assertEquals(Forge1165StatePackage.profile, rows.first())
        compileOwner(rows, "haven", "haven")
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

    private fun transactional(writer: Forge1165NamespaceWriteback) {
        val pass = Forge1165SlotRecordsPass(marker, writer, configIndex = true, loadout = true,
            playerModel = true, providerView = true, equippedState = true, packaged = true, breakSpeed = true)
        assertTrue(pass.apply(project).errorCount > 0)
        val route = pass.route(emptyList(), Forge1165ConfigPackage.stage(6, 8), true)
        val prior = route.dropLast(1).map { it.apply(project) }
        assertTrue(prior.all { it.errorCount == 0 && it.changes.isEmpty() }, prior.flatMap { it.errors }.joinToString())
        val result = pass.apply(project, prior)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
    }

    @Test fun annotationConstantAndLiveReadSurviveAFullPublishAndReplay() {
        install()
        val original = snapshot()
        val preview = run(true)
        assertEquals(original, snapshot())
        val applied = run()
        assertEquals(9, applied.totalChanges, applied.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(preview.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        val active = applied.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(profile to 8, Forge1165ConfigPackage.rule to 1), active.associate { it.ruleId to it.accepted })
        val converted = Files.readString(callback)
        assertTrue(" // do not eat this note" in converted && "legacy.Identity" !in converted && "Identity.CODE" !in converted)
        assertTrue("@Mod.EventBusSubscriber(modid = \"haven\")" in converted)
        assertTrue("final Player actor = packet.getPlayer();" in converted)
        assertTrue("getItemBySlot(EquipmentSlot.HEAD)" in converted)
        assertTrue("packet.setNewSpeed(packet.getNewSpeed() * scale);" in converted)
        assertEquals(pack6.replace(":6", ":8"), Files.readString(pack))
        val after = snapshot()
        val replay = run()
        assertEquals(0, replay.totalErrors + replay.totalSkipped + replay.totalChanges)
        assertEquals(after, snapshot())
        reject(callback, "\"haven\"", "\"different\"")
        reject(callback, "actor.isInWater()", "actor.isUnderWater()")
        reject(pack, ":8", ":6")
    }

    @Test fun neitherTimingNorLegacyFieldSelectionCanSlide() {
        install()
        reject(callback, "getNewSpeed()", "getOriginalSpeed()")
        reject(callback, "FluidTags.WATER", "FluidTags.LAVA")
        reject(callback, "EquipmentSlotType.HEAD", "EquipmentSlotType.CHEST")
        reject(callback, "Enchantments.AQUA_AFFINITY", "Enchantments.RESPIRATION")
        reject(callback, "climate.base", "climate.coefficient")
        reject(callback, "tier > 0", "tier >= 0")
        reject(callback, "@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)")
        reject(callback, "Identity.CODE)", "Identity.CODE, bus = Mod.EventBusSubscriber.Bus.MOD)")
        reject(callback, "Identity.CODE", "\"haven\"")
        reject(callback, "public final class Surface {", "public final class Surface { static { System.out.println(1); }")
    }

    @Test fun aDeclaredNameOrDigestCannotConferModOwnership() {
        install()
        val bytes = Files.readAllBytes(published)
        reject(marker, digest(bytes), "0".repeat(64))
        reject(marker, "legacy.Identity", "legacy.Second")
        val rows = Files.readAllLines(marker).take(19)
        compileOwner(rows, "another", "haven")
        hold()
        compileOwner(rows, "haven", "another")
        hold()
        Files.write(published, bytes)
        hold()
    }

    @Test fun lateOwnerEditUndoesBothJavaAndMetadataButNotTheEditedProducer() {
        install()
        val before = snapshot()
        val edited = Files.readAllBytes(published).also { it[it.lastIndex] = (it.last() + 1).toByte() }
        var changed = false
        transactional(Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            if (!changed && to == pack) {
                changed = true
                Files.write(published, edited)
            }
        })
        assertTrue(changed)
        assertArrayEquals(edited, Files.readAllBytes(published))
        assertEquals(before, snapshot())
    }
}

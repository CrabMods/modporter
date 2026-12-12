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

class Forge1165ArmorMaterialsTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val javaRoot get() = project.resolve("src/main/java")
    private val first get() = javaRoot.resolve("fiber/Threaded.java")
    private val second get() = javaRoot.resolve("rack/Catalog.java")
    private val marker get() = root.resolve("registrars.txt")
    private val binary get() = root.resolve("vendor/legacy/Label.class")
    private val profile = Forge1165ArmorMaterials.profile

    private val config get() = javaRoot.resolve("dye/Palette.java")
    private val definition = """
        package dye;
        import java.util.Arrays;
        import java.util.List;
        import net.minecraftforge.common.ForgeConfigSpec;
        import org.apache.commons.lang3.tuple.Pair;
        public class Palette {
            public static final Values GROUP;
            public static final ForgeConfigSpec SPEC;
            static {
                final Pair<Values, ForgeConfigSpec> made = new ForgeConfigSpec.Builder().configure(Values::new);
                GROUP = made.getLeft();
                SPEC = made.getRight();
            }
            public static class Values {
                public final Row wool;
                public final Row flax;
                public Values(ForgeConfigSpec.Builder b) {
                    this.wool = new Row(b, "wool", 20, 5, new Integer[] { 2, 3, 5, 7 }, 0.0D, 0.0D);
                    this.flax = new Row(b, "flax", 40, 6, new Integer[] { 1, 4, 9, 2 }, 0.1D, 0.2D);
                }
                public static class Row {
                    public final ForgeConfigSpec.IntValue life;
                    public final ForgeConfigSpec.IntValue magic;
                    public final ForgeConfigSpec.ConfigValue<List<? extends Integer>> panel;
                    public final ForgeConfigSpec.DoubleValue rank;
                    public final ForgeConfigSpec.DoubleValue drag;
                    public Row(ForgeConfigSpec.Builder b, String n, int t, int m, Integer[] a, double r, double d) {
                        b.comment("").push(n);
                        this.life = b.comment("").defineInRange("life", t, 0, 2000);
                        this.magic = b.comment("Bonus").defineInRange("magic", m, 0, 100);
                        this.panel = b.comment("").defineList("panel", Arrays.asList(a), i -> true);
                        this.rank = b.comment("").defineInRange("rank", r, 0.0D, 20.0D);
                        this.drag = b.comment("").defineInRange("drag", d, -1.0D, 1.0D);
                        b.pop();
                    }
                }
            }
        }
    """.trimIndent()
    private val items = """
        package rack;
        import dye.Palette;
        import fiber.Threaded;
        public final class Catalog {
            public static class Coats {
                public static final Threaded WARM = new Threaded("coarse", Palette.GROUP.wool);
                public static final Threaded FINE = new Threaded("smooth", Palette.GROUP.flax);
            }
        }
    """.trimIndent()
    private val shape = """
        package fiber;
        import legacy.Label;
        import dye.Palette;
        import net.minecraft.inventory.EquipmentSlotType;
        import net.minecraft.item.IArmorMaterial;
        import net.minecraft.item.crafting.Ingredient;
        import net.minecraft.util.SoundEvent;
        import net.minecraft.util.SoundEvents;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.api.distmarker.OnlyIn;
        public class Threaded implements IArmorMaterial {
            private static final int[] BASE = new int[] { 4, 8, 13, 6 };
            private final String texture;
            private final Palette.Values.Row line;
            private final Ingredient repair;
            public Threaded(String s, Palette.Values.Row p) {
                this(s, p, Ingredient.EMPTY);
            }
            public Threaded(String s, Palette.Values.Row p, Ingredient z) {
                this.texture = Label.ID + ':' + s;
                this.line = p;
                this.repair = z;
            }
            @Override public int getDurabilityForSlot(EquipmentSlotType e) {
                return BASE[e.getIndex()] * this.line.life.get();
            }
            @Override public int getDefenseForSlot(EquipmentSlotType a) {
                return this.line.panel.get().get(a.getIndex());
            }
            @Override public int getEnchantmentValue() { return this.line.magic.get(); }
            @Override public SoundEvent getEquipSound() { return SoundEvents.ARMOR_EQUIP_GENERIC; }
            @Override public Ingredient getRepairIngredient() { return this.repair; }
            // Label.ID, IArmorMaterial and @OnlyIn in this comment remain intact.
            @OnlyIn(Dist.CLIENT)
            @Override public String getName() { return this.texture; }
            @Override public float getToughness() { return (float)(double)this.line.rank.get(); }
            @Override public float getKnockbackResistance() { return (float)(double)this.line.drag.get(); }
        }
    """.trimIndent().replace("\n", "\r\n")

    private fun install(mod: String = "garden", field: String = "garden") {
        val supplied = System.getProperty("modporter.equippedPackage.marker")
        assumeTrue(supplied != null, "Requires patched client/server and the named target compiler class paths")
        val rows = Files.readAllLines(Path.of(requireNotNull(supplied)))
        assertEquals(19, rows.size)
        assertEquals(Forge1165StatePackage.profile, rows.first())
        val source = Files.createDirectories(root.resolve("source/legacy")).resolve("Label.java")
        Files.writeString(source, """
            package legacy;
            import net.minecraftforge.fml.common.Mod;
            @Mod("$mod")
            public final class Label {
                public static final String ID = "$field";
                public static final String OTHER = "$field";
            }
        """.trimIndent())
        val sdk = (listOf(rows[1]) + rows.slice(4..9) + rows[16]).joinToString(java.io.File.pathSeparator)
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "--release", "8", "-proc:none", "-implicit:none", "-sourcepath", "", "-classpath", sdk,
            "-d", root.resolve("vendor").toString(), source.toString()))
        val digest = java.util.HexFormat.of().formatHex(
            java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(binary)))
        Files.writeString(marker, (listOf(profile) + rows.drop(1) +
            listOf("legacy.Label", binary.toString(), digest, "garden")).joinToString("\n", postfix = "\n"))
        Files.createDirectories(first.parent)
        Files.createDirectories(second.parent)
        Files.createDirectories(config.parent)
        Files.writeString(first, shape)
        Files.writeString(second, items)
        Files.writeString(config, definition)
    }

    private fun run(preview: Boolean = false) =
        MigrationEngine.run(project, MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true), PipelineOptions(offline = true, routeRuleInputs = marker), dryRun = preview)
    private fun snapshot() = Files.walk(project).use { paths ->
        paths.filter { Files.isRegularFile(it) }.toList().associateWith { Files.readString(it) }
    }
    private fun hold() {
        val before = snapshot()
        val result = run()
        assertEquals(0, result.totalChanges)
        assertTrue(result.totalErrors + result.totalSkipped > 0)
        assertTrue(result.passResults.flatMap { it.acceptedMatches }.isEmpty())
        assertEquals(before, snapshot())
    }
    private fun reject(path: Path, needle: String, replacement: String) {
        val body = Files.readString(path)
        assertTrue(needle in body)
        Files.writeString(path, body.replace(needle, replacement))
        hold()
        Files.writeString(path, body)
    }

    @Test fun previewPortAndReplayRespectBothSides() {
        install()
        val before = snapshot()
        val plan = run(true)
        assertEquals(before, snapshot())
        val applied = run()
        assertEquals(2, applied.totalChanges, applied.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(plan.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        val active = applied.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(profile to 2), active.associate { it.ruleId to it.accepted })
        val rendered = Files.readString(first)
        assertEquals(items, Files.readString(second))
        assertTrue("import net.minecraft.world.item.ArmorMaterial;" in rendered)
        assertTrue("implements ArmorMaterial" in rendered)
        assertTrue("this.texture = \"garden\" + ':' + s;" in rendered)
        assertTrue("Label.ID, IArmorMaterial and @OnlyIn in this comment remain intact." in rendered)
        assertTrue("@Override public String getName() { return this.texture; }" in rendered)
        assertFalse("distmarker" in rendered || "@OnlyIn(" in rendered)
        assertFalse("\n" in rendered.replace("\r\n", ""))
        assertTrue("e.getIndex()" in rendered && "a.getIndex()" in rendered)
        assertTrue("__mpConfigComment" in Files.readString(config))
        val after = snapshot()
        val replay = run()
        assertEquals(0, replay.totalChanges + replay.totalErrors + replay.totalSkipped)
        assertEquals(after, snapshot())
        reject(first, "@Override public String getName", "@net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT) @Override public String getName")
        reject(first, "\"garden\" +", "\"orchard\" +")
    }

    @Test fun clientOnlyCodeCannotEscapeTheProvedNameRead() {
        install()
        reject(first, "return this.texture;", "return this.texture.toUpperCase();")
        reject(first, "return this.texture;", "return net.minecraft.client.Minecraft.getInstance().toString();")
        reject(first, "Dist.CLIENT", "Dist.DEDICATED_SERVER")
        reject(first, "@Override public String getName", "public String getName")
        reject(first, "private final String texture", "private String texture")
        reject(first, "return this.repair;", "return Ingredient.EMPTY;")
    }

    @Test fun validateArrayIndexCastsAndSectionProducers() {
        install()
        reject(first, "e.getIndex()", "e.ordinal()")
        reject(first, "a.getIndex()", "2")
        reject(first, "4, 8, 13, 6", "4, 8, 13")
        reject(first, "this.line.magic.get()", "this.line.life.get()")
        reject(first, "(float)(double)this.line.rank.get()", "this.line.rank.get().floatValue()")
        reject(config, "\"life\", t,", "\"life\", m,")
        reject(config, "Arrays.asList(a)", "Arrays.asList(5, 1, 2, 4)")
        reject(config, "-1.0D, 1.0D", "-r, 1.0D")
    }

    @Test fun independentKeysSeparateSectionsAndOwnerEvidenceAreMandatory() {
        install()
        reject(second, "\"coarse\"", "\"smooth\"")
        reject(second, "Palette.GROUP.wool", "Palette.GROUP.flax")
        reject(second, "Palette.GROUP.wool", "null")
        reject(first, "this.texture = Label.ID", "this.texture = \"garden\"")
        reject(first, "this.texture = Label.ID", "this.texture = \"other\"")
        Files.writeString(marker, Files.readString(marker).removeSuffix("garden\n") + "elsewhere\n")
        hold()
    }

    @Test fun oldAnnotationAndConstantMustAgree() {
        install(mod = "orchard")
        hold()
        install(field = "orchard")
        hold()
    }

    @Test fun aLateCatalogEditRestoresOwnedOutputsNotExternalChanges() {
        install()
        var fired = false
        val changed = items + "\n// edit from another writer\n"
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            if (!fired && (to == first || to == config)) {
                fired = true
                Files.writeString(second, changed)
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, armorMaterials = true)
        val result = pass.apply(project, inventory(pass))
        assertTrue(fired)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(mapOf(first to shape, second to changed, config to definition), snapshot())
    }

    private fun inventory(pass: Forge1165SlotRecordsPass): List<com.modporter.core.pipeline.PassResult> {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true)
        val resources = Forge1165ToForge1182RulePackProvider().create(context, PipelineOptions(offline = true)).first()
        assertEquals("Forge translation-only pack metadata", resources.name)
        val route = pass.route(emptyList(), resources, true)
        val preceding = route.dropLast(1).map { it.apply(project) }
        assertTrue(preceding.all { it.errorCount == 0 && it.skipped.isEmpty() && it.changes.isEmpty() },
            preceding.flatMap { it.errors }.joinToString())
        return preceding
    }
}

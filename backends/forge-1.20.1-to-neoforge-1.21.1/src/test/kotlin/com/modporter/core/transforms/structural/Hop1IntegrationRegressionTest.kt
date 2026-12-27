package com.modporter.core.transforms.structural

import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Hop1IntegrationRegressionTest {
    private val pass = StructuralRefactorPass()

    private val dyePanel = """
        package example;
        import net.minecraft.world.item.DyeColor;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.HorizontalDirectionalBlock;
        public class Panel extends HorizontalDirectionalBlock {
            private final DyeColor shade;
            public Panel(DyeColor tint) {
                super(Block.Properties.of().mapColor(tint).strength(0.8F)
                    .forceSolidOn().isValidSpawn((s, w, p, e) -> Options.allowed.get()));
                shade = tint;
            }
        }
    """.trimIndent()

    @Test
    fun dyeOnlyConstructorKeepsColorAndRebuildsOriginalBlock() {
        val source = dyePanel
        val dir = Files.createTempDirectory("hop1-dye-codec-")
        try {
            val file = dir.resolve("Panel.java")
            file.writeText(source)
            assertEquals(1, pass.addBaseEntityBlockCodec(dir, dryRun = true).size)
            assertEquals(source, file.readText())
            assertEquals(1, pass.addBaseEntityBlockCodec(dir, dryRun = false).size)
            val out = file.readText()
            assertContains(out, "net.minecraft.world.item.DyeColor.CODEC.fieldOf(\"color\").xmap(Panel::new, block -> block.shade)")
            assertContains(out, "protected com.mojang.serialization.MapCodec<? extends net.minecraft.world.level.block.HorizontalDirectionalBlock> codec()")
            assertContains(out, source.substringAfter("extends HorizontalDirectionalBlock {"))
            assertTrue(pass.addBaseEntityBlockCodec(dir, dryRun = false).isEmpty())
            assertEquals(out, file.readText())
            val same = source.replace("shade", "tint").replace("tint = tint;", "this.tint = tint;")
            assertContains(pass.buildCodecBackedBlockConstructorInitializer(same, "Panel")!!.expression, "block.tint")
            for (unsafe in listOf(
                source.replace("import net.minecraft.world.item.DyeColor;", "import foreign.DyeColor;"),
                source.replace("import net.minecraft.world.level.block.HorizontalDirectionalBlock;", "import other.HorizontalDirectionalBlock;"),
                source.replace("final DyeColor", "DyeColor"),
                source.replace("shade = tint", "shade = DyeColor.BLUE"),
                source.replace("mapColor(tint)", "mapColor(DyeColor.RED)"),
                source.replace("DyeColor tint", "DyeColor... tint"),
                source.replace("shade = tint;", "record(tint); shade = tint;"),
                source.replace("private final", "static int CODEC; private final"),
                source.replace("private final", "private int count; private final"),
                source.replace("private final", "Panel(int v) { this(DyeColor.WHITE); } private final"),
                source.replace("public class Panel", "public class Panel<DyeColor>"),
                source.replace("public Panel(DyeColor tint)", "public Panel(DyeColor tint) throws Exception"),
            )) assertEquals(null, pass.buildCodecBackedBlockConstructorInitializer(unsafe, "Panel"), unsafe)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun dyeWithSuppliedPropertiesKeepsGenericCodecAndConstructorOrder() {
        val dir = Files.createTempDirectory("hop1-properties-codec-")
        try {
            val file = dir.resolve("Panel.java")
            for ((params, args) in listOf(
                "Properties props, DyeColor tint" to "properties, tint",
                "DyeColor tint, Properties props" to "tint, properties",
            )) {
                val source = dyePanel.substringBefore("public Panel(") +
                    "public Panel($params) { super(props); shade = tint; } }"
                file.writeText(source)
                assertEquals(1, pass.addBaseEntityBlockCodec(dir, dryRun = false).size)
                val out = file.readText()
                assertContains(out, "RecordCodecBuilder.mapCodec(")
                assertContains(out, "DyeColor.CODEC.fieldOf(\"tint\").forGetter(o -> o.shade)")
                assertContains(out, "propertiesCodec()")
                assertContains(out, "(tint, properties) -> new Panel($args)")
                assertFalse(out.contains(".xmap("))
            }
            val simple = dyePanel.substringBefore("private final") +
                "static final DyeColor DEFAULT = DyeColor.RED; public Panel(Properties props) { super(props); } }"
            file.writeText(simple)
            assertEquals(1, pass.addBaseEntityBlockCodec(dir, dryRun = false).size)
            assertContains(file.readText(), "CODEC = simpleCodec(Panel::new);")
            assertFalse(file.readText().contains(".xmap("))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun unprovenDyeOnlyConstructorsRemainUnchangedThroughCodecPass() {
        val dir = Files.createTempDirectory("hop1-unsupported-dye-")
        try {
            val file = dir.resolve("Panel.java")
            for (source in listOf(
                dyePanel.replace("shade = tint", "shade = DyeColor.BLUE"),
                dyePanel.replace("mapColor(tint)", "mapColor(DyeColor.RED)"),
                dyePanel.replace("final DyeColor", "DyeColor"),
                dyePanel.replace("net.minecraft.world.item.DyeColor", "other.DyeColor"),
                dyePanel.replace("DyeColor tint", "DyeColor tint, int extra"),
            )) {
                file.writeText(source)
                assertEquals(null, pass.buildCodecBackedBlockConstructorInitializer(source, "Panel"), source)
                for (dryRun in listOf(true, false)) {
                    assertTrue(pass.addBaseEntityBlockCodec(dir, dryRun).isEmpty(), source)
                    assertEquals(source, file.readText())
                }
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private val guardedSpawn = """
        package example;
        import javax.annotation.Nullable;
        import example.Options;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.SpawnPlacements;
        import net.minecraft.world.level.*;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.HorizontalDirectionalBlock;
        import net.minecraft.world.level.block.state.BlockState;
        class Sample extends HorizontalDirectionalBlock {
            Sample() {
                super(Block.Properties.of()
                    .strength(0.8F).forceSolidOn() // trailing trivia
                );
            }
            @Override
            public boolean isValidSpawn(BlockState s, BlockGetter g, BlockPos p, SpawnPlacements.Type t, @Nullable EntityType<?> e) {
                return Options.GENERAL.enabled.get() && super.isValidSpawn(s, g, p, t, e);
            }
        }
    """.trimIndent()

    @Test
    fun guardedSpawnKeepsLiveConditionAndDefaultWithoutRecursion() {
        val source = guardedSpawn
        val out = pass.migrateLegacyBlockValidSpawnOverrides(source)
        assertContains(out, ".forceSolidOn().isValidSpawn((s, g, p, e) -> Options.GENERAL.enabled.get() && " +
            "s.isFaceSturdy(g, p, net.minecraft.core.Direction.UP) && s.getLightEmission(g, p) < 14) // trailing trivia")
        assertFalse(out.contains("SpawnPlacements"))
        assertFalse(out.contains("super.isValidSpawn"))
        assertEquals(out, pass.migrateLegacyBlockValidSpawnOverrides(out))
        for (unsafe in listOf(
            source.replace("p, t, e", "p, null, e"),
            source.replace(".forceSolidOn()", ".isValidSpawn(anotherPredicate)"),
            source.replace("Block.Properties.of()", "Block.Properties.ofFullCopy(OTHER)"),
            source.replace("&&", "||"),
            source.replace("Options.GENERAL", "this.options"),
            source.replace("Sample()", "Sample(int p)"),
            source.replace("Sample()", "Sample(int net)"),
            source.replace("extends HorizontalDirectionalBlock", "extends foreign.HorizontalDirectionalBlock"),
            source.replace("import example.Options;", "import example.Options; import static foreign.Lib.Options;"),
            source.replace("import net.minecraft.world.level.*;", "import foreign.BlockGetter;"),
            source.replace("import net.minecraft.world.level.block.HorizontalDirectionalBlock;", "import foreign.HorizontalDirectionalBlock;"),
            source.replace("return Options", "audit(); return Options")
        )) assertEquals(unsafe, pass.migrateLegacyBlockValidSpawnOverrides(unsafe))
    }

    @Test
    fun generatedSpawnPredicateMatchesForge1201DefaultAcrossAllLightLevels() {
        // IForgeBlock.isValidSpawn delegates to the state's predicate. Forge 1.20.1
        // patches BlockBehaviour.Properties.f_60897_ to read emission at the given position.
        val out = pass.migrateLegacyBlockValidSpawnOverrides(guardedSpawn)
        val lambda = out.substringAfter(".isValidSpawn(").substringBefore(") // trailing trivia")
        val dir = Files.createTempDirectory("hop1-spawn-default-")
        try {
            val file = dir.resolve("SpawnProbe.java")
            file.writeText("""
                package net.minecraft.core;
                enum Direction { UP, DOWN, NORTH, SOUTH, EAST, WEST }
                public class SpawnProbe {
                    interface Spawn { boolean test(SpawnProbe state, Object level, Object pos, Object entity); }
                    static class Options {
                        static final Options GENERAL = new Options();
                        final java.util.concurrent.atomic.AtomicBoolean enabled = new java.util.concurrent.atomic.AtomicBoolean();
                    }
                    static final Spawn migrated = $lambda;
                    final Object level = new Object(), pos = new Object();
                    boolean sturdy;
                    int light, faceCalls, lightCalls;
                    boolean isFaceSturdy(Object world, Object at, Direction face) {
                        if (world != level || at != pos || face != Direction.UP) throw new AssertionError();
                        faceCalls++;
                        return sturdy;
                    }
                    int getLightEmission(Object world, Object at) {
                        if (world != level || at != pos) throw new AssertionError();
                        lightCalls++;
                        return light;
                    }
                    public static boolean run(boolean enabled, boolean up, int emission) {
                        Options.GENERAL.enabled.set(enabled);
                        SpawnProbe state = new SpawnProbe();
                        state.sturdy = up;
                        state.light = emission;
                        boolean result = migrated.test(state, state.level, state.pos, null);
                        if (state.faceCalls != (enabled ? 1 : 0) || state.lightCalls != (enabled && up ? 1 : 0))
                            throw new AssertionError("spawn checks must short-circuit");
                        return result;
                    }
                }
            """.trimIndent())
            val compiler = checkNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
            assertEquals(0, compiler.run(null, null, null, "-proc:none", "-d", dir.toString(), file.toString()))
            java.net.URLClassLoader(arrayOf(dir.toUri().toURL()), null).use { loader ->
                val run = loader.loadClass("net.minecraft.core.SpawnProbe")
                    .getMethod("run", Boolean::class.java, Boolean::class.java, Int::class.java)
                for (enabled in listOf(false, true)) for (up in listOf(false, true)) for (light in 0..15) {
                    assertEquals(enabled && up && light < 14, run.invoke(null, enabled, up, light) as Boolean,
                        "enabled=$enabled, UP sturdy=$up, emission=$light")
                }
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `copied custom data writeback refuses early exit before first write and migrates early exit after write`() {
        val earlyBeforeWrite = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class TagUtil {
                static void early(ItemStack stack, boolean skip) {
                    CompoundTag tag = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();
                    if (skip)
                        return;
                    tag.putInt("Count", 1);
                }
            }
        """.trimIndent()
        assertEquals(earlyBeforeWrite, CopiedCustomDataWrites.migrate(earlyBeforeWrite))

        val earlyAfterWrite = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class TagUtil {
                static boolean apply(ItemStack stack, boolean ok) {
                    CompoundTag tag = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();
                    if (ok) {
                        tag.putInt("Count", 1);
                        return true;
                    }
                    return false;
                }
            }
        """.trimIndent()
        val migrated = CopiedCustomDataWrites.migrate(earlyAfterWrite)
        assertContains(migrated, "stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));")
    }

    @Test
    fun `getBaseExperienceReward keeps protected on vanilla subclasses and widens only on custom bases`() {
        val vanillaSub = """
            package example;
            import net.minecraft.world.entity.TamableAnimal;
            class CustomPet extends TamableAnimal {
                @Override
                protected int getBaseExperienceReward() {
                    return super.getBaseExperienceReward();
                }
            }
        """.trimIndent()
        assertEquals(vanillaSub, pass.migrateGetBaseExperienceRewardVisibility(vanillaSub))

        val customBaseSub = """
            package example;
            class CustomMaidChild extends ExternalPublicBase {
                @Override
                protected int getBaseExperienceReward() {
                    return 5;
                }
            }
        """.trimIndent()
        assertContains(pass.migrateGetBaseExperienceRewardVisibility(customBaseSub), "public int getBaseExperienceReward()")
    }

    @Test
    fun `wave4 damage bonus uses in-scope DamageSource and fails closed when absent`() {
        val withSource = """
            package example;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.enchantment.EnchantmentHelper;
            class Combat {
                float hit(LivingEntity target, DamageSource src, ItemStack weapon) {
                    return EnchantmentHelper.getDamageBonus(weapon, target.getMobType());
                }
            }
        """.trimIndent()
        val migrated = pass.migrateEnchantmentHelperGetDamageBonus(withSource)
        assertContains(migrated, "EnchantmentHelper.modifyDamage(modporterSl, weapon, target, src, 0.0F)")
        assertFalse(migrated.contains("damageSources().generic()"), migrated)

        val withoutSource = """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.enchantment.EnchantmentHelper;
            class CombatNoSource {
                float hit(LivingEntity target, ItemStack weapon) {
                    return EnchantmentHelper.getDamageBonus(weapon, target.getMobType());
                }
            }
        """.trimIndent()
        assertEquals(withoutSource, pass.migrateEnchantmentHelperGetDamageBonus(withoutSource))
    }

    @Test
    fun `dimension packet send rewrites only server level dimension calls and leaves bare ResourceKey for wrapper`() {
        val source = """
            package example;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.network.PacketDistributor;
            class Net {
                void byLevel(ServerLevel level, Object pkt) {
                    CHANNEL.send(PacketDistributor.DIMENSION.with(() -> level.dimension()), pkt);
                }
                void byKey(ResourceKey<Level> dimension, Object pkt) {
                    CHANNEL.send(PacketDistributor.DIMENSION.with(() -> dimension), pkt);
                }
            }
        """.trimIndent()
        val migrated = pass.rewriteSimpleChannelSendCallsInText(source, setOf("CHANNEL"))
        assertContains(migrated, "PacketDistributor.sendToPlayersInDimension(level, pkt);")
        assertContains(migrated, "CHANNEL.send(PacketDistributor.DIMENSION.with(() -> dimension), pkt);")
        assertFalse(migrated.contains("sendToPlayersInDimension(dimension"), migrated)
    }

    @Test
    fun `single-arg forge common tag parses migrate at tag sinks and stay untouched on non-tag, custom, and near-miss inputs`() {
        val dir = Files.createTempDirectory("hop1-common-tag-single-arg-")
        try {
            val file = dir.resolve("src/main/java/example/CropLookup.java")
            file.parent.createDirectories()
            file.writeText(
                """
                package example;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.tags.ItemTags;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.item.Item;
                public class CropLookup {
                    static final TagKey<Item> CROPS = ItemTags.create(ResourceLocation.parse("forge:crops"));
                    static final TagKey<Item> BERRIES = ItemTags.create(ResourceLocation.parse("forge:berries"));
                    static final String PLAIN_LITERAL = "forge:crops";
                    static final ResourceLocation NON_TAG = ResourceLocation.parse("forge:crops");
                    static final TagKey<Item> OWN_NS = ItemTags.create(ResourceLocation.parse("mymod:crops"));
                    static final TagKey<Item> NEAR_NS = ItemTags.create(ResourceLocation.parse("forge_extra:crops"));
                    static final TagKey<Item> CROPS_EXTRA = ItemTags.create(ResourceLocation.parse("forge:crops_extra"));
                    static final TagKey<Item> BERRIES_EXTRA = ItemTags.create(ResourceLocation.parse("forge:berries_extra"));
                    static final String NON_TAG_EXTRA = "forge:crops_extra";
                }
                """.trimIndent()
            )
            LegacyCommonTagNamespaces.migrate(dir, dryRun = false)
            val after = file.readText()
            // Positive: legacy forge common tags at TagKey sinks migrate to NeoForge c: namespace & normalized paths.
            assertTrue(after.contains("""CROPS = ItemTags.create(ResourceLocation.parse("c:crops"))"""), after)
            assertTrue(after.contains("""BERRIES = ItemTags.create(ResourceLocation.parse("c:foods/berry"))"""), after)
            // Negative: plain string literals, non-tag ResourceLocation parses, custom namespaces, and near-miss namespaces stay unchanged.
            assertTrue(after.contains("""PLAIN_LITERAL = "forge:crops";"""), after)
            assertTrue(after.contains("""NON_TAG = ResourceLocation.parse("forge:crops")"""), after)
            assertTrue(after.contains("""OWN_NS = ItemTags.create(ResourceLocation.parse("mymod:crops"))"""), after)
            assertTrue(after.contains("""NEAR_NS = ItemTags.create(ResourceLocation.parse("forge_extra:crops"))"""), after)
            assertTrue(after.contains("""NON_TAG_EXTRA = "forge:crops_extra";"""), after)
            // Near-miss paths: legacy forge namespace moves to c: while preserving the exact non-matching suffix without false path renames.
            assertTrue(after.contains("""CROPS_EXTRA = ItemTags.create(ResourceLocation.parse("c:crops_extra"))"""), after)
            assertTrue(after.contains("""BERRIES_EXTRA = ItemTags.create(ResourceLocation.parse("c:berries_extra"))"""), after)
            assertFalse(after.contains("foods/berry_extra"), after)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}

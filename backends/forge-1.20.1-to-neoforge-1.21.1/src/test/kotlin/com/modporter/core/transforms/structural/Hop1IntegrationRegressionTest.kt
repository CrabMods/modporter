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

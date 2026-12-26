package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612CollapsedEnumAnnotationsTest {
    @TempDir
    lateinit var temp: Path

    private fun put(root: Path, rel: String, source: String): Path = root.resolve(rel).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    private fun runApiPass(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate("neoforge", "1.21.1"),
                PlatformCoordinate("neoforge", "26.1.2")
            ),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun api(name: String): Path {
        val api = temp.resolve(name)
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/core/HolderSet.java", "package net.minecraft.core; public interface HolderSet<T> {}")
        put(api, "net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> { HolderSet<T> getOrThrow(net.minecraft.tags.TagKey<T> key); }")
        put(api, "net/minecraft/core/registries/BuiltInRegistries.java", "package net.minecraft.core.registries; public final class BuiltInRegistries { public static final net.minecraft.core.Registry<net.minecraft.world.item.Item> ITEM = null; }")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public static Ingredient EMPTY = new Ingredient();
                public static Ingredient of(net.minecraft.core.HolderSet<net.minecraft.world.item.Item> items) { return EMPTY; }
            }
        """)
        put(api, "net/minecraft/world/item/Tier.java", """
            package net.minecraft.world.item;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.block.Block;
            public interface Tier {
                int getUses();
                float getSpeed();
                float getAttackDamageBonus();
                int getEnchantmentValue();
                TagKey<Block> getIncorrectBlocksForDrops();
                Ingredient getRepairIngredient();
            }
        """)
        put(api, "net/minecraft/world/item/Tiers.java", """
            package net.minecraft.world.item;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.block.Block;
            public enum Tiers implements Tier {
                WOOD, STONE, IRON, DIAMOND, GOLD, NETHERITE;
                @Override public int getUses() { return 0; }
                @Override public float getSpeed() { return 0f; }
                @Override public float getAttackDamageBonus() { return 0f; }
                @Override public int getEnchantmentValue() { return 0; }
                @Override public TagKey<Block> getIncorrectBlocksForDrops() { return null; }
                @Override public Ingredient getRepairIngredient() { return null; }
            }
        """)
        put(api, "net/minecraft/world/InteractionResult.java", """
            package net.minecraft.world;
            public enum InteractionResult {
                SUCCESS, CONSUME, PASS, FAIL;
                public boolean consumesAction() { return true; }
                public boolean shouldSwing() { return false; }
                public boolean indicateItemUse() { return false; }
                public static InteractionResult sidedSuccess(boolean client) { return client ? SUCCESS : CONSUME; }
            }
        """)
        put(api, "net/minecraft/world/ItemInteractionResult.java", """
            package net.minecraft.world;
            public enum ItemInteractionResult {
                SUCCESS, CONSUME, CONSUME_PARTIAL, PASS_TO_DEFAULT_BLOCK_INTERACTION, SKIP_DEFAULT_BLOCK_INTERACTION, FAIL;
                public InteractionResult result() { return InteractionResult.PASS; }
                public boolean consumesAction() { return false; }
                public static ItemInteractionResult sidedSuccess(boolean client) { return client ? SUCCESS : CONSUME; }
            }
        """)
        return api
    }

    @Test
    fun `colliding annotation on Tiers and ItemInteractionResult preserves distinct generated enums and is idempotent`() {
        val source = temp.resolve("colliding-src")
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/java/example/Reg.java", """
            package example;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            @Retention(RetentionPolicy.RUNTIME)
            public @interface Reg {
                Class<?> value();
            }
        """)
        val tierWrapper = put(source, "src/main/java/example/WrapTier.java", """
            package example;
            import net.minecraft.world.item.Tier;
            @Reg(value = Tier.class)
            public class WrapTier {
                public static int uses(Tier t) { return t.getUses(); }
                public static Object repair(Tier t) { return t.getRepairIngredient(); }
            }
        """)
        val tiersWrapper = put(source, "src/main/java/example/WrapTiers.java", """
            package example;
            import net.minecraft.world.item.Tiers;
            @Reg(value = Tiers.class)
            public class WrapTiers {
                public static Tiers wood() { return Tiers.WOOD; }
                public static int speed(Tiers t) { return (int) t.getSpeed(); }
            }
        """)
        val resultWrapper = put(source, "src/main/java/example/WrapInteraction.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            @Reg(value = InteractionResult.class)
            public class WrapInteraction {
                public static boolean act(InteractionResult r) { return r.consumesAction(); }
            }
        """)
        val itemResultWrapper = put(source, "src/main/java/example/WrapItemInteraction.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.ItemInteractionResult;
            @Reg(value = ItemInteractionResult.class)
            public class WrapItemInteraction {
                public static InteractionResult result(ItemInteractionResult internal) { return internal.result(); }
                public static boolean consumes(ItemInteractionResult internal) { return internal.consumesAction(); }
                public static ItemInteractionResult sided(boolean client) { return ItemInteractionResult.sidedSuccess(client); }
            }
        """)
        val api = api("colliding-api")

        val first = runApiPass(source, api)
        assertTrue(first.errors.isEmpty(), first.errors.joinToString("\n"))

        val tierText = tierWrapper.readText()
        assertContains(tierText, "ToolMaterial.class")
        assertContains(tierText, "t.durability()")
        assertContains(tierText, "Ingredient.of")
        assertContains(tierText, "BuiltInRegistries.ITEM.getOrThrow(t.repairItems())")

        val tiersText = tiersWrapper.readText()
        assertContains(tiersText, "com.modporter.generated.example.v2612.items.LegacyTiers.class")
        assertContains(tiersText, "LegacyTiers wood()")
        assertContains(tiersText, "t.speed()")
        assertFalse("ToolMaterial" in tiersText, tiersText)
        assertFalse("import net.minecraft.world.item.Tiers;" in tiersText, tiersText)

        val interactionText = resultWrapper.readText()
        assertContains(interactionText, "@Reg(value = InteractionResult.class)")

        val itemResultText = itemResultWrapper.readText()
        assertContains(itemResultText, "com.modporter.generated.example.v2612.world.LegacyItemInteractionResult.class")
        assertContains(itemResultText, "public static InteractionResult result(com.modporter.generated.example.v2612.world.LegacyItemInteractionResult internal)")
        assertContains(itemResultText, "return internal.result();")
        assertContains(itemResultText, "return com.modporter.generated.example.v2612.world.LegacyItemInteractionResult.sidedSuccess(client);")
        assertFalse("LegacyInteractionResults" in itemResultText, itemResultText)
        assertFalse("import net.minecraft.world.ItemInteractionResult;" in itemResultText, itemResultText)

        val legacyTiersFile = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyTiers.java")
        val legacyItemResultFile = source.resolve("src/main/java/com/modporter/generated/example/v2612/world/LegacyItemInteractionResult.java")
        assertTrue(legacyTiersFile.exists(), "LegacyTiers.java should be generated")
        assertTrue(legacyItemResultFile.exists(), "LegacyItemInteractionResult.java should be generated")
        assertTrue(legacyTiersFile.readText().startsWith("// SPDX-License-Identifier: Apache-2.0"))
        assertTrue(legacyItemResultFile.readText().startsWith("// SPDX-License-Identifier: Apache-2.0"))
        assertContains(legacyTiersFile.readText(), "public enum LegacyTiers")
        assertContains(legacyItemResultFile.readText(), "public enum LegacyItemInteractionResult")
        assertFalse("java.lang.reflect" in legacyTiersFile.readText())
        assertFalse("java.lang.reflect" in legacyItemResultFile.readText())

        // Idempotency: running a second pass with 26.1.2 target types available must report zero errors and zero edits
        put(api, "net/minecraft/world/item/ToolMaterial.java", """
            package net.minecraft.world.item;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.block.Block;
            public record ToolMaterial(TagKey<Block> incorrectBlocksForDrops, int durability, float speed, float attackDamageBonus, int enchantmentValue, TagKey<Item> repairItems) {
                public static final ToolMaterial WOOD = new ToolMaterial(null, 59, 2.0f, 0.0f, 15, null);
                public static final ToolMaterial STONE = new ToolMaterial(null, 131, 4.0f, 1.0f, 5, null);
                public static final ToolMaterial IRON = new ToolMaterial(null, 250, 6.0f, 2.0f, 14, null);
                public static final ToolMaterial DIAMOND = new ToolMaterial(null, 1561, 8.0f, 3.0f, 10, null);
                public static final ToolMaterial GOLD = new ToolMaterial(null, 32, 12.0f, 0.0f, 22, null);
                public static final ToolMaterial NETHERITE = new ToolMaterial(null, 2031, 9.0f, 4.0f, 15, null);
            }
        """)
        put(api, "net/minecraft/world/InteractionResult.java", """
            package net.minecraft.world;
            public enum InteractionResult {
                SUCCESS, CONSUME, PASS, TRY_WITH_EMPTY_HAND, FAIL;
                public boolean consumesAction() { return true; }
                public boolean shouldSwing() { return false; }
                public boolean indicateItemUse() { return false; }
                public static InteractionResult sidedSuccess(boolean client) { return client ? SUCCESS : CONSUME; }
            }
        """)
        val second = runApiPass(source, api)
        assertTrue(second.errors.isEmpty(), second.errors.joinToString("\n"))
        assertEquals(0, second.changes.size, "Second pass should be a no-op: ${second.changes}")
    }

    @Test
    fun `non-colliding annotation on Tiers continues using ToolMaterial without generating LegacyTiers`() {
        val source = temp.resolve("non-colliding-src")
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/java/example/Reg.java", """
            package example;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            @Retention(RetentionPolicy.RUNTIME)
            public @interface Reg {
                Class<?> value();
            }
        """)
        val tiersOnly = put(source, "src/main/java/example/WrapTiersOnly.java", """
            package example;
            import net.minecraft.world.item.Tiers;
            @Reg(value = Tiers.class)
            public class WrapTiersOnly {
                public static Tiers wood() { return Tiers.WOOD; }
            }
        """)
        val result = runApiPass(source, api("non-colliding-api"))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertContains(tiersOnly.readText(), "ToolMaterial.class")
        assertFalse(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyTiers.java").exists())
    }

    @Test
    fun `unsupported method on claimed collapsed enum fails closed`() {
        val source = temp.resolve("unsupported-src")
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/java/example/Reg.java", """
            package example;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            @Retention(RetentionPolicy.RUNTIME)
            public @interface Reg {
                Class<?> value();
            }
        """)
        put(source, "src/main/java/example/WrapInteraction.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            @Reg(value = InteractionResult.class)
            public class WrapInteraction {}
        """)
        put(source, "src/main/java/example/WrapItemInteraction.java", """
            package example;
            import net.minecraft.world.ItemInteractionResult;
            @Reg(value = ItemInteractionResult.class)
            public class WrapItemInteraction {
                public static String bad(ItemInteractionResult internal) { return internal.name(); }
            }
        """)
        val result = runApiPass(source, api("unsupported-api"))
        assertTrue(result.errors.any { "Cannot preserve collapsed enum annotation identity" in it },
            result.errors.joinToString("\n"))
    }
}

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
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612BatchA27ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, path: String, value: String) =
        root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun setupProject(name: String): Pair<Path, Path> {
        val project = temp.resolve("$name-project")
        val api = temp.resolve("$name-api")
        put(project, "gradle.properties", "mod_id=examplemod\n")
        return project to api
    }

    private fun run(source: Path, api: Path, mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()): PassResult {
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
        return Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(source)
    }

    @Test
    fun `unbreakable components retain dynamic visibility without re-evaluating the stack or changing foreign keys`() {
        val (root, api) = setupProject("unbreakable")
        put(api, "net/minecraft/world/item/component/Unbreakable.java", """
            package net.minecraft.world.item.component;
            public record Unbreakable(boolean showInTooltip) {}
        """)
        put(api, "net/minecraft/core/component/DataComponents.java", """
            package net.minecraft.core.component;
            public class DataComponents { public static final Object UNBREAKABLE = new Object(); }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack { public Object set(Object key, Object value) { return null; } }
        """)
        val source = put(root, "src/main/java/example/Equipment.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.item.component.Unbreakable;
            class Equipment {
                static ItemStack next() { return new ItemStack(); }
                void equip(ItemStack sword, boolean visible) {
                    sword.set(net.minecraft.core.component.DataComponents.UNBREAKABLE, new net.minecraft.world.item.component.Unbreakable(true));
                    next().set(DataComponents.UNBREAKABLE, new Unbreakable(visible));
                }
            }
        """)
        val other = put(root, "src/main/java/example/Other.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.Unbreakable;
            class Other {
                static final Object UNBREAKABLE = new Object();
                void equip(ItemStack stack) { stack.set(Other.UNBREAKABLE, new Unbreakable(false)); }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val after = source.readText()
        assertTrue("LegacyServerCompat.setUnbreakable(sword, true)" in after, after)
        assertTrue("LegacyServerCompat.setUnbreakable(next(), visible)" in after, after)
        assertFalse("component.Unbreakable" in after)
        assertTrue("stack.set(Other.UNBREAKABLE, new Unbreakable(false))" in other.readText())
        val helper = root.resolve("src/main/java/com/modporter/generated/examplemod/v2612/server/LegacyServerCompat.java").readText()
        assertTrue("stack.set(DataComponents.UNBREAKABLE, net.minecraft.util.Unit.INSTANCE)" in helper)
        assertTrue("display.withHidden(DataComponents.UNBREAKABLE, !showInTooltip)" in helper)
    }

    @Test
    fun `respawn orientation, jukebox holders and tag registries retain their inputs`() {
        val (root, api) = setupProject("blockContracts")
        put(api, "net/minecraft/server/level/ServerPlayer.java", """
            package net.minecraft.server.level;
            public class ServerPlayer { public record RespawnPosAngle(Object pos, float angle) {} }
        """)
        put(api, "net/neoforged/neoforge/event/TagsUpdatedEvent.java", """
            package net.neoforged.neoforge.event;
            public class TagsUpdatedEvent { public Object getRegistryAccess() { return null; } }
        """)
        put(api, "net/minecraft/world/item/JukeboxPlayable.java", """
            package net.minecraft.world.item;
            public class JukeboxPlayable { public Song song() { return null; }
                public static class Song { public Object unwrap(Object value) { return null; } }
            }
        """)
        val file = put(root, "src/main/java/example/BlockUses.java", """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.item.JukeboxPlayable;
            import net.neoforged.neoforge.event.TagsUpdatedEvent;
            class BlockUses {
                Object angle(Object position, float yaw) { return new ServerPlayer.RespawnPosAngle(position, yaw); }
                Object registry(TagsUpdatedEvent event) { return event.getRegistryAccess(); }
                Object registryAccess() { return null; }
                Object music(JukeboxPlayable playable) { return playable.song().unwrap(this.registryAccess()); }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = file.readText()
        assertTrue("RespawnPosAngle(position, yaw, 0.0F)" in out, out)
        assertTrue("return event.getRegistries()" in out, out)
        assertTrue("modporter\$jukeboxSong(playable.song(), this.registryAccess())" in out, out)
        assertTrue("return java.util.Optional.of(song)" in out, out)
    }

    @Test
    fun `block interactions read and clear shoulder data only after returning on the client`() {
        val (root, api) = setupProject("shoulders")
        put(api, "net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level; public class Level { public boolean isClientSide() { return false; } }
        """)
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag {}")
        put(api, "net/minecraft/world/entity/player/Player.java", """
            package net.minecraft.world.entity.player;
            import net.minecraft.nbt.CompoundTag;
            public class Player {
                public CompoundTag getShoulderEntityLeft() { return null; }
                public void setShoulderEntityLeft(CompoundTag tag) {}
            }
        """)
        val file = put(root, "src/main/java/example/Cage.java", """
            package example;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.nbt.CompoundTag;
            class Base { public boolean useWithoutItem(Level level, Player player) { return false; } }
            class Cage extends Base {
                @Override public boolean useWithoutItem(Level level, Player player) {
                    if (level.isClientSide()) { return false; }
                    CompoundTag left = player.getShoulderEntityLeft();
                    if (accept(left)) player.setShoulderEntityLeft(new CompoundTag());
                    return true;
                }
                boolean accept(CompoundTag tag) { return true; }
            }
        """)
        val before = file.readText()
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("((net.minecraft.server.level.ServerPlayer) player).getShoulderEntityLeft()" in file.readText(), file.readText())
        assertTrue("if (accept(left)) ((net.minecraft.server.level.ServerPlayer) player).setShoulderEntityLeft" in file.readText(), file.readText())
        file.writeText(before.replace("if (level.isClientSide()) { return false; }", ""))
        assertTrue(run(root, api).errors.any { "returning client-side guard" in it })
    }

    @Test
    fun `common RGB decoding never loads sky render classes or rewrites unrelated vectors`() {
        val (root, api) = setupProject("packedRgb")
        put(api, "net/minecraft/world/phys/Vec3.java", """
            package net.minecraft.world.phys;
            public class Vec3 { public static Vec3 fromRGB24(int packed) { return null; } }
        """)
        val data = put(root, "src/main/java/example/Data.java", """
            package example;
            import net.minecraft.world.phys.Vec3;
            class Data {
                int next() { return 0; }
                Vec3 colour() { return Vec3.fromRGB24(next()); }
            }
        """)
        val other = put(root, "src/main/java/other/Vec3.java", """
            package other;
            public class Vec3 {
                static int fromRGB24(int packed) { return packed; }
                int unchanged() { return Vec3.fromRGB24(5); }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("v2612.PackedRgb.fromRGB24(next())" in data.readText(), data.readText())
        assertTrue("Vec3.fromRGB24(5)" in other.readText(), other.readText())
        val generated = root.resolve("src/main/java/com/modporter/generated/examplemod/v2612")
        val rgb = generated.resolve("PackedRgb.java").readText()
        assertTrue(rgb.startsWith("// SPDX-License-Identifier: Apache-2.0"))
        assertTrue("package com.modporter.generated.examplemod.v2612;" in rgb)
        assertFalse("net.minecraft.client" in rgb)
        assertTrue(rgb.split("/ 255.0").size == 4)
        assertFalse(generated.resolve("client/LegacySkyCloudsCompat.java").exists())
        assertFalse(generated.resolve("client/LegacyVertexBuffer.java").exists())
    }

    @Test
    fun `entity inputs retain source identities fuel context and typed particle arguments`() {
        val (root, api) = setupProject("entityInputs")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}")
        put(api, "net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }")
        put(api, "net/minecraft/world/item/crafting/RecipeType.java", """
            package net.minecraft.world.item.crafting;
            public class RecipeType<T> { public static final RecipeType<String> SMELTING = null; }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack { public int getBurnTime(net.minecraft.world.item.crafting.RecipeType<?> type) { return 0; } }
        """)
        put(api, "net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public class Entity { public java.util.UUID getUUID() { return java.util.UUID.randomUUID(); } }
        """)
        put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity extends Entity { public net.minecraft.world.item.ItemStack getItemInHand(net.minecraft.world.InteractionHand hand) { return null; } }
        """)
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}")
        put(api, "net/minecraft/world/entity/NeutralMob.java", """
            package net.minecraft.world.entity;
            public interface NeutralMob { void setPersistentAngerTarget(java.util.UUID id); void setRemainingPersistentAngerTime(int remaining); }
        """)
        put(api, "net/minecraft/world/entity/projectile/Snowball.java", """
            package net.minecraft.world.entity.projectile;
            public class Snowball { public Snowball(net.minecraft.world.level.Level level, net.minecraft.world.entity.LivingEntity entity) {} }
        """)
        put(api, "net/minecraft/util/valueproviders/IntProvider.java", "package net.minecraft.util.valueproviders; public class IntProvider { public Object getType() { return null; } }")
        put(api, "net/minecraft/core/particles/ParticleOptions.java", "package net.minecraft.core.particles; public interface ParticleOptions {}")
        put(api, "net/minecraft/core/particles/ParticleTypes.java", """
            package net.minecraft.core.particles;
            public class ParticleTypes { public static final ParticleOptions INSTANT_EFFECT = null; }
        """)
        val source = put(root, "src/main/java/example/Inputs.java", """
            package example;
            import net.minecraft.world.entity.NeutralMob;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.entity.projectile.Snowball;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.util.valueproviders.IntProvider;
            import net.minecraft.core.particles.ParticleTypes;
            import net.minecraft.core.particles.ParticleOptions;
            class Inputs {
                void apply(NeutralMob mob, LivingEntity target, Player player, InteractionHand hand, Level level) {
                    mob.setRemainingPersistentAngerTime(0);
                    mob.setPersistentAngerTarget(target.getUUID());
                    mob.setPersistentAngerTarget(null);
                    ItemStack held = player.getItemInHand(hand);
                    int ticks = held.getBurnTime(RecipeType.SMELTING);
                    Object snow = new Snowball(level, target);
                    spawn(7, ParticleTypes.INSTANT_EFFECT);
                    unrelated(ParticleTypes.INSTANT_EFFECT);
                }
                boolean same(IntProvider a, IntProvider b) { return a.getType() == b.getType(); }
                int hash(IntProvider a) { return java.util.Objects.hash(42, a.getType()); }
                Object expose(IntProvider a) { return a.getType(); }
                int other(ItemStack unbound) { return unbound.getBurnTime(RecipeType.SMELTING); }
                void spawn(int amount, ParticleOptions particle) {}
                void unrelated(Object value) {}
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = source.readText()
        for (expected in listOf("mob.setPersistentAngerEndTime(-1L)", "EntityReference.of(target.getUUID())",
            "mob.setPersistentAngerTarget(null)", "held.getBurnTime(RecipeType.SMELTING, player.level().fuelValues())",
            "new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL)",
            "SpellParticleOption.create(net.minecraft.core.particles.ParticleTypes.INSTANT_EFFECT, -1, 1.0F)",
            "unrelated(ParticleTypes.INSTANT_EFFECT)", "a.codec() == b.codec()", "hash(42, a.codec())",
            "return a.getType()", "return unbound.getBurnTime(RecipeType.SMELTING)")) {
            assertTrue(expected in output, "Missing $expected in $output")
        }
    }

    @Test
    fun `removes Tier from enum implementations, supports ItemModelBuilder renderType, and detects inherited model providers`() {
        val (project, api) = setupProject("tier-and-datagen")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", "package net.minecraft.world.item.crafting; public class Ingredient { public static Ingredient EMPTY = new Ingredient(); }")
        put(api, "net/minecraft/world/item/Tier.java", """
            package net.minecraft.world.item;
            public interface Tier {
                int getUses(); float getSpeed(); float getAttackDamageBonus(); int getEnchantmentValue();
                net.minecraft.tags.TagKey<?> getIncorrectBlocksForDrops();
                net.minecraft.world.item.crafting.Ingredient getRepairIngredient();
            }
        """)
        put(api, "net/minecraft/data/PackOutput.java", "package net.minecraft.data; public class PackOutput {}")
        put(api, "net/neoforged/neoforge/common/data/ExistingFileHelper.java", "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}")
        put(api, "net/neoforged/neoforge/client/model/generators/ItemModelProvider.java", """
            package net.neoforged.neoforge.client.model.generators;
            public abstract class ItemModelProvider {
                public ItemModelProvider(net.minecraft.data.PackOutput out, String id, net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
            }
        """)
        put(api, "lib/ExtItemProvider.java", """
            package lib;
            public abstract class ExtItemProvider extends net.neoforged.neoforge.client.model.generators.ItemModelProvider {
                public ExtItemProvider(net.minecraft.data.PackOutput out, String id, net.neoforged.neoforge.common.data.ExistingFileHelper helper) { super(out, id, helper); }
            }
        """)
        val tiersFile = put(project, "src/main/java/example/CustomTiers.java", """
            package example;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.item.crafting.Ingredient;
            public enum CustomTiers implements Tier {
                CUSTOM(100, 4.0F, 1.0F, 10);
                private final int uses; private final float speed; private final float damage; private final int ench;
                CustomTiers(int uses, float speed, float damage, int ench) { this.uses = uses; this.speed = speed; this.damage = damage; this.ench = ench; }
                @Override public int getUses() { return this.uses; }
                @Override public float getSpeed() { return this.speed; }
                @Override public float getAttackDamageBonus() { return this.damage; }
                @Override public int getEnchantmentValue() { return this.ench; }
                @Override public TagKey<?> getIncorrectBlocksForDrops() { return null; }
                @Override public Ingredient getRepairIngredient() { return Ingredient.EMPTY; }
            }
        """)
        put(project, "src/main/java/example/ModItems.java", """
            package example;
            public class ModItems extends lib.ExtItemProvider {
                public ModItems(net.minecraft.data.PackOutput out, String id, net.neoforged.neoforge.common.data.ExistingFileHelper helper) { super(out, id, helper); }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val tierText = tiersFile.readText()
        assertFalse(tierText.contains("implements Tier") || tierText.contains("implements ToolMaterial"), tierText)
        val genItemProvider = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/datagen/LegacyItemModelProvider.java")
        assertTrue(genItemProvider.exists(), "LegacyItemModelProvider should be emitted when superclass chain reaches ItemModelProvider")
        val itemTemplate = genItemProvider.readText()
        assertTrue(itemTemplate.contains("public Builder renderType(String renderType)"), itemTemplate)
        assertTrue(itemTemplate.contains("public Builder renderType(Identifier renderType)"), itemTemplate)
    }

    @Test
    fun `migrates PackMetadataSection packFormat, Nitrogen recipe loot property pairs, User optionals, and BossMob tracker`() {
        val (project, api) = setupProject("nitrogen-contracts")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public interface Component {}")
        put(api, "net/minecraft/server/packs/metadata/pack/PackMetadataSection.java", """
            package net.minecraft.server.packs.metadata.pack;
            public record PackMetadataSection(net.minecraft.network.chat.Component description, int packFormat) {}
        """)
        put(api, "net/minecraft/server/packs/repository/PackCompatibility.java", """
            package net.minecraft.server.packs.repository;
            public enum PackCompatibility {
                COMPATIBLE;
                public static PackCompatibility forVersion(Object range, int current) { return COMPATIBLE; }
            }
        """)
        put(api, "net/minecraft/util/InclusiveRange.java", "package net.minecraft.util; public class InclusiveRange<T> { public InclusiveRange(T v) {} }")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/minecraft/data/recipes/RecipeOutput.java", "package net.minecraft.data.recipes; public interface RecipeOutput {}")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block {}")
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState { public Block getBlock() { return null; } }")
        put(api, "net/minecraft/world/level/block/state/properties/Property.java", "package net.minecraft.world.level.block.state.properties; public class Property<T> {}")
        put(api, "it/unimi/dsi/fastutil/objects/Reference2ObjectArrayMap.java", "package it.unimi.dsi.fastutil.objects; public class Reference2ObjectArrayMap<K, V> extends java.util.HashMap<K, V> {}")
        put(api, "com/aetherteam/nitrogen/recipe/BlockPropertyPair.java", """
            package com.aetherteam.nitrogen.recipe;
            import it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap;
            import java.util.Optional;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.properties.Property;
            public record BlockPropertyPair(Block block, Optional<Reference2ObjectArrayMap<Property<?>, Comparable<?>>> properties) {
                public static BlockPropertyPair of(Block block, Optional<Reference2ObjectArrayMap<Property<?>, Comparable<?>>> properties) {
                    return new BlockPropertyPair(block, properties);
                }
            }
        """)
        put(api, "com/aetherteam/nitrogen/data/providers/NitrogenRecipeProvider.java", """
            package com.aetherteam.nitrogen.data.providers;
            import com.aetherteam.nitrogen.recipe.BlockPropertyPair;
            import java.util.Optional;
            import java.util.function.Supplier;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            public abstract class NitrogenRecipeProvider {
                protected Object makeRing(Supplier<? extends Item> ring, Item gem) { return null; }
                protected BlockPropertyPair pair(Block b, Optional<it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap<net.minecraft.world.level.block.state.properties.Property<?>, Comparable<?>>> props) { return null; }
            }
        """)
        put(api, "com/aetherteam/nitrogen/data/providers/NitrogenBlockLootSubProvider.java", """
            package com.aetherteam.nitrogen.data.providers;
            public abstract class NitrogenBlockLootSubProvider {
                public Object createForgeSilkTouchOrShearsDispatchTable(net.minecraft.world.level.block.Block block, Object builder) { return null; }
            }
        """)
        put(api, "com/aetherteam/nitrogen/api/users/User.java", """
            package com.aetherteam.nitrogen.api.users;
            public class User {
                public static class Tier {}
                public static class Group {}
                public Tier getCurrentTier() { return null; }
                public Tier getHighestPastTier() { return null; }
                public Group getHighestGroup() { return null; }
            }
        """)
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag {}")
        put(api, "net/minecraft/world/damagesource/DamageSource.java", "package net.minecraft.world.damagesource; public class DamageSource {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity {}")
        put(api, "net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public class Mob extends Entity {}")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Entity {}")
        put(api, "net/minecraft/world/phys/Vec3.java", "package net.minecraft.world.phys; public class Vec3 {}")
        put(api, "net/minecraft/world/phys/AABB.java", "package net.minecraft.world.phys; public class AABB {}")
        put(api, "com/aetherteam/nitrogen/entity/BossRoomTracker.java", """
            package com.aetherteam.nitrogen.entity;
            import java.util.List;
            import java.util.UUID;
            import java.util.function.Function;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.AABB;
            import net.minecraft.world.phys.Vec3;
            public record BossRoomTracker<T extends Mob & BossMob<T>>(T boss, Vec3 originCoordinates, AABB roomBounds, List<UUID> dungeonPlayers) {
                public boolean isPlayerWithinRoomInterior(Entity e) { return false; }
                public void modifyRoom(Function<BlockState, BlockState> fn) {}
                public CompoundTag addAdditionalSaveData() { return null; }
                public static <T extends Mob & BossMob<T>> BossRoomTracker<T> readAdditionalSaveData(CompoundTag tag, T boss) { return null; }
            }
        """)
        put(api, "com/aetherteam/nitrogen/entity/BossMob.java", """
            package com.aetherteam.nitrogen.entity;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.block.state.BlockState;
            public interface BossMob<T extends Mob & BossMob<T>> {
                BossRoomTracker<T> getDungeon();
                int getDeathScore();
                default void displayTooFarMessage(Player player) {}
                BlockState convertBlock(BlockState state);
                default void addBossSaveData(CompoundTag tag, HolderLookup.Provider reg) {}
                default void readBossSaveData(CompoundTag tag, HolderLookup.Provider reg) {}
            }
        """)

        val sample = put(project, "src/main/java/example/CombinedSample.java", """
            package example;
            import com.aetherteam.nitrogen.api.users.User;
            import com.aetherteam.nitrogen.data.providers.NitrogenBlockLootSubProvider;
            import com.aetherteam.nitrogen.data.providers.NitrogenRecipeProvider;
            import com.aetherteam.nitrogen.entity.BossMob;
            import com.aetherteam.nitrogen.entity.BossRoomTracker;
            import com.aetherteam.nitrogen.recipe.BlockPropertyPair;
            import java.util.List;
            import java.util.Optional;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.server.packs.metadata.pack.PackMetadataSection;
            import net.minecraft.server.packs.repository.PackCompatibility;
            import net.minecraft.util.InclusiveRange;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.AABB;
            import net.minecraft.world.phys.Vec3;

            public class CombinedSample extends Mob implements BossMob<CombinedSample> {
                private BossRoomTracker<CombinedSample> tracker;
                static int checkPack(PackMetadataSection meta) {
                    PackCompatibility.forVersion(new InclusiveRange<>(meta.packFormat()), 0);
                    return meta.packFormat();
                }
                static User.Tier checkUser(User user) {
                    return user.getCurrentTier();
                }
                static Object makePair(Block block, BlockPropertyPair existing) {
                    var created = BlockPropertyPair.of(block, Optional.empty());
                    var copied = BlockPropertyPair.of(existing.block(), existing.properties());
                    return existing.properties().orElse(null);
                }
                @Override public BossRoomTracker<CombinedSample> getDungeon() { return this.tracker; }
                @Override public int getDeathScore() { return 1000; }
                @Override public void displayTooFarMessage(Player player) { }
                @Override public BlockState convertBlock(BlockState state) { return state; }
                void fight(Player p, CompoundTag tag, HolderLookup.Provider reg) {
                    if (this.getDungeon().isPlayerWithinRoomInterior(p)) {
                        this.displayTooFarMessage(p);
                    }
                    this.getDungeon().modifyRoom(s -> s);
                    this.addBossSaveData(tag, reg);
                    this.readBossSaveData(tag, reg);
                    this.tracker = new BossRoomTracker<>(this, new Vec3(), new AABB(), List.of());
                    CompoundTag saved = this.tracker.addAdditionalSaveData();
                    this.tracker = BossRoomTracker.readAdditionalSaveData(saved, this);
                }
            }
            abstract class Recipes extends NitrogenRecipeProvider {
                Object build(Block b) {
                    makeRing(null, null);
                    return pair(b, Optional.empty());
                }
            }
            abstract class Loot extends NitrogenBlockLootSubProvider {
                Object drop(Block b) {
                    return createForgeSilkTouchOrShearsDispatchTable(b, null);
                }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = sample.readText()
        assertTrue(out.contains("PackCompatibility.forVersion(new InclusiveRange<>(meta.supportedFormats().minInclusive()), 0);"), out)
        assertTrue(out.contains("return meta.supportedFormats().minInclusive().major();"), out)
        assertTrue(out.contains("return (user.getCurrentTier().orElse(null));"), out)
        assertTrue(out.contains("LegacyRecipeCompat.toOptionalPropertyValues(Optional.empty())"), out)
        assertTrue(out.contains("BlockPropertyPair.of(existing.block(), existing.properties())"), out)
        assertTrue(out.contains("LegacyRecipeCompat.fromPropertyValues(existing.properties())"), out)
        assertTrue(out.contains("makeRing(this.items, null, null);"), out)
        assertTrue(out.contains("createForgeSilkTouchOrShearsDispatchTable(this.registries.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), b, null);"), out)
        assertTrue(out.contains("public int getDeathScore()") && !out.contains("@Override public int getDeathScore"), out)
        assertTrue(out.contains("public void displayTooFarMessage(net.minecraft.server.level.ServerPlayer player)"), out)
        assertTrue(out.contains("convertBlock(net.minecraft.world.level.Level modporterLevel, net.minecraft.core.BlockPos modporterPos, net.minecraft.world.level.block.state.BlockState modporterState)"), out)
        assertTrue(out.contains("LegacyNitrogenBossCompat.isPlayerWithinRoomInterior(this.getDungeon(), this, p)"), out)
        assertTrue(out.contains("LegacyNitrogenBossCompat.displayTooFarMessage(this, p)"), out)
        assertTrue(Regex("""LegacyNitrogenBossCompat\.modifyRoom\(this\.getDungeon\(\), this,\s*s -> s\)""").containsMatchIn(out), out)
        assertTrue(out.contains("LegacyNitrogenBossCompat.addBossSaveData(this, tag, reg)"), out)
        assertTrue(out.contains("LegacyNitrogenBossCompat.readBossSaveData(this, tag, reg)"), out)
        assertTrue(out.contains("LegacyNitrogenBossCompat.createTracker(this, new Vec3(), new AABB(), List.of())"), out)
        assertTrue(out.contains("LegacyNitrogenBossCompat.saveTracker(this.tracker)"), out)
        assertTrue(out.contains("LegacyNitrogenBossCompat.loadTracker(saved, this)"), out)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/server/LegacyNitrogenBossCompat.java").exists())
        val bossCompat = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/server/LegacyNitrogenBossCompat.java").readText()
        assertFalse(bossCompat.contains("BossRoomTracker<"), bossCompat)
    }

    @Test
    fun `batch A27_4A leftover recipe and nitrogen jei contracts migrate cleanly`() {
        val (project, api) = setupProject("leftover-jei")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            import net.minecraft.world.item.ItemStack;
            public class Ingredient {
                public static Ingredient of(ItemStack stack) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/Recipe.java", "package net.minecraft.world.item.crafting; public interface Recipe<T> { Object getResultItem(Object reg); }")
        put(api, "net/minecraft/world/item/crafting/AbstractCookingRecipe.java", "package net.minecraft.world.item.crafting; public abstract class AbstractCookingRecipe implements Recipe<Object> {}")
        put(api, "net/minecraft/world/inventory/RecipeBookMenu.java", """
            package net.minecraft.world.inventory;
            public abstract class RecipeBookMenu<I, R> {
                public java.util.List<Object> slots = new java.util.ArrayList<>();
                public abstract int getSize();
                public boolean shouldMoveToInventory(int slot) { return true; }
            }
        """)
        put(api, "net/neoforged/neoforge/client/event/RegisterRecipeBookCategoriesEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RegisterRecipeBookCategoriesEvent {
                public void registerRecipeCategoryFinder(Object type, java.util.function.Function<Object, Object> fn) {}
            }
        """)
        put(api, "com/aetherteam/nitrogen/recipe/BlockStateRecipeUtil.java", """
            package com.aetherteam.nitrogen.recipe;
            public class BlockStateRecipeUtil {
                public static Object setHelper(java.util.Map.Entry<?, ?> entry, Object state) { return state; }
            }
        """)
        put(api, "com/aetherteam/nitrogen/integration/jei/BlockStateRenderer.java", "package com.aetherteam.nitrogen.integration.jei; public class BlockStateRenderer { public BlockStateRenderer(Object... p) {} }")
        put(api, "com/aetherteam/nitrogen/integration/jei/FluidStateRenderer.java", "package com.aetherteam.nitrogen.integration.jei; public class FluidStateRenderer { public FluidStateRenderer(Object f) {} }")
        put(api, "com/aetherteam/nitrogen/integration/jei/categories/block/AbstractBlockStateRecipeCategory.java", """
            package com.aetherteam.nitrogen.integration.jei.categories.block;
            import java.util.List;
            public abstract class AbstractBlockStateRecipeCategory<T> {
                protected String id;
                public AbstractBlockStateRecipeCategory(String id, Object uid, Object bg, Object icon, Object rt, Object fh) { this.id = id; }
                protected void populateAdditionalInformation(T recipe, List<Object> tooltip) {}
            }
        """)
        put(api, "net/minecraft/network/chat/Component.java", """
            package net.minecraft.network.chat;
            public interface Component {
                static Component translatable(String key) { return null; }
            }
        """)

        val sample = put(project, "src/main/java/example/LeftoverSample.java", """
            package example;
            import com.aetherteam.nitrogen.integration.jei.BlockStateRenderer;
            import com.aetherteam.nitrogen.integration.jei.FluidStateRenderer;
            import com.aetherteam.nitrogen.integration.jei.categories.block.AbstractBlockStateRecipeCategory;
            import com.aetherteam.nitrogen.recipe.BlockStateRecipeUtil;
            import java.util.List;
            import java.util.Map;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.inventory.RecipeBookMenu;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.AbstractCookingRecipe;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.neoforged.neoforge.client.event.RegisterRecipeBookCategoriesEvent;

            class MyCooking extends AbstractCookingRecipe {}
            abstract class MyMenu extends RecipeBookMenu<Object, Object> {
                RecipeBookMenu<Object, Object> inner;
                int count() { return this.inner.getSize(); }
                @Override public boolean shouldMoveToInventory(int slot) { return true; }
                @Override public int getSize() { return 1; }
            }
            abstract class BaseJeiCat<T> extends AbstractBlockStateRecipeCategory<T> {
                BaseJeiCat(String id, Object uid, Object bg, Object icon, Object rt, Object fh) {
                    super(id, uid, bg, icon, rt, fh);
                }
                public Component getTitle() { return Component.translatable("gui.mod.jei." + this.id); }
                static Object makeRenderers(Map.Entry<?, ?> entry, Object state, ItemStack stack) {
                    Ingredient ing = Ingredient.of(stack);
                    Object s2 = BlockStateRecipeUtil.setHelper(entry, state);
                    Object b = new BlockStateRenderer(s2);
                    return new FluidStateRenderer(ing);
                }
                static void hookEvent(RegisterRecipeBookCategoriesEvent event) {
                    event.registerRecipeCategoryFinder(null, r -> null);
                }
            }
            class ChildJeiCat extends BaseJeiCat<Object> {
                ChildJeiCat(String id, Object uid, Object bg, Object icon, Object rt, Object fh) {
                    super(id, uid, bg, icon, rt, fh);
                }
                @Override
                protected void populateAdditionalInformation(Object recipe, List<Object> tooltip) {}
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = sample.readText()
        assertTrue(out.contains("RecipeBookCategory recipeBookCategory()"), out)
        assertTrue(out.contains("RecipeBookCategories.FURNACE_MISC"), out)
        assertTrue(out.contains("slots.size() - 36"), out)
        assertTrue(!out.contains("@Override\n    public boolean shouldMoveToInventory") && !out.contains("@Override public boolean shouldMoveToInventory"), out)
        assertTrue(out.contains("LegacyRecipeCompat.ingredientOfStacks(stack)"), out)
        assertTrue(out.contains("LegacyRecipeCompat.setPropertyHelper(entry, state)"), out)
        assertTrue(out.contains("com.aetherteam.nitrogen.integration.jei.BlockStateIngredientRenderer"), out)
        assertTrue(out.contains("new BlockStateIngredientRenderer(s2)"), out)
        assertTrue(out.contains("new FluidStateIngredientRenderer<>(ing)"), out)
        assertTrue(out.contains("super(rt, Component.translatable(\"gui.mod.jei.\" + id), icon, fh);"), out)
        assertFalse(out.contains("public Component getTitle()"), out)
        assertTrue(out.contains("ITooltipBuilder modporterTooltip"), out)
        val regEventFile = project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/client/gui/LegacyRegisterRecipeBookCategoriesEvent.java")
        assertTrue(regEventFile.exists())
        val regEventText = regEventFile.readText()
        assertTrue(regEventText.contains("registerRecipeCategoryFinder(RecipeType<?> type, Function<RecipeHolder<?>, LegacyRecipeBookCategories> lookup)"), regEventText)
    }

    @Test
    fun `rei curios lootr and jade integration contracts migrate cleanly`() {
        val (project, api) = setupProject("rei-curios-lootr-jade")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity {}")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; import net.minecraft.world.entity.LivingEntity; public class Player extends LivingEntity {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/core/NonNullList.java", "package net.minecraft.core; public class NonNullList<E> { public static <E> NonNullList<E> create() { return null; } }")
        put(api, "me/shedaniel/rei/api/common/plugins/REIServerPlugin.java", "package me.shedaniel.rei.api.common.plugins; public interface REIServerPlugin {}")
        put(api, "me/shedaniel/rei/api/common/category/CategoryIdentifier.java", "package me.shedaniel.rei.api.common.category; public interface CategoryIdentifier<T> {}")
        put(api, "me/shedaniel/rei/api/common/display/Display.java", "package me.shedaniel.rei.api.common.display; public interface Display {}")
        put(api, "me/shedaniel/rei/api/common/display/DisplaySerializer.java", "package me.shedaniel.rei.api.common.display; public interface DisplaySerializer<D> {}")
        put(api, "me/shedaniel/rei/api/common/display/DisplaySerializerRegistry.java", "package me.shedaniel.rei.api.common.display; public interface DisplaySerializerRegistry { <D> void register(Object id, DisplaySerializer<D> ser); }")
        put(api, "me/shedaniel/rei/api/common/display/basic/BasicDisplay.java", """
            package me.shedaniel.rei.api.common.display.basic;
            import me.shedaniel.rei.api.common.category.CategoryIdentifier;
            import me.shedaniel.rei.api.common.display.Display;
            import me.shedaniel.rei.api.common.display.DisplaySerializer;
            public abstract class BasicDisplay implements Display {
                public static class Serializer {
                    public static <D> DisplaySerializer<D> of(Object a, Object b) { return null; }
                }
                public abstract CategoryIdentifier<?> getCategoryIdentifier();
            }
        """)
        put(api, "me/shedaniel/rei/api/client/registry/display/DisplayRegistry.java", """
            package me.shedaniel.rei.api.client.registry.display;
            public interface DisplayRegistry {
                void registerRecipeFiller(Class<?> cls, Object rt, java.util.function.Function<?, ?> fn);
                Object getRecipeManager();
            }
        """)
        put(api, "top/theillusivec4/curios/Curios.java", "package top.theillusivec4.curios; public class Curios { public static final String MODID = \"curios\"; }")
        put(api, "top/theillusivec4/curios/api/CuriosApi.java", "package top.theillusivec4.curios.api; import net.minecraft.world.item.ItemStack; public class CuriosApi { public static java.util.Map<String, Object> getItemStackSlots(ItemStack s) { return null; } }")
        put(api, "top/theillusivec4/curios/api/type/inventory/ICurioStacksHandler.java", "package top.theillusivec4.curios.api.type.inventory; public interface ICurioStacksHandler { net.minecraft.core.NonNullList<Boolean> getRenders(); net.minecraft.core.NonNullList<Boolean> getActiveStates(); }")
        put(api, "top/theillusivec4/curios/client/gui/CuriosScreen.java", "package top.theillusivec4.curios.client.gui; public class CuriosScreen {}")
        put(api, "top/theillusivec4/curios/client/gui/RenderButton.java", "package top.theillusivec4.curios.client.gui; public class RenderButton { public RenderButton(Object s, int x, int y) {} }")
        put(api, "top/theillusivec4/curios/common/inventory/CurioSlot.java", "package top.theillusivec4.curios.common.inventory; public class CurioSlot { public CurioSlot(Object p, Object h, int i, String id, int x, int y, Object r, boolean t) {} public String getSlotName() { return \"\"; } }")
        put(api, "top/theillusivec4/curios/common/inventory/CosmeticCurioSlot.java", "package top.theillusivec4.curios.common.inventory; public class CosmeticCurioSlot extends CurioSlot { public CosmeticCurioSlot(Object p, Object h, int i, String id, int x, int y, Object r, boolean t) { super(p,h,i,id,x,y,r,t); } }")
        put(api, "noobanidus/mods/lootr/neoforge/config/ConfigManager.java", "package noobanidus.mods.lootr.neoforge.config; public class ConfigManager { public static boolean isVanillaTextures() { return false; } public static boolean isNewTextures() { return true; } }")
        put(api, "snownee/jade/addon/vanilla/VanillaPlugin.java", "package snownee.jade.addon.vanilla; public class VanillaPlugin { public static Object CLIENT_REGISTRATION = null; }")

        val sample = put(project, "src/main/java/example/ThirdPartyCompatSample.java", """
            package example;
            import me.shedaniel.rei.api.client.registry.display.DisplayRegistry;
            import me.shedaniel.rei.api.common.category.CategoryIdentifier;
            import me.shedaniel.rei.api.common.display.DisplaySerializer;
            import me.shedaniel.rei.api.common.display.DisplaySerializerRegistry;
            import me.shedaniel.rei.api.common.display.basic.BasicDisplay;
            import me.shedaniel.rei.api.common.plugins.REIServerPlugin;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import noobanidus.mods.lootr.neoforge.config.ConfigManager;
            import snownee.jade.addon.vanilla.VanillaPlugin;
            import top.theillusivec4.curios.Curios;
            import top.theillusivec4.curios.api.CuriosApi;
            import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;
            import top.theillusivec4.curios.client.gui.CuriosScreen;
            import top.theillusivec4.curios.client.gui.RenderButton;
            import top.theillusivec4.curios.common.inventory.CosmeticCurioSlot;
            import top.theillusivec4.curios.common.inventory.CurioSlot;

            class ServerPluginImpl implements REIServerPlugin {
                static final CategoryIdentifier<DisplayWithSer> CAT = null;
                public void registerDisplaySerializer(DisplaySerializerRegistry reg) {
                    reg.register(CAT, DisplayWithSer.serializer(CAT));
                }
                public void registerDisplays(DisplayRegistry reg) {
                    reg.registerRecipeFiller(Object.class, null, r -> null);
                    Object rm = reg.getRecipeManager();
                }
            }
            class DisplayWithSer extends BasicDisplay {
                @Override public CategoryIdentifier<?> getCategoryIdentifier() { return null; }
                public static DisplaySerializer<DisplayWithSer> serializer(CategoryIdentifier<DisplayWithSer> id) {
                    return BasicDisplay.Serializer.of((a, b, c, d) -> new DisplayWithSer(), (x, y) -> {});
                }
            }
            class DisplayWithoutSer extends BasicDisplay {
                @Override public CategoryIdentifier<?> getCategoryIdentifier() { return null; }
            }
            class CuriosClientUser {
                String mod = Curios.MODID;
                boolean test(Object screen, Object slot, Player p, ICurioStacksHandler h, ItemStack stack) {
                    RenderButton btn = new RenderButton(slot, 0, 0) {
                        public void renderWidget(Object g, int mx, int my, float pt) {}
                    };
                    CurioSlot cs = new CurioSlot(p, h, 0, "ring", 0, 0, h.getRenders(), true);
                    String sn = cs.getSlotName();
                    var m1 = CuriosApi.getItemStackSlots(stack);
                    var m2 = staticSlots(stack);
                    boolean lootr = !ConfigManager.isVanillaTextures() && ConfigManager.isNewTextures();
                    Object jade = VanillaPlugin.CLIENT_REGISTRATION;
                    return (screen instanceof CuriosScreen) && !(slot instanceof CosmeticCurioSlot) && sn != null && lootr && jade != null && m1 != null && m2 != null;
                }
                static Object staticSlots(ItemStack stack) { return CuriosApi.getItemStackSlots(stack); }
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = sample.readText()
        assertTrue(out.contains("me.shedaniel.rei.api.common.plugins.REICommonPlugin"), out)
        assertTrue(out.contains("reg.register(CAT.getIdentifier(), DisplayWithSer.serializer(CAT));"), out)
        assertTrue(out.contains("LegacyReiCompat.registerRecipeFiller(reg, Object.class, null, r -> null);"), out)
        assertTrue(out.contains("LegacyReiCompat.getRecipeManager(reg)"), out)
        assertTrue(out.contains("LegacyReiCompat.basicSerializer("), out)
        assertTrue(out.contains("return serializer((me.shedaniel.rei.api.common.category.CategoryIdentifier) this.getCategoryIdentifier());"), out)
        assertTrue(Regex("""public me\.shedaniel\.rei\.api\.common\.display\.DisplaySerializer<\? extends me\.shedaniel\.rei\.api\.common\.display\.Display> getSerializer\(\)\s*\{\s*return null;\s*\}""").containsMatchIn(out), out)
        assertTrue(out.contains("top.theillusivec4.curios.client.screen.CuriosScreen"), out)
        assertTrue(out.contains("top.theillusivec4.curios.client.screen.button.RenderButton"), out)
        assertTrue(out.contains("public void extractContents("), out)
        assertTrue(out.contains("top.theillusivec4.curios.api.CuriosApi.MODID"), out)
        assertFalse(out.contains("import top.theillusivec4.curios.Curios;"), out)
        assertFalse(out.contains("CosmeticCurioSlot"), out)
        assertTrue(out.contains("instanceof top.theillusivec4.curios.common.inventory.CurioSlot modporterCosmeticSlot && modporterCosmeticSlot.isCosmetic()"), out)
        assertTrue(out.contains("new CurioSlot(p, h, 0, \"ring\", 0, 0, h.getRenders(), h.getActiveStates(), true, false)"), out)
        assertTrue(out.contains("LegacyCuriosCompat.getSlotName(cs)"), out)
        assertTrue(out.contains("CuriosApi.getItemStackSlots(stack, p)"), out)
        assertTrue(out.contains("CuriosApi.getItemStackSlots(stack, net.neoforged.fml.loading.FMLEnvironment.getDist().isClient())"), out)
        assertTrue(out.contains("noobanidus.mods.lootr.common.api.LootrAPI.isVanillaTextures()"), out)
        assertFalse(out.contains("ConfigManager"), out)
        assertTrue(out.contains("snownee.jade.impl.WailaClientRegistration.instance()"), out)
        assertFalse(out.contains("VanillaPlugin"), out)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/compat/LegacyReiCompat.java").exists())
        assertTrue(project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/compat/LegacyCuriosCompat.java").exists())
    }

    @Test
    fun `rewrites Batch A27_4B entity AI, MilkBucketItem, NeutralMob, Shearable, furnace accessor, and worldgen contracts`() {
        val (project, api) = setupProject("a27-4b-server-entity")
        put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity extends Entity {
                protected int deathScore;
                protected int lerpSteps;
                protected int calculateFallDamage(float distance, float damageMultiplier) { return 0; }
                public boolean removeEffectsCuredBy(Object cure) { return false; }
            }
        """)
        put(api, "net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public class Entity {
                public net.minecraft.world.level.Level level() { return null; }
            }
        """)
        put(api, "net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public class Mob extends LivingEntity {}")
        put(api, "net/minecraft/world/entity/animal/Cow.java", "package net.minecraft.world.entity.animal; public class Cow {}")
        put(api, "net/minecraft/world/entity/EntityType.java", """
            package net.minecraft.world.entity;
            public class EntityType<T> {
                public static final EntityType<Object> BOAT = new EntityType<>();
                public static final EntityType<Object> CHEST_BOAT = new EntityType<>();
            }
        """)
        put(api, "net/minecraft/world/entity/NeutralMob.java", """
            package net.minecraft.world.entity;
            import java.util.UUID;
            public interface NeutralMob {
                int getRemainingPersistentAngerTime();
                void setRemainingPersistentAngerTime(int time);
                UUID getPersistentAngerTarget();
                void setPersistentAngerTarget(UUID target);
                void startPersistentAngerTimer();
                default boolean isAngryAt(LivingEntity entity) { return false; }
            }
        """)
        put(api, "net/minecraft/world/entity/Shearable.java", """
            package net.minecraft.world.entity;
            import net.minecraft.sounds.SoundSource;
            public interface Shearable {
                void shear(SoundSource source);
                boolean readyForShearing();
            }
        """)
        put(api, "net/minecraft/sounds/SoundSource.java", "package net.minecraft.sounds; public enum SoundSource { NEUTRAL }")
        put(api, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent {}")
        put(api, "net/minecraft/world/entity/ai/targeting/TargetingConditions.java", """
            package net.minecraft.world.entity.ai.targeting;
            import java.util.function.Predicate;
            import net.minecraft.world.entity.LivingEntity;
            public class TargetingConditions {
                public static TargetingConditions forCombat() { return new TargetingConditions(); }
                public TargetingConditions range(double d) { return this; }
                public TargetingConditions ignoreLineOfSight() { return this; }
                public TargetingConditions selector(Predicate<LivingEntity> p) { return this; }
            }
        """)
        put(api, "net/minecraft/world/entity/ai/goal/target/TargetGoal.java", """
            package net.minecraft.world.entity.ai.goal.target;
            public abstract class TargetGoal {}
        """)
        put(api, "net/minecraft/world/entity/ai/goal/target/NearestAttackableTargetGoal.java", """
            package net.minecraft.world.entity.ai.goal.target;
            import java.util.function.Predicate;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            public class NearestAttackableTargetGoal<T extends LivingEntity> extends TargetGoal {
                protected TargetingConditions targetConditions;
                public NearestAttackableTargetGoal(Mob mob, Class<T> targetType, int randomInterval, boolean mustSee, boolean mustReach, Predicate<LivingEntity> predicate) {}
                protected double getFollowDistance() { return 16.0; }
            }
        """)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item {
                public static class Properties {}
            }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public static final ItemStack EMPTY = new ItemStack(); public Item getItem() { return null; } }")
        put(api, "net/minecraft/world/item/MilkBucketItem.java", "package net.minecraft.world.item; public class MilkBucketItem extends Item { public MilkBucketItem(Properties p) {} }")
        put(api, "net/minecraft/world/item/MobBucketItem.java", """
            package net.minecraft.world.item;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.material.Fluid;
            public class MobBucketItem extends Item {
                public MobBucketItem(EntityType<?> type, Fluid fluid, SoundEvent sound, Properties p) {}
            }
        """)
        put(api, "net/minecraft/world/item/DyeColor.java", "package net.minecraft.world.item; public enum DyeColor { WHITE }")
        put(api, "net/minecraft/world/item/DyeItem.java", "package net.minecraft.world.item; public class DyeItem extends Item { public DyeColor getDyeColor() { return DyeColor.WHITE; } }")
        put(api, "net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            import net.minecraft.world.entity.player.Player;
            public class Level {
                public static final int TICKS_PER_DAY = 24000;
                public Player getNearestPlayer(TargetingConditions c, LivingEntity source) { return null; }
            }
        """)
        put(api, "net/minecraft/world/entity/player/Player.java", """
            package net.minecraft.world.entity.player;
            public class Player extends net.minecraft.world.entity.LivingEntity {
                public enum BedSleepingProblem { NOT_POSSIBLE_NOW }
            }
        """)
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            import net.minecraft.world.level.block.Block;
            public class BlockBehaviour {
                public static class Properties {
                    public static Properties of() { return new Properties(); }
                    public Properties lootFrom(java.util.function.Supplier<? extends Block> b) { return this; }
                }
            }
        """)
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block {}")
        put(api, "net/minecraft/world/level/material/Fluid.java", "package net.minecraft.world.level.material; public class Fluid {}")
        put(api, "net/minecraft/world/item/crafting/RecipeManager.java", """
            package net.minecraft.world.item.crafting;
            import java.util.Optional;
            import net.minecraft.world.level.Level;
            public class RecipeManager {
                public interface CachedCheck<I, T> {
                    Optional<Object> getRecipeFor(I input, Level level);
                }
            }
        """)
        put(api, "net/minecraft/world/level/block/entity/AbstractFurnaceBlockEntity.java", "package net.minecraft.world.level.block.entity; public class AbstractFurnaceBlockEntity {}")
        put(api, "net/minecraft/server/WorldStem.java", "package net.minecraft.server; public class WorldStem { public Object worldData() { return null; } }")
        put(api, "net/minecraft/world/level/storage/LevelStorageSource.java", """
            package net.minecraft.world.level.storage;
            public class LevelStorageSource {
                public static class LevelStorageAccess {
                    public Object getDataTag() { return null; }
                    public Object getSummary(Object tag) { return null; }
                }
            }
        """)
        put(api, "net/neoforged/neoforge/common/EffectCures.java", "package net.neoforged.neoforge.common; public class EffectCures { public static final Object MILK = new Object(); }")
        put(api, "net/neoforged/neoforge/event/entity/EntityTeleportEvent.java", "package net.neoforged.neoforge.event.entity; public class EntityTeleportEvent { public EntityTeleportEvent(net.minecraft.world.entity.Entity e, double x, double y, double z) {} }")
        put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }")
        put(api, "org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }")
        put(api, "org/spongepowered/asm/mixin/gen/Invoker.java", "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value() default \"\"; }")

        val goalFile = put(project, "src/main/java/example/CustomGoal.java", """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            import java.util.function.Predicate;
            public class CustomGoal<T extends LivingEntity> extends NearestAttackableTargetGoal<T> {
                public CustomGoal(Mob mob, Class<T> targetType, int interval, boolean mustSee, boolean mustReach, Predicate<LivingEntity> pred) {
                    super(mob, targetType, interval, mustSee, mustReach, pred);
                    this.targetConditions = TargetingConditions.forCombat().range(this.getFollowDistance()).ignoreLineOfSight().selector(pred);
                }
            }
        """)
        val milkFile = put(project, "src/main/java/example/CustomMilkItem.java", """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.MilkBucketItem;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.common.EffectCures;
            public class CustomMilkItem extends MilkBucketItem {
                public CustomMilkItem(Properties properties) { super(properties); }
                public ItemStack useIt(ItemStack stack, Level level, LivingEntity user) {
                    user.removeEffectsCuredBy(EffectCures.MILK);
                    return stack;
                }
            }
        """)
        val entityFile = put(project, "src/main/java/example/CustomMob.java", """
            package example;
            import net.minecraft.sounds.SoundSource;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.animal.*;
            import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.DyeItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.crafting.RecipeManager;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.server.WorldStem;
            import net.minecraft.world.level.storage.LevelStorageSource;
            import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
            import java.util.UUID;
            import java.util.function.Function;
            import java.util.stream.Stream;
            public class CustomMob extends LivingEntity implements NeutralMob, Shearable {
                private int angryTime;
                private UUID targetUuid;
                public void initGoals(Mob mob) {
                    new NearestAttackableTargetGoal<>(mob, Player.class, 10, false, false, this::isAngryAt);
                }
                @Override public void startPersistentAngerTimer() {}
                @Override public int getRemainingPersistentAngerTime() { return this.angryTime; }
                @Override public void setRemainingPersistentAngerTime(int t) { this.angryTime = t; }
                @Override public UUID getPersistentAngerTarget() { return this.targetUuid; }
                @Override public void setPersistentAngerTarget(UUID id) { this.targetUuid = id; }
                @Override public void shear(SoundSource src) {}
                @Override public boolean readyForShearing() { return true; }
                @Override protected int calculateFallDamage(float dist, float mult) { return super.calculateFallDamage(dist, mult); }
                public void misc(Level level, RecipeManager.CachedCheck<Object, Object> qc, Object in, WorldStem stem, LevelStorageSource.LevelStorageAccess storage) {
                    this.lerpSteps = 0;
                    int score = this.deathScore;
                    int day = Level.TICKS_PER_DAY;
                    Object boat = EntityType.BOAT;
                    Object sleep = Player.BedSleepingProblem.NOT_POSSIBLE_NOW;
                    Cow cow = null;
                    Function<DyeItem, ?> dyeFn = DyeItem::getDyeColor;
                    var r = qc.getRecipeFor(in, level);
                    var wd = stem.worldData();
                    if (stem.worldData() instanceof String wdPat) {}
                    var sum = storage.getSummary(storage.getDataTag());
                    BlockBehaviour.Properties p = BlockBehaviour.Properties.of().lootFrom(() -> new Block());
                    Player np = level.getNearestPlayer(TargetingConditions.forCombat(), this);
                    FurnaceAcc furnaceAcc = null;
                    boolean furnaceLit = furnaceAcc.callIsLit();
                    int cookTime = FurnaceAcc.callGetTotalCookTime(level, null);
                    int burnDur = furnaceAcc.callGetBurnDuration(net.minecraft.world.item.ItemStack.EMPTY);
                }
                public Stream<EntityType<?>> getKnownEntityTypes() {
                    return Stream.of(EntityType.BOAT).map(x -> (EntityType<?>) x);
                }
                public static class TpEvent extends EntityTeleportEvent {
                    public TpEvent(Entity e, double x, double y, double z) { super(e, x, y, z); }
                }
            }
        """)
        val furnaceAccessor = put(project, "src/main/java/example/FurnaceAcc.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(AbstractFurnaceBlockEntity.class)
            public interface FurnaceAcc {
                @Accessor("quickCheck")
                Object acc${'$'}getQuickCheck();
                @Accessor("litTime")
                int acc${'$'}getLitTime();
                @Invoker
                boolean callIsLit();
                @Invoker
                static int callGetTotalCookTime(Level level, AbstractFurnaceBlockEntity be) { throw new AssertionError(); }
                @Invoker
                int callGetBurnDuration(ItemStack fuel);
            }
        """)

        val result = run(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val goalOut = goalFile.readText()
        assertTrue(goalOut.contains("LegacyTargetSelectors.selector(pred)"), goalOut)
        assertTrue(goalOut.contains("this.targetConditions.range("), goalOut)
        assertFalse(goalOut.contains("TargetingConditions.forCombat()"), goalOut)

        val milkOut = milkFile.readText()
        assertTrue(milkOut.contains("LegacyMilkBucketItem"), milkOut)
        assertTrue(milkOut.contains("net.minecraft.world.item.Item.Properties properties"), milkOut)
        assertTrue(milkOut.contains("ClearAllStatusEffectsConsumeEffect.INSTANCE.apply"), milkOut)
        assertFalse(milkOut.contains("EffectCures"), milkOut)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/examplemod/v2612/items/LegacyMilkBucketItem.java").exists())

        val mobOut = entityFile.readText()
        assertTrue(mobOut.contains("this::isAngryAt);"), mobOut)
        assertFalse(mobOut.contains("LegacyTargetSelectors.selector(this::isAngryAt)"), mobOut)
        assertTrue(mobOut.contains("import net.minecraft.world.entity.animal.cow.Cow;"), mobOut)
        assertTrue(mobOut.contains("getPersistentAngerEndTime()"), mobOut)
        assertTrue(mobOut.contains("EntityReference<net.minecraft.world.entity.LivingEntity> getPersistentAngerTarget()"), mobOut)
        assertTrue(mobOut.contains("getPersistentAngerTargetUuid()"), mobOut)
        assertTrue(mobOut.contains("shear(net.minecraft.server.level.ServerLevel"), mobOut)
        assertTrue(mobOut.contains("calculateFallDamage(double modporterFallDistance"), mobOut)
        assertTrue(mobOut.contains("this.getInterpolation().cancel()"), mobOut)
        assertTrue(mobOut.contains("int score = 0;"), mobOut)
        assertTrue(mobOut.contains("int day = 24000;"), mobOut)
        assertTrue(mobOut.contains("EntityType.OAK_BOAT"), mobOut)
        assertTrue(mobOut.contains("BedSleepingProblem(net.minecraft.network.chat.Component.translatable"), mobOut)
        assertTrue(mobOut.contains("LegacyServerCompat::getDyeColor"), mobOut)
        assertTrue(mobOut.contains("LegacyRecipeCompat.getRecipeFor(qc, in, level)"), mobOut)
        assertTrue(mobOut.contains("stem.worldDataAndGenSettings().data()"), mobOut)
        assertTrue(mobOut.contains("if (stem.worldDataAndGenSettings().data() instanceof String wdPat)"), mobOut)
        assertTrue(mobOut.contains("storage.fixAndGetSummary()"), mobOut)
        assertTrue(mobOut.contains("LegacyServerCompat.lootFrom(BlockBehaviour.Properties.of()"), mobOut)
        assertTrue(mobOut.contains("LegacyServerCompat.getNearestPlayer(level,"), mobOut)
        assertTrue(mobOut.contains("Stream.<net.minecraft.world.entity.EntityType<?>>of(EntityType.OAK_BOAT)"), mobOut)
        assertTrue(mobOut.contains("instanceof net.minecraft.server.level.ServerLevel ?"), mobOut)
        assertTrue(mobOut.contains("LegacyFurnaceAccessorMixin"), mobOut)
        assertTrue(mobOut.contains("LegacyServerCompat.getTotalCookTimeFurnace("), mobOut)
        assertTrue(mobOut.contains("LegacyServerCompat.getBurnDurationFurnace("), mobOut)

        val accOut = furnaceAccessor.readText()
        assertTrue(accOut.contains("@Accessor(\"litTimeRemaining\")"), accOut)
        assertFalse(accOut.contains("default "), accOut)
        assertFalse(accOut.contains("static "), accOut)
        assertFalse(accOut.contains("callIsLit"), accOut)
        assertFalse(accOut.contains("callGetTotalCookTime"), accOut)
        assertFalse(accOut.contains("callGetBurnDuration"), accOut)
        assertFalse(accOut.contains("@Invoker"), accOut)
    }

    @Test
    fun `rewrites Batch A27_4B sky clouds, DimensionSpecialEffects, Screen super render, EditBox renderWidget, and PlayerSkin`() {
        val (project, api) = setupProject("a27-4b-render-client")
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            import net.minecraft.client.gui.screens.Screen;
            public class Minecraft {
                public static Minecraft getInstance() { return new Minecraft(); }
                public void forceSetScreen(Screen screen) {}
                public void disconnect(Screen screen) {}
            }
        """)
        put(api, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics {}")
        put(api, "net/minecraft/client/gui/screens/Screen.java", """
            package net.minecraft.client.gui.screens;
            import net.minecraft.client.gui.GuiGraphics;
            public class Screen {
                public void render(GuiGraphics gg, int mx, int my, float pt) {}
                public void renderBackground(GuiGraphics gg, int mx, int my, float pt) {}
            }
        """)
        put(api, "net/minecraft/client/gui/components/AbstractWidget.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.client.gui.GuiGraphics;
            public class AbstractWidget {
                protected void renderWidget(GuiGraphics gg, int mx, int my, float pt) {}
            }
        """)
        put(api, "net/minecraft/client/renderer/DimensionSpecialEffects.java", """
            package net.minecraft.client.renderer;
            public abstract class DimensionSpecialEffects {
                public enum SkyType { NORMAL }
                public DimensionSpecialEffects(float cloudLevel, boolean hasGround, SkyType skyType, boolean forceBrightLightmap, boolean constantAmbientLight) {}
                public boolean forceBrightLightmap() { return false; }
                public float getCloudHeight() { return 128F; }
                public static class OverworldEffects extends DimensionSpecialEffects {
                    public OverworldEffects() { super(192F, true, SkyType.NORMAL, false, false); }
                }
            }
        """)
        put(api, "net/minecraft/client/renderer/GameRenderer.java", """
            package net.minecraft.client.renderer;
            public class GameRenderer { public float getDarkenWorldAmount(float pt) { return 0F; } }
        """)
        put(api, "net/minecraft/client/renderer/LightTexture.java", """
            package net.minecraft.client.renderer;
            public class LightTexture { public static float getBrightness(Object dt, int lvl) { return 1F; } }
        """)
        put(api, "net/minecraft/client/renderer/LevelRenderer.java", """
            package net.minecraft.client.renderer;
            public class LevelRenderer { public void tick() {} }
        """)
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", """
            package com.mojang.blaze3d.systems;
            public class RenderSystem {
                public static void disableCull() {}
                public static void enableCull() {}
                public static void depthMask(boolean flag) {}
            }
        """)
        put(api, "net/minecraft/client/resources/PlayerSkin.java", """
            package net.minecraft.client.resources;
            import net.minecraft.resources.ResourceLocation;
            public record PlayerSkin(ResourceLocation texture, String textureUrl, ResourceLocation capeTexture, ResourceLocation elytraTexture, Model model, boolean secure) {
                public enum Model { SLIM, WIDE }
            }
        """)
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RenderLevelStageEvent {
                public enum Stage { AFTER_SKY }
                public Stage getStage() { return Stage.AFTER_SKY; }
                public Object getCamera() { return null; }
                public Object getFrustum() { return null; }
            }
        """)
        put(api, "net/neoforged/bus/api/SubscribeEvent.java", "package net.neoforged.bus.api; public @interface SubscribeEvent {}")
        put(api, "com/mojang/blaze3d/vertex/VertexBuffer.java", """
            package com.mojang.blaze3d.vertex;
            public class VertexBuffer {
                public enum Usage { STATIC }
                public VertexBuffer(Usage usage) {}
            }
        """)
        put(api, "com/mojang/blaze3d/vertex/MeshData.java", "package com.mojang.blaze3d.vertex; public class MeshData {}")
        put(api, "com/mojang/blaze3d/vertex/Tesselator.java", "package com.mojang.blaze3d.vertex; public class Tesselator {}")
        put(api, "net/minecraft/client/CloudStatus.java", "package net.minecraft.client; public enum CloudStatus { FANCY }")
        put(api, "net/minecraft/world/phys/Vec3.java", "package net.minecraft.world.phys; public class Vec3 {}")
        put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }")
        put(api, "org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }")
        put(api, "org/spongepowered/asm/mixin/gen/Invoker.java", "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value() default \"\"; }")

        val skyFile = put(project, "src/main/java/example/CustomSkyEffects.java", """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.VertexBuffer;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.LightTexture;
            public class CustomSkyEffects extends DimensionSpecialEffects.OverworldEffects {
                public void draw(GameRenderer gr, LevelRenderer lr, Minecraft mc) {
                    float h = this.getCloudHeight();
                    boolean bright = this.forceBrightLightmap();
                    float d = gr.getDarkenWorldAmount(0F);
                    float b = LightTexture.getBrightness(null, 0);
                    RenderSystem.disableCull();
                    RenderSystem.depthMask(false);
                    RenderSystem.enableCull();
                    lr.tick();
                    mc.forceSetScreen(null);
                    mc.disconnect(null);
                    var skyVb = ((LevelRendererAcc) lr).acc${'$'}getSkyBuffer();
                    ((LevelRendererAcc) lr).acc${'$'}setCloudBuffer(new VertexBuffer(VertexBuffer.Usage.STATIC));
                    var cloudsMesh = ((LevelRendererAcc) lr).callBuildClouds(null, 0, 0, 0, null);
                }
            }
        """)
        val stageFile = put(project, "src/main/java/example/StageHook.java", """
            package example;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
            public class StageHook {
                @SubscribeEvent
                public static void onStage(RenderLevelStageEvent event) {
                    if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
                        var cam = event.getCamera();
                        var fr = event.getFrustum();
                    }
                }
            }
        """)
        val uiFile = put(project, "src/main/java/example/CustomUi.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.AbstractWidget;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.resources.PlayerSkin;
            public class CustomUi extends Screen {
                @Override public void render(GuiGraphics gg, int mx, int my, float pt) {
                    super.render(gg, mx, my, pt);
                }
                public static class MyBox extends AbstractWidget {
                    @Override protected void renderWidget(GuiGraphics gg, int mx, int my, float pt) {}
                }
                public void skinInfo(PlayerSkin skin) {
                    var t = skin.texture();
                    var m = skin.model().id();
                }
            }
        """)
        val lrAccFile = put(project, "src/main/java/example/LevelRendererAcc.java", """
            package example;
            import com.mojang.blaze3d.vertex.MeshData;
            import com.mojang.blaze3d.vertex.Tesselator;
            import com.mojang.blaze3d.vertex.VertexBuffer;
            import net.minecraft.client.CloudStatus;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.world.phys.Vec3;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(LevelRenderer.class)
            public interface LevelRendererAcc {
                @Accessor("skyBuffer")
                VertexBuffer acc${'$'}getSkyBuffer();
                @Accessor("cloudBuffer")
                void acc${'$'}setCloudBuffer(VertexBuffer buffer);
                @Invoker
                MeshData callBuildClouds(Tesselator tesselator, double x, double y, double z, Vec3 color);
            }
        """)
        put(project, "src/main/resources/example.mixins.json", """
            {"package":"example","client":["LevelRendererAcc","OtherMixin"]}
        """)

        val mixins = Neo2612GeneratedMixins()
        val result = run(project, api, mixins)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val skyOut = skyFile.readText()
        assertTrue(skyOut.contains("LegacyCustomDimensionEffects.OverworldEffects"), skyOut)
        assertTrue(skyOut.contains("getBossOverlayWorldDarkening(0F)"), skyOut)
        assertTrue(skyOut.contains("LegacyLightTexture.getBrightness"), skyOut)
        assertFalse(skyOut.contains("RenderSystem.disableCull"), skyOut)
        assertFalse(skyOut.contains("RenderSystem.depthMask"), skyOut)
        assertFalse(skyOut.contains("RenderSystem.enableCull"), skyOut)
        assertTrue(skyOut.contains("lr.tick(net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera())"), skyOut)
        assertTrue(skyOut.contains("LegacyClientUiCompat.forceSetScreen(mc"), skyOut)
        assertTrue(skyOut.contains("mc.disconnect(null, false)"), skyOut)
        assertTrue(skyOut.contains("LegacySkyCloudsCompat.getSkyBuffer("), skyOut)
        assertTrue(skyOut.contains("LegacySkyCloudsCompat.setCloudBuffer(lr, new LegacyVertexBuffer(LegacyVertexBuffer.Usage.STATIC));"), skyOut)
        assertTrue(skyOut.contains("LegacySkyCloudsCompat.buildClouds("), skyOut)

        val stageOut = stageFile.readText()
        assertTrue(stageOut.contains("RenderLevelStageEvent.AfterSky"), stageOut)
        assertTrue(stageOut.contains("LegacySkyCloudsCompat.frustum(event)"), stageOut)

        val uiOut = uiFile.readText()
        assertTrue(uiOut.contains("super.extractRenderState(gg, mx, my, pt)"), uiOut)
        assertTrue(uiOut.contains("protected void extractWidgetRenderState(GuiGraphics"), uiOut)
        assertTrue(uiOut.contains("skin.body().texturePath()"), uiOut)
        assertTrue(uiOut.contains("skin.model().getSerializedName()"), uiOut)

        val lrAccOut = lrAccFile.readText()
        assertFalse(lrAccOut.contains("default "), lrAccOut)
        assertFalse(lrAccOut.contains("acc${'$'}getSkyBuffer"), lrAccOut)
        assertFalse(lrAccOut.contains("acc${'$'}setCloudBuffer"), lrAccOut)
        assertFalse(lrAccOut.contains("callBuildClouds"), lrAccOut)
        assertFalse(lrAccOut.contains("@Accessor"), lrAccOut)
        assertFalse(lrAccOut.contains("@Invoker"), lrAccOut)
        assertFalse(lrAccOut.contains("@Mixin"), lrAccOut)
        assertTrue(mixins.retired(project) == mapOf("example.mixins.json" to setOf("LevelRendererAcc")))
    }
}

package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612AccessWidenings
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA23ContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPass(project: Path, api: Map<String, String>, widenings: Neo2612AccessWidenings = Neo2612AccessWidenings()) {
        val stubs = temp.resolve("stubs-${project.fileName}").createDirectories()
        api.forEach { (k, v) -> put(stubs, k, v) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, widenings = widenings).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
    }

    private fun commonApiStubs(): Map<String, String> = mapOf(
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return new ResourceLocation(); } }",
        "net/minecraft/resources/Identifier.java" to "package net.minecraft.resources; public class Identifier { public static Identifier parse(String s) { return new Identifier(); } }",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties {} public Item(Properties p) {} }",
        "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item IRON_INGOT = new Item(new Item.Properties()); }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/world/item/Tier.java" to "package net.minecraft.world.item; import net.minecraft.world.item.crafting.Ingredient; import net.minecraft.tags.TagKey; import net.minecraft.world.level.block.Block; public interface Tier { int getUses(); float getSpeed(); float getAttackDamageBonus(); TagKey<Block> getIncorrectBlocksForDrops(); int getEnchantmentValue(); Ingredient getRepairIngredient(); }",
        "net/minecraft/world/item/ToolMaterial.java" to "package net.minecraft.world.item; import net.minecraft.tags.TagKey; import net.minecraft.world.level.block.Block; public class ToolMaterial { public ToolMaterial(TagKey<Block> tag, int u, float s, float a, int e, TagKey<Item> r) {} }",
        "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; import net.minecraft.tags.TagKey; import net.minecraft.world.item.Item; public class Ingredient { public static Ingredient of(TagKey<Item> tag) { return new Ingredient(); } public static Ingredient of(Item item) { return new Ingredient(); } }",
        "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> { public static <T> TagKey<T> create(Object k, Object id) { return new TagKey<>(); } }",
        "net/minecraft/tags/BlockTags.java" to "package net.minecraft.tags; import net.minecraft.world.level.block.Block; public class BlockTags { public static final TagKey<Block> INCORRECT_FOR_IRON_TOOL = new TagKey<>(); }",
        "net/minecraft/tags/ItemTags.java" to "package net.minecraft.tags; import net.minecraft.world.item.Item; public class ItemTags { public static final TagKey<Item> IRON_TOOL_MATERIALS = new TagKey<>(); }",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; import net.minecraft.server.level.ServerLevel; import net.minecraft.world.damagesource.DamageSource; public class Entity { public boolean isAlive() { return true; } public boolean killedEntity(ServerLevel l, LivingEntity e) { return true; } public boolean killedEntity(ServerLevel l, LivingEntity e, DamageSource ds) { return true; } }",
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; import net.minecraft.world.entity.LivingEntity; public class Player extends LivingEntity {}",
        "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; import net.minecraft.world.level.Level; public class ServerLevel extends Level {}",
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
        "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
        "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP, DOWN }",
        "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
        "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
        "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
        "net/minecraft/world/entity/npc/VillagerProfession.java" to "package net.minecraft.world.entity.npc; public class VillagerProfession { public static final VillagerProfession NONE = new VillagerProfession(); public static final VillagerProfession FARMER = new VillagerProfession(); }",
        "net/minecraft/world/level/biome/AmbientMoodSettings.java" to "package net.minecraft.world.level.biome; public class AmbientMoodSettings { public static final AmbientMoodSettings LEGACY_CAVE_SETTINGS = new AmbientMoodSettings(); }",
        "net/neoforged/neoforge/event/entity/player/AnvilRepairEvent.java" to "package net.neoforged.neoforge.event.entity.player; import net.minecraft.world.entity.player.Player; public class AnvilRepairEvent { public Player getEntity() { return null; } }",
        "net/minecraft/client/resources/metadata/animation/VillagerMetaDataSection.java" to "package net.minecraft.client.resources.metadata.animation; public class VillagerMetaDataSection { public static final Object SERIALIZER = null; public enum Hat { NONE } public Hat getHat() { return Hat.NONE; } }",
        "net/minecraft/world/level/pathfinder/PathType.java" to "package net.minecraft.world.level.pathfinder; public enum PathType { BLOCKED, DAMAGE_FIRE, DAMAGE_OTHER, DANGER_POWDER_SNOW, DANGER_TRAPDOOR }",
        "net/minecraft/world/level/storage/loot/functions/CopyNameFunction.java" to "package net.minecraft.world.level.storage.loot.functions; public class CopyNameFunction { public enum NameSource { BLOCK_ENTITY, THIS } public static Object copyName(Object src) { return null; } }",
        "net/minecraft/data/loot/BlockLootSubProvider.java" to "package net.minecraft.data.loot; import java.util.function.Function; public abstract class BlockLootSubProvider { protected static Object createShearsOnlyDrop(Object b) { return null; } protected void add(Object b, Function<Object, Object> fn) {} }",
        "net/neoforged/neoforge/common/extensions/IEntityExtension.java" to "package net.neoforged.neoforge.common.extensions; import java.util.function.BiPredicate; public interface IEntityExtension { default boolean isInFluidType(BiPredicate<Object, Double> p) { return false; } }",
        "net/minecraft/client/player/Input.java" to "package net.minecraft.client.player; public class Input { public boolean left, right, up, down, jumping, shiftKeyDown; }",
        "net/minecraft/world/entity/player/StackedContents.java" to "package net.minecraft.world.entity.player; public class StackedContents {}",
        "net/minecraft/world/inventory/StackedContentsCompatible.java" to "package net.minecraft.world.inventory; import net.minecraft.world.entity.player.StackedContents; public interface StackedContentsCompatible { void fillStackedContents(StackedContents contents); }",
        "net/minecraft/world/item/trading/Merchant.java" to "package net.minecraft.world.item.trading; import net.minecraft.world.entity.player.Player; public interface Merchant { Player getTradingPlayer(); }",
        "net/minecraft/world/entity/npc/AbstractVillager.java" to "package net.minecraft.world.entity.npc; public class AbstractVillager {}",
        "net/minecraft/data/models/blockstates/Variant.java" to "package net.minecraft.data.models.blockstates; public class Variant {}",
        "net/minecraft/client/resources/model/Material.java" to "package net.minecraft.client.resources.model; public class Material {}",
        "net/neoforged/neoforge/client/ClientHooks.java" to "package net.neoforged.neoforge.client; import net.minecraft.client.resources.model.Material; import net.minecraft.resources.ResourceLocation; public class ClientHooks { public static Material getBlockMaterial(ResourceLocation id) { return new Material(); } }",
        "net/neoforged/neoforge/capabilities/BlockCapability.java" to "package net.neoforged.neoforge.capabilities; public class BlockCapability<T, C> { public T getCapability(Object l, Object p, Object s, Object be, C ctx) { return null; } }",
        "net/neoforged/neoforge/capabilities/BlockCapabilityCache.java" to "package net.neoforged.neoforge.capabilities; public class BlockCapabilityCache<T, C> { public static <T, C> BlockCapabilityCache<T, C> create(BlockCapability<T, C> cap, Object l, Object p, C ctx) { return new BlockCapabilityCache<>(); } public T getCapability() { return null; } }",
        "net/neoforged/neoforge/items/IItemHandler.java" to "package net.neoforged.neoforge.items; public interface IItemHandler {}",
        "net/neoforged/neoforge/fluids/capability/IFluidHandler.java" to "package net.neoforged.neoforge.fluids.capability; public interface IFluidHandler {}",
        "net/neoforged/neoforge/capabilities/Capabilities.java" to "package net.neoforged.neoforge.capabilities; import net.neoforged.neoforge.items.IItemHandler; import net.neoforged.neoforge.fluids.capability.IFluidHandler; public class Capabilities { public static class ItemHandler { public static final BlockCapability<IItemHandler, Object> BLOCK = new BlockCapability<>(); } public static class FluidHandler { public static final BlockCapability<IFluidHandler, Object> BLOCK = new BlockCapability<>(); } }"
    )

    @Test fun `batch A23 migrates Tier, PlainItemHits, capabilities, ClientHooks, VillagerProfession, AmbientMoodSettings, and AnvilRepairEvent`() {
        val project = temp.resolve("proj-a23-core").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/test/ToolUser.java", """
            package test;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.block.Block;
            public class ToolUser {
                static final Tier TIER = new MyTier();
                private static class MyTier implements Tier {
                    @Override public int getUses() { return 100; }
                    @Override public float getSpeed() { return 2.0f; }
                    @Override public float getAttackDamageBonus() { return 1.0f; }
                    @Override public TagKey<Block> getIncorrectBlocksForDrops() { return BlockTags.INCORRECT_FOR_IRON_TOOL; }
                    @Override public int getEnchantmentValue() { return 5; }
                    @Override public Ingredient getRepairIngredient() { return Ingredient.of(Items.IRON_INGOT); }
                }
            }
        """)
        put(project, "src/main/java/test/AbstractPlain.java", """
            package test;
            import net.minecraft.world.item.Item;
            public abstract class AbstractPlain extends Item {
                public AbstractPlain(Properties props) { super(props); }
            }
        """)
        put(project, "src/main/java/test/SubPlain.java", """
            package test;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public class SubPlain extends AbstractPlain {
                public SubPlain(Properties props) { super(props); }
                @Override public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
                    return true;
                }
            }
        """)
        put(project, "src/main/java/test/ModelMat.java", """
            package test;
            import net.minecraft.client.resources.model.Material;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.ClientHooks;
            public class ModelMat {
                public static final Material MAT = ClientHooks.getBlockMaterial(ResourceLocation.parse("example:block/x"));
            }
        """)
        put(project, "src/main/java/test/CapsUser.java", """
            package test;
            import net.neoforged.neoforge.capabilities.BlockCapabilityCache;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.fluids.capability.IFluidHandler;
            import net.neoforged.neoforge.items.IItemHandler;
            public class CapsUser {
                void use(Object l, Object p, Object s, Object be) {
                    IItemHandler ih = Capabilities.ItemHandler.BLOCK.getCapability(l, p, s, be, null);
                    IItemHandler cached = BlockCapabilityCache.create(Capabilities.ItemHandler.BLOCK, l, p, null).getCapability();
                    IFluidHandler fh = Capabilities.FluidHandler.BLOCK.getCapability(l, p, s, be, null);
                }
            }
        """)
        put(project, "src/main/java/test/MoodAndAnvilAndProf.java", """
            package test;
            import net.minecraft.world.entity.npc.VillagerProfession;
            import net.minecraft.world.level.biome.AmbientMoodSettings;
            import net.neoforged.neoforge.event.entity.player.AnvilRepairEvent;
            public class MoodAndAnvilAndProf {
                static Object mood() { return AmbientMoodSettings.LEGACY_CAVE_SETTINGS; }
                static Object anvil(AnvilRepairEvent e) { return e.getEntity(); }
                static boolean isNone(VillagerProfession p) {
                    VillagerProfession f = VillagerProfession.FARMER;
                    return p != VillagerProfession.NONE && f == VillagerProfession.FARMER;
                }
            }
        """)

        runPass(project, commonApiStubs())

        val toolUser = project.resolve("src/main/java/test/ToolUser.java").readText()
        assertFalse("implements ToolMaterial" in toolUser, toolUser)
        assertFalse("implements Tier" in toolUser, toolUser)
        assertTrue("MODPORTER_MATERIAL" in toolUser, toolUser)

        val subPlain = project.resolve("src/main/java/test/SubPlain.java").readText()
        assertTrue("void hurtEnemy(" in subPlain && "modporter\$legacyHurtEnemy" in subPlain, subPlain)

        val modelMat = project.resolve("src/main/java/test/ModelMat.java").readText()
        assertTrue("LegacyMaterials.Material(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS" in modelMat, modelMat)
        assertFalse("import net.neoforged.neoforge.client.ClientHooks;" in modelMat, modelMat)

        val capsUser = project.resolve("src/main/java/test/CapsUser.java").readText()
        assertTrue("LegacyItemHandler.block(l, p, s, be, null)" in capsUser, capsUser)
        assertTrue("Capabilities.Item.BLOCK" in capsUser && "LegacyItemHandler.wrap(" in capsUser, capsUser)
        assertTrue("LegacyFluidHandler.wrap(" in capsUser && "Capabilities.Fluid.BLOCK.getCapability(" in capsUser, capsUser)

        val misc = project.resolve("src/main/java/test/MoodAndAnvilAndProf.java").readText()
        assertTrue("net.minecraft.world.attribute.AmbientMoodSettings" in misc, misc)
        assertTrue("net.neoforged.neoforge.event.entity.player.AnvilCraftEvent.Post" in misc, misc)
        assertTrue("BuiltInRegistries.VILLAGER_PROFESSION.getValueOrThrow" in misc, misc)
    }

    @Test fun `batch A23 migrates ServerAndDatagen contracts for BTV remaining blockers`() {
        val project = temp.resolve("proj-a23-server").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/test/UnusedBsImports.java", """
            package test;
            import net.minecraft.data.models.blockstates.Variant;
            public class UnusedBsImports {}
        """)
        put(project, "src/main/java/test/LootAndMeta.java", """
            package test;
            import net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection;
            import net.minecraft.data.loot.BlockLootSubProvider;
            import net.minecraft.world.level.pathfinder.PathType;
            import net.minecraft.world.level.storage.loot.functions.CopyNameFunction;
            public class LootAndMeta extends BlockLootSubProvider {
                void m(PathType pt, Object b) {
                    Object hat = VillagerMetaDataSection.Hat.NONE;
                    Object copy = CopyNameFunction.copyName(CopyNameFunction.NameSource.BLOCK_ENTITY);
                    add(b, BlockLootSubProvider::createShearsOnlyDrop);
                    int x = switch (pt) {
                        case DAMAGE_FIRE -> 1;
                        case DAMAGE_OTHER -> 2;
                        case DANGER_POWDER_SNOW -> 3;
                        case DANGER_TRAPDOOR -> 4;
                        default -> 0;
                    };
                    PathType p2 = PathType.DANGER_POWDER_SNOW;
                    PathType p3 = PathType.DANGER_TRAPDOOR;
                }
            }
        """)
        put(project, "src/main/java/test/EntityAndMerchantAndUi.java", """
            package test;
            import net.minecraft.client.player.Input;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.entity.player.StackedContents;
            import net.minecraft.world.inventory.StackedContentsCompatible;
            import net.minecraft.world.item.trading.Merchant;
            import net.neoforged.neoforge.common.extensions.IEntityExtension;
            public class EntityAndMerchantAndUi extends Entity implements StackedContentsCompatible, Merchant {
                @Override public void fillStackedContents(StackedContents contents) {}
                @Override public Player getTradingPlayer() { return null; }
                void calls(Entity master, ServerLevel sl, LivingEntity le, Input in, IEntityExtension ext) {
                    master.killedEntity(sl, le);
                    boolean b = ext.isInFluidType((ft, h) -> true);
                    boolean mv = in.left || in.right || in.up || in.down || in.jumping || in.shiftKeyDown;
                }
            }
        """)

        runPass(project, commonApiStubs())

        val bs = project.resolve("src/main/java/test/UnusedBsImports.java").readText()
        assertFalse("net.minecraft.data.models.blockstates" in bs, bs)

        val loot = project.resolve("src/main/java/test/LootAndMeta.java").readText()
        assertTrue("VillagerMetadataSection.Hat.NONE" in loot, loot)
        assertTrue("LootContext.BlockEntityTarget.BLOCK_ENTITY" in loot, loot)
        assertFalse("CopyNameFunction.NameSource" in loot, loot)
        assertTrue("this::createShearsOnlyDrop" in loot, loot)
        assertTrue("case FIRE ->" in loot && "case DAMAGING ->" in loot, loot)
        assertTrue("PathType.ON_TOP_OF_POWDER_SNOW" in loot && "PathType.ON_TOP_OF_TRAPDOOR" in loot, loot)

        val em = project.resolve("src/main/java/test/EntityAndMerchantAndUi.java").readText()
        assertTrue("LegacyServerCompat.killedEntity(master, sl, le)" in em, em)
        assertTrue("modporterEntity, ft, h) -> true" in em, em)
        assertTrue("in.keyPresses.left()" in em && "in.keyPresses.forward()" in em && "in.keyPresses.backward()" in em &&
            "in.keyPresses.jump()" in em && "in.keyPresses.shift()" in em, em)
        assertTrue("fillStackedContents(net.minecraft.world.entity.player.StackedItemContents contents)" in em, em)
        assertFalse("import net.minecraft.world.entity.player.StackedContents;" in em, em)
        assertTrue("public boolean stillValid(" in em && "this.isAlive()" in em, em)
    }
}

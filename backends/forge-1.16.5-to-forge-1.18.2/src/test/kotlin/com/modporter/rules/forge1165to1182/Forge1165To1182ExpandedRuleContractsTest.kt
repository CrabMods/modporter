package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Expanded synthetic-SDK positive and negative contract suite for declarative rule contracts
 * under `docs/rules/contracts/` on `forge-1.16.5-to-forge-1.18.2`.
 *
 * Keeps all compiled SDK JARs under a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles do not break Windows cleanup.
 */
class Forge1165To1182ExpandedRuleContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `rewrites expanded 1_16_5 MCP item, block, world, entity, network, and client contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("expanded-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/expanded").createDirectories()
        val gameplayFile = pkg.resolve("GameplayContracts.java")
        gameplayFile.writeText(
            """
            package com.example.expanded;

            import net.minecraft.block.Blocks;
            import net.minecraft.block.CropsBlock;
            import net.minecraft.block.FlowingFluidBlock;
            import net.minecraft.block.StairsBlock;
            import net.minecraft.block.material.Material;
            import net.minecraft.block.material.MaterialColor;
            import net.minecraft.enchantment.Enchantment;
            import net.minecraft.fluid.Fluid;
            import net.minecraft.fluid.FluidState;
            import net.minecraft.inventory.IInventory;
            import net.minecraft.inventory.container.Slot;
            import net.minecraft.item.BlockItem;
            import net.minecraft.item.Food;
            import net.minecraft.item.IArmorMaterial;
            import net.minecraft.item.IItemTier;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemTier;
            import net.minecraft.item.Items;
            import net.minecraft.item.crafting.IRecipe;
            import net.minecraft.item.crafting.IRecipeType;
            import net.minecraft.loot.LootContext;
            import net.minecraft.potion.Effect;
            import net.minecraft.potion.EffectInstance;
            import net.minecraft.state.StateContainer;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraft.util.DamageSource;
            import net.minecraft.util.math.BlockRayTraceResult;
            import net.minecraft.util.math.ChunkPos;
            import net.minecraft.util.math.EntityRayTraceResult;
            import net.minecraft.util.math.RayTraceContext;
            import net.minecraft.util.math.RayTraceResult;
            import net.minecraft.util.math.shapes.VoxelShape;

            public class GameplayContracts {
                public Blocks blocks;
                public CropsBlock crop;
                public FlowingFluidBlock liquid;
                public StairsBlock stair;
                public Material material;
                public MaterialColor color;
                public Enchantment enchant;
                public Fluid fluid;
                public FluidState fluidState;
                public IInventory container;
                public Slot slot;
                public BlockItem blockItem;
                public Food food;
                public IArmorMaterial armorMat;
                public IItemTier tier;
                public Item item;
                public ItemTier tiers;
                public Items items;
                public IRecipe<?> recipe;
                public IRecipeType<?> recipeType;
                public LootContext lootContext;
                public Effect mobEffect;
                public EffectInstance effectInstance;
                public StateContainer<?, ?> stateDef;
                public TileEntityType<?> beType;
                public DamageSource damageSource;
                public BlockRayTraceResult blockHit;
                public EntityRayTraceResult entityHit;
                public RayTraceResult hitResult;
                public RayTraceContext clipContext;
                public ChunkPos chunkPos;
                public VoxelShape shape;
            }
            """.trimIndent() + "\n",
        )
        val worldClientFile = pkg.resolve("WorldEntityClientContracts.java")
        worldClientFile.writeText(
            """
            package com.example.expanded;

            import net.minecraft.client.gui.AbstractGui;
            import net.minecraft.client.gui.FontRenderer;
            import net.minecraft.client.gui.screen.Screen;
            import net.minecraft.client.gui.widget.button.Button;
            import net.minecraft.client.renderer.BlockRendererDispatcher;
            import net.minecraft.client.renderer.IRenderTypeBuffer;
            import net.minecraft.client.renderer.tileentity.TileEntityRenderer;
            import net.minecraft.command.CommandSource;
            import net.minecraft.entity.CreatureEntity;
            import net.minecraft.entity.EntitySize;
            import net.minecraft.entity.EntityType;
            import net.minecraft.entity.MobEntity;
            import net.minecraft.entity.monster.MonsterEntity;
            import net.minecraft.entity.passive.AnimalEntity;
            import net.minecraft.entity.player.PlayerInventory;
            import net.minecraft.entity.player.ServerPlayerEntity;
            import net.minecraft.entity.projectile.ProjectileEntity;
            import net.minecraft.network.PacketBuffer;
            import net.minecraft.util.RegistryKey;
            import net.minecraft.util.SoundEvent;
            import net.minecraft.world.DimensionType;
            import net.minecraft.world.Explosion;
            import net.minecraft.world.GameType;
            import net.minecraft.world.IWorldReader;
            import net.minecraft.world.IWorldWriter;
            import net.minecraft.world.biome.Biome;
            import net.minecraft.world.chunk.Chunk;
            import net.minecraft.world.chunk.ChunkStatus;
            import net.minecraft.world.chunk.IChunk;
            import net.minecraft.world.gen.feature.Feature;

            public class WorldEntityClientContracts {
                public AbstractGui gui;
                public FontRenderer font;
                public Screen screen;
                public Button button;
                public BlockRendererDispatcher blockDispatcher;
                public IRenderTypeBuffer buffers;
                public TileEntityRenderer<?> beRenderer;
                public CommandSource commandSource;
                public CreatureEntity pathfinder;
                public EntitySize dimensions;
                public EntityType<?> entityType;
                public MobEntity mob;
                public MonsterEntity monster;
                public AnimalEntity animal;
                public PlayerInventory inventory;
                public ServerPlayerEntity serverPlayer;
                public ProjectileEntity projectile;
                public PacketBuffer buf;
                public RegistryKey<?> resourceKey;
                public SoundEvent sound;
                public DimensionType dimensionType;
                public Explosion explosion;
                public GameType gameType;
                public IWorldReader reader;
                public IWorldWriter writer;
                public Biome biome;
                public Chunk levelChunk;
                public ChunkStatus chunkStatus;
                public IChunk chunkAccess;
                public Feature<?> feature;
            }
            """.trimIndent() + "\n",
        )

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val gameplay = gameplayFile.readText()
        assertTrue("import net.minecraft.world.level.block.Blocks;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.block.CropBlock;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.block.LiquidBlock;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.block.StairBlock;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.material.Material;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.material.MaterialColor;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.enchantment.Enchantment;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.material.Fluid;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.material.FluidState;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.Container;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.inventory.Slot;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.BlockItem;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.food.FoodProperties;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.ArmorMaterial;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.Tier;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.Item;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.Tiers;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.Items;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.crafting.Recipe;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.item.crafting.RecipeType;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.storage.loot.LootContext;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.effect.MobEffect;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.effect.MobEffectInstance;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.block.state.StateDefinition;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.block.entity.BlockEntityType;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.damagesource.DamageSource;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.phys.BlockHitResult;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.phys.EntityHitResult;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.phys.HitResult;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.ClipContext;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.level.ChunkPos;" in gameplay, gameplay)
        assertTrue("import net.minecraft.world.phys.shapes.VoxelShape;" in gameplay, gameplay)
        assertFalse("net.minecraft.tileentity." in gameplay, gameplay)
        assertFalse("net.minecraft.inventory.container." in gameplay, gameplay)
        assertFalse("public Food food;" in gameplay, gameplay)
        assertFalse("public Effect mobEffect;" in gameplay, gameplay)

        val worldClient = worldClientFile.readText()
        assertTrue("import net.minecraft.client.gui.GuiComponent;" in worldClient, worldClient)
        assertTrue("import net.minecraft.client.gui.Font;" in worldClient, worldClient)
        assertTrue("import net.minecraft.client.gui.screens.Screen;" in worldClient, worldClient)
        assertTrue("import net.minecraft.client.gui.components.Button;" in worldClient, worldClient)
        assertTrue("import net.minecraft.client.renderer.block.BlockRenderDispatcher;" in worldClient, worldClient)
        assertTrue("import net.minecraft.client.renderer.MultiBufferSource;" in worldClient, worldClient)
        assertTrue("import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;" in worldClient, worldClient)
        assertTrue("import net.minecraft.commands.CommandSourceStack;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.entity.PathfinderMob;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.entity.EntityDimensions;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.entity.EntityType;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.entity.Mob;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.entity.monster.Monster;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.entity.animal.Animal;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.entity.player.Inventory;" in worldClient, worldClient)
        assertTrue("import net.minecraft.server.level.ServerPlayer;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.entity.projectile.Projectile;" in worldClient, worldClient)
        assertTrue("import net.minecraft.network.FriendlyByteBuf;" in worldClient, worldClient)
        assertTrue("import net.minecraft.resources.ResourceKey;" in worldClient, worldClient)
        assertTrue("import net.minecraft.sounds.SoundEvent;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.dimension.DimensionType;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.Explosion;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.GameType;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.LevelReader;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.LevelWriter;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.biome.Biome;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.chunk.LevelChunk;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.chunk.ChunkStatus;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.chunk.ChunkAccess;" in worldClient, worldClient)
        assertTrue("import net.minecraft.world.level.levelgen.feature.Feature;" in worldClient, worldClient)
        assertFalse("PacketBuffer" in worldClient, worldClient)
        assertFalse("FontRenderer" in worldClient, worldClient)
        assertFalse("IRenderTypeBuffer" in worldClient, worldClient)

        val valRes = Forge1165To1182FmlValidationPass(ctx).analyze(modDir)
        assertEquals(0, valRes.errors.size, valRes.errors.joinToString("\n"))
    }

    @Test
    fun `leaves unrelated custom symbols untouched and explicitly refuses missing SDK lock or stale 1_16_5 imports`() {
        val modDir = temp.resolve("expanded-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        customPkg.resolve("Food.java").writeText("package com.example.custom; public class Food {}\n")
        customPkg.resolve("Effect.java").writeText("package com.example.custom; public class Effect {}\n")
        customPkg.resolve("PacketBuffer.java").writeText("package com.example.custom; public class PacketBuffer {}\n")
        customPkg.resolve("CommandSource.java").writeText("package com.example.custom; public class CommandSource {}\n")
        customPkg.resolve("FontRenderer.java").writeText("package com.example.custom; public class FontRenderer {}\n")
        customPkg.resolve("TileEntityType.java").writeText("package com.example.custom; public class TileEntityType {}\n")
        customPkg.resolve("RayTraceResult.java").writeText("package com.example.custom; public class RayTraceResult {}\n")

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("UnrelatedExpanded.java")
        unrelatedFile.writeText(
            """
            package com.example.use;

            import com.example.custom.CommandSource;
            import com.example.custom.Effect;
            import com.example.custom.FontRenderer;
            import com.example.custom.Food;
            import com.example.custom.PacketBuffer;
            import com.example.custom.RayTraceResult;
            import com.example.custom.TileEntityType;

            public class UnrelatedExpanded {
                public Food food;
                public Effect effect;
                public PacketBuffer buf;
                public CommandSource source;
                public FontRenderer font;
                public TileEntityType beType;
                public RayTraceResult hit;
            }
            """.trimIndent() + "\n",
        )

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val unrelated = unrelatedFile.readText()
        assertTrue("import com.example.custom.Food;" in unrelated, unrelated)
        assertTrue("import com.example.custom.Effect;" in unrelated, unrelated)
        assertTrue("import com.example.custom.PacketBuffer;" in unrelated, unrelated)
        assertTrue("import com.example.custom.CommandSource;" in unrelated, unrelated)
        assertTrue("import com.example.custom.FontRenderer;" in unrelated, unrelated)
        assertTrue("import com.example.custom.TileEntityType;" in unrelated, unrelated)
        assertTrue("import com.example.custom.RayTraceResult;" in unrelated, unrelated)
        assertFalse("FoodProperties" in unrelated, unrelated)
        assertFalse("MobEffect" in unrelated, unrelated)
        assertFalse("FriendlyByteBuf" in unrelated, unrelated)
        assertFalse("CommandSourceStack" in unrelated, unrelated)
        assertFalse("BlockEntityType" in unrelated, unrelated)

        // Stale 1.16.5 imports must be explicitly flagged by FML validation,
        // and without --sdk-lock the typed API pass must withhold all rewrites rather than guessing.
        val staleDir = temp.resolve("expanded-stale").createDirectories()
        val stalePkg = staleDir.resolve("src/main/java/com/example/stale").createDirectories()
        stalePkg.resolve("Stale1165.java").writeText(
            """
            package com.example.stale;

            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.world.World;

            public class Stale1165 {}
            """.trimIndent() + "\n",
        )
        val missingSdkRes = Forge1165To1182TypedApiPass(Forge1165SdkContext(null)).analyze(staleDir)
        assertTrue(missingSdkRes.changes.isEmpty(), "Missing --sdk-lock must withhold all typed API rewrites")
        val valRes = Forge1165To1182FmlValidationPass(ctx).analyze(staleDir)
        assertTrue(valRes.errors.any { "net.minecraft.nbt.CompoundNBT" in it }, valRes.errors.toString())
        assertTrue(valRes.errors.any { "net.minecraft.world.World" in it }, valRes.errors.toString())
        assertTrue(valRes.errors.any { "net.minecraft.util.math.BlockPos" in it }, valRes.errors.toString())
        assertTrue(valRes.errors.any { "net.minecraft.util.text.ITextComponent" in it }, valRes.errors.toString())
    }

    companion object {
        // Forge1165SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f1165-expanded-contracts-sdk-").also { it.toFile().deleteOnExit() }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcJar = compileStubJar(
                dir.resolve("src-1.16.5"),
                dir.resolve("forge-1.16.5.jar"),
                mapOf(
                    "net/minecraft/block/Blocks.java" to "package net.minecraft.block; public class Blocks {}",
                    "net/minecraft/block/CropsBlock.java" to "package net.minecraft.block; public class CropsBlock {}",
                    "net/minecraft/block/FlowingFluidBlock.java" to "package net.minecraft.block; public class FlowingFluidBlock {}",
                    "net/minecraft/block/StairsBlock.java" to "package net.minecraft.block; public class StairsBlock {}",
                    "net/minecraft/block/material/Material.java" to "package net.minecraft.block.material; public class Material {}",
                    "net/minecraft/block/material/MaterialColor.java" to "package net.minecraft.block.material; public class MaterialColor {}",
                    "net/minecraft/client/gui/AbstractGui.java" to "package net.minecraft.client.gui; public abstract class AbstractGui {}",
                    "net/minecraft/client/gui/FontRenderer.java" to "package net.minecraft.client.gui; public class FontRenderer {}",
                    "net/minecraft/client/gui/screen/Screen.java" to "package net.minecraft.client.gui.screen; public abstract class Screen {}",
                    "net/minecraft/client/gui/widget/button/Button.java" to "package net.minecraft.client.gui.widget.button; public class Button {}",
                    "net/minecraft/client/renderer/BlockRendererDispatcher.java" to "package net.minecraft.client.renderer; public class BlockRendererDispatcher {}",
                    "net/minecraft/client/renderer/IRenderTypeBuffer.java" to "package net.minecraft.client.renderer; public interface IRenderTypeBuffer {}",
                    "net/minecraft/client/renderer/tileentity/TileEntityRenderer.java" to "package net.minecraft.client.renderer.tileentity; public abstract class TileEntityRenderer<T> {}",
                    "net/minecraft/command/CommandSource.java" to "package net.minecraft.command; public class CommandSource {}",
                    "net/minecraft/enchantment/Enchantment.java" to "package net.minecraft.enchantment; public abstract class Enchantment {}",
                    "net/minecraft/entity/CreatureEntity.java" to "package net.minecraft.entity; public abstract class CreatureEntity {}",
                    "net/minecraft/entity/EntitySize.java" to "package net.minecraft.entity; public class EntitySize {}",
                    "net/minecraft/entity/EntityType.java" to "package net.minecraft.entity; public class EntityType<T> {}",
                    "net/minecraft/entity/MobEntity.java" to "package net.minecraft.entity; public abstract class MobEntity {}",
                    "net/minecraft/entity/monster/MonsterEntity.java" to "package net.minecraft.entity.monster; public abstract class MonsterEntity {}",
                    "net/minecraft/entity/passive/AnimalEntity.java" to "package net.minecraft.entity.passive; public abstract class AnimalEntity {}",
                    "net/minecraft/entity/player/PlayerInventory.java" to "package net.minecraft.entity.player; public class PlayerInventory {}",
                    "net/minecraft/entity/player/ServerPlayerEntity.java" to "package net.minecraft.entity.player; public class ServerPlayerEntity {}",
                    "net/minecraft/entity/projectile/ProjectileEntity.java" to "package net.minecraft.entity.projectile; public abstract class ProjectileEntity {}",
                    "net/minecraft/fluid/Fluid.java" to "package net.minecraft.fluid; public abstract class Fluid {}",
                    "net/minecraft/fluid/FluidState.java" to "package net.minecraft.fluid; public class FluidState {}",
                    "net/minecraft/inventory/IInventory.java" to "package net.minecraft.inventory; public interface IInventory {}",
                    "net/minecraft/inventory/container/Slot.java" to "package net.minecraft.inventory.container; public class Slot {}",
                    "net/minecraft/item/BlockItem.java" to "package net.minecraft.item; public class BlockItem {}",
                    "net/minecraft/item/Food.java" to "package net.minecraft.item; public class Food {}",
                    "net/minecraft/item/IArmorMaterial.java" to "package net.minecraft.item; public interface IArmorMaterial {}",
                    "net/minecraft/item/IItemTier.java" to "package net.minecraft.item; public interface IItemTier {}",
                    "net/minecraft/item/Item.java" to "package net.minecraft.item; public class Item {}",
                    "net/minecraft/item/ItemTier.java" to "package net.minecraft.item; public enum ItemTier { IRON }",
                    "net/minecraft/item/Items.java" to "package net.minecraft.item; public class Items {}",
                    "net/minecraft/item/crafting/IRecipe.java" to "package net.minecraft.item.crafting; public interface IRecipe<C> {}",
                    "net/minecraft/item/crafting/IRecipeType.java" to "package net.minecraft.item.crafting; public interface IRecipeType<T> {}",
                    "net/minecraft/loot/LootContext.java" to "package net.minecraft.loot; public class LootContext {}",
                    "net/minecraft/network/PacketBuffer.java" to "package net.minecraft.network; public class PacketBuffer {}",
                    "net/minecraft/potion/Effect.java" to "package net.minecraft.potion; public class Effect {}",
                    "net/minecraft/potion/EffectInstance.java" to "package net.minecraft.potion; public class EffectInstance {}",
                    "net/minecraft/state/StateContainer.java" to "package net.minecraft.state; public class StateContainer<O, S> {}",
                    "net/minecraft/tileentity/TileEntityType.java" to "package net.minecraft.tileentity; public class TileEntityType<T> {}",
                    "net/minecraft/util/DamageSource.java" to "package net.minecraft.util; public class DamageSource {}",
                    "net/minecraft/util/RegistryKey.java" to "package net.minecraft.util; public class RegistryKey<T> {}",
                    "net/minecraft/util/SoundEvent.java" to "package net.minecraft.util; public class SoundEvent {}",
                    "net/minecraft/util/math/BlockRayTraceResult.java" to "package net.minecraft.util.math; public class BlockRayTraceResult {}",
                    "net/minecraft/util/math/ChunkPos.java" to "package net.minecraft.util.math; public class ChunkPos {}",
                    "net/minecraft/util/math/EntityRayTraceResult.java" to "package net.minecraft.util.math; public class EntityRayTraceResult {}",
                    "net/minecraft/util/math/RayTraceContext.java" to "package net.minecraft.util.math; public class RayTraceContext {}",
                    "net/minecraft/util/math/RayTraceResult.java" to "package net.minecraft.util.math; public abstract class RayTraceResult {}",
                    "net/minecraft/util/math/shapes/VoxelShape.java" to "package net.minecraft.util.math.shapes; public abstract class VoxelShape {}",
                    "net/minecraft/world/DimensionType.java" to "package net.minecraft.world; public class DimensionType {}",
                    "net/minecraft/world/Explosion.java" to "package net.minecraft.world; public class Explosion {}",
                    "net/minecraft/world/GameType.java" to "package net.minecraft.world; public enum GameType { SURVIVAL }",
                    "net/minecraft/world/IWorldReader.java" to "package net.minecraft.world; public interface IWorldReader {}",
                    "net/minecraft/world/IWorldWriter.java" to "package net.minecraft.world; public interface IWorldWriter {}",
                    "net/minecraft/world/biome/Biome.java" to "package net.minecraft.world.biome; public class Biome {}",
                    "net/minecraft/world/chunk/Chunk.java" to "package net.minecraft.world.chunk; public class Chunk {}",
                    "net/minecraft/world/chunk/ChunkStatus.java" to "package net.minecraft.world.chunk; public class ChunkStatus {}",
                    "net/minecraft/world/chunk/IChunk.java" to "package net.minecraft.world.chunk; public interface IChunk {}",
                    "net/minecraft/world/gen/feature/Feature.java" to "package net.minecraft.world.gen.feature; public abstract class Feature<FC> {}",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.18.2"),
                dir.resolve("forge-1.18.2.jar"),
                mapOf(
                    "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font {}",
                    "net/minecraft/client/gui/GuiComponent.java" to "package net.minecraft.client.gui; public abstract class GuiComponent {}",
                    "net/minecraft/client/gui/components/Button.java" to "package net.minecraft.client.gui.components; public class Button {}",
                    "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; public abstract class Screen {}",
                    "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
                    "net/minecraft/client/renderer/block/BlockRenderDispatcher.java" to "package net.minecraft.client.renderer.block; public class BlockRenderDispatcher {}",
                    "net/minecraft/client/renderer/blockentity/BlockEntityRenderer.java" to "package net.minecraft.client.renderer.blockentity; public interface BlockEntityRenderer<T> {}",
                    "net/minecraft/commands/CommandSourceStack.java" to "package net.minecraft.commands; public class CommandSourceStack {}",
                    "net/minecraft/network/FriendlyByteBuf.java" to "package net.minecraft.network; public class FriendlyByteBuf {}",
                    "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
                    "net/minecraft/server/level/ServerPlayer.java" to "package net.minecraft.server.level; public class ServerPlayer {}",
                    "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent {}",
                    "net/minecraft/world/Container.java" to "package net.minecraft.world; public interface Container {}",
                    "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
                    "net/minecraft/world/effect/MobEffect.java" to "package net.minecraft.world.effect; public class MobEffect {}",
                    "net/minecraft/world/effect/MobEffectInstance.java" to "package net.minecraft.world.effect; public class MobEffectInstance {}",
                    "net/minecraft/world/entity/EntityDimensions.java" to "package net.minecraft.world.entity; public class EntityDimensions {}",
                    "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
                    "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public abstract class Mob {}",
                    "net/minecraft/world/entity/PathfinderMob.java" to "package net.minecraft.world.entity; public abstract class PathfinderMob {}",
                    "net/minecraft/world/entity/animal/Animal.java" to "package net.minecraft.world.entity.animal; public abstract class Animal {}",
                    "net/minecraft/world/entity/monster/Monster.java" to "package net.minecraft.world.entity.monster; public abstract class Monster {}",
                    "net/minecraft/world/entity/player/Inventory.java" to "package net.minecraft.world.entity.player; public class Inventory {}",
                    "net/minecraft/world/entity/projectile/Projectile.java" to "package net.minecraft.world.entity.projectile; public abstract class Projectile {}",
                    "net/minecraft/world/food/FoodProperties.java" to "package net.minecraft.world.food; public class FoodProperties {}",
                    "net/minecraft/world/inventory/Slot.java" to "package net.minecraft.world.inventory; public class Slot {}",
                    "net/minecraft/world/item/ArmorMaterial.java" to "package net.minecraft.world.item; public interface ArmorMaterial {}",
                    "net/minecraft/world/item/BlockItem.java" to "package net.minecraft.world.item; public class BlockItem {}",
                    "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
                    "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items {}",
                    "net/minecraft/world/item/Tier.java" to "package net.minecraft.world.item; public interface Tier {}",
                    "net/minecraft/world/item/Tiers.java" to "package net.minecraft.world.item; public enum Tiers { IRON }",
                    "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<C> {}",
                    "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T> {}",
                    "net/minecraft/world/item/enchantment/Enchantment.java" to "package net.minecraft.world.item.enchantment; public abstract class Enchantment {}",
                    "net/minecraft/world/level/ChunkPos.java" to "package net.minecraft.world.level; public class ChunkPos {}",
                    "net/minecraft/world/level/ClipContext.java" to "package net.minecraft.world.level; public class ClipContext {}",
                    "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion {}",
                    "net/minecraft/world/level/GameType.java" to "package net.minecraft.world.level; public enum GameType { SURVIVAL }",
                    "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader {}",
                    "net/minecraft/world/level/LevelWriter.java" to "package net.minecraft.world.level; public interface LevelWriter {}",
                    "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome {}",
                    "net/minecraft/world/level/block/Blocks.java" to "package net.minecraft.world.level.block; public class Blocks {}",
                    "net/minecraft/world/level/block/CropBlock.java" to "package net.minecraft.world.level.block; public class CropBlock {}",
                    "net/minecraft/world/level/block/LiquidBlock.java" to "package net.minecraft.world.level.block; public class LiquidBlock {}",
                    "net/minecraft/world/level/block/StairBlock.java" to "package net.minecraft.world.level.block; public class StairBlock {}",
                    "net/minecraft/world/level/block/entity/BlockEntityType.java" to "package net.minecraft.world.level.block.entity; public class BlockEntityType<T> {}",
                    "net/minecraft/world/level/block/state/StateDefinition.java" to "package net.minecraft.world.level.block.state; public class StateDefinition<O, S> {}",
                    "net/minecraft/world/level/chunk/ChunkAccess.java" to "package net.minecraft.world.level.chunk; public interface ChunkAccess {}",
                    "net/minecraft/world/level/chunk/ChunkStatus.java" to "package net.minecraft.world.level.chunk; public class ChunkStatus {}",
                    "net/minecraft/world/level/chunk/LevelChunk.java" to "package net.minecraft.world.level.chunk; public class LevelChunk {}",
                    "net/minecraft/world/level/dimension/DimensionType.java" to "package net.minecraft.world.level.dimension; public class DimensionType {}",
                    "net/minecraft/world/level/levelgen/feature/Feature.java" to "package net.minecraft.world.level.levelgen.feature; public abstract class Feature<FC> {}",
                    "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public abstract class Fluid {}",
                    "net/minecraft/world/level/material/FluidState.java" to "package net.minecraft.world.level.material; public class FluidState {}",
                    "net/minecraft/world/level/material/Material.java" to "package net.minecraft.world.level.material; public class Material {}",
                    "net/minecraft/world/level/material/MaterialColor.java" to "package net.minecraft.world.level.material; public class MaterialColor {}",
                    "net/minecraft/world/level/storage/loot/LootContext.java" to "package net.minecraft.world.level.storage.loot; public class LootContext {}",
                    "net/minecraft/world/phys/BlockHitResult.java" to "package net.minecraft.world.phys; public class BlockHitResult {}",
                    "net/minecraft/world/phys/EntityHitResult.java" to "package net.minecraft.world.phys; public class EntityHitResult {}",
                    "net/minecraft/world/phys/HitResult.java" to "package net.minecraft.world.phys; public abstract class HitResult {}",
                    "net/minecraft/world/phys/shapes/VoxelShape.java" to "package net.minecraft.world.phys.shapes; public abstract class VoxelShape {}",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.16.5-to-forge-1.18.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.16.5"),
                PlatformCoordinate("forge", "1.18.2"),
            )
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            requireNotNull(SdkPair.resolve(lock, ctx))
        }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = ToolProvider.getSystemJavaCompiler()
            val fm = javac.getStandardFileManager(null, null, null)
            val ok = javac.getTask(
                null,
                fm,
                null,
                listOf("-d", classesDir.toString()),
                null,
                fm.getJavaFileObjectsFromPaths(javaFiles),
            ).call()
            fm.close()
            assertTrue(ok, "Synthetic Forge 1.16.5/1.18.2 SDK stub compilation failed for $outJar")
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }

        private fun sha256(path: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                .joinToString("") { "%02x".format(it) }
    }
}

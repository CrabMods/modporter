package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Generic 1.12.2 -> 1.16.5 zero-reflection compatibility bridges for legacy Forge model APIs
 * (`IModel`, `ICustomModelLoader`, `ModelLoaderRegistry`, `TRSRTransformation`, `IModelState`,
 * `PerspectiveMapWrapper`, `ModelStateComposition`), unlisted blockstate interfaces
 * (`IUnlistedProperty`, `IExtendedBlockState`), and legacy fluid tank/registry helpers
 * (`IFluidTankProperties`, `FluidRegistry`, `IFluidHandler` FluidAction).
 */
internal object Forge1122LegacyModelAndFluidRewriter {

    data class Collected(
        val needsModelBridge: Boolean,
        val customSpriteMap: Boolean = false,
        val imageLayers: Boolean = false,
        val indexedIcons: Boolean = false,
        val effectSprites: Map<String, String> = emptyMap(),
        val needsUnlistedStateBridge: Boolean,
        val needsFluidBridge: Boolean,
        val needsRegistryBridge: Boolean = false,
        val needsWorldRecipeBridge: Boolean = false,
        val hasLwjglBridge: Boolean = false,
        val hasCustomMaterials: Boolean = false,
        val needsProfilerBridge: Boolean = false,
        val fluidTankFqns: Set<String> = emptySet(),
        val fluidHandlerFqns: Set<String> = emptySet(),
        val bakedModelFqns: Set<String> = emptySet(),
        val extensibleEnumRequests: Map<String, Set<Int>> = emptyMap(),
        val mapDataFqns: Set<String> = emptySet(),
    )

    private val modelBridgeTypes = mapOf(
        "net.minecraftforge.client.model.IModel" to "ModporterLegacyModels.IModel",
        "net.minecraftforge.client.model.ICustomModelLoader" to "ModporterLegacyModels.ICustomModelLoader",
        "net.minecraftforge.client.model.ModelLoaderRegistry" to "ModporterLegacyModels.ModelLoaderRegistry",
        "net.minecraftforge.client.model.ModelLoaderRegistry.LoaderException" to "ModporterLegacyModels.ModelLoaderRegistry.LoaderException",
        "net.minecraft.client.model.ModelChest" to "ModporterLegacyModels.ModelChest",
        "net.minecraft.client.model.ModelLargeChest" to "ModporterLegacyModels.ModelLargeChest",
        "net.minecraft.client.model.ModelSign" to "ModporterLegacyModels.ModelSign",
        "net.minecraft.client.renderer.texture.LayeredTexture" to "ModporterLegacyModels.LayeredTexture",
        "net.minecraftforge.client.model.PerspectiveMapWrapper" to "ModporterLegacyModels.PerspectiveMapWrapper",
        "net.minecraftforge.client.model.ModelStateComposition" to "ModporterLegacyModels.ModelStateComposition",
        "net.minecraftforge.client.model.pipeline.UnpackedBakedQuad" to "ModporterLegacyModels.UnpackedBakedQuad",
        "net.minecraftforge.common.model.IModelState" to "ModporterLegacyModels.IModelState",
        "net.minecraftforge.common.model.IModelPart" to "ModporterLegacyModels.IModelPart",
        "net.minecraftforge.common.model.TRSRTransformation" to "ModporterLegacyModels.TRSRTransformation",
        "net.minecraftforge.common.model.animation.CapabilityAnimation" to "ModporterLegacyModels.CapabilityAnimation",
        "net.minecraftforge.common.model.animation.IClip" to "ModporterLegacyModels.IClip",
        "net.minecraftforge.common.model.animation.IAnimationStateMachine" to "ModporterLegacyModels.IAnimationStateMachine",
        "net.minecraftforge.common.model.animation.IJoint" to "ModporterLegacyModels.IJoint",
        "net.minecraftforge.common.model.animation.Clips" to "ModporterLegacyModels.Clips",
        "net.minecraftforge.common.animation.ITimeValue" to "ModporterLegacyModels.ITimeValue",
        "net.minecraftforge.common.animation.Event" to "ModporterLegacyModels.Event",
        "net.minecraftforge.common.model.animation.VariableValue" to "ModporterLegacyModels.VariableValue",
        "net.minecraftforge.client.model.animation.FastTESR" to "ModporterLegacyModels.FastTESR",
        "net.minecraftforge.client.model.animation.Animation" to "ModporterLegacyModels.Animation",
        "net.minecraftforge.client.model.ItemLayerModel" to "ModporterLegacyModels.ItemLayerModel",
        "net.minecraftforge.client.model.ModelDynBucket" to "ModporterLegacyModels.ModelDynBucket",
        "net.minecraft.client.renderer.block.statemap.IStateMapper" to "ModporterLegacyModels.IStateMapper",
        "net.minecraft.client.renderer.block.statemap.StateMapperBase" to "ModporterLegacyModels.StateMapperBase",
        "net.minecraft.client.renderer.block.statemap.StateMap" to "ModporterLegacyModels.StateMap",
        "net.minecraft.client.renderer.ItemMeshDefinition" to "ModporterLegacyModels.ItemMeshDefinition",
        "net.minecraftforge.client.model.SimpleModelFontRenderer" to "ModporterLegacyModels.SimpleModelFontRenderer",
        "net.minecraft.client.resources.data.IMetadataSection" to "ModporterLegacyModels.IMetadataSection",
        "net.minecraft.client.resources.data.BaseMetadataSectionSerializer" to "ModporterLegacyModels.BaseMetadataSectionSerializer",
        "net.minecraft.client.resources.data.MetadataSerializer" to "ModporterLegacyModels.MetadataSerializer",
        "net.minecraft.client.renderer.IImageBuffer" to "ModporterLegacyModels.IImageBuffer",
        "net.minecraft.client.renderer.ThreadDownloadImageData" to "ModporterLegacyModels.ThreadDownloadImageData",
        "net.minecraft.client.renderer.entity.layers.LayerBipedArmor" to "ModporterLegacyModels.LayerBipedArmor",
        "net.minecraft.client.renderer.entity.layers.LayerArmorBase" to "ModporterLegacyModels.LayerArmorBase",
        "net.minecraft.client.renderer.entity.layers.LayerHeldItem" to "ModporterLegacyModels.LayerHeldItem",
        "net.minecraft.client.renderer.entity.RenderDragon" to "ModporterLegacyModels.RenderDragon",
        "net.minecraft.client.model.PositionTextureVertex" to "ModporterLegacyModels.PositionTextureVertex",
        "net.minecraft.client.model.TexturedQuad" to "ModporterLegacyModels.TexturedQuad",
        "net.minecraft.client.model.TextureOffset" to "ModporterLegacyModels.TextureOffset",
    )

    private val registryBridgeTypes = mapOf(
        "net.minecraft.util.registry.RegistryNamespaced" to "ModporterLegacyRegistries.RegistryNamespaced",
        "net.minecraft.util.registry.IRegistry" to "ModporterLegacyRegistries.IRegistry",
    )

    private val worldRecipeBridgeTypes = mapOf(
        "net.minecraftforge.common.crafting.JsonContext" to "ModporterLegacyWorldCompat.JsonContext",
        "net.minecraftforge.common.crafting.IConditionFactory" to "ModporterLegacyWorldCompat.IConditionFactory",
        "net.minecraftforge.common.crafting.IRecipeFactory" to "ModporterLegacyWorldCompat.IRecipeFactory",
        "net.minecraft.item.crafting.CraftingManager" to "ModporterLegacyWorldCompat.CraftingManager",
        "net.minecraft.world.WorldType" to "ModporterLegacyWorldCompat.WorldType",
        "net.minecraft.world.gen.IChunkGenerator" to "ModporterLegacyWorldCompat.IChunkGenerator",
        "net.minecraft.world.gen.ChunkGeneratorOverworld" to "ModporterLegacyWorldCompat.ChunkGeneratorOverworld",
        "net.minecraft.world.gen.ChunkGeneratorFlat" to "ModporterLegacyWorldCompat.ChunkGeneratorFlat",
        "net.minecraft.world.gen.ChunkGeneratorHell" to "ModporterLegacyWorldCompat.ChunkGeneratorHell",
        "net.minecraft.world.gen.ChunkGeneratorEnd" to "ModporterLegacyWorldCompat.ChunkGeneratorEnd",
        "net.minecraft.world.gen.ChunkProviderServer" to "ModporterLegacyWorldCompat.ChunkProviderServer",
        "net.minecraft.world.gen.structure.MapGenStructure" to "ModporterLegacyWorldCompat.MapGenStructure",
        "net.minecraft.entity.EntityTracker" to "ModporterLegacyWorldCompat.EntityTracker",
        "net.minecraft.server.management.PlayerChunkMapEntry" to "ModporterLegacyWorldCompat.PlayerChunkMapEntry",
        "net.minecraft.util.math.Cartesian" to "ModporterLegacyWorldCompat.Cartesian",
        "net.minecraftforge.fml.relauncher.ReflectionHelper" to "ModporterLegacyWorldCompat.ReflectionHelper",
        "net.minecraft.stats.StatBase" to "ModporterLegacyWorldCompat.StatBase",
        "net.minecraft.stats.StatBasic" to "ModporterLegacyWorldCompat.StatBasic",
        "net.minecraftforge.fml.common.event.FMLInterModComms" to "ModporterLegacyWorldCompat.FMLInterModComms",
        "net.minecraftforge.fml.common.event.FMLInterModComms.IMCEvent" to "ModporterLegacyWorldCompat.FMLInterModComms.IMCEvent",
        "net.minecraftforge.fml.common.event.FMLInterModComms.IMCMessage" to "ModporterLegacyWorldCompat.FMLInterModComms.IMCMessage",
        "net.minecraft.village.Village" to "ModporterLegacyWorldCompat.Village",
        "net.minecraftforge.fml.common.registry.VillagerRegistry" to "ModporterLegacyWorldCompat.VillagerRegistry",
        "net.minecraftforge.fml.common.registry.VillagerRegistry.VillagerProfession" to "ModporterLegacyWorldCompat.VillagerRegistry.VillagerProfession",
        "net.minecraftforge.fml.common.registry.VillagerRegistry.VillagerCareer" to "ModporterLegacyWorldCompat.VillagerRegistry.VillagerCareer",
        "net.minecraft.entity.passive.EntityVillager.EmeraldForItems" to "ModporterLegacyWorldCompat.VillagerRegistry.EmeraldForItems",
        "net.minecraft.entity.passive.EntityVillager.ListItemForEmeralds" to "ModporterLegacyWorldCompat.VillagerRegistry.ListItemForEmeralds",
        "net.minecraft.entity.passive.EntityVillager.PriceInfo" to "ModporterLegacyWorldCompat.VillagerRegistry.PriceInfo",
        "net.minecraft.entity.EntityList.EntityEggInfo" to "ModporterLegacyWorldCompat.EntityEggInfo",
        "net.minecraftforge.oredict.OreDictionary" to "ModporterLegacyWorldCompat.OreDictionary",
        "net.minecraft.item.crafting.ShapelessRecipes" to "ModporterLegacyWorldCompat.ShapelessRecipes",
        "net.minecraft.item.crafting.ShapedRecipes" to "ModporterLegacyWorldCompat.ShapedRecipes",
        "net.minecraftforge.oredict.ShapedOreRecipe" to "ModporterLegacyWorldCompat.ShapedOreRecipe",
        "net.minecraftforge.oredict.ShapelessOreRecipe" to "ModporterLegacyWorldCompat.ShapelessOreRecipe",
        "net.minecraftforge.common.crafting.CraftingHelper.ShapedPrimer" to "ModporterLegacyWorldCompat.ShapedPrimer",
        "net.minecraft.tileentity.TileEntityNote" to "ModporterLegacyWorldCompat.TileEntityNote",
        "net.minecraft.world.chunk.storage.ExtendedBlockStorage" to "ModporterLegacyWorldCompat.ExtendedBlockStorage",
        "net.minecraft.block.BlockColored" to "ModporterLegacyWorldCompat.BlockColored",
        "net.minecraft.item.ItemCloth" to "ModporterLegacyWorldCompat.ItemCloth",
        "net.minecraft.entity.IEntityMultiPart" to "ModporterLegacyWorldCompat.IEntityMultiPart",
        "net.minecraft.entity.MultiPartEntityPart" to "ModporterLegacyWorldCompat.MultiPartEntityPart",
        "net.minecraftforge.fml.common.IWorldGenerator" to "ModporterLegacyWorldCompat.IWorldGenerator",
        "net.minecraft.world.gen.layer.IntCache" to "ModporterLegacyWorldCompat.IntCache",
        "net.minecraft.world.storage.SaveHandlerMP" to "ModporterLegacyWorldCompat.SaveHandlerMP",
        "net.minecraft.block.BlockTorch" to "ModporterLegacyWorldCompat.BlockTorch",
        "net.minecraft.world.storage.loot.functions.SetMetadata" to "ModporterLegacyWorldCompat.SetMetadata",
        "net.minecraft.server.management.PlayerChunkMap" to "ModporterLegacyWorldCompat.PlayerChunkMap",
        "net.minecraft.world.Teleporter.PortalPosition" to "ModporterLegacyWorldCompat.PortalPosition",
        "net.minecraft.util.math.BlockPos.PooledMutableBlockPos" to "ModporterLegacyWorldCompat.PooledMutableBlockPos",
        "net.minecraft.world.storage.MapStorage" to "ModporterLegacyWorldCompat.MapStorage",
        "net.minecraft.world.gen.MapGenCavesHell" to "ModporterLegacyWorldCompat.MapGenCaves",
        "net.minecraft.block.BlockSand.EnumType" to "ModporterLegacyWorldCompat.BlockSand.EnumType",
        "net.minecraft.block.SandBlock.EnumType" to "ModporterLegacyWorldCompat.BlockSand.EnumType",
        "net.minecraft.world.biome.BiomeProvider" to "ModporterLegacyWorldCompat.BiomeProvider",
        "net.minecraft.world.biome.BiomeProviderSingle" to "ModporterLegacyWorldCompat.BiomeProviderSingle",
        "net.minecraft.world.gen.ChunkGeneratorDebug" to "ModporterLegacyWorldCompat.ChunkGeneratorDebug",
        "net.minecraft.world.gen.ChunkGeneratorSettings" to "ModporterLegacyWorldCompat.ChunkGeneratorSettings",
        "net.minecraft.world.gen.structure.MapGenMineshaft" to "ModporterLegacyWorldCompat.MapGenMineshaft",
        "net.minecraft.world.gen.structure.MapGenNetherBridge" to "ModporterLegacyWorldCompat.MapGenNetherBridge",
        "net.minecraft.world.gen.structure.MapGenStronghold" to "ModporterLegacyWorldCompat.MapGenStronghold",
        "net.minecraft.world.gen.structure.MapGenVillage" to "ModporterLegacyWorldCompat.MapGenVillage",
        "net.minecraft.world.gen.structure.StructureVillagePieces" to "ModporterLegacyWorldCompat.StructureVillagePieces",
        "net.minecraft.world.gen.structure.StructureVillagePieces.Village" to "ModporterLegacyWorldCompat.StructureVillagePieces.Village",
        "net.minecraft.world.gen.structure.StructureVillagePieces.Start" to "ModporterLegacyWorldCompat.StructureVillagePieces.Start",
        "net.minecraft.world.gen.structure.StructureVillagePieces.PieceWeight" to "ModporterLegacyWorldCompat.StructureVillagePieces.PieceWeight",
        "net.minecraftforge.fml.common.registry.VillagerRegistry.IVillageCreationHandler" to "ModporterLegacyWorldCompat.IVillageCreationHandler",
        "net.minecraft.entity.IEntityOwnable" to "ModporterLegacyWorldCompat.IEntityOwnable",
        "net.minecraft.entity.IProjectile" to "ModporterLegacyWorldCompat.IProjectile",
        "net.minecraft.world.ChunkCache" to "ModporterLegacyWorldCompat.ChunkCache",
        "net.minecraft.world.WorldProvider" to "ModporterLegacyWorldCompat.WorldProvider",
        "net.minecraft.world.WorldProviderHell" to "ModporterLegacyWorldCompat.WorldProviderHell",
        "net.minecraft.world.WorldProviderSurface" to "ModporterLegacyWorldCompat.WorldProvider",
        "net.minecraft.world.WorldProviderEnd" to "ModporterLegacyWorldCompat.WorldProvider",
        "net.minecraft.world.WorldSettings" to "ModporterLegacyWorldCompat.WorldSettings",
        "net.minecraft.world.chunk.storage.AnvilChunkLoader" to "ModporterLegacyWorldCompat.AnvilChunkLoader",
        "net.minecraftforge.common.ForgeModContainer" to "ModporterLegacyWorldCompat.ForgeModContainer",
        "net.minecraftforge.oredict.DyeUtils" to "ModporterLegacyWorldCompat.DyeUtils",
        "net.minecraft.item.crafting.FurnaceRecipes" to "ModporterLegacyWorldCompat.FurnaceRecipes",
        "net.minecraft.block.BlockPlanks" to "ModporterLegacyWorldCompat.BlockPlanks",
        "net.minecraft.block.BlockPlanks.EnumType" to "ModporterLegacyWorldCompat.BlockPlanks.EnumType",
        "net.minecraft.block.BlockWoodSlab" to "ModporterLegacyWorldCompat.BlockWoodSlab",
        "net.minecraft.block.BlockStoneSlab" to "ModporterLegacyWorldCompat.BlockStoneSlab",
        "net.minecraft.block.BlockStoneSlab.EnumType" to "ModporterLegacyWorldCompat.BlockStoneSlab.EnumType",
        "net.minecraft.block.BlockDirt" to "ModporterLegacyWorldCompat.BlockDirt",
        "net.minecraft.block.BlockDirt.DirtType" to "ModporterLegacyWorldCompat.BlockDirt.DirtType",
        "net.minecraft.block.BlockStone" to "ModporterLegacyWorldCompat.BlockStone",
        "net.minecraft.block.BlockStone.EnumType" to "ModporterLegacyWorldCompat.BlockStone.EnumType",
        "net.minecraft.block.BlockStoneBrick" to "ModporterLegacyWorldCompat.BlockStoneBrick",
        "net.minecraft.block.BlockStoneBrick.EnumType" to "ModporterLegacyWorldCompat.BlockStoneBrick.EnumType",
        "net.minecraft.item.ItemSlab" to "ModporterLegacyWorldCompat.ItemSlab",
        "net.minecraft.block.BlockSapling" to "ModporterLegacyWorldCompat.BlockSapling",
        "net.minecraft.world.biome.Biome.BiomeProperties" to "ModporterLegacyWorldCompat.BiomeProperties",
        "net.minecraft.world.biome.BiomeProperties" to "ModporterLegacyWorldCompat.BiomeProperties",
        "net.minecraft.world.biome.BiomeCache" to "ModporterLegacyWorldCompat.BiomeCache",
        "net.minecraft.world.biome.BiomeDecorator" to "ModporterLegacyWorldCompat.BiomeDecorator",
        "net.minecraft.world.biome.Biome.TempCategory" to "ModporterLegacyWorldCompat.BiomeTempCategory",
        "net.minecraft.block.BlockFlower.EnumFlowerType" to "ModporterLegacyWorldCompat.EnumFlowerType",
        "net.minecraft.block.FlowerBlock.EnumFlowerType" to "ModporterLegacyWorldCompat.EnumFlowerType",
        "net.minecraft.world.storage.DerivedWorldInfo" to "ModporterLegacyWorldCompat.DerivedWorldInfo",
        "net.minecraft.world.storage.SaveDataMemoryStorage" to "ModporterLegacyWorldCompat.SaveDataMemoryStorage",
        "net.minecraft.world.gen.feature.WorldGenDungeons" to "ModporterLegacyWorldCompat.WorldGenDungeons",
        "net.minecraft.entity.passive.EntityVillager.ITradeList" to "ModporterLegacyWorldCompat.ITradeList",
        "net.minecraft.entity.merchant.villager.VillagerEntity.ITradeList" to "ModporterLegacyWorldCompat.ITradeList",
        "net.minecraft.client.renderer.BannerTextures" to "ModporterLegacyModels.BannerTextures",
        "net.minecraftforge.oredict.OreDictionary.OreRegisterEvent" to "ModporterLegacyWorldCompat.OreDictionary.OreRegisterEvent",
        "net.minecraft.client.gui.GuiOptionButton" to "net.minecraft.client.gui.widget.button.Button",
        "net.minecraft.world.gen.feature.WorldGenerator" to "ModporterLegacyWorldCompat.WorldGenerator",
        "net.minecraft.world.gen.feature.WorldGenAbstractTree" to "ModporterLegacyWorldCompat.WorldGenAbstractTree",
        "net.minecraft.world.gen.feature.WorldGenTrees" to "ModporterLegacyWorldCompat.WorldGenTrees",
        "net.minecraft.world.gen.feature.WorldGenMinable" to "ModporterLegacyWorldCompat.WorldGenMinable",
        "net.minecraft.world.gen.feature.WorldGenBush" to "ModporterLegacyWorldCompat.WorldGenBush",
        "net.minecraft.world.gen.feature.WorldGenLakes" to "ModporterLegacyWorldCompat.WorldGenLakes",
        "net.minecraft.world.gen.feature.WorldGenLiquids" to "ModporterLegacyWorldCompat.WorldGenLiquids",
        "net.minecraft.world.gen.NoiseGeneratorOctaves" to "ModporterLegacyWorldCompat.NoiseGeneratorOctaves",
        "net.minecraft.world.gen.layer.GenLayer" to "ModporterLegacyWorldCompat.GenLayer",
        "net.minecraft.world.gen.layer.GenLayerZoom" to "ModporterLegacyWorldCompat.GenLayerZoom",
        "net.minecraft.world.gen.structure.MapGenStructureData" to "ModporterLegacyWorldCompat.MapGenStructureData",
        "net.minecraft.world.gen.structure.template.ITemplateProcessor" to "ModporterLegacyWorldCompat.ITemplateProcessor",
        "net.minecraft.world.gen.layer.GenLayerFuzzyZoom" to "ModporterLegacyWorldCompat.GenLayerFuzzyZoom",
        "net.minecraft.world.gen.layer.GenLayerVoronoiZoom" to "ModporterLegacyWorldCompat.GenLayerVoronoiZoom",
        "net.minecraft.world.gen.layer.GenLayerSmooth" to "ModporterLegacyWorldCompat.GenLayerSmooth",
        "net.minecraft.world.gen.layer.GenLayerRiverInit" to "ModporterLegacyWorldCompat.GenLayerRiverInit",
        "net.minecraft.world.gen.layer.GenLayerRiver" to "ModporterLegacyWorldCompat.GenLayerRiver",
        "net.minecraft.world.gen.layer.GenLayerRiverMix" to "ModporterLegacyWorldCompat.GenLayerRiverMix",
        "net.minecraft.world.gen.layer.GenLayerIsland" to "ModporterLegacyWorldCompat.GenLayerIsland",
        "net.minecraft.world.gen.layer.GenLayerAddIsland" to "ModporterLegacyWorldCompat.GenLayerAddIsland",
        "net.minecraft.world.gen.layer.GenLayerRemoveTooMuchOcean" to "ModporterLegacyWorldCompat.GenLayerRemoveTooMuchOcean",
        "net.minecraft.world.gen.layer.GenLayerAddMushroomIsland" to "ModporterLegacyWorldCompat.GenLayerAddMushroomIsland",
        "net.minecraft.world.gen.layer.GenLayerAddSnow" to "ModporterLegacyWorldCompat.GenLayerAddSnow",
        "net.minecraft.world.gen.layer.GenLayerShore" to "ModporterLegacyWorldCompat.GenLayerShore",
        "net.minecraft.world.gen.layer.GenLayerDeepOcean" to "ModporterLegacyWorldCompat.GenLayerDeepOcean",
        "net.minecraft.world.gen.MapGenBase" to "ModporterLegacyWorldCompat.MapGenBase",
        "net.minecraft.world.gen.MapGenCaves" to "ModporterLegacyWorldCompat.MapGenCaves",
        "net.minecraft.world.gen.MapGenRavine" to "ModporterLegacyWorldCompat.MapGenRavine",
        "net.minecraft.world.gen.structure.MapGenStructureIO" to "ModporterLegacyWorldCompat.MapGenStructureIO",
        "net.minecraft.world.gen.structure.StructureComponent" to "ModporterLegacyWorldCompat.StructureComponent",
        "net.minecraft.world.gen.structure.StructureStart" to "ModporterLegacyWorldCompat.StructureStart",
        "net.minecraftforge.event.terraingen.TerrainGen" to "ModporterLegacyWorldCompat.TerrainGen",
        "net.minecraftforge.event.terraingen.InitMapGenEvent" to "ModporterLegacyWorldCompat.InitMapGenEvent",
        "net.minecraftforge.event.terraingen.ChunkGeneratorEvent" to "ModporterLegacyWorldCompat.ChunkGeneratorEvent",
        "net.minecraftforge.event.terraingen.OreGenEvent" to "ModporterLegacyWorldCompat.OreGenEvent",
        "net.minecraftforge.event.terraingen.PopulateChunkEvent" to "ModporterLegacyWorldCompat.PopulateChunkEvent",
        "net.minecraftforge.event.terraingen.DecorateBiomeEvent" to "ModporterLegacyWorldCompat.DecorateBiomeEvent",
        "net.minecraftforge.event.terraingen.BiomeEvent" to "ModporterLegacyWorldCompat.BiomeEvent",
        "net.minecraftforge.event.terraingen.BiomeEvent.GetVillageBlockID" to "ModporterLegacyWorldCompat.BiomeEvent.GetVillageBlockID",
        "net.minecraftforge.common.ForgeChunkManager" to "ModporterLegacyWorldCompat.ForgeChunkManager",
        "net.minecraftforge.common.ForgeChunkManager.Ticket" to "ModporterLegacyWorldCompat.ForgeChunkManager.Ticket",
        "net.minecraftforge.common.ForgeChunkManager.Type" to "ModporterLegacyWorldCompat.ForgeChunkManager.Type",
        "net.minecraftforge.common.ForgeChunkManager.LoadingCallback" to "ModporterLegacyWorldCompat.ForgeChunkManager.LoadingCallback",
        "net.minecraftforge.common.ForgeChunkManager.OrderedLoadingCallback" to "ModporterLegacyWorldCompat.ForgeChunkManager.OrderedLoadingCallback",
        "net.minecraftforge.common.ForgeChunkManager.PlayerOrderedLoadingCallback" to "ModporterLegacyWorldCompat.ForgeChunkManager.PlayerOrderedLoadingCallback",
        "net.minecraftforge.fml.common.FMLLog" to "ModporterLegacyWorldCompat.FMLLog",
        "net.minecraft.world.storage.loot.ILootContainer" to "ModporterLegacyWorldCompat.ILootContainer",
        "net.minecraft.world.storage.loot.properties.EntityProperty" to "ModporterLegacyWorldCompat.EntityProperty",
        "net.minecraft.world.storage.loot.properties.EntityPropertyManager" to "ModporterLegacyWorldCompat.EntityPropertyManager",
        "net.minecraft.world.storage.loot.conditions.LootConditionManager" to "ModporterLegacyWorldCompat.LegacyLootConditionManager",
        "net.minecraft.world.storage.loot.functions.LootFunctionManager" to "ModporterLegacyWorldCompat.LegacyLootFunctionManager",
        "net.minecraft.world.storage.ISaveHandler" to "ModporterLegacyWorldCompat.ISaveHandler",
        "net.minecraft.world.storage.IPlayerFileData" to "ModporterLegacyWorldCompat.IPlayerFileData",
        "net.minecraft.world.chunk.storage.IChunkLoader" to "ModporterLegacyWorldCompat.IChunkLoader",
        "net.minecraft.world.storage.IThreadedFileIO" to "ModporterLegacyWorldCompat.IThreadedFileIO",
        "net.minecraft.world.storage.ThreadedFileIOBase" to "ModporterLegacyWorldCompat.ThreadedFileIOBase",
        "net.minecraft.world.MinecraftException" to "ModporterLegacyWorldCompat.MinecraftException",
        "net.minecraftforge.fml.common.registry.IThrowableEntity" to "ModporterLegacyWorldCompat.IThrowableEntity",
        "net.minecraft.world.IWorldEventListener" to "ModporterLegacyWorldCompat.IWorldEventListener",
        "net.minecraftforge.event.terraingen.InitNoiseGensEvent" to "ModporterLegacyWorldCompat.InitNoiseGensEvent",
        "net.minecraftforge.event.terraingen.InitNoiseGensEvent.Context" to "ModporterLegacyWorldCompat.InitNoiseGensEvent.Context",
        "net.minecraftforge.event.world.BlockEvent.HarvestDropsEvent" to "ModporterLegacyWorldCompat.HarvestDropsEvent",
        "net.minecraftforge.client.event.PlayerSPPushOutOfBlocksEvent" to "ModporterLegacyWorldCompat.PlayerSPPushOutOfBlocksEvent",
        "net.minecraftforge.event.world.GetCollisionBoxesEvent" to "ModporterLegacyWorldCompat.GetCollisionBoxesEvent",
        "net.minecraftforge.event.GameRuleChangeEvent" to "ModporterLegacyWorldCompat.GameRuleChangeEvent",
        "net.minecraftforge.common.crafting.IIngredientFactory" to "ModporterLegacyWorldCompat.IIngredientFactory",
        "net.minecraft.realms.RealmsBridge" to "ModporterLegacyWorldCompat.RealmsBridge",
        "net.minecraft.tileentity.TileEntityFlowerPot" to "ModporterLegacyWorldCompat.TileEntityFlowerPot",
    )

    private val structBoundsBridgeType =
        "net.minecraft.world.gen.structure.StructureBoundingBox" to "ModporterLegacyWorldCompat.StructureBoundingBox"

    private val unlistedStateBridgeTypes = mapOf(
        "net.minecraftforge.common.property.IUnlistedProperty" to "ModporterLegacyBlockState.IUnlistedProperty",
        "net.minecraftforge.common.property.IExtendedBlockState" to "ModporterLegacyBlockState.IExtendedBlockState",
        "net.minecraftforge.common.property.ExtendedBlockState" to "ModporterLegacyBlockState.ExtendedBlockState",
        "net.minecraftforge.common.property.Properties" to "ModporterLegacyBlockState.Properties",
    )

    private val fluidBridgeTypes = mapOf(
        "net.minecraftforge.fluids.capability.IFluidTankProperties" to "ModporterLegacyFluids.IFluidTankProperties",
        "net.minecraftforge.fluids.capability.FluidTankProperties" to "ModporterLegacyFluids.FluidTankProperties",
        "net.minecraftforge.fluids.capability.FluidTankPropertiesWrapper" to "ModporterLegacyFluids.FluidTankPropertiesWrapper",
        "net.minecraftforge.fluids.FluidTankInfo" to "ModporterLegacyFluids.FluidTankInfo",
        "net.minecraftforge.fluids.FluidRegistry" to "ModporterLegacyFluids.FluidRegistry",
        "net.minecraftforge.fluids.BlockFluidClassic" to "ModporterLegacyFluids.BlockFluidClassic",
        "net.minecraftforge.fluids.BlockFluidBase" to "ModporterLegacyFluids.BlockFluidClassic",
        "net.minecraftforge.fluids.BlockFluidFinite" to "ModporterLegacyFluids.BlockFluidClassic",
        "net.minecraftforge.fluids.UniversalBucket" to "ModporterLegacyFluids.UniversalBucket",
    )

    private fun classFqn(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration): String {
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val parts = mutableListOf(cls.nameAsString)
        var cur: com.github.javaparser.ast.Node? = cls.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) parts.add(0, cur.nameAsString)
            cur = cur.parentNode.orElse(null)
        }
        val nested = parts.joinToString(".")
        return if (pkg.isEmpty()) nested else "$pkg.$nested"
    }

    private fun resolveTypeCandidates(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration, t: ClassOrInterfaceType): List<String> {
        val out = linkedSetOf<String>()
        out += Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, t)
        val raw = t.nameWithScope
        out += raw
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        var cur: com.github.javaparser.ast.Node? = cls.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                val encFqn = classFqn(cu, cur)
                out += "$encFqn.$raw"
            }
            cur = cur.parentNode.orElse(null)
        }
        if (pkg.isNotEmpty() && '.' !in raw) {
            out += "$pkg.$raw"
        }
        return out.toList()
    }

    fun scanProject(units: List<Pair<Path, CompilationUnit>>, sdkContext: Forge1122SdkContext? = null): Collected {
        var needsModel = false
        var needsState = false
        var needsFluid = false
        var needsReg = false
        var needsWorldRecipe = false
        var hasLwjgl = false
        var hasCustomMaterials = false

        val clsParents = LinkedHashMap<String, List<String>>()
        val clsInterfaces = LinkedHashMap<String, List<String>>()
        val simpleToFqns = LinkedHashMap<String, MutableList<String>>()
        val extensibleEnumRequests = LinkedHashMap<String, MutableSet<Int>>()
        for ((_, cu) in units) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = classFqn(cu, cls)
                simpleToFqns.getOrPut(cls.nameAsString) { mutableListOf() }.add(fqn)
                clsParents[fqn] = cls.extendedTypes.flatMap { resolveTypeCandidates(cu, cls, it) }
                clsInterfaces[fqn] = cls.implementedTypes.flatMap { resolveTypeCandidates(cu, cls, it) }
                if (cls.extendedTypes.any { it.nameAsString == "FontRenderer" || it.nameWithScope == "net.minecraft.client.gui.FontRenderer" } &&
                    (cls.methods.any { it.nameAsString == "renderUnicodeChar" } ||
                        cls.constructors.any { c -> c.body.statements.firstOrNull()?.let { it as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt }?.let { !it.isThis && it.arguments.size == 4 } == true })
                ) {
                    needsModel = true
                }
            }
            for (en in cu.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)) {
                val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val enFqn = if (pkgName.isEmpty()) en.nameAsString else "$pkgName.${en.nameAsString}"
                simpleToFqns.getOrPut(en.nameAsString) { mutableListOf() }.add(enFqn)
            }
        }
        val uniqueSimpleToFqn = simpleToFqns.filterValues { it.size == 1 }.mapValues { it.value.first() }
        fun expandWithUniqueSimple(candidates: List<String>): List<String> = candidates.flatMap { cand ->
            val simple = cand.substringAfterLast('.')
            listOfNotNull(cand, uniqueSimpleToFqn[simple])
        }

        val fluidTankFqns = linkedSetOf(
            "net.minecraftforge.fluids.FluidTank",
            "net.minecraftforge.fluids.capability.templates.FluidTank",
            "FluidTank",
        )
        val fluidHandlerFqns = linkedSetOf(
            "net.minecraftforge.fluids.capability.IFluidHandler",
            "net.minecraftforge.fluids.capability.IFluidHandlerItem",
            "IFluidHandler",
            "IFluidHandlerItem",
        )
        val bakedModelFqns = linkedSetOf(
            "net.minecraft.client.renderer.block.model.IBakedModel",
            "net.minecraft.client.renderer.model.IBakedModel",
            "IBakedModel",
        )

        var progressed = true
        while (progressed) {
            progressed = false
            for (fqn in clsParents.keys) {
                val exts = expandWithUniqueSimple(clsParents[fqn].orEmpty())
                val impls = expandWithUniqueSimple(clsInterfaces[fqn].orEmpty())
                if (fqn !in fluidTankFqns && exts.any {
                        it in fluidTankFqns ||
                            sdkContext?.sourceIndex?.isSubtype(it, "net.minecraftforge.fluids.FluidTank") == true ||
                            sdkContext?.targetIndex?.isSubtype(it, "net.minecraftforge.fluids.FluidTank") == true
                    }
                ) {
                    fluidTankFqns += fqn
                    progressed = true
                }
                if (fqn !in fluidHandlerFqns && (exts.any {
                        it in fluidHandlerFqns ||
                            sdkContext?.sourceIndex?.isSubtype(it, "net.minecraftforge.fluids.capability.IFluidHandler") == true ||
                            sdkContext?.targetIndex?.isSubtype(it, "net.minecraftforge.fluids.capability.IFluidHandler") == true
                    } || impls.any {
                        it in fluidHandlerFqns ||
                            sdkContext?.sourceIndex?.isSubtype(it, "net.minecraftforge.fluids.capability.IFluidHandler") == true ||
                            sdkContext?.targetIndex?.isSubtype(it, "net.minecraftforge.fluids.capability.IFluidHandler") == true
                    })
                ) {
                    fluidHandlerFqns += fqn
                    progressed = true
                }
                if (fqn !in bakedModelFqns && (exts.any {
                        it in bakedModelFqns ||
                            sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.renderer.block.model.IBakedModel") == true ||
                            sdkContext?.targetIndex?.isSubtype(it, "net.minecraft.client.renderer.block.model.IBakedModel") == true
                    } || impls.any {
                        it in bakedModelFqns ||
                            sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.renderer.block.model.IBakedModel") == true ||
                            sdkContext?.targetIndex?.isSubtype(it, "net.minecraft.client.renderer.block.model.IBakedModel") == true
                    })
                ) {
                    bakedModelFqns += fqn
                    progressed = true
                }
            }
        }

        for ((_, cu) in units) {
            for (imp in cu.imports) {
                val n = imp.nameAsString
                if (n in modelBridgeTypes || n.startsWith("net.minecraftforge.common.model.animation.") ||
                    n.startsWith("net.minecraftforge.common.animation.") ||
                    n in setOf(
                        "net.minecraft.client.renderer.block.model.IBakedModel",
                        "net.minecraft.client.renderer.block.model.ItemOverrideList",
                        "net.minecraftforge.client.model.ModelLoader",
                        "net.minecraftforge.client.model.obj.OBJLoader",
                        "net.minecraftforge.client.MinecraftForgeClient",
                        "net.minecraftforge.client.ForgeHooksClient",
                        "net.minecraft.client.renderer.texture.TextureAtlasSprite",
                        "net.minecraft.client.renderer.texture.DynamicTexture",
                        "net.minecraft.client.renderer.vertex.VertexFormat",
                        "net.minecraft.client.renderer.vertex.DefaultVertexFormats",
                        "net.minecraftforge.client.model.pipeline.LightUtil",
                        "net.minecraft.client.renderer.culling.Frustum",
                        "net.minecraft.client.renderer.culling.ClippingHelper",
                        "net.minecraft.client.renderer.culling.ICamera",
                        "net.minecraftforge.client.model.ForgeBlockStateV1",
                        "net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher",
                    )
                ) {
                    needsModel = true
                }
                if (n in unlistedStateBridgeTypes) {
                    needsState = true
                }
                if (n in fluidBridgeTypes || n in setOf(
                        "net.minecraftforge.fluids.FluidTank",
                        "net.minecraftforge.fluids.IFluidTank",
                        "net.minecraftforge.fluids.capability.IFluidHandler",
                        "net.minecraftforge.fluids.capability.IFluidHandlerItem",
                        "net.minecraftforge.fluids.FluidUtil",
                        "net.minecraftforge.fluids.Fluid",
                    )
                ) {
                    needsFluid = true
                }
                if (n in registryBridgeTypes) {
                    needsReg = true
                } else if (imp.isAsterisk) {
                    val pkgName = n
                    if (registryBridgeTypes.keys.any { k ->
                            k.substringBeforeLast('.') == pkgName &&
                                cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == k.substringAfterLast('.') }
                        }
                    ) {
                        needsReg = true
                    }
                    if ((worldRecipeBridgeTypes.keys + setOf("net.minecraft.item.crafting.IRecipe", "net.minecraft.item.crafting.FurnaceRecipes", structBoundsBridgeType.first)).any { k ->
                            k.substringBeforeLast('.') == pkgName &&
                                cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == k.substringAfterLast('.') }
                        }
                    ) {
                        needsWorldRecipe = true
                    }
                    if (modelBridgeTypes.keys.any { k ->
                            k.substringBeforeLast('.') == pkgName &&
                                cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == k.substringAfterLast('.') }
                        }
                    ) {
                        needsModel = true
                    }
                }
                if (n in worldRecipeBridgeTypes || n == structBoundsBridgeType.first || n.startsWith("net.minecraftforge.event.terraingen.") || n.startsWith("net.minecraftforge.common.ForgeChunkManager") || n in setOf(
                        "net.minecraft.item.crafting.IRecipe",
                        "net.minecraft.item.crafting.FurnaceRecipes",
                        "net.minecraft.world.storage.loot.LootPool",
                        "net.minecraft.world.storage.loot.LootTable",
                        "net.minecraft.world.storage.loot.LootEntryTable",
                        "net.minecraft.world.storage.loot.LootEntryItem",
                        "net.minecraft.world.storage.loot.conditions.RandomChance",
                        "net.minecraft.world.storage.loot.conditions.LootCondition",
                        "net.minecraft.loot.conditions.ILootCondition",
                        "net.minecraft.world.storage.loot.functions.SetCount",
                        "net.minecraft.world.storage.loot.functions.EnchantWithLevels",
                        "net.minecraft.world.storage.loot.functions.LootFunction",
                        "net.minecraft.loot.functions.ILootFunction",
                        "net.minecraftforge.common.util.EnumHelper",
                        "net.minecraft.world.biome.BiomePlains",
                        "net.minecraft.world.biome.BiomeSnow",
                        "net.minecraft.item.ItemBanner",
                        "net.minecraft.item.ItemShulkerBox",
                        "net.minecraft.profiler.Profiler",
                        "net.minecraftforge.common.BiomeDictionary",
                        "net.minecraft.nbt.NBTUtil",
                        "net.minecraft.world.storage.MapData",
                        "net.minecraft.entity.projectile.EntityPotion",
                        "net.minecraft.network.play.server.SPacketRespawn",
                        "net.minecraft.pathfinding.PathFinder",
                        "net.minecraft.inventory.InventoryBasic",
                        "net.minecraft.entity.EntityList",
                        "net.minecraft.entity.ai.EntityAITasks",
                        "net.minecraft.entity.ai.goal.GoalSelector",
                    )
                ) {
                    needsWorldRecipe = true
                }
                if (n == "net.minecraft.client.model.ModelBox" || n == "net.minecraft.client.renderer.BannerTextures") {
                    needsModel = true
                }
                if (n.startsWith("org.lwjgl.util.vector.")) {
                    hasLwjgl = true
                }
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val extStr = cls.extendedTypes.toString()
                if (("IRecipe" in extStr && ("Impl" in extStr || "ForgeRegistryEntry" in extStr)) ||
                    cls.implementedTypes.any { it.nameAsString == "IRecipe" }
                ) {
                    needsWorldRecipe = true
                }
                if (cls.extendedTypes.any { it.nameAsString == "TextureAtlasSprite" }) {
                    needsModel = true
                }
                if (cls.extendedTypes.any {
                        it.nameAsString in setOf("World", "Chunk", "WorldServer", "ServerWorld", "Profiler", "EntityAITasks", "GoalSelector", "Biome", "BlockSapling") ||
                            it.nameWithScope in setOf(
                                "net.minecraft.world.World",
                                "net.minecraft.world.chunk.Chunk",
                                "net.minecraft.world.WorldServer",
                                "net.minecraft.world.server.ServerWorld",
                                "net.minecraft.profiler.Profiler",
                                "net.minecraft.entity.ai.EntityAITasks",
                                "net.minecraft.entity.ai.goal.GoalSelector",
                                "net.minecraft.world.biome.Biome",
                                "net.minecraft.block.BlockSapling",
                            )
                    }
                ) {
                    needsWorldRecipe = true
                }
                if (cls.extendedTypes.any { it.nameAsString in setOf("LayerArmorBase", "LayerBipedArmor", "LayerHeldItem") }) {
                    needsModel = true
                }
                if (cls.extendedTypes.any { it.nameAsString in setOf("BlockFluidClassic", "BlockFluidBase", "BlockFluidFinite", "FluidHandlerItemStack", "FluidHandlerItemStackSimple") }) {
                    needsFluid = true
                }
                val fqn = classFqn(cu, cls)
                if (fqn in fluidTankFqns || fqn in fluidHandlerFqns) needsFluid = true
                if (fqn in bakedModelFqns) needsModel = true
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                when (call.nameAsString) {
                    "getTankProperties", "getInfo" -> if (call.arguments.isEmpty()) needsFluid = true
                    "getEntityTracker", "getPlayerChunkMap", "getVillageList", "findRegistry", "getSmeltingResult", "getByNameOrId", "getBlockFromName",
                    "calculateXOffset", "calculateYOffset", "calculateZOffset", "updateEntityWithOptionalForce", "setOrCreateGameRule", "getBlockById", "getBiome",
                    "setSpawnPoint", "setSpawnChunk", "getBlockMetadata", "getDirectionFromEntityLiving",
                    "registerWorldGenerator", "addCreatureAttribute", "makeBanner", "removeEntityDangerously",
                    "getEntryName", "getLootTableManager", "createUUIDTag", "getUUIDFromTag", "isEmptyBetween",
                    "findPath", "ignorePlayerSpawnSuitability", "firePlayerChangedDimensionEvent",
                    "updateTimeAndWeatherForPlayer", "syncPlayerInventory", "preparePlayer",
                    "getBlockStorageArray", "generateSkylightMap", "getTerrainType", "getWorldType", "isHardcoreModeEnabled",
                    "setCleanWeatherTime", "getSaveHandler", "createEntityFromNBT", "setMutexBits", "getMutexBits",
                    "provideChunk", "loadChunk", "doPreChunk", "invalidateBlockReceiveRegion",
                    "markBlockRangeForRenderUpdate", "resetRelightChecks", "setSkylightSubtracted",
                    "getSpawnPoint", "getWorldTime" -> needsWorldRecipe = true
                    "registerImageLayerSupplier" -> needsModel = true
                    "addArmorMaterial", "addToolMaterial", "setRepairItem" -> {
                        needsWorldRecipe = true
                        hasCustomMaterials = true
                    }
                    "findField" -> if (call.arguments.size >= 2 && call.arguments.drop(1).any {
                            it.toString().trim('"') in setOf("blockType", "field_145854_h", "blockMetadata", "field_145847_g", "skullRotation", "field_145910_i")
                        }
                    ) needsWorldRecipe = true
                    "getEntities" -> if (call.arguments.size == 2 && (call.getArgument(0).toString().endsWith(".class") || call.getArgument(1) is com.github.javaparser.ast.expr.LambdaExpr)) {
                        needsWorldRecipe = true
                    }
                    "create" -> if (call.arguments.size == 2 && call.scope.map { it.toString().substringAfterLast('.') == "TileEntity" }.orElse(false)) {
                        needsWorldRecipe = true
                    } else if (call.arguments.size >= 3 &&
                        call.scope.map { it.toString().substringAfterLast('.') in setOf("PropertyEnum", "EnumProperty") }.orElse(false)
                    ) {
                        needsState = true
                    }
                    "getKey" -> if (call.arguments.size == 1 && call.scope.map { it.toString().substringAfterLast('.') == "TileEntity" }.orElse(false)) {
                        needsWorldRecipe = true
                    }
                    "create" -> if (call.arguments.size == 2 && call.scope.map { it.toString().substringAfterLast('.') == "TileEntity" }.orElse(false)) {
                        needsWorldRecipe = true
                    }
                    "render" -> if (call.arguments.size == 7 && call.scope.isPresent) {
                        needsModel = true
                    }
                    "getPlayers" -> if (call.arguments.size == 2) needsWorldRecipe = true
                    "getClass" -> if (call.arguments.size == 1 && call.scope.map { it.toString().substringAfterLast('.') == "EntityList" }.orElse(false)) {
                        needsWorldRecipe = true
                    }
                    "getExtendedState", "getActualState", "getValidStates" -> if (call.arguments.isEmpty() || call.arguments.size == 2) needsState = true
                    "getValidRotations", "rotateBlock" -> needsState = true
                    "getKeys" -> if (call.arguments.isEmpty() && call.scope.map { it.toString().endsWith("getModelRegistry()") }.orElse(false)) {
                        needsReg = true
                    }
                    "defaultTextureGetter", "getModelRegistry", "renderQuadColor", "bindTileEntitySpecialRenderer",
                    "setCustomModelResourceLocation", "getItemModelMesher",
                    "getRenderPass", "setRenderPass", "getRenderLayer", "reserveStencilBit", "getRegionRenderCache",
                    "getByteBuffer", "getVertexCount", "getDrawMode", "finishDrawing", "renderModel", "renderItemSide", "getEntityClassRenderObject", "getFrameTextureData", "setTextureEntry",
                    "registerSprite", "setCustomStateMapper", "addVertexData", "getUvOffsetById", "getIntegerSize",
                    "generateMipmapData", "handleItemState", "renderModelBrightness", "renderModelBrightnessColor",
                    "getRotationX", "getRotationZ", "getRotationYZ", "getRotationXY", "getRotationXZ",
                    "drawSelectionBoundingBox" -> needsModel = true
                    "put" -> if (call.arguments.size == 2 && call.scope.map {
                            val s = it.toString()
                            s.endsWith(".renderers") || s.endsWith(".entityRenderMap")
                        }.orElse(false)
                    ) needsModel = true
                    "setTileEntityItemStackRenderer",
                    "setUnicodeFlag" -> needsModel = true
                    "getTextureMapBlocks" -> if (call.arguments.isEmpty()) {
                        var inner: com.github.javaparser.ast.Node = call
                        var parent = inner.parentNode.orElse(null)
                        while (parent is com.github.javaparser.ast.expr.EnclosedExpr) {
                            inner = parent
                            parent = parent.parentNode.orElse(null)
                        }
                        fun unwrapEnclosed(e: com.github.javaparser.ast.expr.Expression?): com.github.javaparser.ast.expr.Expression? {
                            var cur = e
                            while (cur is com.github.javaparser.ast.expr.EnclosedExpr) cur = cur.inner
                            return cur
                        }
                        val isAtlasCompare = when (parent) {
                            is com.github.javaparser.ast.expr.BinaryExpr ->
                                (parent.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS ||
                                    parent.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) &&
                                    unwrapEnclosed(if (parent.left === inner) parent.right else parent.left) !is com.github.javaparser.ast.expr.NullLiteralExpr
                            is MethodCallExpr ->
                                parent.nameAsString == "equals" && parent.arguments.size == 1 &&
                                    unwrapEnclosed(if (parent.scope.orElse(null) === inner) parent.getArgument(0) else parent.scope.orElse(null))
                                        .let { it != null && it !is com.github.javaparser.ast.expr.NullLiteralExpr }
                            else -> false
                        }
                        if (isAtlasCompare) needsModel = true
                    }
                    "spawnAlwaysVisibleParticle", "getPathNodeType", "dismountEntity", "sendToTracking" -> needsWorldRecipe = true
                    "getMapStorage", "getPerWorldStorage", "getCurrentMoonPhaseFactor", "isFlammableWithin",
                    "transferPlayerToDimension", "renderBrokenItemStack",
                    "getIdFromPotion", "onTravelToDimension", "transferEntityToWorld", "spawnCreature",
                    "increaseMaxTradeUses", "displayVillagerTradeGui", "displayGUIChest", "setWorldTime",
                    "isInsideStructure", "plantFlower", "canBlockStay", "hasType",
                    "addBlocksToWorld", "getDataBlocks", "setReplacedBlock", "getTemplate",
                    "getStructureTemplateManager", "getSaveHandler", "getBiomeProvider", "getSpawnDimension",
                    "createChild", "newInstance", "getBiomeArray", "genTerrainBlocks", "getRegion",
                    "onReplaceBiomeBlocks", "onChunkPopulate", "getNearestStructurePos", "getDouble", "getInt",
                    "addSpawn", "removeSpawn", "setPlacementType", "addEntry", "addDungeonMob",
                    "parseShaped", "addMix", "getBedLocation", "getBiomes", "addTypes", "registerDimension",
                    "appendSibling", "doesOreNameExist", "setForcedChunkLoadingCallback", "requestTicket", "releaseTicket", "forceChunk", "unforceChunk", "bigWarning",
                    "isChunkGeneratedAt", "isTerrainPopulated", "setTerrainPopulated" -> needsWorldRecipe = true
                    "changeDimension", "getBiome" -> if (call.arguments.size == 2) needsWorldRecipe = true
                    "register" -> if (call.arguments.size == 5 && call.scope.map { it.toString().substringAfterLast('.') == "DimensionType" }.orElse(false)) needsWorldRecipe = true
                    "getId" -> if (call.arguments.isEmpty() && cu.imports.any { "DimensionType" in it.nameAsString }) needsWorldRecipe = true
                    "newArrayList", "asList" -> if (call.arguments.any { a -> val s = a.toString(); s.startsWith("Biomes.") || ".Biomes." in s }) needsWorldRecipe = true
                    "setBlock" -> if (call.arguments.size == 1 && (cu.imports.any { "Fluid" in it.nameAsString } || "fluid" in call.scope.map { it.toString().lowercase() }.orElse("") || "liquid" in call.scope.map { it.toString().lowercase() }.orElse(""))) needsFluid = true
                    "isAssignableFrom" -> if (call.arguments.size == 1 &&
                        call.scope.orElse(null) is com.github.javaparser.ast.expr.ClassExpr &&
                        call.findAncestor(MethodCallExpr::class.java).map {
                            it.nameAsString == "forEach" && it.scope.map { sc -> sc.toString().substringAfterLast('.') in setOf("renderers", "entityRenderMap") }.orElse(false)
                        }.orElse(false)
                    ) {
                        needsModel = true
                    }
                    "setTextureOffset" -> if (call.arguments.size == 3 &&
                        call.getArgument(0).let { a -> a.isStringLiteralExpr || runCatching { a.calculateResolvedType().describe() }.getOrNull() == "java.lang.String" }
                    ) {
                        needsModel = true
                    }
                    "addBox" -> if (call.arguments.size == 7 &&
                        call.getArgument(0).let { a -> a.isStringLiteralExpr || runCatching { a.calculateResolvedType().describe() }.getOrNull() == "java.lang.String" }
                    ) {
                        needsModel = true
                    }
                    "getTopSolidOrLiquidBlock", "addWeatherEffect" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                        needsWorldRecipe = true
                    }
                    "addEnum" -> {
                        needsWorldRecipe = true
                        val s = call.scope.orElse(null)?.toString().orEmpty()
                        val arg0 = call.arguments.firstOrNull() as? com.github.javaparser.ast.expr.ClassExpr
                        if (s.substringAfterLast('.') == "EnumHelper" && call.arguments.size >= 4 && arg0 != null) {
                            val tFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, arg0.type)
                            val tSimple = tFqn.substringAfterLast('.')
                            val skipBuiltin = tFqn.startsWith("net.minecraft.") ||
                                tFqn.startsWith("net.minecraftforge.") ||
                                tSimple == "LegacyChestType" ||
                                "Chest" in arg0.type.asString()
                            if (!skipBuiltin) {
                                val a2 = call.getArgument(2).toString().replace(" ", "")
                                val a3 = call.getArgument(3).toString().replace(" ", "")
                                val ctorArity = if (call.arguments.size == 4 &&
                                    a2 in setOf("newClass[0]", "newClass<?>[0]", "newClass[]{}") &&
                                    a3 in setOf("newObject[0]", "newObject[]{}")
                                ) {
                                    0
                                } else {
                                    call.arguments.size - 3
                                }
                                val normFqn = if ('.' in tFqn) {
                                    tFqn
                                } else {
                                    cu.packageDeclaration.map { "${it.nameAsString}.$tFqn" }.orElse(tFqn)
                                }
                                extensibleEnumRequests.getOrPut(normFqn) { linkedSetOf() } += ctorArity
                                extensibleEnumRequests.getOrPut(tFqn) { linkedSetOf() } += ctorArity
                            }
                        }
                    }
                    "getTexture" -> if (call.arguments.size == 1 && call.parentNode.orElse(null) !is com.github.javaparser.ast.expr.BinaryExpr) {
                        needsModel = true
                    }
                    "addElement" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    needsModel = true
                }
                "bindEntityTexture" -> if (call.arguments.size == 1) needsModel = true
                "getTextureOffset" -> if (call.arguments.size == 1 && call.scope.isPresent) needsModel = true
                }
            }
            for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)) {
                if (oce.type.nameAsString == "ModelBox" && oce.arguments.size in 10..11) {
                    needsModel = true
                }
                if (oce.type.nameAsString == "ModelRenderer" && oce.arguments.size == 2 &&
                    oce.getArgument(1).let { a -> a.isStringLiteralExpr || runCatching { a.calculateResolvedType().describe() }.getOrNull() == "java.lang.String" }
                ) {
                    needsModel = true
                }
                if (oce.type.nameAsString == "DynamicTexture" && oce.arguments.size == 1) {
                    needsModel = true
                }
                if (oce.type.nameAsString == "VertexFormat" && oce.arguments.isEmpty()) {
                    needsModel = true
                }
                if (oce.type.nameAsString == "Factory" && oce.arguments.isEmpty() && oce.type.scope.isPresent) {
                    needsModel = true
                }
                if (oce.type.nameAsString in setOf("EntityLightningBolt", "LightningBoltEntity") && oce.arguments.size == 5) {
                    needsWorldRecipe = true
                }
                if (oce.arguments.any { "\"func_70105_a\"" in it.toString() }) {
                    needsWorldRecipe = true
                }
            }
            if (cu.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString in setOf(
                        "BiomeProperties", "BiomeProviderSingle", "PooledMutableBlockPos", "PortalPosition",
                        "MapStorage", "PlayerChunkMap", "MapGenStructureData", "ITemplateProcessor",
                        "MapGenNetherBridge", "MapGenStronghold", "MapGenVillage",
                        "StructureVillagePieces", "IVillageCreationHandler",
                        "BiomeDecorator", "ChunkGeneratorEvent", "OreGenEvent",
                        "DerivedWorldInfo", "SaveDataMemoryStorage", "WorldGenDungeons", "ITradeList", "EnumFlowerType", "TempCategory",
                        "OreRegisterEvent", "LootEntry",
                        "BiomeHills", "BiomeForest", "BiomeDesert", "BiomeSwamp", "BiomeTaiga",
                        "BiomeJungle", "BiomeOcean", "BiomeMesa", "BiomeSavanna", "BiomeMushroomIsland",
                        "BiomeBeach", "BiomeRiver", "BiomeHell", "BiomeEnd",
                    ) || it.nameWithScope in setOf("BlockSand.EnumType", "SandBlock.EnumType")
                } ||
                cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).any { bin ->
                    "Biomes." in bin.left.toString() || "Biomes." in bin.right.toString()
                } ||
                cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { assign ->
                    val t = assign.target
                    t is FieldAccessExpr && t.nameAsString in setOf("width", "height") && t.scope !is com.github.javaparser.ast.expr.ThisExpr
                }
            ) {
                needsWorldRecipe = true
            }
            if ("ModelZombie" in cu.toString()) {
                needsModel = true
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString == "REGISTRY" && fa.scope.toString().substringAfterLast('.') in setOf(
                        "Block", "Item", "Biome", "Enchantment", "Potion", "SoundEvent",
                    )
                ) {
                    needsReg = true
                }
                if (fa.nameAsString == "RECIPES" && fa.scope.toString().substringAfterLast('.') == "ForgeRegistries") {
                    needsWorldRecipe = true
                }
                if (fa.nameAsString == "VARIANT" && fa.scope.toString().substringAfterLast('.') in setOf("BlockSand", "SandBlock", "BlockStoneSlab", "BlockStone")) {
                    needsWorldRecipe = true
                }
                if (fa.nameAsString in setOf(
                        "loadedEntityList", "villageCollection", "ENTITY_EGGS", "MAX_ENTITY_RADIUS", "DYE_COLORS", "facingDirection",
                        "NULL_BLOCK_STORAGE", "precipitationHeightMap", "taskEntries", "executingTaskEntries", "chunkLoader",
                        "chunkGenerator", "skullRotation", "timeUntilPortal", "fallInstantly",
                    ) || (fa.nameAsString == "COLOR" && fa.scope.toString().substringAfterLast('.') in setOf("BlockStainedGlass", "StainedGlassBlock"))
                ) {
                    needsWorldRecipe = true
                }
                if (fa.nameAsString in setOf("boxList", "offsetX", "offsetY", "offsetZ", "metadataSerializer")) {
                    needsModel = true
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString in setOf(
                        "clearRegionFileReferences", "getChunkInputStream", "isMapFeaturesEnabled", "onInitialSpawn",
                        "getEntityClassFromName", "getEntityClass", "setEntityId", "setSkullRotation",
                        "getHeightMap", "canEntitySpawn", "calculateIntercept", "readNBT", "getCollisionBoxes",
                        "checkBlockCollision", "setRandomSeed", "getSubmergedHeight", "getStorage",
                    ) || (mc.nameAsString == "spawnEntity" && mc.arguments.size == 1 && mc.scope.map { it.toString() !in setOf("this", "super") }.orElse(false))
                ) {
                    needsWorldRecipe = true
                }
                if (mc.nameAsString in setOf(
                        "uploadTextureImageAllocate", "uploadTextureImage", "preDraw", "createParticle",
                        "handleCameraTransforms", "renderBlockBrightness", "getStaticShaderLinkHelper",
                        "setNewStaticShaderLinkHelper", "getResourceLocation", "getMetadata",
                    )
                ) {
                    needsModel = true
                }
            }
            if (cu.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString == "EnumType" && it.scope.map { s -> s.nameAsString in setOf("BlockHugeMushroom", "HugeMushroomBlock") }.orElse(false)
                } || cu.findAll(FieldAccessExpr::class.java).any {
                    it.nameAsString in setOf("BlockHugeMushroom", "HugeMushroomBlock", "AnvilChunkLoader", "RegionFileCache") ||
                        (it.nameAsString == "FACING" && it.scope.toString().substringAfterLast('.') in setOf("BlockSkull", "SkullBlock"))
                }
            ) {
                needsWorldRecipe = true
            }
            for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)) {
                val tName = when (val t = assign.target) {
                    is FieldAccessExpr -> t.nameAsString
                    is com.github.javaparser.ast.expr.NameExpr -> t.nameAsString
                    else -> null
                }
                val exprStmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (tName in setOf("posX", "posY", "posZ", "motionX", "motionY", "motionZ", "onGround") &&
                    (exprStmt == null || exprStmt.expression !== assign)
                ) {
                    needsWorldRecipe = true
                }
            }
            if (cu.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "profilingEnabled" } ||
                cu.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getNameOfLastSection" && it.arguments.isEmpty() } ||
                cu.findAll(MethodCallExpr::class.java).any { mc ->
                    mc.nameAsString in setOf("wrapDegrees", "fastFloor", "clamp", "epsilonEquals", "positiveModulo", "rgb") &&
                        (mc.scope.map { s -> s.toString().substringAfterLast('.') == "MathHelper" }.orElse(false) ||
                            (!mc.scope.isPresent && cu.imports.any { imp ->
                                imp.isStatic && (imp.nameAsString == "net.minecraft.util.math.MathHelper" || imp.nameAsString == "net.minecraft.util.math.MathHelper.${mc.nameAsString}")
                            }))
                }
            ) {
                needsWorldRecipe = true
            }
        }
        val needsProfilerBridge = units.any { (_, cu) ->
            cu.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "profilingEnabled" } ||
                cu.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getNameOfLastSection" && it.arguments.isEmpty() }
        }
        val mapDataFqns = LinkedHashSet<String>()
        var mapDataChanged = true
        while (mapDataChanged) {
            mapDataChanged = false
            for ((_, cu) in units) {
                val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val importsMapData = cu.imports.any {
                    it.nameAsString == "net.minecraft.world.storage.MapData" ||
                        (it.isAsterisk && it.nameAsString == "net.minecraft.world.storage")
                } || pkgName == "net.minecraft.world.storage"
                for (cls in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    if (cls.isInterface) continue
                    val clsFqn = if (pkgName.isEmpty()) cls.nameAsString else "$pkgName.${cls.nameAsString}"
                    if (clsFqn in mapDataFqns) continue
                    val extendsMapData = cls.extendedTypes.any { ext ->
                        val resolved = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext)
                        val simple = ext.nameAsString
                        resolved == "net.minecraft.world.storage.MapData" ||
                            resolved in mapDataFqns ||
                            (simple == "MapData" && importsMapData) ||
                            mapDataFqns.any { known ->
                                val knownPkg = known.substringBeforeLast('.', "")
                                known.substringAfterLast('.') == simple && (
                                    knownPkg == pkgName ||
                                        cu.imports.any { imp -> imp.nameAsString == known || (imp.isAsterisk && imp.nameAsString == knownPkg) }
                                    )
                            }
                    }
                    if (extendsMapData) {
                        mapDataFqns += clsFqn
                        mapDataChanged = true
                    }
                }
            }
        }
        // Capture the original atlas indices before the legacy constructor API is removed.
        // Potion.registerPotions in stable_39 assigns (1,0) to the slowness sprite.
        val effectSprites = mutableMapOf<String, String>()
        for ((_, unit) in units) {
            if (unit.imports.none { it.nameAsString == "net.minecraft.potion.Potion" }) continue
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.extendedTypes.singleOrNull()?.nameWithScope != "Potion" ||
                    cls.methods.any { it.nameAsString in setOf("setIconIndex", "getStatusIconIndex", "renderHUDEffect", "renderInventoryEffect") }) continue
                val ctor = cls.constructors.singleOrNull() ?: continue
                val call = cls.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "setIconIndex" } ?: continue
                if (call.scope.orElse(null)?.isThisExpr != true ||
                    ctor.body.statements.none { it.isExpressionStmt && it.asExpressionStmt().expression === call }) continue
                if (call.arguments.map { it.toString() } == listOf("1", "0")) {
                    effectSprites[classFqn(unit, cls)] = "minecraft:textures/mob_effect/slowness.png"
                }
            }
        }
        val indexedIcons = units.any { (_, unit) ->
            unit.imports.any { it.nameAsString == "net.minecraft.potion.Potion" } &&
                unit.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any { creation ->
                    creation.type.nameAsString == "Potion" && creation.anonymousClassBody.orElse(null)?.any {
                        it.isMethodDeclaration && it.asMethodDeclaration().nameAsString == "getStatusIconIndex"
                    } == true
                }
        }
        return Collected(
            needsModelBridge = needsModel || effectSprites.isNotEmpty() || indexedIcons,
            indexedIcons = indexedIcons,
            imageLayers = units.any { (_, unit) ->
                unit.imports.any { it.nameAsString == "net.minecraftforge.client.MinecraftForgeClient" } &&
                    unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "registerImageLayerSupplier" && it.arguments.size == 2 }
            },
            effectSprites = effectSprites,
            customSpriteMap = units.any { (_, unit) ->
                unit.imports.any { it.nameAsString == "net.minecraftforge.client.event.TextureStitchEvent" } &&
                    unit.findAll(FieldAccessExpr::class.java).any { field ->
                        field.nameAsString == "mapRegisteredSprites" && field.scope.isMethodCallExpr &&
                            field.scope.asMethodCallExpr().nameAsString == "getMap" &&
                            field.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java)
                                .orElse(null)?.parameters?.any { it.typeAsString == "TextureStitchEvent.Pre" &&
                                    field.scope.asMethodCallExpr().scope.orElse(null)?.toString() == it.nameAsString } == true
                    }
            },
            needsUnlistedStateBridge = needsState,
            needsFluidBridge = needsFluid,
            needsRegistryBridge = needsReg,
            needsWorldRecipeBridge = needsWorldRecipe,
            hasLwjglBridge = hasLwjgl,
            hasCustomMaterials = hasCustomMaterials,
            needsProfilerBridge = needsProfilerBridge,
            fluidTankFqns = fluidTankFqns,
            fluidHandlerFqns = fluidHandlerFqns,
            bakedModelFqns = bakedModelFqns,
            extensibleEnumRequests = extensibleEnumRequests,
            mapDataFqns = mapDataFqns,
        )
    }

    fun rewriteUnit(
        cu: CompilationUnit,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        sdkContext: Forge1122SdkContext? = null,
        projectEntityFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val pkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        fun pkgOf(simple: String): String = sdkContext?.bridgePackage(simple, pkg) ?: pkg
        val modelPkg = pkgOf("ModporterLegacyModels")
        val statePkg = pkgOf("ModporterLegacyBlockState")
        val fluidPkg = pkgOf("ModporterLegacyFluids")
        val regPkg = pkgOf("ModporterLegacyRegistries")
        val worldPkg = pkgOf("ModporterLegacyWorldCompat")
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")

        val combined = LinkedHashMap<String, Pair<String, String>>()
        if (collected.needsModelBridge) {
            modelBridgeTypes.forEach { (k, v) -> combined[k] = "$modelPkg.${v.substringBefore('.')}" to v }
        }
        if (collected.needsUnlistedStateBridge) {
            unlistedStateBridgeTypes.forEach { (k, v) -> combined[k] = "$statePkg.${v.substringBefore('.')}" to v }
        }
        if (collected.needsFluidBridge) {
            fluidBridgeTypes.forEach { (k, v) -> combined[k] = "$fluidPkg.${v.substringBefore('.')}" to v }
        }
        if (collected.needsRegistryBridge) {
            registryBridgeTypes.forEach { (k, v) -> combined[k] = "$regPkg.${v.substringBefore('.')}" to v }
        }
        if (collected.needsWorldRecipeBridge) {
            worldRecipeBridgeTypes.forEach { (k, v) ->
                combined[k] = if (v.startsWith("ModporterLegacy")) {
                    "$worldPkg.${v.substringBefore('.')}" to v
                } else {
                    v to v.substringAfterLast('.')
                }
            }
            if (System.getenv(Forge1122NativeStructureBoundsPass.TARGET_ENV) == null) {
                combined[structBoundsBridgeType.first] = "$worldPkg.ModporterLegacyWorldCompat" to structBoundsBridgeType.second
            }
        }

        val matchedSimple = LinkedHashMap<String, String>()
        val helperClassesNeeded = LinkedHashSet<String>()
        if (collected.needsWorldRecipeBridge && (
                cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.biome.Biome" } ||
                    cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "BiomeProperties" }
                )
        ) {
            matchedSimple["BiomeProperties"] = "ModporterLegacyWorldCompat.BiomeProperties"
            matchedSimple["Biome.BiomeProperties"] = "ModporterLegacyWorldCompat.BiomeProperties"
            helperClassesNeeded += "$worldPkg.ModporterLegacyWorldCompat"
            cu.imports.removeIf { !it.isAsterisk && it.nameAsString in setOf("net.minecraft.world.biome.Biome.BiomeProperties", "net.minecraft.world.biome.BiomeProperties") }
        }
        if (collected.needsWorldRecipeBridge && (
                cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.Teleporter" } ||
                    cu.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == "Teleporter.PortalPosition" }
                )
        ) {
            matchedSimple["Teleporter.PortalPosition"] = "ModporterLegacyWorldCompat.PortalPosition"
            helperClassesNeeded += "$worldPkg.ModporterLegacyWorldCompat"
            cu.imports.removeIf { !it.isAsterisk && it.nameAsString == "net.minecraft.world.Teleporter.PortalPosition" }
        }
        if (collected.needsWorldRecipeBridge &&
            cu.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == "BlockPos.PooledMutableBlockPos" }
        ) {
            matchedSimple["BlockPos.PooledMutableBlockPos"] = "ModporterLegacyWorldCompat.PooledMutableBlockPos"
            helperClassesNeeded += "$worldPkg.ModporterLegacyWorldCompat"
            cu.imports.removeIf { !it.isAsterisk && it.nameAsString == "net.minecraft.util.math.BlockPos.PooledMutableBlockPos" }
        }
        if (collected.needsWorldRecipeBridge && (
                cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString in setOf("net.minecraft.block.BlockSand", "net.minecraft.block.SandBlock") } ||
                    cu.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope in setOf("BlockSand.EnumType", "SandBlock.EnumType") } ||
                    cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().substringAfterLast('.') in setOf("BlockSand", "SandBlock") && it.nameAsString == "VARIANT" }
                )
        ) {
            matchedSimple["BlockSand.EnumType"] = "ModporterLegacyWorldCompat.BlockSand.EnumType"
            matchedSimple["SandBlock.EnumType"] = "ModporterLegacyWorldCompat.BlockSand.EnumType"
            if (cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString in setOf("net.minecraft.block.BlockSand", "net.minecraft.block.SandBlock") }) {
                matchedSimple["EnumType"] = "ModporterLegacyWorldCompat.BlockSand.EnumType"
            }
            helperClassesNeeded += "$worldPkg.ModporterLegacyWorldCompat"
        }
        if (collected.extensibleEnumRequests.isNotEmpty()) {
            for (en in cu.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)) {
                val enName = en.nameAsString
                val enFqn = en.fullyQualifiedName.orElse(if (cuPkg.isEmpty()) enName else "$cuPkg.$enName")
                val arities = collected.extensibleEnumRequests[enFqn].orEmpty().toSet()
                val matchingArities = arities.filter { arity ->
                    if (arity == 0) {
                        en.constructors.isEmpty() || en.constructors.any { it.parameters.isEmpty() }
                    } else {
                        en.constructors.any { it.parameters.size == arity }
                    }
                }
                if (matchingArities.isEmpty()) continue
                if (en.implementedTypes.none { it.nameAsString == "IExtensibleEnum" || it.nameWithScope == "net.minecraftforge.common.IExtensibleEnum" }) {
                    en.addImplementedType("net.minecraftforge.common.IExtensibleEnum")
                    changed = true
                }
                for (arity in matchingArities) {
                    val alreadyHasCreate = en.methods.any { it.nameAsString == "create" && it.isStatic && it.parameters.size == arity + 1 }
                    if (alreadyHasCreate) continue
                    val ctor = en.constructors.firstOrNull { it.parameters.size == arity }
                    val createMethod = en.addMethod("create", com.github.javaparser.ast.Modifier.Keyword.PUBLIC, com.github.javaparser.ast.Modifier.Keyword.STATIC)
                    createMethod.setType(enName)
                    createMethod.addParameter("String", "modporterEnumName")
                    if (arity > 0 && ctor != null) {
                        ctor.parameters.forEachIndexed { idx, p ->
                            createMethod.addParameter(p.type.clone(), "modporterArg$idx")
                        }
                    }
                    createMethod.setBody(StaticJavaParser.parseBlock("{ throw new IllegalStateException(\"Enum not extended\"); }"))
                    changed = true
                }
            }
        }
        val referencedTypeNames by lazy {
            cu.findAll(ClassOrInterfaceType::class.java).mapTo(HashSet()) { it.nameAsString } +
                cu.findAll(FieldAccessExpr::class.java).mapTo(HashSet()) { it.scope.toString() } +
                cu.findAll(MethodCallExpr::class.java).mapNotNullTo(HashSet()) { it.scope.orElse(null)?.toString() }
        }
        for (imp in cu.imports.toList()) {
            val fqn = imp.nameAsString
            if (imp.isStatic) {
                if (collected.needsWorldRecipeBridge && fqn.startsWith("net.minecraftforge.event.terraingen.")) {
                    val rest = fqn.removePrefix("net.minecraftforge.event.terraingen.")
                    imp.setName("$worldPkg.ModporterLegacyWorldCompat.$rest")
                    helperClassesNeeded += "$worldPkg.ModporterLegacyWorldCompat"
                    changed = true
                }
                continue
            }
            if (imp.isAsterisk) {
                combined.forEach { (k, mapped) ->
                    if (k.substringBeforeLast('.') == fqn) {
                        val simple = k.substringAfterLast('.')
                        if (simple in referencedTypeNames) {
                            matchedSimple.putIfAbsent(simple, mapped.second)
                            helperClassesNeeded += mapped.first
                            changed = true
                        }
                    }
                }
                continue
            }
            val mapped = combined[fqn]
            if (mapped != null) {
                matchedSimple[fqn.substringAfterLast('.')] = mapped.second
                helperClassesNeeded += mapped.first
                imp.remove()
                changed = true
            } else if (collected.needsModelBridge && (
                    fqn.startsWith("net.minecraftforge.common.model.animation.") ||
                        fqn.startsWith("net.minecraftforge.common.animation.")
                    )
            ) {
                val simple = fqn.substringAfterLast('.')
                matchedSimple[simple] = "ModporterLegacyModels.$simple"
                helperClassesNeeded += "$modelPkg.ModporterLegacyModels"
                imp.remove()
                changed = true
            } else if (fqn == "net.minecraftforge.client.model.ModelLoader.White") {
                imp.remove()
                changed = true
            }
        }
        val hasRegistryField = collected.needsRegistryBridge && cu.findAll(FieldAccessExpr::class.java).any {
            it.nameAsString == "REGISTRY" && it.scope.toString().substringAfterLast('.') in setOf(
                "Block", "Item", "Biome", "Enchantment", "Potion", "SoundEvent",
            )
        }

        if (hasRegistryField) {
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "REGISTRY") continue
                val ownerSimple = fa.scope.toString().substringAfterLast('.')
                val expr = when (ownerSimple) {
                    "Block" -> "$regPkg.ModporterLegacyRegistries.blocks()"
                    "Item" -> "$regPkg.ModporterLegacyRegistries.items()"
                    "Biome" -> "$regPkg.ModporterLegacyRegistries.biomes()"
                    "Enchantment" -> "$regPkg.ModporterLegacyRegistries.enchantments()"
                    "Potion" -> "$regPkg.ModporterLegacyRegistries.potions()"
                    "SoundEvent" -> "$regPkg.ModporterLegacyRegistries.sounds()"
                    else -> null
                } ?: continue
                fa.replace(StaticJavaParser.parseExpression(expr))
                changed = true
            }
        }

        // Preserve type arguments when replacing e.g. `IUnlistedProperty<Foo>` -> `ModporterLegacyBlockState.IUnlistedProperty<Foo>`
        if (matchedSimple.isNotEmpty() || cu.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope in combined }) {
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.findCompilationUnit().isEmpty) continue
                val mapped = combined[t.nameWithScope]?.second
                    ?: matchedSimple[t.nameWithScope]
                    ?: if (!t.scope.isPresent) {
                        matchedSimple[t.nameAsString]
                    } else {
                        (combined[t.scope.get().nameWithScope]?.second ?: matchedSimple[t.scope.get().nameWithScope])?.let { "$it.${t.nameAsString}" }
                    }
                if (mapped != null && t.nameWithScope != mapped) {
                    val repl = StaticJavaParser.parseClassOrInterfaceType(mapped)
                    t.typeArguments.ifPresent { args ->
                        repl.setTypeArguments(NodeList<com.github.javaparser.ast.type.Type>().apply {
                            args.forEach { add(it.clone()) }
                        })
                    }
                    t.replace(repl)
                    changed = true
                }
            }
            fun isShadowedVarName(node: com.github.javaparser.ast.Node, name: String): Boolean {
                if ('.' in name) return false
                val method = node.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                if (method != null) {
                    if (method.parameters.any { it.nameAsString == name }) return true
                    if (method.body.orElse(null)?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.any { it.nameAsString == name } == true) return true
                }
                val ctor = node.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                if (ctor != null) {
                    if (ctor.parameters.any { it.nameAsString == name }) return true
                    if (ctor.body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == name }) return true
                }
                val cls = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (cls != null && cls.fields.any { f -> f.variables.any { it.nameAsString == name } }) return true
                return false
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val s = fa.scope.toString()
                if (s == "EnumType" && fa.nameAsString in setOf("SAND", "RED_SAND") &&
                    "ModporterLegacyWorldCompat.BlockSand.EnumType" !in matchedSimple.values
                ) continue
                if (isShadowedVarName(fa, s)) continue
                val mapped = combined[s]?.second
                    ?: matchedSimple[s]
                    ?: (if ('.' in s) matchedSimple[s.substringBefore('.')]?.let { "$it.${s.substringAfter('.')}" } else null)
                if (mapped != null && mapped != s) {
                    fa.setScope(StaticJavaParser.parseExpression(mapped))
                    changed = true
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                val s = call.scope.orElse(null)?.toString() ?: continue
                if (isShadowedVarName(call, s)) continue
                val mapped = combined[s]?.second
                    ?: matchedSimple[s]
                    ?: (if ('.' in s) matchedSimple[s.substringBefore('.')]?.let { "$it.${s.substringAfter('.')}" } else null)
                if (mapped != null && mapped != s) {
                    call.setScope(StaticJavaParser.parseExpression(mapped))
                    changed = true
                }
            }
        }

        // FluidTank / IFluidHandler / IFluidHandlerItem / Fluid upgrades
        if (rewriteFluidClassesAndCalls(cu, fluidPkg, collected)) {
            if (cuPkg != fluidPkg) helperClassesNeeded += "$fluidPkg.ModporterLegacyFluids"
            changed = true
        }

        // IBakedModel / ItemOverrideList / ModelLoader / TRSR / BlockRendererDispatcher / TextureAtlasSprite / ExtendedState upgrades
        if (rewriteModelClassesAndCalls(cu, modelPkg, statePkg, collected, sdkContext, metadata.projectClassFqns)) {
            if (collected.needsModelBridge && cuPkg != modelPkg) helperClassesNeeded += "$modelPkg.ModporterLegacyModels"
            if (collected.needsUnlistedStateBridge && cuPkg != statePkg) helperClassesNeeded += "$statePkg.ModporterLegacyBlockState"
            changed = true
        }
        if (collected.needsUnlistedStateBridge && rewriteLegacyBlockStateCalls(cu, statePkg)) {
            if (cuPkg != statePkg) helperClassesNeeded += "$statePkg.ModporterLegacyBlockState"
            changed = true
        }

        // Legacy IRecipe & WorldTracker & Village & OreDict & LootTable helpers
        if (rewriteRecipeAndWorldCalls(cu, worldPkg, collected.hasCustomMaterials, collected.extensibleEnumRequests, sdkContext, collected.mapDataFqns, projectEntityFqns)) {
            if (cuPkg != worldPkg) helperClassesNeeded += "$worldPkg.ModporterLegacyWorldCompat"
            changed = true
        }

        // Legacy LootCondition / LootFunction inheritance, Serializer base classes, and testCondition calls
        if (collected.needsWorldRecipeBridge) {
            val hasLootCondImport = cu.imports.any {
                it.nameAsString in setOf(
                    "net.minecraft.world.storage.loot.conditions.LootCondition",
                    "net.minecraft.loot.conditions.ILootCondition",
                )
            }
            val hasLootFnImport = cu.imports.any {
                it.nameAsString in setOf(
                    "net.minecraft.world.storage.loot.functions.LootFunction",
                    "net.minecraft.loot.functions.ILootFunction",
                )
            }
            fun replaceTypePreservingArgs(t: ClassOrInterfaceType, newFqn: String) {
                val repl = StaticJavaParser.parseClassOrInterfaceType(newFqn)
                t.typeArguments.ifPresent { args ->
                    repl.setTypeArguments(NodeList<com.github.javaparser.ast.type.Type>().apply {
                        args.forEach { add(it.clone()) }
                    })
                }
                t.replace(repl)
                helperClassesNeeded += "$worldPkg.ModporterLegacyWorldCompat"
                changed = true
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                if (!cls.isInterface) {
                    for (ext in cls.extendedTypes.toList()) {
                        val nw = ext.nameWithScope
                        if (nw in setOf("net.minecraft.world.storage.loot.functions.LootFunction", "net.minecraft.loot.functions.ILootFunction") ||
                            (hasLootFnImport && nw in setOf("LootFunction", "ILootFunction"))
                        ) {
                            replaceTypePreservingArgs(ext, "ModporterLegacyWorldCompat.LegacyLootFunction")
                        }
                    }
                    for (impl in cls.implementedTypes.toList()) {
                        val nw = impl.nameWithScope
                        if (nw in setOf("net.minecraft.world.storage.loot.conditions.LootCondition", "net.minecraft.loot.conditions.ILootCondition") ||
                            (hasLootCondImport && nw in setOf("LootCondition", "ILootCondition"))
                        ) {
                            replaceTypePreservingArgs(impl, "ModporterLegacyWorldCompat.LegacyLootCondition")
                        }
                    }
                } else {
                    for (ext in cls.extendedTypes.toList()) {
                        val nw = ext.nameWithScope
                        if (nw in setOf("net.minecraft.world.storage.loot.conditions.LootCondition", "net.minecraft.loot.conditions.ILootCondition") ||
                            (hasLootCondImport && nw in setOf("LootCondition", "ILootCondition"))
                        ) {
                            replaceTypePreservingArgs(ext, "ModporterLegacyWorldCompat.LegacyLootCondition")
                        }
                    }
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.findCompilationUnit().isEmpty) continue
                if (t.nameAsString == "Serializer" && t.scope.isPresent) {
                    val sc = t.scope.get().nameWithScope
                    when (sc) {
                        "LootCondition", "ILootCondition",
                        "net.minecraft.world.storage.loot.conditions.LootCondition",
                        "net.minecraft.loot.conditions.ILootCondition" ->
                            if (sc.contains('.') || hasLootCondImport) {
                                replaceTypePreservingArgs(t, "ModporterLegacyWorldCompat.LegacyLootConditionSerializer")
                            }
                        "LootFunction", "ILootFunction",
                        "net.minecraft.world.storage.loot.functions.LootFunction",
                        "net.minecraft.loot.functions.ILootFunction" ->
                            if (sc.contains('.') || hasLootFnImport) {
                                replaceTypePreservingArgs(t, "ModporterLegacyWorldCompat.LegacyLootFunctionSerializer")
                            }
                    }
                }
            }
            if (hasLootCondImport) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.findCompilationUnit().isEmpty) continue
                    if (call.nameAsString == "testCondition" && call.arguments.size == 2 && call.scope.isPresent) {
                        val sc = call.scope.get()
                        if (sc !is com.github.javaparser.ast.expr.ThisExpr) {
                            val encMd = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                            if (encMd?.nameAsString == "testCondition" && encMd.parameters.size == 3 && sc.toString() == "this") continue
                            call.replace(StaticJavaParser.parseExpression("ModporterLegacyWorldCompat.testLootCondition($sc, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                            helperClassesNeeded += "$worldPkg.ModporterLegacyWorldCompat"
                            changed = true
                        }
                    }
                }
            }
        }

        // Wrap event.getModelRegistry() in ModporterLegacyRegistries.wrapMap(...) when assigned/typed as IRegistry or queried via getKeys()
        if (collected.needsRegistryBridge) {
            val mapChainedMethods = setOf("getObject", "putObject", "get", "put", "keySet", "containsKey", "entrySet")
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString == "getModelRegistry" && call.arguments.isEmpty()) {
                    val p = call.parentNode.orElse(null)
                    if (p is MethodCallExpr && p.scope.orElse(null) === call && p.nameAsString in mapChainedMethods) continue
                    if (p is MethodCallExpr && p.nameAsString == "wrapMap") continue
                    if (p is com.github.javaparser.ast.expr.CastExpr && p.parentNode.orElse(null)?.let {
                            it is MethodCallExpr && it.nameAsString == "wrapMap"
                        } == true
                    ) continue
                    val shouldWrap = when (p) {
                        is com.github.javaparser.ast.body.VariableDeclarator -> "IRegistry" in p.typeAsString
                        is com.github.javaparser.ast.expr.AssignExpr -> "IRegistry" in cu.toString()
                        is MethodCallExpr -> call in p.arguments || (p.scope.orElse(null) === call && p.nameAsString == "getKeys")
                        else -> false
                    }
                    if (shouldWrap) {
                        val explicitResourceLocationKey = (p as? com.github.javaparser.ast.body.VariableDeclarator)?.type
                            ?.let { it as? ClassOrInterfaceType }
                            ?.typeArguments
                            ?.orElse(null)
                            ?.firstOrNull()
                            ?.let { it.asString() in setOf("ResourceLocation", "net.minecraft.util.ResourceLocation") } == true
                        val wrappedExpr = if (explicitResourceLocationKey) {
                            "ModporterLegacyRegistries.wrapMap($call)"
                        } else {
                            "ModporterLegacyRegistries.wrapMap($call, net.minecraft.client.renderer.model.ModelResourceLocation.class)"
                        }
                        call.replace(StaticJavaParser.parseExpression(wrappedExpr))
                        helperClassesNeeded += "$regPkg.ModporterLegacyRegistries"
                        changed = true
                    }
                }
            }
        }

        for (helperFqn in helperClassesNeeded) {
            val hPkg = helperFqn.substringBeforeLast('.')
            if (cuPkg != hPkg) {
                cu.addImport(helperFqn)
            }
        }
        return changed
    }

    private fun upgradeFluidHandlerMethods(
        members: NodeList<com.github.javaparser.ast.body.BodyDeclaration<*>>,
        isFluidTank: Boolean,
        isFluidHandler: Boolean,
        isAbstract: Boolean,
        pkg: String,
    ): Boolean {
        var changed = false
        val methods = members.filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>()
        for (method in methods) {
            when (method.nameAsString) {
                "canFillFluidType" -> if (method.parameters.size == 1 && isFluidTank) {
                    method.setName("isFluidValid")
                    changed = true
                }
                "getTankProperties" -> if (method.parameters.isEmpty()) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "fill", "drain" -> if (method.parameters.size == 2 && method.getParameter(1).typeAsString == "boolean") {
                    val boolParam = method.getParameter(1).nameAsString
                    val methodName = method.nameAsString
                    method.getParameter(1).setType("net.minecraftforge.fluids.capability.IFluidHandler.FluidAction")
                    method.getParameter(1).setName("action")
                    method.body.ifPresent { body ->
                        for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == methodName && c.arguments.size == 2 &&
                                c.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                            ) {
                                val arg1 = c.getArgument(1)
                                if (arg1.toString() == boolParam) {
                                    c.setArgument(1, StaticJavaParser.parseExpression("action"))
                                } else if (arg1.isBooleanLiteralExpr) {
                                    val act = "net.minecraftforge.fluids.capability.IFluidHandler.FluidAction." +
                                        if (arg1.asBooleanLiteralExpr().value) "EXECUTE" else "SIMULATE"
                                    c.setArgument(1, StaticJavaParser.parseExpression(act))
                                }
                            }
                        }
                        body.addStatement(0, StaticJavaParser.parseStatement("final boolean $boolParam = action.execute();"))
                    }
                    changed = true
                }
            }
        }
        if (!isAbstract && isFluidHandler && !isFluidTank &&
            methods.none { it.nameAsString == "getTanks" && it.parameters.isEmpty() }
        ) {
            val hasProps = methods.any { it.nameAsString == "getTankProperties" && it.parameters.isEmpty() }
            if (hasProps) {
                listOf(
                    """@Override public int getTanks() { return getTankProperties().length; }""",
                    """@Override public net.minecraftforge.fluids.FluidStack getFluidInTank(int tankIdx) { $pkg.ModporterLegacyFluids.IFluidTankProperties[] p = getTankProperties(); if (tankIdx < 0 || tankIdx >= p.length) return net.minecraftforge.fluids.FluidStack.EMPTY; net.minecraftforge.fluids.FluidStack fs = p[tankIdx].getContents(); return fs != null ? fs : net.minecraftforge.fluids.FluidStack.EMPTY; }""",
                    """@Override public int getTankCapacity(int tankIdx) { $pkg.ModporterLegacyFluids.IFluidTankProperties[] p = getTankProperties(); return (tankIdx >= 0 && tankIdx < p.length) ? p[tankIdx].getCapacity() : 0; }""",
                    """@Override public boolean isFluidValid(int tankIdx, net.minecraftforge.fluids.FluidStack stack) { $pkg.ModporterLegacyFluids.IFluidTankProperties[] p = getTankProperties(); return (tankIdx >= 0 && tankIdx < p.length) && p[tankIdx].canFillFluidType(stack); }""",
                ).forEach { src ->
                    members.add(StaticJavaParser.parseBodyDeclaration(src))
                }
                changed = true
            }
        }
        return changed
    }

    private fun rewriteFluidClassesAndCalls(cu: CompilationUnit, pkg: String, collected: Collected): Boolean {
        var changed = false
        var touchedFluidUnit = false
        fun enforceNonNullGetFluid(members: NodeList<com.github.javaparser.ast.body.BodyDeclaration<*>>): Boolean {
            var localChanged = false
            for (method in members.filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>()) {
                if (method.nameAsString != "getFluid" || method.parameters.isNotEmpty()) continue
                if (method.typeAsString.substringAfterLast('.') != "FluidStack") continue
                if (method.annotations.removeIf { it.nameAsString == "Nullable" || it.nameAsString.endsWith(".Nullable") }) {
                    localChanged = true
                    touchedFluidUnit = true
                }
                for (ret in method.findAll(ReturnStmt::class.java).toList()) {
                    var owner: com.github.javaparser.ast.Node? = ret.parentNode.orElse(null)
                    while (owner != null && owner !is com.github.javaparser.ast.body.MethodDeclaration &&
                        owner !is com.github.javaparser.ast.expr.LambdaExpr &&
                        !(owner is com.github.javaparser.ast.expr.ObjectCreationExpr && owner.anonymousClassBody.isPresent)
                    ) {
                        owner = owner.parentNode.orElse(null)
                    }
                    if (owner !== method) continue
                    val expr = ret.expression.orElse(null) ?: continue
                    val exprStr = expr.toString()
                    if (exprStr.endsWith("FluidStack.EMPTY") || "nonNullFluidStack(" in exprStr) continue
                    if (expr.isNullLiteralExpr) {
                        ret.setExpression(StaticJavaParser.parseExpression("net.minecraftforge.fluids.FluidStack.EMPTY"))
                    } else {
                        ret.setExpression(StaticJavaParser.parseExpression("$pkg.ModporterLegacyFluids.nonNullFluidStack($expr)"))
                    }
                    localChanged = true
                    touchedFluidUnit = true
                }
            }
            return localChanged
        }
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val fqn = classFqn(cu, cls)
            val isFluidTank = fqn in collected.fluidTankFqns ||
                cls.extendedTypes.any { it.nameAsString in setOf("FluidTank", "net.minecraftforge.fluids.FluidTank", "net.minecraftforge.fluids.capability.templates.FluidTank") }
            val isFluidHandler = !isFluidTank && (fqn in collected.fluidHandlerFqns ||
                cls.implementedTypes.any { it.nameAsString in setOf("IFluidHandler", "IFluidHandlerItem") })
            val isIFluidTankOnly = !isFluidTank && cls.implementedTypes.any { it.nameAsString in setOf("IFluidTank", "net.minecraftforge.fluids.IFluidTank") }
            val isFluidHandlerItemStack = cls.extendedTypes.any {
                it.nameAsString in setOf("FluidHandlerItemStack", "FluidHandlerItemStackSimple") ||
                    it.nameWithScope in setOf(
                        "net.minecraftforge.fluids.capability.templates.FluidHandlerItemStack",
                        "net.minecraftforge.fluids.capability.templates.FluidHandlerItemStackSimple",
                    )
            }
            if (!isFluidTank && !isFluidHandler && !isIFluidTankOnly && !isFluidHandlerItemStack) continue
            touchedFluidUnit = true
            if (isFluidTank || isFluidHandler || isIFluidTankOnly) {
                if (upgradeFluidHandlerMethods(cls.members, isFluidTank || isIFluidTankOnly, isFluidHandler, cls.isAbstract, pkg)) {
                    changed = true
                }
            }
            if (isFluidHandlerItemStack || isFluidTank || isIFluidTankOnly) {
                if (enforceNonNullGetFluid(cls.members)) {
                    changed = true
                }
            }
            if (isIFluidTankOnly) {
                for (method in cls.methods) {
                    if (method.nameAsString == "getInfo" && method.parameters.isEmpty()) {
                        if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    }
                }
                if (!cls.isAbstract) {
                    if (cls.methods.none { it.nameAsString == "isFluidValid" && it.parameters.size == 1 }) {
                        cls.addMember(StaticJavaParser.parseBodyDeclaration("@Override public boolean isFluidValid(net.minecraftforge.fluids.FluidStack stack) { return true; }"))
                        changed = true
                    }
                    if (cls.methods.none { it.nameAsString == "drain" && it.parameters.size == 2 && "FluidStack" in it.getParameter(0).typeAsString }) {
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "@Override public net.minecraftforge.fluids.FluidStack drain(net.minecraftforge.fluids.FluidStack resource, net.minecraftforge.fluids.capability.IFluidHandler.FluidAction action) { if (resource == null || resource.isEmpty() || !resource.isFluidEqual(getFluid())) return net.minecraftforge.fluids.FluidStack.EMPTY; return drain(resource.getAmount(), action); }"
                            )
                        )
                        changed = true
                    }
                }
            }
        }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface) continue
                val extendsFluid = cls.extendedTypes.any {
                    it.nameAsString == "Fluid" || it.nameWithScope in setOf("net.minecraft.fluid.Fluid", "net.minecraftforge.fluids.Fluid")
                }
                if (extendsFluid) {
                    val hasLegacySuper = cls.constructors.any { ctor ->
                        val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                        first != null && !first.isThis && first.arguments.size in 2..4
                    }
                    if (hasLegacySuper) {
                        cls.extendedTypes.forEach { ext ->
                            if (ext.nameAsString == "Fluid" || ext.nameWithScope in setOf("net.minecraft.fluid.Fluid", "net.minecraftforge.fluids.Fluid")) {
                                ext.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyFluids.LegacyFluid"))
                                changed = true
                            }
                        }
                        touchedFluidUnit = true
                    }
                }
            }
            for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
                if (oce.findCompilationUnit().isEmpty) continue
                if (oce.type.nameAsString == "Fluid" && oce.arguments.size in 3..4) {
                    oce.setType(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyFluids.LegacyFluid"))
                    touchedFluidUnit = true
                    changed = true
                }
                if (oce.anonymousClassBody.isPresent) {
                    val tName = oce.type.nameAsString
                    val isAnonTank = tName in setOf("FluidTank", "IFluidTank")
                    val isAnonHandler = tName in setOf("IFluidHandler", "IFluidHandlerItem")
                    val isAnonFluidItemStack = tName in setOf("FluidHandlerItemStack", "FluidHandlerItemStackSimple")
                    if (isAnonTank || isAnonHandler) {
                        touchedFluidUnit = true
                        if (upgradeFluidHandlerMethods(oce.anonymousClassBody.get(), isAnonTank, isAnonHandler, false, pkg)) {
                            changed = true
                        }
                    }
                    if (isAnonTank || isAnonFluidItemStack) {
                        touchedFluidUnit = true
                        if (enforceNonNullGetFluid(oce.anonymousClassBody.get())) {
                            changed = true
                        }
                    }
                } else if (oce.type.nameAsString == "FluidStack" && oce.arguments.size in 2..3 && collected.needsFluidBridge) {
                    val argsStr = oce.arguments.joinToString(", ") { it.toString() }
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyFluids.createFluidStack($argsStr)"))
                    changed = true
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                if (fa.nameAsString == "FluidRegistry" && fa.scope.toString() == "net.minecraftforge.fluids") {
                    fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyFluids.FluidRegistry"))
                    touchedFluidUnit = true
                    changed = true
                }
            }

        // Convert `fill(..., bool)` / `drain(..., bool)`, `getTankProperties()`, `FluidUtil.getFluidHandler(...)`, `fluid.getLuminosity/getEmptySound/getFillSound`
        val unitMentionsFluid = touchedFluidUnit || cu.imports.any {
            "fluids" in it.nameAsString || "IFluidHandler" in it.nameAsString || "FluidTank" in it.nameAsString
        }
        if (unitMentionsFluid) {
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                val scope = call.scope.orElse(null)
                if (scope is com.github.javaparser.ast.expr.SuperExpr) continue
                val scopeStr = scope?.toString()
                when (call.nameAsString) {
                    "fill", "drain" -> if (call.arguments.size == 2) {
                        val second = call.getArgument(1)
                        val sType = runCatching { second.calculateResolvedType().describe() }.getOrNull()
                        val isBool = sType == "boolean" || second.isBooleanLiteralExpr ||
                            (sType == null && ("doFill" in second.toString() || "doDrain" in second.toString()))
                        val actType = "net.minecraftforge.fluids.capability.IFluidHandler.FluidAction"
                        if (isBool && actType !in second.toString()) {
                            val repl = when {
                                second.isBooleanLiteralExpr && second.asBooleanLiteralExpr().value -> "$actType.EXECUTE"
                                second.isBooleanLiteralExpr && !second.asBooleanLiteralExpr().value -> "$actType.SIMULATE"
                                else -> "(($second) ? $actType.EXECUTE : $actType.SIMULATE)"
                            }
                            call.setArgument(1, StaticJavaParser.parseExpression(repl))
                            changed = true
                        }
                    }
                    "getTankProperties" -> if (call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyFluids.getTankProperties($scopeStr)"))
                        changed = true
                    }
                    "getInfo" -> if (call.arguments.isEmpty() && scopeStr != null && scopeStr !in setOf("this", "super")) {
                        val sType = runCatching { scope?.calculateResolvedType()?.describe() }.getOrNull()
                        if (sType == "net.minecraftforge.fluids.IFluidTank" || sType == "net.minecraftforge.fluids.FluidTank" ||
                            sType == "net.minecraftforge.fluids.capability.templates.FluidTank" ||
                            sType in collected.fluidTankFqns || "tank" in scopeStr.lowercase() || scopeStr == "delegate"
                        ) {
                            call.replace(StaticJavaParser.parseExpression("new $pkg.ModporterLegacyFluids.FluidTankInfo(($scopeStr).getFluid(), ($scopeStr).getCapacity())"))
                            changed = true
                        }
                    }
                    "getFluidHandler" -> if (call.arguments.size in setOf(1, 3) && scopeStr?.substringAfterLast('.') == "FluidUtil") {
                        val p = call.parentNode.orElse(null)
                        val alreadyLazy = p is MethodCallExpr && p.scope.orElse(null) === call &&
                            p.nameAsString in setOf("isPresent", "orElse", "orElseThrow", "ifPresent", "map", "cast", "resolve")
                        if (!alreadyLazy) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fluids.FluidUtil.getFluidHandler(${call.arguments.joinToString(", ")}).orElse(null)"))
                            changed = true
                        }
                    }
                    "getFluidContained" -> if (call.arguments.size == 1 && scopeStr?.substringAfterLast('.') == "FluidUtil") {
                        val p = call.parentNode.orElse(null)
                        val alreadyUnwrapped = p is MethodCallExpr && p.scope.orElse(null) === call &&
                            p.nameAsString in setOf("isPresent", "orElse", "orElseThrow", "ifPresent", "map", "filter")
                        if (!alreadyUnwrapped) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fluids.FluidUtil.getFluidContained(${call.getArgument(0)}).filter(modporterFluid -> !modporterFluid.isEmpty()).orElse(null)"))
                            changed = true
                        }
                    }
                    "getLuminosity", "getEmptySound", "getFillSound", "getColor", "getTemperature", "isGaseous" -> if (call.arguments.size <= 1 && scopeStr != null && "getAttributes()" !in scopeStr) {
                        val sType = runCatching { scope?.calculateResolvedType()?.describe() }.getOrNull()
                        val isFluidCall = sType == "net.minecraft.fluid.Fluid" || sType == "net.minecraftforge.fluids.Fluid" || "fluid" in scopeStr.lowercase()
                        if (isFluidCall && (call.nameAsString != "getColor" || call.arguments.isEmpty() || "fluidstack" in (runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull()?.lowercase() ?: "fluidstack"))) {
                            call.replace(StaticJavaParser.parseExpression("$scopeStr.getAttributes().${call.nameAsString}(${call.arguments.joinToString(", ")})"))
                            changed = true
                        }
                    }
                    "getName" -> if (call.arguments.isEmpty() && scopeStr != null) {
                        val sType = runCatching { scope?.calculateResolvedType()?.describe() }.getOrNull()
                        val varDeclType = (scope as? com.github.javaparser.ast.expr.NameExpr)?.let { ne ->
                            call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                                ?.let { m ->
                                    m.parameters.firstOrNull { it.nameAsString == ne.nameAsString }?.typeAsString
                                        ?: m.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                                            .firstOrNull { it.nameAsString == ne.nameAsString }?.typeAsString
                                }
                        }
                        if (sType == "net.minecraft.fluid.Fluid" || sType == "net.minecraftforge.fluids.Fluid" || varDeclType in setOf("Fluid", "net.minecraft.fluid.Fluid", "net.minecraftforge.fluids.Fluid")) {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyFluids.FluidRegistry.getFluidName($scopeStr)"))
                            changed = true
                        }
                    }
                    "setBlock" -> if (call.arguments.size == 1 && scopeStr != null) {
                        val sType = runCatching { scope?.calculateResolvedType()?.describe() }.getOrNull().orEmpty()
                        val isFluidCall = "Fluid" in sType || "fluid" in scopeStr.lowercase() || "liquid" in scopeStr.lowercase()
                        if (isFluidCall && !sType.endsWith("World") && "world" !in scopeStr.lowercase()) {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyFluids.setFluidBlock($scopeStr, ${call.getArgument(0)})"))
                            changed = true
                        }
                    }
                }
            }
        }
        if (cu.imports.any { "Fluid" in it.nameAsString } && !unitMentionsFluid) {
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                val scope = call.scope.orElse(null) ?: continue
                if (scope is com.github.javaparser.ast.expr.SuperExpr) continue
                val scopeStr = scope.toString()
                if (call.nameAsString == "setBlock" && call.arguments.size == 1) {
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val isFluidCall = "Fluid" in sType || "fluid" in scopeStr.lowercase() || "liquid" in scopeStr.lowercase()
                    if (isFluidCall && !sType.endsWith("World") && "world" !in scopeStr.lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyFluids.setFluidBlock($scopeStr, ${call.getArgument(0)})"))
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun rewriteModelClassesAndCalls(
        cu: CompilationUnit,
        pkg: String,
        statePkg: String,
        collected: Collected,
        sdkContext: Forge1122SdkContext? = null,
        projectClassFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val usesLegacyDynTex = cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any {
            it.type.nameAsString == "DynamicTexture" && it.arguments.size == 2
        }
        if (usesLegacyDynTex) {
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.nameAsString == "DynamicTexture") {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyModels.LegacyDynamicTexture"))
                    changed = true
                }
            }
            cu.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.texture.DynamicTexture" }
        }

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val indexedIcon = collected.effectSprites[classFqn(cu, cls)]
            if (indexedIcon != null && sdkContext?.isProvidedByCatalog("ModporterLegacyModels") != true &&
                cls.methods.none { it.nameAsString == "modporterEffectIcon" }) {
                cls.addImplementedType("$pkg.ModporterLegacyModels.LegacyEffectIcon")
                cls.addMember(StaticJavaParser.parseBodyDeclaration(
                    "@Override public net.minecraft.util.ResourceLocation modporterEffectIcon() { " +
                        "return new net.minecraft.util.ResourceLocation(\"$indexedIcon\"); }"))
                changed = true
            }
            if (collected.customSpriteMap && sdkContext?.isProvidedByCatalog("ModporterLegacyModels") != true &&
                cls.extendedTypes.any { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) in
                    setOf("net.minecraft.potion.Potion", "net.minecraft.potion.Effect") } &&
                cls.methods.none { it.nameAsString == "modporterEffectIcon" }) {
                // The two render paths must bind the same final resource on this effect.
                val icon = cls.fields.filter { it.isFinal && !it.isStatic }.flatMap { it.variables }.singleOrNull {
                    Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) == "net.minecraft.util.ResourceLocation"
                }
                if (icon != null && listOf("renderInventoryEffect", "renderHUDEffect").all { name ->
                        cls.methods.filter { it.nameAsString == name }.flatMap { it.findAll(MethodCallExpr::class.java) }
                            .filter { it.nameAsString == "bindTexture" }.singleOrNull()?.let { call ->
                                call.arguments.size == 1 && call.getArgument(0).toString() == "this.${icon.nameAsString}"
                            } == true
                    }) {
                    cls.addImplementedType("$pkg.ModporterLegacyModels.LegacyEffectIcon")
                    cls.addMember(StaticJavaParser.parseBodyDeclaration(
                        "@Override public net.minecraft.util.ResourceLocation modporterEffectIcon() { return this.${icon.nameAsString}; }"))
                    changed = true
                }
            }
            for (ext in cls.extendedTypes) {
                if (ext.nameAsString == "TextureAtlasSprite") {
                    ext.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyModels.LegacyTextureAtlasSprite"))
                    if (collected.customSpriteMap && cls.methods.none { it.nameAsString == "modporterAnimation" }) {
                        val timing = cls.fields.filterNot { it.isStatic }.flatMap { it.variables }.singleOrNull {
                            Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) ==
                                "net.minecraft.client.resources.data.AnimationMetadataSection"
                        }
                        if (timing != null) cls.addMember(StaticJavaParser.parseBodyDeclaration(
                            "@Override public net.minecraft.client.resources.data.AnimationMetadataSection " +
                                "modporterAnimation() { return this.${timing.nameAsString}; }"))
                    }
                    for (m in cls.methods) {
                        if (m.nameAsString in setOf(
                                "hasCustomLoader", "load", "loadSpriteFrames", "generateMipmaps", "upload",
                                "getUnInterpolatedU", "getUnInterpolatedV", "setIconWidth", "setIconHeight",
                                "hasAnimationMetadata", "clearFramesTextureData", "getFrameTextureData", "setFramesTextureData",
                            )
                        ) {
                            m.annotations.removeIf { it.nameAsString == "Override" }
                        }
                    }
                    changed = true
                } else if (ext.nameAsString in setOf("FastTESR", "ModporterLegacyModels.FastTESR")) {
                    for (m in cls.methods) {
                        if (m.nameAsString == "renderTileEntityFast") {
                            m.annotations.removeIf { it.nameAsString == "Override" }
                        }
                    }
                    changed = true
                }
            }
            val fqn = classFqn(cu, cls)
            val isBakedModel = fqn in collected.bakedModelFqns ||
                cls.implementedTypes.any { it.nameAsString in setOf("IBakedModel", "net.minecraft.client.renderer.block.model.IBakedModel", "net.minecraft.client.renderer.model.IBakedModel") }
            val isOverrideList = cls.extendedTypes.any { it.nameAsString in setOf("ItemOverrideList", "net.minecraft.client.renderer.block.model.ItemOverrideList", "net.minecraft.client.renderer.model.ItemOverrideList") }

            if (isBakedModel) {
                if (!cls.isAbstract && cls.methods.none { it.nameAsString == "isSideLit" && it.parameters.isEmpty() }) {
                    val m = cls.addMethod("isSideLit", Modifier.Keyword.PUBLIC)
                    m.addAnnotation("Override")
                    m.setType("boolean")
                    m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return true;")) }
                    changed = true
                }
                for (method in cls.methods.toList()) {
                    when (method.nameAsString) {
                        "getQuads" -> if (method.parameters.size == 3 && method.getParameter(2).typeAsString == "long") {
                            val origRand = method.getParameter(2).nameAsString
                            val pRand = if (origRand == "modporterRand") "modporterRand_" else "modporterRand"
                            method.getParameter(2).setType("java.util.Random")
                            method.getParameter(2).setName(pRand)
                            method.body.ifPresent { body ->
                                body.statements.add(0, StaticJavaParser.parseStatement("final long $origRand = $pRand != null ? $pRand.nextLong() : 0L;"))
                            }
                            changed = true
                        }
                        "handlePerspective" -> if (method.parameters.size == 1) {
                            val wasPairReturn = "Pair" in method.typeAsString
                            method.setType("net.minecraft.client.renderer.model.IBakedModel")
                            method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
                            method.findAll(MethodCallExpr::class.java).toList().forEach { c ->
                                if (c.nameAsString == "handlePerspective" && c.arguments.size in setOf(1, 2, 3)) {
                                    c.addArgument("matrixStackIn")
                                }
                            }
                            val hasVecmath = cu.imports.any { !it.isStatic && it.nameAsString == "javax.vecmath.Matrix4f" }
                            val matExpr = if (hasVecmath) "$pkg.ModporterLegacyModels.TRSRTransformation.identity().getMatrixVec()" else "$pkg.ModporterLegacyModels.TRSRTransformation.identity().getMatrix()"
                            val pairVarNames = method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                                .filter { "Pair" in it.typeAsString }
                                .map { it.nameAsString }
                                .toSet()
                            method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList().forEach { assign ->
                                val tName = assign.target.toString().substringAfterLast('.')
                                val rhs = assign.value
                                if (tName in pairVarNames && rhs is MethodCallExpr && rhs.nameAsString == "handlePerspective" &&
                                    "Pair.of(" !in rhs.toString()
                                ) {
                                    assign.setValue(StaticJavaParser.parseExpression("org.apache.commons.lang3.tuple.Pair.of($rhs, $matExpr)"))
                                }
                            }
                            method.findAll(ReturnStmt::class.java).toList().forEach { ret ->
                                val e = ret.expression.orElse(null)
                                if (e is MethodCallExpr && e.nameAsString == "of" && e.arguments.size == 2 && "Pair" in e.scope.orElse(null)?.toString().orEmpty()) {
                                    ret.setExpression(e.getArgument(0).clone())
                                } else if (
                                    wasPairReturn &&
                                    e != null &&
                                    e.toString() !in setOf("this", "null") &&
                                    !(e is MethodCallExpr && e.nameAsString == "handlePerspective" && e.arguments.size in setOf(2, 3, 4))
                                ) {
                                    ret.setExpression(StaticJavaParser.parseExpression("($e).getLeft()"))
                                }
                            }
                            changed = true
                        }
                    }
                }
            }

            if (isOverrideList) {
                for (ctor in cls.constructors) {
                    val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (first != null && !first.isThis && first.arguments.size == 1) {
                        first.arguments.clear()
                        changed = true
                    }
                }
                for (method in cls.methods.toList()) {
                    if (method.nameAsString == "handleItemState" && method.parameters.size == 4) {
                        method.setName("getOverrideModel")
                        method.getParameter(2).setType("net.minecraft.client.world.ClientWorld")
                        changed = true
                    } else if (method.nameAsString == "applyOverride" && method.annotations.removeIf { it.nameAsString == "Override" }) {
                        changed = true
                    }
                }
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "applyOverride" && call.arguments.size == 3 &&
                        call.scope.map { s -> "parent" in s.toString().lowercase() || s.toString() in setOf("this", "super") }.orElse(true)
                    ) {
                        call.replace(StaticJavaParser.parseExpression("((net.minecraft.util.ResourceLocation) null)"))
                        changed = true
                    }
                }
            }
            val isModelBoxSub = cls.extendedTypes.any {
                it.nameAsString in setOf("ModelBox", "ModelRenderer.ModelBox") ||
                    it.nameWithScope.endsWith(".ModelBox")
            }
            if (isModelBoxSub) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                    if (!sup.isThis && sup.arguments.size in 10..11) {
                        val mr = sup.getArgument(0)
                        val texU = sup.getArgument(1)
                        val texV = sup.getArgument(2)
                        val x = sup.getArgument(3)
                        val y = sup.getArgument(4)
                        val z = sup.getArgument(5)
                        val dx = sup.getArgument(6)
                        val dy = sup.getArgument(7)
                        val dz = sup.getArgument(8)
                        val delta = sup.getArgument(9)
                        val mirror = if (sup.arguments.size == 11) sup.getArgument(10).toString() else "(($mr).mirror)"
                        sup.replace(
                            StaticJavaParser.parseExplicitConstructorInvocationStmt(
                                "super($texU, $texV, $x, $y, $z, (float) ($dx), (float) ($dy), (float) ($dz), $delta, $delta, $delta, $mirror, ($mr).textureWidth, ($mr).textureHeight);"
                            )
                        )
                        changed = true
                    }
                }
                for (m in cls.methods) {
                    if ((m.nameAsString == "setBoxName" && m.parameters.size == 1) ||
                        (m.nameAsString == "render" && m.parameters.size == 2 && m.getParameter(0).typeAsString.substringAfterLast('.') in setOf("BufferBuilder", "IVertexBuilder"))
                    ) {
                        if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    }
                }
            }
        }

        val hasVecmathMatrix = cu.imports.any { !it.isStatic && it.nameAsString == "javax.vecmath.Matrix4f" }
        // Handle anonymous ItemOverrideList subclasses and trailing `.getRight()` on `IBakedModel.handlePerspective(...)`
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty || !oce.anonymousClassBody.isPresent) continue
            if (oce.type.nameAsString in setOf("ItemOverrideList", "net.minecraft.client.renderer.block.model.ItemOverrideList", "net.minecraft.client.renderer.model.ItemOverrideList")) {
                if (oce.arguments.size == 1) {
                    oce.arguments.clear()
                    changed = true
                }
                for (m in oce.anonymousClassBody.get().filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>()) {
                    if (m.nameAsString == "handleItemState" && m.parameters.size == 4) {
                        m.setName("getOverrideModel")
                        m.getParameter(2).setType("net.minecraft.client.world.ClientWorld")
                        changed = true
                    } else if (m.nameAsString == "applyOverride" && m.annotations.removeIf { it.nameAsString == "Override" }) {
                        changed = true
                    }
                }
                for (call in oce.anonymousClassBody.get().flatMap { it.findAll(MethodCallExpr::class.java) }) {
                    if (call.nameAsString == "applyOverride" && call.arguments.size == 3) {
                        call.replace(StaticJavaParser.parseExpression("((net.minecraft.util.ResourceLocation) null)"))
                        changed = true
                    }
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "getRight" && call.arguments.isEmpty()) {
                val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString == "handlePerspective" && inner.arguments.size == 2 && inner.scope.isPresent) {
                    val msArg = inner.getArgument(1)
                    val ttArg = inner.getArgument(0)
                    val mdl = inner.scope.get()
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.handlePerspectiveMatrix($mdl, $ttArg, $msArg)"))
                    if (cuPkg != pkg) cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString == "LOCATION" && fa.scope.toString() in setOf("White", "ModelLoader.White")) {
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.texture.MissingTextureSprite.getLocation()"))
                changed = true
            } else if (fa.nameAsString == "DYE_COLORS" && fa.scope.toString().substringAfterLast('.') in setOf("ItemDye", "BoneMealItem")) {
                val worldCompatPkg = sdkContext?.bridgePackage("ModporterLegacyWorldCompat", pkg) ?: pkg
                fa.replace(StaticJavaParser.parseExpression("$worldCompatPkg.ModporterLegacyWorldCompat.DYE_COLORS"))
                changed = true
            }
        }
        // Project-wide model, TextureAtlasSprite, BakedQuad, and BlockRendererDispatcher calls
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scope = call.scope.orElse(null)
            val sStr = scope?.toString()
            when (call.nameAsString) {
                "setCustomMeshDefinition" -> if (call.arguments.size == 2 && (sStr == null || sStr.substringAfterLast('.') == "ModelLoader")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.setCustomMeshDefinition(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "setCustomModelResourceLocation" -> if (call.arguments.size == 3 && (sStr == null || sStr.substringAfterLast('.') == "ModelLoader")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.setCustomModelResourceLocation(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                    changed = true
                }
                "getItemModelMesher" -> if (call.arguments.isEmpty() && scope != null &&
                    call.parentNode.orElse(null) !is com.github.javaparser.ast.expr.ConditionalExpr
                ) {
                    call.replace(StaticJavaParser.parseExpression("(($sStr) != null ? ($sStr).getItemModelMesher() : null)"))
                    changed = true
                }
                "register" -> if (call.arguments.size in 2..3 && scope != null) {
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scope)
                    if (sType?.endsWith("ItemModelMesher") == true || "mesher" in sStr.orEmpty().lowercase() || "getItemModelMesher" in sStr.orEmpty()) {
                        val rep = if (call.arguments.size == 2) {
                            "$pkg.ModporterLegacyModels.setCustomModelResourceLocation(${call.getArgument(0)}, 0, ${call.getArgument(1)})"
                        } else {
                            "$pkg.ModporterLegacyModels.setCustomModelResourceLocation(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"
                        }
                        call.replace(StaticJavaParser.parseExpression(rep))
                        changed = true
                    }
                }
                "setCustomStateMapper" -> if (call.arguments.size == 2 && sStr?.substringAfterLast('.') == "ModelLoader") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.setCustomStateMapper(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "defaultTextureGetter" -> if (call.arguments.isEmpty() && sStr?.substringAfterLast('.') == "ModelLoader") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.defaultTextureGetter()"))
                    changed = true
                }
                "addDomain" -> if (call.arguments.size == 1 && "OBJLoader" in sStr.orEmpty()) {
                    call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) { stmt.remove(); changed = true }
                    }
                }
                "registerTESRItemStack" -> if (call.arguments.size == 3 && sStr?.substringAfterLast('.') == "ForgeHooksClient") {
                    call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) { stmt.remove(); changed = true }
                    }
                }
                "bindTileEntitySpecialRenderer" -> if (call.arguments.size == 2 && sStr?.substringAfterLast('.') == "ClientRegistry") {
                    val invoke = "$pkg.ModporterLegacyModels.bindTileEntitySpecialRenderer(${call.getArgument(0)}, ${call.getArgument(1)})"
                    val statement = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    val ctor = call.getArgument(1) as? com.github.javaparser.ast.expr.ObjectCreationExpr
                    if (statement != null && statement.expression === call && ctor != null && !ctor.scope.isPresent &&
                        ctor.arguments.isEmpty() && ctor.anonymousClassBody.isEmpty && call.getArgument(0).isClassExpr &&
                        cu.imports.any { it.nameAsString == "net.minecraftforge.fml.client.registry.ClientRegistry" }) {
                        // Registry-event pre-init runs before client resource packs are installed.
                        // Capture no locals and delay renderer construction until client setup.
                        statement.replace(StaticJavaParser.parseStatement("""
                            {
                                if ("PREINITIALIZATION".equals(System.getProperty("modporter.1165.loaderState"))) {
                                    net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().addListener(
                                        (net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent modporterSetup) ->
                                            modporterSetup.enqueueWork(() -> { $invoke; }));
                                } else {
                                    $invoke;
                                }
                            }
                        """.trimIndent()))
                    } else {
                        call.replace(StaticJavaParser.parseExpression(invoke))
                    }
                    changed = true
                }
                "renderModelBrightness" -> if (call.arguments.size == 4) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.renderModelBrightness(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                    changed = true
                }
                "getRenderer" -> if (call.arguments.size == 1 && scope != null) {
                    val resolvedScope = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scope)
                    val isTesrDispatcher = "TileEntityRendererDispatcher" in sStr.orEmpty() ||
                        resolvedScope?.endsWith("TileEntityRendererDispatcher") == true ||
                        "dispatcher" in sStr.orEmpty().lowercase()
                    if (isTesrDispatcher) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getTileEntityRenderer(${call.getArgument(0)})"))
                        cu.addImport("$pkg.ModporterLegacyModels")
                        changed = true
                    }
                }
                "getTexture" -> if (call.arguments.size == 1 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    val parentBin = call.parentNode.orElse(null) as? com.github.javaparser.ast.expr.BinaryExpr
                    val comparedToNull = parentBin != null && (parentBin.left.toString() == "null" || parentBin.right.toString() == "null")
                    val enclosingMethodName = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).map { it.nameAsString }.orElse("")
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scope)
                    val isTexMgr = sType == "net.minecraft.client.renderer.texture.TextureManager" ||
                        sStr.orEmpty().let {
                            it.endsWith(".getTextureManager()") || it.endsWith(".textureManager") || it.endsWith(".renderEngine") ||
                                it == "textureManager" || it == "renderEngine"
                        }
                    if (isTexMgr && !comparedToNull && enclosingMethodName != "getOrLoadTexture" && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getOrLoadTexture($scope, ${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "putBrightness4" -> if (call.arguments.size == 4 && scope != null) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.putBrightness4($scope, ${call.arguments.joinToString(", ")})"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
                "putColorMultiplier" -> if (call.arguments.size == 4 && scope != null) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.putColorMultiplier($scope, ${call.arguments.joinToString(", ")})"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
                "putPosition" -> if (call.arguments.size == 3 && scope != null) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.putPosition($scope, ${call.arguments.joinToString(", ")})"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
                "getIconName" -> if (call.arguments.isEmpty() && scope != null) {
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scope)
                    if (sType?.endsWith("TextureAtlasSprite") == true || "sprite" in sStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$scope.getName().toString()"))
                        changed = true
                    }
                }
                "getTextureExtry" -> if (call.arguments.size == 1 && scope != null) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getTextureEntry($scope, ${call.getArgument(0)})"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
                "getBasePath" -> if (call.arguments.isEmpty() && scope != null) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getAtlasBasePath($scope)"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
                "addSprite" -> if (call.arguments.size == 1 && scope != null &&
                    call.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt
                ) {
                    val p = call.parentNode.orElse(null)
                    val expectsSprite = p is com.github.javaparser.ast.body.VariableDeclarator ||
                        p is com.github.javaparser.ast.expr.AssignExpr ||
                        p is com.github.javaparser.ast.stmt.ReturnStmt ||
                        p is MethodCallExpr
                    if (expectsSprite) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.registerAndGetSprite($scope, ${call.getArgument(0)})"))
                        cu.addImport("$pkg.ModporterLegacyModels")
                        changed = true
                    }
                }
                "getRenderPass" -> if (call.arguments.isEmpty() && sStr?.substringAfterLast('.') == "MinecraftForgeClient") {
                    call.replace(StaticJavaParser.parseExpression("0"))
                    changed = true
                }
                "setRenderPass" -> if (call.arguments.size == 1 && sStr?.substringAfterLast('.') in setOf("MinecraftForgeClient", "ForgeHooksClient")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.setRenderPass(${call.getArgument(0)})"))
                    changed = true
                }
                "getRenderLayer" -> if (call.arguments.isEmpty() && sStr?.substringAfterLast('.') == "MinecraftForgeClient") {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderType.getCutout()"))
                    changed = true
                }
                "reserveStencilBit" -> if (call.arguments.isEmpty() && sStr?.substringAfterLast('.') == "MinecraftForgeClient") {
                    call.replace(StaticJavaParser.parseExpression("0"))
                    changed = true
                }
                "getRegionRenderCache" -> if (call.arguments.size == 2 && sStr?.substringAfterLast('.') == "MinecraftForgeClient") {
                    call.replace(call.getArgument(0).clone())
                    changed = true
                }
                "getObject" -> if (call.arguments.size == 1 && sStr?.endsWith("getModelRegistry()") == true) {
                    call.setName("get")
                    changed = true
                }
                "getExtendedState" -> if (call.arguments.size == 3 && scope != null) {
                    call.replace(call.getArgument(0).clone())
                    changed = true
                }
                "getActualState" -> if (call.arguments.size == 2 && scope != null) {
                    call.replace(scope.clone())
                    changed = true
                }
                "getValidStates" -> if (call.arguments.isEmpty() && scope is MethodCallExpr && scope.nameAsString == "getBlockState" && scope.arguments.isEmpty()) {
                    scope.setName("getStateContainer")
                    changed = true
                }
                "getValidRotations" -> if (call.arguments.size == 2 && scope != null) {
                    if (scope is com.github.javaparser.ast.expr.SuperExpr) {
                        val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val superInProject = encCls?.extendedTypes?.any { ext ->
                            Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext) in projectClassFqns
                        } == true
                        if (!superInProject) {
                            call.replace(StaticJavaParser.parseExpression("$statePkg.ModporterLegacyBlockState.getValidRotations(this, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                            changed = true
                        }
                    } else {
                        call.replace(StaticJavaParser.parseExpression("$statePkg.ModporterLegacyBlockState.getValidRotations($scope, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "rotateBlock" -> if (call.arguments.size == 3 && scope != null) {
                    if (scope is com.github.javaparser.ast.expr.SuperExpr) {
                        val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val superInProject = encCls?.extendedTypes?.any { ext ->
                            Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext) in projectClassFqns
                        } == true
                        if (!superInProject) {
                            call.replace(StaticJavaParser.parseExpression("$statePkg.ModporterLegacyBlockState.rotateBlock(this, ${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                            changed = true
                        }
                    } else {
                        call.replace(StaticJavaParser.parseExpression("$statePkg.ModporterLegacyBlockState.rotateBlock($scope, ${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                        changed = true
                    }
                }
                "getFormat" -> if (call.arguments.isEmpty() && scope != null) {
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType?.endsWith("BakedQuad") == true || "quad" in sStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.vertex.DefaultVertexFormats.BLOCK"))
                        changed = true
                    }
                }
                "shouldApplyDiffuseLighting", "isShade" -> if (call.arguments.isEmpty() && scope != null) {
                    call.setName("applyDiffuseLighting")
                    changed = true
                }
                "getUvOffsetById" -> if (call.arguments.size == 1 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getUvOffsetById($scope, ${call.getArgument(0)})"))
                    changed = true
                }
                "getIntegerSize" -> if (call.arguments.isEmpty() && scope != null) {
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType?.endsWith("VertexFormat") == true || "format" in sStr.orEmpty().lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("($scope.getSize() / 4)"))
                        changed = true
                    }
                }
                "addVertexData" -> if (call.arguments.size == 1 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    val a0 = call.getArgument(0)
                    val qArg = if (a0 is MethodCallExpr && a0.nameAsString == "getVertexData" && a0.scope.isPresent) {
                        a0.scope.get()
                    } else a0
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.putBakedQuad($scope, $qArg)"))
                    changed = true
                }
                "renderQuadColor" -> if (call.arguments.size == 3 && sStr?.substringAfterLast('.') == "LightUtil") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.renderQuadColor(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "getByteBuffer" -> if (call.arguments.isEmpty() && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getByteBuffer($scope)"))
                    changed = true
                }
                "getVertexCount" -> if (call.arguments.isEmpty() && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getVertexCount($scope)"))
                    changed = true
                }
                "getDrawMode" -> if (call.arguments.isEmpty() && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getDrawMode($scope)"))
                    changed = true
                }
                "reset" -> if (call.arguments.isEmpty() && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    val block = stmt?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt
                    val idx = if (stmt != null && block != null) block.statements.indexOf(stmt) else -1
                    val prevCall = if (idx > 0) (block!!.statements[idx - 1] as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr else null
                    if (prevCall != null && prevCall.nameAsString == "finishDrawing" && prevCall.arguments.isEmpty() && prevCall.scope.map { it.toString() == sStr }.orElse(false)) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.resetBuffer($scope)"))
                        changed = true
                    }
                }
                "renderModel" -> if (call.arguments.size == 6 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    val a4Type = runCatching { call.getArgument(4).calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val a1Type = runCatching { call.getArgument(1).calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (a1Type != "net.minecraft.util.math.BlockPos" && a4Type != "long" && "BufferBuilder" !in call.getArgument(5).toString()) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.renderBlockModel($scope, ${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
                "getFrameTextureData" -> if (call.arguments.size == 1 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getFrameTextureData($scope, ${call.getArgument(0)})"))
                    changed = true
                }
                "getOriginX", "getOriginY" -> if (call.arguments.isEmpty() && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("0"))
                    changed = true
                }
                "uploadTextureMipmap" -> if (call.arguments.size == 7 && sStr?.substringAfterLast('.') == "TextureUtil") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.uploadTextureMipmap(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "generateMipmapData" -> if (call.arguments.size == 3 && sStr?.substringAfterLast('.') == "TextureUtil") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.generateMipmapData(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "handleItemState" -> if (call.arguments.size == 4 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.handleItemState($scope, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "setTextureEntry" -> if (call.arguments.size == 1 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.setTextureEntry($scope, ${call.getArgument(0)})"))
                    changed = true
                }
                "getMipmapLevels" -> if (call.arguments.isEmpty() && scope != null) {
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType in setOf("net.minecraft.client.renderer.texture.TextureMap", "net.minecraft.client.renderer.texture.AtlasTexture") ||
                        "texturemap" in sStr.orEmpty().lowercase() || "atlas" in sStr.orEmpty().lowercase()
                    ) {
                        call.replace(StaticJavaParser.parseExpression("0"))
                        changed = true
                    }
                }
                "registerSprite" -> if (call.arguments.size == 1 && scope != null) {
                    val enclosingMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val stitchParam = enclosingMethod?.parameters?.firstOrNull { "TextureStitchEvent" in it.typeAsString }
                    val isStandaloneStmt = (call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression === call
                    val parentNode = call.parentNode.orElse(null)
                    val expectsSprite = !isStandaloneStmt && (
                        parentNode is com.github.javaparser.ast.body.VariableDeclarator ||
                            parentNode is com.github.javaparser.ast.expr.AssignExpr ||
                            parentNode is com.github.javaparser.ast.stmt.ReturnStmt ||
                            parentNode is MethodCallExpr
                        )
                    val isDirectMap = scope is MethodCallExpr && scope.nameAsString == "getMap" && scope.arguments.isEmpty() &&
                        (stitchParam == null || scope.scope.map { it.toString() == stitchParam.nameAsString }.orElse(false))
                    val localMapMatches = stitchParam != null && scope is NameExpr && enclosingMethod.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { vd ->
                        vd.nameAsString == scope.nameAsString &&
                            vd.initializer.orElse(null).let { init ->
                                init is MethodCallExpr && init.nameAsString == "getMap" && init.arguments.isEmpty() &&
                                    init.scope.map { it.toString() == stitchParam.nameAsString }.orElse(false)
                            }
                    }
                    if (expectsSprite && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                        val stitchSimple = stitchParam?.typeAsString?.substringAfterLast('.')
                        val isPreOrBaseStitch = stitchSimple == "TextureStitchEvent" || stitchSimple == "Pre"
                        val useEventScope = isPreOrBaseStitch && (isDirectMap || localMapMatches)
                        if (useEventScope && stitchSimple == "TextureStitchEvent") {
                            stitchParam!!.setType(StaticJavaParser.parseType("net.minecraftforge.client.event.TextureStitchEvent.Pre"))
                        }
                        val targetScope = if (useEventScope) stitchParam!!.nameAsString else scope.toString()
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.registerAndGetSprite($targetScope, ${call.getArgument(0)})"))
                        cu.addImport("$pkg.ModporterLegacyModels")
                        changed = true
                    } else if (stitchParam != null && isStandaloneStmt && (isDirectMap || localMapMatches)) {
                        if (stitchParam.typeAsString.substringAfterLast('.') == "TextureStitchEvent") {
                            stitchParam.setType(StaticJavaParser.parseType("net.minecraftforge.client.event.TextureStitchEvent.Pre"))
                        }
                        call.replace(StaticJavaParser.parseExpression("${stitchParam.nameAsString}.addSprite($pkg.ModporterLegacyModels.normalizeSpriteLocation(${call.getArgument(0)}))"))
                        changed = true
                    } else if (!isDirectMap && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.registerSprite($scope, ${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "getTextureData" -> if (call.arguments.isEmpty() && usesLegacyDynTex && scope != null) {
                    call.setName("getLegacyPixels")
                    changed = true
                }
                "handlePerspective" -> if (call.arguments.size == 1 && scope != null && sStr != "PerspectiveMapWrapper") {
                    val enclosingMethod = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    if (enclosingMethod?.nameAsString != "handlePerspective") {
                        val matExpr = if (hasVecmathMatrix) {
                            "$pkg.ModporterLegacyModels.TRSRTransformation.identity().getMatrixVec()"
                        } else {
                            "$pkg.ModporterLegacyModels.TRSRTransformation.identity().getMatrix()"
                        }
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "org.apache.commons.lang3.tuple.Pair.of($sStr.handlePerspective(${call.getArgument(0)}, new com.mojang.blaze3d.matrix.MatrixStack()), $matExpr)"
                            )
                        )
                        changed = true
                    }
                }
                "apply" -> if (call.arguments.size == 1 && scope != null && (sStr == "state" || sStr?.lowercase()?.contains("state") == true)) {
                    val argStr = call.getArgument(0).toString()
                    if ("Optional.of(" in argStr) {
                        call.setName("applyPart")
                        call.setArgument(0, StaticJavaParser.parseExpression("($argStr).orElse(null)"))
                        changed = true
                    }
                }
                "getMatrix" -> if (call.arguments.isEmpty() && hasVecmathMatrix && sStr != null && ("TRSRTransformation" in sStr || "transform" in sStr.lowercase())) {
                    val p = call.parentNode.orElse(null)
                    if (p is com.github.javaparser.ast.expr.AssignExpr || p is com.github.javaparser.ast.body.VariableDeclarator) {
                        call.setName("getMatrixVec")
                        changed = true
                    }
                }
                "getQuads" -> if (call.arguments.size == 3) {
                    val third = call.getArgument(2)
                    val tStr = third.toString()
                    val tDesc = runCatching { third.calculateResolvedType().describe() }.getOrNull()
                    val hasLongLocal = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java)
                        .orElse(null)?.body?.orElse(null)?.toString()?.contains("final long $tStr =") == true
                    if (tStr == "0" || tStr == "0L" || tDesc == "long" || tDesc == "int" || hasLongLocal) {
                        call.setArgument(2, StaticJavaParser.parseExpression("new java.util.Random($tStr)"))
                        changed = true
                    }
                }
                "getMatrix4d" -> if (call.arguments.isEmpty() && scope != null) {
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraft.client.renderer.block.model.ModelRotation" ||
                        sType == "net.minecraft.client.renderer.model.ModelRotation" ||
                        "rot" in sStr.orEmpty().lowercase()
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$sStr.getRotation().getMatrix()"))
                        changed = true
                    }
                }
                "renderBlock" -> if (call.arguments.size == 4 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.renderBlockToBuffer($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "postRender" -> if (call.arguments.size == 1 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val isModelRenderer = sType.endsWith("ModelRenderer") ||
                        (scope !is com.github.javaparser.ast.expr.ThisExpr &&
                            ("model" in sStr.orEmpty().lowercase() || "part" in sStr.orEmpty().lowercase() || "box" in sStr.orEmpty().lowercase()))
                    if (isModelRenderer) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.postRender($scope, ${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "renderModelBrightnessColor" -> if (call.arguments.size == 5 && scope != null && scope !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.renderModelBrightnessColor($scope, ${call.arguments.joinToString(", ")})"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
                "getRotationX", "getRotationZ", "getRotationYZ", "getRotationXY", "getRotationXZ" -> if (
                    call.arguments.isEmpty() && sStr?.substringAfterLast('.') == "ActiveRenderInfo"
                ) {
                    val suffix = call.nameAsString.removePrefix("getRotation")
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getActiveRenderRotation$suffix()"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
                "drawSelectionBoundingBox" -> if (call.arguments.size == 5 && sStr?.substringAfterLast('.') in setOf("RenderGlobal", "WorldRenderer")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.drawSelectionBoundingBox(${call.arguments.joinToString(", ")})"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
                else -> if (call.arguments.size == 1 && call.getArgument(0).toString() in setOf("BlockRenderLayer.class", "RenderType.class")) {
                    val resolvedOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    val methodSig = resolvedOwner?.let { owner ->
                        sdkContext?.sourceIndex?.findMethod(owner, call.nameAsString)?.signature
                    }
                    if (methodSig != null && "java/lang/Enum<" in methodSig) {
                        val retSig = methodSig.substringAfter(')').substringAfter('L').substringBefore('<').substringBefore(';').replace('/', '.')
                        val samMethods = sdkContext?.sourceIndex?.declaredMethods(retSig)?.filter { it.isAbstract }
                        val arity = samMethods?.firstOrNull()?.desc?.let { d ->
                            Regex("""L[^;]+;|\[*[ZBCSIFDJ]""").findAll(d.substring(1, d.indexOf(')'))).count()
                        } ?: 2
                        val lambdaExpr = if (arity == 2) {
                            "(String modporterKey, com.google.gson.JsonElement modporterEl) -> $pkg.ModporterLegacyModels.parseRenderLayer(net.minecraft.util.JSONUtils.getString(modporterEl, modporterKey))"
                        } else {
                            "(String modporterKey) -> $pkg.ModporterLegacyModels.parseRenderLayer(modporterKey)"
                        }
                        val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
                        call.replace(StaticJavaParser.parseExpression(lambdaExpr))
                        if (parentCall != null && parentCall.nameAsString == "get" && parentCall.arguments.size == 3 && parentCall.typeArguments.isEmpty) {
                            parentCall.setTypeArguments(StaticJavaParser.parseType("net.minecraft.client.renderer.RenderType"))
                        }
                        changed = true
                    }
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "add" && call.arguments.size == 1) {
                val cubeScope = call.scope.orElse(null) as? FieldAccessExpr
                val oce = call.getArgument(0) as? com.github.javaparser.ast.expr.ObjectCreationExpr
                if (cubeScope != null && cubeScope.nameAsString == "cubeList" && oce != null &&
                    (oce.type.nameAsString == "ModelBox" || oce.type.nameWithScope == "ModelRenderer.ModelBox" || oce.type.nameWithScope.endsWith(".ModelBox")) &&
                    oce.arguments.size in 10..11
                ) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.addLegacyBox(${oce.arguments.joinToString(", ")})"))
                    changed = true
                }
            }
        }
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString == "BakedQuad" && oce.arguments.size == 6) {
                oce.arguments.removeAt(5)
                changed = true
            } else if ((oce.type.nameAsString == "ModelBox" || oce.type.nameWithScope == "ModelRenderer.ModelBox" || oce.type.nameWithScope.endsWith(".ModelBox")) &&
                oce.arguments.size in 10..11
            ) {
                val pkgModelBox = if (cuPkg.isEmpty()) "ModelBox" else "$cuPkg.ModelBox"
                val hasCustomModelBox = (oce.type.nameAsString == "ModelBox" &&
                    (pkgModelBox in projectClassFqns ||
                        cu.findAll(ClassOrInterfaceDeclaration::class.java).any { it.nameAsString == "ModelBox" })) ||
                    cu.imports.any { imp ->
                        val n = imp.nameAsString
                        n.endsWith(".ModelBox") && !n.startsWith("net.minecraft.") && "ModporterLegacyModels" !in n
                    }
                if (!hasCustomModelBox) {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.newModelBox(${oce.arguments.joinToString(", ")})"))
                    changed = true
                }
            } else if (oce.type.nameAsString == "VertexFormat" && oce.arguments.isEmpty() && !oce.anonymousClassBody.isPresent) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.client.renderer.vertex.VertexFormat(com.google.common.collect.ImmutableList.of())"))
                changed = true
            } else if (oce.type.nameAsString == "DynamicTexture" && oce.arguments.size == 1) {
                val arg0 = oce.getArgument(0)
                val aType = runCatching { arg0.calculateResolvedType().describe() }.getOrNull().orEmpty()
                if (aType == "java.awt.image.BufferedImage" || "ImageIO" in arg0.toString() || "buffered" in arg0.toString().lowercase()) {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.createDynamicTexture($arg0)"))
                    changed = true
                }
            }
        }
        val hasBufferedImageImport = cu.imports.any { it.nameAsString == "java.awt.image.BufferedImage" }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "registerImageLayerSupplier" && call.arguments.size == 2 &&
                call.scope.map { it.toString().substringAfterLast('.') == "MinecraftForgeClient" }.orElse(false)
            ) {
                val arg1 = call.getArgument(1)
                val arg1Str = arg1.toString()
                if (hasBufferedImageImport || "BufferedImage" in arg1Str) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.registerImageLayerSupplier(${call.getArgument(0)}, $arg1)"))
                    changed = true
                }
            }
        }
        for (ioe in cu.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).toList()) {
            if (ioe.findCompilationUnit().isEmpty) continue
            if (ioe.type.asString().substringAfterLast('.') == "TransformType") {
                val lhs = ioe.expression
                if (lhs !is com.github.javaparser.ast.expr.CastExpr || lhs.typeAsString != "Object") {
                    ioe.setExpression(StaticJavaParser.parseExpression("((Object) ($lhs))"))
                    changed = true
                }
            }
        }
        for (stmt in cu.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val call = stmt.expression as? MethodCallExpr ?: continue
            if (call.nameAsString == "addElement" && call.arguments.size == 1 && call.scope.isPresent) {
                val sc = call.scope.get()
                val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                val scLower = sc.toString().lowercase()
                if (sType?.endsWith("VertexFormat") == true || "format" in scLower) {
                    val fName = sc.toString().substringAfterLast('.')
                    val encCls = stmt.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    encCls?.fields?.forEach { fd ->
                        if (fd.variables.any { it.nameAsString == fName }) {
                            fd.modifiers.removeIf { it.keyword == Modifier.Keyword.FINAL }
                        }
                    }
                    stmt.replace(StaticJavaParser.parseStatement("$sc = $pkg.ModporterLegacyModels.appendVertexFormatElement($sc, ${call.getArgument(0)});"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "getTextureOffset" && call.arguments.size == 1 && call.scope.isPresent) {
                val sc = call.scope.get()
                val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                if (sType?.let { "Model" in it } == true || "model" in sc.toString().lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.getTextureOffset($sc, ${call.getArgument(0)})"))
                    cu.addImport("$pkg.ModporterLegacyModels")
                    changed = true
                }
            }
        }
        val offsetFieldAssignTargets = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<FieldAccessExpr, Boolean>())
        for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            if (fa.nameAsString !in setOf("offsetX", "offsetY", "offsetZ") || assign.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) continue
            val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
            val tail = fa.scope.toString().substringAfterLast('.')
            val paramHasModelRenderer = "ModelRenderer" in fa.scope.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java)
                .orElse(null)?.parameters?.firstOrNull { it.nameAsString == tail }?.typeAsString.orEmpty()
            val isModelRenderer = sType?.substringAfterLast('.') == "ModelRenderer" ||
                paramHasModelRenderer ||
                (sType == null && tail in setOf("modelRenderer", "bipedHead", "bipedHeadwear", "bipedBody", "bipedRightArm", "bipedLeftArm", "bipedRightLeg", "bipedLeftLeg"))
            if (isModelRenderer) {
                offsetFieldAssignTargets += fa
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa in offsetFieldAssignTargets) continue
            if (fa.nameAsString !in setOf("offsetX", "offsetY", "offsetZ")) continue
            val p = fa.parentNode.orElse(null)
            if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) continue
            val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
            val tail = fa.scope.toString().substringAfterLast('.')
            val paramHasModelRenderer = "ModelRenderer" in fa.scope.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java)
                .orElse(null)?.parameters?.firstOrNull { it.nameAsString == tail }?.typeAsString.orEmpty()
            val isModelRenderer = sType?.substringAfterLast('.') == "ModelRenderer" ||
                paramHasModelRenderer ||
                (sType == null && tail in setOf("modelRenderer", "bipedHead", "bipedHeadwear", "bipedBody", "bipedRightArm", "bipedLeftArm", "bipedRightLeg", "bipedLeftLeg"))
            if (isModelRenderer) {
                val getter = when (fa.nameAsString) {
                    "offsetX" -> "getOffsetX"
                    "offsetY" -> "getOffsetY"
                    else -> "getOffsetZ"
                }
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.$getter(${fa.scope})"))
                changed = true
            }
        }
        fun offsetNodeDepth(n: com.github.javaparser.ast.Node): Int {
            var d = 0
            var cur: com.github.javaparser.ast.Node? = n
            while (cur != null) { d++; cur = cur.parentNode.orElse(null) }
            return d
        }
        for (fa in offsetFieldAssignTargets.sortedByDescending { offsetNodeDepth(it) }) {
            if (fa.findCompilationUnit().isEmpty) continue
            val assign = fa.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr ?: continue
            val setter = when (fa.nameAsString) {
                "offsetX" -> "setOffsetX"
                "offsetY" -> "setOffsetY"
                else -> "setOffsetZ"
            }
            assign.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.$setter(${fa.scope}, (float) (${assign.value}))"))
            changed = true
        }
        for (ioe in cu.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).toList()) {
            if (ioe.findCompilationUnit().isEmpty) continue
            when (ioe.type.asString().substringAfterLast('.')) {
                "LayerBipedArmor" -> {
                    ioe.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.layers.BipedArmorLayer"))
                    changed = true
                }
                "LayerHeldItem" -> {
                    ioe.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.layers.HeldItemLayer"))
                    changed = true
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "isAssignableFrom" && call.arguments.size == 1) {
                val scopeExpr = call.scope.orElse(null) as? com.github.javaparser.ast.expr.ClassExpr ?: continue
                val arg0 = call.getArgument(0) as? NameExpr ?: continue
                val lambda = call.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null) ?: continue
                val firstParam = lambda.parameters.firstOrNull()?.nameAsString ?: continue
                val forEachCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: continue
                if (firstParam == arg0.nameAsString && forEachCall.nameAsString == "forEach" &&
                    forEachCall.scope.map { it.toString().substringAfterLast('.') in setOf("renderers", "entityRenderMap") }.orElse(false)
                ) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.isEntityTypeOfClass($arg0, ${scopeExpr.type}.class)"))
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString == "INSTANCE" && fa.scope.toString().let { it.endsWith("TRSRDeserializer") || "ForgeBlockStateV1.TRSRDeserializer" in it }) {
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyModels.TRSR_DESERIALIZER"))
                cu.addImport("$pkg.ModporterLegacyModels")
                cu.imports.removeIf { "ForgeBlockStateV1" in it.nameAsString }
                changed = true
            }
        }
        return changed
    }

    private fun rewriteLegacyBlockStateCalls(cu: CompilationUnit, statePkg: String): Boolean {
        var changed = false
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "create" && call.arguments.size >= 3 &&
                call.scope.map { it.toString().substringAfterLast('.') in setOf("PropertyEnum", "EnumProperty") }.orElse(false)
            ) {
                call.setScope(StaticJavaParser.parseExpression("$statePkg.ModporterLegacyBlockState"))
                call.setName("createEnumProperty")
                changed = true
            }
        }
        return changed
    }

    private fun rewriteRecipeAndWorldCalls(
        cu: CompilationUnit,
        pkg: String,
        hasCustomMaterials: Boolean = false,
        extensibleEnumRequests: Map<String, Set<Int>> = emptyMap(),
        sdkContext: Forge1122SdkContext? = null,
        mapDataFqns: Set<String> = emptySet(),
        projectEntityFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val usesTaskCompat = cu.imports.any {
            it.nameAsString in setOf(
                "net.minecraft.entity.ai.EntityAITasks",
                "net.minecraft.entity.ai.goal.GoalSelector",
                "net.minecraft.entity.ai.EntityAITasks.EntityAITaskEntry",
                "net.minecraft.entity.ai.goal.PrioritizedGoal",
            )
        } || "PrioritizedGoal" in cu.toString() || "EntityAITaskEntry" in cu.toString() || "LegacyGoalSelector" in cu.toString()
        for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            val tgt = assign.target
            if (tgt is com.github.javaparser.ast.expr.ArrayAccessExpr && assign.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                val arrName = tgt.name
                if (arrName is MethodCallExpr && arrName.nameAsString == "getBlockStorageArray" && arrName.arguments.isEmpty() && arrName.scope.isPresent) {
                    val chunkExpr = arrName.scope.get()
                    assign.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setBlockStorage($chunkExpr, ${tgt.index}, ${assign.value})"))
                    changed = true
                    continue
                }
            }
            if (tgt is FieldAccessExpr && tgt.nameAsString == "using" && assign.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN && usesTaskCompat) {
                val sType = runCatching { tgt.scope.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, tgt.scope)
                val tail = tgt.scope.toString().substringAfterLast('.').lowercase()
                if ((sType != null && ("PrioritizedGoal" in sType || "EntityAITaskEntry" in sType)) || "task" in tail || "entry" in tail) {
                    assign.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setGoalRunning(${tgt.scope}, ${assign.value})"))
                    changed = true
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList().asReversed()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString == "VARIANT" && fa.scope.toString().substringAfterLast('.') in setOf("WallBlock", "BlockWall")) {
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.block.WallBlock.UP"))
                changed = true
                continue
            }
            if (fa.nameAsString == "NULL_BLOCK_STORAGE" && fa.scope.toString().substringAfterLast('.') == "Chunk") {
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.NULL_BLOCK_STORAGE"))
                changed = true
                continue
            } else if (fa.nameAsString == "precipitationHeightMap") {
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getPrecipitationHeightMap(${fa.scope})"))
                changed = true
                continue
            } else if (fa.nameAsString == "taskEntries" && fa.scope.toString() !in setOf("this", "super")) {
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getTaskEntries(${fa.scope})"))
                changed = true
                continue
            } else if (fa.nameAsString in setOf("tasks", "targetTasks")) {
                val enc = fa.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val declaresOwn = enc?.fields?.any { f -> f.variables.any { it.nameAsString == fa.nameAsString } } == true
                if (!declaresOwn) {
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val sTail = fa.scope.toString().substringAfterLast('.').lowercase()
                    if (fa.scope.toString() in setOf("this", "super") ||
                        (sType != null && ("Entity" in sType || "MobEntity" in sType)) ||
                        sTail in setOf("horse", "entity", "mob", "target")
                    ) {
                        fa.setName(if (fa.nameAsString == "tasks") "goalSelector" else "targetSelector")
                        changed = true
                        continue
                    }
                }
            } else if (usesTaskCompat && fa.nameAsString in setOf("action", "priority", "using")) {
                val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                val sTail = fa.scope.toString().substringAfterLast('.').lowercase()
                val p = fa.parentNode.orElse(null)
                if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) &&
                    ((sType != null && ("PrioritizedGoal" in sType || "EntityAITaskEntry" in sType)) || "task" in sTail || "entry" in sTail)
                ) {
                    val rep = when (fa.nameAsString) {
                        "action" -> "${fa.scope}.getGoal()"
                        "priority" -> "${fa.scope}.getPriority()"
                        else -> "${fa.scope}.isRunning()"
                    }
                    fa.replace(StaticJavaParser.parseExpression(rep))
                    changed = true
                    continue
                }
            }
            if (fa.nameAsString == "villageCollection") {
                val p = fa.parentNode.orElse(null)
                if (p is MethodCallExpr && p.nameAsString == "getVillageList" && p.arguments.isEmpty()) {
                    p.replace(StaticJavaParser.parseExpression("java.util.Collections.<$pkg.ModporterLegacyWorldCompat.Village>emptyList()"))
                    changed = true
                }
            } else if (fa.nameAsString == "loadedEntityList") {
                val s = fa.scope
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getLoadedEntities($s)"))
                changed = true
            } else if (fa.nameAsString == "MAX_ENTITY_RADIUS" && fa.scope.toString().substringAfterLast('.') == "World") {
                fa.setScope(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat"))
                changed = true
            } else if (fa.nameAsString == "topBlock" &&
                fa.scope !is com.github.javaparser.ast.expr.ThisExpr &&
                (fa.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr)?.target !== fa
            ) {
                fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getGenerationSettings().getSurfaceBuilderConfig().getTop()"))
                changed = true
            } else if (fa.nameAsString == "provider" && fa.scope.toString() !in setOf("this", "super")) {
                val p = fa.parentNode.orElse(null)
                val inSuperCall = fa.findAncestor(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).isPresent
                val handledDirectlyByCommonPass = p is MethodCallExpr && p.scope.orElse(null) === fa &&
                    p.nameAsString in setOf("canRespawnHere", "doesWaterVaporize", "isNether", "getDimension", "getDimensionType")
                val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                val sStr = fa.scope.toString()
                val isWorldReceiver = (sType != null && (sType == "net.minecraft.world.World" ||
                    sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.world.World") == true ||
                    sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.world.World") == true)) ||
                    (sType == null && ("world" in sStr.lowercase() || sStr in setOf("w", "worldObj")))
                if (isWorldReceiver && !inSuperCall && !handledDirectlyByCommonPass && !(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                    fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.worldProvider(${fa.scope})"))
                    changed = true
                }
            } else if (fa.nameAsString == "dimension" && fa.scope.toString() !in setOf("this", "super")) {
                val p = fa.parentNode.orElse(null)
                val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                val isEntityOrMapData = (sType != null && (
                    sType == "net.minecraft.world.storage.MapData" ||
                        sType in mapDataFqns ||
                        mapDataFqns.any { it.substringAfterLast('.') == sType } ||
                        sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.world.storage.MapData") == true ||
                        sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.world.storage.MapData") == true ||
                        sType == "net.minecraft.entity.Entity" ||
                        sType.startsWith("net.minecraft.entity.") ||
                        sType in projectEntityFqns ||
                        projectEntityFqns.any { it.substringAfterLast('.') == sType } ||
                        sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.entity.Entity") == true ||
                        sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.entity.Entity") == true
                    )) || (sType == null && fa.scope.toString().substringAfterLast('.').lowercase() in setOf("player", "entity", "mapdata"))
                if (isEntityOrMapData) {
                    if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa && p.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                        p.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.noopSetDimension(${fa.scope}, ${p.value})"))
                        changed = true
                    } else if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                        fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.dimensionId(${fa.scope})"))
                        changed = true
                    }
                }
            }
        }
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList().asReversed()) {
            if (oce.findCompilationUnit().isEmpty) continue
            when {
                oce.type.nameAsString == "LootEntryTable" && oce.arguments.size == 5 -> {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.tableLootEntry(${oce.arguments.joinToString(", ")})"))
                    changed = true
                }
                oce.type.nameAsString == "LootPool" && oce.arguments.size == 5 -> {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.lootPool(${oce.arguments.joinToString(", ")})"))
                    changed = true
                }
                oce.type.nameAsString == "LootTable" && oce.arguments.size == 1 -> {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.lootTable(${oce.getArgument(0)})"))
                    changed = true
                }
                oce.type.nameAsString in setOf("LootEntryItem", "ItemLootEntry") && oce.arguments.size == 6 -> {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.itemLootEntry(${oce.arguments.joinToString(", ")})"))
                    changed = true
                }
                oce.type.nameAsString == "RandomChance" && oce.arguments.size == 1 -> {
                    oce.replace(StaticJavaParser.parseExpression("net.minecraft.loot.conditions.RandomChance.builder(${oce.getArgument(0)}).build()"))
                    changed = true
                }
                oce.type.nameAsString == "SetCount" && oce.arguments.size == 2 -> {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setCount(${oce.getArgument(0)}, ${oce.getArgument(1)})"))
                    changed = true
                }
                oce.type.nameAsString == "EnchantWithLevels" && oce.arguments.size == 3 -> {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.enchantWithLevels(${oce.getArgument(0)}, ${oce.getArgument(1)}, ${oce.getArgument(2)})"))
                    changed = true
                }
                oce.type.nameAsString in setOf("InventoryBasic", "Inventory") && oce.arguments.size in 2..3 && !oce.anonymousClassBody.isPresent -> {
                    val lastArg = oce.arguments.last().clone()
                    val firstStr = oce.getArgument(0).toString()
                    val isLegacyTitleCtor = oce.arguments.size == 3 || oce.getArgument(0).isStringLiteralExpr || "TextComponent" in firstStr || "null" == firstStr
                    if (isLegacyTitleCtor) {
                        oce.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.inventory.Inventory"))
                        oce.setArguments(NodeList(lastArg))
                        changed = true
                    }
                }
                oce.type.nameAsString in setOf("EntityPotion", "PotionEntity") && oce.arguments.size in setOf(3, 5) && !oce.anonymousClassBody.isPresent -> {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.newPotionEntity(${oce.arguments.joinToString(", ")})"))
                    changed = true
                }
                oce.type.nameAsString in setOf("SPacketRespawn", "SRespawnPacket") && oce.arguments.size == 4 -> {
                    oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.respawnPacket(${oce.getArgument(0)}, ${oce.getArgument(3)})"))
                    changed = true
                }
                oce.type.nameAsString in setOf("WorldInfo", "IWorldInfo") && oce.arguments.size == 2 -> {
                    oce.replace(StaticJavaParser.parseExpression("new $pkg.ModporterLegacyWorldCompat.LegacyWorldInfo(${oce.getArgument(0)}, ${oce.getArgument(1)})"))
                    changed = true
                }
                oce.type.nameAsString == "Chunk" && oce.arguments.size == 3 && !oce.anonymousClassBody.isPresent &&
                    "BiomeContainer" !in oce.getArgument(2).toString() -> {
                    oce.replace(StaticJavaParser.parseExpression("new $pkg.ModporterLegacyWorldCompat.LegacyDelegateChunk(${oce.arguments.joinToString(", ")})"))
                    changed = true
                }
                oce.type.nameWithScope in setOf("World", "net.minecraft.world.World") && oce.arguments.size == 5 && oce.anonymousClassBody.isPresent -> {
                    val remoteArg = oce.getArgument(4).clone()
                    oce.setType(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyDelegateWorld"))
                    oce.setArguments(NodeList(StaticJavaParser.parseExpression("(net.minecraft.world.World) null"), remoteArg))
                    for (m in oce.anonymousClassBody.get().filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>()) {
                        if (m.nameAsString in setOf("isChunkLoaded", "createChunkProvider") && !m.isPublic) {
                            m.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                            m.addModifier(Modifier.Keyword.PUBLIC)
                        }
                    }
                    changed = true
                }
            }
        }
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val isLegacyRecipe = cls.extendedTypes.any {
                ("Impl" in it.nameAsString || "ForgeRegistryEntry" in it.nameAsString) &&
                    ("IRecipe" in it.toString() || "ICraftingRecipe" in it.toString())
            } && cls.implementedTypes.any { it.nameAsString in setOf("IRecipe", "ICraftingRecipe") }
            if (isLegacyRecipe) {
                cls.extendedTypes.clear()
                cls.extendedTypes.add(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyRecipeBase"))
                cls.implementedTypes.replaceAll { impl ->
                    if (impl.nameAsString == "IRecipe") StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.crafting.ICraftingRecipe")
                    else impl
                }
                for (method in cls.methods) {
                    if (method.nameAsString in setOf("getCraftingResult", "matches", "getRemainingItems") &&
                        method.annotations.none { it.nameAsString == "Override" }
                    ) {
                        // keeps @Override if already valid on ICraftingRecipe
                    }
                    if (isLegacyRecipe) {
                        // keeps @Override if already valid on ICraftingRecipe
                    }
                }
                changed = true
            } else if (!cls.isAbstract && cls.extendedTypes.isEmpty() && cls.implementedTypes.any {
                    it.nameAsString in setOf("IRecipe", "ICraftingRecipe") ||
                        it.nameWithScope in setOf("net.minecraft.item.crafting.IRecipe", "net.minecraft.item.crafting.ICraftingRecipe")
                }
            ) {
                cls.implementedTypes.replaceAll { impl ->
                    if (impl.nameAsString == "IRecipe" || impl.nameWithScope == "net.minecraft.item.crafting.IRecipe") {
                        StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.crafting.ICraftingRecipe")
                    } else impl
                }
                for (method in cls.methods) {
                    if (method.nameAsString in setOf("setRegistryName", "getRegistryName", "getRegistryType")) {
                        if (method.annotations.removeIf { it.nameAsString == "Override" }) {
                            changed = true
                        }
                    }
                }
                val hasGetRegistryName = cls.methods.any { it.nameAsString == "getRegistryName" && it.parameters.isEmpty() }
                if (cls.methods.none { it.nameAsString == "getId" && it.parameters.isEmpty() }) {
                    val idBody = if (hasGetRegistryName) {
                        "net.minecraft.util.ResourceLocation rl = getRegistryName(); return rl != null ? rl : new net.minecraft.util.ResourceLocation(\"minecraft\", \"empty\");"
                    } else {
                        "return new net.minecraft.util.ResourceLocation(\"minecraft\", \"empty\");"
                    }
                    cls.addMember(StaticJavaParser.parseMethodDeclaration("@Override public net.minecraft.util.ResourceLocation getId() { $idBody }"))
                    changed = true
                }
                if (cls.methods.none { it.nameAsString == "getSerializer" && it.parameters.isEmpty() }) {
                    cls.addMember(StaticJavaParser.parseMethodDeclaration("@Override public net.minecraft.item.crafting.IRecipeSerializer<?> getSerializer() { return net.minecraft.item.crafting.IRecipeSerializer.CRAFTING_SHAPELESS; }"))
                    changed = true
                }
                if (cls.methods.none { it.nameAsString == "getType" && it.parameters.isEmpty() }) {
                    cls.addMember(StaticJavaParser.parseMethodDeclaration("@Override public net.minecraft.item.crafting.IRecipeType<?> getType() { return net.minecraft.item.crafting.IRecipeType.CRAFTING; }"))
                    changed = true
                }
            }
            // MerchantOffer / MerchantRecipe legacy 2-arg / 3-arg super(...) constructors and unqualified legacy calls
            if (!cls.isInterface && cls.extendedTypes.any {
                    it.nameAsString in setOf("MerchantOffer", "MerchantRecipe") ||
                        it.nameWithScope in setOf("net.minecraft.item.MerchantOffer", "net.minecraft.village.MerchantRecipe")
                }
            ) {
                for (ctor in cls.constructors) {
                    val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (first != null && !first.isThis && first.arguments.size in setOf(2, 3)) {
                        first.addArgument(StaticJavaParser.parseExpression("7"))
                        first.addArgument(StaticJavaParser.parseExpression("0"))
                        first.addArgument(StaticJavaParser.parseExpression("0.05F"))
                        changed = true
                    }
                }
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.findCompilationUnit().isEmpty) continue
                    if (mc.nameAsString == "increaseMaxTradeUses" && mc.arguments.size == 1 && !mc.scope.isPresent) {
                        mc.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.increaseMaxTradeUses(this, ${mc.getArgument(0)})"))
                        changed = true
                    } else if (mc.nameAsString == "writeToTags" && mc.arguments.isEmpty()) {
                        mc.setName("write")
                        changed = true
                    }
                }
            }
            // Direct `World` or legacy 5-arg `WorldServer` subclass -> `ModporterLegacyWorldCompat.LegacyDelegateWorld`
            val isDirectWorldSub = !cls.isInterface && cls.extendedTypes.any { it.nameAsString == "World" || it.nameWithScope == "net.minecraft.world.World" }
            val isLegacyWorldServerSub = !cls.isInterface && cls.extendedTypes.any {
                it.nameAsString in setOf("WorldServer", "ServerWorld") ||
                    it.nameWithScope in setOf("net.minecraft.world.WorldServer", "net.minecraft.world.server.ServerWorld")
            } && cls.constructors.any { ctor ->
                val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                first != null && !first.isThis && first.arguments.size == 5
            }
            if (isDirectWorldSub || isLegacyWorldServerSub) {
                cls.extendedTypes.replaceAll { ext ->
                    if (ext.nameAsString in setOf("World", "WorldServer", "ServerWorld") ||
                        ext.nameWithScope in setOf("net.minecraft.world.World", "net.minecraft.world.WorldServer", "net.minecraft.world.server.ServerWorld")
                    ) {
                        StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyDelegateWorld")
                    } else ext
                }
                for (ctor in cls.constructors) {
                    val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (first != null && !first.isThis && first.arguments.size == 5) {
                        if (isLegacyWorldServerSub) {
                            val dimArg = first.getArgument(3).clone()
                            first.setArguments(NodeList(StaticJavaParser.parseExpression("(net.minecraft.world.World) null"), dimArg, StaticJavaParser.parseExpression("false")))
                        } else {
                            val parentWorldExpr = first.arguments.take(4).firstNotNullOfOrNull { arg ->
                                when (arg) {
                                    is MethodCallExpr -> arg.scope.orElse(null)?.takeIf { "ModporterLegacy" !in it.toString() && ("World" in it.toString() || "world" in it.toString().lowercase()) }
                                    is FieldAccessExpr -> arg.scope.takeIf { "ModporterLegacy" !in it.toString() && ("World" in it.toString() || "world" in it.toString().lowercase()) }
                                    else -> null
                                }
                            } ?: first.arguments.take(4).firstNotNullOfOrNull { arg ->
                                when (arg) {
                                    is MethodCallExpr -> arg.scope.orElse(null)?.takeIf { "ModporterLegacy" !in it.toString() }
                                    is FieldAccessExpr -> arg.scope.takeIf { "ModporterLegacy" !in it.toString() }
                                    else -> null
                                }
                            }
                            val remoteArg = first.getArgument(4).clone()
                            val wArg = parentWorldExpr?.clone() ?: StaticJavaParser.parseExpression("(net.minecraft.world.World) null")
                            first.setArguments(NodeList(wArg, remoteArg))
                        }
                    }
                }
                for (m in cls.methods) {
                    if (m.nameAsString in setOf("getChunkSaveLocation", "isChunkLoaded", "createChunkProvider") && !m.isPublic) {
                        m.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                        m.addModifier(Modifier.Keyword.PUBLIC)
                    }
                }
                changed = true
            }
            // Direct `Profiler` subclass with 0-arg super -> `ModporterLegacyWorldCompat.LegacyProfiler`
            if (!cls.isInterface && cls.extendedTypes.any { it.nameAsString == "Profiler" || it.nameWithScope == "net.minecraft.profiler.Profiler" }) {
                val usesZeroArgSuper = cls.constructors.isEmpty() || cls.constructors.any { ctor ->
                    val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    first == null || (!first.isThis && first.arguments.isEmpty())
                }
                if (usesZeroArgSuper) {
                    cls.extendedTypes.replaceAll { ext ->
                        if (ext.nameAsString == "Profiler" || ext.nameWithScope == "net.minecraft.profiler.Profiler") {
                            StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyProfiler")
                        } else ext
                    }
                    changed = true
                }
            }
            // Direct `Chunk` subclass (1.12 `(World, int, int)` super / 3-arg `getBlockState` / `isLoaded`) -> `ModporterLegacyWorldCompat.LegacyDelegateChunk`
            if (!cls.isInterface && cls.extendedTypes.any { it.nameAsString == "Chunk" || it.nameWithScope == "net.minecraft.world.chunk.Chunk" }) {
                val hasLegacyChunkSuper = cls.constructors.any { ctor ->
                    val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    first != null && !first.isThis && first.arguments.size == 3 &&
                        "BiomeContainer" !in first.getArgument(2).toString()
                }
                val hasLegacyChunkHooks = cls.methods.any {
                    (it.nameAsString == "getBlockState" && it.parameters.size == 3) ||
                        (it.nameAsString == "isLoaded" && it.parameters.isEmpty())
                }
                if (hasLegacyChunkSuper || hasLegacyChunkHooks) {
                    cls.extendedTypes.replaceAll { ext ->
                        if (ext.nameAsString == "Chunk" || ext.nameWithScope == "net.minecraft.world.chunk.Chunk") {
                            StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyDelegateChunk")
                        } else ext
                    }
                    changed = true
                }
            }
            // Direct `Biome` subclass -> `ModporterLegacyWorldCompat.LegacyBiome`
            if (!cls.isInterface && cls.extendedTypes.any { it.nameAsString == "Biome" || it.nameWithScope == "net.minecraft.world.biome.Biome" }) {
                cls.extendedTypes.replaceAll { ext ->
                    if (ext.nameAsString == "Biome" || ext.nameWithScope == "net.minecraft.world.biome.Biome") {
                        StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyBiome")
                    } else ext
                }
                changed = true
            }
            // Direct `EntityAITasks` / `GoalSelector` subclass -> `ModporterLegacyWorldCompat.LegacyGoalSelector`
            if (!cls.isInterface && cls.extendedTypes.any {
                    it.nameAsString in setOf("EntityAITasks", "GoalSelector") ||
                        it.nameWithScope in setOf("net.minecraft.entity.ai.EntityAITasks", "net.minecraft.entity.ai.goal.GoalSelector")
                }
            ) {
                cls.extendedTypes.replaceAll { ext ->
                    if (ext.nameAsString in setOf("EntityAITasks", "GoalSelector") ||
                        ext.nameWithScope in setOf("net.minecraft.entity.ai.EntityAITasks", "net.minecraft.entity.ai.goal.GoalSelector")
                    ) {
                        StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyGoalSelector")
                    } else ext
                }
                for (t in cls.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (t.nameAsString == "Profiler" || t.nameWithScope == "net.minecraft.profiler.Profiler") {
                        t.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.profiler.IProfiler"))
                    }
                }
                changed = true
            }
            if (!cls.isInterface && cls.extendedTypes.any {
                    it.nameAsString == "Teleporter" || it.nameWithScope == "net.minecraft.world.Teleporter"
                }
            ) {
                for (m in cls.methods) {
                    if (m.nameAsString in setOf("placeInPortal", "placeInExistingPortal", "makePortal", "removeStalePortalLocations")) {
                        if (m.annotations.removeIf { it.nameAsString == "Override" }) {
                            changed = true
                        }
                    }
                }
            }
            if (!cls.isInterface && cls.implementedTypes.any {
                    it.nameAsString == "ITeleporter" || it.nameWithScope == "net.minecraftforge.common.util.ITeleporter"
                }
            ) {
                for (m in cls.methods) {
                    if (m.nameAsString == "placeEntity" && m.parameters.size == 3 && m.type.isVoidType) {
                        val wParam = m.getParameter(0).nameAsString
                        val eParam = m.getParameter(1).nameAsString
                        val yawParam = m.getParameter(2).nameAsString
                        m.setType("net.minecraft.entity.Entity")
                        m.parameters.clear()
                        m.addParameter("net.minecraft.entity.Entity", eParam)
                        m.addParameter("net.minecraft.world.server.ServerWorld", "modporterCurrentWorld")
                        m.addParameter("net.minecraft.world.server.ServerWorld", "modporterDestWorld")
                        m.addParameter("float", yawParam)
                        m.addParameter("java.util.function.Function<Boolean, net.minecraft.entity.Entity>", "modporterReposition")
                        m.body.ifPresent { body ->
                            for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                                if (!ret.expression.isPresent) {
                                    ret.setExpression(StaticJavaParser.parseExpression("modporterReposition.apply(false)"))
                                }
                            }
                            if (body.findAll(NameExpr::class.java).any { it.nameAsString == wParam }) {
                                body.addStatement(0, StaticJavaParser.parseStatement("final net.minecraft.world.World $wParam = modporterDestWorld;"))
                            }
                            if (body.statements.lastOrNull() !is ReturnStmt) {
                                body.addStatement(StaticJavaParser.parseStatement("return modporterReposition.apply(false);"))
                            }
                        }
                        changed = true
                    }
                }
            }
        }
        for (ioe in cu.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).toList()) {
            if (ioe.findCompilationUnit().isEmpty) continue
            val tName = ioe.type.asString().substringAfterLast('.')
            if (tName == "ChunkProviderServer") {
                ioe.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.server.ServerChunkProvider"))
                changed = true
            }
        }
        // Replace remaining raw `IRecipe` ClassOrInterfaceType without typeArguments in recipe units
        val hasRecipeImport = cu.imports.any { it.nameAsString == "net.minecraft.item.crafting.IRecipe" } ||
            "ShapedOreRecipe" in cu.toString() ||
            "ShapelessOreRecipe" in cu.toString()
        if (hasRecipeImport) {
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.findCompilationUnit().isEmpty) continue
                val parentType = t.parentNode.orElse(null) as? ClassOrInterfaceType
                if (t.nameAsString in setOf("IRecipe", "ICraftingRecipe") &&
                    t.typeArguments.isEmpty &&
                    parentType != null &&
                    parentType.nameAsString in setOf("Register", "IForgeRegistry")
                ) {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.crafting.IRecipeSerializer<?>"))
                    changed = true
                } else if (t.nameAsString == "IRecipe" && t.typeArguments.isEmpty) {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.crafting.ICraftingRecipe"))
                    changed = true
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString == "register" && call.arguments.size == 1 && call.scope.isPresent) {
                    val regExpr = call.scope.get()
                    val regStr = regExpr.toString()
                    if ("EVENT_BUS" in regStr || "TERRAIN_GEN_BUS" in regStr || "ORE_GEN_BUS" in regStr ||
                        "MinecraftForge" in regStr || "FMLJavaModLoadingContext" in regStr
                    ) continue
                    val enclosing = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val isRecipeTypeStr = { s: String ->
                        "Register<net.minecraft.item.crafting.IRecipeSerializer" in s ||
                            "Register<IRecipe" in s ||
                            "Register<net.minecraft.item.crafting.ICraftingRecipe" in s ||
                            "IForgeRegistry<net.minecraft.item.crafting.IRecipeSerializer" in s ||
                            "IForgeRegistry<IRecipe" in s ||
                            "IForgeRegistry<net.minecraft.item.crafting.ICraftingRecipe" in s
                    }
                    val matchingParam = enclosing?.parameters?.firstOrNull { isRecipeTypeStr(it.typeAsString) }
                    val matchingLocal = enclosing?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        ?.firstOrNull { isRecipeTypeStr(it.typeAsString) }
                    val regMatches = (matchingParam != null && (regStr == matchingParam.nameAsString || regStr == "${matchingParam.nameAsString}.getRegistry()")) ||
                        (matchingLocal != null && regStr == matchingLocal.nameAsString)
                    if (regMatches) {
                        val argExpr = call.getArgument(0)
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.registerLegacyRecipe($regExpr, $argExpr)"))
                        changed = true
                    }
                }
            }
        }
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString in setOf("EntityLightningBolt", "LightningBoltEntity") && oce.arguments.size == 5) {
                oce.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.createLightningBolt(${oce.arguments.joinToString(", ")})"))
                changed = true
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "setMutexBits" && call.arguments.size == 1) {
                val tgt = call.scope.orElse(null)?.toString() ?: "this"
                call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setGoalMutexBits($tgt, ${call.getArgument(0)})"))
                changed = true
                continue
            } else if (call.nameAsString == "getMutexBits" && call.arguments.isEmpty()) {
                val tgt = call.scope.orElse(null)?.toString() ?: "this"
                call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getGoalMutexBits($tgt)"))
                changed = true
                continue
            } else if (call.nameAsString == "getBlockMetadata" && call.arguments.isEmpty() && !call.scope.isPresent) {
                val enc = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val isTile = enc != null && enc.extendedTypes.any { "TileEntity" in it.nameAsString }
                if (isTile) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBlockMetadata(this)"))
                    changed = true
                    continue
                }
            }
            val scopeNode = call.scope.orElse(null) ?: continue
            if (scopeNode is com.github.javaparser.ast.expr.SuperExpr) continue
            val sStr = scopeNode.toString()
            when (call.nameAsString) {
                "getSmeltingResult" -> if (call.arguments.size == 1 && "FurnaceRecipes" in sStr) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getSmeltingResult(${call.getArgument(0)})"))
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.item.crafting.FurnaceRecipes" }
                    changed = true
                }
                "getByNameOrId" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "Item") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getItemByNameOrId(${call.getArgument(0)})"))
                    changed = true
                }
                "getBlockFromName" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "Block") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBlockFromName(${call.getArgument(0)})"))
                    changed = true
                }
                "getPlayers" -> if (call.arguments.size == 2) {
                    val clsArg = call.getArgument(0)
                    val predArg = call.getArgument(1)
                    val isClassArg = clsArg.toString().endsWith(".class") ||
                        runCatching { clsArg.calculateResolvedType().describe() }.getOrNull()?.startsWith("java.lang.Class") == true
                    if (isClassArg) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getPlayers($sStr, $clsArg, $predArg)"))
                        changed = true
                    }
                }
                "getRecipe" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') == "CraftingHelper") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.CraftingManager.getRecipe(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getChunkProvider" -> if (call.arguments.isEmpty()) {
                    val p = call.parentNode.orElse(null)
                    val vd = p as? com.github.javaparser.ast.body.VariableDeclarator
                    if (vd != null && "ChunkProviderServer" in vd.typeAsString) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.wrapChunkProvider($sStr.getChunkProvider())"))
                        changed = true
                    }
                }
                "getEntityTracker" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getEntityTracker($sStr)"))
                    changed = true
                }
                "getPlayerChunkMap" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getPlayerChunkMap($sStr)"))
                    changed = true
                }
                "get", "getValue" -> if (call.arguments.size == 1) {
                    if (sStr == "EntityList.ENTITY_EGGS" || sStr?.endsWith(".ENTITY_EGGS") == true) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getSpawnEgg(${call.getArgument(0)})"))
                        cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.EntityList" }
                        changed = true
                    } else if (sStr.isNotEmpty()) {
                        val a0 = call.getArgument(0).toString()
                        when {
                            a0.endsWith("BlockStoneBrick.VARIANT") -> {
                                call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockStoneBrick.typeOf($sStr)"))
                                changed = true
                            }
                            a0.endsWith("BlockStone.VARIANT") -> {
                                call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockStone.typeOf($sStr)"))
                                changed = true
                            }
                            a0.endsWith("BlockStoneSlab.VARIANT") -> {
                                call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockStoneSlab.typeOf($sStr)"))
                                changed = true
                            }
                            a0.endsWith("BlockSand.VARIANT") || a0.endsWith("SandBlock.VARIANT") -> {
                                call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockSand.typeOf($sStr)"))
                                changed = true
                            }
                            a0.endsWith("BlockPlanks.VARIANT") || a0.endsWith("BlockLog.VARIANT") ||
                                a0.endsWith("BlockOldLog.VARIANT") || a0.endsWith("BlockNewLog.VARIANT") ||
                                a0.endsWith("RotatedPillarBlock.VARIANT") -> {
                                call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockPlanks.typeOf($sStr)"))
                                changed = true
                            }
                        }
                    }
                }
                "findRegistry" -> if (call.arguments.size == 1 && "VillagerProfession" in call.getArgument(0).toString()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.VillagerRegistry.registry()"))
                    changed = true
                }
                "calculateXOffset", "calculateYOffset", "calculateZOffset" -> if (call.arguments.size == 2) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.${call.nameAsString}($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "updateEntityWithOptionalForce" -> if (call.arguments.size == 2) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.updateEntityWithOptionalForce($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "setOrCreateGameRule" -> if (call.arguments.size == 2) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setOrCreateGameRule($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getDirectionFromEntityLiving" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') in setOf("EnumFacing", "Direction")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getDirectionFromEntityLiving(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "create" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') == "TileEntity") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.createTileEntity(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getKey" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "TileEntity") {
                    val arg0 = call.getArgument(0)
                    if (arg0 is MethodCallExpr && arg0.nameAsString == "getClass" && arg0.arguments.isEmpty() && arg0.scope.isPresent) {
                        call.replace(StaticJavaParser.parseExpression("((${arg0.scope.get()}).getType().getRegistryName())"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getTileEntityKey($arg0)"))
                    }
                    changed = true
                }
                "getBlockById" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "Block") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBlockById(${call.getArgument(0)})"))
                    changed = true
                }
                "getBiome" -> if (call.arguments.size in 1..2 && sStr.substringAfterLast('.') == "Biome") {
                    if (call.arguments.size == 1) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeById(${call.getArgument(0)})"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiome(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    }
                    changed = true
                } else if (call.arguments.size == 2 && sStr.substringAfterLast('.') != "Biome") {
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (sType == "net.minecraft.world.chunk.Chunk" || "chunk" in sStr.lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getChunkBiome($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "getEntities" -> if (call.arguments.size == 2) {
                    val clsArg = call.getArgument(0)
                    val predArg = call.getArgument(1)
                    val isClassArg = clsArg.toString().endsWith(".class") ||
                        runCatching { clsArg.calculateResolvedType().describe() }.getOrNull()?.startsWith("java.lang.Class") == true
                    if (isClassArg) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getEntities($sStr, $clsArg, $predArg)"))
                        changed = true
                    }
                }
                "setSpawnPoint" -> if (call.arguments.size == 2) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setPlayerSpawnPoint($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "setSpawnChunk" -> if (call.arguments.size == 3) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setPlayerSpawnPoint($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getBlockMetadata" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBlockMetadata($sStr)"))
                    changed = true
                }
                "removeEntityDangerously" -> if (call.arguments.size == 1) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.removeEntityDangerously($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getEntryName" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getLootEntryName($sStr)"))
                    changed = true
                }
                "getLootTableManager" -> if (call.arguments.isEmpty()) {
                    val sType = call.scope.orElse(null)?.let { s ->
                        runCatching { s.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    }
                    val isServer = sType != null && ("MinecraftServer" in sType || "IntegratedServer" in sType || "DedicatedServer" in sType)
                    if (!isServer) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getLootTableManager($sStr)"))
                        changed = true
                    }
                }
                "registerWorldGenerator" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') in setOf("GameRegistry", "ForgeRegistries")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.registerWorldGenerator(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "makeBanner" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') in setOf("ItemBanner", "BannerItem")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.makeBanner(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "addArmorMaterial" -> if (call.arguments.size in 6..7 && sStr.substringAfterLast('.') == "EnumHelper") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addArmorMaterial(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "addToolMaterial" -> if (call.arguments.size == 6 && sStr.substringAfterLast('.') == "EnumHelper") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addToolMaterial(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "addCreatureAttribute" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "EnumHelper") {
                    call.replace(StaticJavaParser.parseExpression("new net.minecraft.entity.CreatureAttribute()"))
                    changed = true
                }
                "addSensitivity" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "EnumHelper") {
                    call.replace(StaticJavaParser.parseExpression("((net.minecraft.block.PressurePlateBlock.Sensitivity) null)"))
                    changed = true
                }
                "addEnum" -> if (call.arguments.size >= 4 && sStr.substringAfterLast('.') == "EnumHelper") {
                    val arg0 = call.getArgument(0)
                    if ("BannerPattern" in arg0.toString() && call.arguments.size == 4) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addBannerPattern(${call.getArgument(1)}, ${call.getArgument(3)})"))
                        changed = true
                    } else if (arg0 is com.github.javaparser.ast.expr.ClassExpr) {
                        val clsTypeName = arg0.type.asString()
                        val clsSimple = clsTypeName.substringAfterLast('.')
                        val enumNameExpr = call.getArgument(1)
                        val valArgs = (3 until call.arguments.size).map { call.getArgument(it) }
                        val allArgs = (listOf(enumNameExpr) + valArgs).joinToString(", ")
                        val rep = when {
                            clsSimple in setOf("PlacementType", "SpawnPlacementType") ->
                                "net.minecraft.entity.EntitySpawnPlacementRegistry.PlacementType.create($allArgs)"
                            clsSimple in setOf("EntityClassification", "EnumCreatureType") ->
                                "net.minecraft.entity.EntityClassification.create($allArgs)"
                            clsSimple in setOf("Rarity", "EnumRarity") ->
                                "net.minecraft.item.Rarity.create($allArgs)"
                            clsSimple in setOf("EnchantmentType", "EnumEnchantmentType") ->
                                "net.minecraft.enchantment.EnchantmentType.create($allArgs)"
                            clsSimple == "LegacyChestType" || (clsSimple == "Type" && "Chest" in clsTypeName) ->
                                "$clsTypeName.create($allArgs)"
                            else -> {
                                val resolvedClsFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, arg0.type)
                                if (resolvedClsFqn in extensibleEnumRequests || clsTypeName in extensibleEnumRequests) {
                                    "$clsTypeName.create($allArgs)"
                                } else {
                                    null
                                }
                            }
                        }
                        if (rep != null) {
                            call.replace(StaticJavaParser.parseExpression(rep))
                            changed = true
                        }
                    }
                }
                "getTopSolidOrLiquidBlock" -> if (call.arguments.size == 1 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getTopSolidOrLiquidBlock($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "addWeatherEffect" -> if (call.arguments.size == 1 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addWeatherEffect($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "canCreatureTypeSpawnAtLocation" -> if (call.arguments.size == 3 && sStr.substringAfterLast('.') == "WorldEntitySpawner") {
                    call.addArgument("null")
                    changed = true
                }
                "setBlockState" -> if (call.arguments.size == 4) {
                    val a0 = call.getArgument(0); val a1 = call.getArgument(1); val a2 = call.getArgument(2); val a3 = call.getArgument(3)
                    val a3Type = runCatching { a3.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (a3Type.endsWith("BlockState") || a3Type.endsWith("IBlockState") || "Blocks." in a3.toString() || "getDefaultState" in a3.toString() || a3.toString() in setOf("state", "iblockstate", "AIR", "BEDROCK", "GRAVEL", "STONE", "ICE", "WATER")) {
                        call.replace(StaticJavaParser.parseExpression("$sStr.setBlockState(new net.minecraft.util.math.BlockPos($a0, $a1, $a2), $a3, false)"))
                        changed = true
                    }
                } else if (call.arguments.size == 2) {
                    val sType = call.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it) }.orEmpty()
                    if (sType in setOf("net.minecraft.world.chunk.Chunk", "net.minecraft.world.chunk.IChunk", "net.minecraft.world.chunk.ChunkPrimer") ||
                        (sType.isEmpty() && ("chunk" in sStr.lowercase() || "primer" in sStr.lowercase()))
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$sStr.setBlockState(${call.getArgument(0)}, ${call.getArgument(1)}, false)"))
                        changed = true
                    }
                }
                "getStructureTemplateManager" -> if (call.arguments.isEmpty()) {
                    val inner = call.scope.orElse(null) as? MethodCallExpr
                    if (inner != null && inner.nameAsString == "getSaveHandler" && inner.arguments.isEmpty() && inner.scope.isPresent) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getStructureTemplateManager(${inner.scope.get()})"))
                        changed = true
                    }
                }
                "getTemplate" -> if (call.arguments.size == 2 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getTemplate($sStr, ${call.getArgument(1)})"))
                    changed = true
                }
                "setReplacedBlock" -> if (call.arguments.size == 1 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setReplacedBlock($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "addBlocksToWorld" -> if (call.arguments.size in setOf(3, 4, 5) && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addBlocksToWorld($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "getDataBlocks" -> if (call.arguments.size == 2 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getDataBlocks($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getBiomeProvider" -> if (call.arguments.isEmpty() && sStr !in setOf("this", "super")) {
                    val sType = call.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it) }.orEmpty()
                    val isWorld = sType == "World" || sType.endsWith(".World") || sType.endsWith(".ServerWorld") || sType.endsWith(".ClientWorld") || "world" in sStr.lowercase()
                    if (isWorld && "WorldProvider" !in sType && "worldProvider" !in sStr) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.worldProvider($sStr).getBiomeProvider()"))
                        changed = true
                    }
                }
                "canRain" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr != "super") {
                    val sType = call.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it) }.orEmpty()
                    if (sType.endsWith("Biome") || "getBiome(" in sStr || "biome" in sStr.lowercase()) {
                        val sc = if (sStr == "this") "this" else "($sStr)"
                        call.replace(StaticJavaParser.parseExpression("($sc.getPrecipitation() == net.minecraft.world.biome.Biome.RainType.RAIN)"))
                        changed = true
                    }
                }
                "genTerrainBlocks" -> if (call.arguments.size == 6 && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.genTerrainBlocks($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "decorate" -> if (call.arguments.size == 3 && sStr !in setOf("this", "super", "decorator")) {
                    val sType = call.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it) }.orEmpty()
                    if (sType.substringAfterLast('.') == "Biome" || "biome" in sStr.lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.decorateBiome($sStr, ${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
                "getBiomeArray" -> if (call.arguments.isEmpty() && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeArray($sStr)"))
                    changed = true
                }
                "getRegion" -> if (call.arguments.size == 8 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.perlinGetRegion($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "onReplaceBiomeBlocks" -> if (sStr.substringAfterLast('.') == "ForgeEventFactory") {
                    call.replace(StaticJavaParser.parseExpression("true"))
                    changed = true
                }
                "onChunkPopulate" -> if (sStr.substringAfterLast('.') == "ForgeEventFactory") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.noopOnChunkPopulate(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "getSpawnDimension" -> if (call.arguments.isEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getSpawnDimension($sStr)"))
                    changed = true
                }
                "createChild" -> if (call.arguments.size == 1 && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.createChild($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "newInstance" -> if (call.arguments.size == 1 && sStr.isNotEmpty()) {
                    val sType = call.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it) }.orEmpty()
                    if ("Spawners" in sType || "SpawnListEntry" in sType || "entry" in sStr.lowercase()) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.createSpawnListEntity($sStr, ${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "getNearestStructurePos" -> if (call.arguments.size == 4 && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getNearestStructurePos($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "getInt" -> if (call.arguments.size in 2..3 && sStr.substringAfterLast('.') == "MathHelper") {
                    val a0 = call.getArgument(0)
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (a0.isStringLiteralExpr || a0Type == "java.lang.String" || "(String)" in a0.toString()) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.parseInt(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
                "getDouble" -> if (call.arguments.size in 2..3 && sStr.substringAfterLast('.') == "MathHelper") {
                    val a0 = call.getArgument(0)
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (a0.isStringLiteralExpr || a0Type == "java.lang.String" || "(String)" in a0.toString()) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.parseDouble(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
                "wrapDegrees", "fastFloor", "clamp", "epsilonEquals", "positiveModulo", "rgb" -> {
                    val expectedArgs = when (call.nameAsString) {
                        "wrapDegrees", "fastFloor" -> 1
                        "epsilonEquals", "positiveModulo" -> 2
                        else -> 3
                    }
                    val isMathHelperCall = sStr.substringAfterLast('.') == "MathHelper" ||
                        (sStr.isEmpty() && cu.imports.any { imp ->
                            imp.isStatic && (imp.nameAsString == "net.minecraft.util.math.MathHelper" || imp.nameAsString == "net.minecraft.util.math.MathHelper.${call.nameAsString}")
                        })
                    if (call.arguments.size == expectedArgs && isMathHelperCall) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.${call.nameAsString}(${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
                "getMapStorage", "getPerWorldStorage" -> if (call.arguments.isEmpty() && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getMapStorage($sStr)"))
                    changed = true
                }
                "getOrLoadData" -> if (call.arguments.size == 2) {
                    val arg0 = call.getArgument(0)
                    if (arg0 is com.github.javaparser.ast.expr.ClassExpr) {
                        val clsType = arg0.type.asString()
                        call.setName("getOrLoadDataByName")
                        call.setArgument(0, StaticJavaParser.parseExpression("$clsType::new"))
                        changed = true
                    }
                }
                "getCurrentMoonPhaseFactor" -> if (call.arguments.isEmpty() && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getCurrentMoonPhaseFactor($sStr)"))
                    changed = true
                }
                "isFlammableWithin" -> if (call.arguments.size == 1 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.isFlammableWithin($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "addSpawn" -> if (call.arguments.size >= 5 && sStr.substringAfterLast('.') in setOf("EntityRegistry", "ForgeRegistries")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addSpawn(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "removeSpawn" -> if (call.arguments.size >= 3 && sStr.substringAfterLast('.') in setOf("EntityRegistry", "ForgeRegistries")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.removeSpawn(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "setPlacementType" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') == "EntitySpawnPlacementRegistry") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setPlacementType(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "addEntry" -> if (call.arguments.size == 1) {
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val aStr = call.getArgument(0).toString()
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val varIsPool = encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        ?.any { it.nameAsString == sStr && it.typeAsString.substringAfterLast('.') == "LootPool" } == true
                    if (sType.endsWith("LootPool") || varIsPool || "LootEntry" in aStr || "itemLootEntry" in aStr || "tableLootEntry" in aStr) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addLootEntry($sStr, $aStr)"))
                        changed = true
                    }
                }
                "addDungeonMob" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') == "DungeonHooks") {
                    val a0 = call.getArgument(0)
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (!a0Type.startsWith("net.minecraft.entity.EntityType")) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addDungeonMob($a0, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "addEnchantmentType" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') == "EnumHelper") {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.enchantment.EnchantmentType.create(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "parseShaped" -> if (call.arguments.isNotEmpty() && sStr.substringAfterLast('.') == "CraftingHelper") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.parseShaped(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "addMix" -> if (call.arguments.size == 3 && sStr.substringAfterLast('.') in setOf("PotionHelper", "PotionBrewing")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addPotionMix(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"))
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.potion.PotionHelper" }
                    changed = true
                }
                "getBiomes" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "BiomeDictionary") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomesByType(${call.getArgument(0)})"))
                    changed = true
                }
                "addTypes" -> if (call.arguments.size >= 2 && sStr.substringAfterLast('.') == "BiomeDictionary") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.addBiomeTypes(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "getId" -> if (call.arguments.isEmpty()) {
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val encM = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    val baseName = sStr.substringBefore('[').trim()
                    val isDimTypeVar = encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        ?.any { it.nameAsString == baseName && "DimensionType" in it.typeAsString } == true
                    if (sType == "net.minecraft.world.DimensionType" || isDimTypeVar) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getDimensionTypeId($sStr)"))
                        changed = true
                    }
                }
                "getBedLocation" -> if (call.arguments.size == 1 && sStr !in setOf("this", "super", "ModporterLegacyWorldCompat")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBedLocation($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "changeDimension" -> if (call.arguments.size == 2 && sStr !in setOf("this", "super", "ModporterLegacyWorldCompat")) {
                    val tail = sStr.substringAfterLast('.')
                    val isInstanceReceiver = tail.isNotEmpty() && !tail[0].isUpperCase()
                    val a0Type = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (isInstanceReceiver && a0Type != "net.minecraft.world.server.ServerWorld" && "Entity" !in a0Type && "Player" !in a0Type) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.changeDimension($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "transferPlayerToDimension" -> if (call.arguments.size == 3 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.transferPlayerToDimension($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "setRepairItem" -> if (call.arguments.size == 1) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setRepairItem($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "withProperty", "with" -> if (call.arguments.size == 2) {
                    val propStr = call.getArgument(0).toString()
                    val valExpr = call.getArgument(1)
                    when {
                        "Blocks.TORCH.getDefaultState()" in sStr && propStr.substringAfterLast('.') == "FACING" -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockTorch.vanillaTorchState($valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockPlanks.VARIANT") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockPlanks.stateFor($valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockWoodSlab.VARIANT") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockWoodSlab.stateFor($valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockStoneSlab.VARIANT") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockStoneSlab.stateFor($valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockStoneSlab.SEAMLESS") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockStoneSlab.withSeamless($sStr, $valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockDirt.VARIANT") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockDirt.stateFor($valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockStone.VARIANT") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockStone.stateFor($valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockStoneBrick.VARIANT") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockStoneBrick.stateFor($valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockSand.VARIANT") || propStr.endsWith("SandBlock.VARIANT") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BlockSand.stateFor($valExpr)"))
                            changed = true
                        }
                        propStr.endsWith("BlockStainedGlass.COLOR") || propStr.endsWith("StainedGlassBlock.COLOR") -> {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.stainedGlassState($valExpr)"))
                            changed = true
                        }
                    }
                }
                "createUUIDTag" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "NBTUtil") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.createUUIDTag(${call.getArgument(0)})"))
                    changed = true
                }
                "getUUIDFromTag" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "NBTUtil") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getUUIDFromTag(${call.getArgument(0)})"))
                    changed = true
                }
                "getTypes" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "BiomeDictionary") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeTypes(${call.getArgument(0)})"))
                    changed = true
                }
                "isEmptyBetween" -> if (call.arguments.size == 2) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.isChunkEmptyBetween($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "findPath" -> if (call.arguments.size == 4) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.findPath($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "getBlockStorageArray" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBlockStorageArray($sStr)"))
                    changed = true
                }
                "setDifficulty" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setDifficulty($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getRandomTreeFeature" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeRandomTreeFeature($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getRandomWorldGenForGrass" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeRandomWorldGenForGrass($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "pickRandomFlower" -> if (call.arguments.size == 2 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.pickBiomeRandomFlower($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getSkyColorByTemp" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeSkyColorByTemp($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "isHighHumidity" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.isBiomeHighHumidity($sStr)"))
                    changed = true
                }
                "getSpawningChance" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeSpawningChance($sStr)"))
                    changed = true
                }
                "getBiomeClass" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeClass($sStr)"))
                    changed = true
                }
                "generateSkylightMap" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.generateSkylightMap($sStr)"))
                    changed = true
                }
                "isChunkGeneratedAt" -> if (call.arguments.size == 2 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.isChunkGeneratedAt($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "isTerrainPopulated" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.isTerrainPopulated($sStr)"))
                    changed = true
                }
                "setTerrainPopulated" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setTerrainPopulated($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "onLoad" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    val sType = Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, call.scope.get())
                    if (sType != null && (sType == "Chunk" || sType.endsWith(".Chunk"))) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.chunkOnLoad($sStr)"))
                        changed = true
                    }
                }
                "onUnload" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    val sType = Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, call.scope.get())
                    if (sType != null && (sType == "Chunk" || sType.endsWith(".Chunk"))) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.chunkOnUnload($sStr)"))
                        changed = true
                    }
                }
                "populate" -> if (call.arguments.size == 2 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    val sType = Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, call.scope.get())
                    if (sType != null && (sType == "Chunk" || sType.endsWith(".Chunk"))) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.chunkPopulate($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "add" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val arg0 = call.getArgument(0)
                    val aStr = arg0.toString()
                    if (arg0 is FieldAccessExpr &&
                        (aStr.startsWith("Biomes.") || ".Biomes." in aStr) &&
                        arg0.scope.toString().substringAfterLast('.') == "Biomes"
                    ) {
                        val sc = call.scope.get()
                        val rawType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                            ?: run {
                                val ident = when (sc) {
                                    is com.github.javaparser.ast.expr.NameExpr -> sc.nameAsString
                                    is FieldAccessExpr -> if (sc.scope is com.github.javaparser.ast.expr.ThisExpr) sc.nameAsString else null
                                    else -> null
                                }
                                if (ident == null) {
                                    null
                                } else {
                                    val callableType = if (sc is com.github.javaparser.ast.expr.NameExpr) {
                                        sc.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)?.let { cd ->
                                            cd.parameters.firstOrNull { it.nameAsString == ident }?.typeAsString
                                                ?: cd.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                                                    .firstOrNull { it.nameAsString == ident }?.typeAsString
                                        }
                                    } else {
                                        null
                                    }
                                    callableType ?: sc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                                        cls.fields.flatMap { it.variables }
                                            .firstOrNull { it.nameAsString == ident }?.typeAsString
                                    }
                                }
                            }
                        val normType = rawType?.replace(" ", "").orEmpty()
                        if (normType.endsWith("<Biome>>") || normType.endsWith("<net.minecraft.world.biome.Biome>>") ||
                            normType.endsWith("<Biome>") || normType.endsWith("<net.minecraft.world.biome.Biome>")
                        ) {
                            call.setArgument(0, StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.resolveBiome($aStr)"))
                            changed = true
                        }
                    }
                }
                "getTerrainType" -> if (call.arguments.isEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getTerrainType($sStr)"))
                    changed = true
                }
                "isHardcoreModeEnabled" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.isHardcore($sStr)"))
                    changed = true
                }
                "setCleanWeatherTime" -> if (call.arguments.size == 1) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setCleanWeatherTime($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getWorldDirectory" -> if (call.arguments.isEmpty()) {
                    val inner = call.scope.orElse(null) as? MethodCallExpr
                    if (inner != null && inner.nameAsString == "getSaveHandler" && inner.arguments.isEmpty()) {
                        val wExpr = inner.scope.orElse(null)?.toString() ?: "this"
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getWorldDirectory($wExpr)"))
                        changed = true
                    }
                }
                "getSaveHandler" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super", "ModporterLegacyWorldCompat")) {
                    val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
                    val consumedByParent = parentCall != null && parentCall.scope.orElse(null) === call &&
                        parentCall.nameAsString in setOf("getStructureTemplateManager", "getWorldDirectory", "getMapFileFromName")
                    if (!consumedByParent) {
                        val sType = call.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it) }.orEmpty()
                        if (sType.substringAfterLast('.') in setOf("World", "ServerWorld", "ClientWorld") || "world" in sStr.lowercase()) {
                            call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getSaveHandler($sStr)"))
                            changed = true
                        }
                    }
                }
                "createEntityFromNBT" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') == "EntityList") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.createEntityFromNBT(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getBiomeForId" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "Biome") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeForId(${call.getArgument(0)})"))
                    changed = true
                }
                "getIdForBiome" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "Biome") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getIdForBiome(${call.getArgument(0)})"))
                    changed = true
                }
                "getMutationForBiome" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') == "Biome") {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getMutationForBiome(${call.getArgument(0)})"))
                    changed = true
                }
                "isMutation" -> if (call.arguments.isEmpty() && sStr !in setOf("this", "super", "ModporterLegacyWorldCompat")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.isBiomeMutation($sStr)"))
                    changed = true
                }
                "ignorePlayerSpawnSuitability" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
                "getServerInstance" -> if (call.arguments.isEmpty()) {
                    val sType = call.scope.orElse(null)?.let {
                        runCatching { it.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it)
                    }.orEmpty()
                    val isServerOrFml = sStr.isEmpty() ||
                        sStr in setOf("this", "super") ||
                        sStr.substringAfterLast('.') in setOf("FMLCommonHandler", "ServerLifecycleHooks", "MinecraftServer") ||
                        "FMLCommonHandler" in sStr ||
                        "ServerLifecycleHooks" in sStr ||
                        "PlayerList" in sStr ||
                        "MinecraftServer" in sType ||
                        "PlayerList" in sType ||
                        "FML" in sType
                    if (isServerOrFml) {
                        call.setName("getServer")
                        changed = true
                    }
                }
                "getWorld" -> if (call.arguments.size == 1) {
                    val arg0 = call.getArgument(0)
                    val aStr = arg0.toString()
                    val aType = runCatching { arg0.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val sType = call.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }.orEmpty()
                    val sTail = sStr.substringAfterLast('.')
                    val isServerReceiver = "Server" in sType || "DimensionManager" in sType ||
                        sTail in setOf("server", "minecraftServer", "DimensionManager") ||
                        sStr.endsWith("getServer()") || sStr.endsWith("getMinecraftServerInstance()") ||
                        sStr.endsWith("getServerForPlayer()") || "FMLCommonHandler" in sStr
                    val isContextArg = "Context" in aType || "ctx" in aStr.lowercase() || "context" in aStr.lowercase()
                    if (isServerReceiver && !isContextArg && "proxy" !in sStr.lowercase() &&
                        !aStr.startsWith("World.") && !aStr.startsWith("net.minecraft.world.World.")
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getServerWorld($sStr, $arg0)"))
                        changed = true
                    }
                }
                "preparePlayer" -> if (call.arguments.size == 2) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.noopPreparePlayer($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "updateTimeAndWeatherForPlayer" -> if (call.arguments.size == 2) {
                    call.setName("sendWorldInfo")
                    changed = true
                }
                "syncPlayerInventory" -> if (call.arguments.size == 1) {
                    call.setName("sendInventory")
                    changed = true
                }
                "firePlayerChangedDimensionEvent" -> if (call.arguments.size == 3) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.firePlayerChangedDimension(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "getIdFromPotion" -> if (call.arguments.size == 1 && sStr.substringAfterLast('.') in setOf("Potion", "Effect")) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.potion.Effect.getId(${call.getArgument(0)})"))
                    changed = true
                }
                "onTravelToDimension" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') == "ForgeHooks") {
                    val a1Type = runCatching { call.getArgument(1).calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if ("RegistryKey" !in a1Type) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.onTravelToDimension(${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "transferEntityToWorld" -> if (call.arguments.size == 5 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.transferEntityToWorld($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "spawnCreature" -> if (call.arguments.size == 5 && sStr.substringAfterLast('.') in setOf("ItemMonsterPlacer", "ForgeSpawnEggItem", "SpawnEggItem")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.spawnCreature(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "increaseMaxTradeUses" -> if (call.arguments.size == 1) {
                    val target = if (sStr.isNotEmpty()) sStr else "this"
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.increaseMaxTradeUses($target, ${call.getArgument(0)})"))
                    changed = true
                }
                "writeToTags" -> if (call.arguments.isEmpty()) {
                    call.setName("write")
                    changed = true
                }
                "displayVillagerTradeGui" -> if (call.arguments.size == 1 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.displayVillagerTradeGui($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "displayGUIChest" -> if (call.arguments.size == 1 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.displayGUIChest($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "setWorldTime" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    val sType = call.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it) }.orEmpty()
                    val isWorld = sType.substringAfterLast('.') in setOf("World", "ServerWorld", "ClientWorld") || "world" in sStr.lowercase()
                    if (isWorld) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.setWorldTime($sStr, ${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "areAllPlayersAsleep" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.areAllPlayersAsleep($sStr)"))
                    changed = true
                }
                "getTimeLightningFlash" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getTimeLightningFlash($sStr)"))
                    changed = true
                }
                "canBlockFreezeWater" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.canBlockFreezeWater($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "canSnowAt" -> if (call.arguments.size == 2 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.canSnowAt($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getHorizon" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getHorizon($sStr)"))
                    changed = true
                }
                "getCloudColour" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getCloudColour($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getStarBrightness" -> if (call.arguments.size == 1 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getStarBrightness($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getBlockDensity" -> if (call.arguments.size == 2 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBlockDensity($sStr, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "queueUnloadAll" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.queueUnloadAll($sStr)"))
                    changed = true
                }
                "getProfessionForge" -> if (call.arguments.isEmpty() && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getProfessionForge($sStr)"))
                    changed = true
                }
                "enableCommands" -> if (call.arguments.isEmpty() && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.enableCommands($sStr)"))
                    changed = true
                }
                "saveAllData" -> if (call.arguments.isEmpty() && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.saveAllData($sStr)"))
                    changed = true
                }
                "flushCache" -> if (call.arguments.isEmpty() && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.flushCache($sStr)"))
                    changed = true
                }
                "deleteWorldDirectory" -> if (call.arguments.size == 1 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.deleteWorldDirectory($sStr, ${call.getArgument(0)})"))
                    changed = true
                }
                "isInsideStructure" -> if (call.arguments.size == 3 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.isInsideStructure($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "plantFlower" -> if (call.arguments.size == 3 && sStr.isNotEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.plantFlower($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "canBlockStay" -> if (call.arguments.size == 3 && sStr.isNotEmpty() && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.canBlockStay($sStr, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "hasType" -> if (call.arguments.size == 2 && sStr.substringAfterLast('.') == "BiomeDictionary") {
                    val a0Type = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if ("RegistryKey" !in a0Type) {
                        call.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.biomeHasType(${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
                "findField" -> if (call.arguments.size >= 2 &&
                    (sStr == "Accessors" || sStr.endsWith(".Accessors")) &&
                    cu.imports.any { !it.isStatic && !it.isAsterisk && it.name.identifier == "Accessor" }
                ) {
                    val names = call.arguments.drop(1)
                        .filter { it.isStringLiteralExpr }
                        .map { it.asStringLiteralExpr().asString() }
                        .toSet()
                    val rep = when {
                        "blockType" in names || "field_145854_h" in names ->
                            "new Accessor<net.minecraft.block.Block>() { @Override public net.minecraft.block.Block get(Object modporterObj) { return $pkg.ModporterLegacyWorldCompat.getTileBlockType((net.minecraft.tileentity.TileEntity) modporterObj); } @Override public void set(Object modporterObj, net.minecraft.block.Block modporterVal) { $pkg.ModporterLegacyWorldCompat.setTileBlockType((net.minecraft.tileentity.TileEntity) modporterObj, modporterVal); } }"
                        "blockMetadata" in names || "field_145847_g" in names ->
                            "new Accessor<Integer>() { @Override public Integer get(Object modporterObj) { return $pkg.ModporterLegacyWorldCompat.getTileMetadata((net.minecraft.tileentity.TileEntity) modporterObj); } @Override public void set(Object modporterObj, Integer modporterVal) { $pkg.ModporterLegacyWorldCompat.setTileMetadata((net.minecraft.tileentity.TileEntity) modporterObj, modporterVal != null ? modporterVal : 0); } }"
                        "skullRotation" in names || "field_145910_i" in names ->
                            "new Accessor<Integer>() { @Override public Integer get(Object modporterObj) { return $pkg.ModporterLegacyWorldCompat.getSkullRotation(modporterObj); } @Override public void set(Object modporterObj, Integer modporterVal) { $pkg.ModporterLegacyWorldCompat.setSkullRotation(modporterObj, modporterVal != null ? modporterVal : 0); } }"
                        else -> null
                    }
                    if (rep != null) {
                        call.replace(StaticJavaParser.parseExpression(rep))
                        changed = true
                    }
                }
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val scStr = fa.scope.toString()
            if (fa.nameAsString == "RECIPES" && scStr.substringAfterLast('.') == "ForgeRegistries") {
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.RECIPES"))
                changed = true
            } else if (fa.nameAsString == "fallInstantly" && scStr.substringAfterLast('.') in setOf("BlockFalling", "FallingBlock")) {
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.fallInstantly"))
                changed = true
            } else if (fa.nameAsString == "blockState" && ("blockInfo" in scStr || "BlockInfo" in runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull().orEmpty())) {
                fa.setName("state")
                changed = true
            }
        }
        for (castExpr in cu.findAll(com.github.javaparser.ast.expr.CastExpr::class.java).toList()) {
            if (castExpr.findCompilationUnit().isEmpty) continue
            val tName = castExpr.type.asString().substringBefore('<').substringAfterLast('.')
            if (tName == "ForgeRegistry") {
                val innerFa = generateSequence(castExpr.expression) {
                    (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner
                }.last() as? FieldAccessExpr ?: continue
                if (innerFa.nameAsString == "RECIPES") {
                    val parentEnc = castExpr.parentNode.orElse(null) as? com.github.javaparser.ast.expr.EnclosedExpr
                    if (parentEnc != null) {
                        parentEnc.replace(innerFa.clone())
                    } else {
                        castExpr.replace(innerFa.clone())
                    }
                    changed = true
                }
            }
        }
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString == "ChunkPrimer" && oce.arguments.isEmpty()) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.world.chunk.ChunkPrimer(new net.minecraft.util.math.ChunkPos(0, 0), net.minecraft.util.palette.UpgradeData.EMPTY)"))
                changed = true
            } else if (oce.type.nameAsString == "Chunk" && oce.arguments.size == 4) {
                val a1 = oce.getArgument(1)
                val a1Type = runCatching { a1.calculateResolvedType().describe() }.getOrNull().orEmpty()
                if (a1Type.endsWith("ChunkPrimer") || "primer" in a1.toString().lowercase()) {
                    oce.setArguments(NodeList(oce.getArgument(0).clone(), a1.clone()))
                    changed = true
                }
            }
        }
        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (bin.findCompilationUnit().isEmpty) continue
            if (bin.operator !in setOf(com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS, com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS)) continue
            val lStr = bin.left.toString(); val rStr = bin.right.toString()
            val (biomeExpr, keyExpr) = when {
                (rStr.startsWith("Biomes.") || ".Biomes." in rStr) && "getOrThrow(" !in rStr && "resolveBiome(" !in rStr -> bin.left to bin.right
                (lStr.startsWith("Biomes.") || ".Biomes." in lStr) && "getOrThrow(" !in lStr && "resolveBiome(" !in lStr -> bin.right to bin.left
                else -> null
            } ?: continue
            val bType = runCatching { biomeExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
            if (bType.endsWith("Biome") || "biome" in biomeExpr.toString().lowercase() || biomeExpr.toString() in setOf("b", "bio")) {
                val neg = if (bin.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) "!" else ""
                bin.replace(StaticJavaParser.parseExpression("${neg}$pkg.ModporterLegacyWorldCompat.isBiome($biomeExpr, $keyExpr)"))
                changed = true
            }
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.findCompilationUnit().isEmpty) continue
            val nws = t.nameWithScope
            when {
                nws in setOf("BlockFlower.EnumFlowerType", "FlowerBlock.EnumFlowerType", "net.minecraft.block.BlockFlower.EnumFlowerType", "net.minecraft.block.FlowerBlock.EnumFlowerType") -> {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.EnumFlowerType"))
                    changed = true
                }
                nws in setOf("Biome.TempCategory", "net.minecraft.world.biome.Biome.TempCategory") -> {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.BiomeTempCategory"))
                    changed = true
                }
                nws in setOf("EntityVillager.ITradeList", "VillagerEntity.ITradeList", "net.minecraft.entity.passive.EntityVillager.ITradeList", "net.minecraft.entity.merchant.villager.VillagerEntity.ITradeList") -> {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.ITradeList"))
                    changed = true
                }
            }
        }
        // Rewrite legacy 4-arg LootEntry subclasses and anonymous classes to ModporterLegacyWorldCompat.LegacyLootEntry
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            if (cls.extendedTypes.any { it.nameAsString == "LootEntry" || it.nameWithScope == "net.minecraft.loot.LootEntry" }) {
                val has4ArgSuper = cls.constructors.any { ctor ->
                    val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    first != null && !first.isThis && first.arguments.size == 4
                }
                if (has4ArgSuper) {
                    cls.extendedTypes.replaceAll { ext ->
                        if (ext.nameAsString == "LootEntry" || ext.nameWithScope == "net.minecraft.loot.LootEntry") {
                            StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyLootEntry")
                        } else ext
                    }
                    changed = true
                }
            }
        }
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.anonymousClassBody.isPresent && oce.arguments.size == 4 &&
                (oce.type.nameAsString == "LootEntry" || oce.type.nameWithScope == "net.minecraft.loot.LootEntry")
            ) {
                oce.setType(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModporterLegacyWorldCompat.LegacyLootEntry"))
                changed = true
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString == "EnumFlowerType" && fa.scope.toString().substringAfterLast('.') in setOf("BlockFlower", "FlowerBlock")) {
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.EnumFlowerType"))
                changed = true
            } else if (fa.nameAsString == "TempCategory" && fa.scope.toString().substringAfterLast('.') == "Biome") {
                fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.BiomeTempCategory"))
                changed = true
            } else if (fa.nameAsString == "decorator") {
                val p = fa.parentNode.orElse(null)
                if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) continue
                val scStr = fa.scope.toString()
                if (scStr in setOf("this", "super")) continue
                val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                if (sType != null && (sType == "Biome" || sType.endsWith(".Biome"))) {
                    fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.getBiomeDecorator(${fa.scope})"))
                    changed = true
                }
            }
        }
        // Wrap `Biomes.<CONST>` (RegistryKey<Biome>) passed into `Biome` / `List<Biome>` / `Set<Biome>` initializers
        for (vd in cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
            if (vd.findCompilationUnit().isEmpty || !vd.initializer.isPresent) continue
            val tStr = vd.typeAsString.replace(" ", "")
            val expectsBiome = tStr in setOf("Biome", "net.minecraft.world.biome.Biome", "Biome[]", "net.minecraft.world.biome.Biome[]") ||
                tStr.endsWith("<Biome>") || tStr.endsWith("<net.minecraft.world.biome.Biome>")
            if (!expectsBiome) continue
            val initExpr = vd.initializer.get()
            for (fa in initExpr.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val p = fa.parentNode.orElse(null)
                if (p is MethodCallExpr && p.nameAsString == "resolveBiome") continue
                val fStr = fa.toString()
                if ((fStr.startsWith("Biomes.") || ".Biomes." in fStr) &&
                    fa.scope.toString().substringAfterLast('.') == "Biomes"
                ) {
                    fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.resolveBiome($fStr)"))
                    changed = true
                }
            }
        }
        for (ret in cu.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).toList()) {
            if (ret.findCompilationUnit().isEmpty || !ret.expression.isPresent) continue
            val encM = ret.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
            val mRet = encM?.typeAsString.orEmpty()
            if (mRet != "Biome" && mRet != "net.minecraft.world.biome.Biome") continue
            for (fa in ret.expression.get().findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val p = fa.parentNode.orElse(null)
                if (p is MethodCallExpr && p.nameAsString == "resolveBiome") continue
                val fStr = fa.toString()
                if ((fStr.startsWith("Biomes.") || ".Biomes." in fStr) &&
                    fa.scope.toString().substringAfterLast('.') == "Biomes"
                ) {
                    fa.replace(StaticJavaParser.parseExpression("$pkg.ModporterLegacyWorldCompat.resolveBiome($fStr)"))
                    changed = true
                }
            }
        }
        val biomeCatByLegacyClass = mapOf(
            "BiomePlains" to "PLAINS",
            "BiomeSnow" to "ICY",
            "BiomeHills" to "EXTREME_HILLS",
            "BiomeForest" to "FOREST",
            "BiomeDesert" to "DESERT",
            "BiomeSwamp" to "SWAMP",
            "BiomeTaiga" to "TAIGA",
            "BiomeJungle" to "JUNGLE",
            "BiomeOcean" to "OCEAN",
            "BiomeMesa" to "MESA",
            "BiomeSavanna" to "SAVANNA",
            "BiomeMushroomIsland" to "MUSHROOM",
            "BiomeBeach" to "BEACH",
            "BiomeRiver" to "RIVER",
            "BiomeHell" to "NETHER",
            "BiomeEnd" to "THEEND",
        )
        for (ioe in cu.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).toList()) {
            if (ioe.findCompilationUnit().isEmpty) continue
            val tSimple = ioe.type.asString().substringAfterLast('.')
            val expr = ioe.expression
            val biomeCat = biomeCatByLegacyClass[tSimple]
            if (biomeCat != null) {
                ioe.replace(StaticJavaParser.parseExpression("(($expr) != null && ($expr).getCategory() == net.minecraft.world.biome.Biome.Category.$biomeCat)"))
                changed = true
                continue
            }
            when (tSimple) {
                "ItemShulkerBox" -> {
                    ioe.replace(StaticJavaParser.parseExpression("(net.minecraft.block.Block.getBlockFromItem(($expr) instanceof net.minecraft.item.Item ? (net.minecraft.item.Item) ($expr) : null) instanceof net.minecraft.block.ShulkerBoxBlock)"))
                    changed = true
                }
                "IEntityOwnable" -> {
                    ioe.replace(StaticJavaParser.parseExpression("(($expr) instanceof $pkg.ModporterLegacyWorldCompat.IEntityOwnable || ($expr) instanceof net.minecraft.entity.passive.TameableEntity || ($expr) instanceof net.minecraft.entity.passive.horse.AbstractHorseEntity)"))
                    changed = true
                }
                "IProjectile" -> {
                    ioe.replace(StaticJavaParser.parseExpression("(($expr) instanceof net.minecraft.entity.projectile.ProjectileEntity || ($expr) instanceof $pkg.ModporterLegacyWorldCompat.IProjectile)"))
                    changed = true
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString in setOf("getOwner", "getOwnerId") && call.arguments.isEmpty() && call.scope.isPresent) {
                val unwrappedScope = generateSequence(call.scope.get()) {
                    (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner
                }.last()
                if (unwrappedScope is com.github.javaparser.ast.expr.CastExpr &&
                    unwrappedScope.type.asString().substringAfterLast('.') == "IEntityOwnable"
                ) {
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$pkg.ModporterLegacyWorldCompat.${call.nameAsString}(${unwrappedScope.expression})"
                        )
                    )
                    changed = true
                }
            }
        }
        cu.imports.removeIf {
            it.nameAsString in setOf(
                "net.minecraft.world.biome.BiomePlains",
                "net.minecraft.world.biome.BiomeSnow",
                "net.minecraft.world.biome.BiomeHills",
                "net.minecraft.world.biome.BiomeForest",
                "net.minecraft.world.biome.BiomeDesert",
                "net.minecraft.world.biome.BiomeSwamp",
                "net.minecraft.world.biome.BiomeTaiga",
                "net.minecraft.world.biome.BiomeJungle",
                "net.minecraft.world.biome.BiomeOcean",
                "net.minecraft.world.biome.BiomeMesa",
                "net.minecraft.world.biome.BiomeSavanna",
                "net.minecraft.world.biome.BiomeMushroomIsland",
                "net.minecraft.world.biome.BiomeBeach",
                "net.minecraft.world.biome.BiomeRiver",
                "net.minecraft.world.biome.BiomeHell",
                "net.minecraft.world.biome.BiomeEnd",
                "net.minecraftforge.common.util.EnumHelper",
                "net.minecraft.item.ItemShulkerBox",
            )
        }
        val enumProtectedArmorNames = HashSet<String>().apply {
            cu.findAll(com.github.javaparser.ast.stmt.SwitchStmt::class.java).forEach { sw ->
                sw.selector.toString().substringAfterLast('.').takeIf { it.isNotEmpty() }?.let { add(it) }
            }
            cu.findAll(MethodCallExpr::class.java).forEach { mc ->
                if (mc.nameAsString in setOf("name", "ordinal") && mc.arguments.isEmpty() && mc.scope.isPresent) {
                    mc.scope.get().toString().substringAfterLast('.').takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
            cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).forEach { assign ->
                if (assign.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN &&
                    assign.target.toString().substringAfterLast('.') in this &&
                    assign.value is NameExpr
                ) {
                    add((assign.value as NameExpr).nameAsString)
                }
            }
        }
        fun isEnumProtectedArmorTypeNode(t: ClassOrInterfaceType): Boolean = when (val parent = t.parentNode.orElse(null)) {
            is com.github.javaparser.ast.body.VariableDeclarator -> parent.nameAsString in enumProtectedArmorNames
            is com.github.javaparser.ast.body.Parameter -> parent.nameAsString in enumProtectedArmorNames
            is com.github.javaparser.ast.body.MethodDeclaration ->
                parent.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).any { ret ->
                    ret.expression.map { e -> e.toString().substringAfterLast('.') in enumProtectedArmorNames }.orElse(false)
                }
            else -> false
        }
        val importsArmorMat = cu.imports.any { it.nameAsString in setOf("net.minecraft.item.ItemArmor.ArmorMaterial", "net.minecraft.item.ArmorMaterial", "net.minecraft.item.ItemArmor") }
        val importsToolMat = cu.imports.any { it.nameAsString in setOf("net.minecraft.item.Item.ToolMaterial", "net.minecraft.item.ItemTier", "net.minecraft.item.Item") }
        if (hasCustomMaterials) {
            for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.findCompilationUnit().isEmpty) continue
                val p = t.parentNode.orElse(null)
                if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) continue
                if (p is com.github.javaparser.ast.expr.TypeExpr) continue
                val raw = t.nameWithScope
                if (raw in setOf("ItemArmor.ArmorMaterial", "net.minecraft.item.ItemArmor.ArmorMaterial") ||
                    (importsArmorMat && !t.scope.isPresent && t.nameAsString == "ArmorMaterial")
                ) {
                    val targetMat = if (isEnumProtectedArmorTypeNode(t)) "net.minecraft.item.ArmorMaterial" else "net.minecraft.item.IArmorMaterial"
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(targetMat))
                    changed = true
                } else if (raw in setOf("Item.ToolMaterial", "net.minecraft.item.Item.ToolMaterial") ||
                    (importsToolMat && !t.scope.isPresent && t.nameAsString == "ToolMaterial")
                ) {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.IItemTier"))
                    changed = true
                }
            }
            // Widen non-ArmorItem tool item constructors taking ItemTier/ToolMaterial -> IItemTier so custom tiers pass cleanly
            val remTypes = cu.types.joinToString("\n") { it.toString() }
            cu.imports.removeIf { imp ->
                (imp.nameAsString == "net.minecraft.item.ItemArmor.ArmorMaterial" && !Regex("""\bArmorMaterial\.""").containsMatchIn(remTypes)) ||
                    (imp.nameAsString == "net.minecraft.item.Item.ToolMaterial" && !Regex("""\bToolMaterial\.""").containsMatchIn(remTypes))
            }
        }
        // Unconditionally widen parameter/field/variable/return types `ItemTier`/`ToolMaterial`/`ArmorMaterial` to `IItemTier`/`IArmorMaterial`
        val declaresLocalMaterial = cu.findAll(ClassOrInterfaceDeclaration::class.java).any { it.nameAsString in setOf("ToolMaterial", "ArmorMaterial") } ||
            cu.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java).any { it.nameAsString in setOf("ToolMaterial", "ArmorMaterial") }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.findCompilationUnit().isEmpty) continue
            val p = t.parentNode.orElse(null)
            if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) continue
            if (p is com.github.javaparser.ast.expr.TypeExpr) continue
            if (p !is com.github.javaparser.ast.body.Parameter &&
                p !is com.github.javaparser.ast.body.VariableDeclarator &&
                p !is com.github.javaparser.ast.body.MethodDeclaration &&
                p !is ClassOrInterfaceType
            ) continue
            val raw = t.nameWithScope
            when {
                raw in setOf("ItemTier", "net.minecraft.item.ItemTier", "Item.ToolMaterial", "net.minecraft.item.Item.ToolMaterial") ||
                    (!declaresLocalMaterial && !t.scope.isPresent && t.nameAsString == "ToolMaterial") -> {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.IItemTier"))
                    changed = true
                }
                raw in setOf("ItemArmor.ArmorMaterial", "net.minecraft.item.ItemArmor.ArmorMaterial") ||
                    (!declaresLocalMaterial && !t.scope.isPresent && t.nameAsString == "ArmorMaterial") -> {
                    val targetMat = if (isEnumProtectedArmorTypeNode(t)) "net.minecraft.item.ArmorMaterial" else "net.minecraft.item.IArmorMaterial"
                    if (t.nameWithScope != targetMat) {
                        t.replace(StaticJavaParser.parseClassOrInterfaceType(targetMat))
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    fun emitArtifactsIfNeeded(
        modDir: Path,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        apply: Boolean,
        sdkContext: Forge1122SdkContext? = null,
        dynamicDimensions: Boolean = false,
    ): List<Pair<Path, String>> {
        val emitted = mutableListOf<Pair<Path, String>>()
        val pkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val pkgDir = modDir.resolve("src/main/java/${pkg.replace('.', '/')}")
        val lwjglPkg = sdkContext?.bridgePackage("ModporterLegacyLwjgl", pkg) ?: pkg

        if (collected.needsModelBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyModels") != true) {
            val path = pkgDir.resolve("ModporterLegacyModels.java")
            val code = renderLegacyModels(pkg, collected.hasLwjglBridge, lwjglPkg, metadata.modId.takeIf { collected.customSpriteMap || collected.effectSprites.isNotEmpty() || collected.imageLayers || collected.indexedIcons })
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsUnlistedStateBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyBlockState") != true) {
            val path = pkgDir.resolve("ModporterLegacyBlockState.java")
            val code = renderLegacyBlockState(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsFluidBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyFluids") != true) {
            val path = pkgDir.resolve("ModporterLegacyFluids.java")
            val code = renderLegacyFluids(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsRegistryBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyRegistries") != true) {
            val path = pkgDir.resolve("ModporterLegacyRegistries.java")
            val code = renderLegacyRegistries(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsWorldRecipeBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyWorldCompat") != true) {
            val path = pkgDir.resolve("ModporterLegacyWorldCompat.java")
            if (dynamicDimensions) {
                val dimensions = pkgDir.resolve("ModporterDimensions.java")
                val runtime = Forge1122Dimensions.render(pkg, metadata.modId)
                if (apply) {
                    Files.createDirectories(dimensions.parent)
                    Files.writeString(dimensions, runtime, UTF_8)
                }
                emitted += dimensions to runtime
            }
            val code = renderLegacyWorldCompat(pkg, collected.needsProfilerBridge, dynamicDimensions)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        return emitted
    }

    private fun renderLegacyModels(pkg: String, hasLwjglBridge: Boolean, lwjglPkg: String, spriteOwner: String?): String = """package $pkg;

import com.google.common.collect.ImmutableMap;
import java.util.Collection;
import java.util.Collections;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.model.IBakedModel;
import net.minecraft.client.renderer.model.ItemCameraTransforms.TransformType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.resources.IReloadableResourceManager;
import net.minecraft.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.vector.Matrix4f;
import net.minecraft.util.math.vector.TransformationMatrix;

/**
 * Zero-reflection compatibility bridge for legacy Forge 1.12.2 IModel/TRSRTransformation contracts.
 */
public final class ModporterLegacyModels {
    private ModporterLegacyModels() {}

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void setItemStackRenderer(net.minecraft.item.Item item, net.minecraft.client.renderer.tileentity.ItemStackTileEntityRenderer renderer) {
        if (item != null && renderer != null) {
            item.ister = () -> renderer;
        }
    }

    public interface IModelPart {}

    public interface IModelState {
        Optional<TRSRTransformation> apply(Optional<? extends IModelPart> part);
        default Optional<TRSRTransformation> applyPart(Object part) {
            return apply(part instanceof IModelPart ? Optional.of((IModelPart) part) : Optional.empty());
        }
    }

    public static final class CapabilityAnimation {
        private CapabilityAnimation() {}
        public static final net.minecraftforge.common.capabilities.Capability<IAnimationStateMachine> ANIMATION_CAPABILITY = null;
    }

    public static final class UnpackedBakedQuad {
        private UnpackedBakedQuad() {}
        public static final class Builder extends net.minecraftforge.client.model.pipeline.BakedQuadBuilder {
            public Builder(VertexFormat fmt) {
                super();
            }
        }
    }

    public static final com.google.gson.JsonDeserializer<TRSRTransformation> TRSR_DESERIALIZER = (el, t, ctx) -> TRSRTransformation.identity();

    public static final class TRSRTransformation implements IModelState {
        public static final TRSRTransformation IDENTITY = new TRSRTransformation(TransformationMatrix.identity());
        private final TransformationMatrix matrix;

        public TRSRTransformation(TransformationMatrix matrix) {
            this.matrix = matrix != null ? matrix : TransformationMatrix.identity();
        }

        public TRSRTransformation(javax.vecmath.Matrix4f mat) {
            this(fromVecmath(mat));
        }

        public TRSRTransformation(
            @javax.annotation.Nullable javax.vecmath.Vector3f translation,
            @javax.annotation.Nullable javax.vecmath.Quat4f leftRot,
            @javax.annotation.Nullable javax.vecmath.Vector3f scale,
            @javax.annotation.Nullable javax.vecmath.Quat4f rightRot
        ) {
            net.minecraft.util.math.vector.Vector3f t = translation != null
                ? new net.minecraft.util.math.vector.Vector3f(translation.x, translation.y, translation.z) : null;
            net.minecraft.util.math.vector.Quaternion lr = leftRot != null
                ? new net.minecraft.util.math.vector.Quaternion(leftRot.x, leftRot.y, leftRot.z, leftRot.w) : null;
            net.minecraft.util.math.vector.Vector3f s = scale != null
                ? new net.minecraft.util.math.vector.Vector3f(scale.x, scale.y, scale.z) : null;
            net.minecraft.util.math.vector.Quaternion rr = rightRot != null
                ? new net.minecraft.util.math.vector.Quaternion(rightRot.x, rightRot.y, rightRot.z, rightRot.w) : null;
            this.matrix = new TransformationMatrix(t, lr, s, rr);
        }

        public static javax.vecmath.Quat4f quatFromXYZDegrees(@javax.annotation.Nullable javax.vecmath.Vector3f xyz) {
            if (xyz == null) return new javax.vecmath.Quat4f(0.0F, 0.0F, 0.0F, 1.0F);
            net.minecraft.util.math.vector.Quaternion q = new net.minecraft.util.math.vector.Quaternion(xyz.x, xyz.y, xyz.z, true);
            return new javax.vecmath.Quat4f(q.getX(), q.getY(), q.getZ(), q.getW());
        }

        public static TRSRTransformation identity() {
            return IDENTITY;
        }

        public static TRSRTransformation blockCenterToCorner(TRSRTransformation transform) {
            return transform != null ? transform.blockCenterToCorner() : IDENTITY;
        }

        public static TRSRTransformation blockCornerToCenter(TRSRTransformation transform) {
            return transform != null ? transform : IDENTITY;
        }

        public TRSRTransformation blockCenterToCorner() {
            return new TRSRTransformation(matrix.blockCenterToCorner());
        }

        public TRSRTransformation compose(TRSRTransformation other) {
            return new TRSRTransformation(matrix.compose(other.matrix));
        }

        public Matrix4f getMatrix() {
            return matrix.getMatrix();
        }

        public javax.vecmath.Matrix4f getMatrixVec() {
            return toVecmath(matrix.getMatrix());
        }

        public TransformationMatrix toTransformationMatrix() {
            return matrix;
        }

        public static TransformationMatrix fromVecmath(javax.vecmath.Matrix4f m) {
            if (m == null) return TransformationMatrix.identity();
            Matrix4f mc = new Matrix4f(new float[]{
                m.m00, m.m01, m.m02, m.m03,
                m.m10, m.m11, m.m12, m.m13,
                m.m20, m.m21, m.m22, m.m23,
                m.m30, m.m31, m.m32, m.m33
            });
            return new TransformationMatrix(mc);
        }

        public static javax.vecmath.Matrix4f toVecmath(Matrix4f mc) {
            if (mc == null) {
                javax.vecmath.Matrix4f id = new javax.vecmath.Matrix4f();
                id.setIdentity();
                return id;
            }
            float[] vals = new float[16];
            java.nio.FloatBuffer buf = java.nio.FloatBuffer.wrap(vals);
            mc.write(buf);
            return new javax.vecmath.Matrix4f(vals);
        }

        public static javax.vecmath.Matrix4f toVecmath(javax.vecmath.Matrix4f m) {
            return m != null ? new javax.vecmath.Matrix4f(m) : new javax.vecmath.Matrix4f();
        }

        public static javax.vecmath.Matrix4f toVecmath(TransformationMatrix tm) {
            return toVecmath(tm != null ? tm.getMatrix() : null);
        }
${if (hasLwjglBridge) """
        public static $lwjglPkg.ModporterLegacyLwjgl.Matrix4f toLwjgl(javax.vecmath.Matrix4f m) {
            $lwjglPkg.ModporterLegacyLwjgl.Matrix4f out = new $lwjglPkg.ModporterLegacyLwjgl.Matrix4f();
            if (m != null) {
                out.m00 = m.m00; out.m01 = m.m01; out.m02 = m.m02; out.m03 = m.m03;
                out.m10 = m.m10; out.m11 = m.m11; out.m12 = m.m12; out.m13 = m.m13;
                out.m20 = m.m20; out.m21 = m.m21; out.m22 = m.m22; out.m23 = m.m23;
                out.m30 = m.m30; out.m31 = m.m31; out.m32 = m.m32; out.m33 = m.m33;
            }
            return out;
        }
""" else ""}

        @Override
        public Optional<TRSRTransformation> apply(Optional<? extends IModelPart> part) {
            return part.isPresent() ? Optional.empty() : Optional.of(this);
        }
    }

    public static final class ModelStateComposition implements IModelState {
        private final IModelState first;
        private final IModelState second;

        public ModelStateComposition(IModelState first, IModelState second) {
            this.first = first;
            this.second = second;
        }

        @Override
        public Optional<TRSRTransformation> apply(Optional<? extends IModelPart> part) {
            Optional<TRSRTransformation> a = first != null ? first.apply(part) : Optional.empty();
            Optional<TRSRTransformation> b = second != null ? second.apply(part) : Optional.empty();
            if (a.isPresent() && b.isPresent()) return Optional.of(a.get().compose(b.get()));
            return a.isPresent() ? a : b;
        }
    }

    public interface IModel {
        default Collection<ResourceLocation> getDependencies() { return Collections.emptyList(); }
        default Collection<ResourceLocation> getTextures() { return Collections.emptyList(); }
        IBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter);
        default IModelState getDefaultState() { return TRSRTransformation.identity(); }
        default IModel process(ImmutableMap<String, String> customData) { return this; }
        default IModel retexture(ImmutableMap<String, String> textures) { return this; }
        default IModel smoothLighting(boolean value) { return this; }
        default IModel gui3d(boolean value) { return this; }
        default IModel uvlock(boolean value) { return this; }
        default Optional<? extends IClip> getClip(String name) { return Optional.empty(); }
    }

    public interface ICustomModelLoader extends net.minecraft.resources.IResourceManagerReloadListener {
        boolean accepts(ResourceLocation modelLocation);
        IModel loadModel(ResourceLocation modelLocation) throws Exception;
        @Override
        default void onResourceManagerReload(IResourceManager resourceManager) {}
    }

    public static final class ModelLoaderRegistry {
        public static class LoaderException extends Exception {
            public LoaderException(String message) { super(message); }
            public LoaderException(String message, Throwable cause) { super(message, cause); }
        }
        private ModelLoaderRegistry() {}
        public static void registerLoader(ICustomModelLoader loader) {}
        public static IModel getMissingModel() {
            return (state, format, tex) -> Minecraft.getInstance().getModelManager().getMissingModel();
        }
        public static IModel getModel(ResourceLocation location) throws Exception {
            return ${if (spriteOwner == null) "getMissingModel()" else "SpritePack.readModel(location)"};
        }
        public static IModel getModelOrLogError(ResourceLocation location, String error) {
            return getMissingModel();
        }
        public static IModel getModelOrMissing(ResourceLocation location) {
            return getMissingModel();
        }
        public static IAnimationStateMachine loadASM(ResourceLocation location, ImmutableMap<String, ITimeValue> parameters) {
            return null;
        }
    }

    public static void setCustomMeshDefinition(net.minecraft.item.Item item, ItemMeshDefinition meshDef) {
        if (item == null || meshDef == null) return;
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(
            net.minecraftforge.api.distmarker.Dist.CLIENT,
            () -> () -> ClientModelSubscriber.registerMesh(item, meshDef)
        );
    }

    public static void setCustomModelResourceLocation(
        net.minecraft.item.Item item,
        int meta,
        net.minecraft.client.renderer.model.ModelResourceLocation location
    ) {
        if (item == null || location == null) return;
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(
            net.minecraftforge.api.distmarker.Dist.CLIENT,
            () -> () -> ClientModelSubscriber.registerItemModel(item, meta, location)
        );
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    @net.minecraftforge.fml.common.Mod.EventBusSubscriber(value = net.minecraftforge.api.distmarker.Dist.CLIENT, bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD)
    public static final class ClientModelSubscriber {
${if (spriteOwner == null) "" else """
        static { SpritePack.install(); }
        @net.minecraftforge.eventbus.api.SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
        public static void beginStitch(net.minecraftforge.client.event.TextureStitchEvent.Pre event) {
            ResourceLocation atlas = event.getMap().getTextureLocation();
            if (atlas.getPath().equals("textures/atlas/banner_patterns.png")) SpritePack.renderLayers("banner");
            if (atlas.getPath().equals("textures/atlas/shield_patterns.png")) SpritePack.renderLayers("shield");
            if (isBlocksTextureAtlas(event.getMap())) {
                SpritePack.DATA.keySet().removeIf(id -> !id.getPath().startsWith("textures/mob_effect/") && !SpritePack.LAYERS.containsKey(id));
                SpritePack.MODELS.clear();
            } else if (new ResourceLocation("minecraft", "textures/atlas/mob_effects.png").equals(event.getMap().getTextureLocation())) {
                SpritePack.effectIcons();
            }
        }
        @net.minecraftforge.eventbus.api.SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
        public static void finishStitch(net.minecraftforge.client.event.TextureStitchEvent.Pre event) {
            if (!isBlocksTextureAtlas(event.getMap())) return;
            int count = 0;
            for (ResourceLocation file : SpritePack.DATA.keySet()) {
                String path = file.getPath();
                if (!path.endsWith(".png") || path.startsWith("textures/mob_effect/") || SpritePack.LAYERS.containsKey(file)) continue;
                event.addSprite(new ResourceLocation(file.getNamespace(), path.substring(9, path.length() - 4)));
                count++;
            }
            org.apache.logging.log4j.LogManager.getLogger().info("Registered {} custom sprites for {}", count, SpritePack.OWNER);
        }
"""}
        private static final java.util.Map<net.minecraft.item.Item, net.minecraft.client.renderer.model.ModelResourceLocation> PRIMARY_ITEM_MODELS = new java.util.concurrent.ConcurrentHashMap<>();
        private static final java.util.Map<net.minecraft.item.Item, ItemMeshDefinition> MESH_DEFS = new java.util.concurrent.ConcurrentHashMap<>();
        private static final java.util.Map<net.minecraft.block.Block, IStateMapper> STATE_MAPPERS = new java.util.concurrent.ConcurrentHashMap<>();
        private static final java.util.Set<net.minecraft.client.renderer.model.ModelResourceLocation> ALL_LOCATIONS = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private static final java.util.Map<ResourceLocation, java.util.Set<ResourceLocation>> PENDING_SPRITES = new java.util.concurrent.ConcurrentHashMap<>();
        private static volatile java.util.Map<ResourceLocation, IBakedModel> lastModelRegistry;
        private static volatile IBakedModel lastMissingModel;
        private static volatile boolean flushScheduled;

        static void registerMesh(net.minecraft.item.Item item, ItemMeshDefinition meshDef) {
            MESH_DEFS.put(item, meshDef);
            try {
                net.minecraft.client.renderer.model.ModelResourceLocation loc = meshDef.getModelLocation(new net.minecraft.item.ItemStack(item));
                if (loc != null) {
                    PRIMARY_ITEM_MODELS.putIfAbsent(item, loc);
                    ALL_LOCATIONS.add(loc);
                }
            } catch (Throwable ignored) {}
            scheduleLateFlush();
        }

        static void registerItemModel(
            net.minecraft.item.Item item,
            int meta,
            net.minecraft.client.renderer.model.ModelResourceLocation location
        ) {
            if (meta == 0) {
                PRIMARY_ITEM_MODELS.put(item, location);
            } else {
                PRIMARY_ITEM_MODELS.putIfAbsent(item, location);
            }
            ALL_LOCATIONS.add(location);
            scheduleLateFlush();
        }

        static void registerStateMapper(net.minecraft.block.Block block, IStateMapper mapper) {
            if (block != null && mapper != null) {
                STATE_MAPPERS.put(block, mapper);
                scheduleLateFlush();
            }
        }

        private static void scheduleLateFlush() {
            if (lastModelRegistry == null || flushScheduled) return;
            flushScheduled = true;
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.enqueue(() -> {
                    flushScheduled = false;
                    java.util.Map<ResourceLocation, IBakedModel> reg = lastModelRegistry;
                    IBakedModel missing = lastMissingModel;
                    if (reg != null && missing != null) {
                        applyAllMappings(reg, missing);
                        mc.getItemRenderer().getItemModelMesher().rebuildCache();
                        mc.getBlockRendererDispatcher().getBlockModelShapes().reloadModels();
                    }
                });
            }
        }

        private static void addModelIfPresent(IResourceManager rm, String ns, String rawPath) {
            if (ns == null || rawPath == null || rawPath.isEmpty()) return;
            String clean = rawPath;
            if (clean.startsWith("models/")) clean = clean.substring("models/".length());
            if (clean.endsWith(".json")) clean = clean.substring(0, clean.length() - ".json".length());
            if (rm != null) {
                ResourceLocation itemJson = new ResourceLocation(ns, "models/item/" + clean + ".json");
                if (rm.hasResource(itemJson)) {
                    net.minecraftforge.client.model.ModelLoader.addSpecialModel(new ResourceLocation(ns, "item/" + clean));
                    return;
                }
                ResourceLocation blockJson = new ResourceLocation(ns, "models/block/" + clean + ".json");
                if (rm.hasResource(blockJson)) {
                    net.minecraftforge.client.model.ModelLoader.addSpecialModel(new ResourceLocation(ns, "block/" + clean));
                }
            }
        }

        @net.minecraftforge.eventbus.api.SubscribeEvent
        public static void onTextureStitchPre(net.minecraftforge.client.event.TextureStitchEvent.Pre event) {
            ResourceLocation atlasLoc = event.getMap() != null ? event.getMap().getTextureLocation() : net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE;
            java.util.Set<ResourceLocation> pending = PENDING_SPRITES.get(atlasLoc);
            if (pending != null) {
                for (ResourceLocation rl : pending) {
                    ResourceLocation norm = normalizeSpriteLocation(rl);
                    if (norm != null) event.addSprite(norm);
                }
            }
        }

        @net.minecraftforge.eventbus.api.SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
        public static void onModelRegistry(net.minecraftforge.client.event.ModelRegistryEvent event) {
            for (java.util.Map.Entry<net.minecraft.item.Item, ItemMeshDefinition> entry : MESH_DEFS.entrySet()) {
                try {
                    net.minecraft.client.renderer.model.ModelResourceLocation loc = entry.getValue().getModelLocation(new net.minecraft.item.ItemStack(entry.getKey()));
                    if (loc != null) {
                        PRIMARY_ITEM_MODELS.putIfAbsent(entry.getKey(), loc);
                        ALL_LOCATIONS.add(loc);
                    }
                } catch (Throwable ignored) {}
            }
            Minecraft mc = Minecraft.getInstance();
            IResourceManager rm = mc != null ? mc.getResourceManager() : null;
            for (net.minecraft.client.renderer.model.ModelResourceLocation loc : ALL_LOCATIONS) {
                if (loc != null) {
                    addModelIfPresent(rm, loc.getNamespace(), loc.getPath());
                }
            }
            for (java.util.Map.Entry<net.minecraft.block.Block, IStateMapper> entry : STATE_MAPPERS.entrySet()) {
                try {
                    java.util.Map<net.minecraft.block.BlockState, net.minecraft.client.renderer.model.ModelResourceLocation> mapped = entry.getValue().putStateModelLocations(entry.getKey());
                    if (mapped != null) {
                        for (net.minecraft.client.renderer.model.ModelResourceLocation mrl : mapped.values()) {
                            if (mrl != null) addModelIfPresent(rm, mrl.getNamespace(), mrl.getPath());
                        }
                    }
                } catch (Throwable ignored) {}
            }
            // Forge already discovers registered inventory models and their overrides.
            // Only the explicit mesh, metadata and state-mapper roots above are special
            // models. A missing item is not evidence that every JSON in its namespace
            // represents a live variant.
        }

        private static IBakedModel resolveTargetModel(
            java.util.Map<ResourceLocation, IBakedModel> reg,
            IBakedModel missing,
            net.minecraft.client.renderer.model.ModelResourceLocation target
        ) {
            ResourceLocation[] candidates = new ResourceLocation[]{
                target,
                new net.minecraft.client.renderer.model.ModelResourceLocation(new ResourceLocation(target.getNamespace(), target.getPath()), "inventory"),
                new ResourceLocation(target.getNamespace(), "item/" + target.getPath()),
                new ResourceLocation(target.getNamespace(), "block/" + target.getPath()),
                new net.minecraft.client.renderer.model.ModelResourceLocation(new ResourceLocation(target.getNamespace(), target.getPath()), "")
            };
            for (ResourceLocation cand : candidates) {
                IBakedModel m = reg.get(cand);
                if (m != null && m != missing) return m;
            }
            return null;
        }

        private static IBakedModel emptyBuiltInBakedModel(final IBakedModel fallback) {
            return new IBakedModel() {
                @Override public java.util.List<net.minecraft.client.renderer.model.BakedQuad> getQuads(@javax.annotation.Nullable net.minecraft.block.BlockState state, @javax.annotation.Nullable net.minecraft.util.Direction side, java.util.Random rand) { return java.util.Collections.emptyList(); }
                @Override public boolean isAmbientOcclusion() { return false; }
                @Override public boolean isGui3d() { return false; }
                @Override public boolean isSideLit() { return false; }
                @Override public boolean isBuiltInRenderer() { return true; }
                @Override public TextureAtlasSprite getParticleTexture() { return fallback != null ? fallback.getParticleTexture() : null; }
                @Override public net.minecraft.client.renderer.model.ItemOverrideList getOverrides() { return net.minecraft.client.renderer.model.ItemOverrideList.EMPTY; }
            };
        }

        private static void applyAllMappings(java.util.Map<ResourceLocation, IBakedModel> reg, IBakedModel missing) {
            for (java.util.Map.Entry<net.minecraft.item.Item, ItemMeshDefinition> entry : MESH_DEFS.entrySet()) {
                try {
                    net.minecraft.client.renderer.model.ModelResourceLocation loc = entry.getValue().getModelLocation(new net.minecraft.item.ItemStack(entry.getKey()));
                    if (loc != null) {
                        PRIMARY_ITEM_MODELS.putIfAbsent(entry.getKey(), loc);
                    }
                } catch (Throwable ignored) {}
            }
            java.util.Set<String> seenNamespaces = new java.util.HashSet<>();
            for (java.util.Map.Entry<net.minecraft.item.Item, net.minecraft.client.renderer.model.ModelResourceLocation> entry : PRIMARY_ITEM_MODELS.entrySet()) {
                net.minecraft.item.Item item = entry.getKey();
                net.minecraft.client.renderer.model.ModelResourceLocation target = entry.getValue();
                if (item == null || item.getRegistryName() == null || target == null) continue;
                seenNamespaces.add(item.getRegistryName().getNamespace());
                net.minecraft.client.renderer.model.ModelResourceLocation key = new net.minecraft.client.renderer.model.ModelResourceLocation(item.getRegistryName(), "inventory");
                IBakedModel existing = reg.get(key);
                if (existing != null && existing != missing) continue;
                IBakedModel replacement = resolveTargetModel(reg, missing, target);
                if (replacement != null) {
                    reg.put(key, replacement);
                }
            }
            for (net.minecraft.client.renderer.model.ModelResourceLocation loc : ALL_LOCATIONS) {
                if (loc != null) seenNamespaces.add(loc.getNamespace());
            }
            IBakedModel emptyModel = emptyBuiltInBakedModel(missing);
            for (java.util.Map.Entry<net.minecraft.block.Block, IStateMapper> entry : STATE_MAPPERS.entrySet()) {
                net.minecraft.block.Block block = entry.getKey();
                if (block == null || block.getRegistryName() == null) continue;
                seenNamespaces.add(block.getRegistryName().getNamespace());
                java.util.Map<net.minecraft.block.BlockState, net.minecraft.client.renderer.model.ModelResourceLocation> mapped = null;
                try {
                    mapped = entry.getValue().putStateModelLocations(block);
                } catch (Throwable ignored) {}
                for (net.minecraft.block.BlockState st : block.getStateContainer().getValidStates()) {
                    net.minecraft.client.renderer.model.ModelResourceLocation stateLoc = net.minecraft.client.renderer.BlockModelShapes.getModelLocation(st);
                    IBakedModel existing = reg.get(stateLoc);
                    if (existing != null && existing != missing) continue;
                    net.minecraft.client.renderer.model.ModelResourceLocation target = mapped != null ? mapped.get(st) : null;
                    IBakedModel resolved = target != null ? resolveTargetModel(reg, missing, target) : null;
                    reg.put(stateLoc, resolved != null ? resolved : emptyModel);
                }
            }
            for (net.minecraft.block.Block block : net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValues()) {
                ResourceLocation bid = block.getRegistryName();
                if (bid == null || !seenNamespaces.contains(bid.getNamespace())) continue;
                for (net.minecraft.block.BlockState st : block.getStateContainer().getValidStates()) {
                    net.minecraft.block.BlockRenderType rt = st.getRenderType();
                    if (rt == net.minecraft.block.BlockRenderType.ENTITYBLOCK_ANIMATED || rt == net.minecraft.block.BlockRenderType.INVISIBLE) {
                        net.minecraft.client.renderer.model.ModelResourceLocation stateLoc = net.minecraft.client.renderer.BlockModelShapes.getModelLocation(st);
                        IBakedModel existing = reg.get(stateLoc);
                        if (existing == null || existing == missing) {
                            reg.put(stateLoc, emptyModel);
                        }
                    }
                }
            }
        }

        @net.minecraftforge.eventbus.api.SubscribeEvent
        public static void onModelBake(net.minecraftforge.client.event.ModelBakeEvent event) {
            java.util.Map<ResourceLocation, IBakedModel> reg = event.getModelRegistry();
            IBakedModel missing = event.getModelManager().getMissingModel();
            lastModelRegistry = reg;
            lastMissingModel = missing;
            applyAllMappings(reg, missing);
        }
    }

    public static boolean renderBlockToBuffer(
        net.minecraft.client.renderer.BlockRendererDispatcher dispatcher,
        net.minecraft.block.BlockState state,
        net.minecraft.util.math.BlockPos pos,
        net.minecraft.world.IBlockReader access,
        net.minecraft.client.renderer.BufferBuilder buffer
    ) {
        if (dispatcher == null || state == null || pos == null || access == null || buffer == null) return false;
        net.minecraft.world.IBlockDisplayReader displayReader = new net.minecraft.world.IBlockDisplayReader() {
            @Override public net.minecraft.tileentity.TileEntity getTileEntity(net.minecraft.util.math.BlockPos p) { return access.getTileEntity(p); }
            @Override public net.minecraft.block.BlockState getBlockState(net.minecraft.util.math.BlockPos p) { return access.getBlockState(p); }
            @Override public net.minecraft.fluid.FluidState getFluidState(net.minecraft.util.math.BlockPos p) { return access.getFluidState(p); }
            @Override public float func_230487_a_(net.minecraft.util.Direction d, boolean shade) { return 1.0F; }
            @Override public net.minecraft.world.lighting.WorldLightManager getLightManager() { return null; }
            @Override public int getBlockColor(net.minecraft.util.math.BlockPos p, net.minecraft.world.level.ColorResolver resolver) { return -1; }
        };
        return dispatcher.renderModel(state, pos, displayReader, new com.mojang.blaze3d.matrix.MatrixStack(), buffer, false, new java.util.Random(0L), net.minecraftforge.client.model.data.EmptyModelData.INSTANCE);
    }

    public static class PerspectiveMapWrapper implements net.minecraft.client.renderer.model.IBakedModel {
        @javax.annotation.Nullable private final IBakedModel wrapped;
        public PerspectiveMapWrapper(@javax.annotation.Nullable IBakedModel wrapped, Object transforms) { this.wrapped = wrapped; }
        public static ImmutableMap<TransformType, TRSRTransformation> getTransforms(IModelState state) {
            return ImmutableMap.of();
        }
        public static IBakedModel handlePerspective(
            IBakedModel model,
            Object transforms,
            TransformType cameraTransformType,
            com.mojang.blaze3d.matrix.MatrixStack matrixStack
        ) {
            return model;
        }
        @Override public IBakedModel handlePerspective(TransformType cameraTransformType, com.mojang.blaze3d.matrix.MatrixStack matrixStack) {
            return wrapped != null ? wrapped.handlePerspective(cameraTransformType, matrixStack) : this;
        }
        @Override public java.util.List<net.minecraft.client.renderer.model.BakedQuad> getQuads(@javax.annotation.Nullable net.minecraft.block.BlockState state, @javax.annotation.Nullable net.minecraft.util.Direction side, java.util.Random rand) {
            return wrapped != null ? wrapped.getQuads(state, side, rand) : java.util.Collections.emptyList();
        }
        @Override public boolean isAmbientOcclusion() { return wrapped != null && wrapped.isAmbientOcclusion(); }
        @Override public boolean isGui3d() { return wrapped != null && wrapped.isGui3d(); }
        @Override public boolean isSideLit() { return wrapped != null && wrapped.isSideLit(); }
        @Override public boolean isBuiltInRenderer() { return wrapped != null && wrapped.isBuiltInRenderer(); }
        @Override public net.minecraft.client.renderer.texture.TextureAtlasSprite getParticleTexture() { return wrapped != null ? wrapped.getParticleTexture() : null; }
        @Override public net.minecraft.client.renderer.model.ItemOverrideList getOverrides() { return wrapped != null ? wrapped.getOverrides() : net.minecraft.client.renderer.model.ItemOverrideList.EMPTY; }
        @Override public net.minecraft.client.renderer.model.ItemCameraTransforms getItemCameraTransforms() { return wrapped != null ? wrapped.getItemCameraTransforms() : net.minecraft.client.renderer.model.ItemCameraTransforms.DEFAULT; }
    }

    public static javax.vecmath.Matrix4f handlePerspectiveMatrix(
        @javax.annotation.Nullable IBakedModel model,
        TransformType cameraTransformType,
        com.mojang.blaze3d.matrix.MatrixStack matrixStack
    ) {
        if (model != null) {
            model.handlePerspective(cameraTransformType, matrixStack);
        }
        javax.vecmath.Matrix4f id = new javax.vecmath.Matrix4f();
        id.setIdentity();
        return id;
    }

    public interface ITimeValue {
        float apply(float input);
    }

    public interface IJoint {}

    public interface IJointClip {
        TRSRTransformation apply(float progress);
    }

    public interface IClip {
        default IJointClip apply(IJoint joint) { return progress -> TRSRTransformation.identity(); }
    }

    public interface ItemMeshDefinition {
        net.minecraft.client.renderer.model.ModelResourceLocation getModelLocation(net.minecraft.item.ItemStack stack);
    }

    public interface IAnimationStateMachine {
        void transition(String newState);
        String currentState();
        boolean shouldHandleSpecialEvents(float value);
        default org.apache.commons.lang3.tuple.Pair<IModelState, Iterable<Event>> apply(float time) {
            return org.apache.commons.lang3.tuple.Pair.of(TRSRTransformation.identity(), Collections.emptyList());
        }
    }

    public static final class Event {}

    public static final class VariableValue implements ITimeValue {
        private float value;
        public VariableValue(float value) { this.value = value; }
        public void setValue(float value) { this.value = value; }
        @Override public float apply(float input) { return value; }
    }

    public static final class Animation {
        private Animation() {}
        public static float getPartialTickTime() {
            return net.minecraft.client.Minecraft.getInstance().getRenderPartialTicks();
        }
        public static float getWorldTime(net.minecraft.world.World world, float tickProgress) {
            return world != null ? ((world.getGameTime() + tickProgress) / 20.0F) : 0.0F;
        }
    }

    public static abstract class FastTESR<T extends net.minecraft.tileentity.TileEntity> extends net.minecraft.client.renderer.tileentity.TileEntityRenderer<T> {
        protected final net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher renderDispatcher;
        public FastTESR() {
            this(net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance);
        }
        public FastTESR(net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher rendererDispatcherIn) {
            super(rendererDispatcherIn != null ? rendererDispatcherIn : net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance);
            this.renderDispatcher = rendererDispatcherIn != null ? rendererDispatcherIn : net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance;
        }
        @javax.annotation.Nullable
        protected net.minecraft.world.World getWorld() {
            return Minecraft.getInstance().world;
        }
        public abstract void renderTileEntityFast(T te, double x, double y, double z, float partialTicks, int destroyStage, float alpha, net.minecraft.client.renderer.BufferBuilder buffer);
        @Override
        public void render(T te, float partialTicks, com.mojang.blaze3d.matrix.MatrixStack matrixStackIn, net.minecraft.client.renderer.IRenderTypeBuffer bufferIn, int combinedLightIn, int combinedOverlayIn) {
            net.minecraft.client.renderer.BufferBuilder buffer = net.minecraft.client.renderer.Tessellator.getInstance().getBuffer();
            renderTileEntityFast(te, 0.0D, 0.0D, 0.0D, partialTicks, -1, 1.0F, buffer);
        }
    }

    public static Function<ResourceLocation, TextureAtlasSprite> defaultTextureGetter() {
        return rl -> Minecraft.getInstance().getAtlasSpriteGetter(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE).apply(rl);
    }

    public static void renderBlockModel(
        Object bmrObj,
        net.minecraft.world.IBlockReader access,
        IBakedModel model,
        net.minecraft.block.BlockState state,
        net.minecraft.util.math.BlockPos pos,
        net.minecraft.client.renderer.BufferBuilder buffer,
        boolean checkSides
    ) {
        net.minecraft.client.renderer.BlockModelRenderer bmr = bmrObj instanceof net.minecraft.client.renderer.BlockModelRenderer
            ? (net.minecraft.client.renderer.BlockModelRenderer) bmrObj
            : net.minecraft.client.Minecraft.getInstance().getBlockRendererDispatcher().getBlockModelRenderer();
        if (bmr == null || access == null || model == null || state == null || pos == null || buffer == null) return;
        net.minecraft.world.IBlockDisplayReader displayReader = access instanceof net.minecraft.world.IBlockDisplayReader
            ? (net.minecraft.world.IBlockDisplayReader) access
            : new net.minecraft.world.IBlockDisplayReader() {
                @Override public net.minecraft.tileentity.TileEntity getTileEntity(net.minecraft.util.math.BlockPos p) { return access.getTileEntity(p); }
                @Override public net.minecraft.block.BlockState getBlockState(net.minecraft.util.math.BlockPos p) { return access.getBlockState(p); }
                @Override public net.minecraft.fluid.FluidState getFluidState(net.minecraft.util.math.BlockPos p) { return access.getFluidState(p); }
                @Override public float func_230487_a_(net.minecraft.util.Direction d, boolean shade) { return 1.0F; }
                @Override public net.minecraft.world.lighting.WorldLightManager getLightManager() { return null; }
                @Override public int getBlockColor(net.minecraft.util.math.BlockPos p, net.minecraft.world.level.ColorResolver resolver) { return -1; }
            };
        bmr.renderModel(displayReader, model, state, pos, new com.mojang.blaze3d.matrix.MatrixStack(), buffer, checkSides, new java.util.Random(0L), 0L, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
    }

    private static final java.util.Map<Class<?>, net.minecraft.client.renderer.tileentity.TileEntityRenderer<?>> TESR_BY_CLASS =
        new java.util.concurrent.ConcurrentHashMap<>();

    public static <T extends net.minecraft.tileentity.TileEntity> void bindTileEntitySpecialRenderer(
        Class<T> cls,
        net.minecraft.client.renderer.tileentity.TileEntityRenderer<? super T> renderer
    ) {
        if (cls != null && renderer != null) {
            TESR_BY_CLASS.put(cls, renderer);
        }
    }

    @javax.annotation.Nullable
    public static net.minecraft.client.renderer.tileentity.TileEntityRenderer<?> getTileEntityRenderer(
        @javax.annotation.Nullable Class<? extends net.minecraft.tileentity.TileEntity> cls
    ) {
        return cls != null ? TESR_BY_CLASS.get(cls) : null;
    }

    @javax.annotation.Nullable
    public static <T extends net.minecraft.tileentity.TileEntity> net.minecraft.client.renderer.tileentity.TileEntityRenderer<T> getTileEntityRenderer(
        @javax.annotation.Nullable T te
    ) {
        return te != null ? net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance.getRenderer(te) : null;
    }

    public static void renderModelBrightness(
        IBakedModel model,
        net.minecraft.block.BlockState state,
        float brightness
    ) {
        if (model == null || state == null) return;
        net.minecraft.client.Minecraft.getInstance().getBlockRendererDispatcher().getBlockModelRenderer().renderModelBrightnessColor(
            new com.mojang.blaze3d.matrix.MatrixStack().getLast(),
            net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource().getBuffer(net.minecraft.client.renderer.RenderType.getCutoutMipped()),
            state, model, brightness, brightness, brightness, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY
        );
    }

    public interface IStateMapper {
        java.util.Map<net.minecraft.block.BlockState, net.minecraft.client.renderer.model.ModelResourceLocation> putStateModelLocations(net.minecraft.block.Block blockIn);
    }

    public static abstract class StateMapperBase implements IStateMapper {
        protected final java.util.Map<net.minecraft.block.BlockState, net.minecraft.client.renderer.model.ModelResourceLocation> mapStateModelLocations = new java.util.LinkedHashMap<>();
        protected abstract net.minecraft.client.renderer.model.ModelResourceLocation getModelResourceLocation(net.minecraft.block.BlockState state);
        @Override
        public java.util.Map<net.minecraft.block.BlockState, net.minecraft.client.renderer.model.ModelResourceLocation> putStateModelLocations(net.minecraft.block.Block blockIn) {
            return mapStateModelLocations;
        }
    }

    public static class StateMap implements IStateMapper {
        @Override
        public java.util.Map<net.minecraft.block.BlockState, net.minecraft.client.renderer.model.ModelResourceLocation> putStateModelLocations(net.minecraft.block.Block blockIn) {
            return Collections.emptyMap();
        }
        public static class Builder {
            public Builder withName(net.minecraft.state.Property<?> name) { return this; }
            public Builder withSuffix(String suffix) { return this; }
            public Builder ignore(net.minecraft.state.Property<?>... ignores) { return this; }
            public IStateMapper build() { return block -> Collections.emptyMap(); }
        }
    }

    public static void setCustomStateMapper(net.minecraft.block.Block block, IStateMapper mapper) {
        if (block == null || mapper == null) return;
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(
            net.minecraftforge.api.distmarker.Dist.CLIENT,
            () -> () -> ClientModelSubscriber.registerStateMapper(block, mapper)
        );
    }

    public static IBakedModel handleItemState(
        net.minecraft.client.renderer.model.ItemOverrideList overrides,
        IBakedModel originalModel,
        net.minecraft.item.ItemStack stack,
        @javax.annotation.Nullable net.minecraft.world.World world,
        @javax.annotation.Nullable net.minecraft.entity.LivingEntity entity
    ) {
        if (overrides == null) return originalModel;
        net.minecraft.client.world.ClientWorld cw = world instanceof net.minecraft.client.world.ClientWorld
            ? (net.minecraft.client.world.ClientWorld) world
            : null;
        return overrides.getOverrideModel(originalModel, stack, cw, entity);
    }

    public static int[][] generateMipmapData(int level, int width, int[][] data) {
        if (data == null || data.length == 0) {
            return new int[Math.max(1, level + 1)][0];
        }
        int levels = Math.max(0, level);
        int[][] out = new int[levels + 1][];
        out[0] = data[0];
        for (int l = 1; l <= levels; l++) {
            int[] prev = out[l - 1];
            if (prev == null || prev.length < 4) {
                out[l] = prev != null ? prev : new int[0];
                continue;
            }
            int prevW = Math.max(1, width >> (l - 1));
            int prevH = Math.max(1, prev.length / prevW);
            int curW = Math.max(1, prevW >> 1);
            int curH = Math.max(1, prevH >> 1);
            int[] next = new int[curW * curH];
            for (int y = 0; y < curH; y++) {
                for (int x = 0; x < curW; x++) {
                    int idx = (y * 2) * prevW + (x * 2);
                    next[y * curW + x] = idx < prev.length ? prev[idx] : 0;
                }
            }
            out[l] = next;
        }
        return out;
    }

    public static class SimpleModelFontRenderer {
        private TextureAtlasSprite sprite;

        public SimpleModelFontRenderer(
            net.minecraft.client.GameSettings settings,
            ResourceLocation font,
            net.minecraft.client.renderer.texture.TextureManager manager,
            boolean isUnicode,
            Object matrix,
            net.minecraft.client.renderer.vertex.VertexFormat format
        ) {}

        public void setSprite(TextureAtlasSprite sprite) {
            this.sprite = sprite;
        }

        protected float renderDefaultChar(int ch, boolean italic) {
            return 4.0F;
        }

        protected float renderUnicodeChar(char ch, boolean italic) {
            return 4.0F;
        }

        public int getStringWidth(String text) {
            return text == null ? 0 : text.length() * 6;
        }

        public int drawString(String text, float x, float y, int color) {
            return 0;
        }

        public int drawString(com.mojang.blaze3d.matrix.MatrixStack stack, String text, float x, float y, int color) {
            return 0;
        }

        public int drawStringWithShadow(String text, float x, float y, int color) {
            return 0;
        }

        public int drawStringWithShadow(com.mojang.blaze3d.matrix.MatrixStack stack, String text, float x, float y, int color) {
            return 0;
        }

        public com.google.common.collect.ImmutableList<net.minecraft.client.renderer.model.BakedQuad> build() {
            return com.google.common.collect.ImmutableList.of();
        }
    }

    public static class ItemLayerModel implements IModel {
        private final com.google.common.collect.ImmutableList<ResourceLocation> textures;
        private final net.minecraft.client.renderer.model.ItemOverrideList overrides;
        public ItemLayerModel(com.google.common.collect.ImmutableList<ResourceLocation> textures) {
            this(textures, net.minecraft.client.renderer.model.ItemOverrideList.EMPTY);
        }
        public ItemLayerModel(com.google.common.collect.ImmutableList<ResourceLocation> textures, net.minecraft.client.renderer.model.ItemOverrideList overrides) {
            this.textures = textures;
            this.overrides = overrides;
        }
        @Override
        public IBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter) {
            net.minecraft.client.renderer.texture.TextureAtlasSprite sprite =
                bakedTextureGetter != null && textures != null && !textures.isEmpty()
                    ? bakedTextureGetter.apply(textures.get(0))
                    : null;
            java.util.Map<net.minecraft.util.Direction, java.util.List<net.minecraft.client.renderer.model.BakedQuad>> faceQuads =
                new java.util.EnumMap<>(net.minecraft.util.Direction.class);
            for (net.minecraft.util.Direction d : net.minecraft.util.Direction.values()) {
                faceQuads.put(d, java.util.Collections.emptyList());
            }
            return new net.minecraft.client.renderer.model.SimpleBakedModel(
                java.util.Collections.emptyList(),
                faceQuads,
                false,
                false,
                false,
                sprite,
                net.minecraft.client.renderer.model.ItemCameraTransforms.DEFAULT,
                overrides
            );
        }
    }

    public static class ModelDynBucket implements IModel {
        public static final ModelDynBucket MODEL = new ModelDynBucket();
        private final ResourceLocation baseLocation;
        private final ResourceLocation liquidLocation;
        private final ResourceLocation coverLocation;
        public ModelDynBucket() {
            this(null, null, null, null, false);
        }
        public ModelDynBucket(
            @javax.annotation.Nullable ResourceLocation baseLocation,
            @javax.annotation.Nullable ResourceLocation liquidLocation,
            @javax.annotation.Nullable ResourceLocation coverLocation,
            @javax.annotation.Nullable net.minecraft.fluid.Fluid fluid,
            boolean flipGas
        ) {
            this.baseLocation = baseLocation;
            this.liquidLocation = liquidLocation;
            this.coverLocation = coverLocation;
        }
        @Override
        public Collection<ResourceLocation> getTextures() {
            java.util.List<ResourceLocation> list = new java.util.ArrayList<>();
            if (baseLocation != null) list.add(baseLocation);
            if (liquidLocation != null) list.add(liquidLocation);
            if (coverLocation != null) list.add(coverLocation);
            return list;
        }
        @Override
        public IBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> bakedTextureGetter) {
            java.util.List<ResourceLocation> tex = new java.util.ArrayList<>(getTextures());
            return new ItemLayerModel(com.google.common.collect.ImmutableList.copyOf(tex)).bake(state, format, bakedTextureGetter);
        }
    }

    public static int getUvOffsetById(VertexFormat format, int id) {
        if (format == null) return 0;
        int off = 0;
        int seen = 0;
        for (net.minecraft.client.renderer.vertex.VertexFormatElement e : format.getElements()) {
            if (e.getUsage() == net.minecraft.client.renderer.vertex.VertexFormatElement.Usage.UV) {
                if (seen == id) return off;
                seen++;
            }
            off += e.getSize();
        }
        return 0;
    }

    public static void putBakedQuad(com.mojang.blaze3d.vertex.IVertexBuilder builder, net.minecraft.client.renderer.model.BakedQuad quad) {
        if (builder != null && quad != null) {
            builder.addVertexData(new com.mojang.blaze3d.matrix.MatrixStack().getLast(), quad, 1.0F, 1.0F, 1.0F, 1.0F, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
        }
    }

    public static void putBakedQuad(com.mojang.blaze3d.vertex.IVertexBuilder builder, int[] rawData) {}

    public static void renderQuadColor(com.mojang.blaze3d.vertex.IVertexBuilder builder, net.minecraft.client.renderer.model.BakedQuad quad, int color) {
        if (builder == null || quad == null) return;
        float a = ((color >>> 24) & 0xFF) / 255.0F;
        float r = ((color >>> 16) & 0xFF) / 255.0F;
        float g = ((color >>> 8) & 0xFF) / 255.0F;
        float b = (color & 0xFF) / 255.0F;
        builder.addVertexData(new com.mojang.blaze3d.matrix.MatrixStack().getLast(), quad, r, g, b, a, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
    }

    private static final java.util.Map<net.minecraft.client.renderer.BufferBuilder, java.nio.ByteBuffer> LAST_RESET_BUFFERS =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<net.minecraft.client.renderer.BufferBuilder, java.nio.ByteBuffer>());

    private static java.nio.ByteBuffer snapshotBufferBytes(net.minecraft.client.renderer.BufferBuilder builder) {
        if (builder == null || builder.byteBuffer == null) {
            return net.minecraft.client.renderer.GLAllocation.createDirectByteBuffer(0);
        }
        int start = Math.max(0, builder.uploadedBytes);
        int end = builder.isDrawing() ? builder.nextElementBytes : builder.renderedBytes;
        int cap = builder.byteBuffer.capacity();
        if (end > cap) end = cap;
        if (end <= start) {
            return net.minecraft.client.renderer.GLAllocation.createDirectByteBuffer(0);
        }
        java.nio.ByteBuffer dup = builder.byteBuffer.duplicate();
        dup.position(start);
        dup.limit(end);
        java.nio.ByteBuffer copy = net.minecraft.client.renderer.GLAllocation.createDirectByteBuffer(end - start);
        copy.put(dup);
        copy.flip();
        return copy;
    }

    public static void resetBuffer(@javax.annotation.Nullable net.minecraft.client.renderer.BufferBuilder builder) {
        if (builder == null) return;
        LAST_RESET_BUFFERS.put(builder, snapshotBufferBytes(builder));
        builder.discard();
    }

    public static java.nio.ByteBuffer getByteBuffer(net.minecraft.client.renderer.BufferBuilder builder) {
        if (builder == null) {
            return net.minecraft.client.renderer.GLAllocation.createDirectByteBuffer(0);
        }
        if (builder.isDrawing() || builder.renderedBytes > builder.uploadedBytes) {
            LAST_RESET_BUFFERS.remove(builder);
            return snapshotBufferBytes(builder);
        }
        java.nio.ByteBuffer cached = LAST_RESET_BUFFERS.remove(builder);
        if (cached != null) {
            java.nio.ByteBuffer dup = cached.duplicate();
            dup.order(java.nio.ByteOrder.nativeOrder());
            return dup;
        }
        return net.minecraft.client.renderer.GLAllocation.createDirectByteBuffer(0);
    }

    public static int getDrawMode(net.minecraft.client.renderer.BufferBuilder builder) {
        if (builder == null) return org.lwjgl.opengl.GL11.GL_QUADS;
        if (!builder.isDrawing() && builder.drawStates != null && !builder.drawStates.isEmpty()) {
            int idx = builder.drawStateIndex < builder.drawStates.size() ? builder.drawStateIndex : builder.drawStates.size() - 1;
            if (idx >= 0) {
                return builder.drawStates.get(idx).getDrawMode();
            }
        }
        return builder.drawMode;
    }

    public static int getVertexCount(net.minecraft.client.renderer.BufferBuilder builder) {
        if (builder == null) return 0;
        if (builder.isDrawing()) {
            return builder.vertexCount;
        }
        if (builder.drawStates != null && !builder.drawStates.isEmpty()) {
            int idx = builder.drawStateIndex < builder.drawStates.size() ? builder.drawStateIndex : builder.drawStates.size() - 1;
            if (idx >= 0) {
                return builder.drawStates.get(idx).getVertexCount();
            }
        }
        return builder.vertexCount;
    }

    public static net.minecraft.client.renderer.RenderType parseRenderLayer(String raw) {
        if (raw == null) return net.minecraft.client.renderer.RenderType.getSolid();
        switch (raw.toLowerCase(java.util.Locale.ROOT)) {
            case "cutout_mipped": return net.minecraft.client.renderer.RenderType.getCutoutMipped();
            case "cutout": return net.minecraft.client.renderer.RenderType.getCutout();
            case "translucent": return net.minecraft.client.renderer.RenderType.getTranslucent();
            default: return net.minecraft.client.renderer.RenderType.getSolid();
        }
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static boolean isBlocksTextureAtlas(@javax.annotation.Nullable Object texture) {
        return texture instanceof net.minecraft.client.renderer.texture.AtlasTexture &&
            net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE.equals(
                ((net.minecraft.client.renderer.texture.AtlasTexture) texture).getTextureLocation()
            );
    }

    public static int[][] getFrameTextureData(TextureAtlasSprite sprite, int frame) {
        if (sprite == null) return new int[][]{new int[0]};
        if (sprite instanceof LegacyTextureAtlasSprite.PreStitchAtlasSprite) {
            return ((LegacyTextureAtlasSprite.PreStitchAtlasSprite) sprite).getFrameTextureData(frame);
        }
        int w = Math.max(1, sprite.getWidth());
        int h = Math.max(1, sprite.getHeight());
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                pixels[y * w + x] = sprite.getPixelRGBA(frame, x, y);
            }
        }
        return new int[][]{pixels};
    }

    public static void uploadTextureMipmap(int[][] data, int width, int height, int xOffset, int yOffset, boolean blur, boolean clamp) {}

    public static void setTextureEntry(net.minecraft.client.renderer.texture.AtlasTexture atlas, TextureAtlasSprite sprite) {}

    @javax.annotation.Nullable
    public static ResourceLocation normalizeSpriteLocation(@javax.annotation.Nullable ResourceLocation rl) {
        if (rl == null) return null;
        String p = rl.getPath();
        if (p.startsWith("blocks/")) return new ResourceLocation(rl.getNamespace(), "block/" + p.substring("blocks/".length()));
        if (p.startsWith("items/")) return new ResourceLocation(rl.getNamespace(), "item/" + p.substring("items/".length()));
        return rl;
    }

    public static TextureAtlasSprite registerSprite(net.minecraft.client.renderer.texture.AtlasTexture atlas, ResourceLocation location) {
        ResourceLocation norm = normalizeSpriteLocation(location);
        if (norm != null) {
            ResourceLocation atlasLoc = atlas != null ? atlas.getTextureLocation() : net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE;
            ClientModelSubscriber.PENDING_SPRITES.computeIfAbsent(atlasLoc, k -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(norm);
        }
        return atlas != null && norm != null ? atlas.getSprite(norm) : null;
    }

${spriteOwner?.let(::forge1165SpritePack).orEmpty()}
    public static class LegacyTextureAtlasSprite extends TextureAtlasSprite {
${if (spriteOwner == null) "" else "        public net.minecraft.client.resources.data.AnimationMetadataSection modporterAnimation() { return null; }"}
        protected int width = 16;
        protected int height = 16;
        protected int originX = 0;
        protected int originY = 0;
        protected int mipmapLevels = 0;
        protected float minU = 0.0F;
        protected float maxU = 1.0F;
        protected float minV = 0.0F;
        protected float maxV = 1.0F;
        protected final java.util.List<int[][]> framesTextureData = new java.util.ArrayList<>();
        protected int[][] interpolatedFrameData;

        private static TextureAtlasSprite dummyAtlasSprite() {
            try {
                return Minecraft.getInstance().getAtlasSpriteGetter(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE).apply(net.minecraft.client.renderer.texture.MissingTextureSprite.getLocation());
            } catch (RuntimeException ignored) {
                return null;
            }
        }

        protected LegacyTextureAtlasSprite(@javax.annotation.Nullable net.minecraft.client.renderer.texture.AtlasTexture atlas, ResourceLocation rl) {
            super(
                atlas,
                new TextureAtlasSprite.Info(rl, 16, 16, net.minecraft.client.resources.data.AnimationMetadataSection.EMPTY),
                0, 16, 16, 0, 0,
                new net.minecraft.client.renderer.texture.NativeImage(16, 16, false)
            );
        }

        private LegacyTextureAtlasSprite(ResourceLocation rl) {
            this(
                (net.minecraft.client.renderer.texture.AtlasTexture) Minecraft.getInstance().getTextureManager().getTexture(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE),
                rl
            );
        }

        private static final class PreStitchAtlasSprite extends LegacyTextureAtlasSprite {
            @javax.annotation.Nullable
            private final net.minecraft.client.renderer.texture.AtlasTexture ownerAtlas;
            private final ResourceLocation atlasLocation;
            private final ResourceLocation spriteLocation;
            private volatile TextureAtlasSprite cachedLive;
            private final boolean hasAnim;
            private final int preFrameCount;

            PreStitchAtlasSprite(@javax.annotation.Nullable net.minecraft.client.renderer.texture.AtlasTexture atlas, ResourceLocation loc) {
                super(atlas, loc);
                this.ownerAtlas = atlas;
                this.atlasLocation = atlas != null && atlas.getTextureLocation() != null
                    ? atlas.getTextureLocation()
                    : net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE;
                this.spriteLocation = loc;
                boolean parsedHasAnim = false;
                int parsedFramesCount = 1;
                Minecraft mc = Minecraft.getInstance();
                IResourceManager rm = mc != null ? mc.getResourceManager() : null;
                if (rm != null) {
                    ResourceLocation texLoc = new ResourceLocation(loc.getNamespace(), "textures/" + loc.getPath() + ".png");
                    if (rm.hasResource(texLoc)) {
                        try (net.minecraft.resources.IResource res = rm.getResource(texLoc);
                             net.minecraft.client.renderer.texture.NativeImage img = net.minecraft.client.renderer.texture.NativeImage.read(res.getInputStream())) {
                            net.minecraft.client.resources.data.AnimationMetadataSection anim =
                                res.getMetadata(net.minecraft.client.resources.data.AnimationMetadataSection.SERIALIZER);
                            int imgW = Math.max(1, img.getWidth());
                            int imgH = Math.max(1, img.getHeight());
                            int fw;
                            int fh;
                            if (anim != null) {
                                com.mojang.datafixers.util.Pair<Integer, Integer> size = anim.getSpriteSize(imgW, imgH);
                                fw = Math.max(1, size.getFirst());
                                fh = Math.max(1, size.getSecond());
                                parsedHasAnim = true;
                            } else {
                                fw = imgW;
                                fh = imgH;
                            }
                            this.width = fw;
                            this.height = fh;
                            int cols = Math.max(1, imgW / fw);
                            int rows = Math.max(1, imgH / fh);
                            int total = Math.max(1, cols * rows);
                            java.util.List<int[][]> parsedFrames = new java.util.ArrayList<>(total);
                            for (int idx = 0; idx < total; idx++) {
                                int fx = (idx % cols) * fw;
                                int fy = (idx / cols) * fh;
                                int[] px = new int[fw * fh];
                                for (int y = 0; y < fh; y++) {
                                    for (int x = 0; x < fw; x++) {
                                        px[y * fw + x] = img.getPixelRGBA(fx + x, fy + y);
                                    }
                                }
                                parsedFrames.add(new int[][]{ px });
                            }
                            this.setFramesTextureData(parsedFrames);
                            parsedFramesCount = total;
                        } catch (java.io.IOException ex) {
                            org.apache.logging.log4j.LogManager.getLogger().warn("Failed to pre-read sprite {}", texLoc, ex);
                        }
                    }
                }
                this.hasAnim = parsedHasAnim;
                this.preFrameCount = parsedFramesCount;
            }

            @javax.annotation.Nullable
            private net.minecraft.client.renderer.texture.AtlasTexture targetAtlas() {
                if (this.ownerAtlas != null && this.ownerAtlas.mapUploadedSprites != null && !this.ownerAtlas.mapUploadedSprites.isEmpty()) {
                    return this.ownerAtlas;
                }
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.getTextureManager() != null && this.atlasLocation != null) {
                    net.minecraft.client.renderer.texture.Texture tex = mc.getTextureManager().getTexture(this.atlasLocation);
                    if (tex instanceof net.minecraft.client.renderer.texture.AtlasTexture) {
                        net.minecraft.client.renderer.texture.AtlasTexture at = (net.minecraft.client.renderer.texture.AtlasTexture) tex;
                        if (at.mapUploadedSprites != null && !at.mapUploadedSprites.isEmpty()) {
                            return at;
                        }
                    }
                }
                return null;
            }

            @javax.annotation.Nullable
            private TextureAtlasSprite liveSprite() {
                if (this.cachedLive != null) return this.cachedLive;
                net.minecraft.client.renderer.texture.AtlasTexture at = targetAtlas();
                if (at != null) {
                    TextureAtlasSprite s = at.mapUploadedSprites.get(this.spriteLocation);
                    if (s == null) s = at.getSprite(this.spriteLocation);
                    if (s != null) {
                        this.cachedLive = s;
                        return s;
                    }
                }
                return null;
            }

            @Override
            public int[][] getFrameTextureData(int frame) {
                if (frame >= 0 && frame < framesTextureData.size()) {
                    return framesTextureData.get(frame);
                }
                TextureAtlasSprite live = liveSprite();
                if (live != null && live != this) {
                    return ModporterLegacyModels.getFrameTextureData(live, frame);
                }
                return new int[][]{ new int[Math.max(1, this.width) * Math.max(1, this.height)] };
            }

            @Override
            public int getPixelRGBA(int frame, int x, int y) {
                TextureAtlasSprite live = liveSprite();
                if (live != null && live != this) {
                    return live.getPixelRGBA(frame, x, y);
                }
                if (frame < 0 || frame >= framesTextureData.size()) return 0;
                int[][] mip = framesTextureData.get(frame);
                if (mip == null || mip.length == 0 || mip[0] == null) return 0;
                int w = Math.max(1, this.width);
                int h = Math.max(1, this.height);
                if (x < 0 || y < 0 || x >= w || y >= h) return 0;
                int idx = y * w + x;
                return idx < mip[0].length ? mip[0][idx] : 0;
            }

            @Override
            public boolean hasAnimationMetadata() {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.hasAnimationMetadata() : this.hasAnim;
            }

            @Override
            public int getFrameCount() {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getFrameCount() : this.preFrameCount;
            }

            @Override
            public int getWidth() {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getWidth() : super.getWidth();
            }

            @Override
            public int getHeight() {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getHeight() : super.getHeight();
            }

            @Override
            public float getMinU() {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getMinU() : super.getMinU();
            }

            @Override
            public float getMaxU() {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getMaxU() : super.getMaxU();
            }

            @Override
            public float getMinV() {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getMinV() : super.getMinV();
            }

            @Override
            public float getMaxV() {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getMaxV() : super.getMaxV();
            }

            @Override
            public float getInterpolatedU(double u) {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getInterpolatedU(u) : super.getInterpolatedU(u);
            }

            @Override
            public float getInterpolatedV(double v) {
                TextureAtlasSprite live = liveSprite();
                return live != null ? live.getInterpolatedV(v) : super.getInterpolatedV(v);
            }

            @Override
            public net.minecraft.client.renderer.texture.AtlasTexture getAtlasTexture() {
                TextureAtlasSprite live = liveSprite();
                if (live != null && live.getAtlasTexture() != null) return live.getAtlasTexture();
                net.minecraft.client.renderer.texture.AtlasTexture at = targetAtlas();
                return at != null ? at : super.getAtlasTexture();
            }
        }

        protected LegacyTextureAtlasSprite(String spriteName) {
            this(ResourceLocation.tryCreate(spriteName) != null ? ResourceLocation.tryCreate(spriteName) : new ResourceLocation("minecraft", "missingno"));
        }

        public void clearFramesTextureData() { framesTextureData.clear(); }
        public void setFramesTextureData(java.util.List<int[][]> data) {
            framesTextureData.clear();
            if (data != null) framesTextureData.addAll(data);
        }
        public int[][] getFrameTextureData(int frame) {
            return frame >= 0 && frame < framesTextureData.size() ? framesTextureData.get(frame) : ModporterLegacyModels.getFrameTextureData(this, frame);
        }
        public void generateMipmaps(int level) {}
        public Collection<ResourceLocation> getDependencies() { return Collections.emptyList(); }
        public boolean hasCustomLoader(IResourceManager manager, ResourceLocation location) { return false; }
        public boolean load(IResourceManager manager, ResourceLocation location, Function<ResourceLocation, TextureAtlasSprite> textureGetter) { return true; }
        public void loadSpriteFrames(net.minecraft.resources.IResource resource, int mipmapLevels) throws java.io.IOException {}
        public void loadSprite(net.minecraft.client.renderer.texture.PngSizeInfo sizeInfo, boolean hasAnimationMeta) throws java.io.IOException {}
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public float getMinU() { return minU; }
        @Override public float getMaxU() { return maxU; }
        @Override public float getMinV() { return minV; }
        @Override public float getMaxV() { return maxV; }
    }

    public static class LegacyDynamicTexture extends net.minecraft.client.renderer.texture.DynamicTexture {
        private final int[] legacyPixels;
        public LegacyDynamicTexture(int width, int height) {
            super(width, height, true);
            this.legacyPixels = new int[width * height];
        }
        public int[] getLegacyPixels() { return legacyPixels; }
        @Override
        public void updateDynamicTexture() {
            net.minecraft.client.renderer.texture.NativeImage img = super.getTextureData();
            if (img != null) {
                int w = img.getWidth();
                int h = img.getHeight();
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int idx = y * w + x;
                        if (idx < legacyPixels.length) img.setPixelRGBA(x, y, legacyPixels[idx]);
                    }
                }
            }
            super.updateDynamicTexture();
        }
    }

    public static final class Clips {
        private Clips() {}
    }

    public interface IMetadataSection {}

    public abstract static class BaseMetadataSectionSerializer<T> implements net.minecraft.resources.data.IMetadataSectionSerializer<T>, com.google.gson.JsonDeserializer<T> {
        @Override
        public T deserialize(com.google.gson.JsonObject json) {
            return this.deserialize((com.google.gson.JsonElement) json, Object.class, null);
        }
    }

    public static class MetadataSerializer {
        private final java.util.Map<String, net.minecraft.resources.data.IMetadataSectionSerializer<?>> serializers =
            new java.util.concurrent.ConcurrentHashMap<>();

        public <T> void registerMetadataSectionType(Object serializer, Class<T> clazz) {
            if (serializer instanceof net.minecraft.resources.data.IMetadataSectionSerializer<?>) {
                net.minecraft.resources.data.IMetadataSectionSerializer<?> s = (net.minecraft.resources.data.IMetadataSectionSerializer<?>) serializer;
                serializers.put(s.getSectionName(), s);
            }
        }

        @javax.annotation.Nullable
        public <T> T parseMetadataSection(String sectionName, com.google.gson.JsonObject json) {
            return null;
        }
    }

    public static final MetadataSerializer METADATA_SERIALIZER = new MetadataSerializer();

    @javax.annotation.Nullable
    @SuppressWarnings("unchecked")
    public static <T> T getMetadataSection(@javax.annotation.Nullable net.minecraft.resources.IResource resource, String sectionName) {
        if (resource == null || sectionName == null) return null;
        net.minecraft.resources.data.IMetadataSectionSerializer<?> ser = METADATA_SERIALIZER.serializers.get(sectionName);
        return ser != null ? resource.getMetadata((net.minecraft.resources.data.IMetadataSectionSerializer<T>) ser) : null;
    }

    public interface ILegacyParticleFactory {
        @javax.annotation.Nullable
        net.minecraft.client.particle.Particle createParticle(
            int particleID, net.minecraft.world.World worldIn,
            double xCoordIn, double yCoordIn, double zCoordIn,
            double xSpeedIn, double ySpeedIn, double zSpeedIn,
            int... args
        );
    }

    @javax.annotation.Nullable
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static net.minecraft.client.particle.Particle createLegacyParticle(
        @javax.annotation.Nullable net.minecraft.client.particle.IParticleFactory factory,
        @javax.annotation.Nullable Object particleID, @javax.annotation.Nullable net.minecraft.world.World worldIn,
        double x, double y, double z, double xs, double ys, double zs, int... args
    ) {
        if (factory == null) return null;
        if (factory instanceof ILegacyParticleFactory) {
            int idNum = particleID instanceof Number ? ((Number) particleID).intValue() : 0;
            return ((ILegacyParticleFactory) factory).createParticle(idNum, worldIn, x, y, z, xs, ys, zs, args);
        }
        if (worldIn instanceof net.minecraft.client.world.ClientWorld) {
            net.minecraft.particles.IParticleData pData = particleID instanceof net.minecraft.particles.IParticleData
                ? (net.minecraft.particles.IParticleData) particleID
                : net.minecraft.particles.ParticleTypes.SMOKE;
            if (factory instanceof net.minecraft.client.particle.RedstoneParticle.Factory &&
                !(pData instanceof net.minecraft.particles.RedstoneParticleData)) {
                pData = net.minecraft.particles.RedstoneParticleData.REDSTONE_DUST;
            } else if (factory instanceof net.minecraft.client.particle.BreakingParticle.Factory &&
                !(pData instanceof net.minecraft.particles.ItemParticleData)) {
                pData = new net.minecraft.particles.ItemParticleData(
                    net.minecraft.particles.ParticleTypes.ITEM,
                    new net.minecraft.item.ItemStack(net.minecraft.item.Items.STONE)
                );
            } else if ((factory instanceof net.minecraft.client.particle.DiggingParticle.Factory ||
                factory instanceof net.minecraft.client.particle.FallingDustParticle.Factory) &&
                !(pData instanceof net.minecraft.particles.BlockParticleData)) {
                pData = new net.minecraft.particles.BlockParticleData(
                    factory instanceof net.minecraft.client.particle.FallingDustParticle.Factory
                        ? net.minecraft.particles.ParticleTypes.FALLING_DUST
                        : net.minecraft.particles.ParticleTypes.BLOCK,
                    net.minecraft.block.Blocks.STONE.getDefaultState()
                );
            }
            return factory.makeParticle(pData, (net.minecraft.client.world.ClientWorld) worldIn, x, y, z, xs, ys, zs);
        }
        return null;
    }

    public static void preDrawVertexElement(
        @javax.annotation.Nullable net.minecraft.client.renderer.vertex.VertexFormat format,
        int elementIndex, int stride, @javax.annotation.Nullable java.nio.ByteBuffer buffer
    ) {
        if (format == null || buffer == null || elementIndex < 0 || elementIndex >= format.getElements().size()) return;
        format.getElements().get(elementIndex).setupBufferState(
            org.lwjgl.system.MemoryUtil.memAddress(buffer) + format.getOffset(elementIndex),
            stride
        );
    }

    public interface IImageBuffer {
        @javax.annotation.Nullable
        java.awt.image.BufferedImage parseUserSkin(java.awt.image.BufferedImage image);
        void skinAvailable();
    }

    public static class ThreadDownloadImageData extends net.minecraft.client.renderer.texture.Texture {
        private net.minecraft.client.renderer.texture.DynamicTexture backing;
        private final IImageBuffer imageBuffer;

        public ThreadDownloadImageData(@javax.annotation.Nullable java.io.File cacheFileIn, @javax.annotation.Nullable String imageUrlIn, @javax.annotation.Nullable ResourceLocation textureResourceLocation, @javax.annotation.Nullable IImageBuffer imageBufferIn) {
            this.imageBuffer = imageBufferIn;
        }

        public void setBufferedImage(@javax.annotation.Nullable java.awt.image.BufferedImage bufferedImageIn) {
            java.awt.image.BufferedImage img = (this.imageBuffer != null && bufferedImageIn != null) ? this.imageBuffer.parseUserSkin(bufferedImageIn) : bufferedImageIn;
            if (img == null) return;
            int w = Math.max(1, img.getWidth());
            int h = Math.max(1, img.getHeight());
            net.minecraft.client.renderer.texture.NativeImage nativeImg = new net.minecraft.client.renderer.texture.NativeImage(w, h, true);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int argb = img.getRGB(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    int r = (argb >>> 16) & 0xFF;
                    int g = (argb >>> 8) & 0xFF;
                    int b = argb & 0xFF;
                    nativeImg.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
                }
            }
            if (this.backing != null) this.backing.close();
            this.backing = new net.minecraft.client.renderer.texture.DynamicTexture(nativeImg);
            if (this.imageBuffer != null) this.imageBuffer.skinAvailable();
        }

        @Override
        public int getGlTextureId() {
            return this.backing != null ? this.backing.getGlTextureId() : super.getGlTextureId();
        }

        @Override
        public void loadTexture(net.minecraft.resources.IResourceManager manager) {}
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static class LayerBipedArmor extends net.minecraft.client.renderer.entity.layers.BipedArmorLayer<net.minecraft.entity.LivingEntity, net.minecraft.client.renderer.entity.model.BipedModel<net.minecraft.entity.LivingEntity>, net.minecraft.client.renderer.entity.model.BipedModel<net.minecraft.entity.LivingEntity>> {
        protected net.minecraft.client.renderer.entity.model.BipedModel modelLeggings;
        protected net.minecraft.client.renderer.entity.model.BipedModel modelArmor;
        protected final net.minecraft.client.renderer.entity.LivingRenderer<?, ?> renderer;

        public LayerBipedArmor(net.minecraft.client.renderer.entity.LivingRenderer<?, ?> rendererIn) {
            super((net.minecraft.client.renderer.entity.IEntityRenderer) rendererIn, new net.minecraft.client.renderer.entity.model.BipedModel<>(0.5F), new net.minecraft.client.renderer.entity.model.BipedModel<>(1.0F));
            this.renderer = rendererIn;
            this.modelLeggings = new net.minecraft.client.renderer.entity.model.BipedModel<>(0.5F);
            this.modelArmor = new net.minecraft.client.renderer.entity.model.BipedModel<>(1.0F);
            this.initArmor();
        }

        protected void initArmor() {}

        public net.minecraft.client.renderer.entity.model.BipedModel getModelFromSlot(net.minecraft.inventory.EquipmentSlotType slotIn) {
            return slotIn == net.minecraft.inventory.EquipmentSlotType.LEGS ? this.modelLeggings : this.modelArmor;
        }

        @Override
        protected net.minecraft.client.renderer.entity.model.BipedModel getArmorModelHook(net.minecraft.entity.LivingEntity entity, net.minecraft.item.ItemStack itemStack, net.minecraft.inventory.EquipmentSlotType slot, net.minecraft.client.renderer.entity.model.BipedModel model) {
            return net.minecraftforge.client.ForgeHooksClient.getArmorModel(entity, itemStack, slot, model);
        }

        public void doRenderLayer(net.minecraft.entity.LivingEntity entitylivingbaseIn, float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale) {}

        public static void renderEnchantedGlint(net.minecraft.client.renderer.entity.LivingRenderer<?, ?> renderer, net.minecraft.entity.LivingEntity entity, net.minecraft.client.renderer.entity.model.EntityModel<?> model, float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale) {}
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static abstract class LayerArmorBase<T extends net.minecraft.client.renderer.model.Model> extends net.minecraft.client.renderer.entity.layers.LayerRenderer<net.minecraft.entity.LivingEntity, net.minecraft.client.renderer.entity.model.EntityModel<net.minecraft.entity.LivingEntity>> {
        protected T modelLeggings;
        protected T modelArmor;
        protected final net.minecraft.client.renderer.entity.LivingRenderer<?, ?> renderer;

        public LayerArmorBase(net.minecraft.client.renderer.entity.LivingRenderer<?, ?> rendererIn) {
            super((net.minecraft.client.renderer.entity.IEntityRenderer) rendererIn);
            this.renderer = rendererIn;
            this.initArmor();
        }

        protected abstract void initArmor();
        protected abstract void setModelSlotVisible(T model, net.minecraft.inventory.EquipmentSlotType slotIn);

        @javax.annotation.Nullable
        public T getModelFromSlot(net.minecraft.inventory.EquipmentSlotType slotIn) {
            return slotIn == net.minecraft.inventory.EquipmentSlotType.LEGS ? this.modelLeggings : this.modelArmor;
        }

        public net.minecraft.util.ResourceLocation getArmorResource(net.minecraft.entity.Entity entity, net.minecraft.item.ItemStack stack, net.minecraft.inventory.EquipmentSlotType slot, @javax.annotation.Nullable String type) {
            net.minecraft.item.Item item = stack.getItem();
            if (item instanceof net.minecraft.item.ArmorItem) {
                net.minecraft.item.ArmorItem armor = (net.minecraft.item.ArmorItem) item;
                String tex = armor.getArmorMaterial().getName();
                String domain = "minecraft";
                int idx = tex.indexOf(':');
                if (idx >= 0) { domain = tex.substring(0, idx); tex = tex.substring(idx + 1); }
                String suffix = slot == net.minecraft.inventory.EquipmentSlotType.LEGS ? "_layer_2" : "_layer_1";
                String ext = type == null ? "" : "_" + type;
                return new net.minecraft.util.ResourceLocation(domain, "textures/models/armor/" + tex + suffix + ext + ".png");
            }
            return new net.minecraft.util.ResourceLocation("minecraft", "textures/models/armor/iron_layer_1.png");
        }

        protected T getArmorModelHook(net.minecraft.entity.LivingEntity entity, net.minecraft.item.ItemStack itemStack, net.minecraft.inventory.EquipmentSlotType slot, T model) {
            if (model instanceof net.minecraft.client.renderer.entity.model.BipedModel) {
                return (T) net.minecraftforge.client.ForgeHooksClient.getArmorModel(entity, itemStack, slot, (net.minecraft.client.renderer.entity.model.BipedModel<?>) model);
            }
            return model;
        }

        @Override
        public void render(com.mojang.blaze3d.matrix.MatrixStack matrixStackIn, net.minecraft.client.renderer.IRenderTypeBuffer bufferIn, int packedLightIn, net.minecraft.entity.LivingEntity entityIn, float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks, float netHeadYaw, float headPitch) {
            this.doRenderLayer(entityIn, limbSwing, limbSwingAmount, partialTicks, ageInTicks, netHeadYaw, headPitch, 0.0625F);
        }

        public void doRenderLayer(net.minecraft.entity.LivingEntity entitylivingbaseIn, float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale) {}

        public static void renderEnchantedGlint(net.minecraft.client.renderer.entity.LivingRenderer<?, ?> renderer, net.minecraft.entity.LivingEntity entity, net.minecraft.client.renderer.entity.model.EntityModel<?> model, float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale) {}
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static class LayerHeldItem extends net.minecraft.client.renderer.entity.layers.HeldItemLayer<net.minecraft.entity.LivingEntity, net.minecraft.client.renderer.entity.model.BipedModel<net.minecraft.entity.LivingEntity>> {
        protected final net.minecraft.client.renderer.entity.LivingRenderer<?, ?> livingEntityRenderer;

        public LayerHeldItem(net.minecraft.client.renderer.entity.LivingRenderer<?, ?> livingEntityRendererIn) {
            super((net.minecraft.client.renderer.entity.IEntityRenderer) livingEntityRendererIn);
            this.livingEntityRenderer = livingEntityRendererIn;
        }

        protected void translateToHand(net.minecraft.util.HandSide handSide) {}

        public void doRenderLayer(net.minecraft.entity.LivingEntity entitylivingbaseIn, float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale) {}
    }

    public static final class RenderDragon {
        public static final ResourceLocation ENDERCRYSTAL_BEAM_TEXTURES = new ResourceLocation("textures/entity/end_crystal/end_crystal_beam.png");
        private RenderDragon() {}
        public static void renderCrystalBeams(double x, double y, double z, float partialTicks, double targetX, double targetY, double targetZ, int innerRotation, double entityX, double entityY, double entityZ) {}
    }

    public static java.util.List<net.minecraft.client.renderer.model.ModelRenderer> getBoxList(Object model) {
        if (model instanceof net.minecraft.client.renderer.entity.model.SegmentedModel) {
            return com.google.common.collect.Lists.newArrayList(((net.minecraft.client.renderer.entity.model.SegmentedModel<?>) model).getParts());
        }
        return java.util.Collections.emptyList();
    }

    private static final java.util.Deque<net.minecraft.client.renderer.BufferBuilder> LEGACY_MODEL_BUFFERS =
        new java.util.ArrayDeque<>();

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void renderLegacyEntityModel(Object modelObj, net.minecraft.entity.Entity entity, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch, float scale) {
        if (!(modelObj instanceof net.minecraft.client.renderer.entity.model.EntityModel)) return;
        if (!com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) return;
        net.minecraft.client.renderer.entity.model.EntityModel model = (net.minecraft.client.renderer.entity.model.EntityModel) modelObj;
        if (entity != null) {
            model.setRotationAngles(entity, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);
        }
        com.mojang.blaze3d.matrix.MatrixStack ms = new com.mojang.blaze3d.matrix.MatrixStack();
        float s = (scale != 0.0F && Float.isFinite(scale)) ? (scale / 0.0625F) : 1.0F;
        if (s != 1.0F) {
            ms.scale(s, s, s);
        }
        java.nio.FloatBuffer colorBuf = org.lwjgl.BufferUtils.createFloatBuffer(4);
        org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_CURRENT_COLOR, colorBuf);
        float r = colorBuf.get(0);
        float g = colorBuf.get(1);
        float b = colorBuf.get(2);
        float a = colorBuf.get(3);
        net.minecraft.client.renderer.BufferBuilder buf = LEGACY_MODEL_BUFFERS.pollFirst();
        if (buf == null) {
            buf = new net.minecraft.client.renderer.BufferBuilder(4096);
        }
        try {
            buf.begin(org.lwjgl.opengl.GL11.GL_QUADS, net.minecraft.client.renderer.vertex.DefaultVertexFormats.ENTITY);
            model.render(ms, buf, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, r, g, b, a);
            buf.finishDrawing();
            net.minecraft.client.renderer.WorldVertexBufferUploader.draw(buf);
        } finally {
            if (buf.isDrawing()) {
                buf.finishDrawing();
            }
            buf.discard();
            LEGACY_MODEL_BUFFERS.offerFirst(buf);
        }
    }

    private static final java.util.Map<net.minecraft.client.renderer.model.ModelRenderer, float[]> MODEL_OFFSETS =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static float getOffsetX(net.minecraft.client.renderer.model.ModelRenderer mr) {
        float[] v = mr != null ? MODEL_OFFSETS.get(mr) : null;
        return v != null ? v[0] : 0.0F;
    }

    public static float getOffsetY(net.minecraft.client.renderer.model.ModelRenderer mr) {
        float[] v = mr != null ? MODEL_OFFSETS.get(mr) : null;
        return v != null ? v[1] : 0.0F;
    }

    public static float getOffsetZ(net.minecraft.client.renderer.model.ModelRenderer mr) {
        float[] v = mr != null ? MODEL_OFFSETS.get(mr) : null;
        return v != null ? v[2] : 0.0F;
    }

    public static float setOffsetX(net.minecraft.client.renderer.model.ModelRenderer mr, float val) {
        if (mr != null) MODEL_OFFSETS.computeIfAbsent(mr, k -> new float[3])[0] = val;
        return val;
    }

    public static float setOffsetY(net.minecraft.client.renderer.model.ModelRenderer mr, float val) {
        if (mr != null) MODEL_OFFSETS.computeIfAbsent(mr, k -> new float[3])[1] = val;
        return val;
    }

    public static float setOffsetZ(net.minecraft.client.renderer.model.ModelRenderer mr, float val) {
        if (mr != null) MODEL_OFFSETS.computeIfAbsent(mr, k -> new float[3])[2] = val;
        return val;
    }

    private static final java.util.Map<Object, java.util.Map<String, int[]>> MODEL_NAMED_OFFSETS =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<net.minecraft.client.renderer.model.ModelRenderer, Object[]> MODEL_NAMED_BOX_OWNER =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static net.minecraft.client.renderer.model.ModelRenderer createNamedModelRenderer(
        net.minecraft.client.renderer.model.Model model,
        String boxName
    ) {
        net.minecraft.client.renderer.model.ModelRenderer mr = new net.minecraft.client.renderer.model.ModelRenderer(model);
        MODEL_NAMED_BOX_OWNER.put(mr, new Object[] { model, boxName });
        return mr;
    }

    public static void setNamedTextureOffset(Object model, String partName, int x, int y) {
        if (model == null || partName == null) return;
        MODEL_NAMED_OFFSETS.computeIfAbsent(model, k -> new java.util.concurrent.ConcurrentHashMap<>())
            .put(partName, new int[] { x, y });
    }

    public static net.minecraft.client.renderer.model.ModelRenderer addNamedBox(
        net.minecraft.client.renderer.model.ModelRenderer mr,
        String partName,
        float x,
        float y,
        float z,
        int w,
        int h,
        int d
    ) {
        if (mr == null) return null;
        int texX = 0;
        int texY = 0;
        Object[] info = MODEL_NAMED_BOX_OWNER.get(mr);
        if (info != null && info[0] != null) {
            java.util.Map<String, int[]> offsets = MODEL_NAMED_OFFSETS.get(info[0]);
            if (offsets != null) {
                String boxName = info[1] instanceof String ? (String) info[1] : null;
                int[] uv = boxName != null ? offsets.get(boxName + "." + partName) : null;
                if (uv == null) uv = offsets.get(partName);
                if (uv != null && uv.length >= 2) {
                    texX = uv[0];
                    texY = uv[1];
                }
            }
        }
        return mr.addBox(partName, x, y, z, w, h, d, 0.0F, texX, texY);
    }

    public static net.minecraft.client.renderer.texture.NativeImage toNativeImage(@javax.annotation.Nullable java.awt.image.BufferedImage bufferedImage) {
        if (bufferedImage == null) {
            return new net.minecraft.client.renderer.texture.NativeImage(1, 1, false);
        }
        int w = Math.max(1, bufferedImage.getWidth());
        int h = Math.max(1, bufferedImage.getHeight());
        net.minecraft.client.renderer.texture.NativeImage nativeImg =
            new net.minecraft.client.renderer.texture.NativeImage(net.minecraft.client.renderer.texture.NativeImage.PixelFormat.RGBA, w, h, false);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = bufferedImage.getRGB(x, y);
                int a = (argb >>> 24) & 0xFF;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                nativeImg.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
            }
        }
        return nativeImg;
    }

    public static void registerImageLayerSupplier(
        net.minecraft.util.ResourceLocation location,
        java.util.function.Supplier<java.awt.image.BufferedImage> supplier
    ) {
        ${if (spriteOwner != null) "SpritePack.registerLayer(location, supplier);" else ""}
        net.minecraftforge.client.MinecraftForgeClient.registerImageLayerSupplier(
            location,
            () -> toNativeImage(supplier != null ? supplier.get() : null)
        );
    }

    public static net.minecraft.client.renderer.texture.DynamicTexture createDynamicTexture(java.awt.image.BufferedImage bufferedImage) {
        if (bufferedImage == null) {
            return new net.minecraft.client.renderer.texture.DynamicTexture(1, 1, true);
        }
        return new net.minecraft.client.renderer.texture.DynamicTexture(toNativeImage(bufferedImage));
    }

    public static void setUnicodeFlag(@javax.annotation.Nullable net.minecraft.client.gui.FontRenderer font, boolean unicode) {}

    public static class LegacyFontRenderer extends net.minecraft.client.gui.FontRenderer {
        protected final byte[] glyphWidth = new byte[65536];
        protected final ResourceLocation locationFontTexture;
        protected final net.minecraft.client.renderer.texture.TextureManager renderEngine;
        protected float posX;
        protected float posY;

        public LegacyFontRenderer(
            net.minecraft.client.GameSettings gameSettingsIn,
            ResourceLocation location,
            net.minecraft.client.renderer.texture.TextureManager textureManagerIn,
            boolean unicode
        ) {
            super(rl -> {
                net.minecraft.client.gui.fonts.Font f = new net.minecraft.client.gui.fonts.Font(textureManagerIn, rl != null ? rl : location);
                f.setGlyphProviders(java.util.Collections.emptyList());
                return f;
            });
            this.locationFontTexture = location;
            this.renderEngine = textureManagerIn;
        }

        protected void bindTexture(ResourceLocation location) {
            if (this.renderEngine != null && location != null) {
                this.renderEngine.bindTexture(location);
            }
        }

        protected float renderUnicodeChar(char ch, boolean italic) {
            return 0.0F;
        }
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void postRender(net.minecraft.client.renderer.model.ModelRenderer mr, float scale) {
        if (mr == null) return;
        float ox = getOffsetX(mr);
        float oy = getOffsetY(mr);
        float oz = getOffsetZ(mr);
        if (ox != 0.0F || oy != 0.0F || oz != 0.0F) {
            com.mojang.blaze3d.systems.RenderSystem.translatef(ox, oy, oz);
        }
        if (mr.rotateAngleX != 0.0F || mr.rotateAngleY != 0.0F || mr.rotateAngleZ != 0.0F) {
            com.mojang.blaze3d.systems.RenderSystem.translatef(mr.rotationPointX * scale, mr.rotationPointY * scale, mr.rotationPointZ * scale);
            if (mr.rotateAngleZ != 0.0F) com.mojang.blaze3d.systems.RenderSystem.rotatef(mr.rotateAngleZ * (180.0F / (float) Math.PI), 0.0F, 0.0F, 1.0F);
            if (mr.rotateAngleY != 0.0F) com.mojang.blaze3d.systems.RenderSystem.rotatef(mr.rotateAngleY * (180.0F / (float) Math.PI), 0.0F, 1.0F, 0.0F);
            if (mr.rotateAngleX != 0.0F) com.mojang.blaze3d.systems.RenderSystem.rotatef(mr.rotateAngleX * (180.0F / (float) Math.PI), 1.0F, 0.0F, 0.0F);
        } else if (mr.rotationPointX != 0.0F || mr.rotationPointY != 0.0F || mr.rotationPointZ != 0.0F) {
            com.mojang.blaze3d.systems.RenderSystem.translatef(mr.rotationPointX * scale, mr.rotationPointY * scale, mr.rotationPointZ * scale);
        }
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void renderLegacyBox(net.minecraft.client.renderer.model.ModelRenderer mr, float scale) {
        if (mr == null || !mr.showModel) return;
        com.mojang.blaze3d.matrix.MatrixStack ms = new com.mojang.blaze3d.matrix.MatrixStack();
        com.mojang.blaze3d.vertex.IVertexBuilder vb = net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource().getBuffer(
            net.minecraft.client.renderer.RenderType.getEntitySolid(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE)
        );
        mr.render(ms, vb, 15728880, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
    }

    public static net.minecraft.client.renderer.model.ModelRenderer.ModelBox newModelBox(
        net.minecraft.client.renderer.model.ModelRenderer mr,
        int texU, int texV,
        float x, float y, float z,
        int dx, int dy, int dz,
        float delta
    ) {
        return newModelBox(mr, texU, texV, x, y, z, dx, dy, dz, delta, mr != null && mr.mirror);
    }

    public static int uploadTextureImage(int glTextureId, @javax.annotation.Nullable java.awt.image.BufferedImage image) {
        return image != null ? uploadTextureImageAllocate(glTextureId, image, false, false) : glTextureId;
    }

    @javax.annotation.Nullable
    public static net.minecraft.client.shader.ShaderLinkHelper getStaticShaderLinkHelper() {
        return null;
    }

    public static void setNewStaticShaderLinkHelper() {}

    public static net.minecraft.util.ResourceLocation getResourceLocation(@javax.annotation.Nullable net.minecraft.resources.IResource resource) {
        return resource != null ? resource.getLocation() : net.minecraft.client.renderer.texture.MissingTextureSprite.getLocation();
    }

    public static final class BannerTextures {
        private BannerTextures() {}
        public static final ResourceLocation BANNER_BASE_TEXTURE = new ResourceLocation("textures/entity/banner_base.png");
    }

    @javax.annotation.Nullable
    public static net.minecraft.client.renderer.texture.Texture getOrLoadTexture(
        @javax.annotation.Nullable net.minecraft.client.renderer.texture.TextureManager tm,
        @javax.annotation.Nullable ResourceLocation rl
    ) {
        if (tm == null || rl == null) return null;
        net.minecraft.client.renderer.texture.Texture tex = tm.getTexture(rl);
        if (tex == null) {
            tm.bindTexture(rl);
            tex = tm.getTexture(rl);
        }
        return tex;
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void renderBlockBrightness(
        @javax.annotation.Nullable net.minecraft.client.renderer.BlockRendererDispatcher dispatcher,
        @javax.annotation.Nullable net.minecraft.block.BlockState state,
        float brightness
    ) {
        if (dispatcher == null || state == null) return;
        dispatcher.renderBlock(
            state,
            new com.mojang.blaze3d.matrix.MatrixStack(),
            net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource(),
            15728880,
            net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY
        );
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static net.minecraft.client.gui.FontRenderer createLegacyFontRenderer() {
        return net.minecraft.client.Minecraft.getInstance().fontRenderer;
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static java.util.List<net.minecraft.util.text.ITextComponent> splitText(
        net.minecraft.util.text.ITextComponent comp,
        int maxWidth,
        @javax.annotation.Nullable net.minecraft.client.gui.FontRenderer font,
        boolean p1,
        boolean p2
    ) {
        if (comp == null) return java.util.Collections.emptyList();
        if (font == null) return java.util.Collections.singletonList(comp);
        java.util.List<net.minecraft.util.text.ITextComponent> out = new java.util.ArrayList<>();
        for (net.minecraft.util.text.ITextProperties prop : font.getCharacterManager().func_238362_b_(comp, Math.max(1, maxWidth), net.minecraft.util.text.Style.EMPTY)) {
            out.add(new net.minecraft.util.text.StringTextComponent(prop.getString()));
        }
        return out;
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static boolean renderBlockModelLegacy(
        @javax.annotation.Nullable net.minecraft.client.renderer.BlockModelRenderer renderer,
        @javax.annotation.Nullable net.minecraft.world.IBlockDisplayReader world,
        @javax.annotation.Nullable net.minecraft.client.renderer.model.IBakedModel model,
        @javax.annotation.Nullable net.minecraft.block.BlockState state,
        @javax.annotation.Nullable net.minecraft.util.math.BlockPos pos,
        @javax.annotation.Nullable com.mojang.blaze3d.vertex.IVertexBuilder buffer,
        boolean checkSides,
        long rand
    ) {
        if (renderer == null || world == null || model == null || state == null || pos == null || buffer == null) return false;
        return renderer.renderModel(
            world,
            model,
            state,
            pos,
            new com.mojang.blaze3d.matrix.MatrixStack(),
            buffer,
            checkSides,
            new java.util.Random(rand),
            rand,
            net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY
        );
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void renderHeldItem(
        @javax.annotation.Nullable net.minecraft.client.renderer.ItemRenderer renderer,
        @javax.annotation.Nullable net.minecraft.item.ItemStack stack,
        @javax.annotation.Nullable net.minecraft.entity.LivingEntity entity,
        @javax.annotation.Nullable net.minecraft.client.renderer.model.ItemCameraTransforms.TransformType transform,
        boolean leftHanded
    ) {
        if (renderer == null || stack == null || stack.isEmpty()) return;
        renderer.renderItem(
            entity,
            stack,
            transform != null ? transform : net.minecraft.client.renderer.model.ItemCameraTransforms.TransformType.FIXED,
            leftHanded,
            new com.mojang.blaze3d.matrix.MatrixStack(),
            net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource(),
            entity != null ? entity.world : null,
            15728880,
            net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY
        );
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static TexturedQuad[] toLegacyQuads(@javax.annotation.Nullable net.minecraft.client.renderer.model.ModelRenderer.TexturedQuad[] quads) {
        if (quads == null) return new TexturedQuad[0];
        TexturedQuad[] out = new TexturedQuad[quads.length];
        for (int i = 0; i < quads.length; i++) {
            net.minecraft.client.renderer.model.ModelRenderer.TexturedQuad q = quads[i];
            if (q == null || q.vertexPositions == null) continue;
            PositionTextureVertex[] pts = new PositionTextureVertex[q.vertexPositions.length];
            for (int j = 0; j < q.vertexPositions.length; j++) {
                net.minecraft.client.renderer.model.ModelRenderer.PositionTextureVertex pv = q.vertexPositions[j];
                if (pv != null && pv.position != null) {
                    pts[j] = new PositionTextureVertex(pv.position.getX(), pv.position.getY(), pv.position.getZ(), pv.textureU, pv.textureV);
                }
            }
            out[i] = new TexturedQuad(pts);
        }
        return out;
    }

    public static boolean addLegacyBox(
        net.minecraft.client.renderer.model.ModelRenderer mr,
        int texU, int texV,
        float x, float y, float z,
        int dx, int dy, int dz,
        float delta
    ) {
        return addLegacyBox(mr, texU, texV, x, y, z, dx, dy, dz, delta, mr != null && mr.mirror);
    }

    public static boolean addLegacyBox(
        net.minecraft.client.renderer.model.ModelRenderer mr,
        int texU, int texV,
        float x, float y, float z,
        int dx, int dy, int dz,
        float delta, boolean mirror
    ) {
        if (mr == null) return false;
        mr.setTextureOffset(texU, texV);
        mr.addBox(x, y, z, (float) dx, (float) dy, (float) dz, delta, mirror);
        return true;
    }

    public static int uploadTextureImageAllocate(int textureId, @javax.annotation.Nullable java.awt.image.BufferedImage image, boolean blur, boolean clamp) {
        if (image == null) return textureId;
        int w = Math.max(1, image.getWidth());
        int h = Math.max(1, image.getHeight());
        try (net.minecraft.client.renderer.texture.NativeImage nativeImg = new net.minecraft.client.renderer.texture.NativeImage(w, h, true)) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int argb = image.getRGB(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    int r = (argb >>> 16) & 0xFF;
                    int g = (argb >>> 8) & 0xFF;
                    int b = argb & 0xFF;
                    nativeImg.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
                }
            }
            net.minecraft.client.renderer.texture.TextureUtil.prepareImage(textureId, w, h);
            nativeImg.uploadTextureSub(0, 0, 0, 0, 0, w, h, blur, clamp, false, true);
        } catch (Throwable ignored) {}
        return textureId;
    }

    public static net.minecraft.client.renderer.model.ModelRenderer.ModelBox newModelBox(
        net.minecraft.client.renderer.model.ModelRenderer mr,
        int texU, int texV,
        float x, float y, float z,
        int dx, int dy, int dz,
        float delta, boolean mirror
    ) {
        return new net.minecraft.client.renderer.model.ModelRenderer.ModelBox(
            texU, texV, x, y, z, (float) dx, (float) dy, (float) dz, delta, delta, delta, mirror, 64.0F, 32.0F
        );
    }

    public static class LegacyZombieModel<T extends net.minecraft.entity.LivingEntity> extends net.minecraft.client.renderer.entity.model.BipedModel<T> {
        public LegacyZombieModel() {
            this(0.0F, false);
        }
        public LegacyZombieModel(float modelSize, boolean p_i1168_2_) {
            super(modelSize, 0.0F, 64, p_i1168_2_ ? 32 : 64);
        }
        protected LegacyZombieModel(float modelSize, float p_i48914_2_, int textureWidthIn, int textureHeightIn) {
            super(modelSize, p_i48914_2_, textureWidthIn, textureHeightIn);
        }
    }

    public static void setRenderPass(int pass) {}

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void renderItemSide(
        @javax.annotation.Nullable net.minecraft.entity.LivingEntity entity,
        @javax.annotation.Nullable net.minecraft.item.ItemStack stack,
        net.minecraft.client.renderer.model.ItemCameraTransforms.TransformType transform,
        boolean leftHand
    ) {
        if (entity == null || stack == null || stack.isEmpty()) return;
        net.minecraft.client.Minecraft.getInstance().getFirstPersonRenderer().renderItemSide(
            entity,
            stack,
            transform,
            leftHand,
            new com.mojang.blaze3d.matrix.MatrixStack(),
            net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource(),
            15728880
        );
    }

    private static final java.util.Map<Class<?>, Object> CACHED_ENTITY_RENDERERS = new java.util.concurrent.ConcurrentHashMap<>();

    @javax.annotation.Nullable
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T extends net.minecraft.entity.Entity> net.minecraft.client.renderer.entity.EntityRenderer<T> getEntityClassRenderObject(
        @javax.annotation.Nullable net.minecraft.client.renderer.entity.EntityRendererManager manager,
        @javax.annotation.Nullable Class<? extends net.minecraft.entity.Entity> entityClass
    ) {
        if (manager == null || entityClass == null) return null;
        net.minecraft.entity.EntityType<?> resolvedType = null;
        Object rawTypes = System.getProperties().get("modporter.1165.entityTypes");
        if (rawTypes instanceof java.util.Map) {
            Object sup = ((java.util.Map) rawTypes).get(entityClass);
            if (sup instanceof java.util.function.Supplier) {
                Object val = ((java.util.function.Supplier) sup).get();
                if (val instanceof net.minecraft.entity.EntityType) {
                    resolvedType = (net.minecraft.entity.EntityType<?>) val;
                    net.minecraft.client.renderer.entity.EntityRenderer<?> directRenderer = manager.renderers.get(resolvedType);
                    if (directRenderer != null) {
                        return (net.minecraft.client.renderer.entity.EntityRenderer<T>) directRenderer;
                    }
                }
            }
        }
        for (net.minecraft.entity.EntityType<?> type : net.minecraftforge.registries.ForgeRegistries.ENTITIES.getValues()) {
            net.minecraft.client.renderer.entity.EntityRenderer<?> renderer = manager.renderers.get(type);
            if (renderer != null && entityClass.getSimpleName().replace("Entity", "").equalsIgnoreCase(type.getRegistryName() != null ? type.getRegistryName().getPath().replace("_", "") : "")) {
                return (net.minecraft.client.renderer.entity.EntityRenderer<T>) renderer;
            }
        }
        Object cached = CACHED_ENTITY_RENDERERS.get(entityClass);
        if (cached instanceof net.minecraft.client.renderer.entity.EntityRenderer) {
            return (net.minecraft.client.renderer.entity.EntityRenderer<T>) cached;
        }
        Object rawRenderers = System.getProperties().get("modporter.1165.entityRenderersByClass");
        if (rawRenderers instanceof java.util.Map) {
            Object factory = ((java.util.Map) rawRenderers).get(entityClass);
            if (factory instanceof net.minecraftforge.fml.client.registry.IRenderFactory) {
                net.minecraft.client.renderer.entity.EntityRenderer<?> created =
                    ((net.minecraftforge.fml.client.registry.IRenderFactory) factory).createRenderFor(manager);
                if (created != null) {
                    CACHED_ENTITY_RENDERERS.put(entityClass, created);
                    if (resolvedType != null && !manager.renderers.containsKey(resolvedType)) {
                        manager.renderers.put(resolvedType, created);
                    }
                    return (net.minecraft.client.renderer.entity.EntityRenderer<T>) created;
                }
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void putEntityRenderer(
        @javax.annotation.Nullable net.minecraft.client.renderer.entity.EntityRendererManager manager,
        @javax.annotation.Nullable Class<?> entityClass,
        @javax.annotation.Nullable net.minecraft.client.renderer.entity.EntityRenderer<?> renderer
    ) {
        if (manager == null || entityClass == null || renderer == null) return;
        net.minecraft.entity.EntityType<?> resolvedType = null;
        Object rawTypes = System.getProperties().get("modporter.1165.entityTypes");
        if (rawTypes instanceof java.util.Map) {
            Object sup = ((java.util.Map) rawTypes).get(entityClass);
            if (sup instanceof java.util.function.Supplier) {
                Object val = ((java.util.function.Supplier) sup).get();
                if (val instanceof net.minecraft.entity.EntityType) {
                    resolvedType = (net.minecraft.entity.EntityType<?>) val;
                }
            }
        }
        if (resolvedType == null) {
            String norm = entityClass.getSimpleName().replace("Entity", "");
            for (net.minecraft.entity.EntityType<?> type : net.minecraftforge.registries.ForgeRegistries.ENTITIES.getValues()) {
                if (type.getRegistryName() != null && norm.equalsIgnoreCase(type.getRegistryName().getPath().replace("_", ""))) {
                    resolvedType = type;
                    break;
                }
            }
        }
        if (resolvedType != null) {
            manager.renderers.put(resolvedType, renderer);
        }
        CACHED_ENTITY_RENDERERS.put(entityClass, renderer);
    }

    public static boolean isEntityTypeOfClass(
        @javax.annotation.Nullable net.minecraft.entity.EntityType<?> type,
        @javax.annotation.Nullable Class<?> targetClass
    ) {
        if (type == null || targetClass == null) return false;
        if (targetClass == net.minecraft.entity.Entity.class) return true;
        if (targetClass == net.minecraft.entity.player.PlayerEntity.class) {
            return type == net.minecraft.entity.EntityType.PLAYER;
        }
        if (net.minecraft.entity.LivingEntity.class.isAssignableFrom(targetClass)) {
            return type.getClassification() != net.minecraft.entity.EntityClassification.MISC
                || type == net.minecraft.entity.EntityType.VILLAGER
                || type == net.minecraft.entity.EntityType.IRON_GOLEM
                || type == net.minecraft.entity.EntityType.SNOW_GOLEM;
        }
        return false;
    }

    public static class PositionTextureVertex {
        public net.minecraft.util.math.vector.Vector3d vector3D;
        public float texturePositionX;
        public float texturePositionY;

        public PositionTextureVertex(float x, float y, float z, float u, float v) {
            this(new net.minecraft.util.math.vector.Vector3d(x, y, z), u, v);
        }

        public PositionTextureVertex(PositionTextureVertex other, float u, float v) {
            this.vector3D = other.vector3D;
            this.texturePositionX = u;
            this.texturePositionY = v;
        }

        public PositionTextureVertex(net.minecraft.util.math.vector.Vector3d pos, float u, float v) {
            this.vector3D = pos;
            this.texturePositionX = u;
            this.texturePositionY = v;
        }

        public PositionTextureVertex setTexturePosition(float u, float v) {
            return new PositionTextureVertex(this, u, v);
        }
    }

    public static class TexturedQuad {
        public PositionTextureVertex[] vertexPositions;
        public int nVertices;

        public TexturedQuad(PositionTextureVertex[] vertices) {
            this.vertexPositions = vertices;
            this.nVertices = vertices != null ? vertices.length : 0;
        }

        public TexturedQuad(PositionTextureVertex[] vertices, int u1, int v1, int u2, int v2, float texWidth, float texHeight) {
            this(vertices);
            if (vertices != null && vertices.length >= 4) {
                float du = 0.0F / texWidth;
                float dv = 0.0F / texHeight;
                vertices[0] = vertices[0].setTexturePosition((float) u2 / texWidth - du, (float) v1 / texHeight + dv);
                vertices[1] = vertices[1].setTexturePosition((float) u1 / texWidth + du, (float) v1 / texHeight + dv);
                vertices[2] = vertices[2].setTexturePosition((float) u1 / texWidth + du, (float) v2 / texHeight - dv);
                vertices[3] = vertices[3].setTexturePosition((float) u2 / texWidth - du, (float) v2 / texHeight - dv);
            }
        }

        public void flipFace() {
            if (vertexPositions == null) return;
            PositionTextureVertex[] flipped = new PositionTextureVertex[vertexPositions.length];
            for (int i = 0; i < vertexPositions.length; i++) {
                flipped[i] = vertexPositions[vertexPositions.length - i - 1];
            }
            this.vertexPositions = flipped;
        }

        public void draw(net.minecraft.client.renderer.BufferBuilder renderer, float scale) {
            if (renderer == null || vertexPositions == null || vertexPositions.length == 0) return;
            renderer.begin(7, net.minecraft.client.renderer.vertex.DefaultVertexFormats.POSITION_TEX);
            for (int i = 0; i < Math.min(4, vertexPositions.length); i++) {
                PositionTextureVertex v = vertexPositions[i];
                if (v == null || v.vector3D == null) continue;
                renderer.pos(v.vector3D.x * scale, v.vector3D.y * scale, v.vector3D.z * scale)
                    .tex(v.texturePositionX, v.texturePositionY)
                    .endVertex();
            }
            net.minecraft.client.renderer.Tessellator.getInstance().draw();
        }
    }

    public static class TextureOffset {
        public final int textureOffsetX;
        public final int textureOffsetY;

        public TextureOffset(int x, int y) {
            this.textureOffsetX = x;
            this.textureOffsetY = y;
        }
    }

    public static class ModelChest extends net.minecraft.client.renderer.model.Model {
        public net.minecraft.client.renderer.model.ModelRenderer chestLid;
        public net.minecraft.client.renderer.model.ModelRenderer chestBelow;
        public net.minecraft.client.renderer.model.ModelRenderer chestKnob;

        public ModelChest() {
            super(net.minecraft.client.renderer.RenderType::getEntityCutout);
            this.textureWidth = 64;
            this.textureHeight = 64;
            this.chestLid = new net.minecraft.client.renderer.model.ModelRenderer(this, 0, 0);
            this.chestBelow = new net.minecraft.client.renderer.model.ModelRenderer(this, 0, 19);
            this.chestKnob = new net.minecraft.client.renderer.model.ModelRenderer(this, 0, 0);
        }

        public void renderAll() {}

        @Override
        public void render(com.mojang.blaze3d.matrix.MatrixStack matrixStackIn, com.mojang.blaze3d.vertex.IVertexBuilder bufferIn, int packedLightIn, int packedOverlayIn, float red, float green, float blue, float alpha) {}
    }

    public static class ModelLargeChest extends ModelChest {
        public ModelLargeChest() {
            this.textureWidth = 128;
            this.textureHeight = 64;
        }
    }

    public static class ModelSign extends net.minecraft.client.renderer.model.Model {
        public net.minecraft.client.renderer.model.ModelRenderer signBoard;
        public net.minecraft.client.renderer.model.ModelRenderer signStick;

        public ModelSign() {
            super(net.minecraft.client.renderer.RenderType::getEntityCutout);
            this.textureWidth = 64;
            this.textureHeight = 32;
            this.signBoard = new net.minecraft.client.renderer.model.ModelRenderer(this, 0, 0);
            this.signStick = new net.minecraft.client.renderer.model.ModelRenderer(this, 0, 14);
        }

        public void renderSign() {}

        @Override
        public void render(com.mojang.blaze3d.matrix.MatrixStack matrixStackIn, com.mojang.blaze3d.vertex.IVertexBuilder bufferIn, int packedLightIn, int packedOverlayIn, float red, float green, float blue, float alpha) {}
    }

    public static class LayeredTexture extends net.minecraft.client.renderer.texture.SimpleTexture {
        public final java.util.List<String> layeredTextureNames;

        public LayeredTexture(String... textureNames) {
            super(textureNames != null && textureNames.length > 0 && textureNames[0] != null ? new ResourceLocation(textureNames[0]) : net.minecraft.client.renderer.texture.MissingTextureSprite.getLocation());
            this.layeredTextureNames = textureNames != null ? java.util.Arrays.asList(textureNames) : java.util.Collections.emptyList();
        }
    }

    public static void putBrightness4(@javax.annotation.Nullable net.minecraft.client.renderer.BufferBuilder buf, int b0, int b1, int b2, int b3) {}

    public static void putColorMultiplier(@javax.annotation.Nullable net.minecraft.client.renderer.BufferBuilder buf, float r, float g, float b, int vertexIndex) {}

    public static void putPosition(@javax.annotation.Nullable net.minecraft.client.renderer.BufferBuilder buf, double x, double y, double z) {}

    public static void renderModelPart(@javax.annotation.Nullable net.minecraft.client.renderer.model.ModelRenderer part, float scale) {
        if (part == null) return;
        part.render(
            new com.mojang.blaze3d.matrix.MatrixStack(),
            Minecraft.getInstance().getRenderTypeBuffers().getBufferSource().getBuffer(net.minecraft.client.renderer.RenderType.getEntitySolid(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE)),
            15728880,
            net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY
        );
    }

    @javax.annotation.Nullable
    public static net.minecraft.client.renderer.texture.TextureAtlasSprite getTextureEntry(
        @javax.annotation.Nullable net.minecraft.client.renderer.texture.AtlasTexture map,
        @javax.annotation.Nullable String name
    ) {
        if (map == null || name == null) return null;
        ResourceLocation rl = ResourceLocation.tryCreate(name);
        return rl != null ? map.getSprite(rl) : null;
    }

    @javax.annotation.Nullable
    private static net.minecraft.client.renderer.texture.TextureAtlasSprite resolveOrCreatePreStitchSprite(
        @javax.annotation.Nullable net.minecraft.client.renderer.texture.AtlasTexture atlas,
        @javax.annotation.Nullable ResourceLocation norm
    ) {
        if (norm == null) return null;
        if (atlas != null && atlas.mapUploadedSprites != null && !atlas.mapUploadedSprites.isEmpty()) {
            net.minecraft.client.renderer.texture.TextureAtlasSprite uploaded = atlas.mapUploadedSprites.get(norm);
            if (uploaded != null) return uploaded;
        }
        return new LegacyTextureAtlasSprite.PreStitchAtlasSprite(atlas, norm);
    }

    @javax.annotation.Nullable
    public static net.minecraft.client.renderer.texture.TextureAtlasSprite registerAndGetSprite(
        net.minecraftforge.client.event.TextureStitchEvent.Pre event,
        ResourceLocation loc
    ) {
        ResourceLocation norm = normalizeSpriteLocation(loc);
        if (event != null && norm != null) {
            event.addSprite(norm);
        }
        return resolveOrCreatePreStitchSprite(event != null ? event.getMap() : null, norm);
    }

    @javax.annotation.Nullable
    public static net.minecraft.client.renderer.texture.TextureAtlasSprite registerAndGetSprite(
        @javax.annotation.Nullable net.minecraft.client.renderer.texture.AtlasTexture map,
        ResourceLocation loc
    ) {
        ResourceLocation norm = normalizeSpriteLocation(loc);
        if (norm != null) {
            ResourceLocation atlasLoc = map != null && map.getTextureLocation() != null
                ? map.getTextureLocation()
                : net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE;
            ClientModelSubscriber.PENDING_SPRITES.computeIfAbsent(atlasLoc, k -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(norm);
        }
        return resolveOrCreatePreStitchSprite(map, norm);
    }

    public static String getAtlasBasePath(@javax.annotation.Nullable net.minecraft.client.renderer.texture.AtlasTexture map) {
        return "textures";
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    private static net.minecraft.util.math.vector.Vector3f transformActiveRenderVec(float x, float y, float z) {
        net.minecraft.util.math.vector.Vector3f v = new net.minecraft.util.math.vector.Vector3f(x, y, z);
        net.minecraft.client.renderer.ActiveRenderInfo info = Minecraft.getInstance().gameRenderer.getActiveRenderInfo();
        if (info != null) {
            v.transform(info.getRotation());
        }
        return v;
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static float getActiveRenderRotationX() { return transformActiveRenderVec(1.0F, 0.0F, 0.0F).getX(); }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static float getActiveRenderRotationZ() { return transformActiveRenderVec(0.0F, 1.0F, 0.0F).getY(); }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static float getActiveRenderRotationYZ() { return transformActiveRenderVec(0.0F, 1.0F, 0.0F).getX(); }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static float getActiveRenderRotationXY() { return transformActiveRenderVec(0.0F, 1.0F, 0.0F).getZ(); }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static float getActiveRenderRotationXZ() { return transformActiveRenderVec(1.0F, 0.0F, 0.0F).getZ(); }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void renderModelBox(@javax.annotation.Nullable Object box, @javax.annotation.Nullable Object buf, float scale) {}

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static java.util.Map<String, net.minecraft.client.renderer.texture.TextureAtlasSprite> getMapRegisteredSprites(
        @javax.annotation.Nullable net.minecraft.client.renderer.texture.AtlasTexture atlas
    ) {
        java.util.Map<String, net.minecraft.client.renderer.texture.TextureAtlasSprite> out = ${if (spriteOwner == null) "new java.util.LinkedHashMap<>()" else """
            new java.util.LinkedHashMap<String, TextureAtlasSprite>() {
                @Override public TextureAtlasSprite put(String key, TextureAtlasSprite value) {
                    if (value instanceof LegacyTextureAtlasSprite && isBlocksTextureAtlas(atlas)) {
                        SpritePack.register(key, (LegacyTextureAtlasSprite) value);
                    }
                    return super.put(key, value);
                }
            }"""};
        if (atlas != null && atlas.mapUploadedSprites != null) {
            for (java.util.Map.Entry<net.minecraft.util.ResourceLocation, net.minecraft.client.renderer.texture.TextureAtlasSprite> entry : atlas.mapUploadedSprites.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    out.put(entry.getKey().toString(), entry.getValue());
                }
            }
        }
        return out;
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void renderModelBrightnessColor(
        @javax.annotation.Nullable net.minecraft.client.renderer.BlockModelRenderer renderer,
        @javax.annotation.Nullable IBakedModel model,
        float brightness,
        float red,
        float green,
        float blue
    ) {
        if (renderer == null || model == null) return;
        renderer.renderModelBrightnessColor(
            new com.mojang.blaze3d.matrix.MatrixStack().getLast(),
            Minecraft.getInstance().getRenderTypeBuffers().getBufferSource().getBuffer(net.minecraft.client.renderer.RenderType.getCutoutMipped()),
            null,
            model,
            red * brightness,
            green * brightness,
            blue * brightness,
            15728880,
            net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY
        );
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void renderItem(
        @javax.annotation.Nullable net.minecraft.client.renderer.ItemRenderer renderer,
        net.minecraft.item.ItemStack stack,
        net.minecraft.client.renderer.model.ItemCameraTransforms.TransformType transformType
    ) {
        if (renderer == null || stack == null || stack.isEmpty()) return;
        renderer.renderItem(
            stack,
            transformType,
            15728880,
            net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY,
            new com.mojang.blaze3d.matrix.MatrixStack(),
            Minecraft.getInstance().getRenderTypeBuffers().getBufferSource()
        );
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static net.minecraft.client.renderer.culling.ClippingHelper createClippingHelper() {
        net.minecraft.util.math.vector.Matrix4f m1 = new net.minecraft.util.math.vector.Matrix4f();
        m1.setIdentity();
        net.minecraft.util.math.vector.Matrix4f m2 = new net.minecraft.util.math.vector.Matrix4f();
        m2.setIdentity();
        return new net.minecraft.client.renderer.culling.ClippingHelper(m1, m2);
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void drawBoundingBox(
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        float red,
        float green,
        float blue,
        float alpha
    ) {
        net.minecraft.client.renderer.Tessellator tessellator = net.minecraft.client.renderer.Tessellator.getInstance();
        net.minecraft.client.renderer.BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(org.lwjgl.opengl.GL11.GL_LINE_STRIP, net.minecraft.client.renderer.vertex.DefaultVertexFormats.POSITION_COLOR);
        net.minecraft.client.renderer.WorldRenderer.drawBoundingBox(
            new com.mojang.blaze3d.matrix.MatrixStack(),
            buffer,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ,
            red,
            green,
            blue,
            alpha
        );
        tessellator.draw();
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void drawSelectionBoundingBox(
        net.minecraft.util.math.AxisAlignedBB bb,
        float r,
        float g,
        float b,
        float a
    ) {
        if (bb == null) return;
        net.minecraft.client.renderer.WorldRenderer.drawBoundingBox(
            new com.mojang.blaze3d.matrix.MatrixStack(),
            Minecraft.getInstance().getRenderTypeBuffers().getBufferSource().getBuffer(net.minecraft.client.renderer.RenderType.getLines()),
            bb, r, g, b, a
        );
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static net.minecraft.client.renderer.vertex.VertexFormat appendVertexFormatElement(
        net.minecraft.client.renderer.vertex.VertexFormat fmt,
        net.minecraft.client.renderer.vertex.VertexFormatElement el
    ) {
        com.google.common.collect.ImmutableList.Builder<net.minecraft.client.renderer.vertex.VertexFormatElement> b = com.google.common.collect.ImmutableList.builder();
        if (fmt != null) b.addAll(fmt.getElements());
        if (el != null) b.add(el);
        return new net.minecraft.client.renderer.vertex.VertexFormat(b.build());
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static boolean bindEntityTexture(
        net.minecraft.client.renderer.texture.TextureManager tm,
        @javax.annotation.Nullable net.minecraft.util.ResourceLocation loc
    ) {
        if (tm == null || loc == null) return false;
        tm.bindTexture(loc);
        return true;
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static net.minecraft.client.particle.IAnimatedSprite dummyAnimatedSprite() {
        return new net.minecraft.client.particle.IAnimatedSprite() {
            @Override public net.minecraft.client.renderer.texture.TextureAtlasSprite get(int particleAge, int particleMaxAge) { return LegacyTextureAtlasSprite.dummyAtlasSprite(); }
            @Override public net.minecraft.client.renderer.texture.TextureAtlasSprite get(java.util.Random rand) { return LegacyTextureAtlasSprite.dummyAtlasSprite(); }
        };
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static TextureOffset getTextureOffset(@javax.annotation.Nullable Object model, @javax.annotation.Nullable String name) {
        return new TextureOffset(0, 0);
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void setMapTexturePixel(
        @javax.annotation.Nullable net.minecraft.client.renderer.texture.DynamicTexture tex,
        int index,
        int argb
    ) {
        if (tex == null || index < 0 || index >= 16384) return;
        net.minecraft.client.renderer.texture.NativeImage img = tex.getTextureData();
        if (img == null) return;
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        img.setPixelRGBA(index & 127, (index >> 7) & 127, (a << 24) | (b << 16) | (g << 8) | r);
    }

    private static final int[] LEGACY_MISSING_TEX_DATA = createLegacyMissingTexData();

    private static int[] createLegacyMissingTexData() {
        int[] data = new int[256];
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean pink = (x < 8) ^ (y < 8);
                data[y * 16 + x] = pink ? 0xFFF800F8 : 0xFF000000;
            }
        }
        return data;
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static int[] getMissingTextureData() {
        return LEGACY_MISSING_TEX_DATA;
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static void setParticleSprite(
        @javax.annotation.Nullable net.minecraft.client.particle.Particle particle,
        @javax.annotation.Nullable net.minecraft.client.renderer.texture.TextureAtlasSprite sprite
    ) {
        if (particle instanceof net.minecraft.client.particle.SpriteTexturedParticle && sprite != null) {
            ((net.minecraft.client.particle.SpriteTexturedParticle) particle).selectSpriteRandomly(
                new net.minecraft.client.particle.IAnimatedSprite() {
                    @Override public net.minecraft.client.renderer.texture.TextureAtlasSprite get(int a, int b) { return sprite; }
                    @Override public net.minecraft.client.renderer.texture.TextureAtlasSprite get(java.util.Random r) { return sprite; }
                }
            );
        }
    }
}
"""

    private fun renderLegacyBlockState(pkg: String): String = """package $pkg;

import java.util.Collection;
import java.util.Optional;
import net.minecraft.block.BlockState;

/**
 * Zero-reflection compatibility bridge for Forge 1.12.2 IUnlistedProperty / IExtendedBlockState.
 */
public final class ModporterLegacyBlockState {
    private ModporterLegacyBlockState() {}

    public interface IUnlistedProperty<V> {
        String getName();
        boolean isValid(V value);
        Class<V> getType();
        String valueToString(V value);
    }

    public static abstract class IExtendedBlockState extends BlockState {
        protected IExtendedBlockState(
            net.minecraft.block.Block block,
            com.google.common.collect.ImmutableMap<net.minecraft.state.Property<?>, Comparable<?>> properties,
            com.mojang.serialization.MapCodec<BlockState> codec
        ) {
            super(block, properties, codec);
        }
        public abstract BlockState getClean();
        public abstract <V> V getValue(IUnlistedProperty<V> property);
        public <V> V get(IUnlistedProperty<V> property) { return getValue(property); }
        public abstract <V> Optional<V> getUnlistedValue(IUnlistedProperty<V> property);
        public abstract <V> IExtendedBlockState withProperty(IUnlistedProperty<V> property, V value);
        public <V> IExtendedBlockState with(IUnlistedProperty<V> property, V value) { return withProperty(property, value); }
        public abstract Collection<IUnlistedProperty<?>> getUnlistedNames();
        public com.google.common.collect.ImmutableMap<IUnlistedProperty<?>, Optional<?>> getUnlistedProperties() {
            return com.google.common.collect.ImmutableMap.of();
        }
    }

    public static final class Properties {
        private Properties() {}
        public static final net.minecraft.state.BooleanProperty StaticProperty = net.minecraft.state.BooleanProperty.create("static");
        public static final IUnlistedProperty<Object> AnimationProperty = new IUnlistedProperty<Object>() {
            @Override public String getName() { return "animation"; }
            @Override public boolean isValid(Object value) { return true; }
            @Override public Class<Object> getType() { return Object.class; }
            @Override public String valueToString(Object value) { return String.valueOf(value); }
        };
        public static <V extends Comparable<V>> IUnlistedProperty<V> toUnlisted(final net.minecraft.state.Property<V> prop) {
            return new IUnlistedProperty<V>() {
                @Override public String getName() { return prop.getName(); }
                @Override public boolean isValid(V value) { return value != null && prop.getAllowedValues().contains(value); }
                @Override public Class<V> getType() { return prop.getValueClass(); }
                @Override public String valueToString(V value) { return prop.getName(value); }
            };
        }
    }

    public static net.minecraft.util.Direction[] getValidRotations(net.minecraft.block.Block block, net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
        if (world == null || pos == null) return new net.minecraft.util.Direction[0];
        BlockState st = world.getBlockState(pos);
        for (net.minecraft.state.Property<?> p : st.getProperties()) {
            if (p instanceof net.minecraft.state.DirectionProperty) {
                return net.minecraft.util.Direction.values();
            }
        }
        return new net.minecraft.util.Direction[0];
    }

    public static boolean rotateBlock(net.minecraft.block.Block block, net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, net.minecraft.util.Direction axis) {
        if (world == null || pos == null) return false;
        BlockState st = world.getBlockState(pos);
        BlockState rotated = st.rotate(world, pos, net.minecraft.util.Rotation.CLOCKWISE_90);
        if (!rotated.equals(st)) {
            world.setBlockState(pos, rotated);
            return true;
        }
        return false;
    }

    public static <T extends Enum<T> & net.minecraft.util.IStringSerializable> net.minecraft.state.EnumProperty<T> createEnumProperty(
        String name,
        Class<T> clazz,
        java.util.Collection<T> values
    ) {
        java.util.LinkedHashSet<T> set = values != null ? new java.util.LinkedHashSet<>(values) : new java.util.LinkedHashSet<>();
        if (set.size() <= 1) {
            T[] all = clazz.getEnumConstants();
            if (all != null && all.length >= 2) {
                for (T candidate : all) {
                    if (set.add(candidate) && set.size() >= 2) break;
                }
            }
        }
        return net.minecraft.state.EnumProperty.create(name, clazz, set);
    }

    public static <T extends Enum<T> & net.minecraft.util.IStringSerializable> net.minecraft.state.EnumProperty<T> createEnumProperty(
        String name,
        Class<T> clazz,
        java.util.function.Predicate<T> filter
    ) {
        java.util.List<T> matched = new java.util.ArrayList<>();
        T[] all = clazz.getEnumConstants();
        if (all != null) {
            for (T c : all) {
                if (filter == null || filter.test(c)) matched.add(c);
            }
        }
        return createEnumProperty(name, clazz, matched);
    }

    @SafeVarargs
    public static <T extends Enum<T> & net.minecraft.util.IStringSerializable> net.minecraft.state.EnumProperty<T> createEnumProperty(
        String name,
        Class<T> clazz,
        T... values
    ) {
        return createEnumProperty(name, clazz, values != null ? java.util.Arrays.asList(values) : java.util.Collections.<T>emptyList());
    }

    public static class ExtendedBlockState extends net.minecraft.state.StateContainer<net.minecraft.block.Block, BlockState> {
        public ExtendedBlockState(
            net.minecraft.block.Block blockIn,
            net.minecraft.state.Property<?>[] properties,
            IUnlistedProperty<?>[] unlistedProperties
        ) {
            super(net.minecraft.block.Block::getDefaultState, blockIn, BlockState::new, buildMap(properties));
        }

        public ExtendedBlockState(
            Object blockIn,
            net.minecraft.state.Property<?>[] properties,
            IUnlistedProperty<?>[] unlistedProperties
        ) {
            this((net.minecraft.block.Block) blockIn, properties, unlistedProperties);
        }

        public net.minecraft.block.Block getBlock() {
            return this.getOwner();
        }

        public java.util.Collection<IUnlistedProperty<?>> getUnlistedProperties() {
            return java.util.Collections.emptyList();
        }

        private static java.util.Map<String, net.minecraft.state.Property<?>> buildMap(net.minecraft.state.Property<?>[] properties) {
            java.util.Map<String, net.minecraft.state.Property<?>> map = new java.util.LinkedHashMap<>();
            if (properties != null) {
                for (net.minecraft.state.Property<?> p : properties) {
                    if (p != null) map.put(p.getName(), p);
                }
            }
            return map;
        }
    }
}
"""

    private fun renderLegacyFluids(pkg: String): String = """package $pkg;

import javax.annotation.Nullable;
import net.minecraft.fluid.Fluid;
import net.minecraft.fluid.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.util.ResourceLocation;

/**
 * Zero-reflection compatibility bridge for Forge 1.12.2 IFluidTankProperties and FluidRegistry.
 */
public final class ModporterLegacyFluids {
    private ModporterLegacyFluids() {}

    public interface IFluidTankProperties {
        @Nullable FluidStack getContents();
        int getCapacity();
        boolean canFill();
        boolean canDrain();
        boolean canFillFluidType(FluidStack fluidStack);
        boolean canDrainFluidType(FluidStack fluidStack);
    }

    public static class FluidTankProperties implements IFluidTankProperties {
        @Nullable private final FluidStack contents;
        private final int capacity;
        private final boolean canFill;
        private final boolean canDrain;

        public FluidTankProperties(@Nullable FluidStack contents, int capacity) {
            this(contents, capacity, true, true);
        }

        public FluidTankProperties(@Nullable FluidStack contents, int capacity, boolean canFill, boolean canDrain) {
            this.contents = contents;
            this.capacity = capacity;
            this.canFill = canFill;
            this.canDrain = canDrain;
        }

        public static IFluidTankProperties[] convert(FluidTankInfo[] tankInfos) {
            if (tankInfos == null) return new IFluidTankProperties[0];
            IFluidTankProperties[] out = new IFluidTankProperties[tankInfos.length];
            for (int i = 0; i < tankInfos.length; i++) {
                FluidTankInfo info = tankInfos[i];
                out[i] = info == null ? new FluidTankProperties(null, 0, false, false) : new FluidTankProperties(info.fluid, info.capacity, true, true);
            }
            return out;
        }

        @Nullable @Override public FluidStack getContents() { return contents; }
        @Override public int getCapacity() { return capacity; }
        @Override public boolean canFill() { return canFill; }
        @Override public boolean canDrain() { return canDrain; }
        @Override public boolean canFillFluidType(FluidStack fluidStack) { return canFill; }
        @Override public boolean canDrainFluidType(FluidStack fluidStack) { return canDrain; }
    }

    public static class FluidTankPropertiesWrapper implements IFluidTankProperties {
        private final net.minecraftforge.fluids.IFluidTank tank;

        public FluidTankPropertiesWrapper(net.minecraftforge.fluids.IFluidTank tank) {
            this.tank = tank;
        }

        @Nullable @Override public FluidStack getContents() {
            if (tank == null) return null;
            FluidStack stack = tank.getFluid();
            return stack == null || stack.isEmpty() ? null : stack.copy();
        }
        @Override public int getCapacity() { return tank != null ? tank.getCapacity() : 0; }
        @Override public boolean canFill() { return tank != null; }
        @Override public boolean canDrain() { return tank != null; }
        @Override public boolean canFillFluidType(FluidStack fluidStack) {
            return tank != null && fluidStack != null && tank.isFluidValid(fluidStack);
        }
        @Override public boolean canDrainFluidType(FluidStack fluidStack) {
            FluidStack contents = getContents();
            return contents != null && fluidStack != null && contents.isFluidEqual(fluidStack);
        }
    }

    public static class LegacyFluid extends net.minecraft.fluid.EmptyFluid {
        private final String fluidName;
        private final net.minecraftforge.fluids.FluidAttributes attributes;
        protected net.minecraft.block.Block block;
        private int color = 0xFFFFFFFF;

        private static ResourceLocation normalizeFluidTex(ResourceLocation rl) {
            if (rl == null) return null;
            String p = rl.getPath();
            if (p.startsWith("blocks/")) return new ResourceLocation(rl.getNamespace(), "block/" + p.substring("blocks/".length()));
            if (p.startsWith("items/")) return new ResourceLocation(rl.getNamespace(), "item/" + p.substring("items/".length()));
            return rl;
        }

        public LegacyFluid(String fluidName, ResourceLocation still, ResourceLocation flowing) {
            this.fluidName = fluidName;
            this.attributes = net.minecraftforge.fluids.FluidAttributes.builder(normalizeFluidTex(still), normalizeFluidTex(flowing)).build(this);
            String ns = (still != null && !"minecraft".equals(still.getNamespace()))
                ? still.getNamespace()
                : (net.minecraftforge.fml.ModLoadingContext.get() != null ? net.minecraftforge.fml.ModLoadingContext.get().getActiveNamespace() : "minecraft");
            if (ns == null || ns.isEmpty()) ns = "minecraft";
            String cleanPath = fluidName == null ? "fluid" : fluidName.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9/._-]", "_");
            if (cleanPath.contains(":")) cleanPath = cleanPath.substring(cleanPath.indexOf(':') + 1);
            this.setRegistryName(new ResourceLocation(ns, cleanPath));
            FluidRegistry.queueNativeFluid(this);
        }
        public LegacyFluid(String fluidName, ResourceLocation still, ResourceLocation flowing, java.awt.Color color) {
            this(fluidName, still, flowing);
            if (color != null) this.color = color.getRGB();
        }
        public LegacyFluid setLuminosity(int v) { return this; }
        public LegacyFluid setDensity(int v) { return this; }
        public LegacyFluid setViscosity(int v) { return this; }
        public LegacyFluid setTemperature(int v) { return this; }
        public LegacyFluid setGaseous(boolean v) { return this; }
        public LegacyFluid setRarity(net.minecraft.item.Rarity r) { return this; }
        public LegacyFluid setUnlocalizedName(String n) { return this; }
        public LegacyFluid setEmptySound(net.minecraft.util.SoundEvent s) { return this; }
        public LegacyFluid setFillSound(net.minecraft.util.SoundEvent s) { return this; }
        public LegacyFluid setColor(int c) { this.color = c; return this; }
        public net.minecraft.fluid.Fluid setBlock(net.minecraft.block.Block b) { this.block = b; return this; }
        public String getUnlocalizedName() { return "fluid." + (fluidName == null ? "fluid" : fluidName); }
        public String getUnlocalizedName(net.minecraftforge.fluids.FluidStack stack) { return getUnlocalizedName(); }
        public String getLocalizedName(net.minecraftforge.fluids.FluidStack stack) { return getUnlocalizedName(); }
        public int getColor() { return this.color; }
        public int getColor(net.minecraftforge.fluids.FluidStack stack) { return this.color; }
        public int getColor(@javax.annotation.Nullable net.minecraft.world.IBlockDisplayReader world, @javax.annotation.Nullable net.minecraft.util.math.BlockPos pos) { return this.color; }
        public String getName() { return fluidName; }
        @Override
        protected boolean isEmpty() { return false; }
        @Override
        public boolean isSource(net.minecraft.fluid.FluidState state) { return true; }
        @Override
        public int getLevel(net.minecraft.fluid.FluidState state) { return 8; }
        @Override
        protected net.minecraftforge.fluids.FluidAttributes createAttributes() { return attributes; }
    }

    public static final class FluidTankInfo {
        @Nullable public final FluidStack fluid;
        public final int capacity;
        public FluidTankInfo(@Nullable FluidStack fluid, int capacity) {
            this.fluid = fluid;
            this.capacity = capacity;
        }
    }

    public static final class FluidRegistry {
        private FluidRegistry() {}
        public static final Fluid WATER = Fluids.WATER;
        public static final Fluid LAVA = Fluids.LAVA;
        private static final java.util.Map<String, Fluid> LEGACY_FLUIDS = new java.util.concurrent.ConcurrentHashMap<>();
        private static final java.util.Set<Fluid> BUCKET_FLUIDS = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

        public static void enableUniversalBucket() {}

        @SuppressWarnings({"unchecked", "rawtypes"})
        static void queueNativeFluid(Fluid fluid) {
            if (fluid == null || fluid.getRegistryName() == null) return;
            synchronized (System.getProperties()) {
                Object existing = System.getProperties().get("modporter.1165.queuedFluids");
                java.util.List list;
                if (existing instanceof java.util.List) {
                    list = (java.util.List) existing;
                } else {
                    list = java.util.Collections.synchronizedList(new java.util.ArrayList());
                    System.getProperties().put("modporter.1165.queuedFluids", list);
                }
                list.add(fluid);
            }
        }

        public static boolean registerFluid(Fluid fluid) {
            if (fluid == null) return false;
            String name = fluid instanceof LegacyFluid ? ((LegacyFluid) fluid).getName() : getFluidName(fluid);
            LEGACY_FLUIDS.put(name, fluid);
            queueNativeFluid(fluid);
            return true;
        }

        public static java.util.Map<String, Fluid> getRegisteredFluids() {
            java.util.Map<String, Fluid> out = new java.util.LinkedHashMap<>(LEGACY_FLUIDS);
            for (Fluid f : ForgeRegistries.FLUIDS) {
                ResourceLocation rl = f.getRegistryName();
                if (rl != null) out.putIfAbsent(rl.toString(), f);
            }
            return java.util.Collections.unmodifiableMap(out);
        }

        @Nullable
        public static Fluid getFluid(String fluidName) {
            if (fluidName == null) return null;
            Fluid legacy = LEGACY_FLUIDS.get(fluidName);
            if (legacy != null) return legacy;
            ResourceLocation rl = ResourceLocation.tryCreate(fluidName.contains(":") ? fluidName : "minecraft:" + fluidName);
            return rl != null ? ForgeRegistries.FLUIDS.getValue(rl) : null;
        }

        public static String getFluidName(Fluid fluid) {
            if (fluid instanceof LegacyFluid) return ((LegacyFluid) fluid).getName();
            if (fluid == null || fluid.getRegistryName() == null) return "";
            return fluid.getRegistryName().toString();
        }

        public static String getDefaultFluidName(Fluid fluid) {
            return getFluidName(fluid);
        }

        @Nullable
        public static Fluid lookupFluidForBlock(@Nullable net.minecraft.block.Block block) {
            if (block instanceof BlockFluidClassic) return ((BlockFluidClassic) block).getFluid();
            if (block instanceof net.minecraft.block.FlowingFluidBlock) return ((net.minecraft.block.FlowingFluidBlock) block).getFluid();
            return null;
        }

        public static boolean isFluidRegistered(String fluidName) {
            return getFluid(fluidName) != null;
        }

        public static boolean addBucketForFluid(Fluid fluid) {
            if (fluid == null) return false;
            BUCKET_FLUIDS.add(fluid);
            return true;
        }

        public static java.util.Set<Fluid> getBucketFluids() {
            return java.util.Collections.unmodifiableSet(BUCKET_FLUIDS);
        }

        public static boolean isUniversalBucketEnabled() {
            return true;
        }

        @Nullable
        public static FluidStack getFluidStack(String fluidName, int amount) {
            Fluid f = getFluid(fluidName);
            if (f == null || f == Fluids.EMPTY || ForgeRegistries.FLUIDS.getKey(f) == null) return null;
            return new FluidStack(f, amount);
        }
    }

    public static FluidStack createFluidStack(@Nullable Fluid fluid, int amount) {
        if (fluid == null || fluid == Fluids.EMPTY || amount <= 0 || ForgeRegistries.FLUIDS.getKey(fluid) == null) {
            return FluidStack.EMPTY;
        }
        return new FluidStack(fluid, amount);
    }

    public static FluidStack createFluidStack(@Nullable Fluid fluid, int amount, @Nullable net.minecraft.nbt.CompoundNBT tag) {
        if (fluid == null || fluid == Fluids.EMPTY || amount <= 0 || ForgeRegistries.FLUIDS.getKey(fluid) == null) {
            return FluidStack.EMPTY;
        }
        return new FluidStack(fluid, amount, tag);
    }

    public static FluidStack createFluidStack(@Nullable FluidStack stack, int amount) {
        if (stack == null || stack.isEmpty() || amount <= 0) {
            return FluidStack.EMPTY;
        }
        return new FluidStack(stack, amount);
    }

    public static <T extends net.minecraft.fluid.Fluid> T setFluidBlock(T fluid, @Nullable net.minecraft.block.Block block) {
        return fluid;
    }

    public static IFluidTankProperties[] getTankProperties(net.minecraftforge.fluids.capability.IFluidHandler handler) {
        if (handler == null) return new IFluidTankProperties[0];
        int tanks = handler.getTanks();
        IFluidTankProperties[] out = new IFluidTankProperties[tanks];
        for (int i = 0; i < tanks; i++) {
            final int idx = i;
            out[i] = new IFluidTankProperties() {
                @Nullable @Override public FluidStack getContents() {
                    FluidStack fs = handler.getFluidInTank(idx);
                    return fs.isEmpty() ? null : fs;
                }
                @Override public int getCapacity() { return handler.getTankCapacity(idx); }
                @Override public boolean canFill() { return true; }
                @Override public boolean canDrain() { return true; }
                @Override public boolean canFillFluidType(FluidStack fluidStack) { return handler.isFluidValid(idx, fluidStack); }
                @Override public boolean canDrainFluidType(FluidStack fluidStack) { return true; }
            };
        }
        return out;
    }

    public static class BlockFluidClassic extends net.minecraft.block.Block {
        public static final net.minecraft.state.IntegerProperty LEVEL = net.minecraft.state.properties.BlockStateProperties.LEVEL_0_15;
        @Nullable protected final Fluid definedFluid;
        protected net.minecraftforge.fluids.FluidStack stack = net.minecraftforge.fluids.FluidStack.EMPTY;
        protected int quantaPerBlock = 8;
        protected int density = 1000;
        protected int densityDir = -1;
        protected int temperature = 300;
        protected int tickRate = 30;

        protected final java.util.Map<net.minecraft.block.Block, Boolean> displacements = new java.util.HashMap<>();

        public BlockFluidClassic(@Nullable Fluid fluid, net.minecraft.block.material.Material material) {
            this(fluid, net.minecraft.block.AbstractBlock.Properties.create(material).doesNotBlockMovement().hardnessAndResistance(100.0F).noDrops());
        }

        public BlockFluidClassic(@Nullable Fluid fluid, net.minecraft.block.material.Material material, net.minecraft.block.material.MaterialColor color) {
            this(fluid, net.minecraft.block.AbstractBlock.Properties.create(material, color).doesNotBlockMovement().hardnessAndResistance(100.0F).noDrops());
        }

        public BlockFluidClassic(@Nullable Fluid fluid, net.minecraft.block.AbstractBlock.Properties props) {
            super(props);
            this.definedFluid = fluid;
            if (fluid != null) {
                this.stack = new net.minecraftforge.fluids.FluidStack(fluid, net.minecraftforge.fluids.FluidAttributes.BUCKET_VOLUME);
            }
            this.setDefaultState(this.stateContainer.getBaseState().with(LEVEL, 0));
        }

        @Override
        protected void fillStateContainer(net.minecraft.state.StateContainer.Builder<net.minecraft.block.Block, net.minecraft.block.BlockState> builder) {
            super.fillStateContainer(builder);
            builder.add(LEVEL);
        }

        @Nullable
        public Fluid getFluid() {
            return this.definedFluid;
        }

        @Override
        public net.minecraft.fluid.FluidState getFluidState(net.minecraft.block.BlockState state) {
            return this.definedFluid != null ? this.definedFluid.getDefaultState() : super.getFluidState(state);
        }

        public boolean isSourceBlock(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
            net.minecraft.block.BlockState state = world.getBlockState(pos);
            return state.getBlock() == this && state.hasProperty(LEVEL) && state.get(LEVEL) == 0;
        }

        public int getQuantaValue(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
            net.minecraft.block.BlockState state = world.getBlockState(pos);
            if (state.isAir(world, pos)) return 0;
            if (state.getBlock() != this) return -1;
            int level = state.hasProperty(LEVEL) ? state.get(LEVEL) : 0;
            return Math.max(1, this.quantaPerBlock - level);
        }

        public int getQuantaValueBelow(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos, int belowThis) {
            int q = getQuantaValue(world, pos);
            return q < 0 || q >= belowThis ? -1 : q;
        }

        public int getQuantaValueAbove(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos, int aboveThis) {
            int q = getQuantaValue(world, pos);
            return q < 0 || q <= aboveThis ? -1 : q;
        }

        public float getQuantaPercentage(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
            int q = getQuantaValue(world, pos);
            return q <= 0 ? 0.0F : (float) q / (float) Math.max(1, this.quantaPerBlock);
        }

        protected int getLargerQuanta(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos, int compare) {
            int q = getQuantaValue(world, pos);
            return q <= 0 ? compare : Math.max(q, compare);
        }

        protected boolean causesDownwardCurrent(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos, net.minecraft.util.Direction face) {
            net.minecraft.block.BlockState state = world.getBlockState(pos);
            net.minecraft.block.Block block = state.getBlock();
            if (block == this) return false;
            if (face == net.minecraft.util.Direction.UP) return true;
            return state.getMaterial() != net.minecraft.block.material.Material.ICE && state.isSolid();
        }

        protected boolean isFlowingVertically(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
            net.minecraft.block.BlockState state = world.getBlockState(pos.up(this.densityDir));
            return state.getBlock() == this || (state.getFluidState().isSource() && canFlowInto(world, pos.up(this.densityDir)));
        }

        protected boolean[] getOptimalFlowDirections(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos) {
            boolean[] dir = new boolean[4];
            for (int i = 0; i < 4; i++) {
                net.minecraft.util.Direction d = net.minecraft.util.Direction.byHorizontalIndex(i);
                dir[i] = canFlowInto(world, pos.offset(d));
            }
            return dir;
        }

        public net.minecraft.util.math.vector.Vector3d getFlowVector(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
            double vx = 0.0D;
            double vy = 0.0D;
            double vz = 0.0D;
            int decay = Math.max(0, this.quantaPerBlock - Math.max(0, getQuantaValue(world, pos)));
            for (net.minecraft.util.Direction side : net.minecraft.util.Direction.Plane.HORIZONTAL) {
                net.minecraft.util.math.BlockPos sidePos = pos.offset(side);
                int other = getQuantaValue(world, sidePos);
                if (other >= 0) {
                    int diff = (this.quantaPerBlock - other) - decay;
                    if (diff != 0) {
                        vx += side.getXOffset() * diff;
                        vz += side.getZOffset() * diff;
                    }
                }
            }
            net.minecraft.util.math.vector.Vector3d vec = new net.minecraft.util.math.vector.Vector3d(vx, vy, vz);
            return vec.lengthSquared() > 0.0D ? vec.normalize() : vec;
        }

        public float getFluidHeightForRender(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos, net.minecraft.block.BlockState up) {
            if (up.getBlock() == this) return 1.0F;
            return Math.min(1.0F, Math.max(0.0F, getQuantaPercentage(world, pos) * 0.8888889F));
        }

        public net.minecraft.util.math.vector.Vector3d modifyAcceleration(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, net.minecraft.entity.Entity entity, net.minecraft.util.math.vector.Vector3d vec) {
            return vec.add(getFlowVector(world, pos));
        }

        protected void flowIntoBlock(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, int meta) {
            if (meta >= 0 && displaceIfPossible(world, pos)) {
                int clamped = Math.max(0, Math.min(15, meta));
                world.setBlockState(pos, this.getDefaultState().with(LEVEL, clamped), 3);
            }
        }

        public boolean canDisplace(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
            net.minecraft.block.BlockState state = world.getBlockState(pos);
            if (state.getBlock() == this) return false;
            Boolean override = this.displacements.get(state.getBlock());
            if (override != null) return override;
            return state.isAir(world, pos) || state.getMaterial().isReplaceable();
        }

        protected boolean canFlowInto(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
            return this.canDisplace(world, pos);
        }

        public boolean displaceIfPossible(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos) {
            if (!this.canDisplace(world, pos)) return false;
            if (!world.isRemote) {
                world.destroyBlock(pos, true);
            }
            return true;
        }

        public BlockFluidClassic setQuantaPerBlock(int quantaPerBlock) { this.quantaPerBlock = Math.max(1, quantaPerBlock); return this; }
        public BlockFluidClassic setDensity(int density) { this.density = density; this.densityDir = density < 0 ? 1 : -1; return this; }
        public BlockFluidClassic setTemperature(int temperature) { this.temperature = temperature; return this; }
        public BlockFluidClassic setTickRate(int tickRate) { this.tickRate = Math.max(1, tickRate); return this; }
        public int place(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, net.minecraftforge.fluids.FluidStack fluidStack, boolean doPlace) { return 0; }
        public net.minecraftforge.fluids.FluidStack drain(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, boolean doDrain) { return net.minecraftforge.fluids.FluidStack.EMPTY; }
        public net.minecraftforge.fluids.FluidStack drain(net.minecraft.world.World world, net.minecraft.util.math.BlockPos pos, net.minecraftforge.fluids.capability.IFluidHandler.FluidAction action) {
            return drain(world, pos, action == net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE);
        }
        public int getMaxRenderHeightMeta() { return 0; }
        public static int getDensity(net.minecraft.world.IBlockReader world, net.minecraft.util.math.BlockPos pos) {
            net.minecraft.block.BlockState state = world.getBlockState(pos);
            if (state.getBlock() instanceof BlockFluidClassic) return ((BlockFluidClassic) state.getBlock()).density;
            net.minecraft.fluid.FluidState fs = state.getFluidState();
            return !fs.isEmpty() ? fs.getFluid().getAttributes().getDensity() : 1000;
        }
    }

    public static class UniversalBucket extends net.minecraft.item.Item {
        private final int capacity;
        private final net.minecraft.item.ItemStack empty;
        private final boolean nbtSensitive;

        public UniversalBucket() {
            this(net.minecraftforge.fluids.FluidAttributes.BUCKET_VOLUME, net.minecraft.item.ItemStack.EMPTY, false);
        }

        public UniversalBucket(int capacity, net.minecraft.item.ItemStack empty, boolean nbtSensitive) {
            super(new net.minecraft.item.Item.Properties().maxStackSize(16));
            this.capacity = capacity;
            this.empty = empty != null ? empty : net.minecraft.item.ItemStack.EMPTY;
            this.nbtSensitive = nbtSensitive;
        }

        public int getCapacity() { return this.capacity; }
        public net.minecraft.item.ItemStack getEmpty() { return this.empty; }
        public boolean isNbtSensitive() { return this.nbtSensitive; }

        @Nullable
        public net.minecraftforge.fluids.FluidStack getFluid(net.minecraft.item.ItemStack container) {
            return net.minecraftforge.fluids.FluidUtil.getFluidContained(container).orElse(null);
        }

        @Override
        public net.minecraftforge.common.capabilities.ICapabilityProvider initCapabilities(net.minecraft.item.ItemStack stack, @Nullable net.minecraft.nbt.CompoundNBT nbt) {
            return new net.minecraftforge.fluids.capability.templates.FluidHandlerItemStackSimple(stack, this.capacity);
        }

        @Override
        public net.minecraft.util.ActionResult<net.minecraft.item.ItemStack> onItemRightClick(net.minecraft.world.World world, net.minecraft.entity.player.PlayerEntity player, net.minecraft.util.Hand hand) {
            net.minecraft.item.ItemStack stack = player.getHeldItem(hand);
            net.minecraftforge.fluids.FluidStack fluidStack = getFluid(stack);
            if (fluidStack == null || fluidStack.isEmpty()) {
                return net.minecraft.util.ActionResult.resultPass(stack);
            }
            net.minecraft.util.math.RayTraceResult ray = rayTrace(world, player, net.minecraft.util.math.RayTraceContext.FluidMode.NONE);
            if (ray.getType() != net.minecraft.util.math.RayTraceResult.Type.BLOCK) {
                return net.minecraft.util.ActionResult.resultPass(stack);
            }
            net.minecraft.util.math.BlockRayTraceResult blockRay = (net.minecraft.util.math.BlockRayTraceResult) ray;
            net.minecraft.util.math.BlockPos pos = blockRay.getPos().offset(blockRay.getFace());
            net.minecraftforge.fluids.FluidActionResult res = net.minecraftforge.fluids.FluidUtil.tryPlaceFluid(player, world, hand, pos, stack, fluidStack);
            return res.isSuccess() ? net.minecraft.util.ActionResult.resultSuccess(res.getResult()) : net.minecraft.util.ActionResult.resultPass(stack);
        }

        public static net.minecraft.item.ItemStack getFilledBucket(UniversalBucket item, Fluid fluid) {
            net.minecraft.item.ItemStack stack = new net.minecraft.item.ItemStack(item);
            net.minecraftforge.fluids.capability.IFluidHandlerItem handler = stack.getCapability(
                net.minecraftforge.fluids.capability.CapabilityFluidHandler.FLUID_HANDLER_ITEM_CAPABILITY,
                null
            ).orElse(null);
            if (handler != null) {
                handler.fill(new net.minecraftforge.fluids.FluidStack(fluid, item.getCapacity()), net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE);
                return handler.getContainer();
            }
            return stack;
        }
    }

    public static net.minecraftforge.fluids.FluidStack nonNullFluidStack(@javax.annotation.Nullable net.minecraftforge.fluids.FluidStack stack) {
        return stack != null ? stack : net.minecraftforge.fluids.FluidStack.EMPTY;
    }
}
"""

    private fun renderLegacyRegistries(pkg: String): String = """package $pkg;

import java.util.Iterator;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.block.Block;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.item.Item;
import net.minecraft.potion.Effect;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.SoundEvent;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.IForgeRegistryEntry;

/**
 * Zero-reflection wrapper presenting 1.12.2 RegistryNamespaced views over Forge 1.16.5 IForgeRegistry.
 */
public final class ModporterLegacyRegistries {
    private ModporterLegacyRegistries() {}

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static final class RegistryNamespaced<K, V> implements Iterable<V> {
        private final IForgeRegistry<?> delegate;
        public RegistryNamespaced(IForgeRegistry<?> delegate) { this.delegate = delegate; }
        public Set<ResourceLocation> getKeys() { return delegate.getKeys(); }
        @Nullable public V getObject(K key) {
            // The old item registry returns null for missing optional dependencies.
            // Forge 36 can return its default entry for the same lookup.
            if (!(key instanceof ResourceLocation)) return null;
            if (delegate == ForgeRegistries.ITEMS && !delegate.containsKey((ResourceLocation) key)) return null;
            return (V) delegate.getValue((ResourceLocation) key);
        }
        public boolean containsKey(K key) {
            return key instanceof ResourceLocation && delegate.containsKey((ResourceLocation) key);
        }
        @Nullable public ResourceLocation getNameForObject(V value) {
            return value instanceof IForgeRegistryEntry ? ((IForgeRegistry) delegate).getKey((IForgeRegistryEntry) value) : null;
        }
        @Nullable public V getObjectById(int id) {
            if (delegate instanceof net.minecraftforge.registries.ForgeRegistry<?>) {
                return (V) ((net.minecraftforge.registries.ForgeRegistry<?>) delegate).getValue(id);
            }
            int i = 0;
            for (Object v : delegate.getValues()) {
                if (i++ == id) return (V) v;
            }
            return null;
        }
        public int getIDForObject(@Nullable V value) {
            if (value == null) return -1;
            if (delegate instanceof net.minecraftforge.registries.ForgeRegistry<?>) {
                return ((net.minecraftforge.registries.ForgeRegistry) delegate).getID((IForgeRegistryEntry) value);
            }
            int i = 0;
            for (Object v : delegate.getValues()) {
                if (v == value) return i;
                i++;
            }
            return -1;
        }
        @Nullable
        public V getRandomObject(java.util.Random rand) {
            java.util.Collection<?> vals = delegate.getValues();
            if (vals.isEmpty()) return null;
            int idx = rand.nextInt(vals.size());
            int i = 0;
            for (Object v : vals) {
                if (i++ == idx) return (V) v;
            }
            return null;
        }
        @Override public Iterator<V> iterator() { return (Iterator<V>) delegate.iterator(); }
    }

    public static RegistryNamespaced<ResourceLocation, Block> blocks() {
        return new RegistryNamespaced<>(ForgeRegistries.BLOCKS);
    }

    public static RegistryNamespaced<ResourceLocation, Item> items() {
        return new RegistryNamespaced<>(ForgeRegistries.ITEMS);
    }

    public static RegistryNamespaced<ResourceLocation, Biome> biomes() {
        return new RegistryNamespaced<>(ForgeRegistries.BIOMES);
    }

    public static RegistryNamespaced<ResourceLocation, Enchantment> enchantments() {
        return new RegistryNamespaced<>(ForgeRegistries.ENCHANTMENTS);
    }

    public static RegistryNamespaced<ResourceLocation, Effect> potions() {
        return new RegistryNamespaced<>(ForgeRegistries.POTIONS);
    }

    public static RegistryNamespaced<ResourceLocation, SoundEvent> sounds() {
        return new RegistryNamespaced<>(ForgeRegistries.SOUND_EVENTS);
    }

    public interface IRegistry<K, V> extends Iterable<V> {
        @Nullable
        V getObject(@Nullable K name);
        void putObject(K key, V value);
        Set<K> getKeys();
        default boolean containsKey(K key) {
            return getKeys().contains(key);
        }
    }

    public static <K, V> IRegistry<K, V> wrapMap(@Nullable final java.util.Map<K, V> map) {
        final java.util.Map<K, V> backing = map != null ? map : new java.util.HashMap<>();
        return new IRegistry<K, V>() {
            @Override
            @Nullable
            public V getObject(@Nullable K name) {
                return backing.get(name);
            }
            @Override
            public void putObject(K key, V value) {
                backing.put(key, value);
            }
            @Override
            public Set<K> getKeys() {
                return backing.keySet();
            }
            @Override
            public boolean containsKey(K key) {
                return backing.containsKey(key);
            }
            @Override
            public Iterator<V> iterator() {
                return backing.values().iterator();
            }
        };
    }

    @SuppressWarnings("unchecked")
    public static <K, V> IRegistry<K, V> wrapMap(@Nullable final java.util.Map<?, V> map, final Class<K> keyType) {
        final java.util.Map<Object, V> backing = map != null ? (java.util.Map<Object, V>) map : new java.util.HashMap<Object, V>();
        return new IRegistry<K, V>() {
            @Override
            @Nullable
            public V getObject(@Nullable K name) {
                return backing.get(name);
            }
            @Override
            public void putObject(K key, V value) {
                backing.put(key, value);
            }
            @Override
            public Set<K> getKeys() {
                java.util.Set<K> filtered = new java.util.LinkedHashSet<>();
                for (Object key : backing.keySet()) {
                    if (keyType.isInstance(key)) {
                        filtered.add(keyType.cast(key));
                    }
                }
                return filtered;
            }
            @Override
            public boolean containsKey(K key) {
                return backing.containsKey(key);
            }
            @Override
            public Iterator<V> iterator() {
                java.util.List<V> filtered = new java.util.ArrayList<>();
                for (java.util.Map.Entry<Object, V> entry : backing.entrySet()) {
                    if (keyType.isInstance(entry.getKey())) {
                        filtered.add(entry.getValue());
                    }
                }
                return filtered.iterator();
            }
        };
    }
}
"""

    private fun renderLegacyWorldCompat(pkg: String, includeProfilerHelpers: Boolean = false, dynamicDimensions: Boolean = false): String = """package $pkg;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.ICraftingRecipe;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.IRecipeSerializer;
import net.minecraft.item.crafting.IRecipeType;
import net.minecraft.util.Direction;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.server.ServerWorld;
import net.minecraftforge.registries.ForgeRegistryEntry;

/**
 * Compilation-preserving 1.16.5 adapters for legacy 1.12.2 worldgen, recipe factory, cartesian, and tracker types.
 */
public final class ModporterLegacyWorldCompat {
    private ModporterLegacyWorldCompat() {}

    public static double MAX_ENTITY_RADIUS = 2.0D;
    public static final ThreadLocal<PlayerEntity> BLOCK_HARVESTERS = new ThreadLocal<>();

    public static boolean cannotAttach(@Nullable net.minecraft.block.Block block) {
        return block instanceof net.minecraft.block.LeavesBlock
            || block instanceof net.minecraft.block.ShulkerBoxBlock
            || block == net.minecraft.block.Blocks.BARRIER
            || block == net.minecraft.block.Blocks.CARVED_PUMPKIN
            || block == net.minecraft.block.Blocks.JACK_O_LANTERN
            || block == net.minecraft.block.Blocks.MELON
            || block == net.minecraft.block.Blocks.PUMPKIN;
    }

    private static final ThreadLocal<java.util.IdentityHashMap<Object, java.util.IdentityHashMap<net.minecraft.item.ItemStack, Boolean>>> ACTIVE_ITEM_SET_DAMAGE =
        ThreadLocal.withInitial(java.util.IdentityHashMap::new);

    public static boolean enterItemSetDamage(@Nullable Object ownerKey, @Nullable net.minecraft.item.ItemStack stack) {
        if (ownerKey == null || stack == null) return true;
        java.util.IdentityHashMap<Object, java.util.IdentityHashMap<net.minecraft.item.ItemStack, Boolean>> outer = ACTIVE_ITEM_SET_DAMAGE.get();
        java.util.IdentityHashMap<net.minecraft.item.ItemStack, Boolean> stacks = outer.computeIfAbsent(ownerKey, k -> new java.util.IdentityHashMap<>());
        return stacks.put(stack, Boolean.TRUE) == null;
    }

    public static void exitItemSetDamage(@Nullable Object ownerKey, @Nullable net.minecraft.item.ItemStack stack) {
        if (ownerKey == null || stack == null) return;
        java.util.IdentityHashMap<Object, java.util.IdentityHashMap<net.minecraft.item.ItemStack, Boolean>> outer = ACTIVE_ITEM_SET_DAMAGE.get();
        java.util.IdentityHashMap<net.minecraft.item.ItemStack, Boolean> stacks = outer.get(ownerKey);
        if (stacks != null) {
            stacks.remove(stack);
            if (stacks.isEmpty()) outer.remove(ownerKey);
        }
    }

    public static double setEntityPosX(Entity entity, double x) {
        if (entity != null) entity.setRawPosition(x, entity.getPosY(), entity.getPosZ());
        return x;
    }

    public static double setEntityPosY(Entity entity, double y) {
        if (entity != null) entity.setRawPosition(entity.getPosX(), y, entity.getPosZ());
        return y;
    }

    public static double setEntityPosZ(Entity entity, double z) {
        if (entity != null) entity.setRawPosition(entity.getPosX(), entity.getPosY(), z);
        return z;
    }

    public static double setEntityMotionX(Entity entity, double mx) {
        if (entity != null) entity.setMotion(mx, entity.getMotion().y, entity.getMotion().z);
        return mx;
    }

    public static double setEntityMotionY(Entity entity, double my) {
        if (entity != null) entity.setMotion(entity.getMotion().x, my, entity.getMotion().z);
        return my;
    }

    public static double setEntityMotionZ(Entity entity, double mz) {
        if (entity != null) entity.setMotion(entity.getMotion().x, entity.getMotion().y, mz);
        return mz;
    }

    public static boolean setEntityOnGround(Entity entity, boolean onGround) {
        if (entity != null) entity.setOnGround(onGround);
        return onGround;
    }

    public static net.minecraft.util.Direction getDirectionFromEntityLiving(net.minecraft.util.math.BlockPos pos, net.minecraft.entity.LivingEntity placer) {
        if (pos == null || placer == null) return net.minecraft.util.Direction.NORTH;
        if (Math.abs(placer.getPosX() - ((double) pos.getX() + 0.5D)) < 2.0D && Math.abs(placer.getPosZ() - ((double) pos.getZ() + 0.5D)) < 2.0D) {
            double d0 = placer.getPosY() + (double) placer.getEyeHeight();
            if (d0 - (double) pos.getY() > 2.0D) return net.minecraft.util.Direction.UP;
            if ((double) pos.getY() - d0 > 0.0D) return net.minecraft.util.Direction.DOWN;
        }
        return placer.getHorizontalFacing().getOpposite();
    }

    public static double calculateXOffset(AxisAlignedBB box, AxisAlignedBB other, double offsetX) {
        if (other.maxY > box.minY && other.minY < box.maxY && other.maxZ > box.minZ && other.minZ < box.maxZ) {
            if (offsetX > 0.0D && other.maxX <= box.minX) {
                double d1 = box.minX - other.maxX;
                if (d1 < offsetX) offsetX = d1;
            } else if (offsetX < 0.0D && other.minX >= box.maxX) {
                double d0 = box.maxX - other.minX;
                if (d0 > offsetX) offsetX = d0;
            }
        }
        return offsetX;
    }

    public static double calculateYOffset(AxisAlignedBB box, AxisAlignedBB other, double offsetY) {
        if (other.maxX > box.minX && other.minX < box.maxX && other.maxZ > box.minZ && other.minZ < box.maxZ) {
            if (offsetY > 0.0D && other.maxY <= box.minY) {
                double d1 = box.minY - other.maxY;
                if (d1 < offsetY) offsetY = d1;
            } else if (offsetY < 0.0D && other.minY >= box.maxY) {
                double d0 = box.maxY - other.minY;
                if (d0 > offsetY) offsetY = d0;
            }
        }
        return offsetY;
    }

    public static double calculateZOffset(AxisAlignedBB box, AxisAlignedBB other, double offsetZ) {
        if (other.maxX > box.minX && other.minX < box.maxX && other.maxY > box.minY && other.minY < box.maxY) {
            if (offsetZ > 0.0D && other.maxZ <= box.minZ) {
                double d1 = box.minZ - other.maxZ;
                if (d1 < offsetZ) offsetZ = d1;
            } else if (offsetZ < 0.0D && other.minZ >= box.maxZ) {
                double d0 = box.maxZ - other.minZ;
                if (d0 > offsetZ) offsetZ = d0;
            }
        }
        return offsetZ;
    }

    public static void updateEntityWithOptionalForce(@Nullable World world, @Nullable Entity entity, boolean force) {
        if (world instanceof ServerWorld && entity != null) {
            ((ServerWorld) world).chunkCheck(entity);
        }
    }

    @Nullable
    public static net.minecraft.tileentity.TileEntity createTileEntity(@Nullable World world, @Nullable net.minecraft.nbt.CompoundNBT nbt) {
        if (nbt == null) return null;
        BlockPos pos = new BlockPos(nbt.getInt("x"), nbt.getInt("y"), nbt.getInt("z"));
        net.minecraft.block.BlockState state = world != null ? world.getBlockState(pos) : net.minecraft.block.Blocks.AIR.getDefaultState();
        net.minecraft.tileentity.TileEntity te = net.minecraft.tileentity.TileEntity.readTileEntity(state, nbt);
        if (te != null && world != null) te.setWorldAndPos(world, pos);
        return te;
    }

    private static final java.util.Map<Class<?>, ResourceLocation> TILE_CLASS_KEY_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    public static ResourceLocation getTileEntityKey(@Nullable Class<? extends net.minecraft.tileentity.TileEntity> tileClass) {
        if (tileClass == null) return new ResourceLocation("minecraft", "unknown");
        ResourceLocation cached = TILE_CLASS_KEY_CACHE.get(tileClass);
        if (cached != null) return cached;
        for (net.minecraft.tileentity.TileEntityType<?> teType : net.minecraftforge.registries.ForgeRegistries.TILE_ENTITIES.getValues()) {
            try {
                net.minecraft.tileentity.TileEntity sample = teType.create();
                if (sample != null) {
                    ResourceLocation key = teType.getRegistryName();
                    if (key != null) TILE_CLASS_KEY_CACHE.putIfAbsent(sample.getClass(), key);
                }
            } catch (Throwable ignored) {}
        }
        ResourceLocation resolved = TILE_CLASS_KEY_CACHE.get(tileClass);
        return resolved != null ? resolved : new ResourceLocation("minecraft", tileClass.getSimpleName().toLowerCase(java.util.Locale.ROOT));
    }

    public static net.minecraft.block.Block getBlockById(int id) {
        return net.minecraft.util.registry.Registry.BLOCK.getByValue(id);
    }

    public static net.minecraft.world.biome.Biome getBiomeById(int id) {
        net.minecraft.world.biome.Biome biome = net.minecraft.util.registry.WorldGenRegistries.BIOME.getByValue(id);
        return biome != null ? biome : net.minecraft.world.biome.BiomeRegistry.PLAINS;
    }

    public static class NibbleArray {
        private final byte[] data;
        public NibbleArray() { this.data = new byte[2048]; }
        public NibbleArray(byte[] data) { this.data = data != null ? data : new byte[2048]; }
        public byte[] getData() { return data; }
        public int get(int x, int y, int z) {
            int idx = (y & 15) << 8 | (z & 15) << 4 | (x & 15);
            int b = data[idx >> 1] & 0xFF;
            return (idx & 1) == 0 ? (b & 0x0F) : (b >> 4);
        }
        public void set(int x, int y, int z, int val) {
            int idx = (y & 15) << 8 | (z & 15) << 4 | (x & 15);
            int i = idx >> 1;
            int prev = data[i] & 0xFF;
            data[i] = (byte) ((idx & 1) == 0 ? ((prev & 0xF0) | (val & 0x0F)) : ((prev & 0x0F) | ((val & 0x0F) << 4)));
        }
    }

    public static class BlockStateContainer {
        private final net.minecraft.world.chunk.ChunkSection section;
        public BlockStateContainer(net.minecraft.world.chunk.ChunkSection section) { this.section = section; }
        public net.minecraft.block.BlockState get(int x, int y, int z) {
            return section.getBlockState(x & 15, y & 15, z & 15);
        }
        public void set(int x, int y, int z, net.minecraft.block.BlockState state) {
            section.setBlockState(x & 15, y & 15, z & 15, state != null ? state : net.minecraft.block.Blocks.AIR.getDefaultState());
        }
    }

    public static class ExtendedBlockStorage {
        private final net.minecraft.world.chunk.ChunkSection section;
        private final int yBase;
        private final NibbleArray skyLight = new NibbleArray();
        private final NibbleArray blockLight = new NibbleArray();
        public int blockRefCount;
        public int tickRefCount;

        public ExtendedBlockStorage(int yBase, boolean storeSkylight) {
            this.yBase = yBase;
            this.section = new net.minecraft.world.chunk.ChunkSection(yBase);
        }

        public ExtendedBlockStorage(int yBase) {
            this(yBase, true);
        }

        public ExtendedBlockStorage(net.minecraft.world.chunk.ChunkSection existing) {
            this.section = existing != null ? existing : new net.minecraft.world.chunk.ChunkSection(0);
            this.yBase = this.section.getYLocation();
        }

        public net.minecraft.block.BlockState get(int x, int y, int z) {
            return section.getBlockState(x & 15, y & 15, z & 15);
        }

        public void set(int x, int y, int z, net.minecraft.block.BlockState state) {
            section.setBlockState(x & 15, y & 15, z & 15, state != null ? state : net.minecraft.block.Blocks.AIR.getDefaultState());
        }

        public BlockStateContainer getData() { return new BlockStateContainer(section); }
        public boolean isEmpty() { return section.isEmpty(); }
        public int getYLocation() { return yBase; }
        public void recalculateRefCounts() { section.recalculateRefCounts(); }
        public boolean getNeedsRandomTick() { return section.needsRandomTickAny(); }
        public boolean needsRandomTick() { return section.needsRandomTick(); }
        public net.minecraft.world.chunk.ChunkSection asChunkSection() { return section; }

        public void setSkyLight(int x, int y, int z, int value) { skyLight.set(x, y, z, value); }
        public int getSkyLight(int x, int y, int z) { return skyLight.get(x, y, z); }
        public NibbleArray getSkyLight() { return skyLight; }
        public void setBlockLight(int x, int y, int z, int value) { blockLight.set(x, y, z, value); }
        public int getBlockLight(int x, int y, int z) { return blockLight.get(x, y, z); }
        public NibbleArray getBlockLight() { return blockLight; }
    }

    public static abstract class LegacyDelegateWorld extends World {
        @Nullable protected final World modporterParentWorld;
        public final WorldProvider provider = new WorldProvider();
        protected final LegacyWorldInfo worldInfo;
        protected boolean findingSpawnPoint = false;
        private final long modporterSeed;

        protected LegacyDelegateWorld(@Nullable World parentWorld, boolean remote) {
            this(parentWorld, 0, remote);
        }

        protected LegacyDelegateWorld(@Nullable World parentWorld, int dimension, boolean remote) {
            super(
                new LegacyWorldInfo(null, "dummy-world"),
                dimensionKey(dimension),
                parentWorld != null ? parentWorld.getDimensionType() : net.minecraft.util.registry.DynamicRegistries.func_239770_b_().func_230520_a_().getValueForKey(net.minecraft.world.DimensionType.OVERWORLD),
                parentWorld != null ? parentWorld::getProfiler : () -> net.minecraft.profiler.EmptyProfiler.INSTANCE,
                remote,
                parentWorld != null && parentWorld.isDebug(),
                0L
            );
            this.modporterParentWorld = parentWorld;
            this.worldInfo = (LegacyWorldInfo) super.worldInfo;
            this.provider.setWorld(this);
            this.provider.setDimension(dimension);
            this.modporterSeed = 0L;
        }

        public long getSeed() { return this.modporterSeed; }
        public java.io.File getChunkSaveLocation() { return new java.io.File("."); }
        @Override public net.minecraft.world.biome.Biome getBiome(BlockPos pos) { return super.getBiome(pos); }

        private static net.minecraft.world.storage.ISpawnWorldInfo asSpawnWorldInfo(@Nullable net.minecraft.world.storage.IWorldInfo info) {
            if (info instanceof net.minecraft.world.storage.ISpawnWorldInfo) {
                return (net.minecraft.world.storage.ISpawnWorldInfo) info;
            }
            return new net.minecraft.world.storage.ISpawnWorldInfo() {
                @Override public void setSpawnX(int x) {}
                @Override public void setSpawnY(int y) {}
                @Override public void setSpawnZ(int z) {}
                @Override public void setSpawnAngle(float angle) {}
                @Override public int getSpawnX() { return info != null ? info.getSpawnX() : 0; }
                @Override public int getSpawnY() { return info != null ? info.getSpawnY() : 64; }
                @Override public int getSpawnZ() { return info != null ? info.getSpawnZ() : 0; }
                @Override public float getSpawnAngle() { return info != null ? info.getSpawnAngle() : 0.0F; }
                @Override public long getGameTime() { return info != null ? info.getGameTime() : 0L; }
                @Override public long getDayTime() { return info != null ? info.getDayTime() : 0L; }
                @Override public boolean isThundering() { return info != null && info.isThundering(); }
                @Override public boolean isRaining() { return info != null && info.isRaining(); }
                @Override public void setRaining(boolean raining) { if (info != null) info.setRaining(raining); }
                @Override public boolean isHardcore() { return info != null && info.isHardcore(); }
                @Override public net.minecraft.world.GameRules getGameRulesInstance() { return info != null ? info.getGameRulesInstance() : new net.minecraft.world.GameRules(); }
                @Override public net.minecraft.world.Difficulty getDifficulty() { return info != null ? info.getDifficulty() : net.minecraft.world.Difficulty.NORMAL; }
                @Override public boolean isDifficultyLocked() { return info != null && info.isDifficultyLocked(); }
            };
        }

        @Nullable public net.minecraft.world.chunk.AbstractChunkProvider createChunkProvider() { return null; }
        public boolean isBlockLoaded(BlockPos pos, boolean allowEmpty) { return modporterParentWorld != null && modporterParentWorld.isBlockLoaded(pos); }
        public boolean isChunkLoaded(int x, int z, boolean allowEmpty) { return true; }
        public boolean isSideSolid(BlockPos pos, Direction side, boolean _default) { return _default; }
        public float getLightBrightness(BlockPos pos) { return 1.0F; }
        public long getTotalWorldTime() { return modporterParentWorld != null ? modporterParentWorld.getGameTime() : 0L; }
        public long getWorldTime() { return modporterParentWorld != null ? modporterParentWorld.getDayTime() : 0L; }
        public int getCombinedLight(BlockPos pos, int lightValue) { return lightValue << 4; }
        @Nullable public net.minecraft.world.chunk.Chunk getChunkFromChunkCoords(int chunkX, int chunkZ) { return null; }
        public net.minecraft.world.biome.Biome getBiomeForCoordsBody(BlockPos pos) { return net.minecraft.util.registry.WorldGenRegistries.BIOME.getOrThrow(net.minecraft.world.biome.Biomes.PLAINS); }
        public int getLight(BlockPos pos, boolean checkNeighbors) { return 0; }
        public int getHeight(int x, int z) { return getSeaLevel(); }
        public int getChunksLowestHorizon(int x, int z) { return getSeaLevel(); }
        public BlockPos getPrecipitationHeight(BlockPos pos) { return pos; }
        public BlockPos getTopSolidOrLiquidBlock(BlockPos pos) { return pos; }
        public int getBlockLightOpacity(BlockPos pos) { return getBlockState(pos).getOpacity(this, pos); }

        @Override public long getGameTime() { return getTotalWorldTime(); }
        @Override public long getDayTime() { return getWorldTime(); }

        @Override public net.minecraft.world.chunk.Chunk getChunk(int chunkX, int chunkZ) {
            net.minecraft.world.chunk.Chunk c = getChunkFromChunkCoords(chunkX, chunkZ);
            return c != null ? c : (modporterParentWorld != null ? modporterParentWorld.getChunk(chunkX, chunkZ) : null);
        }

        @Override public net.minecraft.world.chunk.IChunk getChunk(int chunkX, int chunkZ, net.minecraft.world.chunk.ChunkStatus status, boolean load) {
            net.minecraft.world.chunk.Chunk c = getChunkFromChunkCoords(chunkX, chunkZ);
            if (c != null) return c;
            return modporterParentWorld != null ? modporterParentWorld.getChunk(chunkX, chunkZ, status, load) : null;
        }

        @Override public net.minecraft.world.chunk.AbstractChunkProvider getChunkProvider() {
            net.minecraft.world.chunk.AbstractChunkProvider p = createChunkProvider();
            return p != null ? p : (modporterParentWorld != null ? modporterParentWorld.getChunkProvider() : null);
        }

        @Override public float func_230487_a_(Direction direction, boolean shade) { return modporterParentWorld != null ? modporterParentWorld.func_230487_a_(direction, shade) : 1.0F; }
        @Override public net.minecraft.util.registry.DynamicRegistries func_241828_r() { return modporterParentWorld != null ? modporterParentWorld.func_241828_r() : net.minecraft.util.registry.DynamicRegistries.func_239770_b_(); }
        @Override @Nullable public Entity getEntityByID(int id) { return modporterParentWorld != null ? modporterParentWorld.getEntityByID(id) : null; }
        @Override @Nullable public net.minecraft.world.storage.MapData getMapData(String mapName) { return modporterParentWorld != null ? modporterParentWorld.getMapData(mapName) : null; }
        @Override public int getNextMapId() { return modporterParentWorld != null ? modporterParentWorld.getNextMapId() : 0; }
        @Override public net.minecraft.world.biome.Biome getNoiseBiomeRaw(int x, int y, int z) { return modporterParentWorld != null ? modporterParentWorld.getNoiseBiomeRaw(x, y, z) : net.minecraft.world.biome.BiomeRegistry.PLAINS; }
        @Override public net.minecraft.world.ITickList<net.minecraft.block.Block> getPendingBlockTicks() { return modporterParentWorld != null ? modporterParentWorld.getPendingBlockTicks() : net.minecraft.world.EmptyTickList.get(); }
        @Override public net.minecraft.world.ITickList<net.minecraft.fluid.Fluid> getPendingFluidTicks() { return modporterParentWorld != null ? modporterParentWorld.getPendingFluidTicks() : net.minecraft.world.EmptyTickList.get(); }
        @Override public List<? extends PlayerEntity> getPlayers() { return modporterParentWorld != null ? modporterParentWorld.getPlayers() : Collections.emptyList(); }
        @Override public net.minecraft.item.crafting.RecipeManager getRecipeManager() { return modporterParentWorld != null ? modporterParentWorld.getRecipeManager() : new net.minecraft.item.crafting.RecipeManager(); }
        @Override public net.minecraft.scoreboard.Scoreboard getScoreboard() { return modporterParentWorld != null ? modporterParentWorld.getScoreboard() : new net.minecraft.scoreboard.Scoreboard(); }
        @Override public net.minecraft.tags.ITagCollectionSupplier getTags() { return modporterParentWorld != null ? modporterParentWorld.getTags() : net.minecraft.tags.TagCollectionManager.getManager(); }
        @Override public void notifyBlockUpdate(BlockPos pos, net.minecraft.block.BlockState oldState, net.minecraft.block.BlockState newState, int flags) {}
        @Override public void playEvent(@Nullable PlayerEntity player, int type, BlockPos pos, int data) {}
        @Override public void playMovingSound(@Nullable PlayerEntity player, Entity entityIn, net.minecraft.util.SoundEvent eventIn, net.minecraft.util.SoundCategory categoryIn, float volume, float pitch) {}
        @Override public void playSound(@Nullable PlayerEntity player, double x, double y, double z, net.minecraft.util.SoundEvent soundIn, net.minecraft.util.SoundCategory category, float volume, float pitch) {}
        @Override public void registerMapData(net.minecraft.world.storage.MapData mapDataIn) {}
        @Override public void sendBlockBreakProgress(int breakerId, BlockPos pos, int progress) {}
    }

    public static class LegacyDelegateChunk extends net.minecraft.world.chunk.Chunk {
        public final int x;
        public final int z;
        public LegacyDelegateChunk(World worldIn, int chunkX, int chunkZ) {
            super(worldIn, new net.minecraft.util.math.ChunkPos(chunkX, chunkZ), createDefaultBiomeContainer(worldIn, chunkX, chunkZ));
            this.x = chunkX;
            this.z = chunkZ;
        }

        private static net.minecraft.world.biome.BiomeContainer createDefaultBiomeContainer(@Nullable World worldIn, int x, int z) {
            net.minecraft.util.IObjectIntIterable<net.minecraft.world.biome.Biome> reg = worldIn != null
                ? worldIn.func_241828_r().getRegistry(net.minecraft.util.registry.Registry.BIOME_KEY)
                : net.minecraft.util.registry.WorldGenRegistries.BIOME;
            // The int[] constructor is stripped on dedicated servers. The native
            // provider is already bound to this dimension when the chunk is built.
            if (worldIn instanceof ServerWorld) {
                return new net.minecraft.world.biome.BiomeContainer(reg, new net.minecraft.util.math.ChunkPos(x, z),
                    ((ServerWorld) worldIn).getChunkProvider().getChunkGenerator().getBiomeProvider());
            }
            return new net.minecraft.world.biome.BiomeContainer(reg, new int[net.minecraft.world.biome.BiomeContainer.BIOMES_SIZE]);
        }

        public net.minecraft.block.BlockState getBlockState(int x, int y, int z) {
            return (getWorld() != null && !(getWorld() instanceof LegacyDelegateWorld))
                ? getWorld().getBlockState(new BlockPos(x, y, z))
                : super.getBlockState(new BlockPos(x, y, z));
        }

        @Override public net.minecraft.block.BlockState getBlockState(BlockPos pos) {
            return getBlockState(pos.getX(), pos.getY(), pos.getZ());
        }

        public boolean isLoaded() { return true; }
        public boolean isAtLocation(int x, int z) { return x == this.x && z == this.z; }
        public int getHeightValue(int x, int z) { return 0; }
        protected void generateHeightMap() {}
        public void generateSkylightMap() {}
        public int getBlockLightOpacity(BlockPos pos) { return getBlockState(pos).getOpacity(getWorld(), pos); }
        public int getLightFor(net.minecraft.world.LightType type, BlockPos pos) { return type.defaultLightValue; }
        public void setLightFor(net.minecraft.world.LightType type, BlockPos pos, int value) {}
        public int getLightSubtracted(BlockPos pos, int amount) { return 0; }
        public boolean canSeeSky(BlockPos pos) { return false; }
        public void onLoad() {}
        public void onUnload() {}
        public void getEntitiesWithinAABBForEntity(@Nullable Entity entityIn, AxisAlignedBB aabb, List<Entity> listToFill, @Nullable com.google.common.base.Predicate<? super Entity> filter) {}
        public <T extends Entity> void getEntitiesOfTypeWithinAABB(Class<? extends T> entityClass, AxisAlignedBB aabb, List<T> listToFill, @Nullable com.google.common.base.Predicate<? super T> filter) {}
        public boolean needsSaving(boolean unused) { return false; }
    }

    public static final class Cartesian {
        private Cartesian() {}
        public static <T> Iterable<List<T>> cartesianProduct(Iterable<? extends Iterable<? extends T>> sets) {
            List<List<T>> result = new ArrayList<>();
            result.add(new ArrayList<>());
            for (Iterable<? extends T> set : sets) {
                List<List<T>> next = new ArrayList<>();
                for (List<T> prefix : result) {
                    for (T item : set) {
                        List<T> row = new ArrayList<>(prefix);
                        row.add(item);
                        next.add(row);
                    }
                }
                result = next;
            }
            return result;
        }
    }

    public static final class ReflectionHelper {
        private ReflectionHelper() {}
        @Nullable
        public static <T, E> T getPrivateValue(Class<? super E> classToAccess, @Nullable E instance, String... fieldNames) {
            return null;
        }
        @Nullable
        public static <R> R findField(Class<?> clazz, String... fieldNames) {
            return null;
        }
        @Nullable
        public static <R, E> R findMethod(Class<? super E> clazz, String methodName, @Nullable String methodObfName, Class<?>... parameterTypes) {
            return null;
        }
    }

    public static ItemStack getSmeltingResult(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return ItemStack.EMPTY;
        World w = null;
        net.minecraft.server.MinecraftServer srv = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
        if (srv != null) w = srv.getWorld(World.OVERWORLD);
        if (w == null && net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT) {
            w = net.minecraftforge.fml.DistExecutor.unsafeCallWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> ClientWorldAccess::get);
        }
        if (w == null) return ItemStack.EMPTY;
        return w.getRecipeManager()
            .getRecipe(IRecipeType.SMELTING, new net.minecraft.inventory.Inventory(stack), w)
            .map(r -> r.getRecipeOutput().copy())
            .orElse(ItemStack.EMPTY);
    }

    @Nullable
    public static net.minecraft.item.Item getItemByNameOrId(@Nullable String id) {
        if (id == null || id.isEmpty()) return null;
        ResourceLocation rl = ResourceLocation.tryCreate(id);
        if (rl == null || !net.minecraftforge.registries.ForgeRegistries.ITEMS.containsKey(rl)) return null;
        return net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(rl);
    }

    @Nullable
    public static net.minecraft.block.Block getBlockFromName(@Nullable String id) {
        if (id == null || id.isEmpty()) return null;
        ResourceLocation rl = ResourceLocation.tryCreate(id);
        if (rl == null || !net.minecraftforge.registries.ForgeRegistries.BLOCKS.containsKey(rl)) return null;
        return net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValue(rl);
    }

    public static <T extends Entity> List<T> getPlayers(
        @Nullable World world,
        Class<? extends T> playerType,
        @Nullable java.util.function.Predicate<? super T> filter
    ) {
        if (world == null || playerType == null) return Collections.emptyList();
        List<T> result = new ArrayList<>();
        for (net.minecraft.entity.player.PlayerEntity p : world.getPlayers()) {
            if (playerType.isInstance(p)) {
                T cast = playerType.cast(p);
                if (filter == null || filter.test(cast)) result.add(cast);
            }
        }
        return result;
    }

    public static class JsonContext {
        private final String modId;
        public JsonContext(String modId) { this.modId = modId; }
        public String getModId() { return modId; }
    }

    public interface IConditionFactory {
        BooleanSupplier parse(JsonContext context, JsonObject json);
    }

    public interface IRecipeFactory {
        IRecipe<?> parse(JsonContext context, JsonObject json);
    }

    public static abstract class LegacyRecipeBase implements ICraftingRecipe {
        private ResourceLocation registryName;
        public LegacyRecipeBase setRegistryName(@Nullable ResourceLocation rl) {
            this.registryName = rl;
            return this;
        }
        public LegacyRecipeBase setRegistryName(String name) {
            return setRegistryName(name != null ? ResourceLocation.tryCreate(name) : null);
        }
        public LegacyRecipeBase setRegistryName(String modId, String path) {
            return setRegistryName(new ResourceLocation(modId, path));
        }
        @Nullable
        public ResourceLocation getRegistryName() {
            return registryName;
        }
        @Override public ResourceLocation getId() {
            return registryName != null ? registryName : new ResourceLocation("minecraft", "empty");
        }
        @Override public boolean matches(net.minecraft.inventory.CraftingInventory inv, World worldIn) { return false; }
        @Override public ItemStack getCraftingResult(net.minecraft.inventory.CraftingInventory inv) { return getRecipeOutput().copy(); }
        @Override public IRecipeSerializer<?> getSerializer() { return IRecipeSerializer.CRAFTING_SHAPELESS; }
        @Override public IRecipeType<?> getType() { return IRecipeType.CRAFTING; }
        @Override public boolean canFit(int width, int height) { return true; }
        @Override public ItemStack getRecipeOutput() { return ItemStack.EMPTY; }
    }

    private static final java.util.Map<ResourceLocation, net.minecraft.item.crafting.ICraftingRecipe> LEGACY_RECIPES = new java.util.concurrent.ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    public static void registerLegacyRecipe(
        net.minecraftforge.registries.IForgeRegistry<net.minecraft.item.crafting.IRecipeSerializer<?>> registry,
        Object entry
    ) {
        if (!(entry instanceof net.minecraft.item.crafting.ICraftingRecipe)) return;
        net.minecraft.util.ResourceLocation rl = entry instanceof LegacyRecipeBase
            ? ((LegacyRecipeBase) entry).getRegistryName()
            : (entry instanceof net.minecraftforge.registries.IForgeRegistryEntry<?>
                ? ((net.minecraftforge.registries.IForgeRegistryEntry<?>) entry).getRegistryName()
                : null);
        if (rl == null) return;
        final net.minecraft.item.crafting.ICraftingRecipe recipe = (net.minecraft.item.crafting.ICraftingRecipe) entry;
        LEGACY_RECIPES.put(rl, recipe);
        if (registry == null) return;
        net.minecraft.item.crafting.IRecipeSerializer<?> ser = new net.minecraft.item.crafting.SpecialRecipeSerializer<>(id -> recipe);
        ser.setRegistryName(rl);
        registry.register(ser);
    }

    @SuppressWarnings("unchecked")
    public static <T extends net.minecraft.item.crafting.IRecipe<?>> net.minecraft.item.crafting.IRecipeSerializer<T> asRecipeSerializer(
        @javax.annotation.Nullable T recipe
    ) {
        net.minecraft.util.ResourceLocation rl = getRecipeRegistryName(recipe);
        if (rl == null) rl = new net.minecraft.util.ResourceLocation("minecraft", "empty");
        final T captured = recipe;
        net.minecraft.item.crafting.IRecipeSerializer<T> ser =
            new net.minecraft.item.crafting.SpecialRecipeSerializer<>(id -> captured);
        ser.setRegistryName(rl);
        return ser;
    }

    public static java.util.Collection<net.minecraft.item.crafting.ICraftingRecipe> getLegacyRecipes(
        @javax.annotation.Nullable net.minecraftforge.registries.IForgeRegistry<net.minecraft.item.crafting.IRecipeSerializer<?>> registry
    ) {
        return new java.util.ArrayList<>(LEGACY_RECIPES.values());
    }

    @javax.annotation.Nullable
    public static net.minecraft.item.crafting.ICraftingRecipe getLegacyRecipe(
        @javax.annotation.Nullable net.minecraftforge.registries.IForgeRegistry<net.minecraft.item.crafting.IRecipeSerializer<?>> registry,
        @javax.annotation.Nullable ResourceLocation rl
    ) {
        return rl != null ? LEGACY_RECIPES.get(rl) : null;
    }

    public static Class<?> getRecipeRegistryType(@javax.annotation.Nullable Object recipe) {
        return net.minecraft.item.crafting.IRecipeSerializer.class;
    }

    public static void addStat(net.minecraft.entity.player.PlayerEntity player, Object stat, int amount) {}

    private static final java.util.Map<String, Boolean> LEGACY_GAME_RULES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicInteger> LEGACY_DATA_IDS = new java.util.concurrent.ConcurrentHashMap<>();

    public static boolean hasLegacyGameRule(net.minecraft.world.GameRules rules, String name) {
        return LEGACY_GAME_RULES.containsKey(name) ||
            "keepInventory".equals(name) ||
            "doTileDrops".equals(name) ||
            "doMobLoot".equals(name) ||
            "mobGriefing".equals(name);
    }

    public static void addLegacyGameRule(net.minecraft.world.GameRules rules, String name, String defaultVal) {
        LEGACY_GAME_RULES.putIfAbsent(name, Boolean.parseBoolean(defaultVal));
    }

    public static void setOrCreateGameRule(@Nullable net.minecraft.world.GameRules rules, String name, String value) {
        boolean boolVal = Boolean.parseBoolean(value);
        LEGACY_GAME_RULES.put(name, boolVal);
        if (rules == null) return;
        net.minecraft.world.GameRules.RuleKey<net.minecraft.world.GameRules.BooleanValue> key = null;
        if ("doTileDrops".equals(name)) key = net.minecraft.world.GameRules.DO_TILE_DROPS;
        else if ("doMobLoot".equals(name)) key = net.minecraft.world.GameRules.DO_MOB_LOOT;
        else if ("keepInventory".equals(name)) key = net.minecraft.world.GameRules.KEEP_INVENTORY;
        else if ("mobGriefing".equals(name)) key = net.minecraft.world.GameRules.MOB_GRIEFING;
        else if ("doDaylightCycle".equals(name)) key = net.minecraft.world.GameRules.DO_DAYLIGHT_CYCLE;
        else if ("doFireTick".equals(name)) key = net.minecraft.world.GameRules.DO_FIRE_TICK;
        else if ("naturalRegeneration".equals(name)) key = net.minecraft.world.GameRules.NATURAL_REGENERATION;
        else if ("commandBlockOutput".equals(name)) key = net.minecraft.world.GameRules.COMMAND_BLOCK_OUTPUT;
        if (key != null) {
            rules.get(key).set(boolVal, net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer());
        }
    }

    public static boolean getLegacyGameRuleBoolean(net.minecraft.world.GameRules rules, String name) {
        if (rules != null) {
            if ("keepInventory".equals(name)) return rules.getBoolean(net.minecraft.world.GameRules.KEEP_INVENTORY);
            if ("doTileDrops".equals(name)) return rules.getBoolean(net.minecraft.world.GameRules.DO_TILE_DROPS);
            if ("doMobLoot".equals(name)) return rules.getBoolean(net.minecraft.world.GameRules.DO_MOB_LOOT);
            if ("mobGriefing".equals(name)) return rules.getBoolean(net.minecraft.world.GameRules.MOB_GRIEFING);
        }
        return Boolean.TRUE.equals(LEGACY_GAME_RULES.getOrDefault(name, Boolean.FALSE));
    }

    public static int getUniqueDataId(World world, String prefix) {
        java.util.concurrent.atomic.AtomicInteger seq = LEGACY_DATA_IDS.computeIfAbsent(prefix, k -> new java.util.concurrent.atomic.AtomicInteger(0));
        if (world instanceof ServerWorld) {
            net.minecraft.world.storage.DimensionSavedDataManager mgr = ((ServerWorld) world).getSavedData();
            while (true) {
                int candidate = seq.getAndIncrement();
                String key = prefix + "_" + candidate;
                if (mgr.get(() -> null, key) == null) return candidate;
            }
        }
        return seq.getAndIncrement();
    }

    public static final class CraftingManager {
        public static final List<ICraftingRecipe> REGISTRY = Collections.emptyList();
        private CraftingManager() {}
        @Nullable public static IRecipe<?> getRecipe(ResourceLocation location) { return null; }
        @Nullable public static ICraftingRecipe getRecipe(JsonObject json, JsonContext context) { return null; }
    }

    public static final class WorldType {
        public static final WorldType DEFAULT = new WorldType("default");
        public static final WorldType FLAT = new WorldType("flat");
        public static final WorldType LARGE_BIOMES = new WorldType("largeBiomes");
        public static final WorldType AMPLIFIED = new WorldType("amplified");
        public static final WorldType CUSTOMIZED = new WorldType("customized");
        public static final WorldType DEBUG_ALL_BLOCK_STATES = new WorldType("debug_all_block_states");
        private final String name;
        public WorldType(String name) { this.name = name; }
        public String getName() { return name; }
        public static WorldType byName(String type) { return new WorldType(type != null ? type : "default"); }
    }

    public static final class ChunkGeneratorSettings {
        public boolean useStrongholds = true;
        public boolean useVillages = true;
        public boolean useMineShafts = true;
        public boolean useTemples = true;
        public boolean useMonuments = true;
        public boolean useMansions = true;
    }

    public interface IChunkGenerator {
        @Nullable
        default BlockPos getNearestStructurePos(World world, String structureName, BlockPos pos, boolean findUnexplored) {
            return null;
        }
        @Nullable default net.minecraft.world.chunk.Chunk generateChunk(int x, int z) { return null; }
        default void populate(int x, int z) {}
        default List<net.minecraft.world.biome.MobSpawnInfo.Spawners> getPossibleCreatures(net.minecraft.entity.EntityClassification creatureType, BlockPos pos) { return Collections.emptyList(); }
        default void recreateStructures(net.minecraft.world.chunk.Chunk chunk, int x, int z) {}
        default boolean generateStructures(net.minecraft.world.chunk.Chunk chunkIn, int x, int z) { return false; }
        default boolean isInsideStructure(World worldIn, String structureName, BlockPos pos) { return false; }
    }
    public static class MapGenStructureData extends net.minecraft.world.storage.WorldSavedData {
        private net.minecraft.nbt.CompoundNBT tagCompound = new net.minecraft.nbt.CompoundNBT();
        public MapGenStructureData() { this("StructureData"); }
        public MapGenStructureData(String name) { super(name); }
        @Override public void read(net.minecraft.nbt.CompoundNBT nbt) { this.tagCompound = nbt.getCompound("Features"); }
        @Override public net.minecraft.nbt.CompoundNBT write(net.minecraft.nbt.CompoundNBT compound) { compound.put("Features", this.tagCompound); return compound; }
        public void writeInstance(net.minecraft.nbt.CompoundNBT tagCompoundIn, int chunkX, int chunkZ) {
            this.tagCompound.put("[" + chunkX + "," + chunkZ + "]", tagCompoundIn);
        }
        public net.minecraft.nbt.CompoundNBT getTagCompound() { return this.tagCompound; }
    }
    public static class MapGenStructure {
        public final java.util.Random rand = new java.util.Random();
        @Nullable public World world;
        protected final it.unimi.dsi.fastutil.longs.Long2ObjectMap<StructureStart> structureMap = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        public String getStructureName() { return ""; }
        @Nullable public BlockPos getNearestStructurePos(World worldIn, BlockPos pos, boolean findUnexplored) { return null; }
        @Nullable protected StructureStart getStructureStart(int chunkX, int chunkZ) { return null; }
        @Nullable protected StructureStart getStructureAt(BlockPos pos) { return null; }
        protected void initializeStructureData(World worldIn) { this.world = worldIn; }
        public void generate(World worldIn, int x, int z, net.minecraft.world.chunk.ChunkPrimer primer) { this.world = worldIn; }
        public boolean generateStructure(World worldIn, java.util.Random randomIn, net.minecraft.util.math.ChunkPos chunkCoord) { return false; }
        public boolean isInsideStructure(BlockPos pos) { return false; }
        public boolean isPositionInStructure(World worldIn, BlockPos pos) { return isInsideStructure(pos); }
        protected boolean canSpawnStructureAtCoords(int chunkX, int chunkZ) { return false; }
    }
    public static class MapGenMineshaft extends MapGenStructure {}
    public static class MapGenNetherBridge extends MapGenStructure {}
    public static class MapGenStronghold extends MapGenStructure {}
    public static class MapGenVillage extends MapGenStructure {
        public MapGenVillage() {}
        public MapGenVillage(Map<String, String> map) {}
    }
    public static class StructureVillagePieces {
        public static class PieceWeight {
            public final Class<? extends Village> villagePieceClass;
            public final int villagePieceWeight;
            public int villagePiecesLimit;
            public int villagePiecesSpawned;
            public PieceWeight(Class<? extends Village> clazz, int weight, int limit) {
                this.villagePieceClass = clazz;
                this.villagePieceWeight = weight;
                this.villagePiecesLimit = limit;
            }
            public boolean canSpawnMoreVillagePiecesOfType(int componentType) {
                return this.villagePiecesLimit == 0 || this.villagePiecesSpawned < this.villagePiecesLimit;
            }
            public boolean canSpawnMoreVillagePieces() {
                return this.villagePiecesLimit == 0 || this.villagePiecesSpawned < this.villagePiecesLimit;
            }
        }
        public static abstract class Village extends StructureComponent {
            protected int averageGroundLevel = -1;
            protected Village() {}
            protected Village(Start start, int type) { super(type); }
            protected static boolean canVillageGoDeeper(@Nullable StructureBoundingBox box) {
                return box != null && box.minY > 10;
            }
            protected int getAverageGroundLevel(World worldIn, StructureBoundingBox structurebb) {
                return structurebb != null ? Math.max(1, structurebb.minY) : 64;
            }
            protected void setBlockState(World worldIn, net.minecraft.block.BlockState blockstateIn, int x, int y, int z, StructureBoundingBox boundingboxIn) {
                super.setBlockState(worldIn, blockstateIn, x, y, z, boundingboxIn);
            }
            protected net.minecraft.block.BlockState getBiomeSpecificBlockState(net.minecraft.block.BlockState blockstateIn) {
                return blockstateIn;
            }
            protected void generateDoor(World worldIn, StructureBoundingBox sbb, java.util.Random rand, int x, int y, int z, Direction facing, net.minecraft.block.Block doorBlock) {
                if (doorBlock != null) setBlockState(worldIn, doorBlock.getDefaultState(), x, y, z, sbb);
            }
            protected void clearCurrentPositionBlocksUpwards(World worldIn, int x, int y, int z, StructureBoundingBox structurebb) {
                if (worldIn == null) return;
                int wx = this.getXWithOffset(x, z);
                int wy = this.getYWithOffset(y);
                int wz = this.getZWithOffset(x, z);
                if (structurebb == null || structurebb.isVecInside(new BlockPos(wx, wy, wz))) {
                    BlockPos.Mutable mpos = new BlockPos.Mutable(wx, wy, wz);
                    while (!worldIn.isAirBlock(mpos) && mpos.getY() < 255) {
                        worldIn.setBlockState(mpos, net.minecraft.block.Blocks.AIR.getDefaultState(), 2);
                        mpos.move(Direction.UP);
                    }
                }
            }
            protected void spawnVillagers(World worldIn, StructureBoundingBox structurebb, int x, int y, int z, int count) {}
            protected int getVillagerType(int count) { return 0; }
            protected VillagerRegistry.VillagerProfession chooseForgeProfession(int count, VillagerRegistry.VillagerProfession prof) { return prof; }
        }
        public static class Start extends Village {
            public Start() {}
        }
    }
    public interface IVillageCreationHandler {
        StructureVillagePieces.Village buildComponent(StructureVillagePieces.PieceWeight villagePiece, StructureVillagePieces.Start startPiece, List<StructureComponent> pieces, java.util.Random random, int p1, int p2, int p3, net.minecraft.util.Direction facing, int p5);
        StructureVillagePieces.PieceWeight getVillagePieceWeight(java.util.Random random, int i);
        Class<?> getComponentClass();
    }
    public static class ChunkGeneratorOverworld implements IChunkGenerator {
        public boolean mapFeaturesEnabled = true;
        public final ChunkGeneratorSettings settings = new ChunkGeneratorSettings();
        @Nullable public MapGenStructure strongholdGenerator;
        @Nullable public MapGenStructure villageGenerator;
        @Nullable public MapGenStructure mineshaftGenerator;
        @Nullable public MapGenStructure scatteredFeatureGenerator;
        @Nullable public MapGenStructure oceanMonumentGenerator;
        @Nullable public MapGenStructure woodlandMansionGenerator;
        public ChunkGeneratorOverworld() {}
        public ChunkGeneratorOverworld(World worldIn, long seed, boolean mapFeaturesEnabledIn, @Nullable String generatorOptions) {
            this.mapFeaturesEnabled = mapFeaturesEnabledIn;
        }
    }
    public static class ChunkGeneratorFlat implements IChunkGenerator {
        public final Map<String, MapGenStructure> structureGenerators = Collections.emptyMap();
    }
    public static class ChunkGeneratorHell implements IChunkGenerator {
        public boolean generateStructures = true;
        @Nullable public MapGenStructure genNetherBridge;
    }
    public static class ChunkGeneratorEnd implements IChunkGenerator {
        public boolean mapFeaturesEnabled = true;
        @Nullable public MapGenStructure endCityGen;
    }
    public static class ChunkGeneratorDebug implements IChunkGenerator {}
    public static class ChunkProviderServer extends net.minecraft.world.chunk.AbstractChunkProvider {
        @Nullable private final net.minecraft.world.chunk.AbstractChunkProvider backing;
        @Nullable public World world;
        @Nullable public IChunkLoader chunkLoader;
        @Nullable public IChunkGenerator chunkGenerator = null;
        public final it.unimi.dsi.fastutil.longs.Long2ObjectMap<net.minecraft.world.chunk.Chunk> loadedChunks =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<net.minecraft.world.chunk.Chunk>() {
                @Override
                public net.minecraft.world.chunk.Chunk get(long k) {
                    if (backing == null) return super.get(k);
                    net.minecraft.world.chunk.Chunk c = super.get(k);
                    return c != null ? c : backing.getChunk((int) k, (int) (k >> 32), false);
                }
            };
        public final it.unimi.dsi.fastutil.longs.Long2ObjectMap<net.minecraft.world.chunk.Chunk> id2ChunkMap = loadedChunks;
        public ChunkProviderServer() { this(null); }
        public ChunkProviderServer(@Nullable net.minecraft.world.chunk.AbstractChunkProvider backing) { this.backing = backing; }
        public ChunkProviderServer(@Nullable ServerWorld world, @Nullable IChunkLoader chunkLoader, @Nullable IChunkGenerator chunkGenerator) {
            this(world != null ? world.getChunkProvider() : null);
            this.world = world;
            this.chunkLoader = chunkLoader;
            this.chunkGenerator = chunkGenerator;
        }
        @Nullable public IChunkGenerator getChunkGenerator() { return chunkGenerator; }
        @Override public boolean chunkExists(int x, int z) { return backing != null && backing.chunkExists(x, z); }
        @Override @Nullable public net.minecraft.world.chunk.Chunk getChunk(int x, int z, boolean load) { return backing != null ? backing.getChunk(x, z, load) : null; }
        @Override @Nullable public net.minecraft.world.chunk.IChunk getChunk(int x, int z, net.minecraft.world.chunk.ChunkStatus status, boolean load) {
            return backing != null ? backing.getChunk(x, z, status, load) : null;
        }
        @Override @Nullable public net.minecraft.world.lighting.WorldLightManager getLightManager() {
            return backing != null ? backing.getLightManager() : null;
        }
        @Override @Nullable public net.minecraft.world.IBlockReader getWorld() {
            return world != null ? world : (backing != null ? backing.getWorld() : null);
        }
        @Nullable public net.minecraft.world.chunk.Chunk getLoadedChunk(int x, int z) { return getChunk(x, z, false); }
        @Nullable public net.minecraft.world.chunk.Chunk loadChunk(int x, int z) { return getChunk(x, z, true); }
        public boolean canSave() { return true; }
        public void queueUnloadAll() {}
        public void queueUnload(@Nullable net.minecraft.world.chunk.Chunk chunk) {}
        public int getLoadedChunkCount() { return loadedChunks.size(); }
        public boolean tick() { return false; }
        @Override public String makeString() { return "ChunkProviderServer:" + getLoadedChunkCount(); }
    }
    private static final java.util.Map<net.minecraft.world.chunk.Chunk, Boolean> TERRAIN_POPULATED =
        Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<net.minecraft.world.chunk.Chunk, Boolean> CHUNK_UNLOAD_QUEUED =
        Collections.synchronizedMap(new java.util.WeakHashMap<>());
    public static boolean isChunkGeneratedAt(@Nullable Object provider, int x, int z) {
        if (provider instanceof ChunkProviderServer) return ((ChunkProviderServer) provider).chunkExists(x, z);
        if (provider instanceof net.minecraft.world.chunk.AbstractChunkProvider) return ((net.minecraft.world.chunk.AbstractChunkProvider) provider).chunkExists(x, z);
        if (provider instanceof IChunkLoader) return ((IChunkLoader) provider).isChunkGeneratedAt(x, z);
        return false;
    }
    public static boolean isTerrainPopulated(@Nullable net.minecraft.world.chunk.Chunk chunk) {
        if (chunk == null) return false;
        Boolean flag = TERRAIN_POPULATED.get(chunk);
        return flag == null || flag;
    }
    public static void setTerrainPopulated(@Nullable net.minecraft.world.chunk.Chunk chunk, boolean populated) {
        if (chunk != null) TERRAIN_POPULATED.put(chunk, populated);
    }
    public static boolean setChunkUnloadQueued(@Nullable net.minecraft.world.chunk.Chunk chunk, boolean queued) {
        if (chunk != null) CHUNK_UNLOAD_QUEUED.put(chunk, queued);
        return queued;
    }
    public static void chunkOnLoad(@Nullable net.minecraft.world.chunk.Chunk chunk) {
        if (chunk != null) chunk.setLoaded(true);
    }
    public static void chunkOnUnload(@Nullable net.minecraft.world.chunk.Chunk chunk) {
        if (chunk != null) chunk.setLoaded(false);
    }
    public static void chunkPopulate(@Nullable net.minecraft.world.chunk.Chunk chunk, @Nullable Object provider, @Nullable IChunkGenerator generator) {
        if (chunk != null && generator != null) {
            net.minecraft.util.math.ChunkPos cp = chunk.getPos();
            generator.populate(cp.x, cp.z);
        }
    }
    public static ChunkProviderServer wrapChunkProvider(@Nullable net.minecraft.world.chunk.AbstractChunkProvider cp) {
        return new ChunkProviderServer(cp);
    }

    public static final class EntityTracker {
        @Nullable private final ServerWorld world;
        public EntityTracker() { this(null); }
        public EntityTracker(@Nullable ServerWorld world) { this.world = world; }
        public Set<? extends ServerPlayerEntity> getTrackingPlayers(Entity entity) {
            if (world == null || entity == null) return Collections.emptySet();
            return world.getChunkProvider().chunkManager
                .getTrackingPlayers(new net.minecraft.util.math.ChunkPos(entity.getPosition()), false)
                .collect(java.util.stream.Collectors.toSet());
        }
        public void sendToTracking(@javax.annotation.Nullable Entity entity, @javax.annotation.Nullable Object packet) {}
    }

    public static final class PlayerChunkMap {
        @Nullable private final ServerWorld world;
        public PlayerChunkMap() { this(null); }
        public PlayerChunkMap(@Nullable ServerWorld world) { this.world = world; }
        public void markBlockForUpdate(@Nullable BlockPos pos) {
            if (world != null && pos != null) world.getChunkProvider().markBlockChanged(pos);
        }
        public boolean contains(int chunkX, int z) {
            return world != null && world.getChunkProvider().isChunkLoaded(new net.minecraft.util.math.ChunkPos(chunkX, z));
        }
        public java.util.Iterator<PlayerChunkMapEntry> getChunkIterator() {
            return java.util.Collections.emptyIterator();
        }
        public boolean isPlayerWatchingChunk(@Nullable ServerPlayerEntity player, int chunkX, int chunkZ) {
            if (world == null || player == null) return false;
            return world.getChunkProvider().chunkManager
                .getTrackingPlayers(new net.minecraft.util.math.ChunkPos(chunkX, chunkZ), false)
                .anyMatch(p -> p == player);
        }
        @Nullable
        public PlayerChunkMapEntry getEntry(int x, int z) {
            if (world == null || !world.getChunkProvider().isChunkLoaded(new net.minecraft.util.math.ChunkPos(x, z))) return null;
            List<ServerPlayerEntity> watching = world.getChunkProvider().chunkManager
                .getTrackingPlayers(new net.minecraft.util.math.ChunkPos(x, z), false)
                .collect(java.util.stream.Collectors.toList());
            return new PlayerChunkMapEntry(watching);
        }
    }

    public static final class PlayerChunkMapEntry {
        private final List<ServerPlayerEntity> watchingPlayers;
        public PlayerChunkMapEntry() { this(Collections.emptyList()); }
        public PlayerChunkMapEntry(List<ServerPlayerEntity> watchingPlayers) {
            this.watchingPlayers = watchingPlayers != null ? watchingPlayers : Collections.emptyList();
        }
        public boolean isSentToPlayers() { return !watchingPlayers.isEmpty(); }
        public boolean containsPlayer(ServerPlayerEntity player) { return watchingPlayers.contains(player); }
        public List<ServerPlayerEntity> getWatchingPlayers() { return watchingPlayers; }
        public void sendPacket(@Nullable net.minecraft.network.IPacket<?> packet) {
            if (packet == null) return;
            for (ServerPlayerEntity player : watchingPlayers) {
                if (player != null && player.connection != null) {
                    player.connection.sendPacket(packet);
                }
            }
        }
    }

    public static class StatBase {
        public static final Object simpleStatType = new Object();
        private final String id;
        public StatBase(String id, Object... ignored) { this.id = id; }
        public StatBase registerStat() { return this; }
        public String getId() { return id; }
    }

    public static class StatBasic extends StatBase {
        public StatBasic(String id, Object... ignored) { super(id, ignored); }
    }

    public static final class FMLInterModComms {
        private FMLInterModComms() {}
        public static boolean sendMessage(String mod, String key, @Nullable Object value) {
            net.minecraftforge.fml.InterModComms.sendTo(mod, key, () -> value);
            return true;
        }
        public static void sendRuntimeMessage(Object sourceMod, String mod, String key, @Nullable Object value) {
            net.minecraftforge.fml.InterModComms.sendTo(mod, key, () -> value);
        }
        public static final class IMCMessage {
            public String key = "";
            public String sender = "";
            @Nullable public Object value;
            public IMCMessage() {}
            public IMCMessage(String sender, String key, @Nullable Object value) {
                this.sender = sender != null ? sender : "";
                this.key = key != null ? key : "";
                this.value = value;
            }
            public String getSender() { return sender; }
            public String getMethod() { return key; }
            @Nullable public String getStringValue() { return value instanceof String ? (String) value : null; }
            public boolean isStringMessage() { return value instanceof String; }
            public boolean isItemStackMessage() { return value instanceof ItemStack; }
            public ItemStack getItemStackValue() { return value instanceof ItemStack ? (ItemStack) value : ItemStack.EMPTY; }
            public boolean isNBTMessage() { return value instanceof net.minecraft.nbt.CompoundNBT; }
            @Nullable public net.minecraft.nbt.CompoundNBT getNBTValue() { return value instanceof net.minecraft.nbt.CompoundNBT ? (net.minecraft.nbt.CompoundNBT) value : null; }
        }
        public static final class IMCEvent {
            private final com.google.common.collect.ImmutableList<IMCMessage> messages;
            public IMCEvent() { this.messages = com.google.common.collect.ImmutableList.of(); }
            public IMCEvent(@Nullable com.google.common.collect.ImmutableList<IMCMessage> messages) {
                this.messages = messages != null ? messages : com.google.common.collect.ImmutableList.of();
            }
            public com.google.common.collect.ImmutableList<IMCMessage> getMessages() { return messages; }
            public static IMCEvent fromEvent(@Nullable net.minecraftforge.fml.event.lifecycle.InterModProcessEvent event) {
                if (event == null) return new IMCEvent();
                com.google.common.collect.ImmutableList.Builder<IMCMessage> b = com.google.common.collect.ImmutableList.builder();
                event.getIMCStream().forEach(msg -> {
                    Object payload = null;
                    try { payload = msg.getMessageSupplier() != null ? msg.getMessageSupplier().get() : null; } catch (Throwable ignored) {}
                    b.add(new IMCMessage(msg.getSenderModId(), msg.getMethod(), payload));
                });
                return new IMCEvent(b.build());
            }
        }
    }

    public static EntityTracker getEntityTracker(ServerWorld world) { return new EntityTracker(world); }
    public static PlayerChunkMap getPlayerChunkMap(ServerWorld world) { return new PlayerChunkMap(world); }

    public static List<Entity> getLoadedEntities(World world) {
        if (world instanceof ServerWorld) {
            List<Entity> list = new ArrayList<>();
            ((ServerWorld) world).getEntities().forEach(list::add);
            return list;
        }
        return Collections.emptyList();
    }

    public static class TileEntityNote extends net.minecraft.tileentity.TileEntity {
        public TileEntityNote() { super(net.minecraft.tileentity.TileEntityType.JUKEBOX); }
    }

    public static class Village {
        public BlockPos getCenter() { return BlockPos.ZERO; }
        public int getVillageRadius() { return 0; }
        public int getNumVillageDoors() { return 0; }
        public int getNumVillagers() { return 0; }
        public boolean isBlockPosWithinSqVillageRadius(BlockPos pos) { return false; }
    }

    public static final class VillagerRegistry {
        private VillagerRegistry() {}
        private static final List<VillagerProfession> REGISTRY = new ArrayList<>();
        private static final RegistryAdapter ADAPTER = new RegistryAdapter();
        public static final class RegistryAdapter extends java.util.AbstractList<VillagerProfession> {
            @Override public VillagerProfession get(int index) { return REGISTRY.get(index); }
            @Override public int size() { return REGISTRY.size(); }
            public void register(VillagerProfession p) { if (p != null) REGISTRY.add(p); }
            public void registerAll(VillagerProfession... ps) { if (ps != null) for (VillagerProfession p : ps) register(p); }
        }
        public static RegistryAdapter registry() { return ADAPTER; }
        private static final VillagerRegistry INSTANCE = new VillagerRegistry();
        public static VillagerRegistry instance() { return INSTANCE; }
        public void registerVillageCreationHandler(Object handler) {}
        public static void register(VillagerProfession p) { if (p != null) REGISTRY.add(p); }

        public static class VillagerProfession extends net.minecraftforge.registries.ForgeRegistryEntry<VillagerProfession> {
            private final String name;
            public VillagerProfession(String name, String texture, String zombieTexture) {
                this.name = name;
                ResourceLocation rl = name != null ? ResourceLocation.tryCreate(name) : null;
                if (rl != null) setRegistryName(rl);
            }
            public String getProfessionName() { return name; }
            @Nullable public VillagerCareer getCareer(int id) { return null; }
            public int getRandomCareer(java.util.Random rand) { return 0; }
        }
        public static class VillagerCareer {
            public VillagerCareer(VillagerProfession parent, String name) {}
            public VillagerCareer addTrade(int level, Object... trades) { return this; }
            @Nullable public List<ITradeList> getTrades(int level) { return null; }
        }
        public static class PriceInfo {
            public PriceInfo(int min, int max) {}
        }
        public static class EmeraldForItems {
            public EmeraldForItems(net.minecraft.item.Item item, PriceInfo price) {}
        }
        public static class ListItemForEmeralds {
            public ListItemForEmeralds(net.minecraft.item.Item item, PriceInfo price) {}
            public ListItemForEmeralds(ItemStack stack, PriceInfo price) {}
        }
    }

    public static final class OreDictionary {
        private OreDictionary() {}
        public static class OreRegisterEvent extends net.minecraftforge.eventbus.api.Event {
            private final String name;
            private final ItemStack ore;
            public OreRegisterEvent(String name, ItemStack ore) { this.name = name; this.ore = ore; }
            public String getName() { return name; }
            public ItemStack getOre() { return ore; }
        }
        public static final int WILDCARD_VALUE = Short.MAX_VALUE;
        public static void registerOre(String name, ItemStack ore) {}
        public static void registerOre(String name, net.minecraft.item.Item ore) {}
        public static void registerOre(String name, net.minecraft.block.Block ore) {}
        public static int getOreID(String name) { return name != null ? name.hashCode() : -1; }
        public static int[] getOreIDs(ItemStack stack) { return new int[0]; }
        public static String getOreName(int id) { return "Unknown"; }
        public static net.minecraft.util.NonNullList<ItemStack> getOres(String name, boolean alwaysCreateEntry) {
            return getOres(name);
        }

        public static net.minecraft.util.NonNullList<ItemStack> getOres(String name) {
            net.minecraft.util.NonNullList<ItemStack> out = net.minecraft.util.NonNullList.create();
            if (name != null) {
                String tagPath = name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
                if (tagPath.startsWith("gem_")) tagPath = "gems/" + tagPath.substring(4);
                else if (tagPath.startsWith("ingot_")) tagPath = "ingots/" + tagPath.substring(6);
                else if (tagPath.startsWith("record")) tagPath = "music_discs";
                ResourceLocation forgeRl = tagPath.isEmpty() ? null : ResourceLocation.tryCreate("forge:" + tagPath);
                ResourceLocation mcRl = tagPath.isEmpty() ? null : ResourceLocation.tryCreate("minecraft:" + tagPath);
                net.minecraft.tags.ITag<net.minecraft.item.Item> tag = forgeRl != null ? net.minecraft.tags.ItemTags.getCollection().get(forgeRl) : null;
                if (tag == null && mcRl != null) tag = net.minecraft.tags.ItemTags.getCollection().get(mcRl);
                if (tag != null) {
                    for (net.minecraft.item.Item item : tag.getAllElements()) {
                        out.add(new ItemStack(item));
                    }
                }
            }
            return out;
        }
        public static boolean doesOreNameExist(String name) {
            return !getOres(name).isEmpty();
        }
        public static String[] getOreNames() {
            java.util.Set<String> names = new java.util.LinkedHashSet<>();
            try {
                for (ResourceLocation rl : net.minecraft.tags.ItemTags.getCollection().getRegisteredTags()) {
                    if (rl != null) names.add(rl.getPath());
                }
            } catch (Throwable ignored) {}
            return names.toArray(new String[0]);
        }
        public static boolean itemMatches(ItemStack target, ItemStack input, boolean strict) {
            if (target == null || input == null || target.isEmpty() || input.isEmpty()) return false;
            return target.getItem() == input.getItem();
        }
    }

    public static class ShapedPrimer {
        public int width;
        public int height;
        public net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> input = net.minecraft.util.NonNullList.create();
        public boolean mirrored = true;
    }

    public static class ShapelessRecipes extends LegacyRecipeBase {
        private final String group;
        private final ItemStack output;
        public final net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> recipeItems;
        public ShapelessRecipes(String group, ItemStack output, net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> ingredients) {
            this.group = group;
            this.output = output;
            this.recipeItems = ingredients != null ? ingredients : net.minecraft.util.NonNullList.create();
        }
        @Override public ItemStack getRecipeOutput() { return output; }
        @Override public net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> getIngredients() { return recipeItems; }
        @Override public boolean canFit(int width, int height) { return width * height >= recipeItems.size(); }
    }

    public static class ShapedRecipes extends LegacyRecipeBase {
        public final int recipeWidth;
        public final int recipeHeight;
        public final net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> recipeItems;
        private final ItemStack output;
        public ShapedRecipes(String group, int width, int height, net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> ingredients, ItemStack result) {
            this.recipeWidth = width;
            this.recipeHeight = height;
            this.recipeItems = ingredients != null ? ingredients : net.minecraft.util.NonNullList.create();
            this.output = result != null ? result : ItemStack.EMPTY;
        }
        @Override public ItemStack getRecipeOutput() { return output; }
        @Override public net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> getIngredients() { return recipeItems; }
        @Override public boolean canFit(int width, int height) { return width >= recipeWidth && height >= recipeHeight; }
    }

    public static class ShapedOreRecipe extends LegacyRecipeBase {
        protected ItemStack output;
        protected net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> input;
        protected int width;
        protected int height;
        protected boolean mirrored = true;
        private final ShapedPrimer primer;
        public ShapedOreRecipe(ResourceLocation group, ItemStack result, ShapedPrimer primer) {
            this.output = result != null ? result : ItemStack.EMPTY;
            this.primer = primer != null ? primer : new ShapedPrimer();
            this.input = this.primer.input != null ? this.primer.input : net.minecraft.util.NonNullList.create();
            this.width = this.primer.width;
            this.height = this.primer.height;
            this.mirrored = this.primer.mirrored;
        }
        public ShapedOreRecipe(ResourceLocation group, ItemStack result, Object... recipe) {
            this(group, result, parseShaped(recipe));
        }
        public ShapedOreRecipe(ResourceLocation group, net.minecraft.block.Block result, Object... recipe) {
            this(group, new ItemStack(result), parseShaped(recipe));
        }
        public ShapedOreRecipe(ResourceLocation group, net.minecraft.item.Item result, Object... recipe) {
            this(group, new ItemStack(result), parseShaped(recipe));
        }
        public ShapedOreRecipe(net.minecraft.block.Block result, Object... recipe) {
            this((ResourceLocation) null, new ItemStack(result), parseShaped(recipe));
        }
        public ShapedOreRecipe(net.minecraft.item.Item result, Object... recipe) {
            this((ResourceLocation) null, new ItemStack(result), parseShaped(recipe));
        }
        public ShapedOreRecipe(ItemStack result, Object... recipe) {
            this((ResourceLocation) null, result, parseShaped(recipe));
        }
        protected boolean checkMatch(net.minecraft.inventory.CraftingInventory inv, int startX, int startY, boolean mirror) {
            for (int x = 0; x < inv.getWidth(); x++) {
                for (int y = 0; y < inv.getHeight(); y++) {
                    int subX = x - startX;
                    int subY = y - startY;
                    net.minecraft.item.crafting.Ingredient target = net.minecraft.item.crafting.Ingredient.EMPTY;
                    if (subX >= 0 && subY >= 0 && subX < width && subY < height) {
                        target = mirror ? input.get(width - subX - 1 + subY * width) : input.get(subX + subY * width);
                    }
                    if (!target.test(inv.getStackInSlot(x + y * inv.getWidth()))) {
                        return false;
                    }
                }
            }
            return true;
        }
        public int getRecipeWidth() { return width; }
        public int getRecipeHeight() { return height; }
        @Override public ItemStack getRecipeOutput() { return output; }
        @Override public net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> getIngredients() { return input; }
        @Override public boolean canFit(int width, int height) { return width >= this.width && height >= this.height; }
    }

    public static class ShapelessOreRecipe extends LegacyRecipeBase {
        protected ItemStack output;
        protected net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> input = net.minecraft.util.NonNullList.create();
        public ShapelessOreRecipe(ResourceLocation group, ItemStack result, Object... recipe) {
            this.output = result != null ? result : ItemStack.EMPTY;
        }
        public ShapelessOreRecipe(ResourceLocation group, net.minecraft.block.Block result, Object... recipe) {
            this(group, new ItemStack(result), recipe);
        }
        public ShapelessOreRecipe(ResourceLocation group, net.minecraft.item.Item result, Object... recipe) {
            this(group, new ItemStack(result), recipe);
        }
        public ShapelessOreRecipe(net.minecraft.block.Block result, Object... recipe) {
            this((ResourceLocation) null, new ItemStack(result), recipe);
        }
        public ShapelessOreRecipe(net.minecraft.item.Item result, Object... recipe) {
            this((ResourceLocation) null, new ItemStack(result), recipe);
        }
        public ShapelessOreRecipe(ItemStack result, Object... recipe) {
            this((ResourceLocation) null, result, recipe);
        }
        @Override public ItemStack getRecipeOutput() { return output; }
        @Override public net.minecraft.util.NonNullList<net.minecraft.item.crafting.Ingredient> getIngredients() { return input; }
    }

    public static final int[] DYE_COLORS = new int[]{
        1973019, 11743532, 3887386, 5320730, 2437522, 8073150, 2651799, 11250603,
        4408131, 14188952, 4312372, 14602026, 6719955, 12801229, 15435844, 15790320
    };

    public static class BlockColored extends net.minecraft.block.Block {
        public static final net.minecraft.state.EnumProperty<net.minecraft.item.DyeColor> COLOR =
            net.minecraft.state.EnumProperty.create("color", net.minecraft.item.DyeColor.class);
        public BlockColored(net.minecraft.block.AbstractBlock.Properties properties) {
            super(properties);
            this.setDefaultState(this.stateContainer.getBaseState().with(COLOR, net.minecraft.item.DyeColor.WHITE));
        }
        public BlockColored(net.minecraft.block.material.Material materialIn) {
            this(net.minecraft.block.AbstractBlock.Properties.create(materialIn));
        }
        @Override
        protected void fillStateContainer(net.minecraft.state.StateContainer.Builder<net.minecraft.block.Block, net.minecraft.block.BlockState> builder) {
            builder.add(COLOR);
        }
    }

    public static class ItemCloth extends net.minecraft.item.BlockItem {
        public ItemCloth(net.minecraft.block.Block block) {
            super(block, new net.minecraft.item.Item.Properties());
        }
        public ItemCloth(net.minecraft.block.Block block, net.minecraft.item.Item.Properties props) {
            super(block, props);
        }
    }

    public static <T extends Entity> List<T> getEntities(
        @Nullable World world,
        Class<? extends T> entityClass,
        @Nullable java.util.function.Predicate<? super T> filter
    ) {
        if (world == null || entityClass == null) return Collections.emptyList();
        AxisAlignedBB box = new AxisAlignedBB(-30000000.0D, -512.0D, -30000000.0D, 30000000.0D, 1024.0D, 30000000.0D);
        return world.getEntitiesWithinAABB(entityClass, box, e -> filter == null || filter.test(e));
    }

    public static void setPlayerSpawnPoint(@Nullable net.minecraft.entity.player.PlayerEntity player, @Nullable BlockPos pos, boolean forced) {
        if (player instanceof ServerPlayerEntity) {
            ((ServerPlayerEntity) player).func_242111_a(player.world.getDimensionKey(), pos, 0.0F, forced, false);
        }
    }

    public static int getBlockMetadata(@Nullable net.minecraft.tileentity.TileEntity te) {
        if (te == null || !te.hasWorld()) return 0;
        net.minecraft.block.BlockState state = te.getBlockState();
        if (state == null) return 0;
        int meta = 0;
        if (state.hasProperty(net.minecraft.block.HorizontalBlock.HORIZONTAL_FACING)) {
            meta = state.get(net.minecraft.block.HorizontalBlock.HORIZONTAL_FACING).getHorizontalIndex();
        } else if (state.hasProperty(net.minecraft.block.DirectionalBlock.FACING)) {
            meta = state.get(net.minecraft.block.DirectionalBlock.FACING).getIndex();
        }
        for (net.minecraft.state.Property<?> prop : state.getProperties()) {
            if (prop instanceof net.minecraft.state.BooleanProperty && Boolean.TRUE.equals(state.get((net.minecraft.state.BooleanProperty) prop))) {
                meta |= 4;
                break;
            }
        }
        return meta;
    }

    private static final java.util.Map<net.minecraft.tileentity.TileEntity, net.minecraft.block.Block> LEGACY_TILE_BLOCK_TYPES =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<net.minecraft.tileentity.TileEntity, Integer> LEGACY_TILE_METADATA =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static net.minecraft.block.Block getTileBlockType(@Nullable net.minecraft.tileentity.TileEntity te) {
        if (te == null) return net.minecraft.block.Blocks.AIR;
        net.minecraft.block.Block b = LEGACY_TILE_BLOCK_TYPES.get(te);
        if (b != null) return b;
        return te.hasWorld() && te.getBlockState() != null ? te.getBlockState().getBlock() : net.minecraft.block.Blocks.AIR;
    }

    public static void setTileBlockType(@Nullable net.minecraft.tileentity.TileEntity te, @Nullable net.minecraft.block.Block block) {
        if (te == null) return;
        if (block == null) LEGACY_TILE_BLOCK_TYPES.remove(te);
        else LEGACY_TILE_BLOCK_TYPES.put(te, block);
    }

    public static int getTileMetadata(@Nullable net.minecraft.tileentity.TileEntity te) {
        if (te == null) return 0;
        Integer meta = LEGACY_TILE_METADATA.get(te);
        return meta != null ? meta : getBlockMetadata(te);
    }

    public static void setTileMetadata(@Nullable net.minecraft.tileentity.TileEntity te, int meta) {
        if (te != null) LEGACY_TILE_METADATA.put(te, meta);
    }

    public static int getSkullRotation(@Nullable Object obj) {
        if (obj instanceof net.minecraft.tileentity.SkullTileEntity) {
            net.minecraft.tileentity.SkullTileEntity st = (net.minecraft.tileentity.SkullTileEntity) obj;
            if (st.hasWorld() && st.getBlockState() != null && st.getBlockState().hasProperty(net.minecraft.block.SkullBlock.ROTATION)) {
                return st.getBlockState().get(net.minecraft.block.SkullBlock.ROTATION);
            }
        }
        return 0;
    }

    public static void setSkullRotation(@Nullable Object obj, int rot) {
        if (obj instanceof net.minecraft.tileentity.SkullTileEntity) {
            net.minecraft.tileentity.SkullTileEntity st = (net.minecraft.tileentity.SkullTileEntity) obj;
            if (st.hasWorld() && st.getWorld() != null && st.getBlockState() != null && st.getBlockState().hasProperty(net.minecraft.block.SkullBlock.ROTATION)) {
                st.getWorld().setBlockState(st.getPos(), st.getBlockState().with(net.minecraft.block.SkullBlock.ROTATION, rot & 15));
            }
        }
    }

    public static class EntityEggInfo {
        public final int primaryColor;
        public final int secondaryColor;
        public EntityEggInfo(int primaryColor, int secondaryColor) {
            this.primaryColor = primaryColor;
            this.secondaryColor = secondaryColor;
        }
    }

    @Nullable
    public static EntityEggInfo getSpawnEgg(@Nullable ResourceLocation entityId) {
        if (entityId == null) return null;
        net.minecraft.entity.EntityType<?> type = net.minecraftforge.registries.ForgeRegistries.ENTITIES.getValue(entityId);
        if (type == null) return null;
        net.minecraft.item.SpawnEggItem egg = net.minecraftforge.common.ForgeSpawnEggItem.fromEntityType(type);
        return egg != null ? new EntityEggInfo(egg.getColor(0), egg.getColor(1)) : null;
    }

    public static net.minecraft.loot.LootEntry tableLootEntry(
        ResourceLocation location, int weight, int quality,
        net.minecraft.loot.conditions.ILootCondition[] conditions, String entryName
    ) {
        net.minecraft.loot.LootEntry e = net.minecraft.loot.TableLootEntry.builder(location).weight(weight).quality(quality).build();
        if (entryName != null) LOOT_ENTRY_NAMES.put(e, entryName);
        return e;
    }

    private static final java.util.Map<net.minecraft.loot.LootEntry, String> LOOT_ENTRY_NAMES =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static String getLootEntryName(@Nullable net.minecraft.loot.LootEntry entry) {
        if (entry == null) return "entry";
        String n = LOOT_ENTRY_NAMES.get(entry);
        return n != null ? n : "entry_" + System.identityHashCode(entry);
    }

    public static net.minecraft.loot.LootEntry itemLootEntry(
        net.minecraft.item.Item item, int weight, int quality,
        @Nullable net.minecraft.loot.functions.ILootFunction[] functions,
        @Nullable net.minecraft.loot.conditions.ILootCondition[] conditions,
        @Nullable String entryName
    ) {
        net.minecraft.loot.StandaloneLootEntry.Builder<?> b = net.minecraft.loot.ItemLootEntry.builder(item).weight(weight).quality(quality);
        if (functions != null) {
            for (net.minecraft.loot.functions.ILootFunction fn : functions) {
                if (fn != null) b.acceptFunction(() -> fn);
            }
        }
        if (conditions != null) {
            for (net.minecraft.loot.conditions.ILootCondition cond : conditions) {
                if (cond != null) b.acceptCondition(() -> cond);
            }
        }
        net.minecraft.loot.LootEntry e = b.build();
        if (entryName != null) LOOT_ENTRY_NAMES.put(e, entryName);
        return e;
    }

    public static net.minecraft.loot.LootTable lootTable(@Nullable net.minecraft.loot.LootPool[] pools) {
        net.minecraft.loot.LootTable table = net.minecraft.loot.LootTable.builder().build();
        if (pools != null) {
            for (net.minecraft.loot.LootPool p : pools) {
                if (p != null) table.addPool(p);
            }
        }
        return table;
    }

    public static net.minecraft.loot.functions.ILootFunction setCount(
        @Nullable net.minecraft.loot.conditions.ILootCondition[] conditions,
        net.minecraft.loot.IRandomRange range
    ) {
        net.minecraft.loot.LootFunction.Builder<?> b = net.minecraft.loot.functions.SetCount.builder(range);
        if (conditions != null) {
            for (net.minecraft.loot.conditions.ILootCondition c : conditions) {
                if (c != null) b.acceptCondition(() -> c);
            }
        }
        return b.build();
    }

    public static net.minecraft.loot.functions.ILootFunction enchantWithLevels(
        @Nullable net.minecraft.loot.conditions.ILootCondition[] conditions,
        net.minecraft.loot.IRandomRange range,
        boolean isTreasure
    ) {
        net.minecraft.loot.functions.EnchantWithLevels.Builder b = net.minecraft.loot.functions.EnchantWithLevels.func_215895_a(range);
        if (isTreasure) b.func_216059_e();
        if (conditions != null) {
            for (net.minecraft.loot.conditions.ILootCondition c : conditions) {
                if (c != null) b.acceptCondition(() -> c);
            }
        }
        return b.build();
    }

    public static class SetMetadata implements net.minecraft.loot.functions.ILootFunction {
        public SetMetadata(@Nullable net.minecraft.loot.conditions.ILootCondition[] conditionsIn, @Nullable net.minecraft.loot.RandomValueRange metaRangeIn) {}
        @Override
        public net.minecraft.loot.LootFunctionType getFunctionType() {
            return net.minecraft.loot.functions.LootFunctionManager.SET_COUNT;
        }
        @Override
        public ItemStack apply(ItemStack stack, net.minecraft.loot.LootContext context) {
            return stack;
        }
    }

    @Nullable
    public static net.minecraft.loot.LootTableManager getLootTableManager(@Nullable World world) {
        if (world != null && world.getServer() != null) {
            return world.getServer().getLootTableManager();
        }
        net.minecraft.server.MinecraftServer srv = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
        return srv != null ? srv.getLootTableManager() : null;
    }

    public static net.minecraft.loot.LootPool lootPool(
        net.minecraft.loot.LootEntry[] entries,
        net.minecraft.loot.conditions.ILootCondition[] conditions,
        net.minecraft.loot.RandomValueRange rolls,
        net.minecraft.loot.RandomValueRange bonusRolls,
        String name
    ) {
        net.minecraft.loot.LootPool.Builder b = net.minecraft.loot.LootPool.builder()
            .name(name)
            .rolls(rolls)
            .bonusRolls(bonusRolls.getMin(), bonusRolls.getMax());
        if (entries != null) {
            for (net.minecraft.loot.LootEntry e : entries) {
                if (e != null) b.addEntry(new net.minecraft.loot.LootEntry.Builder() {
                    @Override protected net.minecraft.loot.LootEntry.Builder func_212845_d_() { return this; }
                    @Override public net.minecraft.loot.LootEntry build() { return e; }
                });
            }
        }
        return b.build();
    }

    public interface IEntityMultiPart {
        World getWorld();
        boolean attackEntityFromPart(@Nullable MultiPartEntityPart part, net.minecraft.util.DamageSource source, float damage);
    }

    public static class MultiPartEntityPart extends net.minecraftforge.entity.PartEntity<Entity> {
        public final IEntityMultiPart parent;
        public final String partName;
        public float width;
        public float height;
        public boolean isDead;
        private net.minecraft.entity.EntitySize partSize;

        public MultiPartEntityPart(IEntityMultiPart parent, String partName, float width, float height) {
            super(parent instanceof Entity ? (Entity) parent : null);
            this.parent = parent;
            this.partName = partName;
            this.width = width;
            this.height = height;
            this.partSize = net.minecraft.entity.EntitySize.flexible(width, height);
            this.recalculateSize();
        }

        @Override
        protected void registerData() {}

        @Override
        protected void readAdditional(net.minecraft.nbt.CompoundNBT compound) {}

        @Override
        protected void writeAdditional(net.minecraft.nbt.CompoundNBT compound) {}

        @Override
        public boolean canBeCollidedWith() { return true; }

        @Override
        public boolean attackEntityFrom(net.minecraft.util.DamageSource source, float amount) {
            return !this.isInvulnerableTo(source) && this.parent != null && this.parent.attackEntityFromPart(this, source, amount);
        }

        @Override
        public boolean isEntityEqual(Entity entityIn) {
            return this == entityIn || this.parent == entityIn;
        }

        @Override
        public net.minecraft.entity.EntitySize getSize(net.minecraft.entity.Pose poseIn) {
            return net.minecraft.entity.EntitySize.flexible(Math.max(0.01F, this.width), Math.max(0.01F, this.height));
        }
    }

    public static boolean spawnEntity(@Nullable net.minecraft.world.IWorldWriter world, @Nullable Entity entity) {
        if (world == null || entity == null || entity instanceof net.minecraftforge.entity.PartEntity) {
            return false;
        }
        if (world instanceof net.minecraft.world.server.ServerWorld) {
            net.minecraft.world.server.ServerWorld sw = (net.minecraft.world.server.ServerWorld) world;
            int cx = net.minecraft.util.math.MathHelper.floor(entity.getPosX()) >> 4;
            int cz = net.minecraft.util.math.MathHelper.floor(entity.getPosZ()) >> 4;
            if (!entity.forceSpawn && sw.getChunkProvider().getChunkNow(cx, cz) == null && sw.getChunkProvider().chunkExists(cx, cz)) {
                net.minecraft.server.MinecraftServer srv = sw.getServer();
                if (srv != null && srv.isOnExecutionThread()) {
                    srv.enqueue(new net.minecraft.util.concurrent.TickDelayedTask(srv.getTickCounter(), () -> {
                        if (!entity.removed) {
                            sw.addEntity(entity);
                        }
                    }));
                    return true;
                }
            }
        }
        return world.addEntity(entity);
    }

    public static void removeEntityDangerously(@Nullable World world, @Nullable Entity entity) {
        if (entity != null) entity.remove();
    }

    public interface IWorldGenerator {
        void generate(java.util.Random random, int chunkX, int chunkZ, World world, IChunkGenerator chunkGenerator, net.minecraft.world.chunk.AbstractChunkProvider chunkProvider);
    }

    private static final class RegisteredWorldGen implements Comparable<RegisteredWorldGen> {
        final IWorldGenerator generator;
        final int weight;
        RegisteredWorldGen(IWorldGenerator generator, int weight) {
            this.generator = generator;
            this.weight = weight;
        }
        @Override
        public int compareTo(RegisteredWorldGen o) {
            return Integer.compare(this.weight, o.weight);
        }
    }

    private static final java.util.List<RegisteredWorldGen> WORLD_GENERATORS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile boolean worldGenHookRegistered = false;
    private static final Object WORLDGEN_LOCK = new Object();
    private static final java.util.Map<ServerWorld, java.util.Set<Long>> GENERATED_CHUNKS_BY_WORLD = new java.util.WeakHashMap<>();
    private static final java.util.Map<ServerWorld, java.util.ArrayDeque<Long>> PENDING_CHUNKS_BY_WORLD = new java.util.WeakHashMap<>();

    private static boolean areWorldGenNeighborsLoaded(ServerWorld sw, int cx, int cz) {
        net.minecraft.world.server.ServerChunkProvider cp = sw.getChunkProvider();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!cp.chunkExists(cx + dx, cz + dz)) return false;
            }
        }
        return true;
    }

    public static synchronized void registerWorldGenerator(@Nullable IWorldGenerator generator, int modGenerationWeight) {
        if (generator == null) return;
        WORLD_GENERATORS.add(new RegisteredWorldGen(generator, modGenerationWeight));
        java.util.Collections.sort(WORLD_GENERATORS);
        if (!worldGenHookRegistered) {
            worldGenHookRegistered = true;
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.world.ChunkEvent.Load evt) -> {
                if (!(evt.getWorld() instanceof ServerWorld) || !(evt.getChunk() instanceof net.minecraft.world.chunk.Chunk)) return;
                ServerWorld sw = (ServerWorld) evt.getWorld();
                net.minecraft.world.chunk.Chunk chunk = (net.minecraft.world.chunk.Chunk) evt.getChunk();
                if (chunk.getInhabitedTime() > 0L) return;
                long packed = net.minecraft.util.math.ChunkPos.asLong(chunk.getPos().x, chunk.getPos().z);
                synchronized (WORLDGEN_LOCK) {
                    java.util.Set<Long> seen = GENERATED_CHUNKS_BY_WORLD.computeIfAbsent(sw, w -> new java.util.HashSet<>());
                    if (seen.add(packed)) {
                        PENDING_CHUNKS_BY_WORLD.computeIfAbsent(sw, w -> new java.util.ArrayDeque<>()).addLast(packed);
                    }
                }
            });
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.world.WorldEvent.Unload evt) -> {
                if (!(evt.getWorld() instanceof ServerWorld)) return;
                ServerWorld sw = (ServerWorld) evt.getWorld();
                synchronized (WORLDGEN_LOCK) {
                    GENERATED_CHUNKS_BY_WORLD.remove(sw);
                    PENDING_CHUNKS_BY_WORLD.remove(sw);
                }
            });
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TickEvent.WorldTickEvent evt) -> {
                if (evt.phase != net.minecraftforge.event.TickEvent.Phase.END || !(evt.world instanceof ServerWorld)) return;
                ServerWorld sw = (ServerWorld) evt.world;
                java.util.List<Long> ready = new java.util.ArrayList<>();
                synchronized (WORLDGEN_LOCK) {
                    java.util.ArrayDeque<Long> q = PENDING_CHUNKS_BY_WORLD.get(sw);
                    if (q == null || q.isEmpty()) return;
                    int checked = 0;
                    int limit = Math.min(q.size(), 64);
                    while (checked < limit && ready.size() < 8 && !q.isEmpty()) {
                        long packed = q.pollFirst();
                        checked++;
                        int cx = net.minecraft.util.math.ChunkPos.getX(packed);
                        int cz = net.minecraft.util.math.ChunkPos.getZ(packed);
                        if (areWorldGenNeighborsLoaded(sw, cx, cz)) {
                            ready.add(packed);
                        } else {
                            q.addLast(packed);
                        }
                    }
                }
                if (ready.isEmpty()) return;
                long worldSeed = sw.getSeed();
                java.util.Random fmlRandom = new java.util.Random(worldSeed);
                long xSeed = (fmlRandom.nextLong() >> 2) + 1L;
                long zSeed = (fmlRandom.nextLong() >> 2) + 1L;
                IChunkGenerator compatGen = new ChunkGeneratorOverworld();
                for (long packed : ready) {
                    int cx = net.minecraft.util.math.ChunkPos.getX(packed);
                    int cz = net.minecraft.util.math.ChunkPos.getZ(packed);
                    long chunkSeed = (xSeed * cx + zSeed * cz) ^ worldSeed;
                    for (RegisteredWorldGen entry : WORLD_GENERATORS) {
                        fmlRandom.setSeed(chunkSeed);
                        try {
                            entry.generator.generate(fmlRandom, cx, cz, sw, compatGen, sw.getChunkProvider());
                        } catch (Throwable ignored) {}
                    }
                }
            });
        }
    }

    public static final class IntCache {
        public static int intCacheSize = 256;
        public static final java.util.List<int[]> freeSmallArrays = new java.util.ArrayList<>();
        public static final java.util.List<int[]> inUseSmallArrays = new java.util.ArrayList<>();
        public static final java.util.List<int[]> freeLargeArrays = new java.util.ArrayList<>();
        public static final java.util.List<int[]> inUseLargeArrays = new java.util.ArrayList<>();
        public static synchronized int[] getIntCache(int size) { return new int[Math.max(0, size)]; }
        public static synchronized void resetIntCache() {
            freeSmallArrays.clear();
            inUseSmallArrays.clear();
            freeLargeArrays.clear();
            inUseLargeArrays.clear();
        }
        public static synchronized String getCacheSizes() { return "cache: 0, tcache: 0, allocated: 0, tallocated: 0"; }
    }

    public static class SaveHandlerMP {
        public SaveHandlerMP() {}
    }

    public static class BlockTorch extends net.minecraft.block.Block {
        public static final net.minecraft.state.DirectionProperty FACING =
            net.minecraft.state.DirectionProperty.create("facing", d -> d != Direction.DOWN);
        private static final net.minecraft.util.math.shapes.VoxelShape STANDING_SHAPE =
            net.minecraft.block.Block.makeCuboidShape(6.0D, 0.0D, 6.0D, 10.0D, 10.0D, 10.0D);

        public BlockTorch() {
            this(net.minecraft.block.AbstractBlock.Properties.create(net.minecraft.block.material.Material.MISCELLANEOUS)
                .doesNotBlockMovement()
                .zeroHardnessAndResistance()
                .sound(net.minecraft.block.SoundType.WOOD));
        }

        public BlockTorch(net.minecraft.block.AbstractBlock.Properties props) {
            super(props);
            this.setDefaultState(this.stateContainer.getBaseState().with(FACING, Direction.UP));
        }

        protected void setTickRandomly(boolean value) {}
        protected void setLightLevel(float value) {}

        @Override
        protected void fillStateContainer(net.minecraft.state.StateContainer.Builder<net.minecraft.block.Block, net.minecraft.block.BlockState> builder) {
            builder.add(FACING);
        }

        @Override
        public net.minecraft.util.math.shapes.VoxelShape getShape(net.minecraft.block.BlockState state, net.minecraft.world.IBlockReader worldIn, BlockPos pos, net.minecraft.util.math.shapes.ISelectionContext context) {
            return STANDING_SHAPE;
        }

        @Nullable
        @Override
        public net.minecraft.block.BlockState getStateForPlacement(net.minecraft.item.BlockItemUseContext context) {
            Direction face = context.getFace();
            return this.getDefaultState().with(FACING, face == Direction.DOWN ? Direction.UP : face);
        }

        public static net.minecraft.block.BlockState vanillaTorchState(@Nullable Direction facing) {
            if (facing == null || facing.getAxis().isVertical()) {
                return net.minecraft.block.Blocks.TORCH.getDefaultState();
            }
            return net.minecraft.block.Blocks.WALL_TORCH.getDefaultState().with(net.minecraft.block.WallTorchBlock.HORIZONTAL_FACING, facing);
        }
    }

    public static final class LegacyArmorMaterial implements net.minecraft.item.IArmorMaterial {
        private static final int[] MAX_DAMAGE_ARRAY = new int[]{13, 15, 16, 11};
        private final String name;
        private final int maxDamageFactor;
        private final int[] damageReductionAmountArray;
        private final int enchantability;
        private final net.minecraft.util.SoundEvent soundEvent;
        private final float toughness;
        private net.minecraft.item.crafting.Ingredient repairMaterial = net.minecraft.item.crafting.Ingredient.EMPTY;

        public LegacyArmorMaterial(String name, int maxDamageFactor, int[] damageReductionAmountArray, int enchantability, net.minecraft.util.SoundEvent soundEvent, float toughness) {
            this.name = name != null ? name : "custom";
            this.maxDamageFactor = maxDamageFactor;
            this.damageReductionAmountArray = damageReductionAmountArray != null ? damageReductionAmountArray.clone() : new int[]{1, 2, 3, 1};
            this.enchantability = enchantability;
            this.soundEvent = soundEvent != null ? soundEvent : net.minecraft.util.SoundEvents.ITEM_ARMOR_EQUIP_IRON;
            this.toughness = toughness;
        }

        public LegacyArmorMaterial setRepairItem(@Nullable ItemStack stack) {
            this.repairMaterial = (stack != null && !stack.isEmpty()) ? net.minecraft.item.crafting.Ingredient.fromStacks(stack) : net.minecraft.item.crafting.Ingredient.EMPTY;
            return this;
        }

        @Override public int getDurability(net.minecraft.inventory.EquipmentSlotType slotIn) { return MAX_DAMAGE_ARRAY[slotIn.getIndex()] * this.maxDamageFactor; }
        @Override public int getDamageReductionAmount(net.minecraft.inventory.EquipmentSlotType slotIn) {
            int idx = slotIn.getIndex();
            return (idx >= 0 && idx < this.damageReductionAmountArray.length) ? this.damageReductionAmountArray[idx] : 0;
        }
        @Override public int getEnchantability() { return this.enchantability; }
        @Override public net.minecraft.util.SoundEvent getSoundEvent() { return this.soundEvent; }
        @Override public net.minecraft.item.crafting.Ingredient getRepairMaterial() { return this.repairMaterial; }
        @Override public String getName() { return this.name; }
        @Override public float getToughness() { return this.toughness; }
        @Override public float getKnockbackResistance() { return 0.0F; }
    }

    public static final class LegacyItemTier implements net.minecraft.item.IItemTier {
        private final int harvestLevel;
        private final int maxUses;
        private final float efficiency;
        private final float attackDamage;
        private final int enchantability;
        private net.minecraft.item.crafting.Ingredient repairMaterial = net.minecraft.item.crafting.Ingredient.EMPTY;

        public LegacyItemTier(int harvestLevel, int maxUses, float efficiency, float attackDamage, int enchantability) {
            this.harvestLevel = harvestLevel;
            this.maxUses = maxUses;
            this.efficiency = efficiency;
            this.attackDamage = attackDamage;
            this.enchantability = enchantability;
        }

        public LegacyItemTier setRepairItem(@Nullable ItemStack stack) {
            this.repairMaterial = (stack != null && !stack.isEmpty()) ? net.minecraft.item.crafting.Ingredient.fromStacks(stack) : net.minecraft.item.crafting.Ingredient.EMPTY;
            return this;
        }

        @Override public int getMaxUses() { return this.maxUses; }
        @Override public float getEfficiency() { return this.efficiency; }
        @Override public float getAttackDamage() { return this.attackDamage; }
        @Override public int getHarvestLevel() { return this.harvestLevel; }
        @Override public int getEnchantability() { return this.enchantability; }
        @Override public net.minecraft.item.crafting.Ingredient getRepairMaterial() { return this.repairMaterial; }
    }

    public static LegacyArmorMaterial addArmorMaterial(String name, String textureName, int durability, int[] reductionAmounts, int enchantability, net.minecraft.util.SoundEvent soundOnEquip, float toughness) {
        return new LegacyArmorMaterial(textureName != null ? textureName : name, durability, reductionAmounts, enchantability, soundOnEquip, toughness);
    }

    public static LegacyArmorMaterial addArmorMaterial(String name, String textureName, int durability, int[] reductionAmounts, int enchantability, net.minecraft.util.SoundEvent soundOnEquip) {
        return addArmorMaterial(name, textureName, durability, reductionAmounts, enchantability, soundOnEquip, 0.0F);
    }

    public static LegacyItemTier addToolMaterial(String name, int harvestLevel, int maxUses, float efficiency, float damage, int enchantability) {
        return new LegacyItemTier(harvestLevel, maxUses, efficiency, damage, enchantability);
    }

    public static <T> T setRepairItem(T material, @Nullable ItemStack stack) {
        if (material instanceof LegacyArmorMaterial) ((LegacyArmorMaterial) material).setRepairItem(stack);
        else if (material instanceof LegacyItemTier) ((LegacyItemTier) material).setRepairItem(stack);
        return material;
    }

    public static net.minecraft.tileentity.BannerPattern addBannerPattern(String enumName, @Nullable Object[] paramVals) {
        String fileName = (paramVals != null && paramVals.length > 0 && paramVals[0] != null) ? String.valueOf(paramVals[0]) : enumName.toLowerCase(java.util.Locale.ROOT);
        String hashName = (paramVals != null && paramVals.length > 1 && paramVals[1] != null) ? String.valueOf(paramVals[1]) : fileName;
        boolean hasItem = paramVals != null && paramVals.length > 2 && paramVals[2] instanceof ItemStack && !((ItemStack) paramVals[2]).isEmpty();
        return net.minecraft.tileentity.BannerPattern.create(enumName, fileName, hashName, hasItem);
    }

    public static ItemStack makeBanner(@Nullable net.minecraft.item.DyeColor color, @Nullable net.minecraft.nbt.ListNBT patterns) {
        net.minecraft.block.Block bannerBlock = net.minecraft.block.BannerBlock.forColor(color != null ? color : net.minecraft.item.DyeColor.WHITE);
        ItemStack stack = new ItemStack(bannerBlock);
        if (patterns != null && !patterns.isEmpty()) {
            stack.getOrCreateChildTag("BlockEntityTag").put("Patterns", patterns);
        }
        return stack;
    }

    private static final java.util.Map<ResourceLocation, Class<? extends Entity>> ENTITY_CLASS_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    public static void bindEntityClass(ResourceLocation id, Class<? extends Entity> cls) {
        Class<? extends Entity> prior = ENTITY_CLASS_CACHE.putIfAbsent(id, cls);
        if (prior != null && prior != cls) throw new IllegalStateException("Conflicting entity " + id);
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    private static final class ClientWorldAccess {
        @Nullable
        static World get() { return net.minecraft.client.Minecraft.getInstance().world; }
    }

    @Nullable
    public static Class<? extends Entity> getEntityClass(@Nullable net.minecraft.entity.EntityType<?> type) {
        return type != null ? getEntityClass(type.getRegistryName()) : null;
    }

    @Nullable
    public static Class<? extends Entity> getEntityClassFromName(@Nullable String name) {
        if (name == null || name.isEmpty()) return null;
        return getEntityClass(ResourceLocation.tryCreate(name));
    }

    public static net.minecraft.util.Direction getSkullFacing(@Nullable net.minecraft.block.BlockState state) {
        if (state != null && state.hasProperty(net.minecraft.block.WallSkullBlock.FACING)) {
            return state.get(net.minecraft.block.WallSkullBlock.FACING);
        }
        return net.minecraft.util.Direction.UP;
    }

    public static void setSpawnerEntityId(@Nullable net.minecraft.world.spawner.AbstractSpawner spawner, @Nullable ResourceLocation id) {
        if (spawner == null || id == null) return;
        net.minecraft.entity.EntityType<?> type = net.minecraftforge.registries.ForgeRegistries.ENTITIES.getValue(id);
        if (type != null) {
            spawner.setEntityType(type);
        }
    }

    public static IChunkGenerator getLegacyChunkGenerator(@Nullable World world) {
        return new IChunkGenerator() {};
    }

    public static final class BlockHugeMushroom {
        public static final Object VARIANT = new Object();

        public enum EnumType implements net.minecraft.util.IStringSerializable {
            NORTH_WEST(1, "north_west"),
            NORTH(2, "north"),
            NORTH_EAST(3, "north_east"),
            WEST(4, "west"),
            CENTER(5, "center"),
            EAST(6, "east"),
            SOUTH_WEST(7, "south_west"),
            SOUTH(8, "south"),
            SOUTH_EAST(9, "south_east"),
            STEM(10, "stem"),
            ALL_INSIDE(0, "all_inside"),
            ALL_OUTSIDE(14, "all_outside"),
            ALL_STEM(15, "all_stem");

            private final int meta;
            private final String name;
            EnumType(int meta, String name) { this.meta = meta; this.name = name; }
            public int getMetadata() { return this.meta; }
            @Override public String getString() { return this.name; }
            public static EnumType byMetadata(int meta) {
                for (EnumType t : values()) {
                    if (t.meta == meta) return t;
                }
                return ALL_OUTSIDE;
            }
        }

        public static net.minecraft.block.BlockState apply(net.minecraft.block.BlockState base, @Nullable EnumType type) {
            if (base == null || type == null || !(base.getBlock() instanceof net.minecraft.block.HugeMushroomBlock)) return base;
            boolean up = type == EnumType.NORTH_WEST || type == EnumType.NORTH || type == EnumType.NORTH_EAST || type == EnumType.WEST || type == EnumType.CENTER || type == EnumType.EAST || type == EnumType.SOUTH_WEST || type == EnumType.SOUTH || type == EnumType.SOUTH_EAST || type == EnumType.ALL_OUTSIDE;
            boolean down = type == EnumType.ALL_OUTSIDE;
            boolean north = type == EnumType.NORTH_WEST || type == EnumType.NORTH || type == EnumType.NORTH_EAST || type == EnumType.STEM || type == EnumType.ALL_OUTSIDE || type == EnumType.ALL_STEM;
            boolean south = type == EnumType.SOUTH_WEST || type == EnumType.SOUTH || type == EnumType.SOUTH_EAST || type == EnumType.STEM || type == EnumType.ALL_OUTSIDE || type == EnumType.ALL_STEM;
            boolean east = type == EnumType.NORTH_EAST || type == EnumType.EAST || type == EnumType.SOUTH_EAST || type == EnumType.STEM || type == EnumType.ALL_OUTSIDE || type == EnumType.ALL_STEM;
            boolean west = type == EnumType.NORTH_WEST || type == EnumType.WEST || type == EnumType.SOUTH_WEST || type == EnumType.STEM || type == EnumType.ALL_OUTSIDE || type == EnumType.ALL_STEM;
            return base.with(net.minecraft.block.HugeMushroomBlock.UP, up)
                .with(net.minecraft.block.HugeMushroomBlock.DOWN, down)
                .with(net.minecraft.block.HugeMushroomBlock.NORTH, north)
                .with(net.minecraft.block.HugeMushroomBlock.SOUTH, south)
                .with(net.minecraft.block.HugeMushroomBlock.EAST, east)
                .with(net.minecraft.block.HugeMushroomBlock.WEST, west);
        }
    }

    @Nullable
    public static Class<? extends Entity> getEntityClass(@Nullable ResourceLocation id) {
        if (id == null) return null;
        Class<? extends Entity> cached = ENTITY_CLASS_CACHE.get(id);
        if (cached != null) return cached;
        net.minecraft.entity.EntityType<?> type = net.minecraftforge.registries.ForgeRegistries.ENTITIES.getValue(id);
        if (type == null) return null;
        World w = null;
        net.minecraft.server.MinecraftServer srv = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
        if (srv != null) w = srv.getWorld(World.OVERWORLD);
        if (w == null && net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT) {
            w = net.minecraftforge.fml.DistExecutor.unsafeCallWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> ClientWorldAccess::get);
        }
        if (w == null) return null;
        try {
            Entity created = type.create(w);
            if (created != null) {
                Class<? extends Entity> cls = created.getClass();
                ENTITY_CLASS_CACHE.put(id, cls);
                return cls;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public interface IEntityOwnable {
        @Nullable java.util.UUID getOwnerId();
        @Nullable Entity getOwner();
    }

    @Nullable
    public static java.util.UUID getOwnerId(@Nullable Object obj) {
        if (obj instanceof IEntityOwnable) return ((IEntityOwnable) obj).getOwnerId();
        if (obj instanceof net.minecraft.entity.passive.TameableEntity) return ((net.minecraft.entity.passive.TameableEntity) obj).getOwnerId();
        if (obj instanceof net.minecraft.entity.passive.horse.AbstractHorseEntity) return ((net.minecraft.entity.passive.horse.AbstractHorseEntity) obj).getOwnerUniqueId();
        return null;
    }

    @Nullable
    public static Entity getOwner(@Nullable Object obj) {
        if (obj instanceof IEntityOwnable) return ((IEntityOwnable) obj).getOwner();
        if (obj instanceof net.minecraft.entity.passive.TameableEntity) return ((net.minecraft.entity.passive.TameableEntity) obj).getOwner();
        if (obj instanceof net.minecraft.entity.passive.horse.AbstractHorseEntity) {
            net.minecraft.entity.passive.horse.AbstractHorseEntity horse = (net.minecraft.entity.passive.horse.AbstractHorseEntity) obj;
            java.util.UUID id = horse.getOwnerUniqueId();
            return id != null && horse.world != null ? horse.world.getPlayerByUuid(id) : null;
        }
        return null;
    }

    public interface IProjectile {
        void shoot(double x, double y, double z, float velocity, float inaccuracy);
        default void setDirectionAndMovement(net.minecraft.entity.Entity shooter, float pitch, float yaw, float pitchOffset, float velocity, float inaccuracy) {
            float x = -net.minecraft.util.math.MathHelper.sin(yaw * ((float) Math.PI / 180F)) * net.minecraft.util.math.MathHelper.cos(pitch * ((float) Math.PI / 180F));
            float y = -net.minecraft.util.math.MathHelper.sin((pitch + pitchOffset) * ((float) Math.PI / 180F));
            float z = net.minecraft.util.math.MathHelper.cos(yaw * ((float) Math.PI / 180F)) * net.minecraft.util.math.MathHelper.cos(pitch * ((float) Math.PI / 180F));
            this.shoot(x, y, z, velocity, inaccuracy);
        }
    }

    public static final class ForgeModContainer {
        public static boolean logCascadingWorldGeneration = false;
        public static double zombieBabyChance = 0.05D;
        public static int dimensionUnloadQueueDelay = 0;
        public static boolean forgeLightPipelineEnabled = true;
        private ForgeModContainer() {}
    }

    public static final class DyeUtils {
        private DyeUtils() {}
        public static boolean isDye(@Nullable ItemStack stack) {
            return stack != null && !stack.isEmpty() && net.minecraft.item.DyeColor.getColor(stack) != null;
        }
        public static java.util.Optional<net.minecraft.item.DyeColor> colorFromStack(@Nullable ItemStack stack) {
            return stack == null || stack.isEmpty() ? java.util.Optional.empty() : java.util.Optional.ofNullable(net.minecraft.item.DyeColor.getColor(stack));
        }
        public static int rawDyeDamageFromStack(@Nullable ItemStack stack) {
            net.minecraft.item.DyeColor c = stack == null || stack.isEmpty() ? null : net.minecraft.item.DyeColor.getColor(stack);
            return c != null ? 15 - c.getId() : -1;
        }
    }

    public static final class FurnaceRecipes {
        private static final FurnaceRecipes INSTANCE = new FurnaceRecipes();
        private final Map<ItemStack, ItemStack> legacyMap = new java.util.LinkedHashMap<>();
        public static FurnaceRecipes instance() { return INSTANCE; }
        public Map<ItemStack, ItemStack> getSmeltingList() { return legacyMap; }
        public ItemStack getSmeltingResult(ItemStack stack) { return ModporterLegacyWorldCompat.getSmeltingResult(stack); }
        public void addSmeltingRecipe(ItemStack input, ItemStack output, float xp) {
            if (input != null && output != null) legacyMap.put(input, output);
        }
        public void addSmelting(net.minecraft.block.Block input, ItemStack output, float xp) {
            if (input != null) addSmeltingRecipe(new ItemStack(input), output, xp);
        }
        public void addSmelting(net.minecraft.item.Item input, ItemStack output, float xp) {
            if (input != null) addSmeltingRecipe(new ItemStack(input), output, xp);
        }
        public float getSmeltingExperience(ItemStack stack) { return 0.0F; }
    }

    public static class WorldSettings {
        private final long seed;
        private final net.minecraft.world.GameType gameType;
        private final boolean mapFeaturesEnabled;
        private final boolean hardcoreEnabled;
        private final WorldType terrainType;
        public WorldSettings(long seedIn, net.minecraft.world.GameType gameType, boolean enableMapFeatures, boolean hardcoreMode, WorldType worldTypeIn) {
            this.seed = seedIn;
            this.gameType = gameType != null ? gameType : net.minecraft.world.GameType.SURVIVAL;
            this.mapFeaturesEnabled = enableMapFeatures;
            this.hardcoreEnabled = hardcoreMode;
            this.terrainType = worldTypeIn != null ? worldTypeIn : WorldType.DEFAULT;
        }
        public long getSeed() { return seed; }
        public net.minecraft.world.GameType getGameType() { return gameType; }
        public boolean isMapFeaturesEnabled() { return mapFeaturesEnabled; }
        public boolean getHardcoreEnabled() { return hardcoreEnabled; }
        public WorldType getTerrainType() { return terrainType; }
    }

    public static class LegacyWorldInfo implements net.minecraft.world.storage.ISpawnWorldInfo {
        private int spawnX = 0, spawnY = 64, spawnZ = 0;
        private float spawnAngle = 0.0F;
        private boolean raining = false;
        private boolean initialized = true;
        private final boolean mapFeatures;
        private final boolean hardcore;
        private final WorldType terrainType;
        private final net.minecraft.world.GameRules rules = new net.minecraft.world.GameRules();

        public LegacyWorldInfo(@Nullable WorldSettings settings, @Nullable String name) {
            this.mapFeatures = settings == null || settings.isMapFeaturesEnabled();
            this.hardcore = settings != null && settings.getHardcoreEnabled();
            this.terrainType = settings != null ? settings.getTerrainType() : WorldType.DEFAULT;
        }

        public void setServerInitialized(boolean initializedIn) { this.initialized = initializedIn; }
        public boolean isInitialized() { return this.initialized; }
        public boolean isMapFeaturesEnabled() { return this.mapFeatures; }
        public WorldType getTerrainType() { return this.terrainType; }
        public void setSpawn(BlockPos spawnPoint) { setSpawn(spawnPoint, 0.0F); }
        @Override public void setSpawn(BlockPos spawnPoint, float angle) {
            if (spawnPoint != null) { this.spawnX = spawnPoint.getX(); this.spawnY = spawnPoint.getY(); this.spawnZ = spawnPoint.getZ(); }
            this.spawnAngle = angle;
        }
        @Override public void setSpawnX(int x) { this.spawnX = x; }
        @Override public void setSpawnY(int y) { this.spawnY = y; }
        @Override public void setSpawnZ(int z) { this.spawnZ = z; }
        @Override public void setSpawnAngle(float angle) { this.spawnAngle = angle; }
        @Override public int getSpawnX() { return spawnX; }
        @Override public int getSpawnY() { return spawnY; }
        @Override public int getSpawnZ() { return spawnZ; }
        @Override public float getSpawnAngle() { return spawnAngle; }
        @Override public long getGameTime() { return 0L; }
        @Override public long getDayTime() { return 0L; }
        @Override public boolean isThundering() { return false; }
        @Override public boolean isRaining() { return raining; }
        @Override public void setRaining(boolean isRaining) { this.raining = isRaining; }
        @Override public boolean isHardcore() { return hardcore; }
        @Override public net.minecraft.world.GameRules getGameRulesInstance() { return rules; }
        @Override public net.minecraft.world.Difficulty getDifficulty() { return net.minecraft.world.Difficulty.NORMAL; }
        @Override public boolean isDifficultyLocked() { return false; }
    }

    public static class BiomeProvider {
        public BiomeProvider() {}
        public BiomeProvider(net.minecraft.world.storage.IWorldInfo worldInfo) {}
        public GenLayer[] getModdedBiomeGenerators(WorldType worldType, long seed, GenLayer[] original) {
            return original;
        }
        public net.minecraft.world.biome.Biome getBiome(BlockPos pos) {
            return net.minecraft.world.biome.BiomeRegistry.PLAINS;
        }
        public net.minecraft.world.biome.Biome getBiome(BlockPos pos, @Nullable net.minecraft.world.biome.Biome defaultBiome) {
            return defaultBiome != null ? defaultBiome : net.minecraft.world.biome.BiomeRegistry.PLAINS;
        }
        public List<net.minecraft.world.biome.Biome> getBiomesToSpawnIn() {
            return Collections.singletonList(net.minecraft.world.biome.BiomeRegistry.PLAINS);
        }
        @Nullable
        public BlockPos findBiomePosition(int x, int z, int range, List<net.minecraft.world.biome.Biome> biomes, java.util.Random random) {
            return new BlockPos(x, 64, z);
        }
        public net.minecraft.world.biome.Biome[] getBiomes(@Nullable net.minecraft.world.biome.Biome[] oldBiomeList, int x, int z, int width, int depth, boolean cacheFlag) {
            int len = Math.max(0, width * depth);
            net.minecraft.world.biome.Biome[] arr = (oldBiomeList != null && oldBiomeList.length >= len) ? oldBiomeList : new net.minecraft.world.biome.Biome[len];
            java.util.Arrays.fill(arr, net.minecraft.world.biome.BiomeRegistry.PLAINS);
            return arr;
        }
        public net.minecraft.world.biome.Biome[] getBiomes(@Nullable net.minecraft.world.biome.Biome[] listToReuse, int x, int z, int width, int length) {
            return getBiomes(listToReuse, x, z, width, length, true);
        }
        public net.minecraft.world.biome.Biome[] getBiomesForGeneration(@Nullable net.minecraft.world.biome.Biome[] biomes, int x, int z, int width, int height) {
            return getBiomes(biomes, x, z, width, height, true);
        }
        public boolean areBiomesViable(int x, int z, int radius, java.util.List<net.minecraft.world.biome.Biome> allowed) {
            return true;
        }
        public void cleanupCache() {}
        public float getTemperatureAtHeight(float temp, int y) { return temp; }
    }

    public static class BiomeProviderSingle extends BiomeProvider {
        private final net.minecraft.world.biome.Biome biome;
        public BiomeProviderSingle(net.minecraft.world.biome.Biome biomeIn) {
            this.biome = biomeIn;
        }
        @Override
        public net.minecraft.world.biome.Biome getBiome(BlockPos pos) {
            return this.biome != null ? this.biome : super.getBiome(pos);
        }
        @Override
        public List<net.minecraft.world.biome.Biome> getBiomesToSpawnIn() {
            return this.biome != null ? Collections.singletonList(this.biome) : super.getBiomesToSpawnIn();
        }
    }

    public static class WorldProvider {
        public enum WorldSleepResult { ALLOW, DENY, BED_EXPLODES }
        @Nullable protected World world;
        private int dimension = 0;
        protected boolean nether = false;
        protected boolean hasSkyLight = true;
        protected BiomeProvider biomeProvider = new BiomeProvider();
        protected final float[] lightBrightnessTable = new float[16];

        public void setWorld(@Nullable World worldIn) { this.world = worldIn; }
        protected void init() {}
        @Nullable public IChunkGenerator createChunkGenerator() { return null; }
        public float[] getLightBrightnessTable() { return this.lightBrightnessTable; }
        protected void generateLightBrightnessTable() {
            float f = 0.0F;
            for (int i = 0; i <= 15; ++i) {
                float f1 = 1.0F - (float) i / 15.0F;
                this.lightBrightnessTable[i] = (1.0F - f1) / (f1 * 3.0F + 1.0F) * (1.0F - f) + f;
            }
        }
        public void setDimension(int dim) { this.dimension = dim; }
        public int getDimension() {
            if (world != null) return dimensionId(world.getDimensionKey());
            return dimension;
        }
        public boolean isNether() { return this.nether || getDimension() == -1; }
        public boolean isSurfaceWorld() { return getDimension() == 0; }
        public boolean hasSkyLight() { return getDimension() == 0; }
        public boolean doesWaterVaporize() { return isNether(); }
        public boolean canRespawnHere() { return world != null ? world.getDimensionType().doesBedWork() : isSurfaceWorld(); }
        public WorldSleepResult canSleepAt(net.minecraft.entity.player.PlayerEntity player, BlockPos pos) { return canRespawnHere() ? WorldSleepResult.ALLOW : WorldSleepResult.BED_EXPLODES; }
        public boolean isDaytime() { return world == null || world.isDaytime(); }
        public int getAverageGroundLevel() { return 64; }
        public double getHorizon() { return world != null ? 63.0D : 0.0D; }
        public double getMovementFactor() { return isNether() ? 8.0D : 1.0D; }
        public BiomeProvider getBiomeProvider() { return biomeProvider; }
        public net.minecraft.world.biome.Biome getBiomeForCoords(BlockPos pos) { return biomeProvider != null ? biomeProvider.getBiome(pos) : net.minecraft.world.biome.BiomeRegistry.PLAINS; }
        public float calculateCelestialAngle(long worldTime, float partialTicks) { return 0.0F; }
        @Nullable public float[] calcSunriseSunsetColors(float celestialAngle, float partialTicks) { return null; }
        public net.minecraft.util.math.vector.Vector3d getFogColor(float p1, float p2) { return new net.minecraft.util.math.vector.Vector3d(0.75D, 0.85D, 1.0D); }
        public net.minecraft.util.math.vector.Vector3d getSkyColor(Entity cameraEntity, float partialTicks) { return new net.minecraft.util.math.vector.Vector3d(0.5D, 0.7D, 1.0D); }
        public float getStarBrightness(float par1) { return 0.0F; }
        public boolean canBlockFreeze(BlockPos pos, boolean byWater) { return false; }
        public boolean canDoLightning(net.minecraft.world.chunk.Chunk chunk) { return true; }
        public boolean canDoRainSnowIce(net.minecraft.world.chunk.Chunk chunk) { return true; }
        public void setAllowedSpawnTypes(boolean allowHostile, boolean allowPeaceful) {}
        public int getRespawnDimension(net.minecraft.entity.player.ServerPlayerEntity player) { return canRespawnHere() ? getDimension() : 0; }
        public boolean isSkyColored() { return true; }
        public float getCloudHeight() { return 128.0F; }
        @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
        public net.minecraft.util.math.vector.Vector3d getCloudColor(float partialTicks) { return new net.minecraft.util.math.vector.Vector3d(1.0D, 1.0D, 1.0D); }
        @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
        public double getVoidFogYFactor() { return 0.03125D; }
        public boolean shouldClientCheckLighting() { return false; }
        public boolean canSnowAt(BlockPos pos, boolean checkLight) { return false; }
        public void calculateInitialWeather() {}
        public boolean canDropChunk(int x, int z) { return true; }
        public void setWorldTime(long time) {}
        public long getWorldTime() { return world != null ? world.getDayTime() : 0L; }
        public boolean canCoordinateBeSpawn(int x, int z) { return true; }
        @Nullable public String getSaveFolder() { return null; }
        public boolean doesXZShowFog(int x, int z) { return false; }
        public void updateWeather() {}
        public void resetRainAndThunder() {}
        @Nullable public net.minecraft.world.DimensionType getDimensionType() { return null; }
        @Nullable public net.minecraftforge.client.IRenderHandler getSkyRenderer() { return null; }
        @Nullable public net.minecraftforge.client.IRenderHandler getCloudRenderer() { return null; }
        @Nullable public net.minecraftforge.client.IRenderHandler getWeatherRenderer() { return null; }
        public net.minecraft.util.math.BlockPos getSpawnPoint() {
            if (world instanceof ServerWorld) return ((ServerWorld) world).getSpawnPoint();
            if (world != null && world.getWorldInfo() instanceof net.minecraft.world.storage.ISpawnWorldInfo) {
                net.minecraft.world.storage.ISpawnWorldInfo info = (net.minecraft.world.storage.ISpawnWorldInfo) world.getWorldInfo();
                return new net.minecraft.util.math.BlockPos(info.getSpawnX(), info.getSpawnY(), info.getSpawnZ());
            }
            return net.minecraft.util.math.BlockPos.ZERO;
        }
        public float getSunBrightnessFactor(float partialTicks) {
            if (world == null) return 1.0F;
            return net.minecraft.util.math.MathHelper.clamp(
                net.minecraft.util.math.MathHelper.cos(world.getCelestialAngleRadians(partialTicks)) * 2.0F + 0.5F,
                0.2F,
                1.0F
            );
        }
        public float getSunBrightness(float partialTicks) { return getSunBrightnessFactor(partialTicks); }
        public net.minecraft.util.math.BlockPos getRandomizedSpawnPoint() { return getSpawnPoint(); }
        public net.minecraft.world.biome.Biome getBiome(BlockPos pos) { return getBiomeForCoords(pos); }
        public void setSkyRenderer(@Nullable net.minecraftforge.client.IRenderHandler renderer) {}
        public void setCloudRenderer(@Nullable net.minecraftforge.client.IRenderHandler renderer) {}
        public void setWeatherRenderer(@Nullable net.minecraftforge.client.IRenderHandler renderer) {}
    }

    public static volatile boolean LEGACY_ANAGLYPH = false;

    public static net.minecraft.util.RegistryKey<World> worldKeyForDimensionId(int dimId) {
        return dimensionKey(dimId);
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    public static net.minecraft.world.DimensionType clientDimensionType(int dimId) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        net.minecraft.util.RegistryKey<World> key = dimensionKey(dimId);
        if (mc.world != null && mc.world.getDimensionKey() == key) return mc.world.getDimensionType();
        return net.minecraft.util.registry.DynamicRegistries.func_239770_b_()
            .func_230520_a_()
            .getOrThrow(dimId == -1 ? net.minecraft.world.DimensionType.THE_NETHER :
                dimId == 1 ? net.minecraft.world.DimensionType.THE_END : net.minecraft.world.DimensionType.OVERWORLD);
    }

    @Nullable
    public static net.minecraft.world.chunk.Chunk provideChunk(@Nullable net.minecraft.world.chunk.AbstractChunkProvider cp, int x, int z) {
        return cp != null ? cp.getChunk(x, z, true) : null;
    }

    public static boolean isChunkLoaded(@Nullable net.minecraft.world.chunk.Chunk chunk) {
        return chunk != null && !chunk.isEmpty();
    }

    public static void doPreChunk(@Nullable World world, int x, int z, boolean load) {}

    public static void invalidateBlockReceiveRegion(@Nullable World world, int x1, int y1, int z1, int x2, int y2, int z2) {}

    public static void readChunkFromPacket(@Nullable net.minecraft.world.chunk.Chunk chunk, @Nullable net.minecraft.network.PacketBuffer buf, int mask, boolean fullChunk) {
        if (chunk != null && buf != null && chunk.getBiomes() != null) {
            chunk.read(chunk.getBiomes(), buf, new net.minecraft.nbt.CompoundNBT(), mask);
        }
    }

    public static void markBlockRangeForRenderUpdate(@Nullable Object target, int x1, int y1, int z1, int x2, int y2, int z2) {}

    public static void resetRelightChecks(@Nullable net.minecraft.world.chunk.Chunk chunk) {}

    public static void setSpawnPoint(@Nullable World world, @Nullable net.minecraft.util.math.BlockPos pos) {
        if (world == null || pos == null) return;
        if (world instanceof ServerWorld) {
            ((ServerWorld) world).setSpawnLocation(pos, 0.0F);
        } else if (world.isRemote) {
            ClientSpawnHelper.setSpawn(world, pos);
        }
    }

    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
    private static final class ClientSpawnHelper {
        static void setSpawn(World world, net.minecraft.util.math.BlockPos pos) {
            if (world instanceof net.minecraft.client.world.ClientWorld) {
                ((net.minecraft.client.world.ClientWorld) world).setSpawnPosition(pos, 0.0F);
            }
        }
    }

    public static void setSkylightSubtracted(@Nullable World world, int value) {}

    public static class WorldProviderHell extends WorldProvider {
        public WorldProviderHell() { setDimension(-1); }
    }

    public static WorldProvider worldProvider(@Nullable World world) {
        ${if (dynamicDimensions) "WorldProvider live = ModporterDimensions.provider(world); if (live != null) return live;" else ""}
        WorldProvider wp = new WorldProvider();
        wp.setWorld(world);
        if (world != null) wp.setDimension(dimensionId(world.getDimensionKey()));
        return wp;
    }

    public static class LegacyProfiler extends net.minecraft.profiler.Profiler {
        public static final class Result implements Comparable<Result> {
            public double usePercentage;
            public double totalUsePercentage;
            public String profilerName;
            public Result(String profilerName, double usePercentage, double totalUsePercentage) {
                this.profilerName = profilerName;
                this.usePercentage = usePercentage;
                this.totalUsePercentage = totalUsePercentage;
            }
            @Override public int compareTo(Result o) { return Double.compare(o.usePercentage, this.usePercentage); }
        }
        public LegacyProfiler() { super(System::nanoTime, () -> 0, false); }
        public void clearProfiling() {}
        public void func_194340_a(java.util.function.Supplier<String> s) {}
        public void func_194339_b(java.util.function.Supplier<String> s) {}
        public List<Result> getProfilingData(String profilerName) { return Collections.emptyList(); }
        public String getNameOfLastSection() { return "[UNKNOWN]"; }
        public void startSection(Class<?> profiledClass) {}
    }

    public static class ChunkCache extends net.minecraft.world.Region {
        protected int chunkX;
        protected int chunkZ;
        protected net.minecraft.world.chunk.Chunk[][] chunkArray;

        public ChunkCache(World worldIn, BlockPos posFromIn, BlockPos posToIn, int subIn) {
            super(worldIn, posFromIn.add(-subIn, -subIn, -subIn), posToIn.add(subIn, subIn, subIn));
            this.chunkX = (posFromIn.getX() - subIn) >> 4;
            this.chunkZ = (posFromIn.getZ() - subIn) >> 4;
            int endX = (posToIn.getX() + subIn) >> 4;
            int endZ = (posToIn.getZ() + subIn) >> 4;
            this.chunkArray = new net.minecraft.world.chunk.Chunk[Math.max(1, endX - this.chunkX + 1)][Math.max(1, endZ - this.chunkZ + 1)];
        }

        @Nullable
        private net.minecraft.world.chunk.Chunk resolveCachedChunk(int cx, int cz) {
            if (this.chunkArray == null) return null;
            int ix = cx - this.chunkX;
            int iz = cz - this.chunkZ;
            if (ix >= 0 && ix < this.chunkArray.length && iz >= 0 && iz < this.chunkArray[ix].length) {
                return this.chunkArray[ix][iz];
            }
            return null;
        }

        @Override
        public net.minecraft.world.IBlockReader getBlockReader(int chunkXIn, int chunkZIn) {
            net.minecraft.world.chunk.Chunk c = resolveCachedChunk(chunkXIn, chunkZIn);
            return c != null ? c : super.getBlockReader(chunkXIn, chunkZIn);
        }

        @Override
        public net.minecraft.block.BlockState getBlockState(BlockPos pos) {
            if (World.isOutsideBuildHeight(pos)) return net.minecraft.block.Blocks.AIR.getDefaultState();
            net.minecraft.world.chunk.Chunk c = resolveCachedChunk(pos.getX() >> 4, pos.getZ() >> 4);
            return c != null ? c.getBlockState(pos) : net.minecraft.block.Blocks.AIR.getDefaultState();
        }

        @Override
        public net.minecraft.fluid.FluidState getFluidState(BlockPos pos) {
            if (World.isOutsideBuildHeight(pos)) return net.minecraft.fluid.Fluids.EMPTY.getDefaultState();
            net.minecraft.world.chunk.Chunk c = resolveCachedChunk(pos.getX() >> 4, pos.getZ() >> 4);
            return c != null ? c.getFluidState(pos) : net.minecraft.fluid.Fluids.EMPTY.getDefaultState();
        }

        @Override
        @Nullable
        public net.minecraft.tileentity.TileEntity getTileEntity(BlockPos pos) {
            net.minecraft.world.chunk.Chunk c = resolveCachedChunk(pos.getX() >> 4, pos.getZ() >> 4);
            return c != null ? c.getTileEntity(pos, net.minecraft.world.chunk.Chunk.CreateEntityType.IMMEDIATE) : null;
        }
        @Nullable
        public net.minecraft.tileentity.TileEntity getTileEntity(BlockPos pos, net.minecraft.world.chunk.Chunk.CreateEntityType type) {
            return getTileEntity(pos);
        }
    }

    public static class AnvilChunkLoader implements IChunkLoader {
        @Nullable public final java.io.File chunkSaveLocation;
        public final LegacyChunkDataFixer fixer = new LegacyChunkDataFixer();

        public static class LegacyChunkDataFixer {
            public net.minecraft.nbt.CompoundNBT process(@Nullable Object type, net.minecraft.nbt.CompoundNBT tag) {
                return tag;
            }
        }

        public AnvilChunkLoader(@Nullable java.io.File chunkSaveLocationIn, @Nullable Object dataFixerIn) {
            this.chunkSaveLocation = chunkSaveLocationIn;
        }

        public void writeChunkToNBT(net.minecraft.world.chunk.Chunk chunkIn, World worldIn, net.minecraft.nbt.CompoundNBT compound) {}

        public void writeChunkData(net.minecraft.util.math.ChunkPos pos, net.minecraft.nbt.CompoundNBT compound) throws java.io.IOException {
            if (this.chunkSaveLocation == null || pos == null || compound == null) return;
            java.io.File regionDir = new java.io.File(this.chunkSaveLocation, "region");
            if (!regionDir.exists()) regionDir.mkdirs();
            java.io.File regionFile = new java.io.File(regionDir, "r." + (pos.x >> 5) + "." + (pos.z >> 5) + ".mca");
            try (net.minecraft.world.chunk.storage.RegionFile rf = new net.minecraft.world.chunk.storage.RegionFile(regionFile, regionDir, false);
                 java.io.DataOutputStream out = rf.func_222661_c(pos)) {
                if (out != null) {
                    net.minecraft.nbt.CompressedStreamTools.write(compound, out);
                }
            }
        }

        public boolean chunkExists(World world, int x, int z) { return false; }
        @Override @Nullable public net.minecraft.world.chunk.Chunk loadChunk(World worldIn, int x, int z) throws java.io.IOException { return null; }
        @Override public void saveChunk(World worldIn, net.minecraft.world.chunk.Chunk chunkIn) throws MinecraftException, java.io.IOException {}
        @Override public void saveExtraChunkData(World worldIn, net.minecraft.world.chunk.Chunk chunkIn) throws java.io.IOException {}
        @Override public void chunkTick() {}
        @Override public void flush() {}
        @Override public boolean isChunkGeneratedAt(int x, int z) { return false; }
        public static void spawnEntity(Entity entityIn, World worldIn) { ModporterLegacyWorldCompat.spawnEntity(worldIn, entityIn); }
        @Nullable public static Entity readWorldEntity(net.minecraft.nbt.CompoundNBT compound, World worldIn, boolean attemptSpawn) { return null; }
        @Nullable public static Entity readWorldEntityPos(net.minecraft.nbt.CompoundNBT compound, World worldIn, double x, double y, double z, boolean attemptSpawn) { return null; }
        @Nullable public static Entity readChunkEntity(net.minecraft.nbt.CompoundNBT compound, World worldIn, net.minecraft.world.chunk.Chunk chunkIn) { return null; }
    }

    public static AnvilChunkLoader getAnvilChunkLoader(@Nullable World world) {
        return new AnvilChunkLoader(getWorldDirectory(world), null);
    }

    public static void clearRegionFileReferences() {}

    @Nullable
    public static java.io.DataInputStream getChunkInputStream(@Nullable java.io.File worldDir, int chunkX, int chunkZ) {
        if (worldDir == null) return null;
        java.io.File regionDir = new java.io.File(worldDir, "region");
        java.io.File regionFile = new java.io.File(regionDir, "r." + (chunkX >> 5) + "." + (chunkZ >> 5) + ".mca");
        if (!regionFile.isFile()) return null;
        try {
            net.minecraft.world.chunk.storage.RegionFile rf = new net.minecraft.world.chunk.storage.RegionFile(regionFile, regionDir, false);
            return rf.func_222666_a(new net.minecraft.util.math.ChunkPos(chunkX, chunkZ));
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static final class BlockPlanks {
        public static final Object VARIANT = new Object();
        public enum EnumType implements net.minecraft.util.IStringSerializable {
            OAK("oak"), SPRUCE("spruce"), BIRCH("birch"), JUNGLE("jungle"), ACACIA("acacia"), DARK_OAK("dark_oak");
            private final String name;
            EnumType(String name) { this.name = name; }
            @Override public String getString() { return name; }
            public int getMetadata() { return ordinal(); }
            public static EnumType byMetadata(int meta) { EnumType[] v = values(); return v[(meta >= 0 && meta < v.length) ? meta : 0]; }
        }
        public static EnumType typeOf(@Nullable net.minecraft.block.BlockState state) {
            if (state == null) return EnumType.OAK;
            net.minecraft.block.Block b = state.getBlock();
            if (b == net.minecraft.block.Blocks.SPRUCE_PLANKS || b == net.minecraft.block.Blocks.SPRUCE_LOG || b == net.minecraft.block.Blocks.SPRUCE_WOOD || b == net.minecraft.block.Blocks.STRIPPED_SPRUCE_LOG || b == net.minecraft.block.Blocks.STRIPPED_SPRUCE_WOOD) return EnumType.SPRUCE;
            if (b == net.minecraft.block.Blocks.BIRCH_PLANKS || b == net.minecraft.block.Blocks.BIRCH_LOG || b == net.minecraft.block.Blocks.BIRCH_WOOD || b == net.minecraft.block.Blocks.STRIPPED_BIRCH_LOG || b == net.minecraft.block.Blocks.STRIPPED_BIRCH_WOOD) return EnumType.BIRCH;
            if (b == net.minecraft.block.Blocks.JUNGLE_PLANKS || b == net.minecraft.block.Blocks.JUNGLE_LOG || b == net.minecraft.block.Blocks.JUNGLE_WOOD || b == net.minecraft.block.Blocks.STRIPPED_JUNGLE_LOG || b == net.minecraft.block.Blocks.STRIPPED_JUNGLE_WOOD) return EnumType.JUNGLE;
            if (b == net.minecraft.block.Blocks.ACACIA_PLANKS || b == net.minecraft.block.Blocks.ACACIA_LOG || b == net.minecraft.block.Blocks.ACACIA_WOOD || b == net.minecraft.block.Blocks.STRIPPED_ACACIA_LOG || b == net.minecraft.block.Blocks.STRIPPED_ACACIA_WOOD) return EnumType.ACACIA;
            if (b == net.minecraft.block.Blocks.DARK_OAK_PLANKS || b == net.minecraft.block.Blocks.DARK_OAK_LOG || b == net.minecraft.block.Blocks.DARK_OAK_WOOD || b == net.minecraft.block.Blocks.STRIPPED_DARK_OAK_LOG || b == net.minecraft.block.Blocks.STRIPPED_DARK_OAK_WOOD) return EnumType.DARK_OAK;
            return EnumType.OAK;
        }
        public static net.minecraft.block.BlockState stateFor(@Nullable EnumType type) {
            if (type == null) return net.minecraft.block.Blocks.OAK_PLANKS.getDefaultState();
            switch (type) {
                case SPRUCE: return net.minecraft.block.Blocks.SPRUCE_PLANKS.getDefaultState();
                case BIRCH: return net.minecraft.block.Blocks.BIRCH_PLANKS.getDefaultState();
                case JUNGLE: return net.minecraft.block.Blocks.JUNGLE_PLANKS.getDefaultState();
                case ACACIA: return net.minecraft.block.Blocks.ACACIA_PLANKS.getDefaultState();
                case DARK_OAK: return net.minecraft.block.Blocks.DARK_OAK_PLANKS.getDefaultState();
                default: return net.minecraft.block.Blocks.OAK_PLANKS.getDefaultState();
            }
        }
    }

    public static final class BlockWoodSlab {
        public static final Object VARIANT = new Object();
        public static net.minecraft.block.BlockState stateFor(@Nullable BlockPlanks.EnumType type) {
            if (type == null) return net.minecraft.block.Blocks.OAK_SLAB.getDefaultState();
            switch (type) {
                case SPRUCE: return net.minecraft.block.Blocks.SPRUCE_SLAB.getDefaultState();
                case BIRCH: return net.minecraft.block.Blocks.BIRCH_SLAB.getDefaultState();
                case JUNGLE: return net.minecraft.block.Blocks.JUNGLE_SLAB.getDefaultState();
                case ACACIA: return net.minecraft.block.Blocks.ACACIA_SLAB.getDefaultState();
                case DARK_OAK: return net.minecraft.block.Blocks.DARK_OAK_SLAB.getDefaultState();
                default: return net.minecraft.block.Blocks.OAK_SLAB.getDefaultState();
            }
        }
    }

    public static final class BlockStoneSlab {
        public static final Object VARIANT = new Object();
        public static final Object SEAMLESS = new Object();
        public enum EnumType { STONE, SAND, WOOD, COBBLESTONE, BRICK, SMOOTHBRICK, NETHERBRICK, QUARTZ }
        public static net.minecraft.block.BlockState stateFor(@Nullable EnumType type) {
            if (type == null) return net.minecraft.block.Blocks.SMOOTH_STONE_SLAB.getDefaultState();
            switch (type) {
                case SAND: return net.minecraft.block.Blocks.SANDSTONE_SLAB.getDefaultState();
                case COBBLESTONE: return net.minecraft.block.Blocks.COBBLESTONE_SLAB.getDefaultState();
                case BRICK: return net.minecraft.block.Blocks.BRICK_SLAB.getDefaultState();
                case SMOOTHBRICK: return net.minecraft.block.Blocks.STONE_BRICK_SLAB.getDefaultState();
                case NETHERBRICK: return net.minecraft.block.Blocks.NETHER_BRICK_SLAB.getDefaultState();
                case QUARTZ: return net.minecraft.block.Blocks.QUARTZ_SLAB.getDefaultState();
                default: return net.minecraft.block.Blocks.SMOOTH_STONE_SLAB.getDefaultState();
            }
        }
        public static net.minecraft.block.BlockState withSeamless(net.minecraft.block.BlockState base, boolean seamless) {
            if (seamless && base != null && base.getBlock() == net.minecraft.block.Blocks.SMOOTH_STONE_SLAB) {
                return net.minecraft.block.Blocks.SMOOTH_STONE.getDefaultState();
            }
            if (base != null && base.hasProperty(net.minecraft.block.SlabBlock.TYPE)) {
                return base.with(net.minecraft.block.SlabBlock.TYPE, net.minecraft.state.properties.SlabType.DOUBLE);
            }
            return base;
        }
        public static EnumType typeOf(@Nullable net.minecraft.block.BlockState state) {
            if (state == null) return EnumType.STONE;
            net.minecraft.block.Block b = state.getBlock();
            if (b == net.minecraft.block.Blocks.SANDSTONE_SLAB) return EnumType.SAND;
            if (b == net.minecraft.block.Blocks.COBBLESTONE_SLAB) return EnumType.COBBLESTONE;
            if (b == net.minecraft.block.Blocks.BRICK_SLAB) return EnumType.BRICK;
            if (b == net.minecraft.block.Blocks.STONE_BRICK_SLAB) return EnumType.SMOOTHBRICK;
            if (b == net.minecraft.block.Blocks.NETHER_BRICK_SLAB) return EnumType.NETHERBRICK;
            if (b == net.minecraft.block.Blocks.QUARTZ_SLAB) return EnumType.QUARTZ;
            return EnumType.STONE;
        }
    }

    public static final class BlockSand {
        public static final Object VARIANT = new Object();
        public enum EnumType { SAND, RED_SAND }
        public static EnumType typeOf(@Nullable net.minecraft.block.BlockState state) {
            if (state != null && state.getBlock() == net.minecraft.block.Blocks.RED_SAND) return EnumType.RED_SAND;
            return EnumType.SAND;
        }
        public static net.minecraft.block.BlockState stateFor(@Nullable EnumType type) {
            return type == EnumType.RED_SAND ? net.minecraft.block.Blocks.RED_SAND.getDefaultState() : net.minecraft.block.Blocks.SAND.getDefaultState();
        }
    }

    public static final class BlockDirt {
        public static final Object VARIANT = new Object();
        public enum DirtType { DIRT, COARSE_DIRT, PODZOL }
        public static net.minecraft.block.BlockState stateFor(@Nullable DirtType type) {
            if (type == DirtType.COARSE_DIRT) return net.minecraft.block.Blocks.COARSE_DIRT.getDefaultState();
            if (type == DirtType.PODZOL) return net.minecraft.block.Blocks.PODZOL.getDefaultState();
            return net.minecraft.block.Blocks.DIRT.getDefaultState();
        }
    }

    public static final class BlockStone {
        public static final Object VARIANT = new Object();
        public enum EnumType { STONE, GRANITE, GRANITE_SMOOTH, DIORITE, DIORITE_SMOOTH, ANDESITE, ANDESITE_SMOOTH }
        public static EnumType typeOf(@Nullable net.minecraft.block.BlockState state) {
            if (state == null) return EnumType.STONE;
            net.minecraft.block.Block b = state.getBlock();
            if (b == net.minecraft.block.Blocks.GRANITE) return EnumType.GRANITE;
            if (b == net.minecraft.block.Blocks.POLISHED_GRANITE) return EnumType.GRANITE_SMOOTH;
            if (b == net.minecraft.block.Blocks.DIORITE) return EnumType.DIORITE;
            if (b == net.minecraft.block.Blocks.POLISHED_DIORITE) return EnumType.DIORITE_SMOOTH;
            if (b == net.minecraft.block.Blocks.ANDESITE) return EnumType.ANDESITE;
            if (b == net.minecraft.block.Blocks.POLISHED_ANDESITE) return EnumType.ANDESITE_SMOOTH;
            return EnumType.STONE;
        }
        public static net.minecraft.block.BlockState stateFor(@Nullable EnumType type) {
            if (type == null) return net.minecraft.block.Blocks.STONE.getDefaultState();
            switch (type) {
                case GRANITE: return net.minecraft.block.Blocks.GRANITE.getDefaultState();
                case GRANITE_SMOOTH: return net.minecraft.block.Blocks.POLISHED_GRANITE.getDefaultState();
                case DIORITE: return net.minecraft.block.Blocks.DIORITE.getDefaultState();
                case DIORITE_SMOOTH: return net.minecraft.block.Blocks.POLISHED_DIORITE.getDefaultState();
                case ANDESITE: return net.minecraft.block.Blocks.ANDESITE.getDefaultState();
                case ANDESITE_SMOOTH: return net.minecraft.block.Blocks.POLISHED_ANDESITE.getDefaultState();
                default: return net.minecraft.block.Blocks.STONE.getDefaultState();
            }
        }
    }

    public static final class BlockStoneBrick {
        public enum EnumType implements net.minecraft.util.IStringSerializable {
            DEFAULT("default"), MOSSY("mossy"), CRACKED("cracked"), CHISELED("chiseled");
            private final String name;
            EnumType(String name) { this.name = name; }
            @Override public String getString() { return this.name; }
        }
        public static final net.minecraft.state.EnumProperty<EnumType> VARIANT =
            net.minecraft.state.EnumProperty.create("variant", EnumType.class);
        public static EnumType typeOf(@Nullable net.minecraft.block.BlockState state) {
            if (state == null) return EnumType.DEFAULT;
            net.minecraft.block.Block b = state.getBlock();
            if (b == net.minecraft.block.Blocks.MOSSY_STONE_BRICKS) return EnumType.MOSSY;
            if (b == net.minecraft.block.Blocks.CRACKED_STONE_BRICKS) return EnumType.CRACKED;
            if (b == net.minecraft.block.Blocks.CHISELED_STONE_BRICKS) return EnumType.CHISELED;
            return EnumType.DEFAULT;
        }
        public static net.minecraft.block.BlockState stateFor(@Nullable EnumType type) {
            if (type == null) return net.minecraft.block.Blocks.STONE_BRICKS.getDefaultState();
            switch (type) {
                case MOSSY: return net.minecraft.block.Blocks.MOSSY_STONE_BRICKS.getDefaultState();
                case CRACKED: return net.minecraft.block.Blocks.CRACKED_STONE_BRICKS.getDefaultState();
                case CHISELED: return net.minecraft.block.Blocks.CHISELED_STONE_BRICKS.getDefaultState();
                default: return net.minecraft.block.Blocks.STONE_BRICKS.getDefaultState();
            }
        }
    }

    public static net.minecraft.nbt.CompoundNBT createUUIDTag(@Nullable java.util.UUID uuid) {
        net.minecraft.nbt.CompoundNBT tag = new net.minecraft.nbt.CompoundNBT();
        if (uuid != null) {
            tag.putLong("M", uuid.getMostSignificantBits());
            tag.putLong("L", uuid.getLeastSignificantBits());
        }
        return tag;
    }

    public static java.util.UUID getUUIDFromTag(@Nullable net.minecraft.nbt.CompoundNBT tag) {
        if (tag == null) return new java.util.UUID(0L, 0L);
        return new java.util.UUID(tag.getLong("M"), tag.getLong("L"));
    }

    public static Set<net.minecraftforge.common.BiomeDictionary.Type> getBiomeTypes(@Nullable net.minecraft.world.biome.Biome biome) {
        if (biome == null || biome.getRegistryName() == null) return Collections.emptySet();
        net.minecraft.util.RegistryKey<net.minecraft.world.biome.Biome> key =
            net.minecraft.util.RegistryKey.getOrCreateKey(net.minecraft.util.registry.Registry.BIOME_KEY, biome.getRegistryName());
        return net.minecraftforge.common.BiomeDictionary.getTypes(key);
    }

    public static Set<net.minecraftforge.common.BiomeDictionary.Type> getBiomeTypes(net.minecraft.util.RegistryKey<net.minecraft.world.biome.Biome> key) {
        return key != null ? net.minecraftforge.common.BiomeDictionary.getTypes(key) : Collections.emptySet();
    }

    public static boolean isChunkEmptyBetween(@Nullable net.minecraft.world.chunk.Chunk chunk, int startY, int endY) {
        if (chunk == null) return true;
        int lo = Math.max(0, startY) >> 4;
        int hi = Math.min(255, endY) >> 4;
        net.minecraft.world.chunk.ChunkSection[] secs = chunk.getSections();
        for (int i = lo; i <= hi && i < secs.length; i++) {
            if (secs[i] != null && !net.minecraft.world.chunk.ChunkSection.isEmpty(secs[i])) return false;
        }
        return true;
    }

    @Nullable
    public static net.minecraft.pathfinding.Path findPath(net.minecraft.pathfinding.PathFinder finder, net.minecraft.world.Region region, net.minecraft.entity.MobEntity mob, BlockPos targetPos, float maxRange) {
        if (finder == null || region == null || mob == null || targetPos == null) return null;
        return finder.getNewPath(region, mob, Collections.singleton(targetPos), maxRange, 1, 1.0F);
    }

    @Nullable
    public static net.minecraft.pathfinding.Path findPath(net.minecraft.pathfinding.PathFinder finder, net.minecraft.world.Region region, net.minecraft.entity.MobEntity mob, Entity targetEntity, float maxRange) {
        return targetEntity != null ? findPath(finder, region, mob, targetEntity.getPosition(), maxRange) : null;
    }

    public static net.minecraft.entity.projectile.PotionEntity newPotionEntity(World world, net.minecraft.entity.LivingEntity thrower, ItemStack stack) {
        net.minecraft.entity.projectile.PotionEntity e = new net.minecraft.entity.projectile.PotionEntity(world, thrower);
        if (stack != null) e.setItem(stack);
        return e;
    }

    public static net.minecraft.entity.projectile.PotionEntity newPotionEntity(World world, double x, double y, double z, ItemStack stack) {
        net.minecraft.entity.projectile.PotionEntity e = new net.minecraft.entity.projectile.PotionEntity(world, x, y, z);
        if (stack != null) e.setItem(stack);
        return e;
    }

    public static net.minecraft.util.RegistryKey<World> dimensionKey(int dim) {
        if (dim == -1) return World.THE_NETHER;
        if (dim == 1) return World.THE_END;
        if (dim == 0) return World.OVERWORLD;
        ${if (dynamicDimensions) "return ModporterDimensions.key(dim);" else "throw new UnsupportedOperationException(\"Unmapped legacy dimension ID \" + dim + \". Register its world and provider before access.\");"}
    }

    public static int dimensionId(@Nullable net.minecraft.util.RegistryKey<World> key) {
        if (key == World.THE_NETHER) return -1;
        if (key == World.THE_END) return 1;
        if (key == World.OVERWORLD) return 0;
        ${if (dynamicDimensions) "return ModporterDimensions.id(key);" else "throw new UnsupportedOperationException(\"No legacy ID for world key \" + key);"}
    }

    public static int dimensionId(@Nullable Entity entity) {
        if (entity == null || entity.world == null) throw new IllegalArgumentException("Entity has no world");
        return dimensionId(entity.world.getDimensionKey());
    }

    public static int dimensionId(@Nullable net.minecraft.world.storage.MapData data) {
        if (data == null) throw new IllegalArgumentException("Missing dimension for map");
        return dimensionId(data.dimension);
    }

    public static int dimensionId(int dim) { return dim; }

    public static void noopSetDimension(@Nullable Object target, int dim) {
        if (target instanceof net.minecraft.world.storage.MapData) {
            ((net.minecraft.world.storage.MapData) target).dimension = dimensionKey(dim);
        }
    }
    public static void noopPreparePlayer(@Nullable Object playerList, @Nullable Object player, @Nullable Object world) {}

    @Nullable
    public static ServerWorld getServerWorld(@Nullable net.minecraft.server.MinecraftServer server, int dim) {
        if (server == null) return null;
        ${if (dynamicDimensions) "return ModporterDimensions.open(server, dim);" else "return server.getWorld(dimensionKey(dim));"}
    }

    @Nullable
    public static ServerWorld getServerWorld(@Nullable net.minecraft.server.MinecraftServer server, net.minecraft.util.RegistryKey<World> key) {
        return server != null && key != null ? server.getWorld(key) : null;
    }

    public static net.minecraft.network.play.server.SRespawnPacket respawnPacket(int dim, net.minecraft.world.GameType gameType) {
        net.minecraft.util.RegistryKey<World> key = dimensionKey(dim);
        net.minecraft.world.DimensionType dt = net.minecraft.util.registry.DynamicRegistries.func_239770_b_().func_230520_a_().getValueForKey(
            dim == -1 ? net.minecraft.world.DimensionType.THE_NETHER : (dim == 1 ? net.minecraft.world.DimensionType.THE_END : net.minecraft.world.DimensionType.OVERWORLD)
        );
        net.minecraft.world.GameType gt = gameType != null ? gameType : net.minecraft.world.GameType.SURVIVAL;
        return new net.minecraft.network.play.server.SRespawnPacket(dt, key, 0L, gt, gt, false, false, true);
    }

    public static void firePlayerChangedDimension(PlayerEntity player, int fromDim, int toDim) {
        if (player != null) {
            net.minecraftforge.fml.hooks.BasicEventHooks.firePlayerChangedDimensionEvent(player, dimensionKey(fromDim), dimensionKey(toDim));
        }
    }

    public static void setHangingFacing(@Nullable net.minecraft.entity.item.HangingEntity entity, @Nullable Direction dir) {
        if (entity == null || dir == null) return;
        net.minecraft.nbt.CompoundNBT tag = new net.minecraft.nbt.CompoundNBT();
        if (entity instanceof net.minecraft.entity.item.PaintingEntity) {
            net.minecraft.entity.item.PaintingType motive = ((net.minecraft.entity.item.PaintingEntity) entity).art;
            if (motive != null && motive.getRegistryName() != null) {
                tag.putString("Motive", motive.getRegistryName().toString());
            }
        }
        BlockPos hp = entity.getHangingPosition() != null ? entity.getHangingPosition() : BlockPos.ZERO;
        tag.putInt("TileX", hp.getX());
        tag.putInt("TileY", hp.getY());
        tag.putInt("TileZ", hp.getZ());
        tag.putByte("Facing", (byte) (dir.getAxis().isHorizontal() ? dir.getHorizontalIndex() : dir.getIndex()));
        tag.putByte("Direction", (byte) dir.getIndex());
        entity.readAdditional(tag);
    }

    public static final ExtendedBlockStorage NULL_BLOCK_STORAGE = null;
    private static final java.util.Map<net.minecraft.world.chunk.IChunk, ExtendedBlockStorage[]> CHUNK_STORAGE_CACHE =
        Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<net.minecraft.world.chunk.IChunk, int[]> CHUNK_PRECIP_CACHE =
        Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static ExtendedBlockStorage[] getBlockStorageArray(@Nullable net.minecraft.world.chunk.IChunk chunk) {
        if (chunk == null) return new ExtendedBlockStorage[16];
        net.minecraft.world.chunk.ChunkSection[] sections = chunk.getSections();
        int len = sections != null ? sections.length : 16;
        ExtendedBlockStorage[] arr = CHUNK_STORAGE_CACHE.computeIfAbsent(chunk, k -> new ExtendedBlockStorage[len]);
        if (sections != null) {
            for (int i = 0; i < Math.min(len, arr.length); i++) {
                net.minecraft.world.chunk.ChunkSection sec = sections[i];
                if (sec == null) {
                    arr[i] = null;
                } else if (arr[i] == null || arr[i].asChunkSection() != sec) {
                    arr[i] = new ExtendedBlockStorage(sec);
                }
            }
        }
        return arr;
    }

    @Nullable
    public static ExtendedBlockStorage setBlockStorage(@Nullable net.minecraft.world.chunk.IChunk chunk, int index, @Nullable ExtendedBlockStorage storage) {
        if (chunk == null || index < 0) return storage;
        ExtendedBlockStorage[] arr = getBlockStorageArray(chunk);
        if (index < arr.length) arr[index] = storage;
        net.minecraft.world.chunk.ChunkSection[] sections = chunk.getSections();
        if (sections != null && index < sections.length) {
            sections[index] = storage != null ? storage.asChunkSection() : null;
        }
        return storage;
    }

    public static int[] getPrecipitationHeightMap(@Nullable net.minecraft.world.chunk.IChunk chunk) {
        if (chunk == null) return new int[256];
        return CHUNK_PRECIP_CACHE.computeIfAbsent(chunk, k -> {
            int[] map = new int[256];
            for (int i = 0; i < 256; i++) map[i] = -999;
            return map;
        });
    }

    public static void generateSkylightMap(@Nullable net.minecraft.world.chunk.IChunk chunk) {
        if (chunk == null) return;
        net.minecraft.world.chunk.ChunkSection[] sections = chunk.getSections();
        if (sections != null) {
            for (net.minecraft.world.chunk.ChunkSection sec : sections) {
                if (sec != null) sec.recalculateRefCounts();
            }
        }
    }

    public static WorldType getTerrainType(@Nullable net.minecraft.world.storage.IWorldInfo info) {
        if (info instanceof LegacyWorldInfo) return ((LegacyWorldInfo) info).getTerrainType();
        if (info instanceof net.minecraft.world.storage.ServerWorldInfo) {
            net.minecraft.world.gen.settings.DimensionGeneratorSettings dgs =
                ((net.minecraft.world.storage.ServerWorldInfo) info).getDimensionGeneratorSettings();
            if (dgs != null && dgs.hasFlatChunkGenerator()) return WorldType.FLAT;
            if (dgs != null && dgs.hasDebugChunkGenerator()) return WorldType.DEBUG_ALL_BLOCK_STATES;
        }
        return WorldType.DEFAULT;
    }

    public static WorldType getWorldType(@Nullable Object worldOrAccess) {
        if (worldOrAccess instanceof ServerWorld) {
            ServerWorld sw = (ServerWorld) worldOrAccess;
            if (sw.isFlatWorld()) return WorldType.FLAT;
            if (sw.isDebug()) return WorldType.DEBUG_ALL_BLOCK_STATES;
        } else if (worldOrAccess instanceof World) {
            World w = (World) worldOrAccess;
            if (w.isDebug()) return WorldType.DEBUG_ALL_BLOCK_STATES;
            if (w.getWorldInfo() != null) return getTerrainType(w.getWorldInfo());
        } else if (worldOrAccess instanceof net.minecraft.world.storage.IWorldInfo) {
            return getTerrainType((net.minecraft.world.storage.IWorldInfo) worldOrAccess);
        }
        return WorldType.DEFAULT;
    }

    public static boolean isHardcore(@Nullable net.minecraft.world.storage.IWorldInfo info) {
        return info != null && info.isHardcore();
    }

    public static void setCleanWeatherTime(@Nullable net.minecraft.world.storage.IWorldInfo info, int ticks) {
        if (info instanceof net.minecraft.world.storage.IServerWorldInfo) {
            ((net.minecraft.world.storage.IServerWorldInfo) info).setClearWeatherTime(ticks);
        }
    }

    public static java.io.File getWorldDirectory(@Nullable World world) {
        if (world instanceof ServerWorld) {
            net.minecraft.server.MinecraftServer srv = ((ServerWorld) world).getServer();
            if (srv != null) {
                java.io.File f = srv.func_240776_a_(net.minecraft.world.storage.FolderName.DOT).toFile();
                if (f != null) return ${if (dynamicDimensions) "ModporterDimensions.provider(world) != null ? net.minecraft.world.DimensionType.getDimensionFolder(world.getDimensionKey(), f) : f" else "f"};
            }
        }
        return new java.io.File(".");
    }

    @Nullable
    public static Entity createEntityFromNBT(@Nullable net.minecraft.nbt.CompoundNBT nbt, @Nullable World world) {
        if (nbt == null || world == null) return null;
        return net.minecraft.entity.EntityType.loadEntityAndExecute(nbt, world, e -> e);
    }

    public static class LegacyGoalSelector extends net.minecraft.entity.ai.goal.GoalSelector {
        public final Set<net.minecraft.entity.ai.goal.PrioritizedGoal> taskEntries = new java.util.LinkedHashSet<>();
        public final Set<net.minecraft.entity.ai.goal.PrioritizedGoal> executingTaskEntries = new java.util.LinkedHashSet<>();

        public LegacyGoalSelector(net.minecraft.profiler.IProfiler profiler) {
            super(() -> profiler != null ? profiler : net.minecraft.profiler.EmptyProfiler.INSTANCE);
        }

        public LegacyGoalSelector(java.util.function.Supplier<net.minecraft.profiler.IProfiler> profilerSupplier) {
            super(profilerSupplier);
        }

        @Override
        public void addGoal(int priority, net.minecraft.entity.ai.goal.Goal task) {
            super.addGoal(priority, task);
            if (task != null) taskEntries.add(new net.minecraft.entity.ai.goal.PrioritizedGoal(priority, task));
        }

        @Override
        public void removeGoal(net.minecraft.entity.ai.goal.Goal task) {
            super.removeGoal(task);
            if (task != null) {
                taskEntries.removeIf(pg -> pg.getGoal() == task);
                executingTaskEntries.removeIf(pg -> pg.getGoal() == task);
            }
        }

        public void onUpdateTasks() {
            super.tick();
        }

        @Override
        public void tick() {
            this.onUpdateTasks();
        }

        protected boolean isControlFlagDisabled(int flagBits) {
            return false;
        }
    }

    public static Set<net.minecraft.entity.ai.goal.PrioritizedGoal> getTaskEntries(@Nullable net.minecraft.entity.ai.goal.GoalSelector selector) {
        if (selector instanceof LegacyGoalSelector) {
            return ((LegacyGoalSelector) selector).taskEntries;
        }
        if (selector == null) return Collections.emptySet();
        return new java.util.AbstractSet<net.minecraft.entity.ai.goal.PrioritizedGoal>() {
            private List<net.minecraft.entity.ai.goal.PrioritizedGoal> snapshot() {
                return selector.getRunningGoals().collect(java.util.stream.Collectors.toList());
            }
            @Override public java.util.Iterator<net.minecraft.entity.ai.goal.PrioritizedGoal> iterator() {
                return snapshot().iterator();
            }
            @Override public int size() {
                return (int) selector.getRunningGoals().count();
            }
            @Override public void clear() {
                for (net.minecraft.entity.ai.goal.PrioritizedGoal pg : snapshot()) {
                    selector.removeGoal(pg.getGoal());
                }
            }
            @Override public boolean add(net.minecraft.entity.ai.goal.PrioritizedGoal pg) {
                if (pg == null || pg.getGoal() == null) return false;
                selector.addGoal(pg.getPriority(), pg.getGoal());
                return true;
            }
            @Override public boolean remove(Object o) {
                if (o instanceof net.minecraft.entity.ai.goal.PrioritizedGoal) {
                    selector.removeGoal(((net.minecraft.entity.ai.goal.PrioritizedGoal) o).getGoal());
                    return true;
                }
                return false;
            }
        };
    }

    public static void setGoalRunning(@Nullable net.minecraft.entity.ai.goal.PrioritizedGoal pg, boolean running) {
        if (pg == null) return;
        if (running) pg.startExecuting(); else pg.resetTask();
    }

    public static void setGoalMutexBits(@Nullable net.minecraft.entity.ai.goal.Goal goal, int mask) {
        if (goal == null) return;
        java.util.EnumSet<net.minecraft.entity.ai.goal.Goal.Flag> set = java.util.EnumSet.noneOf(net.minecraft.entity.ai.goal.Goal.Flag.class);
        if ((mask & 1) != 0) set.add(net.minecraft.entity.ai.goal.Goal.Flag.MOVE);
        if ((mask & 2) != 0) set.add(net.minecraft.entity.ai.goal.Goal.Flag.LOOK);
        if ((mask & 4) != 0) set.add(net.minecraft.entity.ai.goal.Goal.Flag.JUMP);
        if ((mask & 8) != 0) set.add(net.minecraft.entity.ai.goal.Goal.Flag.TARGET);
        if (set.isEmpty()) set.add(net.minecraft.entity.ai.goal.Goal.Flag.MOVE);
        goal.setMutexFlags(set);
    }

    public static boolean isMapFeaturesEnabled(@javax.annotation.Nullable net.minecraft.world.storage.IWorldInfo info) {
        return true;
    }

    @javax.annotation.Nullable
    public static net.minecraft.entity.ILivingEntityData onInitialSpawn(
        @javax.annotation.Nullable net.minecraft.entity.MobEntity mob,
        @javax.annotation.Nullable net.minecraft.world.DifficultyInstance diff,
        @javax.annotation.Nullable net.minecraft.entity.ILivingEntityData data
    ) {
        if (mob == null || !(mob.world instanceof net.minecraft.world.IServerWorld)) return data;
        return mob.onInitialSpawn((net.minecraft.world.IServerWorld) mob.world, diff, net.minecraft.entity.SpawnReason.MOB_SUMMONED, data, null);
    }

    public static int getGoalMutexBits(@Nullable net.minecraft.entity.ai.goal.Goal goal) {
        if (goal == null) return 0;
        int mask = 0;
        for (net.minecraft.entity.ai.goal.Goal.Flag f : goal.getMutexFlags()) {
            switch (f) {
                case MOVE: mask |= 1; break;
                case LOOK: mask |= 2; break;
                case JUMP: mask |= 4; break;
                case TARGET: mask |= 8; break;
            }
        }
        return mask;
    }

    @Nullable
    public static ExtendedBlockStorage wrapChunkSection(@Nullable net.minecraft.world.chunk.ChunkSection section) {
        return section != null ? new ExtendedBlockStorage(section) : null;
    }

    public static int[] getChunkHeightMap(@Nullable net.minecraft.world.chunk.IChunk chunk) {
        int[] map = new int[256];
        if (chunk == null) return map;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                map[(z << 4) | x] = chunk.getTopBlockY(net.minecraft.world.gen.Heightmap.Type.WORLD_SURFACE, x, z) + 1;
            }
        }
        return map;
    }

    public static boolean canEntitySpawn(@Nullable net.minecraft.block.BlockState state, @Nullable Entity entity) {
        if (state == null || entity == null || entity.world == null) return false;
        return state.canEntitySpawn(entity.world, entity.getPosition(), entity.getType());
    }

    @Nullable
    public static net.minecraft.util.math.RayTraceResult calculateIntercept(
        @Nullable net.minecraft.util.math.AxisAlignedBB aabb,
        @Nullable net.minecraft.util.math.vector.Vector3d start,
        @Nullable net.minecraft.util.math.vector.Vector3d end
    ) {
        if (aabb == null || start == null || end == null) return null;
        java.util.Optional<net.minecraft.util.math.vector.Vector3d> hit = aabb.rayTrace(start, end);
        if (!hit.isPresent()) return null;
        net.minecraft.util.math.vector.Vector3d vec = hit.get();
        return new net.minecraft.util.math.BlockRayTraceResult(vec, net.minecraft.util.Direction.UP, new net.minecraft.util.math.BlockPos(vec), false);
    }

    @Nullable
    public static net.minecraft.nbt.INBT readNBTById(int id, java.io.DataInput input, int depth, net.minecraft.nbt.NBTSizeTracker tracker) throws java.io.IOException {
        return net.minecraft.nbt.NBTTypes.getGetTypeByID(id).readNBT(input, depth, tracker);
    }

    public static java.util.List<net.minecraft.util.math.AxisAlignedBB> getCollisionBoxes(
        @Nullable net.minecraft.world.IWorld world,
        @Nullable Entity entity,
        @Nullable net.minecraft.util.math.AxisAlignedBB aabb
    ) {
        if (world == null || aabb == null) return java.util.Collections.emptyList();
        return world.getBlockCollisionShapes(entity, aabb)
            .flatMap(s -> s.toBoundingBoxList().stream())
            .collect(java.util.stream.Collectors.toList());
    }

    public static boolean checkBlockCollision(@Nullable net.minecraft.world.IWorld world, @Nullable net.minecraft.util.math.AxisAlignedBB aabb) {
        return world != null && aabb != null && world.getBlockCollisionShapes(null, aabb).anyMatch(s -> !s.isEmpty());
    }

    public static java.util.Random setRandomSeed(@Nullable World world, int x, int y, int z) {
        long wSeed = world instanceof ServerWorld ? ((ServerWorld) world).getSeed() : 0L;
        long seed = (long) x * 341873128712L + (long) z * 132897987541L + wSeed + (long) y;
        return new java.util.Random(seed);
    }

    private static final java.util.Map<Entity, net.minecraft.entity.EntitySize> CUSTOM_ENTITY_SIZES =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    static {
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.entity.EntityEvent.Size evt) -> {
            Entity e = evt.getEntity();
            if (e == null) return;
            net.minecraft.entity.EntitySize custom = CUSTOM_ENTITY_SIZES.get(e);
            if (custom != null) {
                evt.setNewSize(custom, false);
            }
        });
    }

    public static void setEntitySize(@Nullable Object maybeEntity, float width, float height) {
        if (!(maybeEntity instanceof Entity)) return;
        Entity e = (Entity) maybeEntity;
        float w = Math.max(0.01F, width);
        float h = Math.max(0.01F, height);
        CUSTOM_ENTITY_SIZES.put(e, net.minecraft.entity.EntitySize.flexible(w, h));
        e.recalculateSize();
        double hw = w * 0.5D;
        e.setBoundingBox(new net.minecraft.util.math.AxisAlignedBB(
            e.getPosX() - hw, e.getPosY(), e.getPosZ() - hw,
            e.getPosX() + hw, e.getPosY() + h, e.getPosZ() + hw
        ));
    }

    public static class ItemSlab extends net.minecraft.item.BlockItem {
        public ItemSlab(net.minecraft.block.Block block, net.minecraft.block.SlabBlock singleSlab, net.minecraft.block.SlabBlock doubleSlab, net.minecraft.item.Item.Properties props) {
            super(block, props);
        }
        public ItemSlab(net.minecraft.block.Block block, net.minecraft.block.SlabBlock singleSlab, net.minecraft.block.SlabBlock doubleSlab) {
            super(block, new net.minecraft.item.Item.Properties());
        }
        public ItemSlab(net.minecraft.block.Block block, net.minecraft.block.Block singleSlab, net.minecraft.block.Block doubleSlab, net.minecraft.item.Item.Properties props) {
            super(block, props);
        }
        public ItemSlab(net.minecraft.block.Block block, net.minecraft.block.Block singleSlab, net.minecraft.block.Block doubleSlab) {
            super(block, new net.minecraft.item.Item.Properties());
        }
    }

    public static class BlockSapling extends net.minecraft.block.SaplingBlock {
        public static final net.minecraft.state.IntegerProperty TYPE = net.minecraft.state.IntegerProperty.create("type", 0, 7);
        public BlockSapling() {
            this(net.minecraft.block.AbstractBlock.Properties.create(net.minecraft.block.material.Material.PLANTS).doesNotBlockMovement().tickRandomly().zeroHardnessAndResistance().sound(net.minecraft.block.SoundType.PLANT));
        }
        public BlockSapling(net.minecraft.block.AbstractBlock.Properties props) {
            super(new net.minecraft.block.trees.OakTree(), props);
        }
        public void growTree(World world, BlockPos pos, net.minecraft.block.BlockState state, java.util.Random rand) {
            if (world instanceof ServerWorld) {
                super.placeTree((ServerWorld) world, pos, state, rand);
            }
        }
        public void grow(World worldIn, BlockPos pos, net.minecraft.block.BlockState state, java.util.Random rand) {
            if (state.hasProperty(STAGE) && state.get(STAGE).intValue() == 0) {
                worldIn.setBlockState(pos, state.cycleValue(STAGE), 4);
            } else {
                this.growTree(worldIn, pos, state, rand);
            }
        }
        @Override
        public void grow(ServerWorld worldIn, java.util.Random rand, BlockPos pos, net.minecraft.block.BlockState state) {
            this.grow((World) worldIn, pos, state, rand);
        }
    }

    public static final class BiomeProperties {
        final String biomeName;
        float baseHeight = 0.1F;
        float heightVariation = 0.2F;
        float temperature = 0.5F;
        float rainfall = 0.5F;
        int waterColor = 0x3F76E4;
        boolean enableSnow = false;
        boolean enableRain = true;
        @Nullable String baseBiome = null;
        public BiomeProperties(String nameIn) { this.biomeName = nameIn != null ? nameIn : "legacy_biome"; }
        public BiomeProperties setTemperature(float temperatureIn) { this.temperature = temperatureIn; return this; }
        public BiomeProperties setRainfall(float rainfallIn) { this.rainfall = rainfallIn; return this; }
        public BiomeProperties setBaseHeight(float baseHeightIn) { this.baseHeight = baseHeightIn; return this; }
        public BiomeProperties setHeightVariation(float heightVariationIn) { this.heightVariation = heightVariationIn; return this; }
        public BiomeProperties setRainDisabled() { this.enableRain = false; return this; }
        public BiomeProperties setSnowEnabled() { this.enableSnow = true; return this; }
        public BiomeProperties setWaterColor(int waterColorIn) { this.waterColor = waterColorIn; return this; }
        public BiomeProperties setBaseBiome(String nameIn) { this.baseBiome = nameIn; return this; }
    }

    public static class BiomeDecorator {
        public int treesPerChunk = 0;
        public int flowersPerChunk = 2;
        public int grassPerChunk = 1;
        public int deadBushPerChunk = 0;
        public int mushroomsPerChunk = 0;
        public int reedsPerChunk = 0;
        public int cactiPerChunk = 0;
        public int sandPerChunk = 1;
        public int sandPerChunk2 = 3;
        public int clayPerChunk = 1;
        public int bigMushroomsPerChunk = 0;
        public int waterlilyPerChunk = 0;
        public int sandPatchesPerChunk = 3;
        public int gravelPatchesPerChunk = 1;
        public boolean generateFalls = true;
        public void decorate(World worldIn, java.util.Random rand, net.minecraft.world.biome.Biome biome, BlockPos pos) {}
    }

    public static class LegacyBiome extends net.minecraft.world.biome.Biome {
        protected static final net.minecraft.block.BlockState AIR = net.minecraft.block.Blocks.AIR.getDefaultState();
        protected static final net.minecraft.block.BlockState BEDROCK = net.minecraft.block.Blocks.BEDROCK.getDefaultState();
        protected static final net.minecraft.block.BlockState GRAVEL = net.minecraft.block.Blocks.GRAVEL.getDefaultState();
        protected static final net.minecraft.block.BlockState STONE = net.minecraft.block.Blocks.STONE.getDefaultState();
        protected static final net.minecraft.block.BlockState ICE = net.minecraft.block.Blocks.ICE.getDefaultState();
        protected static final net.minecraft.block.BlockState WATER = net.minecraft.block.Blocks.WATER.getDefaultState();
        protected static final net.minecraft.block.BlockState SANDSTONE = net.minecraft.block.Blocks.SANDSTONE.getDefaultState();
        protected static final net.minecraft.block.BlockState RED_SANDSTONE = net.minecraft.block.Blocks.RED_SANDSTONE.getDefaultState();
        protected static final WorldGenAbstractTree SWAMP_FEATURE = new WorldGenTrees(false);
        protected static final net.minecraft.world.gen.PerlinNoiseGenerator GRASS_COLOR_NOISE = net.minecraft.world.biome.Biome.INFO_NOISE;
        protected net.minecraft.block.BlockState topBlock = net.minecraft.block.Blocks.GRASS_BLOCK.getDefaultState();
        protected net.minecraft.block.BlockState fillerBlock = net.minecraft.block.Blocks.DIRT.getDefaultState();
        public BiomeDecorator decorator = new BiomeDecorator();
        protected List<net.minecraft.world.biome.MobSpawnInfo.Spawners> spawnableMonsterList = new ArrayList<>();
        protected List<net.minecraft.world.biome.MobSpawnInfo.Spawners> spawnableCreatureList = new ArrayList<>();
        protected List<net.minecraft.world.biome.MobSpawnInfo.Spawners> spawnableWaterCreatureList = new ArrayList<>();
        protected List<net.minecraft.world.biome.MobSpawnInfo.Spawners> spawnableCaveCreatureList = new ArrayList<>();
        private final String legacyBiomeName;
        private final boolean mutationFlag;

        public LegacyBiome(BiomeProperties properties) {
            super(
                new net.minecraft.world.biome.Biome.Climate(
                    properties.enableSnow ? net.minecraft.world.biome.Biome.RainType.SNOW : (properties.enableRain ? net.minecraft.world.biome.Biome.RainType.RAIN : net.minecraft.world.biome.Biome.RainType.NONE),
                    properties.temperature,
                    net.minecraft.world.biome.Biome.TemperatureModifier.NONE,
                    properties.rainfall
                ),
                net.minecraft.world.biome.Biome.Category.NONE,
                properties.baseHeight,
                properties.heightVariation,
                new net.minecraft.world.biome.BiomeAmbience.Builder()
                    .setWaterColor(properties.waterColor)
                    .setWaterFogColor(0x050533)
                    .setFogColor(0xC0D8FF)
                    .withSkyColor(0x77ADFF)
                    .build(),
                net.minecraft.world.biome.BiomeGenerationSettings.DEFAULT_SETTINGS,
                net.minecraft.world.biome.MobSpawnInfo.EMPTY
            );
            this.legacyBiomeName = properties.biomeName;
            this.mutationFlag = properties.baseBiome != null;
            this.setMobSpawns();
        }

        public void setMobSpawns() {}
        public BiomeDecorator createBiomeDecorator() { return new BiomeDecorator(); }
        public boolean isMutation() { return this.mutationFlag; }
        public String getBiomeName() { return this.legacyBiomeName; }
        public EnumFlowerType pickRandomFlower(java.util.Random rand, BlockPos pos) { return EnumFlowerType.DANDELION; }
        public boolean canRain() { return super.getPrecipitation() == net.minecraft.world.biome.Biome.RainType.RAIN; }
        public boolean isHighHumidity() { return super.getDownfall() > 0.85F; }
        public Class<? extends net.minecraft.world.biome.Biome> getBiomeClass() { return this.getClass(); }
        public BiomeTempCategory getTempCategory() { return ModporterLegacyWorldCompat.getBiomeTempCategory(this); }
        public int getWaterColorMultiplier() { return super.getWaterColor(); }
        public int getModdedBiomeGrassColor(int original) { return original; }
        public int getModdedBiomeFoliageColor(int original) { return original; }
        public int getSkyColorByTemp(float currentTemperature) { return super.getSkyColor(); }
        public int getGrassColorAtPos(BlockPos pos) { return super.getGrassColor(pos.getX(), pos.getZ()); }
        public int getFoliageColorAtPos(BlockPos pos) { return super.getFoliageColor(); }
        public void decorate(World worldIn, java.util.Random rand, BlockPos pos) {}
        public void genTerrainBlocks(World worldIn, java.util.Random rand, net.minecraft.world.chunk.ChunkPrimer chunkPrimerIn, int x, int z, double noiseVal) {}
        public float getSpawningChance() { return 0.1F; }
        public boolean getEnableSnow() { return super.getPrecipitation() == net.minecraft.world.biome.Biome.RainType.SNOW; }
        public WorldGenAbstractTree getRandomTreeFeature(java.util.Random rand) { return new WorldGenTrees(false); }
        public WorldGenerator getRandomWorldGenForGrass(java.util.Random rand) { return new WorldGenBush(net.minecraft.block.Blocks.GRASS); }
        public List<net.minecraft.world.biome.MobSpawnInfo.Spawners> getSpawnableList(net.minecraft.entity.EntityClassification type) {
            switch (type) {
                case MONSTER: return this.spawnableMonsterList;
                case CREATURE: return this.spawnableCreatureList;
                case WATER_CREATURE: return this.spawnableWaterCreatureList;
                case AMBIENT: return this.spawnableCaveCreatureList;
                default: return Collections.emptyList();
            }
        }
    }

    public static class BiomeCache {
        @Nullable private final BiomeProvider provider;
        public BiomeCache(@Nullable BiomeProvider provider) { this.provider = provider; }
        public void cleanupCache() {}
        public net.minecraft.world.biome.Biome getBiome(int x, int z, @Nullable net.minecraft.world.biome.Biome defaultBiome) {
            return provider != null ? provider.getBiome(new BlockPos(x, 64, z), defaultBiome) : (defaultBiome != null ? defaultBiome : net.minecraft.world.biome.BiomeRegistry.PLAINS);
        }
        public net.minecraft.world.biome.Biome[] getCachedBiomes(int x, int z) {
            return provider != null ? provider.getBiomes(null, x, z, 16, 16, true) : new net.minecraft.world.biome.Biome[256];
        }
    }

    @Nullable
    public static net.minecraft.world.biome.Biome getBiomeForId(int id) {
        return net.minecraft.util.registry.WorldGenRegistries.BIOME.getByValue(id);
    }

    public static int getIdForBiome(@Nullable net.minecraft.world.biome.Biome biome) {
        return biome != null ? net.minecraft.util.registry.WorldGenRegistries.BIOME.getId(biome) : 0;
    }

    public static boolean isBiomeMutation(@Nullable net.minecraft.world.biome.Biome biome) {
        return biome instanceof LegacyBiome && ((LegacyBiome) biome).isMutation();
    }

    @Nullable
    public static net.minecraft.world.biome.Biome getMutationForBiome(@Nullable net.minecraft.world.biome.Biome biome) {
        return null;
    }

    public static abstract class WorldGenerator {
        protected final boolean doBlockNotify;
        public WorldGenerator() { this(false); }
        public WorldGenerator(boolean notify) { this.doBlockNotify = notify; }
        public void setDecorationDefaults() {}
        public abstract boolean generate(World worldIn, java.util.Random rand, BlockPos position);
        protected void setBlockAndNotifyAdequately(World worldIn, BlockPos pos, net.minecraft.block.BlockState state) {
            worldIn.setBlockState(pos, state, this.doBlockNotify ? 3 : 2);
        }
    }

    public static abstract class WorldGenAbstractTree extends WorldGenerator {
        public WorldGenAbstractTree(boolean notify) { super(notify); }
        protected boolean canGrowInto(net.minecraft.block.Block blockType) {
            return blockType == net.minecraft.block.Blocks.AIR || blockType == net.minecraft.block.Blocks.OAK_LEAVES || blockType == net.minecraft.block.Blocks.GRASS_BLOCK || blockType == net.minecraft.block.Blocks.DIRT;
        }
        public void generateSaplings(World worldIn, java.util.Random rand, BlockPos pos) {}
        protected void setDirtAt(World worldIn, BlockPos pos) {
            if (worldIn.getBlockState(pos).getBlock() != net.minecraft.block.Blocks.DIRT) {
                this.setBlockAndNotifyAdequately(worldIn, pos, net.minecraft.block.Blocks.DIRT.getDefaultState());
            }
        }
    }

    public static class WorldGenTrees extends WorldGenAbstractTree {
        public WorldGenTrees(boolean notify) { super(notify); }
        public WorldGenTrees(boolean notify, int minHeight, net.minecraft.block.BlockState wood, net.minecraft.block.BlockState leaves, boolean vines) { super(notify); }
        @Override
        public boolean generate(World worldIn, java.util.Random rand, BlockPos position) { return false; }
    }

    public static class WorldGenMinable extends WorldGenerator {
        private final net.minecraft.block.BlockState oreBlock;
        private final int numberOfBlocks;
        @Nullable private final java.util.function.Predicate<net.minecraft.block.BlockState> predicate;
        public WorldGenMinable(net.minecraft.block.BlockState state, int blockCount) {
            this(state, blockCount, s -> s != null && s.getBlock() == net.minecraft.block.Blocks.STONE);
        }
        public WorldGenMinable(net.minecraft.block.BlockState state, int blockCount, @Nullable java.util.function.Predicate<net.minecraft.block.BlockState> predicate) {
            this.oreBlock = state;
            this.numberOfBlocks = blockCount;
            this.predicate = predicate;
        }
        @Override
        public boolean generate(World worldIn, java.util.Random rand, BlockPos position) {
            if (worldIn == null || position == null || oreBlock == null) return false;
            float f = rand.nextFloat() * (float) Math.PI;
            double d0 = position.getX() + 8 + Math.sin(f) * numberOfBlocks / 8.0D;
            double d1 = position.getX() + 8 - Math.sin(f) * numberOfBlocks / 8.0D;
            double d2 = position.getZ() + 8 + Math.cos(f) * numberOfBlocks / 8.0D;
            double d3 = position.getZ() + 8 - Math.cos(f) * numberOfBlocks / 8.0D;
            double d4 = position.getY() + rand.nextInt(3) - 2;
            double d5 = position.getY() + rand.nextInt(3) - 2;
            for (int i = 0; i < numberOfBlocks; i++) {
                float p = (float) i / (float) Math.max(1, numberOfBlocks);
                double x = d0 + (d1 - d0) * p;
                double y = d4 + (d5 - d4) * p;
                double z = d2 + (d3 - d2) * p;
                double r = (Math.sin((float) Math.PI * p) + 1.0D) * (rand.nextDouble() * numberOfBlocks / 16.0D) + 1.0D;
                int minX = (int) Math.floor(x - r / 2.0D), maxX = (int) Math.floor(x + r / 2.0D);
                int minY = (int) Math.floor(y - r / 2.0D), maxY = (int) Math.floor(y + r / 2.0D);
                int minZ = (int) Math.floor(z - r / 2.0D), maxZ = (int) Math.floor(z + r / 2.0D);
                for (int bx = minX; bx <= maxX; bx++) {
                    for (int by = minY; by <= maxY; by++) {
                        for (int bz = minZ; bz <= maxZ; bz++) {
                            if (by >= 1 && by < 255) {
                                BlockPos bp = new BlockPos(bx, by, bz);
                                if (!worldIn.isBlockPresent(bp)) continue;
                                net.minecraft.block.BlockState cur = worldIn.getBlockState(bp);
                                if (predicate == null || predicate.test(cur)) {
                                    worldIn.setBlockState(bp, oreBlock, 2);
                                }
                            }
                        }
                    }
                }
            }
            return true;
        }
    }

    public static class WorldGenBush extends WorldGenerator {
        private final net.minecraft.block.Block block;
        public WorldGenBush(net.minecraft.block.Block blockIn) { this.block = blockIn; }
        @Override
        public boolean generate(World worldIn, java.util.Random rand, BlockPos position) {
            for (int i = 0; i < 64; i++) {
                BlockPos bp = position.add(rand.nextInt(8) - rand.nextInt(8), rand.nextInt(4) - rand.nextInt(4), rand.nextInt(8) - rand.nextInt(8));
                if (!worldIn.isBlockPresent(bp)) continue;
                if (worldIn.isAirBlock(bp) && bp.getY() < 255 && block != null && block.getDefaultState().isValidPosition(worldIn, bp)) {
                    worldIn.setBlockState(bp, block.getDefaultState(), 2);
                }
            }
            return true;
        }
    }

    public static class WorldGenLakes extends WorldGenerator {
        private final net.minecraft.block.Block block;
        public WorldGenLakes(net.minecraft.block.Block blockIn) { this.block = blockIn; }
        @Override
        public boolean generate(World worldIn, java.util.Random rand, BlockPos position) { return false; }
    }

    public static class WorldGenLiquids extends WorldGenerator {
        private final net.minecraft.block.Block block;
        public WorldGenLiquids(net.minecraft.block.Block blockIn) { this.block = blockIn; }
        @Override
        public boolean generate(World worldIn, java.util.Random rand, BlockPos position) { return false; }
    }

    public static class NoiseGeneratorOctaves {
        private final net.minecraft.world.gen.ImprovedNoiseGenerator[] generators;
        private final int octaves;
        public NoiseGeneratorOctaves(java.util.Random seed, int octavesIn) {
            this.octaves = Math.max(1, octavesIn);
            this.generators = new net.minecraft.world.gen.ImprovedNoiseGenerator[this.octaves];
            for (int i = 0; i < this.octaves; i++) {
                this.generators[i] = new net.minecraft.world.gen.ImprovedNoiseGenerator(seed);
            }
        }
        public double[] generateNoiseOctaves(@Nullable double[] noiseArray, int xOffset, int yOffset, int zOffset, int xSize, int ySize, int zSize, double xScale, double yScale, double zScale) {
            int total = Math.max(0, xSize * ySize * zSize);
            if (noiseArray == null || noiseArray.length < total) noiseArray = new double[total];
            else java.util.Arrays.fill(noiseArray, 0.0D);
            double d3 = 1.0D;
            for (int j = 0; j < this.octaves; j++) {
                double dx = (double) xOffset * d3 * xScale;
                double dy = (double) yOffset * d3 * yScale;
                double dz = (double) zOffset * d3 * zScale;
                int idx = 0;
                for (int ix = 0; ix < xSize; ix++) {
                    for (int iz = 0; iz < zSize; iz++) {
                        for (int iy = 0; iy < ySize; iy++) {
                            double val = this.generators[j].func_215456_a(dx + ix * d3 * xScale, dy + iy * d3 * yScale, dz + iz * d3 * zScale, yScale * d3, dy);
                            if (idx < noiseArray.length) noiseArray[idx] += val / d3;
                            idx++;
                        }
                    }
                }
                d3 /= 2.0D;
            }
            return noiseArray;
        }
        public double[] generateNoiseOctaves(@Nullable double[] noiseArray, int xOffset, int zOffset, int xSize, int zSize, double xScale, double zScale, double p) {
            return generateNoiseOctaves(noiseArray, xOffset, 10, zOffset, xSize, 1, zSize, xScale, 1.0D, zScale);
        }
    }

    public static abstract class GenLayer {
        @Nullable protected GenLayer parent;
        private long baseSeed;
        private long worldGenSeed;
        private long chunkSeed;
        public GenLayer(long seed) { this.baseSeed = seed; this.baseSeed *= this.baseSeed * 6364136223846793005L + 1442695040888963407L; this.baseSeed += seed; }
        public void initWorldGenSeed(long seed) {
            this.worldGenSeed = seed;
            if (this.parent != null) this.parent.initWorldGenSeed(seed);
            this.worldGenSeed *= this.worldGenSeed * 6364136223846793005L + 1442695040888963407L;
            this.worldGenSeed += this.baseSeed;
        }
        public void initChunkSeed(long x, long z) {
            this.chunkSeed = this.worldGenSeed;
            this.chunkSeed *= this.chunkSeed * 6364136223846793005L + 1442695040888963407L;
            this.chunkSeed += x;
            this.chunkSeed *= this.chunkSeed * 6364136223846793005L + 1442695040888963407L;
            this.chunkSeed += z;
        }
        protected int nextInt(int bound) {
            int i = (int) ((this.chunkSeed >> 24) % Math.max(1, bound));
            if (i < 0) i += bound;
            this.chunkSeed *= this.chunkSeed * 6364136223846793005L + 1442695040888963407L;
            this.chunkSeed += this.worldGenSeed;
            return i;
        }
        protected int selectRandom(int... choices) { return choices[nextInt(choices.length)]; }
        protected int selectModeOrRandom(int a, int b, int c, int d) {
            if (b == c && c == d) return b;
            if (a == b && a == c) return a;
            if (a == b && a == d) return a;
            if (a == c && a == d) return a;
            return selectRandom(a, b, c, d);
        }
        public abstract int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight);
    }

    public static class GenLayerZoom extends GenLayer {
        public GenLayerZoom(long seed, GenLayer parent) { super(seed); this.parent = parent; }
        public static GenLayer magnify(long seed, GenLayer layer, int count) {
            GenLayer cur = layer;
            for (int i = 0; i < count; i++) cur = new GenLayerZoom(seed + i, cur);
            return cur;
        }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            int px = areaX >> 1, py = areaY >> 1;
            int pw = (areaWidth >> 1) + 2, ph = (areaHeight >> 1) + 2;
            int[] p = parent != null ? parent.getInts(px, py, pw, ph) : IntCache.getIntCache(pw * ph);
            int[] out = IntCache.getIntCache(areaWidth * areaHeight);
            for (int z = 0; z < areaHeight; z++) {
                for (int x = 0; x < areaWidth; x++) {
                    int sx = ((areaX + x) >> 1) - px;
                    int sz = ((areaY + z) >> 1) - py;
                    int idx = Math.max(0, Math.min(p.length - 1, sx + sz * pw));
                    out[x + z * areaWidth] = p[idx];
                }
            }
            return out;
        }
    }

    public static class GenLayerFuzzyZoom extends GenLayerZoom {
        public GenLayerFuzzyZoom(long seed, GenLayer parent) { super(seed, parent); }
    }

    public static class GenLayerVoronoiZoom extends GenLayerZoom {
        public GenLayerVoronoiZoom(long seed, GenLayer parent) { super(seed, parent); }
    }

    public static class GenLayerSmooth extends GenLayer {
        public GenLayerSmooth(long seed, GenLayer parent) { super(seed); this.parent = parent; }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            return parent != null ? parent.getInts(areaX, areaY, areaWidth, areaHeight) : IntCache.getIntCache(areaWidth * areaHeight);
        }
    }

    public static class GenLayerRiverInit extends GenLayerSmooth {
        public GenLayerRiverInit(long seed, GenLayer parent) { super(seed, parent); }
    }

    public static class GenLayerRiver extends GenLayerSmooth {
        public GenLayerRiver(long seed, GenLayer parent) { super(seed, parent); }
    }

    public static class GenLayerRiverMix extends GenLayer {
        private final GenLayer biomeLayer;
        private final GenLayer riverLayer;
        public GenLayerRiverMix(long seed, GenLayer biomeLayer, GenLayer riverLayer) {
            super(seed);
            this.biomeLayer = biomeLayer;
            this.riverLayer = riverLayer;
        }
        @Override
        public void initWorldGenSeed(long seed) {
            biomeLayer.initWorldGenSeed(seed);
            riverLayer.initWorldGenSeed(seed);
            super.initWorldGenSeed(seed);
        }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            return biomeLayer.getInts(areaX, areaY, areaWidth, areaHeight);
        }
    }

    public static class GenLayerIsland extends GenLayer {
        public GenLayerIsland(long seed) { super(seed); }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            int[] out = IntCache.getIntCache(areaWidth * areaHeight);
            this.initChunkSeed((long) areaX, (long) areaY);
            for (int i = 0; i < out.length; i++) out[i] = this.nextInt(10) == 0 ? 1 : 0;
            return out;
        }
    }

    public static class GenLayerAddIsland extends GenLayer {
        public GenLayerAddIsland(long seed, GenLayer parent) { super(seed); this.parent = parent; }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            return parent != null ? parent.getInts(areaX, areaY, areaWidth, areaHeight) : IntCache.getIntCache(areaWidth * areaHeight);
        }
    }

    public static class GenLayerRemoveTooMuchOcean extends GenLayer {
        public GenLayerRemoveTooMuchOcean(long seed, GenLayer parent) { super(seed); this.parent = parent; }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            return parent != null ? parent.getInts(areaX, areaY, areaWidth, areaHeight) : IntCache.getIntCache(areaWidth * areaHeight);
        }
    }

    public static class GenLayerAddMushroomIsland extends GenLayer {
        public GenLayerAddMushroomIsland(long seed, GenLayer parent) { super(seed); this.parent = parent; }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            return parent != null ? parent.getInts(areaX, areaY, areaWidth, areaHeight) : IntCache.getIntCache(areaWidth * areaHeight);
        }
    }

    public static class GenLayerAddSnow extends GenLayer {
        public GenLayerAddSnow(long seed, GenLayer parent) { super(seed); this.parent = parent; }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            return parent != null ? parent.getInts(areaX, areaY, areaWidth, areaHeight) : IntCache.getIntCache(areaWidth * areaHeight);
        }
    }

    public static class GenLayerShore extends GenLayer {
        public GenLayerShore(long seed, GenLayer parent) { super(seed); this.parent = parent; }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            return parent != null ? parent.getInts(areaX, areaY, areaWidth, areaHeight) : IntCache.getIntCache(areaWidth * areaHeight);
        }
    }

    public static class GenLayerDeepOcean extends GenLayer {
        public GenLayerDeepOcean(long seed, GenLayer parent) { super(seed); this.parent = parent; }
        @Override
        public int[] getInts(int areaX, int areaY, int areaWidth, int areaHeight) {
            return parent != null ? parent.getInts(areaX, areaY, areaWidth, areaHeight) : IntCache.getIntCache(areaWidth * areaHeight);
        }
    }

    public static class MapGenBase {
        protected static final net.minecraft.block.BlockState AIR = net.minecraft.block.Blocks.AIR.getDefaultState();
        protected static final net.minecraft.block.BlockState FLOWING_LAVA = net.minecraft.block.Blocks.LAVA.getDefaultState();
        protected int range = 8;
        protected java.util.Random rand = new java.util.Random();
        @Nullable protected World world;
        public void generate(World worldIn, int x, int z, net.minecraft.world.chunk.ChunkPrimer primer) {
            this.world = worldIn;
        }
        protected void recursiveGenerate(World worldIn, int chunkX, int chunkZ, int originalX, int originalZ, net.minecraft.world.chunk.ChunkPrimer primer) {}
    }

    public static class MapGenCaves extends MapGenBase {
        protected boolean canReplaceBlock(net.minecraft.block.BlockState state, net.minecraft.block.BlockState above) {
            net.minecraft.block.Block b = state.getBlock();
            return b == net.minecraft.block.Blocks.STONE || b == net.minecraft.block.Blocks.DIRT || b == net.minecraft.block.Blocks.GRASS_BLOCK;
        }
        protected void addTunnel(long seed, int chunkX, int chunkZ, net.minecraft.world.chunk.ChunkPrimer primer, double x, double y, double z, float width, float yaw, float pitch, int curStep, int totalSteps, double yScale) {}
    }

    public static class MapGenRavine extends MapGenBase {
        protected void addTunnel(long seed, int chunkX, int chunkZ, net.minecraft.world.chunk.ChunkPrimer primer, double x, double y, double z, float width, float yaw, float pitch, int curStep, int totalSteps, double yScale) {}
        protected void digBlock(net.minecraft.world.chunk.ChunkPrimer data, int x, int y, int z, int chunkX, int chunkZ, boolean foundTop) {}
    }

    public static final class MapGenStructureIO {
        private MapGenStructureIO() {}
        public static void registerStructure(Class<? extends StructureStart> startClass, String structureName) {}
        public static void registerStructureComponent(Class<?> componentClass, String componentName) {}
    }

    public static class StructureBoundingBox extends net.minecraft.util.math.MutableBoundingBox {
        public StructureBoundingBox() { super(); }
        public StructureBoundingBox(int[] coords) { super(coords); }
        public StructureBoundingBox(net.minecraft.util.math.MutableBoundingBox other) { super(other); }
        public StructureBoundingBox(int xMin, int yMin, int zMin, int xMax, int yMax, int zMax) { super(xMin, yMin, zMin, xMax, yMax, zMax); }
        public StructureBoundingBox(int xMin, int zMin, int xMax, int zMax) { super(xMin, 0, zMin, xMax, 255, zMax); }
        public static StructureBoundingBox getNewBoundingBox() { return new StructureBoundingBox(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE); }
        public static StructureBoundingBox createProper(int x1, int y1, int z1, int x2, int y2, int z2) {
            return new StructureBoundingBox(Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2), Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
        }
        public static StructureBoundingBox getComponentToAddBoundingBox(int sx, int sy, int sz, int xMin, int yMin, int zMin, int xMax, int yMax, int zMax, Direction facing) {
            return new StructureBoundingBox(net.minecraft.util.math.MutableBoundingBox.getComponentToAddBoundingBox(sx, sy, sz, xMin, yMin, zMin, xMax, yMax, zMax, facing));
        }
        public boolean intersectsWith(net.minecraft.util.math.MutableBoundingBox other) {
            return other != null && this.maxX >= other.minX && this.minX <= other.maxX && this.maxZ >= other.minZ && this.minZ <= other.maxZ && this.maxY >= other.minY && this.minY <= other.maxY;
        }
        public boolean intersectsWith(int minXIn, int minZIn, int maxXIn, int maxZIn) {
            return this.maxX >= minXIn && this.minX <= maxXIn && this.maxZ >= minZIn && this.minZ <= maxZIn;
        }
        public void expandTo(net.minecraft.util.math.MutableBoundingBox other) { super.expandTo(other); }
        public int getXSize() { return this.maxX - this.minX + 1; }
        public int getYSize() { return this.maxY - this.minY + 1; }
        public int getZSize() { return this.maxZ - this.minZ + 1; }
        public boolean isVecInside(net.minecraft.util.math.vector.Vector3i vec) { return super.isVecInside(vec); }
    }

    public static abstract class StructureComponent extends net.minecraft.world.gen.feature.structure.StructurePiece {
        private static final net.minecraft.world.gen.feature.structure.IStructurePieceType LEGACY_PIECE = net.minecraft.world.gen.feature.structure.IStructurePieceType.MINESHAFT_CORRIDOR;
        public StructureComponent() { super(LEGACY_PIECE, 0); }
        protected StructureComponent(int type) { super(LEGACY_PIECE, type); }
        public StructureComponent(net.minecraft.nbt.CompoundNBT nbt) { super(LEGACY_PIECE, nbt); }

        @Override
        public StructureBoundingBox getBoundingBox() {
            if (this.boundingBox instanceof StructureBoundingBox) return (StructureBoundingBox) this.boundingBox;
            return this.boundingBox != null ? new StructureBoundingBox(this.boundingBox) : StructureBoundingBox.getNewBoundingBox();
        }

        public void buildComponent(StructureComponent componentIn, List<StructureComponent> listIn, java.util.Random rand) {}

        protected void writeStructureToNBT(net.minecraft.nbt.CompoundNBT tagCompound) {}
        protected void readStructureFromNBT(net.minecraft.nbt.CompoundNBT tagCompound, net.minecraft.world.gen.feature.template.TemplateManager templateManager) {}
        @Override
        protected void readAdditional(net.minecraft.nbt.CompoundNBT tagCompound) { this.writeStructureToNBT(tagCompound); }

        public boolean addComponentParts(World worldIn, java.util.Random randomIn, StructureBoundingBox structureBoundingBoxIn) { return true; }

        @Override
        public boolean func_230383_a_(net.minecraft.world.ISeedReader seedReader, net.minecraft.world.gen.feature.structure.StructureManager mgr, net.minecraft.world.gen.ChunkGenerator gen, java.util.Random rand, net.minecraft.util.math.MutableBoundingBox box, net.minecraft.util.math.ChunkPos chunkPos, BlockPos pos) {
            if (seedReader instanceof World) {
                StructureBoundingBox sbb = box instanceof StructureBoundingBox ? (StructureBoundingBox) box : new StructureBoundingBox(box);
                return this.addComponentParts((World) seedReader, rand, sbb);
            }
            return true;
        }

        public static StructureComponent findIntersecting(List<StructureComponent> listIn, StructureBoundingBox boundingboxIn) {
            for (StructureComponent comp : listIn) {
                if (comp.getBoundingBox() != null && comp.getBoundingBox().intersectsWith(boundingboxIn)) {
                    return comp;
                }
            }
            return null;
        }

        protected int getXWithOffset(int x, int z) { return super.getXWithOffset(x, z); }
        protected int getYWithOffset(int y) { return super.getYWithOffset(y); }
        protected int getZWithOffset(int x, int z) { return super.getZWithOffset(x, z); }

        protected void setBlockState(World worldIn, net.minecraft.block.BlockState blockstateIn, int x, int y, int z, StructureBoundingBox boundingboxIn) {
            int wx = getXWithOffset(x, z), wy = getYWithOffset(y), wz = getZWithOffset(x, z);
            BlockPos bp = new BlockPos(wx, wy, wz);
            if (boundingboxIn.isVecInside(bp)) worldIn.setBlockState(bp, blockstateIn, 2);
        }

        protected net.minecraft.block.BlockState getBlockStateFromPos(World worldIn, int x, int y, int z, StructureBoundingBox boundingboxIn) {
            int wx = getXWithOffset(x, z), wy = getYWithOffset(y), wz = getZWithOffset(x, z);
            BlockPos bp = new BlockPos(wx, wy, wz);
            return boundingboxIn.isVecInside(bp) ? worldIn.getBlockState(bp) : net.minecraft.block.Blocks.AIR.getDefaultState();
        }

        protected void fillWithBlocks(World worldIn, StructureBoundingBox boundingboxIn, int xMin, int yMin, int zMin, int xMax, int yMax, int zMax, net.minecraft.block.BlockState boundaryBlockState, net.minecraft.block.BlockState insideBlockState, boolean existingOnly) {
            for (int y = yMin; y <= yMax; y++) {
                for (int x = xMin; x <= xMax; x++) {
                    for (int z = zMin; z <= zMax; z++) {
                        if (!existingOnly || getBlockStateFromPos(worldIn, x, y, z, boundingboxIn).getMaterial() != net.minecraft.block.material.Material.AIR) {
                            boolean boundary = y == yMin || y == yMax || x == xMin || x == xMax || z == zMin || z == zMax;
                            setBlockState(worldIn, boundary ? boundaryBlockState : insideBlockState, x, y, z, boundingboxIn);
                        }
                    }
                }
            }
        }

        protected void fillWithAir(World worldIn, StructureBoundingBox structurebb, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            for (int y = minY; y <= maxY; y++) {
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        setBlockState(worldIn, net.minecraft.block.Blocks.AIR.getDefaultState(), x, y, z, structurebb);
                    }
                }
            }
        }

        protected void fillWithRandomizedBlocks(World worldIn, StructureBoundingBox boundingboxIn, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, boolean alwaysReplace, java.util.Random rand, net.minecraft.world.gen.feature.structure.StructurePiece.BlockSelector blockselector) {
            for (int y = minY; y <= maxY; y++) {
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        if (!alwaysReplace || getBlockStateFromPos(worldIn, x, y, z, boundingboxIn).getMaterial() != net.minecraft.block.material.Material.AIR) {
                            blockselector.selectBlocks(rand, x, y, z, y == minY || y == maxY || x == minX || x == maxX || z == minZ || z == maxZ);
                            setBlockState(worldIn, blockselector.getBlockState(), x, y, z, boundingboxIn);
                        }
                    }
                }
            }
        }

        protected void generateMaybeBox(World worldIn, StructureBoundingBox sbb, java.util.Random rand, float chance, int startX, int startY, int startZ, int endX, int endY, int endZ, net.minecraft.block.BlockState edgeState, net.minecraft.block.BlockState state, boolean requireNonAir, int requiredSkylight) {
            generateMaybeBox(worldIn, sbb, rand, chance, startX, startY, startZ, endX, endY, endZ, edgeState, state, requireNonAir, requiredSkylight > 0);
        }
        protected void generateMaybeBox(World worldIn, StructureBoundingBox sbb, java.util.Random rand, float chance, int startX, int startY, int startZ, int endX, int endY, int endZ, net.minecraft.block.BlockState edgeState, net.minecraft.block.BlockState state, boolean requireNonAir, boolean requiredSkylight) {
            for (int y = startY; y <= endY; y++) {
                for (int x = startX; x <= endX; x++) {
                    for (int z = startZ; z <= endZ; z++) {
                        if (rand.nextFloat() <= chance && (!requireNonAir || getBlockStateFromPos(worldIn, x, y, z, sbb).getMaterial() != net.minecraft.block.material.Material.AIR)) {
                            boolean edge = y == startY || y == endY || x == startX || x == endX || z == startZ || z == endZ;
                            setBlockState(worldIn, edge ? edgeState : state, x, y, z, sbb);
                        }
                    }
                }
            }
        }

        protected void randomlyPlaceBlock(World worldIn, StructureBoundingBox boundingboxIn, java.util.Random rand, float chance, int x, int y, int z, net.minecraft.block.BlockState blockstateIn) {
            if (rand.nextFloat() < chance) setBlockState(worldIn, blockstateIn, x, y, z, boundingboxIn);
        }

        protected void randomlyRareFillWithBlocks(World worldIn, StructureBoundingBox boundingboxIn, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, net.minecraft.block.BlockState blockstateIn, boolean excludeAir) {
            fillWithBlocks(worldIn, boundingboxIn, minX, minY, minZ, maxX, maxY, maxZ, blockstateIn, blockstateIn, excludeAir);
        }

        protected void replaceAirAndLiquidDownwards(World worldIn, net.minecraft.block.BlockState blockstateIn, int x, int y, int z, StructureBoundingBox boundingboxIn) {
            int wx = getXWithOffset(x, z), wy = getYWithOffset(y), wz = getZWithOffset(x, z);
            if (!boundingboxIn.isVecInside(new BlockPos(wx, wy, wz))) return;
            while ((worldIn.isAirBlock(new BlockPos(wx, wy, wz)) || worldIn.getBlockState(new BlockPos(wx, wy, wz)).getMaterial().isLiquid()) && wy > 1) {
                worldIn.setBlockState(new BlockPos(wx, wy, wz), blockstateIn, 2);
                wy--;
            }
        }

        protected void placeTorch(World worldIn, @Nullable Direction facing, int x, int y, int z, StructureBoundingBox boundingboxIn) {
            net.minecraft.block.BlockState state = (facing != null && facing.getAxis().isHorizontal())
                ? net.minecraft.block.Blocks.WALL_TORCH.getDefaultState().with(net.minecraft.block.WallTorchBlock.HORIZONTAL_FACING, facing)
                : net.minecraft.block.Blocks.TORCH.getDefaultState();
            this.setBlockState(worldIn, state, x, y, z, boundingboxIn);
        }

        protected boolean isLiquidInStructureBoundingBox(World worldIn, StructureBoundingBox boundingboxIn) { return false; }

        protected boolean generateChest(World worldIn, StructureBoundingBox structurebb, java.util.Random randomIn, int x, int y, int z, ResourceLocation loot) {
            int wx = getXWithOffset(x, z), wy = getYWithOffset(y), wz = getZWithOffset(x, z);
            BlockPos bp = new BlockPos(wx, wy, wz);
            if (structurebb.isVecInside(bp) && worldIn.getBlockState(bp).getBlock() != net.minecraft.block.Blocks.CHEST) {
                worldIn.setBlockState(bp, net.minecraft.block.Blocks.CHEST.getDefaultState(), 2);
                net.minecraft.tileentity.TileEntity te = worldIn.getTileEntity(bp);
                if (te instanceof net.minecraft.tileentity.ChestTileEntity) {
                    ((net.minecraft.tileentity.ChestTileEntity) te).setLootTable(loot, randomIn.nextLong());
                }
                return true;
            }
            return false;
        }
    }

    public static abstract class StructureStart {
        protected final java.util.LinkedList<StructureComponent> components = new java.util.LinkedList<>();
        protected StructureBoundingBox boundingBox = StructureBoundingBox.getNewBoundingBox();
        private int chunkPosX;
        private int chunkPosZ;
        public StructureStart() {}
        public StructureStart(int chunkX, int chunkZ) { this.chunkPosX = chunkX; this.chunkPosZ = chunkZ; }
        public StructureBoundingBox getBoundingBox() { return this.boundingBox; }
        public java.util.LinkedList<StructureComponent> getComponents() { return this.components; }
        public int getChunkPosX() { return this.chunkPosX; }
        public int getChunkPosZ() { return this.chunkPosZ; }
        protected void updateBoundingBox() {
            this.boundingBox = StructureBoundingBox.getNewBoundingBox();
            for (StructureComponent comp : this.components) {
                this.boundingBox.expandTo(comp.getBoundingBox());
            }
        }
        protected void markAvailableHeight(World worldIn, java.util.Random rand, int offset) {}
        protected void setRandomHeight(World worldIn, java.util.Random rand, int min, int max) {}
        public void writeToNBT(net.minecraft.nbt.CompoundNBT tagCompound) {}
        public void readFromNBT(net.minecraft.nbt.CompoundNBT tagCompound) {}
        public net.minecraft.nbt.CompoundNBT writeStructureComponentsToNBT(int chunkX, int chunkZ) {
            net.minecraft.nbt.CompoundNBT nbt = new net.minecraft.nbt.CompoundNBT();
            nbt.putInt("ChunkX", chunkX);
            nbt.putInt("ChunkZ", chunkZ);
            writeToNBT(nbt);
            return nbt;
        }
        public boolean isSizeableStructure() { return true; }
    }

    public static final class InitMapGenEvent {
        public enum EventType { CAVE, MINESHAFT, NETHER_BRIDGE, NETHER_CAVE, RAVINE, SCATTERED_FEATURE, STRONGHOLD, VILLAGE, OCEAN_MONUMENT, WOODLAND_MANSION, END_CITY, CUSTOM }
    }

    public static final class PopulateChunkEvent {
        public static class Pre extends net.minecraftforge.eventbus.api.Event {
            private final Object chunkGenerator;
            private final World world;
            private final java.util.Random rand;
            private final int chunkX;
            private final int chunkZ;
            private final boolean hasVillageGenerated;
            public Pre(Object chunkGenerator, World world, java.util.Random rand, int chunkX, int chunkZ, boolean hasVillageGenerated) {
                this.chunkGenerator = chunkGenerator;
                this.world = world;
                this.rand = rand;
                this.chunkX = chunkX;
                this.chunkZ = chunkZ;
                this.hasVillageGenerated = hasVillageGenerated;
            }
            public Object getGen() { return chunkGenerator; }
            public World getWorld() { return world; }
            public java.util.Random getRand() { return rand; }
            public int getChunkX() { return chunkX; }
            public int getChunkZ() { return chunkZ; }
            public boolean isHasVillageGenerated() { return hasVillageGenerated; }
        }
        public static final class Populate {
            public enum EventType { DUNGEON, FIRE, GLOWSTONE, ICE, LAKE, LAVA, NETHER_LAVA, NETHER_LAVA2, NETHER_MAGMA, ANIMALS, CUSTOM }
        }
    }

    public static final class BiomeEvent {
        private BiomeEvent() {}
        public static class GetVillageBlockID extends net.minecraftforge.eventbus.api.Event {
            private final net.minecraft.world.biome.Biome biome;
            private final net.minecraft.block.BlockState original;
            private net.minecraft.block.BlockState replacement;
            public GetVillageBlockID(@Nullable net.minecraft.world.biome.Biome biome, net.minecraft.block.BlockState original) {
                this.biome = biome;
                this.original = original;
                this.replacement = original;
            }
            @Nullable public net.minecraft.world.biome.Biome getBiome() { return biome; }
            public net.minecraft.block.BlockState getOriginal() { return original; }
            public net.minecraft.block.BlockState getReplacement() { return replacement; }
            public void setReplacement(net.minecraft.block.BlockState replacement) { this.replacement = replacement; }
        }
        public static class GetWaterColor extends net.minecraftforge.eventbus.api.Event {
            private final net.minecraft.world.biome.Biome biome;
            private final int originalColor;
            private int newColor;
            public GetWaterColor(@Nullable net.minecraft.world.biome.Biome biome, int originalColor) {
                this.biome = biome; this.originalColor = originalColor; this.newColor = originalColor;
            }
            @Nullable public net.minecraft.world.biome.Biome getBiome() { return biome; }
            public int getOriginalColor() { return originalColor; }
            public int getNewColor() { return newColor; }
            public void setNewColor(int newColor) { this.newColor = newColor; }
        }
    }

    public static final class DecorateBiomeEvent {
        public static final class Decorate {
            public enum EventType { BIG_SHROOM, CACTUS, CLAY, DEAD_BUSH, LILYPAD, FLOWERS, GRASS, LAKE_WATER, LAKE_LAVA, PUMPKIN, REED, SAND, SAND_PASS2, SHROOM, TREE, CUSTOM, DESERT_WELL, FOSSIL, ICE, ROCK }
        }
    }

    public static final class ChunkGeneratorEvent {
        private ChunkGeneratorEvent() {}
        public static class ReplaceBiomeBlocks extends net.minecraftforge.eventbus.api.Event {
            private final Object gen;
            private final int x;
            private final int z;
            private final net.minecraft.world.chunk.ChunkPrimer primer;
            private final World world;
            public ReplaceBiomeBlocks(Object gen, int x, int z, net.minecraft.world.chunk.ChunkPrimer primer, World world) {
                this.gen = gen; this.x = x; this.z = z; this.primer = primer; this.world = world;
            }
            public Object getGenerator() { return this.gen; }
            public int getX() { return this.x; }
            public int getZ() { return this.z; }
            public net.minecraft.world.chunk.ChunkPrimer getPrimer() { return this.primer; }
            public World getWorld() { return this.world; }
        }
    }

    public static final class OreGenEvent {
        private OreGenEvent() {}
        public static final class GenerateMinable {
            private GenerateMinable() {}
            public enum EventType {
                COAL, DIAMOND, DIRT, GOLD, GRAVEL, IRON, LAPIS, REDSTONE, QUARTZ, DIORITE, GRANITE, ANDESITE, EMERALD, SILVERFISH, CUSTOM
            }
        }
    }

    public static final class TerrainGen {
        private TerrainGen() {}
        public static <T> T getModdedNoiseGenerators(@Nullable World world, @Nullable java.util.Random rand, T ctx) { return ctx; }
        public static <T extends MapGenBase> T getModdedMapGen(T original, InitMapGenEvent.EventType type) { return original; }
        public static MapGenStructure getModdedMapGen(MapGenStructure original, InitMapGenEvent.EventType type) { return original; }
        public static boolean populate(Object chunkGenerator, World world, java.util.Random rand, int chunkX, int chunkZ, boolean hasVillageGenerated, PopulateChunkEvent.Populate.EventType type) { return true; }
        public static boolean decorate(World world, java.util.Random rand, BlockPos pos, DecorateBiomeEvent.Decorate.EventType type) { return true; }
        public static boolean generateOre(World world, java.util.Random rand, Object generator, BlockPos pos, OreGenEvent.GenerateMinable.EventType type) { return true; }
        public static boolean saplingGrowTree(World world, java.util.Random rand, BlockPos pos) { return true; }
    }

    public static BlockPos getTopSolidOrLiquidBlock(@Nullable net.minecraft.world.IWorldReader world, @Nullable BlockPos pos) {
        if (pos == null) return BlockPos.ZERO;
        if (world == null) return pos;
        return world.getHeight(net.minecraft.world.gen.Heightmap.Type.MOTION_BLOCKING, pos);
    }

    public static net.minecraft.entity.effect.LightningBoltEntity createLightningBolt(
        @Nullable World world,
        double x,
        double y,
        double z,
        boolean effectOnly
    ) {
        net.minecraft.entity.effect.LightningBoltEntity bolt =
            new net.minecraft.entity.effect.LightningBoltEntity(net.minecraft.entity.EntityType.LIGHTNING_BOLT, world);
        bolt.setLocationAndAngles(x, y, z, 0.0F, 0.0F);
        bolt.setEffectOnly(effectOnly);
        return bolt;
    }

    public static boolean addWeatherEffect(@Nullable World world, @Nullable Entity bolt) {
        if (world == null || bolt == null) return false;
        return world.addEntity(bolt);
    }

    public static class PortalPosition extends BlockPos {
        public long lastUpdateTime;
        public PortalPosition(BlockPos pos, long lastUpdate) {
            super(pos.getX(), pos.getY(), pos.getZ());
            this.lastUpdateTime = lastUpdate;
        }
    }

    public static final class PooledMutableBlockPos extends BlockPos.Mutable {
        private PooledMutableBlockPos(int x, int y, int z) {
            super(x, y, z);
        }
        public static PooledMutableBlockPos retain() { return retain(0, 0, 0); }
        public static PooledMutableBlockPos retain(double x, double y, double z) {
            return retain((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        }
        public static PooledMutableBlockPos retain(net.minecraft.util.math.vector.Vector3i vec) {
            return retain(vec.getX(), vec.getY(), vec.getZ());
        }
        public static PooledMutableBlockPos retain(int x, int y, int z) {
            return new PooledMutableBlockPos(x, y, z);
        }
        public void release() {}
        public PooledMutableBlockPos setPos(int x, int y, int z) {
            super.setPos(x, y, z);
            return this;
        }
        public PooledMutableBlockPos setPos(double x, double y, double z) {
            super.setPos(x, y, z);
            return this;
        }
        public PooledMutableBlockPos setPos(net.minecraft.util.math.vector.Vector3i vec) {
            super.setPos(vec);
            return this;
        }
        public PooledMutableBlockPos move(net.minecraft.util.Direction facing) {
            super.move(facing);
            return this;
        }
        public PooledMutableBlockPos move(net.minecraft.util.Direction facing, int n) {
            super.move(facing, n);
            return this;
        }
    }

    public static class MapStorage {
        @Nullable private final net.minecraft.world.storage.DimensionSavedDataManager manager;
        public MapStorage(@Nullable net.minecraft.world.storage.DimensionSavedDataManager manager) {
            this.manager = manager;
        }
        public MapStorage(@Nullable ISaveHandler ignored) {
            this((net.minecraft.world.storage.DimensionSavedDataManager) null);
        }
        @Nullable
        public <T extends net.minecraft.world.storage.WorldSavedData> T getOrLoadData(java.util.function.Supplier<T> factory, String dataIdentifier) {
            if (manager == null || factory == null || dataIdentifier == null) return null;
            return manager.get(factory, dataIdentifier);
        }
        @Nullable
        public <T extends net.minecraft.world.storage.WorldSavedData> T getOrLoadDataByName(java.util.function.Function<String, T> factory, String dataIdentifier) {
            if (manager == null || factory == null || dataIdentifier == null) return null;
            return manager.get(() -> factory.apply(dataIdentifier), dataIdentifier);
        }
        public void setData(String dataIdentifier, @Nullable net.minecraft.world.storage.WorldSavedData data) {
            if (manager != null && data != null) manager.set(data);
        }
        public int getUniqueDataId(String key) { return 0; }
    }

    public static class SaveDataMemoryStorage extends MapStorage {
        public SaveDataMemoryStorage() { super((net.minecraft.world.storage.DimensionSavedDataManager) null); }
    }

    public static class WorldGenDungeons extends WorldGenerator {
        public WorldGenDungeons() {}
        @Override public boolean generate(World worldIn, java.util.Random rand, BlockPos position) { return false; }
    }

    public interface ITradeList {
        void addMerchantRecipe(net.minecraft.entity.merchant.IMerchant merchant, net.minecraft.item.MerchantOffers recipeList, java.util.Random random);
    }

    public static abstract class LegacyLootEntry extends net.minecraft.loot.LootEntry {
        protected final int weight;
        protected final int quality;
        protected final String entryName;
        protected LegacyLootEntry(int weight, int quality, net.minecraft.loot.conditions.ILootCondition[] conditions, String entryName) {
            super(conditions != null ? conditions : new net.minecraft.loot.conditions.ILootCondition[0]);
            this.weight = weight;
            this.quality = quality;
            this.entryName = entryName;
        }
        public abstract void addLoot(java.util.Collection<ItemStack> stacks, java.util.Random rand, net.minecraft.loot.LootContext context);
        protected void serialize(com.google.gson.JsonObject json, com.google.gson.JsonSerializationContext context) {}
        @Override public net.minecraft.loot.LootPoolEntryType func_230420_a_() { return net.minecraft.loot.LootEntryManager.EMPTY; }
        @Override public boolean expand(net.minecraft.loot.LootContext context, java.util.function.Consumer<net.minecraft.loot.ILootGenerator> generatorConsumer) { return false; }
    }

    private static final java.util.Map<World, Object> CUSTOM_CHUNK_PROVIDERS =
        Collections.synchronizedMap(new java.util.WeakHashMap<>());
    ${if (dynamicDimensions) "public static Object customChunkProvider(World world) { return CUSTOM_CHUNK_PROVIDERS.get(world); } public static void forgetChunkProvider(World world) { CUSTOM_CHUNK_PROVIDERS.remove(world); }" else ""}
    public static void setChunkProvider(@Nullable World world, @Nullable Object cp) {
        if (world != null && cp != null) CUSTOM_CHUNK_PROVIDERS.put(world, cp);
    }
    @Nullable public static net.minecraft.world.chunk.Chunk provideChunk(@Nullable ChunkProviderServer cp, int x, int z) {
        return cp != null ? cp.getChunk(x, z, true) : null;
    }
    public static boolean areAllPlayersAsleep(@Nullable Object world) {
        return world instanceof ServerWorld && ((ServerWorld) world).getPlayers().stream().allMatch(net.minecraft.entity.player.PlayerEntity::isSleeping);
    }
    public static int getTimeLightningFlash(@Nullable Object world) { return 0; }
    public static boolean canBlockFreezeWater(@Nullable Object world, @Nullable BlockPos pos) {
        return world instanceof net.minecraft.world.IWorldReader && pos != null && ((net.minecraft.world.IWorldReader) world).getBiome(pos).doesWaterFreeze((net.minecraft.world.IWorldReader) world, pos);
    }
    public static boolean canSnowAt(@Nullable Object world, @Nullable BlockPos pos, boolean checkLight) {
        return world instanceof net.minecraft.world.IWorldReader && pos != null && ((net.minecraft.world.IWorldReader) world).getBiome(pos).doesSnowGenerate((net.minecraft.world.IWorldReader) world, pos);
    }
    public static double getHorizon(@Nullable Object world) { return 63.0D; }
    public static net.minecraft.util.math.vector.Vector3d getCloudColour(@Nullable Object world, float partialTicks) {
        return world instanceof net.minecraft.client.world.ClientWorld ? ((net.minecraft.client.world.ClientWorld) world).getCloudColor(partialTicks) : new net.minecraft.util.math.vector.Vector3d(1.0D, 1.0D, 1.0D);
    }
    public static float getStarBrightness(@Nullable Object world, float partialTicks) {
        return world instanceof net.minecraft.client.world.ClientWorld ? ((net.minecraft.client.world.ClientWorld) world).getStarBrightness(partialTicks) : 0.0F;
    }
    public static double getBlockDensity(@Nullable Object world, @Nullable net.minecraft.util.math.vector.Vector3d vec, @Nullable net.minecraft.util.math.AxisAlignedBB box) {
        return 1.0D;
    }
    public static void queueUnloadAll(@Nullable Object chunkProvider) {}
    @Nullable public static Object getProfessionForge(@Nullable net.minecraft.entity.merchant.villager.VillagerEntity villager) {
        return villager != null ? villager.getVillagerData().getProfession() : null;
    }
    public static net.minecraft.util.NonNullList<ItemStack> defaultRecipeGetRemainingItems(@Nullable net.minecraft.inventory.CraftingInventory inv) {
        int size = inv != null ? inv.getSizeInventory() : 0;
        net.minecraft.util.NonNullList<ItemStack> out = net.minecraft.util.NonNullList.withSize(size, ItemStack.EMPTY);
        if (inv != null) {
            for (int i = 0; i < size; i++) {
                ItemStack stack = inv.getStackInSlot(i);
                if (stack.hasContainerItem()) out.set(i, stack.getContainerItem());
            }
        }
        return out;
    }
    public static void enableCommands(@Nullable Object worldSettings) {}
    public static void saveAllData(@Nullable Object storage) {}
    public static void flushCache(@Nullable Object saveFormat) {}
    public static void deleteWorldDirectory(@Nullable Object saveFormat, @Nullable String saveName) {}

    public enum EnumFlowerType {
        DANDELION, POPPY, BLUE_ORCHID, ALLIUM, HOUSTONIA, RED_TULIP, ORANGE_TULIP, WHITE_TULIP, PINK_TULIP, OXEYE_DAISY
    }

    public static BiomeDecorator getBiomeDecorator(@Nullable net.minecraft.world.biome.Biome biome) {
        return biome instanceof LegacyBiome ? ((LegacyBiome) biome).decorator : new BiomeDecorator();
    }
    public static WorldGenAbstractTree getBiomeRandomTreeFeature(@Nullable net.minecraft.world.biome.Biome biome, java.util.Random rand) {
        return biome instanceof LegacyBiome ? ((LegacyBiome) biome).getRandomTreeFeature(rand) : new WorldGenTrees(false);
    }
    public static WorldGenerator getBiomeRandomWorldGenForGrass(@Nullable net.minecraft.world.biome.Biome biome, java.util.Random rand) {
        return biome instanceof LegacyBiome ? ((LegacyBiome) biome).getRandomWorldGenForGrass(rand) : new WorldGenBush(net.minecraft.block.Blocks.GRASS);
    }
    public static EnumFlowerType pickBiomeRandomFlower(@Nullable net.minecraft.world.biome.Biome biome, java.util.Random rand, BlockPos pos) {
        return biome instanceof LegacyBiome ? ((LegacyBiome) biome).pickRandomFlower(rand, pos) : EnumFlowerType.DANDELION;
    }
    public static int getBiomeSkyColorByTemp(@Nullable net.minecraft.world.biome.Biome biome, float temp) {
        return biome instanceof LegacyBiome ? ((LegacyBiome) biome).getSkyColorByTemp(temp) : (biome != null ? biome.getSkyColor() : 0x77ADFF);
    }
    public static boolean isBiomeHighHumidity(@Nullable net.minecraft.world.biome.Biome biome) {
        return biome instanceof LegacyBiome ? ((LegacyBiome) biome).isHighHumidity() : (biome != null && biome.getDownfall() > 0.85F);
    }
    public static float getBiomeSpawningChance(@Nullable net.minecraft.world.biome.Biome biome) {
        return biome instanceof LegacyBiome ? ((LegacyBiome) biome).getSpawningChance() : 0.1F;
    }
    public static Class<? extends net.minecraft.world.biome.Biome> getBiomeClass(@Nullable net.minecraft.world.biome.Biome biome) {
        return biome != null ? biome.getClass() : net.minecraft.world.biome.Biome.class;
    }

    public static void setDifficulty(@Nullable net.minecraft.world.storage.IWorldInfo info, @Nullable net.minecraft.world.Difficulty diff) {
        if (info instanceof DerivedWorldInfo) {
            ((DerivedWorldInfo) info).setDifficulty(diff);
        }
    }

    public static class DerivedWorldInfo implements net.minecraft.world.storage.IServerWorldInfo {
        @Nullable private final net.minecraft.world.storage.IWorldInfo delegate;
        @Nullable private final net.minecraft.world.storage.IServerWorldInfo serverDelegate;
        @Nullable private WorldType terrainType = WorldType.DEFAULT;
        private java.util.Map<String, net.minecraft.nbt.INBT> additionalProperties = new java.util.HashMap<>();
        private net.minecraft.world.Difficulty overrideDifficulty;
        public DerivedWorldInfo(@Nullable net.minecraft.world.storage.IWorldInfo delegate) {
            this.delegate = delegate;
            this.serverDelegate = delegate instanceof net.minecraft.world.storage.IServerWorldInfo ? (net.minecraft.world.storage.IServerWorldInfo) delegate : null;
        }
        public long getWorldTotalTime() { return getGameTime(); }
        public void setWorldTotalTime(long time) { setGameTime(time); }
        public long getWorldTime() { return getDayTime(); }
        public void setWorldTime(long time) { setDayTime(time); }
        public long getSeed() { return 0L; }
        public void setSpawn(BlockPos pos) { setSpawn(pos, 0.0F); }
        public boolean isMapFeaturesEnabled() { return true; }
        @Nullable public WorldType getTerrainType() { return terrainType; }
        public void setTerrainType(@Nullable WorldType type) { this.terrainType = type; }
        public void setAdditionalProperties(java.util.Map<String, net.minecraft.nbt.INBT> props) {
            this.additionalProperties = props != null ? new java.util.HashMap<>(props) : new java.util.HashMap<>();
        }
        @Nullable public net.minecraft.nbt.INBT getAdditionalProperty(String key) { return this.additionalProperties.get(key); }
        public void setDifficulty(net.minecraft.world.Difficulty diff) { this.overrideDifficulty = diff; }
        @Override public int getSpawnX() { return delegate != null ? delegate.getSpawnX() : 0; }
        @Override public int getSpawnY() { return delegate != null ? delegate.getSpawnY() : 64; }
        @Override public int getSpawnZ() { return delegate != null ? delegate.getSpawnZ() : 0; }
        @Override public float getSpawnAngle() { return delegate != null ? delegate.getSpawnAngle() : 0.0F; }
        @Override public long getGameTime() { return delegate != null ? delegate.getGameTime() : 0L; }
        @Override public long getDayTime() { return delegate != null ? delegate.getDayTime() : 0L; }
        @Override public String getWorldName() { return serverDelegate != null ? serverDelegate.getWorldName() : "world"; }
        @Override public boolean isThundering() { return delegate != null && delegate.isThundering(); }
        @Override public void setThundering(boolean thunderingIn) { if (serverDelegate != null) serverDelegate.setThundering(thunderingIn); }
        @Override public int getThunderTime() { return serverDelegate != null ? serverDelegate.getThunderTime() : 0; }
        @Override public void setThunderTime(int timeIn) { if (serverDelegate != null) serverDelegate.setThunderTime(timeIn); }
        @Override public boolean isRaining() { return delegate != null && delegate.isRaining(); }
        @Override public void setRaining(boolean isRaining) { if (delegate != null) delegate.setRaining(isRaining); }
        @Override public int getRainTime() { return serverDelegate != null ? serverDelegate.getRainTime() : 0; }
        @Override public void setRainTime(int timeIn) { if (serverDelegate != null) serverDelegate.setRainTime(timeIn); }
        @Override public int getClearWeatherTime() { return serverDelegate != null ? serverDelegate.getClearWeatherTime() : 0; }
        @Override public void setClearWeatherTime(int time) { if (serverDelegate != null) serverDelegate.setClearWeatherTime(time); }
        @Override public net.minecraft.world.GameType getGameType() { return serverDelegate != null ? serverDelegate.getGameType() : net.minecraft.world.GameType.SURVIVAL; }
        @Override public void setGameType(net.minecraft.world.GameType type) { if (serverDelegate != null) serverDelegate.setGameType(type); }
        @Override public void setSpawnX(int x) { if (serverDelegate != null) serverDelegate.setSpawnX(x); }
        @Override public void setSpawnY(int y) { if (serverDelegate != null) serverDelegate.setSpawnY(y); }
        @Override public void setSpawnZ(int z) { if (serverDelegate != null) serverDelegate.setSpawnZ(z); }
        @Override public void setSpawnAngle(float angle) { if (serverDelegate != null) serverDelegate.setSpawnAngle(angle); }
        @Override public void setGameTime(long time) { if (serverDelegate != null) serverDelegate.setGameTime(time); }
        @Override public void setDayTime(long time) { if (serverDelegate != null) serverDelegate.setDayTime(time); }
        @Override public void setSpawn(BlockPos spawnPoint, float angle) { if (serverDelegate != null) serverDelegate.setSpawn(spawnPoint, angle); }
        @Override public boolean isHardcore() { return delegate != null && delegate.isHardcore(); }
        @Override public boolean areCommandsAllowed() { return serverDelegate != null && serverDelegate.areCommandsAllowed(); }
        @Override public boolean isInitialized() { return serverDelegate == null || serverDelegate.isInitialized(); }
        @Override public void setInitialized(boolean initializedIn) { if (serverDelegate != null) serverDelegate.setInitialized(initializedIn); }
        @Override public net.minecraft.world.GameRules getGameRulesInstance() { return delegate != null ? delegate.getGameRulesInstance() : new net.minecraft.world.GameRules(); }
        @Override public net.minecraft.world.border.WorldBorder.Serializer getWorldBorderSerializer() { return serverDelegate != null ? serverDelegate.getWorldBorderSerializer() : net.minecraft.world.border.WorldBorder.DEFAULT_SERIALIZER; }
        @Override public void setWorldBorderSerializer(net.minecraft.world.border.WorldBorder.Serializer serializer) { if (serverDelegate != null) serverDelegate.setWorldBorderSerializer(serializer); }
        @Override public net.minecraft.world.Difficulty getDifficulty() { return overrideDifficulty != null ? overrideDifficulty : (delegate != null ? delegate.getDifficulty() : net.minecraft.world.Difficulty.NORMAL); }
        @Override public boolean isDifficultyLocked() { return delegate != null && delegate.isDifficultyLocked(); }
        @Override public net.minecraft.command.TimerCallbackManager<net.minecraft.server.MinecraftServer> getScheduledEvents() { return serverDelegate != null ? serverDelegate.getScheduledEvents() : null; }
        @Override public int getWanderingTraderSpawnDelay() { return serverDelegate != null ? serverDelegate.getWanderingTraderSpawnDelay() : 0; }
        @Override public void setWanderingTraderSpawnDelay(int delay) { if (serverDelegate != null) serverDelegate.setWanderingTraderSpawnDelay(delay); }
        @Override public int getWanderingTraderSpawnChance() { return serverDelegate != null ? serverDelegate.getWanderingTraderSpawnChance() : 0; }
        @Override public void setWanderingTraderSpawnChance(int chance) { if (serverDelegate != null) serverDelegate.setWanderingTraderSpawnChance(chance); }
        @Override public void setWanderingTraderID(java.util.UUID id) { if (serverDelegate != null) serverDelegate.setWanderingTraderID(id); }
    }

    public static MapStorage getMapStorage(@Nullable Object worldOrHandler) {
        if (worldOrHandler instanceof ServerWorld) {
            return new MapStorage(((ServerWorld) worldOrHandler).getSavedData());
        }
        return new MapStorage((net.minecraft.world.storage.DimensionSavedDataManager) null);
    }

    public static float setEntityWidth(@Nullable Entity entity, float width) {
        if (entity != null) setEntitySize(entity, width, entity.getHeight());
        return width;
    }

    public static float setEntityHeight(@Nullable Entity entity, float height) {
        if (entity != null) setEntitySize(entity, entity.getWidth(), height);
        return height;
    }

    public static float getCurrentMoonPhaseFactor(@Nullable net.minecraft.world.IDayTimeReader world) {
        return world != null ? world.getMoonFactor() : 1.0F;
    }

    public static boolean isFlammableWithin(@Nullable net.minecraft.world.IWorldReader world, @Nullable AxisAlignedBB bb) {
        if (world == null || bb == null) return false;
        int minX = (int) Math.floor(bb.minX);
        int maxX = (int) Math.ceil(bb.maxX);
        int minY = (int) Math.floor(bb.minY);
        int maxY = (int) Math.ceil(bb.maxY);
        int minZ = (int) Math.floor(bb.minZ);
        int maxZ = (int) Math.ceil(bb.maxZ);
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int x = minX; x < maxX; x++) {
            for (int y = minY; y < maxY; y++) {
                for (int z = minZ; z < maxZ; z++) {
                    pos.setPos(x, y, z);
                    net.minecraft.block.BlockState state = world.getBlockState(pos);
                    if (state.getMaterial() == net.minecraft.block.material.Material.LAVA ||
                        state.getMaterial() == net.minecraft.block.material.Material.FIRE) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static void renderBrokenItemStack(@Nullable Entity entity, @Nullable ItemStack stack) {
        if (entity == null || stack == null || stack.isEmpty()) return;
        entity.playSound(net.minecraft.util.SoundEvents.ENTITY_ITEM_BREAK, 0.8F, 0.8F + entity.world.rand.nextFloat() * 0.4F);
    }

    public static void transferPlayerToDimension(
        @Nullable net.minecraft.server.management.PlayerList playerList,
        @Nullable ServerPlayerEntity player,
        int dimensionId,
        @Nullable Object teleporter
    ) {
        if (player == null || player.getServer() == null) return;
        ServerWorld target = getServerWorld(player.getServer(), dimensionId);
        if (target == null) return;
        if (teleporter instanceof net.minecraftforge.common.util.ITeleporter) {
            player.changeDimension(target, (net.minecraftforge.common.util.ITeleporter) teleporter);
        } else {
            player.changeDimension(target);
        }
    }

    public static final LegacyRecipeRegistry RECIPES = new LegacyRecipeRegistry();

    public static List<ICraftingRecipe> allCraftingRecipes() {
        net.minecraft.server.MinecraftServer server = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            return server.getRecipeManager().getRecipesForType(IRecipeType.CRAFTING);
        }
        return Collections.emptyList();
    }

    public static final class LegacyRecipeRegistry implements Iterable<ICraftingRecipe> {
        public java.util.Collection<ICraftingRecipe> getValues() { return allCraftingRecipes(); }
        @Override public java.util.Iterator<ICraftingRecipe> iterator() { return allCraftingRecipes().iterator(); }
        @Nullable
        public ICraftingRecipe getValue(@Nullable ResourceLocation id) {
            if (id == null) return null;
            for (ICraftingRecipe r : allCraftingRecipes()) {
                if (id.equals(r.getId())) return r;
            }
            return null;
        }
        public boolean containsKey(@Nullable ResourceLocation id) { return getValue(id) != null; }
        public java.util.Set<java.util.Map.Entry<ResourceLocation, ICraftingRecipe>> getEntries() {
            java.util.Map<ResourceLocation, ICraftingRecipe> map = new java.util.LinkedHashMap<>();
            for (ICraftingRecipe r : allCraftingRecipes()) {
                if (r != null && r.getId() != null) map.put(r.getId(), r);
            }
            return map.entrySet();
        }
        @Nullable
        public ICraftingRecipe remove(@Nullable ResourceLocation id) { return null; }
    }

    public static int getTimeUntilPortal(@Nullable Entity entity) {
        return (entity != null && entity.hasPortalCooldown()) ? 1 : 0;
    }

    public static boolean biomeHasType(
        @Nullable net.minecraft.world.biome.Biome biome,
        @Nullable net.minecraftforge.common.BiomeDictionary.Type type
    ) {
        if (biome == null || type == null || biome.getRegistryName() == null) return false;
        return net.minecraftforge.common.BiomeDictionary.hasType(
            net.minecraft.util.RegistryKey.getOrCreateKey(net.minecraft.util.registry.Registry.BIOME_KEY, biome.getRegistryName()),
            type
        );
    }

    public static void addBiomeTypes(
        @Nullable net.minecraft.world.biome.Biome biome,
        net.minecraftforge.common.BiomeDictionary.Type... types
    ) {
        if (biome == null || types == null || types.length == 0 || biome.getRegistryName() == null) return;
        net.minecraftforge.common.BiomeDictionary.addTypes(
            net.minecraft.util.RegistryKey.getOrCreateKey(net.minecraft.util.registry.Registry.BIOME_KEY, biome.getRegistryName()),
            types
        );
    }

    public static void addBiomeTypes(
        @Nullable net.minecraft.util.RegistryKey<net.minecraft.world.biome.Biome> key,
        net.minecraftforge.common.BiomeDictionary.Type... types
    ) {
        if (key == null || types == null || types.length == 0) return;
        net.minecraftforge.common.BiomeDictionary.addTypes(key, types);
    }

    public static boolean onTravelToDimension(@Nullable Entity entity, int dimensionId) {
        return entity != null && net.minecraftforge.common.ForgeHooks.onTravelToDimension(entity, dimensionKey(dimensionId));
    }

    public static void increaseMaxTradeUses(@Nullable net.minecraft.item.MerchantOffer offer, int amount) {
        if (offer != null && amount > 0) {
            offer.resetUses();
        }
    }

    public static void displayVillagerTradeGui(
        @Nullable PlayerEntity player,
        @Nullable net.minecraft.entity.merchant.IMerchant merchant
    ) {
        if (player == null || merchant == null) return;
        net.minecraft.util.text.ITextComponent title = merchant instanceof Entity
            ? ((Entity) merchant).getDisplayName()
            : new net.minecraft.util.text.StringTextComponent("");
        merchant.openMerchantContainer(player, title, 1);
    }

    public static void displayGUIChest(
        @Nullable PlayerEntity player,
        @Nullable net.minecraft.inventory.IInventory inventory
    ) {
        if (player == null || inventory == null) return;
        net.minecraft.util.text.ITextComponent title = inventory instanceof net.minecraft.util.INameable
            ? ((net.minecraft.util.INameable) inventory).getDisplayName()
            : new net.minecraft.util.text.StringTextComponent("");
        player.openContainer(new net.minecraft.inventory.container.SimpleNamedContainerProvider(
            (id, inv, p) -> inventory.getSizeInventory() > 27
                ? net.minecraft.inventory.container.ChestContainer.createGeneric9X6(id, inv, inventory)
                : net.minecraft.inventory.container.ChestContainer.createGeneric9X3(id, inv, inventory),
            title
        ));
    }

    public static void transferEntityToWorld(
        @Nullable Object playerList,
        @Nullable Entity entity,
        int oldDim,
        @Nullable ServerWorld oldWorld,
        @Nullable ServerWorld newWorld,
        @Nullable Object teleporter
    ) {
        if (entity == null || newWorld == null) return;
        if (teleporter instanceof net.minecraftforge.common.util.ITeleporter) {
            entity.changeDimension(newWorld, (net.minecraftforge.common.util.ITeleporter) teleporter);
        } else {
            entity.changeDimension(newWorld);
        }
    }

    public static void setWorldTime(@Nullable World world, long time) {
        if (world instanceof ServerWorld) {
            ((ServerWorld) world).setDayTime(time);
        }
    }

    @Nullable
    public static Entity spawnCreature(
        @Nullable World world,
        @Nullable ResourceLocation entityId,
        double x,
        double y,
        double z
    ) {
        if (world == null || entityId == null || world.isRemote) return null;
        net.minecraft.entity.EntityType<?> type = net.minecraftforge.registries.ForgeRegistries.ENTITIES.getValue(entityId);
        if (type == null) return null;
        Entity entity = type.create(world);
        if (entity == null) return null;
        entity.setLocationAndAngles(x, y, z, net.minecraft.util.math.MathHelper.wrapDegrees(world.rand.nextFloat() * 360.0F), 0.0F);
        if (entity instanceof net.minecraft.entity.MobEntity) {
            net.minecraft.entity.MobEntity mob = (net.minecraft.entity.MobEntity) entity;
            mob.rotationYawHead = mob.rotationYaw;
            mob.renderYawOffset = mob.rotationYaw;
            if (world instanceof net.minecraft.world.IServerWorld) {
                mob.onInitialSpawn((net.minecraft.world.IServerWorld) world, world.getDifficultyForLocation(new BlockPos(x, y, z)), net.minecraft.entity.SpawnReason.SPAWN_EGG, null, null);
            }
            mob.playAmbientSound();
        }
        world.addEntity(entity);
        return entity;
    }

    public static boolean isInsideStructure(
        @Nullable Object provider,
        @Nullable World world,
        @Nullable String structureName,
        @Nullable BlockPos pos
    ) {
        if (!(world instanceof ServerWorld) || structureName == null || pos == null) return false;
        net.minecraft.world.gen.feature.structure.Structure<?> struct = net.minecraft.world.gen.feature.structure.Structure.NAME_STRUCTURE_BIMAP.get(structureName.toLowerCase(java.util.Locale.ROOT));
        if (struct == null) {
            for (Map.Entry<String, net.minecraft.world.gen.feature.structure.Structure<?>> entry : net.minecraft.world.gen.feature.structure.Structure.NAME_STRUCTURE_BIMAP.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(structureName)) {
                    struct = entry.getValue();
                    break;
                }
            }
        }
        return struct != null && ((ServerWorld) world).getStructureManager().getStructureStart(pos, true, struct).isValid();
    }

    public static void plantFlower(
        @Nullable net.minecraft.world.biome.Biome biome,
        @Nullable World world,
        @Nullable java.util.Random rand,
        @Nullable BlockPos pos
    ) {
        if (world == null || pos == null || !world.isAirBlock(pos)) return;
        net.minecraft.block.BlockState st = ((rand != null && rand.nextBoolean()) ? net.minecraft.block.Blocks.DANDELION : net.minecraft.block.Blocks.POPPY).getDefaultState();
        if (st.isValidPosition(world, pos)) {
            world.setBlockState(pos, st, 3);
        }
    }

    public static boolean canBlockStay(
        @Nullable net.minecraft.block.Block block,
        @Nullable World world,
        @Nullable BlockPos pos,
        @Nullable net.minecraft.block.BlockState state
    ) {
        if (world == null || pos == null) return false;
        net.minecraft.block.BlockState st = state != null ? state : (block != null ? block.getDefaultState() : null);
        return st != null && st.isValidPosition(world, pos);
    }

    public static boolean fallInstantly = false;

    @FunctionalInterface
    public interface ITemplateProcessor {
        @Nullable
        net.minecraft.world.gen.feature.template.Template.BlockInfo processBlock(
            World worldIn,
            BlockPos pos,
            net.minecraft.world.gen.feature.template.Template.BlockInfo blockInfoIn
        );
    }

    @Nullable
    public static net.minecraft.world.gen.feature.template.TemplateManager getStructureTemplateManager(@Nullable World world) {
        return world instanceof ServerWorld ? ((ServerWorld) world).getStructureTemplateManager() : null;
    }

    @Nullable
    public static net.minecraft.world.gen.feature.template.Template getTemplate(
        @Nullable net.minecraft.world.gen.feature.template.TemplateManager manager,
        @Nullable ResourceLocation id
    ) {
        return manager != null && id != null ? manager.getTemplateDefaulted(id) : null;
    }

    public static net.minecraft.world.gen.feature.template.PlacementSettings setReplacedBlock(
        @Nullable net.minecraft.world.gen.feature.template.PlacementSettings settings,
        @Nullable net.minecraft.block.Block block
    ) {
        net.minecraft.world.gen.feature.template.PlacementSettings ps = settings != null ? settings : new net.minecraft.world.gen.feature.template.PlacementSettings();
        if (block != null) {
            ps.addProcessor(new net.minecraft.world.gen.feature.template.BlockIgnoreStructureProcessor(Collections.singletonList(block)));
        }
        return ps;
    }

    public static void addBlocksToWorld(
        @Nullable net.minecraft.world.gen.feature.template.Template template,
        @Nullable World world,
        @Nullable BlockPos pos,
        @Nullable net.minecraft.world.gen.feature.template.PlacementSettings settings
    ) {
        addBlocksToWorld(template, world, pos, null, settings, 2);
    }

    public static void addBlocksToWorld(
        @Nullable net.minecraft.world.gen.feature.template.Template template,
        @Nullable World world,
        @Nullable BlockPos pos,
        @Nullable net.minecraft.world.gen.feature.template.PlacementSettings settings,
        int flags
    ) {
        addBlocksToWorld(template, world, pos, null, settings, flags);
    }

    public static void addBlocksToWorld(
        @Nullable net.minecraft.world.gen.feature.template.Template template,
        @Nullable World world,
        @Nullable BlockPos pos,
        @Nullable ITemplateProcessor processor,
        @Nullable net.minecraft.world.gen.feature.template.PlacementSettings settings,
        int flags
    ) {
        if (template == null || !(world instanceof net.minecraft.world.IServerWorld) || pos == null) return;
        net.minecraft.world.gen.feature.template.PlacementSettings ps = settings != null ? settings : new net.minecraft.world.gen.feature.template.PlacementSettings();
        if (processor != null) {
            final net.minecraft.world.gen.feature.template.PlacementSettings copy = ps.copy();
            final World worldRef = world;
            copy.addProcessor(new net.minecraft.world.gen.feature.template.StructureProcessor() {
                @Override
                protected net.minecraft.world.gen.feature.template.IStructureProcessorType<?> getType() {
                    return net.minecraft.world.gen.feature.template.IStructureProcessorType.NOP;
                }
                @Override
                public net.minecraft.world.gen.feature.template.Template.BlockInfo func_230386_a_(
                    net.minecraft.world.IWorldReader reader,
                    BlockPos pos1,
                    BlockPos pos2,
                    net.minecraft.world.gen.feature.template.Template.BlockInfo orig,
                    net.minecraft.world.gen.feature.template.Template.BlockInfo modified,
                    net.minecraft.world.gen.feature.template.PlacementSettings placeSettings
                ) {
                    return processor.processBlock(worldRef, modified.pos, modified);
                }
            });
            ps = copy;
        }
        template.func_237146_a_((net.minecraft.world.IServerWorld) world, pos, pos, ps, world.rand, flags);
    }

    public static Map<BlockPos, String> getDataBlocks(
        @Nullable net.minecraft.world.gen.feature.template.Template template,
        @Nullable BlockPos pos,
        @Nullable net.minecraft.world.gen.feature.template.PlacementSettings settings
    ) {
        if (template == null || pos == null) return Collections.emptyMap();
        net.minecraft.world.gen.feature.template.PlacementSettings ps = settings != null ? settings : new net.minecraft.world.gen.feature.template.PlacementSettings();
        Map<BlockPos, String> result = new java.util.HashMap<>();
        for (net.minecraft.world.gen.feature.template.Template.BlockInfo info : template.func_215381_a(pos, ps, net.minecraft.block.Blocks.STRUCTURE_BLOCK)) {
            if (info.nbt != null && "DATA".equals(info.nbt.getString("mode"))) {
                result.put(info.pos, info.nbt.getString("metadata"));
            }
        }
        return result;
    }

    @Nullable
    public static net.minecraft.world.biome.Biome getBiome(int id, @Nullable net.minecraft.world.biome.Biome fallback) {
        net.minecraft.world.biome.Biome b = getBiomeForId(id);
        return b != null ? b : fallback;
    }

    public static boolean isBiome(
        @Nullable net.minecraft.world.biome.Biome biome,
        @Nullable net.minecraft.util.RegistryKey<net.minecraft.world.biome.Biome> key
    ) {
        return biome != null && key != null && biome.getRegistryName() != null && biome.getRegistryName().equals(key.getLocation());
    }

    public static boolean isBiome(
        @Nullable net.minecraft.world.biome.Biome a,
        @Nullable net.minecraft.world.biome.Biome b
    ) {
        return a == b;
    }

    @Nullable
    public static net.minecraft.world.biome.Biome resolveBiome(@Nullable net.minecraft.util.RegistryKey<net.minecraft.world.biome.Biome> key) {
        return key != null ? net.minecraftforge.registries.ForgeRegistries.BIOMES.getValue(key.getLocation()) : null;
    }

    public static Set<net.minecraft.world.biome.Biome> getBiomesByType(@Nullable net.minecraftforge.common.BiomeDictionary.Type type) {
        if (type == null) return Collections.emptySet();
        Set<net.minecraft.world.biome.Biome> out = new java.util.LinkedHashSet<>();
        for (net.minecraft.util.RegistryKey<net.minecraft.world.biome.Biome> key : net.minecraftforge.common.BiomeDictionary.getBiomes(type)) {
            net.minecraft.world.biome.Biome b = resolveBiome(key);
            if (b != null) out.add(b);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public static void addSpawn(Class<? extends Entity> entityClass, int weightedProb, int min, int max, net.minecraft.entity.EntityClassification typeOfCreature, Object... biomes) {
        if (entityClass == null || typeOfCreature == null) return;
        Object rebuilderObj = null;
        synchronized (System.getProperties()) {
            Object rawSpawnMap = System.getProperties().get("modporter.1165.entitySpawnClassifications");
            java.util.Map<Object, Object> spawnClasses;
            if (rawSpawnMap instanceof java.util.Map) {
                spawnClasses = (java.util.Map<Object, Object>) rawSpawnMap;
            } else {
                spawnClasses = new java.util.concurrent.ConcurrentHashMap<>();
                System.getProperties().put("modporter.1165.entitySpawnClassifications", spawnClasses);
            }
            spawnClasses.put(entityClass, typeOfCreature);
            Object rawRebuilders = System.getProperties().get("modporter.1165.queuedEntityRebuildersByClass");
            if (rawRebuilders instanceof java.util.Map) {
                rebuilderObj = ((java.util.Map<Object, Object>) rawRebuilders).get(entityClass);
            }
        }
        if (rebuilderObj instanceof java.util.function.Consumer) {
            ((java.util.function.Consumer<net.minecraft.entity.EntityClassification>) rebuilderObj).accept(typeOfCreature);
        }
    }

    public static void removeSpawn(Class<? extends Entity> entityClass, net.minecraft.entity.EntityClassification typeOfCreature, Object... biomes) {}

    public static void setPlacementType(Class<? extends Entity> entityClass, net.minecraft.entity.EntitySpawnPlacementRegistry.PlacementType type) {}

    public static void addLootEntry(@Nullable net.minecraft.loot.LootPool pool, @Nullable net.minecraft.loot.LootEntry entry) {}

    public static float addDungeonMob(@Nullable ResourceLocation id, int rarity) {
        if (id == null) return 0.0F;
        net.minecraft.entity.EntityType<?> type = net.minecraftforge.registries.ForgeRegistries.ENTITIES.getValue(id);
        return type != null ? net.minecraftforge.common.DungeonHooks.addDungeonMob(type, rarity) : 0.0F;
    }

    public static float addDungeonMob(@Nullable net.minecraft.entity.EntityType<?> type, int rarity) {
        return type != null ? net.minecraftforge.common.DungeonHooks.addDungeonMob(type, rarity) : 0.0F;
    }

    public static ShapedPrimer parseShaped(Object... params) {
        ShapedPrimer primer = new ShapedPrimer();
        if (params == null || params.length == 0) return primer;
        int idx = 0;
        if (idx < params.length && params[idx] instanceof Boolean) {
            primer.mirrored = (Boolean) params[idx++];
        }
        java.util.List<String> rows = new ArrayList<>();
        if (idx < params.length && params[idx] instanceof String[]) {
            for (String s : (String[]) params[idx++]) {
                if (s != null) rows.add(s);
            }
        } else {
            while (idx < params.length && params[idx] instanceof String) {
                rows.add((String) params[idx++]);
            }
        }
        java.util.Map<Character, net.minecraft.item.crafting.Ingredient> map = new java.util.HashMap<>();
        while (idx + 1 < params.length) {
            Object k = params[idx++];
            Object v = params[idx++];
            if (k instanceof Character) {
                net.minecraft.item.crafting.Ingredient ing = net.minecraft.item.crafting.Ingredient.EMPTY;
                if (v instanceof net.minecraft.item.crafting.Ingredient) {
                    ing = (net.minecraft.item.crafting.Ingredient) v;
                } else if (v instanceof ItemStack) {
                    ing = net.minecraft.item.crafting.Ingredient.fromStacks((ItemStack) v);
                } else if (v instanceof net.minecraft.item.Item) {
                    ing = net.minecraft.item.crafting.Ingredient.fromItems((net.minecraft.item.Item) v);
                } else if (v instanceof net.minecraft.block.Block) {
                    ing = net.minecraft.item.crafting.Ingredient.fromItems((net.minecraft.block.Block) v);
                } else if (v instanceof String) {
                    ing = OreDictionary.getOres((String) v).isEmpty() ? net.minecraft.item.crafting.Ingredient.EMPTY : net.minecraft.item.crafting.Ingredient.fromStacks(OreDictionary.getOres((String) v).toArray(new ItemStack[0]));
                }
                map.put((Character) k, ing);
            }
        }
        primer.height = rows.size();
        primer.width = rows.isEmpty() ? 0 : rows.get(0).length();
        primer.input = net.minecraft.util.NonNullList.withSize(primer.width * primer.height, net.minecraft.item.crafting.Ingredient.EMPTY);
        for (int r = 0; r < primer.height; r++) {
            String row = rows.get(r);
            for (int c = 0; c < primer.width && c < row.length(); c++) {
                net.minecraft.item.crafting.Ingredient ing = map.get(row.charAt(c));
                if (ing != null) primer.input.set(r * primer.width + c, ing);
            }
        }
        return primer;
    }

    public static void addPotionMix(
        @Nullable final net.minecraft.potion.Potion input,
        @Nullable final net.minecraft.item.Item ingredient,
        @Nullable final net.minecraft.potion.Potion output
    ) {
        if (input == null || ingredient == null || output == null) return;
        net.minecraftforge.common.brewing.BrewingRecipeRegistry.addRecipe(new net.minecraftforge.common.brewing.IBrewingRecipe() {
            @Override public boolean isInput(ItemStack stack) {
                return !stack.isEmpty() && net.minecraft.potion.PotionUtils.getPotionFromItem(stack) == input;
            }
            @Override public boolean isIngredient(ItemStack stack) {
                return !stack.isEmpty() && stack.getItem() == ingredient;
            }
            @Override public ItemStack getOutput(ItemStack in, ItemStack ing) {
                if (!isInput(in) || !isIngredient(ing)) return ItemStack.EMPTY;
                return net.minecraft.potion.PotionUtils.addPotionToItemStack(in.copy(), output);
            }
        });
    }

    @Nullable
    public static int getDimensionTypeId(@Nullable net.minecraft.world.DimensionType dimType) {
        if (dimType == null) throw new IllegalArgumentException("Missing dimension type");
        ${if (dynamicDimensions) "Integer legacy = ModporterDimensions.typeId(dimType); if (legacy != null) return legacy;" else ""}
        ResourceLocation location = net.minecraft.util.registry.DynamicRegistries.func_239770_b_()
            .func_230520_a_().getKey(dimType);
        if (net.minecraft.world.DimensionType.OVERWORLD_ID.equals(location)) return 0;
        if (net.minecraft.world.DimensionType.THE_NETHER_ID.equals(location)) return -1;
        if (net.minecraft.world.DimensionType.THE_END_ID.equals(location)) return 1;
        throw new UnsupportedOperationException("No legacy ID for dimension type " + location);
    }

    @Nullable
    public static BlockPos getBedLocation(@Nullable PlayerEntity player, int dimension) {
        if (player == null) return null;
        return player.getBedPosition().orElse(null);
    }

    @Nullable
    public static Entity changeDimension(@Nullable Entity entity, int dimension, @Nullable Object teleporter) {
        if (entity == null || entity.world.isRemote) return entity;
        net.minecraft.server.MinecraftServer srv = entity.getServer();
        if (srv == null) return entity;
        ServerWorld target = getServerWorld(srv, dimension);
        if (target == null) return entity;
        if (teleporter instanceof net.minecraftforge.common.util.ITeleporter) {
            return entity.changeDimension(target, (net.minecraftforge.common.util.ITeleporter) teleporter);
        }
        return entity.changeDimension(target);
    }

    @Nullable
    public static net.minecraft.world.biome.Biome getChunkBiome(@Nullable net.minecraft.world.chunk.Chunk chunk, @Nullable BlockPos pos, @Nullable BiomeProvider provider) {
        if (chunk != null && pos != null && chunk.getWorld() != null) {
            return chunk.getWorld().getBiome(pos);
        }
        return null;
    }

    public static net.minecraft.block.BlockState getGroundAboveSeaLevel(@Nullable World world, @Nullable BlockPos pos) {
        if (world == null || pos == null) return net.minecraft.block.Blocks.AIR.getDefaultState();
        BlockPos cur = new BlockPos(pos.getX(), Math.max(0, world.getSeaLevel() - 1), pos.getZ());
        while (!world.isAirBlock(cur.up()) && cur.getY() < world.getHeight() - 1) {
            cur = cur.up();
        }
        return world.getBlockState(cur);
    }

    public static int getSpawnDimension(@Nullable PlayerEntity player) {
        if (player instanceof ServerPlayerEntity) {
            return dimensionId(((ServerPlayerEntity) player).func_241141_L_());
        }
        return 0;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    public static <T extends net.minecraft.entity.AgeableEntity> T createChild(
        @Nullable T parent,
        @Nullable net.minecraft.entity.AgeableEntity mate
    ) {
        if (parent != null && parent.world instanceof ServerWorld) {
            return (T) parent.createChild((ServerWorld) parent.world, mate);
        }
        return null;
    }

    @Nullable
    public static net.minecraft.entity.MobEntity createSpawnListEntity(
        @Nullable net.minecraft.world.biome.MobSpawnInfo.Spawners entry,
        @Nullable World world
    ) {
        if (entry == null || world == null || entry.type == null) return null;
        Entity e = entry.type.create(world);
        return e instanceof net.minecraft.entity.MobEntity ? (net.minecraft.entity.MobEntity) e : null;
    }

    public static byte[] getBiomeArray(@Nullable net.minecraft.world.chunk.Chunk chunk) {
        return new byte[256];
    }

    public static void genTerrainBlocks(
        @Nullable net.minecraft.world.biome.Biome biome,
        @Nullable World world,
        @Nullable java.util.Random rand,
        @Nullable net.minecraft.world.chunk.ChunkPrimer primer,
        int x,
        int z,
        double noiseVal
    ) {
        if (biome instanceof LegacyBiome && world != null && rand != null && primer != null) {
            ((LegacyBiome) biome).genTerrainBlocks(world, rand, primer, x, z, noiseVal);
        }
    }

    public static void decorateBiome(
        @Nullable net.minecraft.world.biome.Biome biome,
        @Nullable World world,
        @Nullable java.util.Random rand,
        @Nullable BlockPos pos
    ) {
        if (biome instanceof LegacyBiome && world != null && rand != null && pos != null) {
            ((LegacyBiome) biome).decorate(world, rand, pos);
        }
    }

    public static double[] perlinGetRegion(
        @Nullable net.minecraft.world.gen.PerlinNoiseGenerator noise,
        @Nullable double[] out,
        double xOffset,
        double zOffset,
        int xSize,
        int zSize,
        double xScale,
        double zScale,
        double exponent
    ) {
        double[] arr = (out != null && out.length >= xSize * zSize) ? out : new double[Math.max(0, xSize * zSize)];
        if (noise != null) {
            for (int x = 0; x < xSize; x++) {
                for (int z = 0; z < zSize; z++) {
                    arr[x + z * xSize] = noise.noiseAt((xOffset + x) * xScale, (zOffset + z) * zScale, true);
                }
            }
        }
        return arr;
    }

    public static boolean noopOnChunkPopulate(Object... args) {
        return true;
    }

    @Nullable
    public static BlockPos getNearestStructurePos(
        @Nullable Object provider,
        @Nullable World world,
        @Nullable String name,
        @Nullable BlockPos pos,
        boolean findUnexplored
    ) {
        if (!(world instanceof ServerWorld) || name == null || pos == null) return null;
        net.minecraft.world.gen.feature.structure.Structure<?> struct = net.minecraft.world.gen.feature.structure.Structure.NAME_STRUCTURE_BIMAP.get(name.toLowerCase(java.util.Locale.ROOT));
        if (struct == null) {
            for (Map.Entry<String, net.minecraft.world.gen.feature.structure.Structure<?>> entry : net.minecraft.world.gen.feature.structure.Structure.NAME_STRUCTURE_BIMAP.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    struct = entry.getValue();
                    break;
                }
            }
        }
        return struct != null ? ((ServerWorld) world).getStructureLocation(struct, pos, 100, findUnexplored) : null;
    }

    public static int parseInt(@Nullable String value, int defaultVal) {
        if (value == null) return defaultVal;
        try { return Integer.parseInt(value.trim()); } catch (NumberFormatException ignored) { return defaultVal; }
    }

    public static int parseInt(@Nullable String value, int defaultVal, int minVal) {
        return Math.max(minVal, parseInt(value, defaultVal));
    }

    public static double parseDouble(@Nullable String value, double defaultVal) {
        if (value == null) return defaultVal;
        try { return Double.parseDouble(value.trim()); } catch (NumberFormatException ignored) { return defaultVal; }
    }

    public static double parseDouble(@Nullable String value, double defaultVal, double minVal) {
        return Math.max(minVal, parseDouble(value, defaultVal));
    }

    public static int wrapDegrees(int value) {
        int i = value % 360;
        if (i >= 180) i -= 360;
        if (i < -180) i += 360;
        return i;
    }

    public static float wrapDegrees(float value) {
        return net.minecraft.util.math.MathHelper.wrapDegrees(value);
    }

    public static double wrapDegrees(double value) {
        return net.minecraft.util.math.MathHelper.wrapDegrees(value);
    }

    public static int fastFloor(double value) {
        return (int) (value + 1024.0D) - 1024;
    }

    public static int clamp(int num, int min, int max) {
        return num < min ? min : (num > max ? max : num);
    }

    public static long clamp(long num, long min, long max) {
        return num < min ? min : (num > max ? max : num);
    }

    public static float clamp(float num, float min, float max) {
        return num < min ? min : (num > max ? max : num);
    }

    public static double clamp(double num, double min, double max) {
        return num < min ? min : (num > max ? max : num);
    }

    public static boolean epsilonEquals(float a, float b) {
        return Math.abs(b - a) < 1.0E-5F;
    }

    public static boolean epsilonEquals(double a, double b) {
        return Math.abs(b - a) < (double) 1.0E-5F;
    }

    public static float positiveModulo(float numerator, float denominator) {
        return (numerator % denominator + denominator) % denominator;
    }

    public static double positiveModulo(double numerator, double denominator) {
        return (numerator % denominator + denominator) % denominator;
    }

    public static int rgb(float r, float g, float b) {
        return rgb(net.minecraft.util.math.MathHelper.floor(r * 255.0F), net.minecraft.util.math.MathHelper.floor(g * 255.0F), net.minecraft.util.math.MathHelper.floor(b * 255.0F));
    }

    public static int rgb(int r, int g, int b) {
        int c = (r << 8) + g;
        return (c << 8) + b;
    }

    public static net.minecraft.block.BlockState stainedGlassState(@Nullable net.minecraft.item.DyeColor color) {
        if (color == null) return net.minecraft.block.Blocks.GLASS.getDefaultState();
        switch (color) {
            case WHITE: return net.minecraft.block.Blocks.WHITE_STAINED_GLASS.getDefaultState();
            case ORANGE: return net.minecraft.block.Blocks.ORANGE_STAINED_GLASS.getDefaultState();
            case MAGENTA: return net.minecraft.block.Blocks.MAGENTA_STAINED_GLASS.getDefaultState();
            case LIGHT_BLUE: return net.minecraft.block.Blocks.LIGHT_BLUE_STAINED_GLASS.getDefaultState();
            case YELLOW: return net.minecraft.block.Blocks.YELLOW_STAINED_GLASS.getDefaultState();
            case LIME: return net.minecraft.block.Blocks.LIME_STAINED_GLASS.getDefaultState();
            case PINK: return net.minecraft.block.Blocks.PINK_STAINED_GLASS.getDefaultState();
            case GRAY: return net.minecraft.block.Blocks.GRAY_STAINED_GLASS.getDefaultState();
            case LIGHT_GRAY: return net.minecraft.block.Blocks.LIGHT_GRAY_STAINED_GLASS.getDefaultState();
            case CYAN: return net.minecraft.block.Blocks.CYAN_STAINED_GLASS.getDefaultState();
            case PURPLE: return net.minecraft.block.Blocks.PURPLE_STAINED_GLASS.getDefaultState();
            case BLUE: return net.minecraft.block.Blocks.BLUE_STAINED_GLASS.getDefaultState();
            case BROWN: return net.minecraft.block.Blocks.BROWN_STAINED_GLASS.getDefaultState();
            case GREEN: return net.minecraft.block.Blocks.GREEN_STAINED_GLASS.getDefaultState();
            case RED: return net.minecraft.block.Blocks.RED_STAINED_GLASS.getDefaultState();
            case BLACK: return net.minecraft.block.Blocks.BLACK_STAINED_GLASS.getDefaultState();
            default: return net.minecraft.block.Blocks.GLASS.getDefaultState();
        }
    }

    public static ServerWorld[] getServerWorlds(@javax.annotation.Nullable net.minecraft.server.MinecraftServer server) {
        if (server == null) return new ServerWorld[0];
        java.util.List<ServerWorld> list = new java.util.ArrayList<>();
        for (ServerWorld sw : server.getWorlds()) {
            list.add(sw);
        }
        return list.toArray(new ServerWorld[0]);
    }

    public static net.minecraft.util.Direction rotateAround(
        @javax.annotation.Nullable net.minecraft.util.Direction dir,
        @javax.annotation.Nullable net.minecraft.util.Direction.Axis axis
    ) {
        if (dir == null || axis == null) return dir;
        if (dir.getAxis() == axis) return dir;
        switch (axis) {
            case X:
                switch (dir) {
                    case NORTH: return net.minecraft.util.Direction.DOWN;
                    case SOUTH: return net.minecraft.util.Direction.UP;
                    case UP: return net.minecraft.util.Direction.NORTH;
                    case DOWN: return net.minecraft.util.Direction.SOUTH;
                    default: return dir;
                }
            case Y:
                return dir.rotateY();
            case Z:
                switch (dir) {
                    case EAST: return net.minecraft.util.Direction.DOWN;
                    case WEST: return net.minecraft.util.Direction.UP;
                    case UP: return net.minecraft.util.Direction.EAST;
                    case DOWN: return net.minecraft.util.Direction.WEST;
                    default: return dir;
                }
            default:
                return dir;
        }
    }

    public static final class FMLLog {
        private FMLLog() {}
        public static final org.apache.logging.log4j.Logger log = org.apache.logging.log4j.LogManager.getLogger("FML");
        public static org.apache.logging.log4j.Logger getLogger() { return log; }
        public static void bigWarning(String format, Object... data) { log.warn(format, data); }
        public static void info(String format, Object... data) { log.info(format, data); }
        public static void warn(String format, Object... data) { log.warn(format, data); }
        public static void warning(String format, Object... data) { log.warn(format, data); }
        public static void error(String format, Object... data) { log.error(format, data); }
        public static void severe(String format, Object... data) { log.fatal(format, data); }
        public static void debug(String format, Object... data) { log.debug(format, data); }
        public static void fine(String format, Object... data) { log.debug(format, data); }
        public static void log(org.apache.logging.log4j.Level level, String format, Object... data) { log.log(level, format, data); }
    }

    public static final class ForgeChunkManager {
        private ForgeChunkManager() {}

        public enum Type { NORMAL, ENTITY }

        public interface LoadingCallback {
            void ticketsLoaded(java.util.List<Ticket> tickets, World world);
        }

        public interface OrderedLoadingCallback extends LoadingCallback {
            java.util.List<Ticket> ticketsLoaded(java.util.List<Ticket> tickets, World world, int maxTicketCount);
        }

        public interface PlayerOrderedLoadingCallback extends LoadingCallback {
            com.google.common.collect.ListMultimap<String, Ticket> playerTicketsLoaded(com.google.common.collect.ListMultimap<String, Ticket> tickets, World world);
        }

        public static final class Ticket {
            public final World world;
            private final String modId;
            private final Type type;
            private final net.minecraft.nbt.CompoundNBT modData = new net.minecraft.nbt.CompoundNBT();
            private final java.util.Set<net.minecraft.util.math.ChunkPos> chunks = new java.util.LinkedHashSet<>();
            private int maxDepth = 25;
            @Nullable private Entity entity;

            public Ticket(String modId, Type type, World world) {
                this.modId = modId;
                this.type = type;
                this.world = world;
            }

            public net.minecraft.nbt.CompoundNBT getModData() { return modData; }
            public com.google.common.collect.ImmutableSet<net.minecraft.util.math.ChunkPos> getChunkList() {
                return com.google.common.collect.ImmutableSet.copyOf(chunks);
            }
            public int getMaxChunkListDepth() { return maxDepth; }
            public void setChunkListDepth(int depth) { this.maxDepth = Math.max(0, depth); }
            public void bindEntity(@Nullable Entity entity) { this.entity = entity; }
            @Nullable public Entity getEntity() { return entity; }
            public String getModId() { return modId; }
            public Type getType() { return type; }
        }

        public static void setForcedChunkLoadingCallback(@Nullable Object mod, @Nullable LoadingCallback callback) {}
        public static int ticketCountAvailableFor(@Nullable Object mod, @Nullable World world) { return 256; }
        @Nullable
        public static Ticket requestTicket(@Nullable Object mod, @Nullable World world, Type type) {
            if (world == null) return null;
            return new Ticket(String.valueOf(mod), type, world);
        }
        @Nullable
        public static Ticket requestPlayerTicket(@Nullable Object mod, String player, @Nullable World world, Type type) {
            return requestTicket(mod, world, type);
        }
        public static void releaseTicket(@Nullable Ticket ticket) {
            if (ticket == null) return;
            for (net.minecraft.util.math.ChunkPos cp : ticket.getChunkList()) {
                unforceChunk(ticket, cp);
            }
        }
        public static void forceChunk(@Nullable Ticket ticket, @Nullable net.minecraft.util.math.ChunkPos chunk) {
            if (ticket == null || chunk == null) return;
            ticket.chunks.add(chunk);
            if (ticket.world instanceof ServerWorld) {
                ((ServerWorld) ticket.world).forceChunk(chunk.x, chunk.z, true);
            }
        }
        public static void unforceChunk(@Nullable Ticket ticket, @Nullable net.minecraft.util.math.ChunkPos chunk) {
            if (ticket == null || chunk == null) return;
            ticket.chunks.remove(chunk);
            if (ticket.world instanceof ServerWorld) {
                ((ServerWorld) ticket.world).forceChunk(chunk.x, chunk.z, false);
            }
        }
        public static void reorderChunk(@Nullable Ticket ticket, @Nullable net.minecraft.util.math.ChunkPos chunk) {}
        public static com.google.common.collect.ImmutableSetMultimap<net.minecraft.util.math.ChunkPos, Ticket> getPersistentChunksFor(@Nullable World world) {
            return com.google.common.collect.ImmutableSetMultimap.of();
        }
        @Nullable
        public static Object getConfigFor(@Nullable Object mod) { return null; }
    }

    public static net.minecraft.util.text.IFormattableTextComponent appendSibling(
        @Nullable net.minecraft.util.text.ITextComponent base,
        @Nullable net.minecraft.util.text.ITextComponent sibling
    ) {
        net.minecraft.util.text.IFormattableTextComponent head = base instanceof net.minecraft.util.text.IFormattableTextComponent
            ? (net.minecraft.util.text.IFormattableTextComponent) base
            : (base != null ? base.copyRaw() : new net.minecraft.util.text.StringTextComponent(""));
        if (sibling != null) head.appendSibling(sibling);
        return head;
    }

    @Nullable
    public static net.minecraft.util.text.ITextComponent setStyle(
        @Nullable net.minecraft.util.text.ITextComponent comp,
        @Nullable net.minecraft.util.text.Style style
    ) {
        if (comp instanceof net.minecraft.util.text.IFormattableTextComponent && style != null) {
            ((net.minecraft.util.text.IFormattableTextComponent) comp).setStyle(style);
        }
        return comp;
    }

    public static void setSeaLevel(@Nullable World world, int seaLevel) {}

    @Nullable
    public static net.minecraft.world.DimensionType dimensionTypeForKey(
        @Nullable net.minecraft.util.RegistryKey<net.minecraft.world.DimensionType> key
    ) {
        return net.minecraft.util.registry.DynamicRegistries.func_239770_b_()
            .func_230520_a_()
            .getValueForKey(java.util.Objects.requireNonNull(key, "Missing dimension type key"));
    }

    public static java.util.List<String> asStringTooltipList(@Nullable final java.util.List<net.minecraft.util.text.ITextComponent> backing) {
        if (backing == null) return new java.util.ArrayList<>();
        return new java.util.AbstractList<String>() {
            @Override public String get(int index) {
                net.minecraft.util.text.ITextComponent c = backing.get(index);
                return c != null ? c.getString() : "";
            }
            @Override public int size() { return backing.size(); }
            @Override public void add(int index, String element) {
                backing.add(index, new net.minecraft.util.text.StringTextComponent(element != null ? element : ""));
            }
            @Override public String set(int index, String element) {
                net.minecraft.util.text.ITextComponent prev = backing.set(index, new net.minecraft.util.text.StringTextComponent(element != null ? element : ""));
                return prev != null ? prev.getString() : "";
            }
            @Override public String remove(int index) {
                net.minecraft.util.text.ITextComponent prev = backing.remove(index);
                return prev != null ? prev.getString() : "";
            }
        };
    }

    @Nullable
    public static ResourceLocation getRecipeRegistryName(@Nullable IRecipe<?> recipe) {
        if (recipe == null) return null;
        return recipe instanceof net.minecraftforge.registries.IForgeRegistryEntry<?>
            ? ((net.minecraftforge.registries.IForgeRegistryEntry<?>) recipe).getRegistryName()
            : recipe.getId();
    }

    public static <T extends IRecipe<?>> T setRecipeRegistryName(@Nullable T recipe, @Nullable ResourceLocation id) {
        if (recipe instanceof LegacyRecipeBase && id != null) {
            ((LegacyRecipeBase) recipe).setRegistryName(id);
        } else if (recipe instanceof net.minecraftforge.registries.IForgeRegistryEntry<?> && id != null) {
            ((net.minecraftforge.registries.IForgeRegistryEntry<?>) recipe).setRegistryName(id);
        }
        return recipe;
    }

    public static List<ItemStack> getBlockDrops(
        @Nullable net.minecraft.block.Block block,
        @Nullable World world,
        @Nullable BlockPos pos,
        @Nullable net.minecraft.block.BlockState state,
        int fortune
    ) {
        if (world instanceof ServerWorld && pos != null && state != null) {
            return net.minecraft.block.Block.getDrops(state, (ServerWorld) world, pos, world.getTileEntity(pos));
        }
        return Collections.emptyList();
    }

    public static void collectBlockDrops(
        @Nullable List<ItemStack> out,
        @Nullable net.minecraft.block.Block block,
        @Nullable World world,
        @Nullable BlockPos pos,
        @Nullable net.minecraft.block.BlockState state,
        int fortune
    ) {
        if (out == null) return;
        out.addAll(getBlockDrops(block, world, pos, state, fortune));
    }

    public static boolean isReplaceableOreGen(
        @Nullable net.minecraft.block.Block block,
        @Nullable net.minecraft.block.BlockState state,
        @Nullable net.minecraft.world.IBlockReader world,
        @Nullable BlockPos pos,
        @Nullable java.util.function.Predicate<net.minecraft.block.BlockState> predicate
    ) {
        if (state == null) return false;
        return predicate == null ? state.isAir() : predicate.test(state);
    }

    public static boolean isNbtEmpty(@Nullable net.minecraft.nbt.INBT nbt) {
        if (nbt == null) return true;
        if (nbt instanceof net.minecraft.nbt.CompoundNBT) return ((net.minecraft.nbt.CompoundNBT) nbt).isEmpty();
        if (nbt instanceof net.minecraft.nbt.CollectionNBT<?>) return ((net.minecraft.nbt.CollectionNBT<?>) nbt).isEmpty();
        return false;
    }

    public enum BiomeTempCategory { OCEAN, COLD, MEDIUM, WARM }

    public static BiomeTempCategory getBiomeTempCategory(@Nullable net.minecraft.world.biome.Biome biome) {
        if (biome == null) return BiomeTempCategory.MEDIUM;
        if (biome.getCategory() == net.minecraft.world.biome.Biome.Category.OCEAN) return BiomeTempCategory.OCEAN;
        float t = biome.getTemperature();
        if (t < 0.2F) return BiomeTempCategory.COLD;
        if (t >= 1.0F) return BiomeTempCategory.WARM;
        return BiomeTempCategory.MEDIUM;
    }

    public static int getThunderTime(@Nullable net.minecraft.world.storage.IWorldInfo info) {
        return info instanceof net.minecraft.world.storage.IServerWorldInfo ? ((net.minecraft.world.storage.IServerWorldInfo) info).getThunderTime() : 0;
    }

    public static int getRainTime(@Nullable net.minecraft.world.storage.IWorldInfo info) {
        return info instanceof net.minecraft.world.storage.IServerWorldInfo ? ((net.minecraft.world.storage.IServerWorldInfo) info).getRainTime() : 0;
    }

    public static int getCleanWeatherTime(@Nullable net.minecraft.world.storage.IWorldInfo info) {
        return info instanceof net.minecraft.world.storage.IServerWorldInfo ? ((net.minecraft.world.storage.IServerWorldInfo) info).getClearWeatherTime() : 0;
    }

    @Nullable
    public static net.minecraft.tileentity.ChestTileEntity getAdjacentChest(@Nullable net.minecraft.tileentity.ChestTileEntity chest, @Nullable Direction side) {
        if (chest == null || side == null || chest.getWorld() == null) return null;
        net.minecraft.block.BlockState state = chest.getBlockState();
        if (!(state.getBlock() instanceof net.minecraft.block.ChestBlock)) return null;
        net.minecraft.state.properties.ChestType type = state.hasProperty(net.minecraft.block.ChestBlock.TYPE)
            ? state.get(net.minecraft.block.ChestBlock.TYPE)
            : net.minecraft.state.properties.ChestType.SINGLE;
        if (type == net.minecraft.state.properties.ChestType.SINGLE) return null;
        if (net.minecraft.block.ChestBlock.getDirectionToAttached(state) != side) return null;
        net.minecraft.tileentity.TileEntity te = chest.getWorld().getTileEntity(chest.getPos().offset(side));
        return te instanceof net.minecraft.tileentity.ChestTileEntity ? (net.minecraft.tileentity.ChestTileEntity) te : null;
    }

    @Nullable
    public static String getHarvestToolName(@Nullable net.minecraft.block.Block block, @Nullable net.minecraft.block.BlockState state) {
        if (block == null || state == null) return null;
        net.minecraftforge.common.ToolType tool = block.getHarvestTool(state);
        return tool != null ? tool.getName() : null;
    }

    public static String getToolMaterialName(@Nullable net.minecraft.item.Item item) {
        if (item instanceof net.minecraft.item.TieredItem) {
            net.minecraft.item.IItemTier tier = ((net.minecraft.item.TieredItem) item).getTier();
            if (tier instanceof Enum<?>) return ((Enum<?>) tier).name();
            return String.valueOf(tier);
        }
        return "CUSTOM";
    }

    @Nullable
    public static ResourceLocation getSpawnEggEntityId(@Nullable ItemStack stack) {
        if (stack != null && stack.getItem() instanceof net.minecraft.item.SpawnEggItem) {
            net.minecraft.entity.EntityType<?> type = ((net.minecraft.item.SpawnEggItem) stack.getItem()).getType(stack.getTag());
            return type != null ? type.getRegistryName() : null;
        }
        return null;
    }

    @Nullable
    public static net.minecraft.world.chunk.Chunk getWatchedChunk(@Nullable net.minecraftforge.event.world.ChunkWatchEvent evt) {
        if (evt == null || evt.getWorld() == null || evt.getPos() == null) return null;
        return evt.getWorld().getChunk(evt.getPos().x, evt.getPos().z);
    }

    @SuppressWarnings("unchecked")
    public static <T> T castCapability(@Nullable Object cap, @Nullable Object val) {
        return (T) val;
    }

    @Nullable
    public static net.minecraft.potion.Effect getEffectByLocation(@Nullable Object id) {
        if (id == null) return null;
        ResourceLocation rl = id instanceof ResourceLocation ? (ResourceLocation) id : ResourceLocation.tryCreate(String.valueOf(id));
        return rl != null ? net.minecraftforge.registries.ForgeRegistries.POTIONS.getValue(rl) : null;
    }

    public static int getGrassColor(@Nullable net.minecraft.world.IBlockReader reader, @Nullable BlockPos pos) {
        if (pos == null) return net.minecraft.world.GrassColors.get(0.5D, 1.0D);
        if (reader instanceof net.minecraft.world.IBlockDisplayReader) {
            return net.minecraft.world.biome.BiomeColors.getGrassColor((net.minecraft.world.IBlockDisplayReader) reader, pos);
        }
        return net.minecraft.world.GrassColors.get(0.5D, 1.0D);
    }

    public static void registerVillagerProfession(@Nullable Object profession) {
        if (profession instanceof net.minecraft.entity.merchant.villager.VillagerProfession) {
            net.minecraftforge.registries.ForgeRegistries.PROFESSIONS.register((net.minecraft.entity.merchant.villager.VillagerProfession) profession);
        }
    }

    public static java.util.List<net.minecraft.util.text.ITextComponent> toTextComponentList(@Nullable java.util.List<String> lines) {
        java.util.List<net.minecraft.util.text.ITextComponent> out = new java.util.ArrayList<>();
        if (lines != null) {
            for (String line : lines) {
                out.add(new net.minecraft.util.text.StringTextComponent(line != null ? line : ""));
            }
        }
        return out;
    }

    public static net.minecraftforge.event.entity.player.ItemTooltipEvent onItemTooltip(
        ItemStack stack,
        @Nullable PlayerEntity player,
        @Nullable java.util.List<String> toolTip,
        net.minecraft.client.util.ITooltipFlag flags
    ) {
        java.util.List<net.minecraft.util.text.ITextComponent> comps = toTextComponentList(toolTip);
        net.minecraftforge.event.entity.player.ItemTooltipEvent event =
            net.minecraftforge.event.ForgeEventFactory.onItemTooltip(stack, player, comps, flags);
        if (toolTip != null) {
            toolTip.clear();
            for (net.minecraft.util.text.ITextComponent c : comps) {
                toolTip.add(c != null ? c.getString() : "");
            }
        }
        return event;
    }

    public static net.minecraftforge.event.entity.player.ItemTooltipEvent createItemTooltipEvent(
        ItemStack stack,
        @Nullable PlayerEntity player,
        @Nullable java.util.List<String> toolTip,
        net.minecraft.client.util.ITooltipFlag flags
    ) {
        return new net.minecraftforge.event.entity.player.ItemTooltipEvent(stack, player, toTextComponentList(toolTip), flags);
    }

    public static ISaveHandler getSaveHandler(@Nullable World world) {
        final java.io.File dir = getWorldDirectory(world);
        return new ISaveHandler() {
            @Override @Nullable public net.minecraft.world.storage.IWorldInfo loadWorldInfo() {
                return world != null ? world.getWorldInfo() : null;
            }
            @Override public void checkSessionLock() throws MinecraftException {}
            @Override @Nullable public IChunkLoader getChunkLoader(@Nullable WorldProvider provider) { return null; }
            @Override public void saveWorldInfoWithPlayer(net.minecraft.world.storage.IWorldInfo info, net.minecraft.nbt.CompoundNBT tag) {}
            @Override public void saveWorldInfo(net.minecraft.world.storage.IWorldInfo info) {}
            @Override @Nullable public IPlayerFileData getPlayerNBTManager() { return null; }
            @Override public void flush() {}
            @Override @Nullable public java.io.File getWorldDirectory() { return dir; }
            @Override @Nullable public java.io.File getMapFileFromName(String mapName) {
                return dir != null && mapName != null ? new java.io.File(new java.io.File(dir, "data"), mapName + ".dat") : null;
            }
            @Override @Nullable public net.minecraft.world.gen.feature.template.TemplateManager getStructureTemplateManager() {
                return ModporterLegacyWorldCompat.getStructureTemplateManager(world);
            }
        };
    }

    public static int getFoliageColor(@Nullable net.minecraft.world.IBlockReader reader, @Nullable BlockPos pos) {
        if (pos == null) return net.minecraft.world.FoliageColors.getDefault();
        if (reader instanceof net.minecraft.world.IBlockDisplayReader) {
            return net.minecraft.world.biome.BiomeColors.getFoliageColor((net.minecraft.world.IBlockDisplayReader) reader, pos);
        }
        return net.minecraft.world.FoliageColors.getDefault();
    }

    public static int getWaterColor(@Nullable net.minecraft.world.IBlockReader reader, @Nullable BlockPos pos) {
        if (pos != null && reader instanceof net.minecraft.world.IBlockDisplayReader) {
            return net.minecraft.world.biome.BiomeColors.getWaterColor((net.minecraft.world.IBlockDisplayReader) reader, pos);
        }
        return 0x3F76E4;
    }

    public static boolean isProfilingEnabled(@Nullable net.minecraft.profiler.IProfiler profiler) {
        ${if (includeProfilerHelpers) "return profiler instanceof net.minecraft.profiler.Profiler && ((net.minecraft.profiler.Profiler) profiler).tickStarted;" else "return false;"}
    }

    public static String getProfilerSectionName(@Nullable net.minecraft.profiler.IProfiler profiler) {
        ${if (includeProfilerHelpers) "return profiler instanceof net.minecraft.profiler.Profiler && ((net.minecraft.profiler.Profiler) profiler).currentSectionName != null ? ((net.minecraft.profiler.Profiler) profiler).currentSectionName : \"\";" else "return \"\";"}
    }

    public interface ILootContainer {
        @Nullable
        default ResourceLocation getLootTable() { return null; }
    }

    public interface LegacyLootCondition extends net.minecraft.loot.conditions.ILootCondition {
        boolean testCondition(java.util.Random rand, net.minecraft.loot.LootContext context);

        @Override
        default boolean test(net.minecraft.loot.LootContext context) {
            return testCondition(context != null ? context.getRandom() : new java.util.Random(), context);
        }

        @Override
        default net.minecraft.loot.LootConditionType getConditionType() {
            return java.util.Objects.requireNonNull(LegacyLootConditionManager.TYPES.get(getClass()), "Unregistered legacy loot condition");
        }
    }

    public static boolean testLootCondition(
        @Nullable net.minecraft.loot.conditions.ILootCondition condition,
        @Nullable java.util.Random rand,
        @Nullable net.minecraft.loot.LootContext context
    ) {
        if (condition == null) return true;
        if (condition instanceof LegacyLootCondition) {
            return ((LegacyLootCondition) condition).testCondition(rand != null ? rand : new java.util.Random(), context);
        }
        return condition.test(context);
    }

    public static abstract class LegacyLootConditionSerializer<T extends net.minecraft.loot.conditions.ILootCondition> {
        private final ResourceLocation lootTableLocation;
        private final Class<T> conditionClass;

        protected LegacyLootConditionSerializer(ResourceLocation location, Class<T> clazz) {
            this.lootTableLocation = location;
            this.conditionClass = clazz;
        }

        public ResourceLocation getLootTableLocation() {
            return this.lootTableLocation;
        }

        public Class<T> getConditionClass() {
            return this.conditionClass;
        }

        public abstract void serialize(JsonObject json, T value, com.google.gson.JsonSerializationContext context);

        public abstract T deserialize(JsonObject json, com.google.gson.JsonDeserializationContext context);
    }

    public static final class LegacyLootConditionManager {
        private static final java.util.Map<ResourceLocation, LegacyLootConditionSerializer<?>> NAME_TO_SERIALIZER = new java.util.HashMap<>();
        private static final java.util.Map<Class<?>, LegacyLootConditionSerializer<?>> CLASS_TO_SERIALIZER = new java.util.HashMap<>();

        private LegacyLootConditionManager() {}
        private static final java.util.Map<Class<?>, net.minecraft.loot.LootConditionType> TYPES = new java.util.concurrent.ConcurrentHashMap<>();
        private static <T extends net.minecraft.loot.conditions.ILootCondition> void bind(LegacyLootConditionSerializer<T> serializer) {
            ResourceLocation id = serializer.getLootTableLocation();
            if (NAME_TO_SERIALIZER.containsKey(id) || TYPES.containsKey(serializer.getConditionClass()))
                throw new IllegalArgumentException("Duplicate loot condition " + id);
            net.minecraft.loot.LootConditionType type = new net.minecraft.loot.LootConditionType(new net.minecraft.loot.ILootSerializer<T>() {
                public T deserialize(JsonObject json, com.google.gson.JsonDeserializationContext context) {
                    return serializer.deserialize(json, context);
                }
                public void serialize(JsonObject json, T value, com.google.gson.JsonSerializationContext context) {
                    serializer.serialize(json, value, context);
                }
            });
            net.minecraft.util.registry.Registry.register(net.minecraft.util.registry.Registry.LOOT_CONDITION_TYPE, id, type);
            TYPES.put(serializer.getConditionClass(), type);
        }

        public static <T extends net.minecraft.loot.conditions.ILootCondition> void registerCondition(LegacyLootConditionSerializer<? extends T> serializer) {
            if (serializer == null) return;
            bind(serializer);
            NAME_TO_SERIALIZER.put(serializer.getLootTableLocation(), serializer);
            CLASS_TO_SERIALIZER.put(serializer.getConditionClass(), serializer);
        }

        public static boolean testAllConditions(@Nullable net.minecraft.loot.conditions.ILootCondition[] conditions, java.util.Random rand, net.minecraft.loot.LootContext context) {
            if (conditions == null) return true;
            for (net.minecraft.loot.conditions.ILootCondition c : conditions) {
                if (!testLootCondition(c, rand, context)) return false;
            }
            return true;
        }

        @Nullable
        public static LegacyLootConditionSerializer<?> getSerializerForName(ResourceLocation location) {
            return NAME_TO_SERIALIZER.get(location);
        }

        @SuppressWarnings("unchecked")
        @Nullable
        public static <T extends net.minecraft.loot.conditions.ILootCondition> LegacyLootConditionSerializer<T> getSerializerFor(T condition) {
            return condition == null ? null : (LegacyLootConditionSerializer<T>) CLASS_TO_SERIALIZER.get(condition.getClass());
        }

        private static final class DeserCtxProbe {}
        public static class Serializer extends com.google.gson.TypeAdapter<net.minecraft.loot.conditions.ILootCondition> {
            private static final com.google.gson.JsonDeserializationContext[] DESER_CTX_HOLDER = new com.google.gson.JsonDeserializationContext[1];
            private static final com.google.gson.Gson BASE_GSON = net.minecraft.loot.LootSerializers.func_237388_c_()
                .registerTypeAdapter(DeserCtxProbe.class, (com.google.gson.JsonDeserializer<DeserCtxProbe>) (el, t, ctx) -> {
                    DESER_CTX_HOLDER[0] = ctx;
                    return null;
                })
                .create();
            private static final com.google.gson.JsonDeserializationContext DESER_CTX = initDeserCtx();
            private static com.google.gson.JsonDeserializationContext initDeserCtx() {
                BASE_GSON.fromJson("{}", DeserCtxProbe.class);
                return DESER_CTX_HOLDER[0];
            }

            @Override
            public net.minecraft.loot.conditions.ILootCondition read(com.google.gson.stream.JsonReader in) throws java.io.IOException {
                com.google.gson.JsonElement json = new com.google.gson.JsonParser().parse(in);
                JsonObject obj = net.minecraft.util.JSONUtils.getJsonObject(json, "condition");
                ResourceLocation id = new ResourceLocation(net.minecraft.util.JSONUtils.getString(obj, "condition"));
                LegacyLootConditionSerializer<?> ser = getSerializerForName(id);
                if (ser != null) return ser.deserialize(obj, DESER_CTX);
                return BASE_GSON.fromJson(json, net.minecraft.loot.conditions.ILootCondition.class);
            }

            @SuppressWarnings("unchecked")
            @Override
            public void write(com.google.gson.stream.JsonWriter out, net.minecraft.loot.conditions.ILootCondition src) throws java.io.IOException {
                LegacyLootConditionSerializer<net.minecraft.loot.conditions.ILootCondition> ser = getSerializerFor(src);
                com.google.gson.JsonElement tree;
                if (ser != null) {
                    JsonObject obj = new JsonObject();
                    ser.serialize(obj, src, null);
                    obj.addProperty("condition", ser.getLootTableLocation().toString());
                    tree = obj;
                } else {
                    tree = BASE_GSON.toJsonTree(src, net.minecraft.loot.conditions.ILootCondition.class);
                }
                BASE_GSON.toJson(tree, out);
            }
        }
    }

    public static abstract class LegacyLootFunction implements net.minecraft.loot.functions.ILootFunction {
        private final net.minecraft.loot.conditions.ILootCondition[] conditions;

        protected LegacyLootFunction(@Nullable net.minecraft.loot.conditions.ILootCondition[] conditionsIn) {
            this.conditions = conditionsIn != null ? conditionsIn : new net.minecraft.loot.conditions.ILootCondition[0];
        }

        public net.minecraft.loot.conditions.ILootCondition[] getConditions() {
            return this.conditions;
        }

        public abstract ItemStack apply(ItemStack stack, java.util.Random rand, net.minecraft.loot.LootContext context);

        @Override
        public ItemStack apply(ItemStack stack, net.minecraft.loot.LootContext context) {
            java.util.Random rand = context != null ? context.getRandom() : new java.util.Random();
            return LegacyLootConditionManager.testAllConditions(this.conditions, rand, context)
                ? this.apply(stack, rand, context)
                : stack;
        }

        @Override
        public net.minecraft.loot.LootFunctionType getFunctionType() {
            return java.util.Objects.requireNonNull(LegacyLootFunctionManager.TYPES.get(getClass()), "Unregistered legacy loot function");
        }
    }

    public static abstract class LegacyLootFunctionSerializer<T extends net.minecraft.loot.functions.ILootFunction> {
        private final ResourceLocation functionName;
        private final Class<T> functionClass;

        protected LegacyLootFunctionSerializer(ResourceLocation location, Class<T> clazz) {
            this.functionName = location;
            this.functionClass = clazz;
        }

        public ResourceLocation getFunctionName() {
            return this.functionName;
        }

        public Class<T> getFunctionClass() {
            return this.functionClass;
        }

        public abstract void serialize(JsonObject object, T functionClazz, com.google.gson.JsonSerializationContext serializationContext);

        public abstract T deserialize(JsonObject object, com.google.gson.JsonDeserializationContext deserializationContext, net.minecraft.loot.conditions.ILootCondition[] conditionsIn);
    }

    public static final class LegacyLootFunctionManager {
        private static final java.util.Map<ResourceLocation, LegacyLootFunctionSerializer<?>> NAME_TO_SERIALIZER = new java.util.HashMap<>();
        private static final java.util.Map<Class<?>, LegacyLootFunctionSerializer<?>> CLASS_TO_SERIALIZER = new java.util.HashMap<>();

        private LegacyLootFunctionManager() {}
        private static final java.util.Map<Class<?>, net.minecraft.loot.LootFunctionType> TYPES = new java.util.concurrent.ConcurrentHashMap<>();
        private static <T extends net.minecraft.loot.functions.ILootFunction> void bind(LegacyLootFunctionSerializer<T> serializer) {
            ResourceLocation id = serializer.getFunctionName();
            if (NAME_TO_SERIALIZER.containsKey(id) || TYPES.containsKey(serializer.getFunctionClass()))
                throw new IllegalArgumentException("Duplicate loot function " + id);
            net.minecraft.loot.LootFunctionType type = new net.minecraft.loot.LootFunctionType(new net.minecraft.loot.ILootSerializer<T>() {
                public T deserialize(JsonObject json, com.google.gson.JsonDeserializationContext context) {
                    net.minecraft.loot.conditions.ILootCondition[] conditions = json.has("conditions")
                        ? context.deserialize(json.get("conditions"), net.minecraft.loot.conditions.ILootCondition[].class)
                        : new net.minecraft.loot.conditions.ILootCondition[0];
                    return serializer.deserialize(json, context, conditions);
                }
                public void serialize(JsonObject json, T value, com.google.gson.JsonSerializationContext context) {
                    if (value instanceof LegacyLootFunction) {
                        net.minecraft.loot.conditions.ILootCondition[] conditions = ((LegacyLootFunction)value).getConditions();
                        if (conditions.length > 0) json.add("conditions", context.serialize(conditions, net.minecraft.loot.conditions.ILootCondition[].class));
                    }
                    serializer.serialize(json, value, context);
                }
            });
            net.minecraft.util.registry.Registry.register(net.minecraft.util.registry.Registry.LOOT_FUNCTION_TYPE, id, type);
            TYPES.put(serializer.getFunctionClass(), type);
        }

        public static <T extends net.minecraft.loot.functions.ILootFunction> void registerFunction(LegacyLootFunctionSerializer<? extends T> serializer) {
            if (serializer == null) return;
            bind(serializer);
            NAME_TO_SERIALIZER.put(serializer.getFunctionName(), serializer);
            CLASS_TO_SERIALIZER.put(serializer.getFunctionClass(), serializer);
        }

        @Nullable
        public static LegacyLootFunctionSerializer<?> getSerializerForName(ResourceLocation location) {
            return NAME_TO_SERIALIZER.get(location);
        }

        @SuppressWarnings("unchecked")
        @Nullable
        public static <T extends net.minecraft.loot.functions.ILootFunction> LegacyLootFunctionSerializer<T> getSerializerFor(T function) {
            return function == null ? null : (LegacyLootFunctionSerializer<T>) CLASS_TO_SERIALIZER.get(function.getClass());
        }

        private static final class FuncDeserCtxProbe {}
        public static class Serializer extends com.google.gson.TypeAdapter<net.minecraft.loot.functions.ILootFunction> {
            private static final com.google.gson.JsonDeserializationContext[] DESER_CTX_HOLDER = new com.google.gson.JsonDeserializationContext[1];
            private static final com.google.gson.Gson BASE_GSON = net.minecraft.loot.LootSerializers.func_237388_c_()
                .registerTypeAdapter(FuncDeserCtxProbe.class, (com.google.gson.JsonDeserializer<FuncDeserCtxProbe>) (el, t, ctx) -> {
                    DESER_CTX_HOLDER[0] = ctx;
                    return null;
                })
                .create();
            private static final com.google.gson.JsonDeserializationContext DESER_CTX = initDeserCtx();
            private static com.google.gson.JsonDeserializationContext initDeserCtx() {
                BASE_GSON.fromJson("{}", FuncDeserCtxProbe.class);
                return DESER_CTX_HOLDER[0];
            }

            @Override
            public net.minecraft.loot.functions.ILootFunction read(com.google.gson.stream.JsonReader in) throws java.io.IOException {
                com.google.gson.JsonElement json = new com.google.gson.JsonParser().parse(in);
                JsonObject obj = net.minecraft.util.JSONUtils.getJsonObject(json, "function");
                ResourceLocation id = new ResourceLocation(net.minecraft.util.JSONUtils.getString(obj, "function"));
                LegacyLootFunctionSerializer<?> ser = getSerializerForName(id);
                if (ser != null) {
                    net.minecraft.loot.conditions.ILootCondition[] conds = obj.has("conditions")
                        ? net.minecraft.util.JSONUtils.deserializeClass(obj, "conditions", DESER_CTX, net.minecraft.loot.conditions.ILootCondition[].class)
                        : new net.minecraft.loot.conditions.ILootCondition[0];
                    return ser.deserialize(obj, DESER_CTX, conds);
                }
                return BASE_GSON.fromJson(json, net.minecraft.loot.functions.ILootFunction.class);
            }

            @SuppressWarnings("unchecked")
            @Override
            public void write(com.google.gson.stream.JsonWriter out, net.minecraft.loot.functions.ILootFunction src) throws java.io.IOException {
                LegacyLootFunctionSerializer<net.minecraft.loot.functions.ILootFunction> ser = getSerializerFor(src);
                com.google.gson.JsonElement tree;
                if (ser != null) {
                    JsonObject obj = new JsonObject();
                    ser.serialize(obj, src, null);
                    obj.addProperty("function", ser.getFunctionName().toString());
                    tree = obj;
                } else {
                    tree = BASE_GSON.toJsonTree(src, net.minecraft.loot.functions.ILootFunction.class);
                }
                BASE_GSON.toJson(tree, out);
            }
        }
    }

    public interface EntityProperty {
        boolean testProperty(java.util.Random random, Entity entityIn);

        abstract class Serializer<T extends EntityProperty> {
            private final ResourceLocation name;
            private final Class<T> propertyClass;

            protected Serializer(ResourceLocation nameIn, Class<T> propertyClassIn) {
                this.name = nameIn;
                this.propertyClass = propertyClassIn;
            }

            public ResourceLocation getName() {
                return this.name;
            }

            public Class<T> getPropertyClass() {
                return this.propertyClass;
            }

            public abstract com.google.gson.JsonElement serialize(T property, com.google.gson.JsonSerializationContext serializationContext);

            public abstract T deserialize(com.google.gson.JsonElement element, com.google.gson.JsonDeserializationContext deserializationContext);
        }
    }

    public static final class EntityPropertyManager {
        private static final java.util.Map<ResourceLocation, EntityProperty.Serializer<?>> NAME_TO_SERIALIZER = new java.util.HashMap<>();
        private static final java.util.Map<Class<?>, EntityProperty.Serializer<?>> CLASS_TO_SERIALIZER = new java.util.HashMap<>();

        private EntityPropertyManager() {}

        public static <T extends EntityProperty> void registerProperty(EntityProperty.Serializer<? extends T> serializer) {
            if (serializer == null) return;
            NAME_TO_SERIALIZER.put(serializer.getName(), serializer);
            CLASS_TO_SERIALIZER.put(serializer.getPropertyClass(), serializer);
        }

        @Nullable
        public static EntityProperty.Serializer<?> getSerializerForName(ResourceLocation name) {
            return NAME_TO_SERIALIZER.get(name);
        }

        @SuppressWarnings("unchecked")
        @Nullable
        public static <T extends EntityProperty> EntityProperty.Serializer<T> getSerializerFor(T property) {
            return property == null ? null : (EntityProperty.Serializer<T>) CLASS_TO_SERIALIZER.get(property.getClass());
        }
    }

    public static class MinecraftException extends Exception {
        public MinecraftException(String msg) { super(msg); }
    }

    public interface IThreadedFileIO {
        boolean writeNextIO();
    }

    public static class ThreadedFileIOBase implements Runnable {
        private static final ThreadedFileIOBase INSTANCE = new ThreadedFileIOBase();
        private final List<IThreadedFileIO> threadedIOQueue = Collections.synchronizedList(new ArrayList<>());

        private ThreadedFileIOBase() {
            Thread t = new Thread(this, "File IO Thread");
            t.setDaemon(true);
            t.start();
        }

        public static ThreadedFileIOBase getThreadedIOInstance() {
            return INSTANCE;
        }

        public void queueIO(IThreadedFileIO fileIo) {
            if (fileIo != null && !this.threadedIOQueue.contains(fileIo)) {
                this.threadedIOQueue.add(fileIo);
            }
        }

        public void waitForFinish() throws InterruptedException {
            while (!this.threadedIOQueue.isEmpty()) {
                Thread.sleep(10L);
            }
        }

        @Override
        public void run() {
            while (true) {
                try {
                    if (this.threadedIOQueue.isEmpty()) {
                        Thread.sleep(10L);
                        continue;
                    }
                    for (int i = 0; i < this.threadedIOQueue.size(); i++) {
                        IThreadedFileIO io = this.threadedIOQueue.get(i);
                        if (!io.writeNextIO()) {
                            this.threadedIOQueue.remove(i--);
                        }
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public interface IChunkLoader {
        @Nullable
        net.minecraft.world.chunk.Chunk loadChunk(World worldIn, int x, int z) throws java.io.IOException;
        void saveChunk(World worldIn, net.minecraft.world.chunk.Chunk chunkIn) throws MinecraftException, java.io.IOException;
        void saveExtraChunkData(World worldIn, net.minecraft.world.chunk.Chunk chunkIn) throws java.io.IOException;
        void chunkTick();
        void flush();
        boolean isChunkGeneratedAt(int x, int z);
    }

    public interface IPlayerFileData {
        void writePlayerData(PlayerEntity player);
        @Nullable
        net.minecraft.nbt.CompoundNBT readPlayerData(PlayerEntity player);
        String[] getAvailablePlayerDat();
    }

    public interface ISaveHandler {
        @Nullable
        net.minecraft.world.storage.IWorldInfo loadWorldInfo();
        void checkSessionLock() throws MinecraftException;
        @Nullable
        IChunkLoader getChunkLoader(@Nullable WorldProvider provider);
        void saveWorldInfoWithPlayer(net.minecraft.world.storage.IWorldInfo worldInformation, net.minecraft.nbt.CompoundNBT tagCompound);
        void saveWorldInfo(net.minecraft.world.storage.IWorldInfo worldInformation);
        @Nullable
        IPlayerFileData getPlayerNBTManager();
        void flush();
        @Nullable
        java.io.File getWorldDirectory();
        @Nullable
        java.io.File getMapFileFromName(String mapName);
        @Nullable
        net.minecraft.world.gen.feature.template.TemplateManager getStructureTemplateManager();
    }

    public interface IThrowableEntity {
        @Nullable
        Entity getThrower();
        void setThrower(@Nullable Entity entity);
    }

    public interface IWorldEventListener {
        default void notifyBlockUpdate(World worldIn, BlockPos pos, net.minecraft.block.BlockState oldState, net.minecraft.block.BlockState newState, int flags) {}
        default void notifyLightSet(BlockPos pos) {}
        default void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {}
        default void playSoundToAllNearExcept(@Nullable PlayerEntity player, net.minecraft.util.SoundEvent soundIn, net.minecraft.util.SoundCategory category, double x, double y, double z, float volume, float pitch) {}
        default void playRecord(net.minecraft.util.SoundEvent soundIn, BlockPos pos) {}
        default void spawnParticle(int particleID, boolean ignoreRange, double xCoord, double yCoord, double zCoord, double xSpeed, double ySpeed, double zSpeed, int... parameters) {}
        default void spawnParticle(int id, boolean ignoreRange, boolean minimiseParticleLevel, double x, double y, double z, double xSpeed, double ySpeed, double zSpeed, int... parameters) {}
        default void broadcastSound(int soundID, BlockPos pos, int data) {}
        default void playEvent(@Nullable PlayerEntity player, int type, BlockPos blockPosIn, int data) {}
        default void sendBlockBreakProgress(int breakerId, BlockPos pos, int progress) {}
        default void onEntityAdded(Entity entityIn) {}
        default void onEntityRemoved(Entity entityIn) {}
    }

    public static class InitNoiseGensEvent extends net.minecraftforge.event.world.WorldEvent {
        public InitNoiseGensEvent(World world, java.util.Random rand, Context context) {
            super(world);
        }

        public static class Context implements Cloneable {
            private NoiseGeneratorOctaves lperlin1;
            private NoiseGeneratorOctaves lperlin2;
            private NoiseGeneratorOctaves perlin;
            private NoiseGeneratorOctaves scale;
            private NoiseGeneratorOctaves depth;

            public Context(NoiseGeneratorOctaves lperlin1, NoiseGeneratorOctaves lperlin2, NoiseGeneratorOctaves perlin, NoiseGeneratorOctaves scale, NoiseGeneratorOctaves depth) {
                this.lperlin1 = lperlin1;
                this.lperlin2 = lperlin2;
                this.perlin = perlin;
                this.scale = scale;
                this.depth = depth;
            }

            public NoiseGeneratorOctaves getLPerlin1() { return this.lperlin1; }
            public NoiseGeneratorOctaves getLPerlin2() { return this.lperlin2; }
            public NoiseGeneratorOctaves getPerlin() { return this.perlin; }
            public NoiseGeneratorOctaves getScale() { return this.scale; }
            public NoiseGeneratorOctaves getDepth() { return this.depth; }

            @Override
            public Context clone() {
                return new Context(this.lperlin1, this.lperlin2, this.perlin, this.scale, this.depth);
            }
        }
    }

    public static class HarvestDropsEvent extends net.minecraftforge.event.world.BlockEvent {
        private final List<ItemStack> drops;
        private final int fortuneLevel;
        private float dropChance;
        private final boolean isSilkTouching;
        @Nullable
        private final PlayerEntity harvester;

        public HarvestDropsEvent(World world, BlockPos pos, net.minecraft.block.BlockState state, int fortuneLevel, float dropChance, List<ItemStack> drops, @Nullable PlayerEntity harvester, boolean isSilkTouching) {
            super(world, pos, state);
            this.fortuneLevel = fortuneLevel;
            this.dropChance = dropChance;
            this.drops = drops != null ? drops : new ArrayList<>();
            this.harvester = harvester;
            this.isSilkTouching = isSilkTouching;
        }

        @Override
        @Nullable
        public World getWorld() {
            return super.getWorld() instanceof World ? (World) super.getWorld() : null;
        }

        public List<ItemStack> getDrops() { return this.drops; }
        public int getFortuneLevel() { return this.fortuneLevel; }
        public float getDropChance() { return this.dropChance; }
        public void setDropChance(float dropChance) { this.dropChance = dropChance; }
        public boolean isSilkTouching() { return this.isSilkTouching; }
        @Nullable
        public PlayerEntity getHarvester() { return this.harvester; }
    }

    @net.minecraftforge.eventbus.api.Cancelable
    public static class PlayerSPPushOutOfBlocksEvent extends net.minecraftforge.event.entity.player.PlayerEvent {
        private AxisAlignedBB entityBoundingBox;

        public PlayerSPPushOutOfBlocksEvent(PlayerEntity player, AxisAlignedBB aabb) {
            super(player);
            this.entityBoundingBox = aabb;
        }

        public AxisAlignedBB getEntityBoundingBox() { return this.entityBoundingBox; }
        public void setEntityBoundingBox(AxisAlignedBB aabb) { this.entityBoundingBox = aabb; }
    }

    public static class GetCollisionBoxesEvent extends net.minecraftforge.event.world.WorldEvent {
        @Nullable
        private final Entity entity;
        private final AxisAlignedBB aabb;
        private final List<AxisAlignedBB> collisionBoxesList;

        public GetCollisionBoxesEvent(World world, @Nullable Entity entity, AxisAlignedBB aabb, List<AxisAlignedBB> collisionBoxesList) {
            super(world);
            this.entity = entity;
            this.aabb = aabb;
            this.collisionBoxesList = collisionBoxesList != null ? collisionBoxesList : new ArrayList<>();
        }

        @Override
        @Nullable
        public World getWorld() {
            return super.getWorld() instanceof World ? (World) super.getWorld() : null;
        }

        @Nullable
        public Entity getEntity() { return this.entity; }
        public AxisAlignedBB getAabb() { return this.aabb; }
        public List<AxisAlignedBB> getCollisionBoxesList() { return this.collisionBoxesList; }
    }

    public static class GameRuleChangeEvent extends net.minecraftforge.eventbus.api.Event {
        private final net.minecraft.world.GameRules rules;
        private final String ruleName;
        @Nullable
        private final net.minecraft.server.MinecraftServer server;

        public GameRuleChangeEvent(net.minecraft.world.GameRules rules, String ruleName, @Nullable net.minecraft.server.MinecraftServer server) {
            this.rules = rules;
            this.ruleName = ruleName;
            this.server = server;
        }

        public net.minecraft.world.GameRules getRules() { return this.rules; }
        public String getRuleName() { return this.ruleName; }
        @Nullable
        public net.minecraft.server.MinecraftServer getServer() { return this.server; }
    }

    public interface IIngredientFactory {
        net.minecraft.item.crafting.Ingredient parse(JsonContext context, JsonObject json);
    }

    public static class RealmsBridge {
        public void switchToRealms(@Nullable net.minecraft.client.gui.screen.Screen screen) {
            if (screen != null) {
                new net.minecraft.realms.RealmsBridgeScreen().func_231394_a_(screen);
            }
        }
        @Nullable
        public net.minecraft.client.gui.screen.Screen getNotificationScreen(@Nullable net.minecraft.client.gui.screen.Screen parent) {
            return new net.minecraft.realms.RealmsBridgeScreen().func_239555_b_(parent);
        }
    }

    public static class TileEntityFlowerPot extends net.minecraft.tileentity.TileEntity {
        private ItemStack flower = ItemStack.EMPTY;

        public TileEntityFlowerPot(net.minecraft.tileentity.TileEntityType<?> tileEntityTypeIn) {
            super(tileEntityTypeIn);
        }

        public static net.minecraft.tileentity.TileEntityType<TileEntityFlowerPot> TYPE;
        public TileEntityFlowerPot() {
            super(TYPE);
        }

        public ItemStack getFlowerItemStack() {
            return this.flower;
        }

        public void setItemStack(ItemStack stack) {
            this.flower = stack != null ? stack : ItemStack.EMPTY;
        }

        @Nullable
        public net.minecraft.item.Item getFlowerPotItem() {
            return this.flower.isEmpty() ? null : this.flower.getItem();
        }

        public int getFlowerPotData() {
            return 0;
        }
    }

    public static float getLiquidHeight(net.minecraft.block.BlockState state, net.minecraft.world.IBlockReader world, BlockPos pos) {
        if (state == null || world == null || pos == null) return 0.0F;
        return state.getFluidState().getActualHeight(world, pos);
    }

    public static float getLightBrightness(@javax.annotation.Nullable net.minecraft.world.IBlockReader world, @javax.annotation.Nullable BlockPos pos) {
        if (world == null || pos == null) return 0.0F;
        return world.getLightValue(pos) / 15.0F;
    }

    public static double getRenderPosX(@javax.annotation.Nullable net.minecraft.client.renderer.entity.EntityRendererManager mgr) {
        return mgr != null && mgr.info != null ? mgr.info.getProjectedView().x : 0.0D;
    }

    public static double getRenderPosY(@javax.annotation.Nullable net.minecraft.client.renderer.entity.EntityRendererManager mgr) {
        return mgr != null && mgr.info != null ? mgr.info.getProjectedView().y : 0.0D;
    }

    public static double getRenderPosZ(@javax.annotation.Nullable net.minecraft.client.renderer.entity.EntityRendererManager mgr) {
        return mgr != null && mgr.info != null ? mgr.info.getProjectedView().z : 0.0D;
    }

    public static net.minecraft.util.math.vector.Vector3d projectViewFromEntity(@javax.annotation.Nullable Entity entity, float partialTicks) {
        if (entity == null) return net.minecraft.util.math.vector.Vector3d.ZERO;
        double d0 = entity.prevPosX + (entity.getPosX() - entity.prevPosX) * (double) partialTicks;
        double d1 = entity.prevPosY + (entity.getPosY() - entity.prevPosY) * (double) partialTicks;
        double d2 = entity.prevPosZ + (entity.getPosZ() - entity.prevPosZ) * (double) partialTicks;
        return new net.minecraft.util.math.vector.Vector3d(d0, d1, d2);
    }

    public static boolean checkNoEntityCollision(
        @javax.annotation.Nullable net.minecraft.world.IEntityReader world,
        @javax.annotation.Nullable AxisAlignedBB aabb,
        @javax.annotation.Nullable Entity exclude
    ) {
        if (world == null || aabb == null) return true;
        return world.checkNoEntityCollision(exclude, net.minecraft.util.math.shapes.VoxelShapes.create(aabb));
    }

    @SuppressWarnings("unchecked")
    public static void spawnAlwaysVisibleParticle(
        @javax.annotation.Nullable World world,
        @javax.annotation.Nullable Object particle,
        double x,
        double y,
        double z,
        double vx,
        double vy,
        double vz,
        int... params
    ) {
        if (world == null || particle == null) return;
        if (particle instanceof net.minecraft.particles.IParticleData) {
            world.addParticle((net.minecraft.particles.IParticleData) particle, true, x, y, z, vx, vy, vz);
        } else if (particle == net.minecraft.particles.ParticleTypes.BLOCK || particle == net.minecraft.particles.ParticleTypes.FALLING_DUST) {
            net.minecraft.block.BlockState bs = params != null && params.length > 0
                ? net.minecraft.block.Block.getStateById(params[0])
                : net.minecraft.block.Blocks.STONE.getDefaultState();
            world.addParticle(new net.minecraft.particles.BlockParticleData((net.minecraft.particles.ParticleType<net.minecraft.particles.BlockParticleData>) particle, bs), true, x, y, z, vx, vy, vz);
        } else if (particle == net.minecraft.particles.ParticleTypes.ITEM) {
            net.minecraft.item.ItemStack st = params != null && params.length > 0
                ? new net.minecraft.item.ItemStack(net.minecraft.item.Item.getItemById(params[0]))
                : net.minecraft.item.ItemStack.EMPTY;
            world.addParticle(new net.minecraft.particles.ItemParticleData(net.minecraft.particles.ParticleTypes.ITEM, st), true, x, y, z, vx, vy, vz);
        }
    }

    public static net.minecraft.pathfinding.PathNodeType getPathNodeType(
        @javax.annotation.Nullable net.minecraft.pathfinding.NodeProcessor proc,
        @javax.annotation.Nullable net.minecraft.world.IBlockReader world,
        int x,
        int y,
        int z
    ) {
        if (world == null) return net.minecraft.pathfinding.PathNodeType.BLOCKED;
        if (proc != null) {
            return proc.getFloorNodeType(world, x, y, z);
        }
        return net.minecraft.pathfinding.WalkNodeProcessor.getFloorNodeType(world, new BlockPos.Mutable(x, y, z));
    }

    public static void dismountEntity(@Nullable Entity rider, @Nullable Entity mount) {
        if (rider != null && mount != null) {
            rider.setLocationAndAngles(mount.getPosX(), mount.getPosY() + mount.getHeight() * 0.5D, mount.getPosZ(), rider.rotationYaw, rider.rotationPitch);
        }
    }

    public static class LegacyMaterial {
        private final net.minecraft.block.material.MaterialColor materialMapColor;
        private boolean canBurn;
        private boolean replaceable;
        private boolean isTranslucent;
        private boolean requiresNoTool = true;
        private net.minecraft.block.material.PushReaction mobilityFlag = net.minecraft.block.material.PushReaction.NORMAL;
        private boolean isAdventureModeExempt;

        public LegacyMaterial(net.minecraft.block.material.MaterialColor color) {
            this.materialMapColor = color;
        }

        public boolean isLiquid() { return false; }
        public boolean isSolid() { return true; }
        public boolean blocksLight() { return true; }
        public boolean blocksMovement() { return true; }
        protected LegacyMaterial setTranslucent() { this.isTranslucent = true; return this; }
        protected LegacyMaterial setRequiresTool() { this.requiresNoTool = false; return this; }
        protected LegacyMaterial setBurning() { this.canBurn = true; return this; }
        public boolean getCanBurn() { return this.canBurn; }
        public LegacyMaterial setReplaceable() { this.replaceable = true; return this; }
        public boolean isReplaceable() { return this.replaceable; }
        public boolean isOpaque() { return !this.isTranslucent && this.blocksMovement(); }
        public boolean isToolNotRequired() { return this.requiresNoTool; }
        public net.minecraft.block.material.PushReaction getPushReaction() { return this.mobilityFlag; }
        protected LegacyMaterial setNoPushMobility() { this.mobilityFlag = net.minecraft.block.material.PushReaction.DESTROY; return this; }
        protected LegacyMaterial setImmovableMobility() { this.mobilityFlag = net.minecraft.block.material.PushReaction.BLOCK; return this; }
        protected LegacyMaterial setAdventureModeExempt() { this.isAdventureModeExempt = true; return this; }
        public boolean isAdventureModeExempt() { return this.isAdventureModeExempt; }
        public net.minecraft.block.material.MaterialColor getMaterialMapColor() { return this.materialMapColor; }
        public final net.minecraft.block.material.Material toMaterial() {
            return new net.minecraft.block.material.Material(
                getMaterialMapColor(),
                isLiquid(),
                isSolid(),
                blocksMovement(),
                isOpaque(),
                getCanBurn(),
                isReplaceable(),
                getPushReaction()
            );
        }
    }

    public static net.minecraft.block.material.Material createLiquidMaterial(net.minecraft.block.material.MaterialColor color) {
        return new net.minecraft.block.material.Material(
            color,
            true,
            false,
            false,
            false,
            false,
            true,
            net.minecraft.block.material.PushReaction.DESTROY
        );
    }

    public static int getHealAmount(@javax.annotation.Nullable net.minecraft.item.Item item, @javax.annotation.Nullable ItemStack stack) {
        return item != null && item.getFood() != null ? item.getFood().getHealing() : 0;
    }

    public static float getSaturationModifier(@javax.annotation.Nullable net.minecraft.item.Item item, @javax.annotation.Nullable ItemStack stack) {
        return item != null && item.getFood() != null ? item.getFood().getSaturation() : 0.0F;
    }

    private static final java.util.WeakHashMap<net.minecraft.pathfinding.PathPoint, Float> PATH_POINT_COST = new java.util.WeakHashMap<>();

    public static void setPathPointCost(@javax.annotation.Nullable net.minecraft.pathfinding.PathPoint point, float cost) {
        if (point != null) PATH_POINT_COST.put(point, cost);
    }

    public static float getPathPointCost(@javax.annotation.Nullable net.minecraft.pathfinding.PathPoint point) {
        if (point == null) return 0.0F;
        Float c = PATH_POINT_COST.get(point);
        return c != null ? c : 0.0F;
    }

    public static void initNodeProcessor(
        @javax.annotation.Nullable net.minecraft.pathfinding.NodeProcessor proc,
        @javax.annotation.Nullable net.minecraft.world.IBlockReader world,
        @javax.annotation.Nullable net.minecraft.entity.MobEntity entity
    ) {
        if (proc == null || world == null || entity == null) return;
        net.minecraft.world.Region region;
        if (world instanceof net.minecraft.world.Region) {
            region = (net.minecraft.world.Region) world;
        } else if (world instanceof World) {
            BlockPos c = entity.getPosition();
            region = new net.minecraft.world.Region((World) world, c.add(-48, -48, -48), c.add(48, 48, 48));
        } else {
            return;
        }
        proc.func_225578_a_(region, entity);
    }

    public static net.minecraft.pathfinding.Path createPath(@javax.annotation.Nullable net.minecraft.pathfinding.PathPoint[] points) {
        if (points == null || points.length == 0) {
            return new net.minecraft.pathfinding.Path(Collections.emptyList(), BlockPos.ZERO, false);
        }
        net.minecraft.pathfinding.PathPoint last = points[points.length - 1];
        BlockPos target = last != null ? last.func_224759_a() : BlockPos.ZERO;
        return new net.minecraft.pathfinding.Path(java.util.Arrays.asList(points), target, true);
    }

    public static net.minecraft.world.biome.Biome getBiome(@javax.annotation.Nullable net.minecraft.world.IBlockReader world, @javax.annotation.Nullable BlockPos pos) {
        if (world instanceof net.minecraft.world.IWorldReader && pos != null) {
            return ((net.minecraft.world.IWorldReader) world).getBiome(pos);
        }
        return resolveBiome(net.minecraft.world.biome.Biomes.PLAINS);
    }

    public static java.util.Iterator<net.minecraft.world.chunk.Chunk> getPersistentChunkIterable(
        @javax.annotation.Nullable ServerWorld world,
        @javax.annotation.Nullable java.util.Iterator<?> ignored
    ) {
        if (world == null) return Collections.emptyIterator();
        List<net.minecraft.world.chunk.Chunk> out = new ArrayList<>();
        for (net.minecraft.world.server.ChunkHolder holder : world.getChunkProvider().chunkManager.getLoadedChunksIterable()) {
            net.minecraft.world.chunk.Chunk chunk = holder.getChunkIfComplete();
            if (chunk != null) out.add(chunk);
        }
        return out.iterator();
    }

    public static boolean isSpawnForced(@javax.annotation.Nullable PlayerEntity player, int dim) {
        if (player instanceof ServerPlayerEntity) {
            return ((ServerPlayerEntity) player).func_241142_M_();
        }
        return false;
    }

    @Nullable
    public static BlockPos getBedSpawnLocation(@javax.annotation.Nullable World world, @javax.annotation.Nullable BlockPos pos, boolean forced) {
        if (world instanceof ServerWorld && pos != null) {
            return PlayerEntity.func_242374_a((ServerWorld) world, pos, 0.0F, forced, false)
                .map(v -> new BlockPos(v))
                .orElse(null);
        }
        return null;
    }

    @Nullable
    public static PlayerEntity getEventPlayer(@javax.annotation.Nullable net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent event) {
        if (event != null && event.getEntity() instanceof PlayerEntity) {
            return (PlayerEntity) event.getEntity();
        }
        return null;
    }

    public static net.minecraft.util.Hand getEventHand(@javax.annotation.Nullable net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent event) {
        return net.minecraft.util.Hand.MAIN_HAND;
    }

    public static boolean isMaterialInBB(@javax.annotation.Nullable net.minecraft.world.IBlockReader world, @javax.annotation.Nullable AxisAlignedBB aabb, @javax.annotation.Nullable net.minecraft.block.material.Material mat) {
        if (world == null || aabb == null || mat == null) return false;
        int minX = net.minecraft.util.math.MathHelper.floor(aabb.minX);
        int minY = net.minecraft.util.math.MathHelper.floor(aabb.minY);
        int minZ = net.minecraft.util.math.MathHelper.floor(aabb.minZ);
        int maxX = net.minecraft.util.math.MathHelper.ceil(aabb.maxX);
        int maxY = net.minecraft.util.math.MathHelper.ceil(aabb.maxY);
        int maxZ = net.minecraft.util.math.MathHelper.ceil(aabb.maxZ);
        BlockPos.Mutable mpos = new BlockPos.Mutable();
        for (int x = minX; x < maxX; x++) {
            for (int y = minY; y < maxY; y++) {
                for (int z = minZ; z < maxZ; z++) {
                    mpos.setPos(x, y, z);
                    if (world.getBlockState(mpos).getMaterial() == mat) return true;
                }
            }
        }
        return false;
    }

    public static int getBlockLightOpacity(@javax.annotation.Nullable net.minecraft.world.IBlockReader world, @javax.annotation.Nullable BlockPos pos) {
        if (world == null || pos == null) return 0;
        return world.getBlockState(pos).getOpacity(world, pos);
    }

    public static class NearestAttackableTargetGoalSorter implements java.util.Comparator<Entity> {
        private final Entity entity;

        public NearestAttackableTargetGoalSorter(Entity entityIn) {
            this.entity = entityIn;
        }

        @Override
        public int compare(Entity first, Entity second) {
            double d0 = this.entity.getDistanceSq(first);
            double d1 = this.entity.getDistanceSq(second);
            return Double.compare(d0, d1);
        }
    }

    @Nullable
    public static String convertMobOwnerToString(@javax.annotation.Nullable net.minecraft.server.MinecraftServer server, @javax.annotation.Nullable String username) {
        java.util.UUID uuid = net.minecraft.server.management.PreYggdrasilConverter.convertMobOwnerIfNeeded(server, username);
        return uuid != null ? uuid.toString() : null;
    }

    public static net.minecraftforge.fluids.capability.templates.FluidTank createFluidTank(@javax.annotation.Nullable Object fluidObj, int amount, int capacity) {
        net.minecraftforge.fluids.capability.templates.FluidTank tank = new net.minecraftforge.fluids.capability.templates.FluidTank(capacity);
        net.minecraft.fluid.Fluid fluid = null;
        if (fluidObj instanceof net.minecraft.fluid.Fluid) {
            fluid = (net.minecraft.fluid.Fluid) fluidObj;
        } else if (fluidObj instanceof java.util.function.Supplier) {
            Object got = ((java.util.function.Supplier<?>) fluidObj).get();
            if (got instanceof net.minecraft.fluid.Fluid) {
                fluid = (net.minecraft.fluid.Fluid) got;
            }
        }
        if (fluid != null && amount > 0) {
            tank.fill(new net.minecraftforge.fluids.FluidStack(fluid, amount), net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE);
        }
        return tank;
    }

    public enum LegacyGameRuleValueType {
        BOOLEAN_VALUE,
        NUMERICAL_VALUE,
        FUNCTION,
        ANY_VALUE
    }

    public static <T> com.google.common.base.Predicate<T> toGuavaPredicate(java.util.function.Predicate<T> pred) {
        return pred == null ? null : pred::test;
    }

    public static <T extends net.minecraft.entity.Entity> java.util.function.Predicate<net.minecraft.entity.LivingEntity> adaptEntityPredicate(
        java.util.function.Predicate<T> pred
    ) {
        return pred == null ? e -> true : e -> pred.test((T) e);
    }

    public static boolean getCanSpawnHere(@javax.annotation.Nullable net.minecraft.entity.MobEntity mob) {
        if (mob == null || mob.world == null) return false;
        return mob.canSpawn(mob.world, net.minecraft.entity.SpawnReason.NATURAL) && mob.isNotColliding(mob.world);
    }

    public static long getWorldSeed(@javax.annotation.Nullable Object worldOrInfo) {
        if (worldOrInfo instanceof net.minecraft.world.ISeedReader) {
            return ((net.minecraft.world.ISeedReader) worldOrInfo).getSeed();
        }
        if (worldOrInfo instanceof World) {
            net.minecraft.server.MinecraftServer srv = ((World) worldOrInfo).getServer();
            if (srv != null) return srv.getServerConfiguration().getDimensionGeneratorSettings().getSeed();
        }
        if (worldOrInfo instanceof net.minecraft.world.storage.ServerWorldInfo) {
            return ((net.minecraft.world.storage.ServerWorldInfo) worldOrInfo).getDimensionGeneratorSettings().getSeed();
        }
        return 0L;
    }

    public static int getChunkHeight(
        @javax.annotation.Nullable net.minecraft.world.chunk.IChunk chunk,
        net.minecraft.world.gen.Heightmap.Type type,
        @javax.annotation.Nullable BlockPos pos
    ) {
        if (chunk == null || pos == null) return 0;
        return chunk.getTopBlockY(type, pos.getX(), pos.getZ());
    }

    public static net.minecraft.loot.RandomValueRange asRandomValueRange(@javax.annotation.Nullable net.minecraft.loot.IRandomRange range) {
        if (range instanceof net.minecraft.loot.RandomValueRange) {
            return (net.minecraft.loot.RandomValueRange) range;
        }
        if (range instanceof net.minecraft.loot.ConstantRange) {
            float v = (float) ((net.minecraft.loot.ConstantRange) range).generateInt(new java.util.Random(0L));
            return new net.minecraft.loot.RandomValueRange(v);
        }
        return new net.minecraft.loot.RandomValueRange(1.0F);
    }

    public static int getLootEntryEffectiveWeight(@javax.annotation.Nullable net.minecraft.loot.LootEntry entry, float luck) {
        if (entry == null) return 1;
        final int[] res = new int[] { 1 };
        try {
            entry.expand(null, gen -> res[0] = gen.getEffectiveWeight(luck));
        } catch (Throwable ignored) {}
        return res[0];
    }

    public static void addLootFromEntry(
        @javax.annotation.Nullable net.minecraft.loot.LootEntry entry,
        @javax.annotation.Nullable java.util.List<ItemStack> stacks,
        @javax.annotation.Nullable java.util.Random rand,
        @javax.annotation.Nullable net.minecraft.loot.LootContext ctx
    ) {
        if (entry == null || stacks == null || ctx == null) return;
        entry.expand(ctx, gen -> gen.func_216188_a(stacks::add, ctx));
    }

    public static void placeDoor(
        World world,
        BlockPos pos,
        Direction facing,
        net.minecraft.block.Block door,
        boolean isRightHinge
    ) {
        net.minecraft.util.math.BlockPos leftPos = pos.offset(facing.rotateY());
        net.minecraft.util.math.BlockPos rightPos = pos.offset(facing.rotateYCCW());
        int rightCount = (world.getBlockState(rightPos).isNormalCube(world, rightPos) ? 1 : 0)
            + (world.getBlockState(rightPos.up()).isNormalCube(world, rightPos.up()) ? 1 : 0);
        int leftCount = (world.getBlockState(leftPos).isNormalCube(world, leftPos) ? 1 : 0)
            + (world.getBlockState(leftPos.up()).isNormalCube(world, leftPos.up()) ? 1 : 0);
        boolean rightDoor = world.getBlockState(rightPos).matchesBlock(door) || world.getBlockState(rightPos.up()).matchesBlock(door);
        boolean leftDoor = world.getBlockState(leftPos).matchesBlock(door) || world.getBlockState(leftPos.up()).matchesBlock(door);
        if ((!rightDoor || leftDoor) && leftCount <= rightCount) {
            if (leftDoor && !rightDoor || leftCount < rightCount) isRightHinge = false;
        } else {
            isRightHinge = true;
        }
        net.minecraft.state.properties.DoorHingeSide hinge = isRightHinge ? net.minecraft.state.properties.DoorHingeSide.RIGHT : net.minecraft.state.properties.DoorHingeSide.LEFT;
        net.minecraft.block.BlockState base = door.getDefaultState()
            .with(net.minecraft.block.DoorBlock.FACING, facing)
            .with(net.minecraft.block.DoorBlock.HINGE, hinge);
        world.setBlockState(pos, base.with(net.minecraft.block.DoorBlock.HALF, net.minecraft.state.properties.DoubleBlockHalf.LOWER), 3);
        world.setBlockState(pos.up(), base.with(net.minecraft.block.DoorBlock.HALF, net.minecraft.state.properties.DoubleBlockHalf.UPPER), 3);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static String getBlockPropertyString(@javax.annotation.Nullable java.util.Map<net.minecraft.state.Property<?>, Comparable<?>> values) {
        if (values == null || values.isEmpty()) return "normal";
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<net.minecraft.state.Property<?>, Comparable<?>> e : values.entrySet()) {
            if (sb.length() > 0) sb.append(',');
            net.minecraft.state.Property prop = e.getKey();
            sb.append(prop.getName()).append('=').append(prop.getName(e.getValue()));
        }
        return sb.toString();
    }

    public static void growBlock(
        @javax.annotation.Nullable net.minecraft.block.IGrowable growable,
        @javax.annotation.Nullable World world,
        java.util.Random rand,
        BlockPos pos,
        net.minecraft.block.BlockState state
    ) {
        if (growable != null && world instanceof ServerWorld) {
            growable.grow((ServerWorld) world, rand, pos, state);
        }
    }

    public static String getDimensionName(@javax.annotation.Nullable WorldProvider provider) {
        if (provider == null) return "overworld";
        String folder = provider.getSaveFolder();
        return folder != null && !folder.isEmpty() ? folder : "dim_" + provider.getDimension();
    }

    public static boolean handleMaterialAcceleration(
        @javax.annotation.Nullable World world,
        @javax.annotation.Nullable AxisAlignedBB aabb,
        @javax.annotation.Nullable net.minecraft.block.material.Material mat,
        @javax.annotation.Nullable Entity entity
    ) {
        if (entity == null || mat == null) return false;
        return entity.handleFluidAcceleration(
            mat == net.minecraft.block.material.Material.LAVA
                ? net.minecraft.tags.FluidTags.LAVA
                : net.minecraft.tags.FluidTags.WATER,
            0.014D
        );
    }

    public static void slotChangedCraftingGrid(
        @javax.annotation.Nullable World world,
        @javax.annotation.Nullable PlayerEntity player,
        @javax.annotation.Nullable net.minecraft.inventory.CraftingInventory inv,
        @javax.annotation.Nullable net.minecraft.inventory.CraftResultInventory resultInv
    ) {
        if (world == null || world.isRemote || inv == null || resultInv == null || !(player instanceof net.minecraft.entity.player.ServerPlayerEntity)) return;
        java.util.Optional<net.minecraft.item.crafting.ICraftingRecipe> opt = world.getServer() != null
            ? world.getServer().getRecipeManager().getRecipe(net.minecraft.item.crafting.IRecipeType.CRAFTING, inv, world)
            : java.util.Optional.empty();
        net.minecraft.item.ItemStack res = ItemStack.EMPTY;
        if (opt.isPresent()) {
            res = opt.get().getCraftingResult(inv);
            resultInv.setRecipeUsed(opt.get());
        }
        resultInv.setInventorySlotContents(0, res);
        ((net.minecraft.entity.player.ServerPlayerEntity) player).connection.sendPacket(
            new net.minecraft.network.play.server.SSetSlotPacket(player.openContainer != null ? player.openContainer.windowId : 0, 0, res)
        );
    }

    public static void setBiomeArray(@javax.annotation.Nullable net.minecraft.world.chunk.Chunk chunk, @javax.annotation.Nullable byte[] biomes) {}

    public static BlockPos getWorldSpawnPoint(@javax.annotation.Nullable World world) {
        if (world == null) return BlockPos.ZERO;
        if (world instanceof ServerWorld) return ((ServerWorld) world).getSpawnPoint();
        return new BlockPos(world.getWorldInfo().getSpawnX(), world.getWorldInfo().getSpawnY(), world.getWorldInfo().getSpawnZ());
    }

    public static net.minecraft.world.GameType getWorldGameType(@javax.annotation.Nullable World world) {
        if (world instanceof ServerWorld && ((ServerWorld) world).getServer() != null) {
            return ((ServerWorld) world).getServer().getGameType();
        }
        return net.minecraft.world.GameType.SURVIVAL;
    }

    public static BlockPos getSpawnCoordinate(@javax.annotation.Nullable ServerWorld world) {
        return world != null ? world.getSpawnPoint() : BlockPos.ZERO;
    }

    public static int getModdedBiomeSize(@javax.annotation.Nullable WorldType worldType, int original) {
        return original;
    }

    public static String getGameRuleString(@javax.annotation.Nullable net.minecraft.world.GameRules rules, String name) {
        return LEGACY_GAME_RULES.containsKey(name) ? String.valueOf(LEGACY_GAME_RULES.get(name)) : "";
    }

    @SuppressWarnings("unchecked")
    public static <T extends Entity> java.util.List<T> getRecursivePassengersByType(@javax.annotation.Nullable Entity entity, @javax.annotation.Nullable Class<T> clazz) {
        java.util.List<T> list = new java.util.ArrayList<>();
        if (entity == null || clazz == null) return list;
        for (Entity p : entity.getRecursivePassengers()) {
            if (clazz.isInstance(p)) list.add((T) p);
        }
        return list;
    }

    @javax.annotation.Nullable
    public static Entity createEntityByID(int id, @javax.annotation.Nullable World world) {
        return null;
    }

    public static int getSkyBlendColour(@javax.annotation.Nullable World world, @javax.annotation.Nullable BlockPos pos) {
        return world != null && pos != null ? world.getBiome(pos).getSkyColor() : 0x78A7FF;
    }

    public static final net.minecraft.loot.LootParameterSet LEGACY_LOOT_PARAMETER_SET =
        new net.minecraft.loot.LootParameterSet.Builder()
            .optional(net.minecraft.loot.LootParameters.THIS_ENTITY)
            .optional(net.minecraft.loot.LootParameters.LAST_DAMAGE_PLAYER)
            .optional(net.minecraft.loot.LootParameters.DAMAGE_SOURCE)
            .optional(net.minecraft.loot.LootParameters.KILLER_ENTITY)
            .optional(net.minecraft.loot.LootParameters.DIRECT_KILLER_ENTITY)
            .optional(net.minecraft.loot.LootParameters.ORIGIN)
            .optional(net.minecraft.loot.LootParameters.BLOCK_STATE)
            .optional(net.minecraft.loot.LootParameters.BLOCK_ENTITY)
            .optional(net.minecraft.loot.LootParameters.TOOL)
            .optional(net.minecraft.loot.LootParameters.EXPLOSION_RADIUS)
            .build();

    @javax.annotation.Nullable
    public static net.minecraft.loot.LootContext createLootContext(
        float luck,
        @javax.annotation.Nullable World world,
        @javax.annotation.Nullable net.minecraft.loot.LootTableManager manager
    ) {
        if (!(world instanceof ServerWorld)) return null;
        return new net.minecraft.loot.LootContext.Builder((ServerWorld) world)
            .withLuck(luck)
            .build(net.minecraft.loot.LootParameterSets.EMPTY);
    }

    public static int fillTankInternal(
        @javax.annotation.Nullable net.minecraftforge.fluids.capability.templates.FluidTank tank,
        @javax.annotation.Nullable net.minecraftforge.fluids.FluidStack stack,
        boolean doFill
    ) {
        if (tank == null || stack == null) return 0;
        return tank.fill(
            stack,
            doFill
                ? net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE
                : net.minecraftforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE
        );
    }

    @javax.annotation.Nullable
    public static AxisAlignedBB getEntityCollisionBox(@javax.annotation.Nullable Entity entity, @javax.annotation.Nullable Entity other) {
        return null;
    }

    public static boolean canMobAttackClass(@javax.annotation.Nullable net.minecraft.entity.MobEntity mob, @javax.annotation.Nullable Class<?> cls) {
        return cls != net.minecraft.entity.monster.GhastEntity.class;
    }

    @javax.annotation.Nullable
    public static AxisAlignedBB getCollisionBox(
        @javax.annotation.Nullable net.minecraft.block.BlockState state,
        @javax.annotation.Nullable net.minecraft.world.IBlockReader world,
        @javax.annotation.Nullable BlockPos pos
    ) {
        if (state == null || world == null || pos == null) return null;
        net.minecraft.util.math.shapes.VoxelShape shape = state.getCollisionShape(world, pos);
        return shape.isEmpty() ? null : shape.getBoundingBox();
    }

    @javax.annotation.Nullable
    public static net.minecraft.loot.LootTableManager getLootTableManager(@javax.annotation.Nullable net.minecraft.loot.LootContext context) {
        if (context == null || context.getWorld() == null || context.getWorld().getServer() == null) return null;
        return context.getWorld().getServer().getLootTableManager();
    }

    public static void setDirectionAndMovement(
        @javax.annotation.Nullable Entity projectile,
        @javax.annotation.Nullable Entity shooter,
        float pitch,
        float yaw,
        float pitchOffset,
        float velocity,
        float inaccuracy
    ) {
        if (projectile == null) return;
        float f = -net.minecraft.util.math.MathHelper.sin(yaw * ((float) Math.PI / 180F)) * net.minecraft.util.math.MathHelper.cos(pitch * ((float) Math.PI / 180F));
        float f1 = -net.minecraft.util.math.MathHelper.sin((pitch + pitchOffset) * ((float) Math.PI / 180F));
        float f2 = net.minecraft.util.math.MathHelper.cos(yaw * ((float) Math.PI / 180F)) * net.minecraft.util.math.MathHelper.cos(pitch * ((float) Math.PI / 180F));
        projectile.setMotion(new net.minecraft.util.math.vector.Vector3d(f * velocity, f1 * velocity, f2 * velocity));
        if (shooter != null) {
            projectile.setMotion(projectile.getMotion().add(shooter.getMotion().x, shooter.isOnGround() ? 0.0D : shooter.getMotion().y, shooter.getMotion().z));
        }
    }

    public static net.minecraft.state.StateContainer<net.minecraft.block.Block, net.minecraft.block.BlockState> createStateContainer(
        Object owner,
        net.minecraft.state.Property<?>... properties
    ) {
        net.minecraft.state.StateContainer.Builder<net.minecraft.block.Block, net.minecraft.block.BlockState> builder =
            new net.minecraft.state.StateContainer.Builder<>((net.minecraft.block.Block) owner);
        addValidProperties(builder, properties);
        return builder.createStateContainer(net.minecraft.block.Block::getDefaultState, net.minecraft.block.BlockState::new);
    }

    public static void addValidProperties(
        net.minecraft.state.StateContainer.Builder<net.minecraft.block.Block, net.minecraft.block.BlockState> builder,
        net.minecraft.state.Property<?>... properties
    ) {
        if (builder == null || properties == null) return;
        for (net.minecraft.state.Property<?> p : properties) {
            if (p != null && p.getAllowedValues().size() > 1) {
                builder.add(p);
            }
        }
    }

    public static <T extends Comparable<T>, V extends T> net.minecraft.block.BlockState withPropertySafe(
        @javax.annotation.Nullable net.minecraft.block.BlockState state,
        @javax.annotation.Nullable net.minecraft.state.Property<T> prop,
        @javax.annotation.Nullable V value
    ) {
        return (state != null && prop != null && value != null && state.hasProperty(prop)) ? state.with(prop, value) : state;
    }

    @javax.annotation.Nullable
    public static <T extends Comparable<T>> T getPropertySafe(
        @javax.annotation.Nullable net.minecraft.block.BlockState state,
        @javax.annotation.Nullable net.minecraft.state.Property<T> prop
    ) {
        if (state != null && prop != null && state.hasProperty(prop)) {
            return state.get(prop);
        }
        if (prop != null && !prop.getAllowedValues().isEmpty()) {
            return prop.getAllowedValues().iterator().next();
        }
        return null;
    }
}
"""
}

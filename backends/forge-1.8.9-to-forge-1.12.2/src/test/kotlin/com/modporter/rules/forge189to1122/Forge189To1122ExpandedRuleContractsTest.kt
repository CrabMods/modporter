package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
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
 * under `docs/rules/contracts/` on `forge-1.8.9-to-forge-1.12.2`.
 *
 * Keeps all compiled SDK JARs under a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles do not break Windows cleanup.
 */
class Forge189To1122ExpandedRuleContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `class-moves and api-rules tables bind all 100 expanded Forge and Minecraft 1_8_9 to 1_12_2 contracts`() {
        val classMoves = loadClassMoves()
        val apiTypeRules = loadApiTypeRules()

        val expectedClassMoves = mapOf(
            "net.minecraftforge.client.model.pipeline.WorldRendererConsumer" to "net.minecraftforge.client.model.pipeline.VertexBufferConsumer",
            "net.minecraftforge.client.model.IModelPart" to "net.minecraftforge.common.model.IModelPart",
            "net.minecraftforge.client.model.IModelState" to "net.minecraftforge.common.model.IModelState",
            "net.minecraftforge.client.model.ITransformation" to "net.minecraftforge.common.model.ITransformation",
            "net.minecraftforge.client.model.animation.AnimationStateMachine" to "net.minecraftforge.common.model.animation.AnimationStateMachine",
            "net.minecraftforge.client.model.animation.Clips" to "net.minecraftforge.common.model.animation.Clips",
            "net.minecraftforge.client.model.animation.Event" to "net.minecraftforge.common.animation.Event",
            "net.minecraftforge.client.model.animation.IClip" to "net.minecraftforge.common.model.animation.IClip",
            "net.minecraftforge.client.model.animation.IEventHandler" to "net.minecraftforge.common.animation.IEventHandler",
            "net.minecraftforge.client.model.animation.IJoint" to "net.minecraftforge.common.model.animation.IJoint",
            "net.minecraftforge.client.model.animation.IJointClip" to "net.minecraftforge.common.model.animation.IJointClip",
            "net.minecraftforge.client.model.animation.ITimeValue" to "net.minecraftforge.common.animation.ITimeValue",
            "net.minecraftforge.client.model.animation.JointClips" to "net.minecraftforge.common.model.animation.JointClips",
            "net.minecraftforge.client.model.animation.TimeValues" to "net.minecraftforge.common.animation.TimeValues",
            "net.minecraftforge.event.entity.player.EntityInteractEvent" to "net.minecraftforge.event.entity.player.PlayerInteractEvent\$EntityInteract",
            "net.minecraftforge.fml.common.registry.GameData" to "net.minecraftforge.registries.GameData",
            "net.minecraftforge.fml.common.registry.ObjectHolderRef" to "net.minecraftforge.registries.ObjectHolderRef",
            "net.minecraftforge.fml.common.registry.ObjectHolderRegistry" to "net.minecraftforge.registries.ObjectHolderRegistry",
            "net.minecraftforge.fml.common.registry.RegistryDelegate" to "net.minecraftforge.registries.RegistryDelegate",
            "net.minecraftforge.server.console.TerminalConsoleAppender" to "net.minecraftforge.server.terminalconsole.TerminalConsoleAppender",
            "net.minecraft.client.audio.SoundEventAccessorComposite" to "net.minecraft.client.audio.Sound",
            "net.minecraft.client.gui.GuiSelectWorld" to "net.minecraft.client.gui.GuiWorldSelection",
            "net.minecraft.client.network.OldServerPinger" to "net.minecraft.client.network.ServerPinger",
            "net.minecraft.client.particle.EntityBlockDustFX" to "net.minecraft.client.particle.ParticleBlockDust",
            "net.minecraft.client.particle.EntityBreakingFX" to "net.minecraft.client.particle.ParticleBreaking",
            "net.minecraft.client.particle.EntityBubbleFX" to "net.minecraft.client.particle.ParticleBubble",
            "net.minecraft.client.particle.EntityCloudFX" to "net.minecraft.client.particle.ParticleCloud",
            "net.minecraft.client.particle.EntityCrit2FX" to "net.minecraft.client.particle.ParticleCrit",
            "net.minecraft.client.particle.EntityDiggingFX" to "net.minecraft.client.particle.ParticleDigging",
            "net.minecraft.client.particle.EntityDropParticleFX" to "net.minecraft.client.particle.ParticleDrip",
            "net.minecraft.client.particle.EntityExplodeFX" to "net.minecraft.client.particle.ParticleExplosion",
            "net.minecraft.client.particle.EntityFlameFX" to "net.minecraft.client.particle.ParticleFlame",
            "net.minecraft.client.particle.EntityHeartFX" to "net.minecraft.client.particle.ParticleHeart",
            "net.minecraft.client.particle.EntityLavaFX" to "net.minecraft.client.particle.ParticleLava",
            "net.minecraft.client.particle.EntityPortalFX" to "net.minecraft.client.particle.ParticlePortal",
            "net.minecraft.client.particle.EntityReddustFX" to "net.minecraft.client.particle.ParticleRedstone",
            "net.minecraft.client.particle.EntitySmokeFX" to "net.minecraft.client.particle.ParticleSmokeNormal",
            "net.minecraft.client.particle.EntitySpellParticleFX" to "net.minecraft.client.particle.ParticleSpell",
            "net.minecraft.client.renderer.block.model.BreakingFour" to "net.minecraft.client.renderer.block.model.BakedQuadRetextured",
            "net.minecraft.client.renderer.entity.ArmorStandRenderer" to "net.minecraft.client.renderer.entity.RenderArmorStand",
            "net.minecraft.client.renderer.texture.IIconCreator" to "net.minecraft.client.renderer.texture.ITextureMapPopulator",
            "net.minecraft.client.renderer.tileentity.RenderEnderCrystal" to "net.minecraft.client.renderer.entity.RenderEnderCrystal",
            "net.minecraft.client.renderer.tileentity.RenderItemFrame" to "net.minecraft.client.renderer.entity.RenderItemFrame",
            "net.minecraft.client.renderer.tileentity.RenderWitherSkull" to "net.minecraft.client.renderer.entity.RenderWitherSkull",
            "net.minecraft.client.resources.data.IMetadataSerializer" to "net.minecraft.client.resources.data.MetadataSerializer",
            "net.minecraft.client.resources.model.BuiltInModel" to "net.minecraft.client.renderer.block.model.BuiltInModel",
            "net.minecraft.client.resources.model.ModelRotation" to "net.minecraft.client.renderer.block.model.ModelRotation",
            "net.minecraft.client.resources.model.WeightedBakedModel" to "net.minecraft.client.renderer.block.model.WeightedBakedModel",
            "net.minecraft.command.IAdminCommand" to "net.minecraft.command.ICommandListener",
            "net.minecraft.command.PlayerSelector" to "net.minecraft.command.EntitySelector",
            "net.minecraft.command.server.CommandBlockLogic" to "net.minecraft.tileentity.CommandBlockBaseLogic",
            "net.minecraft.entity.EntityMinecartCommandBlock" to "net.minecraft.entity.item.EntityMinecartCommandBlock",
            "net.minecraft.entity.ai.EntityAIArrowAttack" to "net.minecraft.entity.ai.EntityAIAttackRanged",
            "net.minecraft.entity.ai.EntityAIAttackOnCollide" to "net.minecraft.entity.ai.EntityAIAttackMelee",
            "net.minecraft.entity.ai.EntityMinecartMobSpawner" to "net.minecraft.entity.item.EntityMinecartMobSpawner",
            "net.minecraft.entity.ai.attributes.BaseAttributeMap" to "net.minecraft.entity.ai.attributes.AbstractAttributeMap",
            "net.minecraft.entity.ai.attributes.ServersideAttributeMap" to "net.minecraft.entity.ai.attributes.AttributeMap",
            "net.minecraft.entity.boss.EntityDragonPart" to "net.minecraft.entity.MultiPartEntityPart",
            "net.minecraft.event.ClickEvent" to "net.minecraft.util.text.event.ClickEvent",
            "net.minecraft.event.HoverEvent" to "net.minecraft.util.text.event.HoverEvent",
            "net.minecraft.inventory.ICrafting" to "net.minecraft.inventory.IContainerListener",
            "net.minecraft.item.ItemEditableBook" to "net.minecraft.item.ItemWrittenBook",
            "net.minecraft.item.ItemReed" to "net.minecraft.item.ItemBlockSpecial",
            "net.minecraft.nbt.NBTBase\$NBTPrimitive" to "net.minecraft.nbt.NBTPrimitive",
            "net.minecraft.profiler.IPlayerUsage" to "net.minecraft.profiler.ISnooperInfo",
            "net.minecraft.profiler.PlayerUsageSnooper" to "net.minecraft.profiler.Snooper",
            "net.minecraft.scoreboard.IScoreObjectiveCriteria" to "net.minecraft.scoreboard.IScoreCriteria",
            "net.minecraft.scoreboard.ScoreDummyCriteria" to "net.minecraft.scoreboard.ScoreCriteria",
            "net.minecraft.server.management.ItemInWorldManager" to "net.minecraft.server.management.PlayerInteractionManager",
            "net.minecraft.server.management.PlayerManager" to "net.minecraft.server.management.PlayerChunkMap",
            "net.minecraft.server.management.ServerConfigurationManager" to "net.minecraft.server.management.PlayerList",
            "net.minecraft.stats.StatFileWriter" to "net.minecraft.stats.StatisticsManager",
            "net.minecraft.util.ChatComponentProcessor" to "net.minecraft.util.text.TextComponentUtils",
            "net.minecraft.util.ChatComponentStyle" to "net.minecraft.util.text.TextComponentBase",
            "net.minecraft.util.IRegistry" to "net.minecraft.util.registry.IRegistry",
            "net.minecraft.util.RegistryNamespaced" to "net.minecraft.util.registry.RegistryNamespaced",
            "net.minecraft.util.RegistrySimple" to "net.minecraft.util.registry.RegistrySimple",
            "net.minecraft.util.Rotations" to "net.minecraft.util.math.Rotations",
            "net.minecraft.util.StatCollector" to "net.minecraft.util.text.translation.I18n",
            "net.minecraft.world.SpawnerAnimals" to "net.minecraft.world.WorldEntitySpawner",
            "net.minecraft.world.WorldSavedData" to "net.minecraft.world.storage.WorldSavedData",
            "net.minecraft.world.WorldSettings\$GameType" to "net.minecraft.world.GameType",
            "net.minecraft.world.biome.BiomeGenForest" to "net.minecraft.world.biome.BiomeForest",
            "net.minecraft.world.biome.BiomeGenPlains" to "net.minecraft.world.biome.BiomePlains",
            "net.minecraft.world.biome.WorldChunkManager" to "net.minecraft.world.biome.BiomeProvider",
            "net.minecraft.world.gen.ChunkProviderGenerate" to "net.minecraft.world.gen.ChunkGeneratorOverworld",
            "net.minecraft.world.gen.ChunkProviderHell" to "net.minecraft.world.gen.ChunkGeneratorHell",
            "net.minecraft.world.gen.ChunkProviderFlat" to "net.minecraft.world.gen.ChunkGeneratorFlat",
            "net.minecraft.world.gen.GeneratorBushFeature" to "net.minecraft.world.gen.feature.WorldGenBush",
            "net.minecraft.world.pathfinder.NodeProcessor" to "net.minecraft.pathfinding.NodeProcessor",
            "net.minecraft.world.storage.SaveFormatComparator" to "net.minecraft.world.storage.WorldSummary",
        )
        val expectedApiRules = mapOf(
            "net.minecraftforge.client.model.IPerspectiveAwareModel\$MapWrapper" to "net.minecraftforge.client.model.PerspectiveMapWrapper",
            "net.minecraftforge.client.model.IRetexturableModel" to "net.minecraftforge.client.model.IModel",
            "net.minecraftforge.event.entity.player.PlayerUseItemEvent\$Start" to "net.minecraftforge.event.entity.living.LivingEntityUseItemEvent\$Start",
            "net.minecraftforge.event.entity.player.PlayerUseItemEvent\$Tick" to "net.minecraftforge.event.entity.living.LivingEntityUseItemEvent\$Tick",
            "net.minecraftforge.event.entity.player.PlayerUseItemEvent\$Stop" to "net.minecraftforge.event.entity.living.LivingEntityUseItemEvent\$Stop",
            "net.minecraftforge.event.entity.player.PlayerUseItemEvent\$Finish" to "net.minecraftforge.event.entity.living.LivingEntityUseItemEvent\$Finish",
            "net.minecraft.inventory.AnimalChest" to "net.minecraft.inventory.ContainerHorseChest",
            "net.minecraft.inventory.IInvBasic" to "net.minecraft.inventory.IInventoryChangedListener",
            "net.minecraft.pathfinding.PathEntity" to "net.minecraft.pathfinding.Path",
        )
        assertEquals(100, expectedClassMoves.size + expectedApiRules.size)
        for ((from, to) in expectedClassMoves) {
            assertEquals(to, classMoves[from], "Expected class-moves binding for $from")
        }
        for ((from, to) in expectedApiRules) {
            assertEquals(to, apiTypeRules[from], "Expected api-rules type binding for $from")
        }
    }

    @Test
    fun `rewrites all 100 expanded 1_8_9 Forge, client, entity, server, and world contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("expanded-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/expanded").createDirectories()

        val forgeFile = pkg.resolve("ForgeModelsAndRegistries.java")
        forgeFile.writeText(
            """
            package com.example.expanded;

            import net.minecraftforge.client.model.IModelPart;
            import net.minecraftforge.client.model.IModelState;
            import net.minecraftforge.client.model.IPerspectiveAwareModel.MapWrapper;
            import net.minecraftforge.client.model.IRetexturableModel;
            import net.minecraftforge.client.model.ITransformation;
            import net.minecraftforge.client.model.animation.AnimationStateMachine;
            import net.minecraftforge.client.model.animation.Clips;
            import net.minecraftforge.client.model.animation.Event;
            import net.minecraftforge.client.model.animation.IClip;
            import net.minecraftforge.client.model.animation.IEventHandler;
            import net.minecraftforge.client.model.animation.IJoint;
            import net.minecraftforge.client.model.animation.IJointClip;
            import net.minecraftforge.client.model.animation.ITimeValue;
            import net.minecraftforge.client.model.animation.JointClips;
            import net.minecraftforge.client.model.animation.TimeValues;
            import net.minecraftforge.client.model.pipeline.WorldRendererConsumer;
            import net.minecraftforge.event.entity.player.EntityInteractEvent;
            import net.minecraftforge.event.entity.player.PlayerUseItemEvent.Finish;
            import net.minecraftforge.event.entity.player.PlayerUseItemEvent.Start;
            import net.minecraftforge.event.entity.player.PlayerUseItemEvent.Stop;
            import net.minecraftforge.event.entity.player.PlayerUseItemEvent.Tick;
            import net.minecraftforge.fml.common.registry.GameData;
            import net.minecraftforge.fml.common.registry.ObjectHolderRef;
            import net.minecraftforge.fml.common.registry.ObjectHolderRegistry;
            import net.minecraftforge.fml.common.registry.RegistryDelegate;
            import net.minecraftforge.server.console.TerminalConsoleAppender;

            public class ForgeModelsAndRegistries {
                public WorldRendererConsumer consumer;
                public IModelPart modelPart;
                public IModelState modelState;
                public ITransformation transformation;
                public AnimationStateMachine asm;
                public Clips clips;
                public Event animEvent;
                public IClip clip;
                public IEventHandler eventHandler;
                public IJoint joint;
                public IJointClip jointClip;
                public ITimeValue timeValue;
                public JointClips jointClips;
                public TimeValues timeValues;
                public EntityInteractEvent entityInteract;
                public GameData gameData;
                public ObjectHolderRef holderRef;
                public ObjectHolderRegistry holderRegistry;
                public RegistryDelegate<?> delegate;
                public TerminalConsoleAppender consoleAppender;
                public MapWrapper mapWrapper;
                public IRetexturableModel retexturable;
                public Start useStart;
                public Tick useTick;
                public Stop useStop;
                public Finish useFinish;
            }
            """.trimIndent() + "\n",
        )

        val clientFile = pkg.resolve("ClientParticlesAndRenderers.java")
        clientFile.writeText(
            """
            package com.example.expanded;

            import net.minecraft.client.audio.SoundEventAccessorComposite;
            import net.minecraft.client.gui.GuiSelectWorld;
            import net.minecraft.client.network.OldServerPinger;
            import net.minecraft.client.particle.EntityBlockDustFX;
            import net.minecraft.client.particle.EntityBreakingFX;
            import net.minecraft.client.particle.EntityBubbleFX;
            import net.minecraft.client.particle.EntityCloudFX;
            import net.minecraft.client.particle.EntityCrit2FX;
            import net.minecraft.client.particle.EntityDiggingFX;
            import net.minecraft.client.particle.EntityDropParticleFX;
            import net.minecraft.client.particle.EntityExplodeFX;
            import net.minecraft.client.particle.EntityFlameFX;
            import net.minecraft.client.particle.EntityHeartFX;
            import net.minecraft.client.particle.EntityLavaFX;
            import net.minecraft.client.particle.EntityPortalFX;
            import net.minecraft.client.particle.EntityReddustFX;
            import net.minecraft.client.particle.EntitySmokeFX;
            import net.minecraft.client.particle.EntitySpellParticleFX;
            import net.minecraft.client.renderer.block.model.BreakingFour;
            import net.minecraft.client.renderer.entity.ArmorStandRenderer;
            import net.minecraft.client.renderer.texture.IIconCreator;
            import net.minecraft.client.renderer.tileentity.RenderEnderCrystal;
            import net.minecraft.client.renderer.tileentity.RenderItemFrame;
            import net.minecraft.client.renderer.tileentity.RenderWitherSkull;
            import net.minecraft.client.resources.data.IMetadataSerializer;
            import net.minecraft.client.resources.model.BuiltInModel;
            import net.minecraft.client.resources.model.ModelRotation;
            import net.minecraft.client.resources.model.WeightedBakedModel;
            import net.minecraft.command.IAdminCommand;
            import net.minecraft.command.PlayerSelector;
            import net.minecraft.command.server.CommandBlockLogic;

            public class ClientParticlesAndRenderers {
                public SoundEventAccessorComposite sound;
                public GuiSelectWorld selectWorld;
                public OldServerPinger serverPinger;
                public EntityBlockDustFX dustFx;
                public EntityBreakingFX breakingFx;
                public EntityBubbleFX bubbleFx;
                public EntityCloudFX cloudFx;
                public EntityCrit2FX critFx;
                public EntityDiggingFX diggingFx;
                public EntityDropParticleFX dripFx;
                public EntityExplodeFX explodeFx;
                public EntityFlameFX flameFx;
                public EntityHeartFX heartFx;
                public EntityLavaFX lavaFx;
                public EntityPortalFX portalFx;
                public EntityReddustFX redstoneFx;
                public EntitySmokeFX smokeFx;
                public EntitySpellParticleFX spellFx;
                public BreakingFour breakingFour;
                public ArmorStandRenderer armorStandRenderer;
                public IIconCreator iconCreator;
                public RenderEnderCrystal enderCrystal;
                public RenderItemFrame itemFrame;
                public RenderWitherSkull witherSkull;
                public IMetadataSerializer metadataSerializer;
                public BuiltInModel builtInModel;
                public ModelRotation modelRotation;
                public WeightedBakedModel weightedBakedModel;
                public IAdminCommand adminCommand;
                public PlayerSelector playerSelector;
                public CommandBlockLogic commandBlockLogic;
            }
            """.trimIndent() + "\n",
        )

        val worldFile = pkg.resolve("EntitiesServerAndWorld.java")
        worldFile.writeText(
            """
            package com.example.expanded;

            import net.minecraft.entity.EntityMinecartCommandBlock;
            import net.minecraft.entity.ai.EntityAIArrowAttack;
            import net.minecraft.entity.ai.EntityAIAttackOnCollide;
            import net.minecraft.entity.ai.EntityMinecartMobSpawner;
            import net.minecraft.entity.ai.attributes.BaseAttributeMap;
            import net.minecraft.entity.ai.attributes.ServersideAttributeMap;
            import net.minecraft.entity.boss.EntityDragonPart;
            import net.minecraft.event.ClickEvent;
            import net.minecraft.event.HoverEvent;
            import net.minecraft.inventory.AnimalChest;
            import net.minecraft.inventory.ICrafting;
            import net.minecraft.inventory.IInvBasic;
            import net.minecraft.item.ItemEditableBook;
            import net.minecraft.item.ItemReed;
            import net.minecraft.nbt.NBTBase.NBTPrimitive;
            import net.minecraft.pathfinding.PathEntity;
            import net.minecraft.profiler.IPlayerUsage;
            import net.minecraft.profiler.PlayerUsageSnooper;
            import net.minecraft.scoreboard.IScoreObjectiveCriteria;
            import net.minecraft.scoreboard.ScoreDummyCriteria;
            import net.minecraft.server.management.ItemInWorldManager;
            import net.minecraft.server.management.PlayerManager;
            import net.minecraft.server.management.ServerConfigurationManager;
            import net.minecraft.stats.StatFileWriter;
            import net.minecraft.util.ChatComponentProcessor;
            import net.minecraft.util.ChatComponentStyle;
            import net.minecraft.util.IRegistry;
            import net.minecraft.util.RegistryNamespaced;
            import net.minecraft.util.RegistrySimple;
            import net.minecraft.util.Rotations;
            import net.minecraft.util.StatCollector;
            import net.minecraft.world.SpawnerAnimals;
            import net.minecraft.world.WorldSavedData;
            import net.minecraft.world.WorldSettings.GameType;
            import net.minecraft.world.biome.BiomeGenForest;
            import net.minecraft.world.biome.BiomeGenPlains;
            import net.minecraft.world.biome.WorldChunkManager;
            import net.minecraft.world.gen.ChunkProviderFlat;
            import net.minecraft.world.gen.ChunkProviderGenerate;
            import net.minecraft.world.gen.ChunkProviderHell;
            import net.minecraft.world.gen.GeneratorBushFeature;
            import net.minecraft.world.pathfinder.NodeProcessor;
            import net.minecraft.world.storage.SaveFormatComparator;

            public class EntitiesServerAndWorld {
                public AnimalChest horseChest;
                public IInvBasic invListener;
                public PathEntity path;
                public EntityMinecartCommandBlock cmdMinecart;
                public EntityAIArrowAttack rangedGoal;
                public EntityAIAttackOnCollide meleeGoal;
                public EntityMinecartMobSpawner spawnerMinecart;
                public BaseAttributeMap baseAttrMap;
                public ServersideAttributeMap attrMap;
                public EntityDragonPart dragonPart;
                public ClickEvent clickEvent;
                public HoverEvent hoverEvent;
                public ICrafting containerListener;
                public ItemEditableBook writtenBook;
                public ItemReed blockSpecial;
                public NBTPrimitive nbtPrimitive;
                public IPlayerUsage snooperInfo;
                public PlayerUsageSnooper snooper;
                public IScoreObjectiveCriteria scoreCriteria;
                public ScoreDummyCriteria dummyCriteria;
                public ItemInWorldManager interactionManager;
                public PlayerManager chunkMap;
                public ServerConfigurationManager playerList;
                public StatFileWriter statsManager;
                public ChatComponentProcessor textUtils;
                public ChatComponentStyle textBase;
                public IRegistry<?, ?> registry;
                public RegistryNamespaced<?, ?> namespacedReg;
                public RegistrySimple<?, ?> simpleReg;
                public Rotations rotations;
                public StatCollector i18n;
                public SpawnerAnimals entitySpawner;
                public WorldSavedData savedData;
                public GameType gameType;
                public BiomeGenForest biomeForest;
                public BiomeGenPlains biomePlains;
                public WorldChunkManager biomeProvider;
                public ChunkProviderGenerate overworldGen;
                public ChunkProviderHell hellGen;
                public ChunkProviderFlat flatGen;
                public GeneratorBushFeature bushGen;
                public NodeProcessor nodeProcessor;
                public SaveFormatComparator worldSummary;
            }
            """.trimIndent() + "\n",
        )

        val result = Forge189To1122TypedApiPass(syntheticSdkPair).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        val forgeAfter = forgeFile.readText()
        assertTrue("net.minecraftforge.client.model.pipeline.VertexBufferConsumer" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.IModelPart" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.IModelState" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.ITransformation" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.animation.AnimationStateMachine" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.animation.Clips" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.animation.Event" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.animation.IClip" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.animation.IEventHandler" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.animation.IJoint" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.animation.IJointClip" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.animation.ITimeValue" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.model.animation.JointClips" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.common.animation.TimeValues" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.event.entity.player.PlayerInteractEvent.EntityInteract" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.registries.GameData" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.registries.ObjectHolderRef" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.registries.ObjectHolderRegistry" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.registries.RegistryDelegate" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.server.terminalconsole.TerminalConsoleAppender" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.client.model.PerspectiveMapWrapper" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.client.model.IModel" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Start" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Tick" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Stop" in forgeAfter, forgeAfter)
        assertTrue("net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish" in forgeAfter, forgeAfter)
        assertFalse("WorldRendererConsumer" in forgeAfter, forgeAfter)
        assertFalse("IRetexturableModel" in forgeAfter, forgeAfter)
        assertFalse("PlayerUseItemEvent" in forgeAfter, forgeAfter)

        val clientAfter = clientFile.readText()
        assertTrue("net.minecraft.client.audio.Sound" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.gui.GuiWorldSelection" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.network.ServerPinger" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleBlockDust" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleBreaking" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleBubble" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleCloud" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleCrit" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleDigging" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleDrip" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleExplosion" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleFlame" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleHeart" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleLava" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticlePortal" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleRedstone" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleSmokeNormal" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.particle.ParticleSpell" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.block.model.BakedQuadRetextured" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.entity.RenderArmorStand" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.texture.ITextureMapPopulator" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.entity.RenderEnderCrystal" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.entity.RenderItemFrame" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.entity.RenderWitherSkull" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.resources.data.MetadataSerializer" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.block.model.BuiltInModel" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.block.model.ModelRotation" in clientAfter, clientAfter)
        assertTrue("net.minecraft.client.renderer.block.model.WeightedBakedModel" in clientAfter, clientAfter)
        assertTrue("net.minecraft.command.ICommandListener" in clientAfter, clientAfter)
        assertTrue("net.minecraft.command.EntitySelector" in clientAfter, clientAfter)
        assertTrue("net.minecraft.tileentity.CommandBlockBaseLogic" in clientAfter, clientAfter)
        assertFalse("EntityFlameFX" in clientAfter, clientAfter)
        assertFalse("BreakingFour" in clientAfter, clientAfter)
        assertFalse("PlayerSelector" in clientAfter, clientAfter)

        val worldAfter = worldFile.readText()
        assertTrue("net.minecraft.inventory.ContainerHorseChest" in worldAfter, worldAfter)
        assertTrue("net.minecraft.inventory.IInventoryChangedListener" in worldAfter, worldAfter)
        assertTrue("net.minecraft.pathfinding.Path" in worldAfter, worldAfter)
        assertTrue("net.minecraft.entity.item.EntityMinecartCommandBlock" in worldAfter, worldAfter)
        assertTrue("net.minecraft.entity.ai.EntityAIAttackRanged" in worldAfter, worldAfter)
        assertTrue("net.minecraft.entity.ai.EntityAIAttackMelee" in worldAfter, worldAfter)
        assertTrue("net.minecraft.entity.item.EntityMinecartMobSpawner" in worldAfter, worldAfter)
        assertTrue("net.minecraft.entity.ai.attributes.AbstractAttributeMap" in worldAfter, worldAfter)
        assertTrue("net.minecraft.entity.ai.attributes.AttributeMap" in worldAfter, worldAfter)
        assertTrue("net.minecraft.entity.MultiPartEntityPart" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.text.event.ClickEvent" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.text.event.HoverEvent" in worldAfter, worldAfter)
        assertTrue("net.minecraft.inventory.IContainerListener" in worldAfter, worldAfter)
        assertTrue("net.minecraft.item.ItemWrittenBook" in worldAfter, worldAfter)
        assertTrue("net.minecraft.item.ItemBlockSpecial" in worldAfter, worldAfter)
        assertTrue("net.minecraft.nbt.NBTPrimitive" in worldAfter, worldAfter)
        assertTrue("net.minecraft.profiler.ISnooperInfo" in worldAfter, worldAfter)
        assertTrue("net.minecraft.profiler.Snooper" in worldAfter, worldAfter)
        assertTrue("net.minecraft.scoreboard.IScoreCriteria" in worldAfter, worldAfter)
        assertTrue("net.minecraft.scoreboard.ScoreCriteria" in worldAfter, worldAfter)
        assertTrue("net.minecraft.server.management.PlayerInteractionManager" in worldAfter, worldAfter)
        assertTrue("net.minecraft.server.management.PlayerChunkMap" in worldAfter, worldAfter)
        assertTrue("net.minecraft.server.management.PlayerList" in worldAfter, worldAfter)
        assertTrue("net.minecraft.stats.StatisticsManager" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.text.TextComponentUtils" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.text.TextComponentBase" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.registry.IRegistry" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.registry.RegistryNamespaced" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.registry.RegistrySimple" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.math.Rotations" in worldAfter, worldAfter)
        assertTrue("net.minecraft.util.text.translation.I18n" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.WorldEntitySpawner" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.storage.WorldSavedData" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.GameType" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.biome.BiomeForest" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.biome.BiomePlains" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.biome.BiomeProvider" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.gen.ChunkGeneratorOverworld" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.gen.ChunkGeneratorHell" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.gen.ChunkGeneratorFlat" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.gen.feature.WorldGenBush" in worldAfter, worldAfter)
        assertTrue("net.minecraft.pathfinding.NodeProcessor" in worldAfter, worldAfter)
        assertTrue("net.minecraft.world.storage.WorldSummary" in worldAfter, worldAfter)
        assertFalse("AnimalChest" in worldAfter, worldAfter)
        assertFalse("PathEntity" in worldAfter, worldAfter)
        assertFalse("WorldChunkManager" in worldAfter, worldAfter)
        assertFalse("ChunkProviderGenerate" in worldAfter, worldAfter)
    }

    @Test
    fun `leaves unrelated custom symbols untouched and explicitly refuses missing SDK pair`() {
        val modDir = temp.resolve("expanded-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        customPkg.resolve("GameData.java").writeText("package com.example.custom; public class GameData {}\n")
        customPkg.resolve("EntityFlameFX.java").writeText("package com.example.custom; public class EntityFlameFX {}\n")
        customPkg.resolve("EntityAIArrowAttack.java").writeText("package com.example.custom; public class EntityAIArrowAttack {}\n")
        customPkg.resolve("ItemEditableBook.java").writeText("package com.example.custom; public class ItemEditableBook {}\n")
        customPkg.resolve("PlayerManager.java").writeText("package com.example.custom; public class PlayerManager {}\n")
        customPkg.resolve("ServerConfigurationManager.java").writeText("package com.example.custom; public class ServerConfigurationManager {}\n")
        customPkg.resolve("StatCollector.java").writeText("package com.example.custom; public class StatCollector {}\n")
        customPkg.resolve("WorldChunkManager.java").writeText("package com.example.custom; public class WorldChunkManager {}\n")
        customPkg.resolve("ChunkProviderGenerate.java").writeText("package com.example.custom; public class ChunkProviderGenerate {}\n")
        customPkg.resolve("AnimalChest.java").writeText("package com.example.custom; public class AnimalChest {}\n")
        customPkg.resolve("PathEntity.java").writeText("package com.example.custom; public class PathEntity {}\n")
        customPkg.resolve("NodeProcessor.java").writeText("package com.example.custom; public class NodeProcessor {}\n")

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("UnrelatedExpanded.java")
        unrelatedFile.writeText(
            """
            package com.example.use;

            import com.example.custom.AnimalChest;
            import com.example.custom.ChunkProviderGenerate;
            import com.example.custom.EntityAIArrowAttack;
            import com.example.custom.EntityFlameFX;
            import com.example.custom.GameData;
            import com.example.custom.ItemEditableBook;
            import com.example.custom.NodeProcessor;
            import com.example.custom.PathEntity;
            import com.example.custom.PlayerManager;
            import com.example.custom.ServerConfigurationManager;
            import com.example.custom.StatCollector;
            import com.example.custom.WorldChunkManager;

            public class UnrelatedExpanded {
                public GameData gameData;
                public EntityFlameFX flame;
                public EntityAIArrowAttack ranged;
                public ItemEditableBook book;
                public PlayerManager players;
                public ServerConfigurationManager config;
                public StatCollector stats;
                public WorldChunkManager biomes;
                public ChunkProviderGenerate gen;
                public AnimalChest chest;
                public PathEntity path;
                public NodeProcessor node;
            }
            """.trimIndent() + "\n",
        )

        val result = Forge189To1122TypedApiPass(syntheticSdkPair).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        val unrelated = unrelatedFile.readText()
        assertTrue("import com.example.custom.GameData;" in unrelated, unrelated)
        assertTrue("import com.example.custom.EntityFlameFX;" in unrelated, unrelated)
        assertTrue("import com.example.custom.EntityAIArrowAttack;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ItemEditableBook;" in unrelated, unrelated)
        assertTrue("import com.example.custom.PlayerManager;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ServerConfigurationManager;" in unrelated, unrelated)
        assertTrue("import com.example.custom.StatCollector;" in unrelated, unrelated)
        assertTrue("import com.example.custom.WorldChunkManager;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ChunkProviderGenerate;" in unrelated, unrelated)
        assertTrue("import com.example.custom.AnimalChest;" in unrelated, unrelated)
        assertTrue("import com.example.custom.PathEntity;" in unrelated, unrelated)
        assertTrue("import com.example.custom.NodeProcessor;" in unrelated, unrelated)
        assertFalse("net.minecraftforge.registries.GameData" in unrelated, unrelated)
        assertFalse("ParticleFlame" in unrelated, unrelated)
        assertFalse("EntityAIAttackRanged" in unrelated, unrelated)
        assertFalse("ItemWrittenBook" in unrelated, unrelated)
        assertFalse("PlayerChunkMap" in unrelated, unrelated)
        assertFalse("PlayerList" in unrelated, unrelated)
        assertFalse("BiomeProvider" in unrelated, unrelated)
        assertFalse("ChunkGeneratorOverworld" in unrelated, unrelated)
        assertFalse("ContainerHorseChest" in unrelated, unrelated)
        assertFalse("net.minecraft.pathfinding.Path" in unrelated, unrelated)

        val missingSdkDir = temp.resolve("expanded-missing-sdk").createDirectories()
        val missingPkg = missingSdkDir.resolve("src/main/java/com/example/missing").createDirectories()
        val missingFile = missingPkg.resolve("MissingSdkSample.java")
        val before = "package com.example.missing;\nimport net.minecraft.world.biome.WorldChunkManager;\npublic class MissingSdkSample { public WorldChunkManager mgr; }\n"
        missingFile.writeText(before)
        val missingRes = Forge189To1122TypedApiPass(null).apply(missingSdkDir)
        assertTrue(missingRes.errors.isNotEmpty(), "Missing SDK pair must fail explicitly")
        assertEquals(before, missingFile.readText())
    }

    companion object {
        // Forge189TypedEngine holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f189-expanded-contracts-sdk-").also { it.toFile().deleteOnExit() }

        private fun loadClassMoves(): Map<String, String> {
            val stream = requireNotNull(
                Forge189To1122TypedApiPass::class.java.getResourceAsStream("/routes/forge189to1122/forge189-1122-class-moves.tsv"),
            )
            return stream.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .associate { line ->
                    val parts = line.split('\t')
                    require(parts.size == 2) { "Expected 2 columns: $line" }
                    parts[0] to parts[1]
                }
        }

        private fun loadApiTypeRules(): Map<String, String> {
            val stream = requireNotNull(
                Forge189To1122TypedApiPass::class.java.getResourceAsStream("/routes/forge189to1122/forge189-1122-api.rules"),
            )
            val lines = stream.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }.lines()
            val map = LinkedHashMap<String, String>()
            var i = 0
            while (i < lines.size) {
                val line = lines[i].trim()
                if (line.startsWith("== type ")) {
                    val key = line.removePrefix("== type ").trim().substringBefore(' ')
                    val body = lines.getOrNull(i + 1)?.trim().orEmpty()
                    if (body.isNotEmpty()) map[key] = body
                }
                i++
            }
            return map
        }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcJar = compileStubJar(
                dir.resolve("src-1.8.9"),
                dir.resolve("forge-1.8.9.jar"),
                mapOf(
                    "net/minecraftforge/client/model/pipeline/WorldRendererConsumer.java" to "package net.minecraftforge.client.model.pipeline; public class WorldRendererConsumer {}",
                    "net/minecraftforge/client/model/IModelPart.java" to "package net.minecraftforge.client.model; public interface IModelPart {}",
                    "net/minecraftforge/client/model/IModelState.java" to "package net.minecraftforge.client.model; public interface IModelState {}",
                    "net/minecraftforge/client/model/ITransformation.java" to "package net.minecraftforge.client.model; public interface ITransformation {}",
                    "net/minecraftforge/client/model/IPerspectiveAwareModel.java" to "package net.minecraftforge.client.model; public interface IPerspectiveAwareModel { public static class MapWrapper {} }",
                    "net/minecraftforge/client/model/IRetexturableModel.java" to "package net.minecraftforge.client.model; public interface IRetexturableModel {}",
                    "net/minecraftforge/client/model/animation/AnimationStateMachine.java" to "package net.minecraftforge.client.model.animation; public class AnimationStateMachine {}",
                    "net/minecraftforge/client/model/animation/Clips.java" to "package net.minecraftforge.client.model.animation; public class Clips {}",
                    "net/minecraftforge/client/model/animation/Event.java" to "package net.minecraftforge.client.model.animation; public class Event {}",
                    "net/minecraftforge/client/model/animation/IClip.java" to "package net.minecraftforge.client.model.animation; public interface IClip {}",
                    "net/minecraftforge/client/model/animation/IEventHandler.java" to "package net.minecraftforge.client.model.animation; public interface IEventHandler {}",
                    "net/minecraftforge/client/model/animation/IJoint.java" to "package net.minecraftforge.client.model.animation; public interface IJoint {}",
                    "net/minecraftforge/client/model/animation/IJointClip.java" to "package net.minecraftforge.client.model.animation; public interface IJointClip {}",
                    "net/minecraftforge/client/model/animation/ITimeValue.java" to "package net.minecraftforge.client.model.animation; public interface ITimeValue {}",
                    "net/minecraftforge/client/model/animation/JointClips.java" to "package net.minecraftforge.client.model.animation; public class JointClips {}",
                    "net/minecraftforge/client/model/animation/TimeValues.java" to "package net.minecraftforge.client.model.animation; public class TimeValues {}",
                    "net/minecraftforge/event/entity/player/EntityInteractEvent.java" to "package net.minecraftforge.event.entity.player; public class EntityInteractEvent {}",
                    "net/minecraftforge/event/entity/player/PlayerUseItemEvent.java" to "package net.minecraftforge.event.entity.player; public class PlayerUseItemEvent { public static class Start {} public static class Tick {} public static class Stop {} public static class Finish {} }",
                    "net/minecraftforge/fml/common/registry/GameData.java" to "package net.minecraftforge.fml.common.registry; public class GameData {}",
                    "net/minecraftforge/fml/common/registry/ObjectHolderRef.java" to "package net.minecraftforge.fml.common.registry; public class ObjectHolderRef {}",
                    "net/minecraftforge/fml/common/registry/ObjectHolderRegistry.java" to "package net.minecraftforge.fml.common.registry; public enum ObjectHolderRegistry { INSTANCE }",
                    "net/minecraftforge/fml/common/registry/RegistryDelegate.java" to "package net.minecraftforge.fml.common.registry; public interface RegistryDelegate<T> {}",
                    "net/minecraftforge/server/console/TerminalConsoleAppender.java" to "package net.minecraftforge.server.console; public class TerminalConsoleAppender {}",
                    "net/minecraft/client/audio/SoundEventAccessorComposite.java" to "package net.minecraft.client.audio; public class SoundEventAccessorComposite {}",
                    "net/minecraft/client/gui/GuiSelectWorld.java" to "package net.minecraft.client.gui; public class GuiSelectWorld {}",
                    "net/minecraft/client/network/OldServerPinger.java" to "package net.minecraft.client.network; public class OldServerPinger {}",
                    "net/minecraft/client/particle/EntityBlockDustFX.java" to "package net.minecraft.client.particle; public class EntityBlockDustFX {}",
                    "net/minecraft/client/particle/EntityBreakingFX.java" to "package net.minecraft.client.particle; public class EntityBreakingFX {}",
                    "net/minecraft/client/particle/EntityBubbleFX.java" to "package net.minecraft.client.particle; public class EntityBubbleFX {}",
                    "net/minecraft/client/particle/EntityCloudFX.java" to "package net.minecraft.client.particle; public class EntityCloudFX {}",
                    "net/minecraft/client/particle/EntityCrit2FX.java" to "package net.minecraft.client.particle; public class EntityCrit2FX {}",
                    "net/minecraft/client/particle/EntityDiggingFX.java" to "package net.minecraft.client.particle; public class EntityDiggingFX {}",
                    "net/minecraft/client/particle/EntityDropParticleFX.java" to "package net.minecraft.client.particle; public class EntityDropParticleFX {}",
                    "net/minecraft/client/particle/EntityExplodeFX.java" to "package net.minecraft.client.particle; public class EntityExplodeFX {}",
                    "net/minecraft/client/particle/EntityFlameFX.java" to "package net.minecraft.client.particle; public class EntityFlameFX {}",
                    "net/minecraft/client/particle/EntityHeartFX.java" to "package net.minecraft.client.particle; public class EntityHeartFX {}",
                    "net/minecraft/client/particle/EntityLavaFX.java" to "package net.minecraft.client.particle; public class EntityLavaFX {}",
                    "net/minecraft/client/particle/EntityPortalFX.java" to "package net.minecraft.client.particle; public class EntityPortalFX {}",
                    "net/minecraft/client/particle/EntityReddustFX.java" to "package net.minecraft.client.particle; public class EntityReddustFX {}",
                    "net/minecraft/client/particle/EntitySmokeFX.java" to "package net.minecraft.client.particle; public class EntitySmokeFX {}",
                    "net/minecraft/client/particle/EntitySpellParticleFX.java" to "package net.minecraft.client.particle; public class EntitySpellParticleFX {}",
                    "net/minecraft/client/renderer/block/model/BreakingFour.java" to "package net.minecraft.client.renderer.block.model; public class BreakingFour {}",
                    "net/minecraft/client/renderer/entity/ArmorStandRenderer.java" to "package net.minecraft.client.renderer.entity; public class ArmorStandRenderer {}",
                    "net/minecraft/client/renderer/texture/IIconCreator.java" to "package net.minecraft.client.renderer.texture; public interface IIconCreator {}",
                    "net/minecraft/client/renderer/tileentity/RenderEnderCrystal.java" to "package net.minecraft.client.renderer.tileentity; public class RenderEnderCrystal {}",
                    "net/minecraft/client/renderer/tileentity/RenderItemFrame.java" to "package net.minecraft.client.renderer.tileentity; public class RenderItemFrame {}",
                    "net/minecraft/client/renderer/tileentity/RenderWitherSkull.java" to "package net.minecraft.client.renderer.tileentity; public class RenderWitherSkull {}",
                    "net/minecraft/client/resources/data/IMetadataSerializer.java" to "package net.minecraft.client.resources.data; public class IMetadataSerializer {}",
                    "net/minecraft/client/resources/model/BuiltInModel.java" to "package net.minecraft.client.resources.model; public class BuiltInModel {}",
                    "net/minecraft/client/resources/model/ModelRotation.java" to "package net.minecraft.client.resources.model; public enum ModelRotation { X0_Y0 }",
                    "net/minecraft/client/resources/model/WeightedBakedModel.java" to "package net.minecraft.client.resources.model; public class WeightedBakedModel {}",
                    "net/minecraft/command/IAdminCommand.java" to "package net.minecraft.command; public interface IAdminCommand {}",
                    "net/minecraft/command/PlayerSelector.java" to "package net.minecraft.command; public class PlayerSelector {}",
                    "net/minecraft/command/server/CommandBlockLogic.java" to "package net.minecraft.command.server; public abstract class CommandBlockLogic {}",
                    "net/minecraft/entity/EntityMinecartCommandBlock.java" to "package net.minecraft.entity; public class EntityMinecartCommandBlock {}",
                    "net/minecraft/entity/ai/EntityAIArrowAttack.java" to "package net.minecraft.entity.ai; public class EntityAIArrowAttack {}",
                    "net/minecraft/entity/ai/EntityAIAttackOnCollide.java" to "package net.minecraft.entity.ai; public class EntityAIAttackOnCollide {}",
                    "net/minecraft/entity/ai/EntityMinecartMobSpawner.java" to "package net.minecraft.entity.ai; public class EntityMinecartMobSpawner {}",
                    "net/minecraft/entity/ai/attributes/BaseAttributeMap.java" to "package net.minecraft.entity.ai.attributes; public abstract class BaseAttributeMap {}",
                    "net/minecraft/entity/ai/attributes/ServersideAttributeMap.java" to "package net.minecraft.entity.ai.attributes; public class ServersideAttributeMap {}",
                    "net/minecraft/entity/boss/EntityDragonPart.java" to "package net.minecraft.entity.boss; public class EntityDragonPart {}",
                    "net/minecraft/event/ClickEvent.java" to "package net.minecraft.event; public class ClickEvent {}",
                    "net/minecraft/event/HoverEvent.java" to "package net.minecraft.event; public class HoverEvent {}",
                    "net/minecraft/inventory/AnimalChest.java" to "package net.minecraft.inventory; public class AnimalChest {}",
                    "net/minecraft/inventory/ICrafting.java" to "package net.minecraft.inventory; public interface ICrafting {}",
                    "net/minecraft/inventory/IInvBasic.java" to "package net.minecraft.inventory; public interface IInvBasic {}",
                    "net/minecraft/item/ItemEditableBook.java" to "package net.minecraft.item; public class ItemEditableBook {}",
                    "net/minecraft/item/ItemReed.java" to "package net.minecraft.item; public class ItemReed {}",
                    "net/minecraft/nbt/NBTBase.java" to "package net.minecraft.nbt; public abstract class NBTBase { public abstract static class NBTPrimitive {} }",
                    "net/minecraft/pathfinding/PathEntity.java" to "package net.minecraft.pathfinding; public class PathEntity {}",
                    "net/minecraft/profiler/IPlayerUsage.java" to "package net.minecraft.profiler; public interface IPlayerUsage {}",
                    "net/minecraft/profiler/PlayerUsageSnooper.java" to "package net.minecraft.profiler; public class PlayerUsageSnooper {}",
                    "net/minecraft/scoreboard/IScoreObjectiveCriteria.java" to "package net.minecraft.scoreboard; public interface IScoreObjectiveCriteria {}",
                    "net/minecraft/scoreboard/ScoreDummyCriteria.java" to "package net.minecraft.scoreboard; public class ScoreDummyCriteria {}",
                    "net/minecraft/server/management/ItemInWorldManager.java" to "package net.minecraft.server.management; public class ItemInWorldManager {}",
                    "net/minecraft/server/management/PlayerManager.java" to "package net.minecraft.server.management; public class PlayerManager {}",
                    "net/minecraft/server/management/ServerConfigurationManager.java" to "package net.minecraft.server.management; public abstract class ServerConfigurationManager {}",
                    "net/minecraft/stats/StatFileWriter.java" to "package net.minecraft.stats; public class StatFileWriter {}",
                    "net/minecraft/util/ChatComponentProcessor.java" to "package net.minecraft.util; public class ChatComponentProcessor {}",
                    "net/minecraft/util/ChatComponentStyle.java" to "package net.minecraft.util; public abstract class ChatComponentStyle {}",
                    "net/minecraft/util/IRegistry.java" to "package net.minecraft.util; public interface IRegistry<K, V> {}",
                    "net/minecraft/util/RegistryNamespaced.java" to "package net.minecraft.util; public class RegistryNamespaced<K, V> {}",
                    "net/minecraft/util/RegistrySimple.java" to "package net.minecraft.util; public class RegistrySimple<K, V> {}",
                    "net/minecraft/util/Rotations.java" to "package net.minecraft.util; public class Rotations {}",
                    "net/minecraft/util/StatCollector.java" to "package net.minecraft.util; public class StatCollector {}",
                    "net/minecraft/world/SpawnerAnimals.java" to "package net.minecraft.world; public class SpawnerAnimals {}",
                    "net/minecraft/world/WorldSavedData.java" to "package net.minecraft.world; public abstract class WorldSavedData {}",
                    "net/minecraft/world/WorldSettings.java" to "package net.minecraft.world; public class WorldSettings { public enum GameType { SURVIVAL } }",
                    "net/minecraft/world/biome/BiomeGenForest.java" to "package net.minecraft.world.biome; public class BiomeGenForest {}",
                    "net/minecraft/world/biome/BiomeGenPlains.java" to "package net.minecraft.world.biome; public class BiomeGenPlains {}",
                    "net/minecraft/world/biome/WorldChunkManager.java" to "package net.minecraft.world.biome; public class WorldChunkManager {}",
                    "net/minecraft/world/gen/ChunkProviderGenerate.java" to "package net.minecraft.world.gen; public class ChunkProviderGenerate {}",
                    "net/minecraft/world/gen/ChunkProviderHell.java" to "package net.minecraft.world.gen; public class ChunkProviderHell {}",
                    "net/minecraft/world/gen/ChunkProviderFlat.java" to "package net.minecraft.world.gen; public class ChunkProviderFlat {}",
                    "net/minecraft/world/gen/GeneratorBushFeature.java" to "package net.minecraft.world.gen; public class GeneratorBushFeature {}",
                    "net/minecraft/world/pathfinder/NodeProcessor.java" to "package net.minecraft.world.pathfinder; public abstract class NodeProcessor {}",
                    "net/minecraft/world/storage/SaveFormatComparator.java" to "package net.minecraft.world.storage; public class SaveFormatComparator {}",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.12.2"),
                dir.resolve("forge-1.12.2.jar"),
                mapOf(
                    "net/minecraftforge/client/model/pipeline/VertexBufferConsumer.java" to "package net.minecraftforge.client.model.pipeline; public class VertexBufferConsumer {}",
                    "net/minecraftforge/common/model/IModelPart.java" to "package net.minecraftforge.common.model; public interface IModelPart {}",
                    "net/minecraftforge/common/model/IModelState.java" to "package net.minecraftforge.common.model; public interface IModelState {}",
                    "net/minecraftforge/common/model/ITransformation.java" to "package net.minecraftforge.common.model; public interface ITransformation {}",
                    "net/minecraftforge/client/model/PerspectiveMapWrapper.java" to "package net.minecraftforge.client.model; public class PerspectiveMapWrapper {}",
                    "net/minecraftforge/client/model/IModel.java" to "package net.minecraftforge.client.model; public interface IModel {}",
                    "net/minecraftforge/common/model/animation/AnimationStateMachine.java" to "package net.minecraftforge.common.model.animation; public class AnimationStateMachine {}",
                    "net/minecraftforge/common/model/animation/Clips.java" to "package net.minecraftforge.common.model.animation; public class Clips {}",
                    "net/minecraftforge/common/animation/Event.java" to "package net.minecraftforge.common.animation; public class Event {}",
                    "net/minecraftforge/common/model/animation/IClip.java" to "package net.minecraftforge.common.model.animation; public interface IClip {}",
                    "net/minecraftforge/common/animation/IEventHandler.java" to "package net.minecraftforge.common.animation; public interface IEventHandler {}",
                    "net/minecraftforge/common/model/animation/IJoint.java" to "package net.minecraftforge.common.model.animation; public interface IJoint {}",
                    "net/minecraftforge/common/model/animation/IJointClip.java" to "package net.minecraftforge.common.model.animation; public interface IJointClip {}",
                    "net/minecraftforge/common/animation/ITimeValue.java" to "package net.minecraftforge.common.animation; public interface ITimeValue {}",
                    "net/minecraftforge/common/model/animation/JointClips.java" to "package net.minecraftforge.common.model.animation; public class JointClips {}",
                    "net/minecraftforge/common/animation/TimeValues.java" to "package net.minecraftforge.common.animation; public class TimeValues {}",
                    "net/minecraftforge/event/entity/player/PlayerInteractEvent.java" to "package net.minecraftforge.event.entity.player; public class PlayerInteractEvent { public static class EntityInteract {} }",
                    "net/minecraftforge/event/entity/living/LivingEntityUseItemEvent.java" to "package net.minecraftforge.event.entity.living; public class LivingEntityUseItemEvent { public static class Start {} public static class Tick {} public static class Stop {} public static class Finish {} }",
                    "net/minecraftforge/registries/GameData.java" to "package net.minecraftforge.registries; public class GameData {}",
                    "net/minecraftforge/registries/ObjectHolderRef.java" to "package net.minecraftforge.registries; public class ObjectHolderRef {}",
                    "net/minecraftforge/registries/ObjectHolderRegistry.java" to "package net.minecraftforge.registries; public enum ObjectHolderRegistry { INSTANCE }",
                    "net/minecraftforge/registries/RegistryDelegate.java" to "package net.minecraftforge.registries; public interface RegistryDelegate<T> {}",
                    "net/minecraftforge/server/terminalconsole/TerminalConsoleAppender.java" to "package net.minecraftforge.server.terminalconsole; public class TerminalConsoleAppender {}",
                    "net/minecraft/client/audio/Sound.java" to "package net.minecraft.client.audio; public class Sound {}",
                    "net/minecraft/client/gui/GuiWorldSelection.java" to "package net.minecraft.client.gui; public class GuiWorldSelection {}",
                    "net/minecraft/client/network/ServerPinger.java" to "package net.minecraft.client.network; public class ServerPinger {}",
                    "net/minecraft/client/particle/ParticleBlockDust.java" to "package net.minecraft.client.particle; public class ParticleBlockDust {}",
                    "net/minecraft/client/particle/ParticleBreaking.java" to "package net.minecraft.client.particle; public class ParticleBreaking {}",
                    "net/minecraft/client/particle/ParticleBubble.java" to "package net.minecraft.client.particle; public class ParticleBubble {}",
                    "net/minecraft/client/particle/ParticleCloud.java" to "package net.minecraft.client.particle; public class ParticleCloud {}",
                    "net/minecraft/client/particle/ParticleCrit.java" to "package net.minecraft.client.particle; public class ParticleCrit {}",
                    "net/minecraft/client/particle/ParticleDigging.java" to "package net.minecraft.client.particle; public class ParticleDigging {}",
                    "net/minecraft/client/particle/ParticleDrip.java" to "package net.minecraft.client.particle; public class ParticleDrip {}",
                    "net/minecraft/client/particle/ParticleExplosion.java" to "package net.minecraft.client.particle; public class ParticleExplosion {}",
                    "net/minecraft/client/particle/ParticleFlame.java" to "package net.minecraft.client.particle; public class ParticleFlame {}",
                    "net/minecraft/client/particle/ParticleHeart.java" to "package net.minecraft.client.particle; public class ParticleHeart {}",
                    "net/minecraft/client/particle/ParticleLava.java" to "package net.minecraft.client.particle; public class ParticleLava {}",
                    "net/minecraft/client/particle/ParticlePortal.java" to "package net.minecraft.client.particle; public class ParticlePortal {}",
                    "net/minecraft/client/particle/ParticleRedstone.java" to "package net.minecraft.client.particle; public class ParticleRedstone {}",
                    "net/minecraft/client/particle/ParticleSmokeNormal.java" to "package net.minecraft.client.particle; public class ParticleSmokeNormal {}",
                    "net/minecraft/client/particle/ParticleSpell.java" to "package net.minecraft.client.particle; public class ParticleSpell {}",
                    "net/minecraft/client/renderer/block/model/BakedQuadRetextured.java" to "package net.minecraft.client.renderer.block.model; public class BakedQuadRetextured {}",
                    "net/minecraft/client/renderer/entity/RenderArmorStand.java" to "package net.minecraft.client.renderer.entity; public class RenderArmorStand {}",
                    "net/minecraft/client/renderer/texture/ITextureMapPopulator.java" to "package net.minecraft.client.renderer.texture; public interface ITextureMapPopulator {}",
                    "net/minecraft/client/renderer/entity/RenderEnderCrystal.java" to "package net.minecraft.client.renderer.entity; public class RenderEnderCrystal {}",
                    "net/minecraft/client/renderer/entity/RenderItemFrame.java" to "package net.minecraft.client.renderer.entity; public class RenderItemFrame {}",
                    "net/minecraft/client/renderer/entity/RenderWitherSkull.java" to "package net.minecraft.client.renderer.entity; public class RenderWitherSkull {}",
                    "net/minecraft/client/resources/data/MetadataSerializer.java" to "package net.minecraft.client.resources.data; public class MetadataSerializer {}",
                    "net/minecraft/client/renderer/block/model/BuiltInModel.java" to "package net.minecraft.client.renderer.block.model; public class BuiltInModel {}",
                    "net/minecraft/client/renderer/block/model/ModelRotation.java" to "package net.minecraft.client.renderer.block.model; public enum ModelRotation { X0_Y0 }",
                    "net/minecraft/client/renderer/block/model/WeightedBakedModel.java" to "package net.minecraft.client.renderer.block.model; public class WeightedBakedModel {}",
                    "net/minecraft/command/ICommandListener.java" to "package net.minecraft.command; public interface ICommandListener {}",
                    "net/minecraft/command/EntitySelector.java" to "package net.minecraft.command; public class EntitySelector {}",
                    "net/minecraft/tileentity/CommandBlockBaseLogic.java" to "package net.minecraft.tileentity; public abstract class CommandBlockBaseLogic {}",
                    "net/minecraft/entity/item/EntityMinecartCommandBlock.java" to "package net.minecraft.entity.item; public class EntityMinecartCommandBlock {}",
                    "net/minecraft/entity/ai/EntityAIAttackRanged.java" to "package net.minecraft.entity.ai; public class EntityAIAttackRanged {}",
                    "net/minecraft/entity/ai/EntityAIAttackMelee.java" to "package net.minecraft.entity.ai; public class EntityAIAttackMelee {}",
                    "net/minecraft/entity/item/EntityMinecartMobSpawner.java" to "package net.minecraft.entity.item; public class EntityMinecartMobSpawner {}",
                    "net/minecraft/entity/ai/attributes/AbstractAttributeMap.java" to "package net.minecraft.entity.ai.attributes; public abstract class AbstractAttributeMap {}",
                    "net/minecraft/entity/ai/attributes/AttributeMap.java" to "package net.minecraft.entity.ai.attributes; public class AttributeMap {}",
                    "net/minecraft/entity/MultiPartEntityPart.java" to "package net.minecraft.entity; public class MultiPartEntityPart {}",
                    "net/minecraft/util/text/event/ClickEvent.java" to "package net.minecraft.util.text.event; public class ClickEvent {}",
                    "net/minecraft/util/text/event/HoverEvent.java" to "package net.minecraft.util.text.event; public class HoverEvent {}",
                    "net/minecraft/inventory/ContainerHorseChest.java" to "package net.minecraft.inventory; public class ContainerHorseChest {}",
                    "net/minecraft/inventory/IContainerListener.java" to "package net.minecraft.inventory; public interface IContainerListener {}",
                    "net/minecraft/inventory/IInventoryChangedListener.java" to "package net.minecraft.inventory; public interface IInventoryChangedListener {}",
                    "net/minecraft/item/ItemWrittenBook.java" to "package net.minecraft.item; public class ItemWrittenBook {}",
                    "net/minecraft/item/ItemBlockSpecial.java" to "package net.minecraft.item; public class ItemBlockSpecial {}",
                    "net/minecraft/nbt/NBTPrimitive.java" to "package net.minecraft.nbt; public abstract class NBTPrimitive {}",
                    "net/minecraft/pathfinding/Path.java" to "package net.minecraft.pathfinding; public class Path {}",
                    "net/minecraft/profiler/ISnooperInfo.java" to "package net.minecraft.profiler; public interface ISnooperInfo {}",
                    "net/minecraft/profiler/Snooper.java" to "package net.minecraft.profiler; public class Snooper {}",
                    "net/minecraft/scoreboard/IScoreCriteria.java" to "package net.minecraft.scoreboard; public interface IScoreCriteria {}",
                    "net/minecraft/scoreboard/ScoreCriteria.java" to "package net.minecraft.scoreboard; public class ScoreCriteria {}",
                    "net/minecraft/server/management/PlayerInteractionManager.java" to "package net.minecraft.server.management; public class PlayerInteractionManager {}",
                    "net/minecraft/server/management/PlayerChunkMap.java" to "package net.minecraft.server.management; public class PlayerChunkMap {}",
                    "net/minecraft/server/management/PlayerList.java" to "package net.minecraft.server.management; public abstract class PlayerList {}",
                    "net/minecraft/stats/StatisticsManager.java" to "package net.minecraft.stats; public class StatisticsManager {}",
                    "net/minecraft/util/text/TextComponentUtils.java" to "package net.minecraft.util.text; public class TextComponentUtils {}",
                    "net/minecraft/util/text/TextComponentBase.java" to "package net.minecraft.util.text; public abstract class TextComponentBase {}",
                    "net/minecraft/util/registry/IRegistry.java" to "package net.minecraft.util.registry; public interface IRegistry<K, V> {}",
                    "net/minecraft/util/registry/RegistryNamespaced.java" to "package net.minecraft.util.registry; public class RegistryNamespaced<K, V> {}",
                    "net/minecraft/util/registry/RegistrySimple.java" to "package net.minecraft.util.registry; public class RegistrySimple<K, V> {}",
                    "net/minecraft/util/math/Rotations.java" to "package net.minecraft.util.math; public class Rotations {}",
                    "net/minecraft/util/text/translation/I18n.java" to "package net.minecraft.util.text.translation; public class I18n {}",
                    "net/minecraft/world/WorldEntitySpawner.java" to "package net.minecraft.world; public class WorldEntitySpawner {}",
                    "net/minecraft/world/storage/WorldSavedData.java" to "package net.minecraft.world.storage; public abstract class WorldSavedData {}",
                    "net/minecraft/world/GameType.java" to "package net.minecraft.world; public enum GameType { SURVIVAL }",
                    "net/minecraft/world/biome/BiomeForest.java" to "package net.minecraft.world.biome; public class BiomeForest {}",
                    "net/minecraft/world/biome/BiomePlains.java" to "package net.minecraft.world.biome; public class BiomePlains {}",
                    "net/minecraft/world/biome/BiomeProvider.java" to "package net.minecraft.world.biome; public class BiomeProvider {}",
                    "net/minecraft/world/gen/ChunkGeneratorOverworld.java" to "package net.minecraft.world.gen; public class ChunkGeneratorOverworld {}",
                    "net/minecraft/world/gen/ChunkGeneratorHell.java" to "package net.minecraft.world.gen; public class ChunkGeneratorHell {}",
                    "net/minecraft/world/gen/ChunkGeneratorFlat.java" to "package net.minecraft.world.gen; public class ChunkGeneratorFlat {}",
                    "net/minecraft/world/gen/feature/WorldGenBush.java" to "package net.minecraft.world.gen.feature; public class WorldGenBush {}",
                    "net/minecraft/pathfinding/NodeProcessor.java" to "package net.minecraft.pathfinding; public abstract class NodeProcessor {}",
                    "net/minecraft/world/storage/WorldSummary.java" to "package net.minecraft.world.storage; public class WorldSummary {}",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.8.9-to-forge-1.12.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.8.9"),
                PlatformCoordinate("forge", "1.12.2"),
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
            assertTrue(ok, "Synthetic Forge 1.8.9/1.12.2 SDK stub compilation failed for $outJar")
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

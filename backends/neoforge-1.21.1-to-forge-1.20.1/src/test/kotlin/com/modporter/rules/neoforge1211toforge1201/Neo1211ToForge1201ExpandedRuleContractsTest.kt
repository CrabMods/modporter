package com.modporter.rules.neoforge1211toforge1201

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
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
 * under `docs/rules/contracts/` on `neoforge-1.21.1-to-forge-1.20.1`.
 *
 * Keeps all project directories holding synthetic SDK JARs under a process-scoped temp root
 * (never `@TempDir`) so `JarTypeSolver` ZIP handles do not break Windows cleanup.
 */
class Neo1211ToForge1201ExpandedRuleContractsTest {

    private val route = MigrationRoute(
        id = "neoforge-1.21.1-to-forge-1.20.1",
        from = "neoforge@1.21.1",
        to = "forge@1.20.1",
        rulePacks = listOf("neoforge1211-forge1201"),
        validationProfile = "forge-1.20.1-backport-strict",
        status = RouteStatus.EXPERIMENTAL,
    )

    private fun context() = MigrationContext(
        route,
        PlatformProfiles.get(PlatformCoordinate("neoforge", "1.21.1")),
        PlatformProfiles.get(PlatformCoordinate("forge", "1.20.1")),
        allowExperimental = true,
    )

    private fun baseBuildFiles(): Map<String, String> = mapOf(
        "gradle.properties" to """
            minecraft_version=1.21.1
            neo_version=21.1.230
            mod_id=expandedbackport
            mod_version=1.0.0
            mod_group_id=com.example.expanded
        """.trimIndent() + "\n",
        "settings.gradle" to "rootProject.name = 'expandedbackport'\n",
        "build.gradle" to """
            plugins {
                id 'java-library'
                id 'net.neoforged.moddev' version '2.0.140'
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(21)
            neoForge { version = project.neo_version }
        """.trimIndent() + "\n",
    )

    private fun createSyntheticProject(prefix: String, files: Map<String, String>): Path {
        val project = Files.createTempDirectory(sdkTempRoot, "$prefix-")
        val artifactDir = project.resolve("build/moddev/artifacts").createDirectories()
        Files.copy(syntheticSdkJar, artifactDir.resolve("neoforge-21.1.230-synthetic.jar"))
        for ((rel, text) in baseBuildFiles() + files) {
            val path = project.resolve(rel)
            path.parent.createDirectories()
            path.writeText(text)
        }
        return project
    }

    private fun runPipeline(project: Path): PipelineResult {
        val ctx = context()
        val passes = Neo1211ToForge1201RulePackProvider().create(ctx, PipelineOptions(offline = true))
        return Pipeline(passes, dryRun = false, migrationContext = ctx).run(project)
    }

    @Test
    fun `api-types table binds all 100 expanded verifiedInBothSdks NeoForge 1_21_1 to Forge 1_20_1 contracts`() {
        val verifiedMap = loadVerifiedApiTypes()
        val expected = mapOf(
            "net.neoforged.api.distmarker.OnlyIns" to "net.minecraftforge.api.distmarker.OnlyIns",
            "net.neoforged.bus.api.BusBuilder" to "net.minecraftforge.eventbus.api.BusBuilder",
            "net.neoforged.bus.api.IEventExceptionHandler" to "net.minecraftforge.eventbus.api.IEventExceptionHandler",
            "net.neoforged.fml.ModContainer" to "net.minecraftforge.fml.ModContainer",
            "net.neoforged.fml.ModLoader" to "net.minecraftforge.fml.ModLoader",
            "net.neoforged.fml.ModLoadingContext" to "net.minecraftforge.fml.ModLoadingContext",
            "net.neoforged.fml.InterModComms" to "net.minecraftforge.fml.InterModComms",
            "net.neoforged.fml.LogicalSide" to "net.minecraftforge.fml.LogicalSide",
            "net.neoforged.fml.config.IConfigSpec" to "net.minecraftforge.fml.config.IConfigSpec",
            "net.neoforged.fml.event.IModBusEvent" to "net.minecraftforge.fml.event.IModBusEvent",
            "net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent" to "net.minecraftforge.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
            "net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent" to "net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent",
            "net.neoforged.fml.event.lifecycle.InterModEnqueueEvent" to "net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent",
            "net.neoforged.fml.event.lifecycle.InterModProcessEvent" to "net.minecraftforge.fml.event.lifecycle.InterModProcessEvent",
            "net.neoforged.fml.loading.FMLLoader" to "net.minecraftforge.fml.loading.FMLLoader",
            "net.neoforged.fml.loading.FMLPaths" to "net.minecraftforge.fml.loading.FMLPaths",
            "net.neoforged.neoforge.client.extensions.IDimensionSpecialEffectsExtension" to "net.minecraftforge.client.extensions.IForgeDimensionSpecialEffects",
            "net.neoforged.neoforge.client.extensions.IFontExtension" to "net.minecraftforge.client.extensions.IForgeFont",
            "net.neoforged.neoforge.client.extensions.IKeyMappingExtension" to "net.minecraftforge.client.extensions.IForgeKeyMapping",
            "net.neoforged.neoforge.client.extensions.IMinecraftExtension" to "net.minecraftforge.client.extensions.IForgeMinecraft",
            "net.neoforged.neoforge.client.extensions.IModelBakerExtension" to "net.minecraftforge.client.extensions.IForgeModelBaker",
            "net.neoforged.neoforge.client.extensions.IPoseStackExtension" to "net.minecraftforge.client.extensions.IForgePoseStack",
            "net.neoforged.neoforge.client.extensions.IVertexConsumerExtension" to "net.minecraftforge.client.extensions.IForgeVertexConsumer",
            "net.neoforged.neoforge.client.extensions.common.IClientBlockExtensions" to "net.minecraftforge.client.extensions.common.IClientBlockExtensions",
            "net.neoforged.neoforge.client.extensions.common.IClientItemExtensions" to "net.minecraftforge.client.extensions.common.IClientItemExtensions",
            "net.neoforged.neoforge.common.extensions.IAbstractMinecartExtension" to "net.minecraftforge.common.extensions.IForgeAbstractMinecart",
            "net.neoforged.neoforge.common.extensions.IBaseRailBlockExtension" to "net.minecraftforge.common.extensions.IForgeBaseRailBlock",
            "net.neoforged.neoforge.common.extensions.IBlockGetterExtension" to "net.minecraftforge.common.extensions.IForgeBlockGetter",
            "net.neoforged.neoforge.common.extensions.IBoatExtension" to "net.minecraftforge.common.extensions.IForgeBoat",
            "net.neoforged.neoforge.common.extensions.IBucketPickupExtension" to "net.minecraftforge.common.extensions.IForgeBucketPickup",
            "net.neoforged.neoforge.common.extensions.IFluidStateExtension" to "net.minecraftforge.common.extensions.IForgeFluidState",
            "net.neoforged.neoforge.common.extensions.IFriendlyByteBufExtension" to "net.minecraftforge.common.extensions.IForgeFriendlyByteBuf",
            "net.neoforged.neoforge.common.extensions.IHolderSetExtension" to "net.minecraftforge.common.extensions.IForgeHolderSet",
            "net.neoforged.neoforge.common.extensions.ILevelExtension" to "net.minecraftforge.common.extensions.IForgeLevel",
            "net.neoforged.neoforge.common.extensions.IMenuTypeExtension" to "net.minecraftforge.common.extensions.IForgeMenuType",
            "net.neoforged.neoforge.common.extensions.IMobEffectExtension" to "net.minecraftforge.common.extensions.IForgeMobEffect",
            "net.neoforged.neoforge.common.extensions.IPackResourcesExtension" to "net.minecraftforge.common.extensions.IForgePackResources",
            "net.neoforged.neoforge.common.extensions.ITagAppenderExtension" to "net.minecraftforge.common.extensions.IForgeTagAppender",
            "net.neoforged.neoforge.client.event.ClientChatEvent" to "net.minecraftforge.client.event.ClientChatEvent",
            "net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent" to "net.minecraftforge.client.event.ClientPlayerNetworkEvent",
            "net.neoforged.neoforge.client.event.ModelEvent" to "net.minecraftforge.client.event.ModelEvent",
            "net.neoforged.neoforge.client.event.RegisterClientCommandsEvent" to "net.minecraftforge.client.event.RegisterClientCommandsEvent",
            "net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent" to "net.minecraftforge.client.event.RegisterKeyMappingsEvent",
            "net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent" to "net.minecraftforge.client.event.RegisterParticleProvidersEvent",
            "net.neoforged.neoforge.client.event.RenderLevelStageEvent" to "net.minecraftforge.client.event.RenderLevelStageEvent",
            "net.neoforged.neoforge.client.event.RenderLivingEvent" to "net.minecraftforge.client.event.RenderLivingEvent",
            "net.neoforged.neoforge.client.event.RenderTooltipEvent" to "net.minecraftforge.client.event.RenderTooltipEvent",
            "net.neoforged.neoforge.client.event.ViewportEvent" to "net.minecraftforge.client.event.ViewportEvent",
            "net.neoforged.neoforge.client.model.data.ModelData" to "net.minecraftforge.client.model.data.ModelData",
            "net.neoforged.neoforge.client.settings.KeyConflictContext" to "net.minecraftforge.client.settings.KeyConflictContext",
            "net.neoforged.neoforge.common.Tags" to "net.minecraftforge.common.Tags",
            "net.neoforged.neoforge.common.SoundActions" to "net.minecraftforge.common.SoundActions",
            "net.neoforged.neoforge.common.crafting.CraftingHelper" to "net.minecraftforge.common.crafting.CraftingHelper",
            "net.neoforged.neoforge.common.data.ExistingFileHelper" to "net.minecraftforge.common.data.ExistingFileHelper",
            "net.neoforged.neoforge.common.data.LanguageProvider" to "net.minecraftforge.common.data.LanguageProvider",
            "net.neoforged.neoforge.common.data.BlockTagsProvider" to "net.minecraftforge.common.data.BlockTagsProvider",
            "net.neoforged.neoforge.common.loot.IGlobalLootModifier" to "net.minecraftforge.common.loot.IGlobalLootModifier",
            "net.neoforged.neoforge.common.loot.LootModifier" to "net.minecraftforge.common.loot.LootModifier",
            "net.neoforged.neoforge.common.util.FakePlayer" to "net.minecraftforge.common.util.FakePlayer",
            "net.neoforged.neoforge.common.util.FakePlayerFactory" to "net.minecraftforge.common.util.FakePlayerFactory",
            "net.neoforged.neoforge.common.util.INBTSerializable" to "net.minecraftforge.common.util.INBTSerializable",
            "net.neoforged.neoforge.common.util.Lazy" to "net.minecraftforge.common.util.Lazy",
            "net.neoforged.neoforge.common.world.BiomeModifier" to "net.minecraftforge.common.world.BiomeModifier",
            "net.neoforged.neoforge.common.world.StructureModifier" to "net.minecraftforge.common.world.StructureModifier",
            "net.neoforged.neoforge.event.CommandEvent" to "net.minecraftforge.event.CommandEvent",
            "net.neoforged.neoforge.event.ItemAttributeModifierEvent" to "net.minecraftforge.event.ItemAttributeModifierEvent",
            "net.neoforged.neoforge.event.LootTableLoadEvent" to "net.minecraftforge.event.LootTableLoadEvent",
            "net.neoforged.neoforge.event.OnDatapackSyncEvent" to "net.minecraftforge.event.OnDatapackSyncEvent",
            "net.neoforged.neoforge.event.RegisterCommandsEvent" to "net.minecraftforge.event.RegisterCommandsEvent",
            "net.neoforged.neoforge.event.ServerChatEvent" to "net.minecraftforge.event.ServerChatEvent",
            "net.neoforged.neoforge.event.TagsUpdatedEvent" to "net.minecraftforge.event.TagsUpdatedEvent",
            "net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent" to "net.minecraftforge.event.entity.living.LivingAttackEvent",
            "net.neoforged.neoforge.event.entity.living.LivingDeathEvent" to "net.minecraftforge.event.entity.living.LivingDeathEvent",
            "net.neoforged.neoforge.event.entity.living.LivingDropsEvent" to "net.minecraftforge.event.entity.living.LivingDropsEvent",
            "net.neoforged.neoforge.event.entity.living.LivingFallEvent" to "net.minecraftforge.event.entity.living.LivingFallEvent",
            "net.neoforged.neoforge.event.entity.living.LivingHealEvent" to "net.minecraftforge.event.entity.living.LivingHealEvent",
            "net.neoforged.neoforge.event.entity.player.AttackEntityEvent" to "net.minecraftforge.event.entity.player.AttackEntityEvent",
            "net.neoforged.neoforge.event.entity.player.BonemealEvent" to "net.minecraftforge.event.entity.player.BonemealEvent",
            "net.neoforged.neoforge.event.entity.player.CriticalHitEvent" to "net.minecraftforge.event.entity.player.CriticalHitEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent" to "net.minecraftforge.event.entity.player.PlayerInteractEvent",
            "net.neoforged.neoforge.event.level.BlockEvent" to "net.minecraftforge.event.level.BlockEvent",
            "net.neoforged.neoforge.event.level.ChunkEvent" to "net.minecraftforge.event.level.ChunkEvent",
            "net.neoforged.neoforge.event.level.ExplosionEvent" to "net.minecraftforge.event.level.ExplosionEvent",
            "net.neoforged.neoforge.event.level.LevelEvent" to "net.minecraftforge.event.level.LevelEvent",
            "net.neoforged.neoforge.event.server.ServerAboutToStartEvent" to "net.minecraftforge.event.server.ServerAboutToStartEvent",
            "net.neoforged.neoforge.event.server.ServerStartingEvent" to "net.minecraftforge.event.server.ServerStartingEvent",
            "net.neoforged.neoforge.event.server.ServerStartedEvent" to "net.minecraftforge.event.server.ServerStartedEvent",
            "net.neoforged.neoforge.event.server.ServerStoppingEvent" to "net.minecraftforge.event.server.ServerStoppingEvent",
            "net.neoforged.neoforge.event.server.ServerStoppedEvent" to "net.minecraftforge.event.server.ServerStoppedEvent",
            "net.neoforged.neoforge.fluids.FluidStack" to "net.minecraftforge.fluids.FluidStack",
            "net.neoforged.neoforge.fluids.FluidType" to "net.minecraftforge.fluids.FluidType",
            "net.neoforged.neoforge.fluids.FluidUtil" to "net.minecraftforge.fluids.FluidUtil",
            "net.neoforged.neoforge.fluids.capability.IFluidHandler" to "net.minecraftforge.fluids.capability.IFluidHandler",
            "net.neoforged.neoforge.items.ItemStackHandler" to "net.minecraftforge.items.ItemStackHandler",
            "net.neoforged.neoforge.items.SlotItemHandler" to "net.minecraftforge.items.SlotItemHandler",
            "net.neoforged.neoforge.registries.DeferredRegister" to "net.minecraftforge.registries.DeferredRegister",
            "net.neoforged.neoforge.registries.RegisterEvent" to "net.minecraftforge.registries.RegisterEvent",
            "net.neoforged.neoforge.server.ServerLifecycleHooks" to "net.minecraftforge.server.ServerLifecycleHooks",
            "net.neoforged.neoforge.server.permission.PermissionAPI" to "net.minecraftforge.server.permission.PermissionAPI",
            "net.neoforged.neoforge.server.permission.nodes.PermissionNode" to "net.minecraftforge.server.permission.nodes.PermissionNode",
        )
        assertEquals(100, expected.size)
        for ((from, to) in expected) {
            assertEquals(to, verifiedMap[from], "Expected verifiedInBothSdks=true binding for $from")
        }
    }

    @Test
    fun `rewrites all 100 expanded NeoForge 1_21_1 backport contracts with synthetic SDK`() {
        val project = createSyntheticProject(
            "expanded-positive",
            mapOf(
                "src/main/java/com/example/expanded/FmlAndExtensionsBackport.java" to """
                    package com.example.expanded;

                    import net.neoforged.api.distmarker.OnlyIns;
                    import net.neoforged.bus.api.BusBuilder;
                    import net.neoforged.bus.api.IEventExceptionHandler;
                    import net.neoforged.fml.InterModComms;
                    import net.neoforged.fml.LogicalSide;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.ModLoader;
                    import net.neoforged.fml.ModLoadingContext;
                    import net.neoforged.fml.config.IConfigSpec;
                    import net.neoforged.fml.event.IModBusEvent;
                    import net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent;
                    import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
                    import net.neoforged.fml.event.lifecycle.InterModEnqueueEvent;
                    import net.neoforged.fml.event.lifecycle.InterModProcessEvent;
                    import net.neoforged.fml.loading.FMLLoader;
                    import net.neoforged.fml.loading.FMLPaths;
                    import net.neoforged.neoforge.client.extensions.IDimensionSpecialEffectsExtension;
                    import net.neoforged.neoforge.client.extensions.IFontExtension;
                    import net.neoforged.neoforge.client.extensions.IKeyMappingExtension;
                    import net.neoforged.neoforge.client.extensions.IMinecraftExtension;
                    import net.neoforged.neoforge.client.extensions.IModelBakerExtension;
                    import net.neoforged.neoforge.client.extensions.IPoseStackExtension;
                    import net.neoforged.neoforge.client.extensions.IVertexConsumerExtension;
                    import net.neoforged.neoforge.client.extensions.common.IClientBlockExtensions;
                    import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
                    import net.neoforged.neoforge.common.extensions.IAbstractMinecartExtension;
                    import net.neoforged.neoforge.common.extensions.IBaseRailBlockExtension;
                    import net.neoforged.neoforge.common.extensions.IBlockGetterExtension;
                    import net.neoforged.neoforge.common.extensions.IBoatExtension;
                    import net.neoforged.neoforge.common.extensions.IBucketPickupExtension;
                    import net.neoforged.neoforge.common.extensions.IFluidStateExtension;
                    import net.neoforged.neoforge.common.extensions.IFriendlyByteBufExtension;
                    import net.neoforged.neoforge.common.extensions.IHolderSetExtension;
                    import net.neoforged.neoforge.common.extensions.ILevelExtension;
                    import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
                    import net.neoforged.neoforge.common.extensions.IMobEffectExtension;
                    import net.neoforged.neoforge.common.extensions.IPackResourcesExtension;
                    import net.neoforged.neoforge.common.extensions.ITagAppenderExtension;

                    public class FmlAndExtensionsBackport {
                        public OnlyIns onlyIns;
                        public BusBuilder busBuilder;
                        public IEventExceptionHandler exceptionHandler;
                        public ModContainer modContainer;
                        public ModLoader modLoader;
                        public ModLoadingContext loadingContext;
                        public InterModComms imc;
                        public LogicalSide logicalSide;
                        public IConfigSpec<?> configSpec;
                        public IModBusEvent modBusEvent;
                        public FMLDedicatedServerSetupEvent serverSetup;
                        public FMLLoadCompleteEvent loadComplete;
                        public InterModEnqueueEvent imcEnqueue;
                        public InterModProcessEvent imcProcess;
                        public FMLLoader fmlLoader;
                        public FMLPaths fmlPaths;
                        public IDimensionSpecialEffectsExtension dimEffectsExt;
                        public IFontExtension fontExt;
                        public IKeyMappingExtension keyMappingExt;
                        public IMinecraftExtension minecraftExt;
                        public IModelBakerExtension modelBakerExt;
                        public IPoseStackExtension poseStackExt;
                        public IVertexConsumerExtension vertexConsumerExt;
                        public IClientBlockExtensions clientBlockExt;
                        public IClientItemExtensions clientItemExt;
                        public IAbstractMinecartExtension minecartExt;
                        public IBaseRailBlockExtension railExt;
                        public IBlockGetterExtension blockGetterExt;
                        public IBoatExtension boatExt;
                        public IBucketPickupExtension bucketPickupExt;
                        public IFluidStateExtension fluidStateExt;
                        public IFriendlyByteBufExtension byteBufExt;
                        public IHolderSetExtension holderSetExt;
                        public ILevelExtension levelExt;
                        public IMenuTypeExtension menuTypeExt;
                        public IMobEffectExtension mobEffectExt;
                        public IPackResourcesExtension packResourcesExt;
                        public ITagAppenderExtension tagAppenderExt;
                    }
                """.trimIndent() + "\n",
                "src/main/java/com/example/expanded/ClientAndCommonBackport.java" to """
                    package com.example.expanded;

                    import net.neoforged.neoforge.client.event.ClientChatEvent;
                    import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
                    import net.neoforged.neoforge.client.event.ModelEvent;
                    import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
                    import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
                    import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
                    import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
                    import net.neoforged.neoforge.client.event.RenderLivingEvent;
                    import net.neoforged.neoforge.client.event.RenderTooltipEvent;
                    import net.neoforged.neoforge.client.event.ViewportEvent;
                    import net.neoforged.neoforge.client.model.data.ModelData;
                    import net.neoforged.neoforge.client.settings.KeyConflictContext;
                    import net.neoforged.neoforge.common.SoundActions;
                    import net.neoforged.neoforge.common.Tags;
                    import net.neoforged.neoforge.common.crafting.CraftingHelper;
                    import net.neoforged.neoforge.common.data.BlockTagsProvider;
                    import net.neoforged.neoforge.common.data.ExistingFileHelper;
                    import net.neoforged.neoforge.common.data.LanguageProvider;
                    import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
                    import net.neoforged.neoforge.common.loot.LootModifier;
                    import net.neoforged.neoforge.common.util.FakePlayer;
                    import net.neoforged.neoforge.common.util.FakePlayerFactory;
                    import net.neoforged.neoforge.common.util.INBTSerializable;
                    import net.neoforged.neoforge.common.util.Lazy;
                    import net.neoforged.neoforge.common.world.BiomeModifier;
                    import net.neoforged.neoforge.common.world.StructureModifier;

                    public class ClientAndCommonBackport {
                        public ClientChatEvent clientChat;
                        public ClientPlayerNetworkEvent clientNetwork;
                        public ModelEvent modelEvent;
                        public RegisterClientCommandsEvent clientCmds;
                        public RegisterKeyMappingsEvent keyMappings;
                        public RegisterParticleProvidersEvent particleProviders;
                        public RenderLevelStageEvent renderLevelStage;
                        public RenderLivingEvent renderLiving;
                        public RenderTooltipEvent renderTooltip;
                        public ViewportEvent viewport;
                        public ModelData modelData;
                        public KeyConflictContext keyConflict;
                        public Tags tags;
                        public SoundActions soundActions;
                        public CraftingHelper craftingHelper;
                        public ExistingFileHelper fileHelper;
                        public LanguageProvider langProvider;
                        public BlockTagsProvider blockTagsProvider;
                        public IGlobalLootModifier globalLootModifier;
                        public LootModifier lootModifier;
                        public FakePlayer fakePlayer;
                        public FakePlayerFactory fakePlayerFactory;
                        public INBTSerializable<?> nbtSerializable;
                        public Lazy<?> lazyVal;
                        public BiomeModifier biomeModifier;
                        public StructureModifier structureModifier;
                    }
                """.trimIndent() + "\n",
                "src/main/java/com/example/expanded/EventsFluidsItemsRegistriesBackport.java" to """
                    package com.example.expanded;

                    import net.neoforged.neoforge.event.CommandEvent;
                    import net.neoforged.neoforge.event.ItemAttributeModifierEvent;
                    import net.neoforged.neoforge.event.LootTableLoadEvent;
                    import net.neoforged.neoforge.event.OnDatapackSyncEvent;
                    import net.neoforged.neoforge.event.RegisterCommandsEvent;
                    import net.neoforged.neoforge.event.ServerChatEvent;
                    import net.neoforged.neoforge.event.TagsUpdatedEvent;
                    import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
                    import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
                    import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
                    import net.neoforged.neoforge.event.entity.living.LivingHealEvent;
                    import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
                    import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
                    import net.neoforged.neoforge.event.entity.player.BonemealEvent;
                    import net.neoforged.neoforge.event.entity.player.CriticalHitEvent;
                    import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
                    import net.neoforged.neoforge.event.level.BlockEvent;
                    import net.neoforged.neoforge.event.level.ChunkEvent;
                    import net.neoforged.neoforge.event.level.ExplosionEvent;
                    import net.neoforged.neoforge.event.level.LevelEvent;
                    import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
                    import net.neoforged.neoforge.event.server.ServerStartedEvent;
                    import net.neoforged.neoforge.event.server.ServerStartingEvent;
                    import net.neoforged.neoforge.event.server.ServerStoppedEvent;
                    import net.neoforged.neoforge.event.server.ServerStoppingEvent;
                    import net.neoforged.neoforge.fluids.FluidStack;
                    import net.neoforged.neoforge.fluids.FluidType;
                    import net.neoforged.neoforge.fluids.FluidUtil;
                    import net.neoforged.neoforge.fluids.capability.IFluidHandler;
                    import net.neoforged.neoforge.items.ItemStackHandler;
                    import net.neoforged.neoforge.items.SlotItemHandler;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    import net.neoforged.neoforge.registries.RegisterEvent;
                    import net.neoforged.neoforge.server.ServerLifecycleHooks;
                    import net.neoforged.neoforge.server.permission.PermissionAPI;
                    import net.neoforged.neoforge.server.permission.nodes.PermissionNode;

                    public class EventsFluidsItemsRegistriesBackport {
                        public CommandEvent commandEvent;
                        public ItemAttributeModifierEvent itemAttrEvent;
                        public LootTableLoadEvent lootLoadEvent;
                        public OnDatapackSyncEvent datapackSyncEvent;
                        public RegisterCommandsEvent registerCmdsEvent;
                        public ServerChatEvent serverChatEvent;
                        public TagsUpdatedEvent tagsUpdatedEvent;
                        public LivingIncomingDamageEvent incomingDamage;
                        public LivingDeathEvent livingDeath;
                        public LivingDropsEvent livingDrops;
                        public LivingFallEvent livingFall;
                        public LivingHealEvent livingHeal;
                        public AttackEntityEvent attackEntity;
                        public BonemealEvent bonemeal;
                        public CriticalHitEvent criticalHit;
                        public PlayerInteractEvent playerInteract;
                        public BlockEvent blockEvent;
                        public ChunkEvent chunkEvent;
                        public ExplosionEvent explosionEvent;
                        public LevelEvent levelEvent;
                        public ServerAboutToStartEvent serverAboutToStart;
                        public ServerStartingEvent serverStarting;
                        public ServerStartedEvent serverStarted;
                        public ServerStoppingEvent serverStopping;
                        public ServerStoppedEvent serverStopped;
                        public FluidStack fluidStack;
                        public FluidType fluidType;
                        public FluidUtil fluidUtil;
                        public IFluidHandler fluidHandler;
                        public ItemStackHandler itemStackHandler;
                        public SlotItemHandler slotItemHandler;
                        public DeferredRegister<?> deferredRegister;
                        public RegisterEvent registerEvent;
                        public ServerLifecycleHooks lifecycleHooks;
                        public PermissionAPI permissionApi;
                        public PermissionNode<?> permissionNode;
                    }
                """.trimIndent() + "\n",
            ),
        )

        val result = runPipeline(project)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))

        val fmlExt = project.resolve("src/main/java/com/example/expanded/FmlAndExtensionsBackport.java").readText()
        assertFalse("net.neoforged." in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.api.distmarker.OnlyIns;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.eventbus.api.BusBuilder;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.eventbus.api.IEventExceptionHandler;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.ModContainer;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.ModLoader;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.ModLoadingContext;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.InterModComms;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.LogicalSide;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.config.IConfigSpec;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.event.IModBusEvent;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.event.lifecycle.FMLDedicatedServerSetupEvent;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.event.lifecycle.InterModProcessEvent;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.loading.FMLLoader;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.fml.loading.FMLPaths;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.IForgeDimensionSpecialEffects;" in fmlExt, fmlExt)
        assertTrue("public IForgeDimensionSpecialEffects dimEffectsExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.IForgeFont;" in fmlExt, fmlExt)
        assertTrue("public IForgeFont fontExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.IForgeKeyMapping;" in fmlExt, fmlExt)
        assertTrue("public IForgeKeyMapping keyMappingExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.IForgeMinecraft;" in fmlExt, fmlExt)
        assertTrue("public IForgeMinecraft minecraftExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.IForgeModelBaker;" in fmlExt, fmlExt)
        assertTrue("public IForgeModelBaker modelBakerExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.IForgePoseStack;" in fmlExt, fmlExt)
        assertTrue("public IForgePoseStack poseStackExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.IForgeVertexConsumer;" in fmlExt, fmlExt)
        assertTrue("public IForgeVertexConsumer vertexConsumerExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.common.IClientBlockExtensions;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.client.extensions.common.IClientItemExtensions;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeAbstractMinecart;" in fmlExt, fmlExt)
        assertTrue("public IForgeAbstractMinecart minecartExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeBaseRailBlock;" in fmlExt, fmlExt)
        assertTrue("public IForgeBaseRailBlock railExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeBlockGetter;" in fmlExt, fmlExt)
        assertTrue("public IForgeBlockGetter blockGetterExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeBoat;" in fmlExt, fmlExt)
        assertTrue("public IForgeBoat boatExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeBucketPickup;" in fmlExt, fmlExt)
        assertTrue("public IForgeBucketPickup bucketPickupExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeFluidState;" in fmlExt, fmlExt)
        assertTrue("public IForgeFluidState fluidStateExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeFriendlyByteBuf;" in fmlExt, fmlExt)
        assertTrue("public IForgeFriendlyByteBuf byteBufExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeHolderSet;" in fmlExt, fmlExt)
        assertTrue("public IForgeHolderSet holderSetExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeLevel;" in fmlExt, fmlExt)
        assertTrue("public IForgeLevel levelExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeMenuType;" in fmlExt, fmlExt)
        assertTrue("public IForgeMenuType menuTypeExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeMobEffect;" in fmlExt, fmlExt)
        assertTrue("public IForgeMobEffect mobEffectExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgePackResources;" in fmlExt, fmlExt)
        assertTrue("public IForgePackResources packResourcesExt;" in fmlExt, fmlExt)
        assertTrue("import net.minecraftforge.common.extensions.IForgeTagAppender;" in fmlExt, fmlExt)
        assertTrue("public IForgeTagAppender tagAppenderExt;" in fmlExt, fmlExt)

        val clientCommon = project.resolve("src/main/java/com/example/expanded/ClientAndCommonBackport.java").readText()
        assertFalse("net.neoforged." in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.ClientChatEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.ClientPlayerNetworkEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.ModelEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.RegisterClientCommandsEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.RegisterKeyMappingsEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.RegisterParticleProvidersEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.RenderLevelStageEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.RenderLivingEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.RenderTooltipEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.event.ViewportEvent;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.model.data.ModelData;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.client.settings.KeyConflictContext;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.Tags;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.SoundActions;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.crafting.CraftingHelper;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.data.ExistingFileHelper;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.data.LanguageProvider;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.data.BlockTagsProvider;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.loot.IGlobalLootModifier;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.loot.LootModifier;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.util.FakePlayer;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.util.FakePlayerFactory;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.util.INBTSerializable;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.util.Lazy;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.world.BiomeModifier;" in clientCommon, clientCommon)
        assertTrue("import net.minecraftforge.common.world.StructureModifier;" in clientCommon, clientCommon)

        val eventsReg = project.resolve("src/main/java/com/example/expanded/EventsFluidsItemsRegistriesBackport.java").readText()
        assertFalse("net.neoforged." in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.CommandEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.ItemAttributeModifierEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.LootTableLoadEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.OnDatapackSyncEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.RegisterCommandsEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.ServerChatEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.TagsUpdatedEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.living.LivingAttackEvent;" in eventsReg, eventsReg)
        assertTrue("public LivingAttackEvent incomingDamage;" in eventsReg, eventsReg)
        assertFalse("LivingIncomingDamageEvent" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.living.LivingDeathEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.living.LivingDropsEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.living.LivingFallEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.living.LivingHealEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.player.AttackEntityEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.player.BonemealEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.player.CriticalHitEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.entity.player.PlayerInteractEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.level.BlockEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.level.ChunkEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.level.ExplosionEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.level.LevelEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.server.ServerAboutToStartEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.server.ServerStartingEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.server.ServerStartedEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.server.ServerStoppingEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.event.server.ServerStoppedEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.fluids.FluidStack;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.fluids.FluidType;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.fluids.FluidUtil;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.fluids.capability.IFluidHandler;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.items.ItemStackHandler;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.items.SlotItemHandler;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.registries.DeferredRegister;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.registries.RegisterEvent;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.server.ServerLifecycleHooks;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.server.permission.PermissionAPI;" in eventsReg, eventsReg)
        assertTrue("import net.minecraftforge.server.permission.nodes.PermissionNode;" in eventsReg, eventsReg)
    }

    @Test
    fun `leaves unrelated custom symbols untouched and blocks local LivingAttackEvent simple-name collision`() {
        val project = createSyntheticProject(
            "expanded-negative",
            mapOf(
                "src/main/java/com/example/custom/LivingIncomingDamageEvent.java" to "package com.example.custom; public class LivingIncomingDamageEvent {}\n",
                "src/main/java/com/example/custom/IFontExtension.java" to "package com.example.custom; public interface IFontExtension {}\n",
                "src/main/java/com/example/custom/IKeyMappingExtension.java" to "package com.example.custom; public interface IKeyMappingExtension {}\n",
                "src/main/java/com/example/custom/ILevelExtension.java" to "package com.example.custom; public interface ILevelExtension {}\n",
                "src/main/java/com/example/custom/ITagAppenderExtension.java" to "package com.example.custom; public interface ITagAppenderExtension {}\n",
                "src/main/java/com/example/custom/DeferredRegister.java" to "package com.example.custom; public class DeferredRegister {}\n",
                "src/main/java/com/example/custom/FluidStack.java" to "package com.example.custom; public class FluidStack {}\n",
                "src/main/java/com/example/custom/ItemStackHandler.java" to "package com.example.custom; public class ItemStackHandler {}\n",
                "src/main/java/com/example/custom/ServerLifecycleHooks.java" to "package com.example.custom; public class ServerLifecycleHooks {}\n",
                "src/main/java/com/example/custom/FakePlayer.java" to "package com.example.custom; public class FakePlayer {}\n",
                "src/main/java/com/example/custom/BiomeModifier.java" to "package com.example.custom; public interface BiomeModifier {}\n",
                "src/main/java/com/example/custom/PermissionAPI.java" to "package com.example.custom; public class PermissionAPI {}\n",
                "src/main/java/com/example/use/UnrelatedExpandedBackport.java" to """
                    package com.example.use;

                    import com.example.custom.BiomeModifier;
                    import com.example.custom.DeferredRegister;
                    import com.example.custom.FakePlayer;
                    import com.example.custom.FluidStack;
                    import com.example.custom.IFontExtension;
                    import com.example.custom.IKeyMappingExtension;
                    import com.example.custom.ILevelExtension;
                    import com.example.custom.ITagAppenderExtension;
                    import com.example.custom.ItemStackHandler;
                    import com.example.custom.LivingIncomingDamageEvent;
                    import com.example.custom.PermissionAPI;
                    import com.example.custom.ServerLifecycleHooks;

                    public class UnrelatedExpandedBackport {
                        public LivingIncomingDamageEvent damage;
                        public IFontExtension font;
                        public IKeyMappingExtension keyMap;
                        public ILevelExtension level;
                        public ITagAppenderExtension tagApp;
                        public DeferredRegister reg;
                        public FluidStack fluid;
                        public ItemStackHandler inv;
                        public ServerLifecycleHooks hooks;
                        public FakePlayer fake;
                        public BiomeModifier biomeMod;
                        public PermissionAPI perms;
                    }
                """.trimIndent() + "\n",
                "src/main/java/com/example/shadow/CollidingLivingAttackEvent.java" to """
                    package com.example.shadow;

                    import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

                    public class CollidingLivingAttackEvent {
                        public static class LivingAttackEvent {
                            public static final int LOCAL_ID = 42;
                        }
                        public LivingIncomingDamageEvent incoming;
                        public int id = LivingAttackEvent.LOCAL_ID;
                    }
                """.trimIndent() + "\n",
            ),
        )

        val result = runPipeline(project)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))

        val unrelated = project.resolve("src/main/java/com/example/use/UnrelatedExpandedBackport.java").readText()
        assertTrue("import com.example.custom.LivingIncomingDamageEvent;" in unrelated, unrelated)
        assertTrue("import com.example.custom.IFontExtension;" in unrelated, unrelated)
        assertTrue("import com.example.custom.IKeyMappingExtension;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ILevelExtension;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ITagAppenderExtension;" in unrelated, unrelated)
        assertTrue("import com.example.custom.DeferredRegister;" in unrelated, unrelated)
        assertTrue("import com.example.custom.FluidStack;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ItemStackHandler;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ServerLifecycleHooks;" in unrelated, unrelated)
        assertTrue("import com.example.custom.FakePlayer;" in unrelated, unrelated)
        assertTrue("import com.example.custom.BiomeModifier;" in unrelated, unrelated)
        assertTrue("import com.example.custom.PermissionAPI;" in unrelated, unrelated)
        assertFalse("net.minecraftforge." in unrelated, unrelated)
        assertFalse("LivingAttackEvent" in unrelated, unrelated)
        assertFalse("IForgeFont" in unrelated, unrelated)
        assertFalse("IForgeKeyMapping" in unrelated, unrelated)
        assertFalse("IForgeLevel" in unrelated, unrelated)
        assertFalse("IForgeTagAppender" in unrelated, unrelated)

        val colliding = project.resolve("src/main/java/com/example/shadow/CollidingLivingAttackEvent.java").readText()
        assertTrue("public static class LivingAttackEvent" in colliding, colliding)
        assertTrue("import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;" in colliding, colliding)
        assertTrue("public LivingIncomingDamageEvent incoming;" in colliding, colliding)
    }

    companion object {
        // JarTypeSolver holds open ZIP file handles until JVM exit on Windows; keep JARs out of @TempDir.
        private val sdkTempRoot: Path = Files.createTempDirectory("modporter-neo1211-forge1201-expanded-contracts-").also {
            it.toFile().deleteOnExit()
        }

        private fun loadVerifiedApiTypes(): Map<String, String> {
            val stream = requireNotNull(
                Neo1211ToForge1201ApiPass::class.java.getResourceAsStream("/rules/neoforge1211toforge1201/api-types.json"),
            )
            val text = stream.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
            val entryRegex = Regex(
                """\{\s*"from"\s*:\s*"([^"]+)"\s*,\s*"to"\s*:\s*"([^"]+)"\s*,\s*"verifiedInBothSdks"\s*:\s*"true"\s*\}""",
            )
            return entryRegex.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
        }

        private val syntheticSdkJar: Path by lazy {
            compileStubJar(
                sdkTempRoot.resolve("synthetic-sdk-build"),
                sdkTempRoot.resolve("neoforge-21.1.230-synthetic.jar"),
                mapOf(
                    "net/neoforged/api/distmarker/OnlyIns.java" to "package net.neoforged.api.distmarker; public @interface OnlyIns {}",
                    "net/neoforged/bus/api/BusBuilder.java" to "package net.neoforged.bus.api; public interface BusBuilder {}",
                    "net/neoforged/bus/api/IEventExceptionHandler.java" to "package net.neoforged.bus.api; public interface IEventExceptionHandler {}",
                    "net/neoforged/fml/ModContainer.java" to "package net.neoforged.fml; public abstract class ModContainer {}",
                    "net/neoforged/fml/ModLoader.java" to "package net.neoforged.fml; public class ModLoader {}",
                    "net/neoforged/fml/ModLoadingContext.java" to "package net.neoforged.fml; public class ModLoadingContext {}",
                    "net/neoforged/fml/InterModComms.java" to "package net.neoforged.fml; public class InterModComms {}",
                    "net/neoforged/fml/LogicalSide.java" to "package net.neoforged.fml; public enum LogicalSide { CLIENT, SERVER }",
                    "net/neoforged/fml/config/IConfigSpec.java" to "package net.neoforged.fml.config; public interface IConfigSpec<T> {}",
                    "net/neoforged/fml/event/IModBusEvent.java" to "package net.neoforged.fml.event; public interface IModBusEvent {}",
                    "net/neoforged/fml/event/lifecycle/FMLDedicatedServerSetupEvent.java" to "package net.neoforged.fml.event.lifecycle; public class FMLDedicatedServerSetupEvent {}",
                    "net/neoforged/fml/event/lifecycle/FMLLoadCompleteEvent.java" to "package net.neoforged.fml.event.lifecycle; public class FMLLoadCompleteEvent {}",
                    "net/neoforged/fml/event/lifecycle/InterModEnqueueEvent.java" to "package net.neoforged.fml.event.lifecycle; public class InterModEnqueueEvent {}",
                    "net/neoforged/fml/event/lifecycle/InterModProcessEvent.java" to "package net.neoforged.fml.event.lifecycle; public class InterModProcessEvent {}",
                    "net/neoforged/fml/loading/FMLLoader.java" to "package net.neoforged.fml.loading; public class FMLLoader {}",
                    "net/neoforged/fml/loading/FMLPaths.java" to "package net.neoforged.fml.loading; public enum FMLPaths { CONFIGDIR }",
                    "net/neoforged/neoforge/client/extensions/IDimensionSpecialEffectsExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IDimensionSpecialEffectsExtension {}",
                    "net/neoforged/neoforge/client/extensions/IFontExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IFontExtension {}",
                    "net/neoforged/neoforge/client/extensions/IKeyMappingExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IKeyMappingExtension {}",
                    "net/neoforged/neoforge/client/extensions/IMinecraftExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IMinecraftExtension {}",
                    "net/neoforged/neoforge/client/extensions/IModelBakerExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IModelBakerExtension {}",
                    "net/neoforged/neoforge/client/extensions/IPoseStackExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IPoseStackExtension {}",
                    "net/neoforged/neoforge/client/extensions/IVertexConsumerExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IVertexConsumerExtension {}",
                    "net/neoforged/neoforge/client/extensions/common/IClientBlockExtensions.java" to "package net.neoforged.neoforge.client.extensions.common; public interface IClientBlockExtensions {}",
                    "net/neoforged/neoforge/client/extensions/common/IClientItemExtensions.java" to "package net.neoforged.neoforge.client.extensions.common; public interface IClientItemExtensions {}",
                    "net/neoforged/neoforge/common/extensions/IAbstractMinecartExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IAbstractMinecartExtension {}",
                    "net/neoforged/neoforge/common/extensions/IBaseRailBlockExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IBaseRailBlockExtension {}",
                    "net/neoforged/neoforge/common/extensions/IBlockGetterExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IBlockGetterExtension {}",
                    "net/neoforged/neoforge/common/extensions/IBoatExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IBoatExtension {}",
                    "net/neoforged/neoforge/common/extensions/IBucketPickupExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IBucketPickupExtension {}",
                    "net/neoforged/neoforge/common/extensions/IFluidStateExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IFluidStateExtension {}",
                    "net/neoforged/neoforge/common/extensions/IFriendlyByteBufExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IFriendlyByteBufExtension {}",
                    "net/neoforged/neoforge/common/extensions/IHolderSetExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IHolderSetExtension {}",
                    "net/neoforged/neoforge/common/extensions/ILevelExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface ILevelExtension {}",
                    "net/neoforged/neoforge/common/extensions/IMenuTypeExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IMenuTypeExtension {}",
                    "net/neoforged/neoforge/common/extensions/IMobEffectExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IMobEffectExtension {}",
                    "net/neoforged/neoforge/common/extensions/IPackResourcesExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IPackResourcesExtension {}",
                    "net/neoforged/neoforge/common/extensions/ITagAppenderExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface ITagAppenderExtension {}",
                    "net/neoforged/neoforge/client/event/ClientChatEvent.java" to "package net.neoforged.neoforge.client.event; public class ClientChatEvent {}",
                    "net/neoforged/neoforge/client/event/ClientPlayerNetworkEvent.java" to "package net.neoforged.neoforge.client.event; public abstract class ClientPlayerNetworkEvent {}",
                    "net/neoforged/neoforge/client/event/ModelEvent.java" to "package net.neoforged.neoforge.client.event; public abstract class ModelEvent {}",
                    "net/neoforged/neoforge/client/event/RegisterClientCommandsEvent.java" to "package net.neoforged.neoforge.client.event; public class RegisterClientCommandsEvent {}",
                    "net/neoforged/neoforge/client/event/RegisterKeyMappingsEvent.java" to "package net.neoforged.neoforge.client.event; public class RegisterKeyMappingsEvent {}",
                    "net/neoforged/neoforge/client/event/RegisterParticleProvidersEvent.java" to "package net.neoforged.neoforge.client.event; public class RegisterParticleProvidersEvent {}",
                    "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java" to "package net.neoforged.neoforge.client.event; public class RenderLevelStageEvent {}",
                    "net/neoforged/neoforge/client/event/RenderLivingEvent.java" to "package net.neoforged.neoforge.client.event; public abstract class RenderLivingEvent {}",
                    "net/neoforged/neoforge/client/event/RenderTooltipEvent.java" to "package net.neoforged.neoforge.client.event; public abstract class RenderTooltipEvent {}",
                    "net/neoforged/neoforge/client/event/ViewportEvent.java" to "package net.neoforged.neoforge.client.event; public abstract class ViewportEvent {}",
                    "net/neoforged/neoforge/client/model/data/ModelData.java" to "package net.neoforged.neoforge.client.model.data; public class ModelData {}",
                    "net/neoforged/neoforge/client/settings/KeyConflictContext.java" to "package net.neoforged.neoforge.client.settings; public enum KeyConflictContext { UNIVERSAL }",
                    "net/neoforged/neoforge/common/Tags.java" to "package net.neoforged.neoforge.common; public class Tags {}",
                    "net/neoforged/neoforge/common/SoundActions.java" to "package net.neoforged.neoforge.common; public class SoundActions {}",
                    "net/neoforged/neoforge/common/crafting/CraftingHelper.java" to "package net.neoforged.neoforge.common.crafting; public class CraftingHelper {}",
                    "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}",
                    "net/neoforged/neoforge/common/data/LanguageProvider.java" to "package net.neoforged.neoforge.common.data; public abstract class LanguageProvider {}",
                    "net/neoforged/neoforge/common/data/BlockTagsProvider.java" to "package net.neoforged.neoforge.common.data; public abstract class BlockTagsProvider {}",
                    "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java" to "package net.neoforged.neoforge.common.loot; public interface IGlobalLootModifier {}",
                    "net/neoforged/neoforge/common/loot/LootModifier.java" to "package net.neoforged.neoforge.common.loot; public abstract class LootModifier {}",
                    "net/neoforged/neoforge/common/util/FakePlayer.java" to "package net.neoforged.neoforge.common.util; public class FakePlayer {}",
                    "net/neoforged/neoforge/common/util/FakePlayerFactory.java" to "package net.neoforged.neoforge.common.util; public class FakePlayerFactory {}",
                    "net/neoforged/neoforge/common/util/INBTSerializable.java" to "package net.neoforged.neoforge.common.util; public interface INBTSerializable<T> {}",
                    "net/neoforged/neoforge/common/util/Lazy.java" to "package net.neoforged.neoforge.common.util; public interface Lazy<T> {}",
                    "net/neoforged/neoforge/common/world/BiomeModifier.java" to "package net.neoforged.neoforge.common.world; public interface BiomeModifier {}",
                    "net/neoforged/neoforge/common/world/StructureModifier.java" to "package net.neoforged.neoforge.common.world; public interface StructureModifier {}",
                    "net/neoforged/neoforge/event/CommandEvent.java" to "package net.neoforged.neoforge.event; public class CommandEvent {}",
                    "net/neoforged/neoforge/event/ItemAttributeModifierEvent.java" to "package net.neoforged.neoforge.event; public class ItemAttributeModifierEvent {}",
                    "net/neoforged/neoforge/event/LootTableLoadEvent.java" to "package net.neoforged.neoforge.event; public class LootTableLoadEvent {}",
                    "net/neoforged/neoforge/event/OnDatapackSyncEvent.java" to "package net.neoforged.neoforge.event; public class OnDatapackSyncEvent {}",
                    "net/neoforged/neoforge/event/RegisterCommandsEvent.java" to "package net.neoforged.neoforge.event; public class RegisterCommandsEvent {}",
                    "net/neoforged/neoforge/event/ServerChatEvent.java" to "package net.neoforged.neoforge.event; public class ServerChatEvent {}",
                    "net/neoforged/neoforge/event/TagsUpdatedEvent.java" to "package net.neoforged.neoforge.event; public class TagsUpdatedEvent {}",
                    "net/neoforged/neoforge/event/entity/living/LivingIncomingDamageEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class LivingIncomingDamageEvent {}",
                    "net/neoforged/neoforge/event/entity/living/LivingDeathEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class LivingDeathEvent {}",
                    "net/neoforged/neoforge/event/entity/living/LivingDropsEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class LivingDropsEvent {}",
                    "net/neoforged/neoforge/event/entity/living/LivingFallEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class LivingFallEvent {}",
                    "net/neoforged/neoforge/event/entity/living/LivingHealEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class LivingHealEvent {}",
                    "net/neoforged/neoforge/event/entity/player/AttackEntityEvent.java" to "package net.neoforged.neoforge.event.entity.player; public class AttackEntityEvent {}",
                    "net/neoforged/neoforge/event/entity/player/BonemealEvent.java" to "package net.neoforged.neoforge.event.entity.player; public class BonemealEvent {}",
                    "net/neoforged/neoforge/event/entity/player/CriticalHitEvent.java" to "package net.neoforged.neoforge.event.entity.player; public class CriticalHitEvent {}",
                    "net/neoforged/neoforge/event/entity/player/PlayerInteractEvent.java" to "package net.neoforged.neoforge.event.entity.player; public abstract class PlayerInteractEvent {}",
                    "net/neoforged/neoforge/event/level/BlockEvent.java" to "package net.neoforged.neoforge.event.level; public abstract class BlockEvent {}",
                    "net/neoforged/neoforge/event/level/ChunkEvent.java" to "package net.neoforged.neoforge.event.level; public abstract class ChunkEvent {}",
                    "net/neoforged/neoforge/event/level/ExplosionEvent.java" to "package net.neoforged.neoforge.event.level; public abstract class ExplosionEvent {}",
                    "net/neoforged/neoforge/event/level/LevelEvent.java" to "package net.neoforged.neoforge.event.level; public abstract class LevelEvent {}",
                    "net/neoforged/neoforge/event/server/ServerAboutToStartEvent.java" to "package net.neoforged.neoforge.event.server; public class ServerAboutToStartEvent {}",
                    "net/neoforged/neoforge/event/server/ServerStartingEvent.java" to "package net.neoforged.neoforge.event.server; public class ServerStartingEvent {}",
                    "net/neoforged/neoforge/event/server/ServerStartedEvent.java" to "package net.neoforged.neoforge.event.server; public class ServerStartedEvent {}",
                    "net/neoforged/neoforge/event/server/ServerStoppingEvent.java" to "package net.neoforged.neoforge.event.server; public class ServerStoppingEvent {}",
                    "net/neoforged/neoforge/event/server/ServerStoppedEvent.java" to "package net.neoforged.neoforge.event.server; public class ServerStoppedEvent {}",
                    "net/neoforged/neoforge/fluids/FluidStack.java" to "package net.neoforged.neoforge.fluids; public class FluidStack {}",
                    "net/neoforged/neoforge/fluids/FluidType.java" to "package net.neoforged.neoforge.fluids; public class FluidType {}",
                    "net/neoforged/neoforge/fluids/FluidUtil.java" to "package net.neoforged.neoforge.fluids; public class FluidUtil {}",
                    "net/neoforged/neoforge/fluids/capability/IFluidHandler.java" to "package net.neoforged.neoforge.fluids.capability; public interface IFluidHandler {}",
                    "net/neoforged/neoforge/items/ItemStackHandler.java" to "package net.neoforged.neoforge.items; public class ItemStackHandler {}",
                    "net/neoforged/neoforge/items/SlotItemHandler.java" to "package net.neoforged.neoforge.items; public class SlotItemHandler {}",
                    "net/neoforged/neoforge/registries/DeferredRegister.java" to "package net.neoforged.neoforge.registries; public class DeferredRegister<T> {}",
                    "net/neoforged/neoforge/registries/RegisterEvent.java" to "package net.neoforged.neoforge.registries; public class RegisterEvent {}",
                    "net/neoforged/neoforge/server/ServerLifecycleHooks.java" to "package net.neoforged.neoforge.server; public class ServerLifecycleHooks {}",
                    "net/neoforged/neoforge/server/permission/PermissionAPI.java" to "package net.neoforged.neoforge.server.permission; public class PermissionAPI {}",
                    "net/neoforged/neoforge/server/permission/nodes/PermissionNode.java" to "package net.neoforged.neoforge.server.permission.nodes; public class PermissionNode<T> {}",
                ),
            )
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
            assertTrue(ok, "Synthetic NeoForge 1.21.1 SDK stub compilation failed for $outJar")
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
    }
}

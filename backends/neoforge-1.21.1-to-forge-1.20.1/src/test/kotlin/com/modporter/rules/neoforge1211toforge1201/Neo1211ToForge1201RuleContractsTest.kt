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
 * Synthetic-SDK contract suite for declarative rule contracts under `docs/rules/contracts/` on
 * `neoforge-1.21.1-to-forge-1.20.1`.
 *
 * Keeps all project directories holding synthetic SDK JARs under a process-scoped temp root
 * (never `@TempDir`) so `JarTypeSolver` ZIP handles do not break Windows cleanup.
 */
class Neo1211ToForge1201RuleContractsTest {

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
            mod_id=contractstest
            mod_version=1.0.0
            mod_group_id=com.example.contracts
        """.trimIndent() + "\n",
        "settings.gradle" to "rootProject.name = 'contractstest'\n",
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
    fun `synthetic SDK classpath resolves jar and rewrites reviewed vanilla and NeoForge backport contracts`() {
        val project = createSyntheticProject(
            "positive",
            mapOf(
                "src/main/java/com/example/contracts/VanillaBackportContracts.java" to """
                    package com.example.contracts;

                    import com.mojang.blaze3d.vertex.MeshData;
                    import net.minecraft.client.gui.screens.options.OptionsScreen;
                    import net.minecraft.core.dispenser.BlockSource;
                    import net.minecraft.world.level.block.EnchantingTableBlock;
                    import net.minecraft.world.level.block.entity.EnchantingTableBlockEntity;
                    import net.minecraft.world.level.chunk.status.ChunkStatus;
                    import net.minecraft.world.level.pathfinder.PathType;

                    public class VanillaBackportContracts {
                        public MeshData mesh;
                        public OptionsScreen screen;
                        public BlockSource source;
                        public EnchantingTableBlock tableBlock;
                        public EnchantingTableBlockEntity tableEntity;
                        public ChunkStatus chunkStatus;
                        public PathType pathType;
                    }
                """.trimIndent() + "\n",
                "src/main/java/com/example/contracts/LoaderBackportContracts.java" to """
                    package com.example.contracts;

                    import net.minecraft.world.item.Item;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.api.distmarker.OnlyIn;
                    import net.neoforged.bus.api.Event;
                    import net.neoforged.bus.api.EventPriority;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.ModList;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.fml.event.config.ModConfigEvent;
                    import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
                    import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
                    import net.neoforged.fml.loading.FMLEnvironment;
                    import net.neoforged.neoforge.capabilities.Capabilities;
                    import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
                    import net.neoforged.neoforge.client.extensions.IBakedModelExtension;
                    import net.neoforged.neoforge.client.extensions.IGuiGraphicsExtension;
                    import net.neoforged.neoforge.common.DeferredSpawnEggItem;
                    import net.neoforged.neoforge.common.IShearable;
                    import net.neoforged.neoforge.common.ModConfigSpec;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.common.extensions.IBlockEntityExtension;
                    import net.neoforged.neoforge.common.extensions.IBlockExtension;
                    import net.neoforged.neoforge.common.extensions.IBlockStateExtension;
                    import net.neoforged.neoforge.common.extensions.IEntityExtension;
                    import net.neoforged.neoforge.common.extensions.IFluidExtension;
                    import net.neoforged.neoforge.common.extensions.IItemExtension;
                    import net.neoforged.neoforge.common.extensions.IItemStackExtension;
                    import net.neoforged.neoforge.common.extensions.ILivingEntityExtension;
                    import net.neoforged.neoforge.common.extensions.IPlayerExtension;
                    import net.neoforged.neoforge.common.extensions.ITransformationExtension;
                    import net.neoforged.neoforge.event.EventHooks;
                    import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
                    import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
                    import net.neoforged.neoforge.gametest.GameTestHooks;
                    import net.neoforged.neoforge.items.IItemHandler;
                    import net.neoforged.neoforge.registries.DeferredHolder;
                    import net.neoforged.neoforge.registries.NeoForgeRegistries;

                    public class LoaderBackportContracts {
                        public Dist dist;
                        public Event event;
                        public EventPriority priority;
                        public IEventBus bus;
                        public ModList mods;
                        public ModConfig config;
                        public ModConfigEvent configEvent;
                        public FMLCommonSetupEvent commonSetup;
                        public FMLClientSetupEvent clientSetup;
                        public FMLEnvironment env;
                        public Capabilities capabilities;
                        public RenderGuiLayerEvent guiLayerEvent;
                        public DeferredSpawnEggItem spawnEgg;
                        public IShearable shearable;
                        public ModConfigSpec spec;
                        public NeoForge forge;
                        public IBakedModelExtension bakedModelExt;
                        public IBlockEntityExtension beExt;
                        public IBlockExtension blockExt;
                        public IBlockStateExtension stateExt;
                        public IEntityExtension entityExt;
                        public IFluidExtension fluidExt;
                        public IGuiGraphicsExtension guiExt;
                        public IItemExtension itemExt;
                        public IItemStackExtension stackExt;
                        public ILivingEntityExtension livingExt;
                        public IPlayerExtension playerExt;
                        public ITransformationExtension transformExt;
                        public EventHooks hooks;
                        public FinalizeSpawnEvent spawnEvent;
                        public FluidTank tank;
                        public GameTestHooks gameTestHooks;
                        public IItemHandler itemHandler;
                        public DeferredHolder<Item, Item> holder;
                        public NeoForgeRegistries registries;

                        @OnlyIn(Dist.CLIENT)
                        @SubscribeEvent
                        public void onEvent(Event e) {}
                    }
                """.trimIndent() + "\n",
            ),
        )

        val symbols = Neo1211SourceClasspath(context())
        symbols.analyze(project)
        assertTrue(symbols.resolved, "Expected synthetic NeoForge 1.21.1 SDK jar to resolve")
        assertTrue(
            symbols.resolvedJars.any { it.fileName.toString() == "neoforge-21.1.230-synthetic.jar" },
            "Expected synthetic jar in resolvedJars: ${symbols.resolvedJars}",
        )

        val result = runPipeline(project)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))

        val vanilla = project.resolve("src/main/java/com/example/contracts/VanillaBackportContracts.java").readText()
        assertTrue("import com.mojang.blaze3d.vertex.BufferBuilder.RenderedBuffer;" in vanilla, vanilla)
        assertTrue("public RenderedBuffer mesh;" in vanilla, vanilla)
        assertTrue("import net.minecraft.client.gui.screens.OptionsScreen;" in vanilla, vanilla)
        assertTrue("import net.minecraft.core.BlockSource;" in vanilla, vanilla)
        assertTrue("import net.minecraft.world.level.block.EnchantmentTableBlock;" in vanilla, vanilla)
        assertTrue("public EnchantmentTableBlock tableBlock;" in vanilla, vanilla)
        assertTrue("import net.minecraft.world.level.block.entity.EnchantmentTableBlockEntity;" in vanilla, vanilla)
        assertTrue("public EnchantmentTableBlockEntity tableEntity;" in vanilla, vanilla)
        assertTrue("import net.minecraft.world.level.chunk.ChunkStatus;" in vanilla, vanilla)
        assertTrue("import net.minecraft.world.level.pathfinder.BlockPathTypes;" in vanilla, vanilla)
        assertTrue("public BlockPathTypes pathType;" in vanilla, vanilla)
        assertFalse("net.minecraft.world.level.pathfinder.PathType" in vanilla, vanilla)
        assertFalse("net.minecraft.core.dispenser.BlockSource" in vanilla, vanilla)

        val loader = project.resolve("src/main/java/com/example/contracts/LoaderBackportContracts.java").readText()
        assertFalse("net.neoforged." in loader, "All reviewed NeoForge imports must rewrite:\n$loader")
        assertTrue("import net.minecraftforge.api.distmarker.Dist;" in loader, loader)
        assertTrue("import net.minecraftforge.api.distmarker.OnlyIn;" in loader, loader)
        assertTrue("import net.minecraftforge.eventbus.api.Event;" in loader, loader)
        assertTrue("import net.minecraftforge.eventbus.api.EventPriority;" in loader, loader)
        assertTrue("import net.minecraftforge.eventbus.api.IEventBus;" in loader, loader)
        assertTrue("import net.minecraftforge.eventbus.api.SubscribeEvent;" in loader, loader)
        assertTrue("import net.minecraftforge.fml.ModList;" in loader, loader)
        assertTrue("import net.minecraftforge.fml.config.ModConfig;" in loader, loader)
        assertTrue("import net.minecraftforge.fml.event.config.ModConfigEvent;" in loader, loader)
        assertTrue("import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;" in loader, loader)
        assertTrue("import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;" in loader, loader)
        assertTrue("import net.minecraftforge.fml.loading.FMLEnvironment;" in loader, loader)
        assertTrue("import net.minecraftforge.common.capabilities.ForgeCapabilities;" in loader, loader)
        assertTrue("public ForgeCapabilities capabilities;" in loader, loader)
        assertTrue("import net.minecraftforge.client.event.RenderGuiOverlayEvent;" in loader, loader)
        assertTrue("public RenderGuiOverlayEvent guiLayerEvent;" in loader, loader)
        assertTrue("import net.minecraftforge.common.ForgeSpawnEggItem;" in loader, loader)
        assertTrue("public ForgeSpawnEggItem spawnEgg;" in loader, loader)
        assertTrue("import net.minecraftforge.common.IForgeShearable;" in loader, loader)
        assertTrue("public IForgeShearable shearable;" in loader, loader)
        assertTrue("import net.minecraftforge.common.ForgeConfigSpec;" in loader, loader)
        assertTrue("public ForgeConfigSpec spec;" in loader, loader)
        assertTrue("import net.minecraftforge.common.MinecraftForge;" in loader, loader)
        assertTrue("public MinecraftForge forge;" in loader, loader)
        assertTrue("import net.minecraftforge.client.extensions.IForgeBakedModel;" in loader, loader)
        assertTrue("public IForgeBakedModel bakedModelExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeBlockEntity;" in loader, loader)
        assertTrue("public IForgeBlockEntity beExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeBlock;" in loader, loader)
        assertTrue("public IForgeBlock blockExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeBlockState;" in loader, loader)
        assertTrue("public IForgeBlockState stateExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeEntity;" in loader, loader)
        assertTrue("public IForgeEntity entityExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeFluid;" in loader, loader)
        assertTrue("public IForgeFluid fluidExt;" in loader, loader)
        assertTrue("import net.minecraftforge.client.extensions.IForgeGuiGraphics;" in loader, loader)
        assertTrue("public IForgeGuiGraphics guiExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeItem;" in loader, loader)
        assertTrue("public IForgeItem itemExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeItemStack;" in loader, loader)
        assertTrue("public IForgeItemStack stackExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeLivingEntity;" in loader, loader)
        assertTrue("public IForgeLivingEntity livingExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgePlayer;" in loader, loader)
        assertTrue("public IForgePlayer playerExt;" in loader, loader)
        assertTrue("import net.minecraftforge.common.extensions.IForgeTransformation;" in loader, loader)
        assertTrue("public IForgeTransformation transformExt;" in loader, loader)
        assertTrue("import net.minecraftforge.event.ForgeEventFactory;" in loader, loader)
        assertTrue("public ForgeEventFactory hooks;" in loader, loader)
        assertTrue("import net.minecraftforge.event.entity.living.MobSpawnEvent.FinalizeSpawn;" in loader, loader)
        assertTrue("public FinalizeSpawn spawnEvent;" in loader, loader)
        assertTrue("import net.minecraftforge.fluids.capability.templates.FluidTank;" in loader, loader)
        assertTrue("import net.minecraftforge.gametest.ForgeGameTestHooks;" in loader, loader)
        assertTrue("public ForgeGameTestHooks gameTestHooks;" in loader, loader)
        assertTrue("import net.minecraftforge.items.IItemHandler;" in loader, loader)
        assertTrue("import net.minecraftforge.registries.RegistryObject;" in loader, loader)
        assertTrue("public RegistryObject<Item> holder;" in loader, loader)
        assertTrue("import net.minecraftforge.registries.ForgeRegistries;" in loader, loader)
        assertTrue("public ForgeRegistries registries;" in loader, loader)
    }

    @Test
    fun `leaves unrelated custom symbols untouched and guards local collision and value shadows`() {
        val project = createSyntheticProject(
            "negative-unrelated-and-shadow",
            mapOf(
                "src/main/java/com/example/custom/ModConfigSpec.java" to "package com.example.custom; public class ModConfigSpec {}\n",
                "src/main/java/com/example/custom/IItemExtension.java" to "package com.example.custom; public interface IItemExtension {}\n",
                "src/main/java/com/example/custom/EnchantingTableBlock.java" to "package com.example.custom; public class EnchantingTableBlock {}\n",
                "src/main/java/com/example/custom/PathType.java" to "package com.example.custom; public enum PathType { OPEN }\n",
                "src/main/java/com/example/custom/EventHooks.java" to "package com.example.custom; public class EventHooks {}\n",
                "src/main/java/com/example/custom/FluidTank.java" to "package com.example.custom; public class FluidTank {}\n",
                "src/main/java/com/example/custom/Capabilities.java" to "package com.example.custom; public class Capabilities {}\n",
                "src/main/java/com/example/use/UnrelatedUse.java" to """
                    package com.example.use;

                    import com.example.custom.Capabilities;
                    import com.example.custom.EnchantingTableBlock;
                    import com.example.custom.EventHooks;
                    import com.example.custom.FluidTank;
                    import com.example.custom.IItemExtension;
                    import com.example.custom.ModConfigSpec;
                    import com.example.custom.PathType;

                    public class UnrelatedUse {
                        public ModConfigSpec spec;
                        public IItemExtension itemExt;
                        public EnchantingTableBlock table;
                        public PathType path = PathType.OPEN;
                        public EventHooks hooks;
                        public FluidTank tank;
                        public Capabilities cap;
                    }
                """.trimIndent() + "\n",
                "src/main/java/com/example/shadow/CollidingIForgeItem.java" to """
                    package com.example.shadow;

                    import net.neoforged.neoforge.common.extensions.IItemExtension;

                    public class CollidingIForgeItem {
                        public static class IForgeItem {
                            public static final int LOCAL_TAG = 7;
                        }
                        public IItemExtension ext;
                        public int tag = IForgeItem.LOCAL_TAG;
                    }
                """.trimIndent() + "\n",
                "src/main/java/com/example/shadow/ValueShadowPathType.java" to """
                    package com.example.shadow;

                    import net.minecraft.world.level.pathfinder.PathType;

                    public class ValueShadowPathType {
                        public static class Holder {
                            public int code() { return 1; }
                        }
                        public PathType field;
                        public int read(Holder PathType) {
                            return PathType.code();
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )

        val result = runPipeline(project)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))

        val unrelated = project.resolve("src/main/java/com/example/use/UnrelatedUse.java").readText()
        assertTrue("import com.example.custom.ModConfigSpec;" in unrelated, unrelated)
        assertTrue("import com.example.custom.IItemExtension;" in unrelated, unrelated)
        assertTrue("import com.example.custom.EnchantingTableBlock;" in unrelated, unrelated)
        assertTrue("import com.example.custom.PathType;" in unrelated, unrelated)
        assertTrue("import com.example.custom.EventHooks;" in unrelated, unrelated)
        assertTrue("import com.example.custom.FluidTank;" in unrelated, unrelated)
        assertTrue("import com.example.custom.Capabilities;" in unrelated, unrelated)
        assertFalse("ForgeConfigSpec" in unrelated, unrelated)
        assertFalse("IForgeItem" in unrelated, unrelated)
        assertFalse("EnchantmentTableBlock" in unrelated, unrelated)
        assertFalse("BlockPathTypes" in unrelated, unrelated)
        assertFalse("ForgeEventFactory" in unrelated, unrelated)
        assertFalse("ForgeCapabilities" in unrelated, unrelated)

        val colliding = project.resolve("src/main/java/com/example/shadow/CollidingIForgeItem.java").readText()
        assertTrue("public static class IForgeItem" in colliding, colliding)
        assertTrue("import net.neoforged.neoforge.common.extensions.IItemExtension;" in colliding, colliding)
        assertTrue("public IItemExtension ext;" in colliding, colliding)

        val shadowed = project.resolve("src/main/java/com/example/shadow/ValueShadowPathType.java").readText()
        assertTrue("import net.minecraft.world.level.pathfinder.BlockPathTypes;" in shadowed, shadowed)
        assertTrue("public BlockPathTypes field;" in shadowed, shadowed)
        assertTrue("return PathType.code();" in shadowed, "Value shadow must preserve parameter scope:\n$shadowed")
    }

    @Test
    fun `explicitly refuses AttachmentType, DataComponentType, unproven DataComponents, CustomPacketPayload, and nonexistent mixin target`() {
        val attachmentProject = createSyntheticProject(
            "refuse-attachment",
            mapOf(
                "src/main/java/com/example/refuse/BadAttachment.java" to """
                    package com.example.refuse;
                    import net.neoforged.neoforge.attachment.AttachmentType;
                    public class BadAttachment {
                        public AttachmentType<String> data;
                    }
                """.trimIndent() + "\n",
            ),
        )
        val attachmentRes = runPipeline(attachmentProject)
        assertTrue(attachmentRes.totalErrors > 0, "AttachmentType must fail loudly")
        assertTrue(
            attachmentRes.passResults.flatMap { it.errors }.any { "AttachmentType" in it },
            attachmentRes.passResults.flatMap { it.errors }.joinToString("\n"),
        )

        val dataCompProject = createSyntheticProject(
            "refuse-datacomponent",
            mapOf(
                "src/main/java/com/example/refuse/BadDataComp.java" to """
                    package com.example.refuse;
                    import net.minecraft.core.component.DataComponentType;
                    public class BadDataComp {
                        public DataComponentType<Integer> count;
                    }
                """.trimIndent() + "\n",
            ),
        )
        assertTrue(runPipeline(dataCompProject).totalErrors > 0, "DataComponentType must fail loudly")

        val unprovenCompProject = createSyntheticProject(
            "refuse-unproven-component",
            mapOf(
                "src/main/java/com/example/refuse/BadComponentConst.java" to """
                    package com.example.refuse;
                    import net.minecraft.core.component.DataComponents;
                    public class BadComponentConst {
                        public Object v = DataComponents.TOOL;
                    }
                """.trimIndent() + "\n",
            ),
        )
        assertTrue(runPipeline(unprovenCompProject).totalErrors > 0, "Unproven DataComponents.TOOL must fail loudly")

        val payloadProject = createSyntheticProject(
            "refuse-payload",
            mapOf(
                "src/main/java/com/example/refuse/BadPayload.java" to """
                    package com.example.refuse;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    public interface BadPayload extends CustomPacketPayload {}
                """.trimIndent() + "\n",
            ),
        )
        assertTrue(runPipeline(payloadProject).totalErrors > 0, "CustomPacketPayload must fail loudly")

        val badMixinProject = createSyntheticProject(
            "refuse-mixin",
            mapOf(
                "src/main/java/com/example/refuse/BadServerMixin.java" to """
                    package com.example.refuse;
                    import net.minecraft.server.MinecraftServer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.Inject;

                    @Mixin(MinecraftServer.class)
                    public class BadServerMixin {
                        @Inject(method = "definitelyNonExistent1201Method", at = {})
                        private void onMissing() {}
                    }
                """.trimIndent() + "\n",
            ),
        )
        val mixinRes = runPipeline(badMixinProject)
        assertTrue(mixinRes.totalErrors > 0, "Nonexistent @Mixin target method in Forge 1.20.1 must fail loudly")
        assertTrue(
            mixinRes.passResults.flatMap { it.errors }.any { "definitelyNonExistent1201Method" in it },
            mixinRes.passResults.flatMap { it.errors }.joinToString("\n"),
        )
    }

    companion object {
        // JarTypeSolver holds open ZIP file handles until JVM exit on Windows; keep JARs out of @TempDir.
        private val sdkTempRoot: Path = Files.createTempDirectory("modporter-neo1211-forge1201-contracts-").also {
            it.toFile().deleteOnExit()
        }

        private val syntheticSdkJar: Path by lazy {
            compileStubJar(
                sdkTempRoot.resolve("synthetic-sdk-build"),
                sdkTempRoot.resolve("neoforge-21.1.230-synthetic.jar"),
                mapOf(
                    "com/mojang/blaze3d/vertex/MeshData.java" to "package com.mojang.blaze3d.vertex; public class MeshData {}",
                    "net/minecraft/client/gui/screens/options/OptionsScreen.java" to "package net.minecraft.client.gui.screens.options; public class OptionsScreen {}",
                    "net/minecraft/core/dispenser/BlockSource.java" to "package net.minecraft.core.dispenser; public class BlockSource {}",
                    "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public interface DataComponentType<T> {}",
                    "net/minecraft/core/component/DataComponents.java" to "package net.minecraft.core.component; public class DataComponents { public static final Object TOOL = new Object(); }",
                    "net/minecraft/network/protocol/common/custom/CustomPacketPayload.java" to "package net.minecraft.network.protocol.common.custom; public interface CustomPacketPayload {}",
                    "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer {}",
                    "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
                    "net/minecraft/world/level/block/EnchantingTableBlock.java" to "package net.minecraft.world.level.block; public class EnchantingTableBlock {}",
                    "net/minecraft/world/level/block/entity/EnchantingTableBlockEntity.java" to "package net.minecraft.world.level.block.entity; public class EnchantingTableBlockEntity {}",
                    "net/minecraft/world/level/chunk/status/ChunkStatus.java" to "package net.minecraft.world.level.chunk.status; public class ChunkStatus {}",
                    "net/minecraft/world/level/pathfinder/PathType.java" to "package net.minecraft.world.level.pathfinder; public enum PathType { OPEN }",
                    "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
                    "net/neoforged/api/distmarker/OnlyIn.java" to "package net.neoforged.api.distmarker; public @interface OnlyIn { Dist value(); }",
                    "net/neoforged/bus/api/Event.java" to "package net.neoforged.bus.api; public class Event {}",
                    "net/neoforged/bus/api/EventPriority.java" to "package net.neoforged.bus.api; public enum EventPriority { NORMAL }",
                    "net/neoforged/bus/api/IEventBus.java" to "package net.neoforged.bus.api; public interface IEventBus {}",
                    "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
                    "net/neoforged/fml/ModList.java" to "package net.neoforged.fml; public class ModList {}",
                    "net/neoforged/fml/config/ModConfig.java" to "package net.neoforged.fml.config; public class ModConfig {}",
                    "net/neoforged/fml/event/config/ModConfigEvent.java" to "package net.neoforged.fml.event.config; public class ModConfigEvent {}",
                    "net/neoforged/fml/event/lifecycle/FMLClientSetupEvent.java" to "package net.neoforged.fml.event.lifecycle; public class FMLClientSetupEvent {}",
                    "net/neoforged/fml/event/lifecycle/FMLCommonSetupEvent.java" to "package net.neoforged.fml.event.lifecycle; public class FMLCommonSetupEvent {}",
                    "net/neoforged/fml/loading/FMLEnvironment.java" to "package net.neoforged.fml.loading; public class FMLEnvironment {}",
                    "net/neoforged/neoforge/attachment/AttachmentType.java" to "package net.neoforged.neoforge.attachment; public class AttachmentType<T> {}",
                    "net/neoforged/neoforge/capabilities/Capabilities.java" to "package net.neoforged.neoforge.capabilities; public class Capabilities {}",
                    "net/neoforged/neoforge/client/event/RenderGuiLayerEvent.java" to "package net.neoforged.neoforge.client.event; public class RenderGuiLayerEvent {}",
                    "net/neoforged/neoforge/common/DeferredSpawnEggItem.java" to "package net.neoforged.neoforge.common; public class DeferredSpawnEggItem {}",
                    "net/neoforged/neoforge/common/IShearable.java" to "package net.neoforged.neoforge.common; public interface IShearable {}",
                    "net/neoforged/neoforge/common/ModConfigSpec.java" to "package net.neoforged.neoforge.common; public class ModConfigSpec {}",
                    "net/neoforged/neoforge/common/NeoForge.java" to "package net.neoforged.neoforge.common; public class NeoForge {}",
                    "net/neoforged/neoforge/client/extensions/IBakedModelExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IBakedModelExtension {}",
                    "net/neoforged/neoforge/client/extensions/IGuiGraphicsExtension.java" to "package net.neoforged.neoforge.client.extensions; public interface IGuiGraphicsExtension {}",
                    "net/neoforged/neoforge/common/extensions/IBlockEntityExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IBlockEntityExtension {}",
                    "net/neoforged/neoforge/common/extensions/IBlockExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IBlockExtension {}",
                    "net/neoforged/neoforge/common/extensions/IBlockStateExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IBlockStateExtension {}",
                    "net/neoforged/neoforge/common/extensions/IEntityExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IEntityExtension {}",
                    "net/neoforged/neoforge/common/extensions/IFluidExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IFluidExtension {}",
                    "net/neoforged/neoforge/common/extensions/IItemExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IItemExtension {}",
                    "net/neoforged/neoforge/common/extensions/IItemStackExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IItemStackExtension {}",
                    "net/neoforged/neoforge/common/extensions/ILivingEntityExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface ILivingEntityExtension {}",
                    "net/neoforged/neoforge/common/extensions/IPlayerExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface IPlayerExtension {}",
                    "net/neoforged/neoforge/common/extensions/ITransformationExtension.java" to "package net.neoforged.neoforge.common.extensions; public interface ITransformationExtension {}",
                    "net/neoforged/neoforge/event/EventHooks.java" to "package net.neoforged.neoforge.event; public class EventHooks {}",
                    "net/neoforged/neoforge/event/entity/living/FinalizeSpawnEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class FinalizeSpawnEvent {}",
                    "net/neoforged/neoforge/fluids/capability/templates/FluidTank.java" to "package net.neoforged.neoforge.fluids.capability.templates; public class FluidTank {}",
                    "net/neoforged/neoforge/gametest/GameTestHooks.java" to "package net.neoforged.neoforge.gametest; public class GameTestHooks {}",
                    "net/neoforged/neoforge/items/IItemHandler.java" to "package net.neoforged.neoforge.items; public interface IItemHandler {}",
                    "net/neoforged/neoforge/registries/DeferredHolder.java" to "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> {}",
                    "net/neoforged/neoforge/registries/NeoForgeRegistries.java" to "package net.neoforged.neoforge.registries; public class NeoForgeRegistries {}",
                    "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
                    "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String method(); String[] at(); }",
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

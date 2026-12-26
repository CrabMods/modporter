package com.modporter.rules.neoforge1211toforge1201

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Common, event, fluid, item, registry, and server synthetic-SDK positive and negative contract
 * suite covering all 201 Wave 16 declarative rule contracts on `neoforge-1.21.1-to-forge-1.20.1`
 * (69 common/data/energy/gametest/util, 68 events, 25 fluids/items, 39 registries/server).
 *
 * Keeps all project directories holding synthetic SDK JARs under a process-scoped temp root
 * (never `@TempDir`) so `JarTypeSolver` ZIP handles do not break Windows cleanup.
 */
class Neo1211ToForge1201ServerCommonContractsTest {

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
            mod_id=w16backport
            mod_version=1.0.0
            mod_group_id=com.example.w16
        """.trimIndent() + "\n",
        "settings.gradle" to "rootProject.name = 'w16backport'\n",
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
    fun `api-types table binds all 201 Wave 16 common, event, fluid, item, registry, and server verifiedInBothSdks contracts`() {
        val (verifiedMap, targetCounts) = loadVerifiedApiTypes()
        assertEquals(201, ALL_WAVE16_PAIRS.size)
        for ((from, to) in ALL_WAVE16_PAIRS) {
            val actual = assertNotNull(verifiedMap[from], "Expected verifiedInBothSdks=true binding for $from")
            assertEquals(to, actual, "Target mismatch in api-types.json for $from")
            assertEquals(1, targetCounts[to], "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 201 Wave 16 common, event, fluid, item, registry, and server NeoForge 1_21_1 backport contracts with synthetic SDK`() {
        val groups = listOf(
            "CommonAndCoreContracts" to COMMON_PAIRS,
            "EventContracts" to EVENT_PAIRS,
            "FluidAndItemContracts" to FLUID_ITEM_PAIRS,
            "RegistryAndServerContracts" to REGISTRY_SERVER_PAIRS,
        )

        val javaFiles = groups.associate { (className, pairs) ->
            "src/main/java/com/example/w16/$className.java" to buildString {
                appendLine("package com.example.w16;")
                appendLine()
                for ((from, _) in pairs) {
                    appendLine("import $from;")
                }
                appendLine()
                appendLine("public class $className {")
                pairs.forEachIndexed { idx, (from, _) ->
                    val simple = from.substringAfterLast('.')
                    appendLine("    public $simple ref$idx;")
                }
                appendLine("}")
            }
        }

        val project = createSyntheticProject("w16-positive", javaFiles)
        val result = runPipeline(project)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))

        for ((className, pairs) in groups) {
            val out = project.resolve("src/main/java/com/example/w16/$className.java").readText()
            pairs.forEachIndexed { idx, (from, to) ->
                assertTrue("import $to;" in out, "Missing rewritten import $to in $className.java")
                assertFalse("import $from;" in out, "Stale import remained $from in $className.java")
                val targetSimple = to.substringAfterLast('.')
                assertTrue(
                    "public $targetSimple ref$idx;" in out || "public $to ref$idx;" in out,
                    "Expected rewritten field type $targetSimple (or $to) for ref$idx in $className.java",
                )
            }
        }
    }

    @Test
    fun `leaves custom same-name classes untouched across Wave 16 common, event, fluid, item, registry, and server symbols`() {
        val customNames = listOf(
            "BasicItemListing",
            "SoundAction",
            "DifferenceIngredient",
            "DifficultyChangeEvent",
            "PotionBrewEvent",
            "EnderManAngerEvent",
            "MobSpawnEvent",
            "DispenseFluidContainer",
            "FluidHandlerItemStack",
            "EntityEquipmentInvWrapper",
            "DataPackRegistriesHooks",
            "HolderSetType",
            "GenerateCommand",
            "TimeTracker",
        )

        val files = linkedMapOf<String, String>()
        for (name in customNames) {
            files["src/main/java/com/example/custom/$name.java"] = "package com.example.custom; public class $name {}\n"
        }

        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave16Symbols {")
            customNames.forEachIndexed { idx, name ->
                appendLine("    public $name local$idx;")
            }
            appendLine("}")
        }
        files["src/main/java/com/example/use/CustomWave16Symbols.java"] = beforeUnrelated

        val project = createSyntheticProject("w16-negative", files)
        val result = runPipeline(project)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))

        val out = project.resolve("src/main/java/com/example/use/CustomWave16Symbols.java").readText()
        assertEquals(beforeUnrelated, out, "Unrelated custom symbols must stay unchanged")
        assertFalse("net.minecraftforge." in out, out)
    }

    companion object {
        private val COMMON_PAIRS: List<Pair<String, String>> = listOf(
            "net.neoforged.neoforge.common.BasicItemListing" to "net.minecraftforge.common.BasicItemListing",
            "net.neoforged.neoforge.common.CreativeModeTabRegistry" to "net.minecraftforge.common.CreativeModeTabRegistry",
            "net.neoforged.neoforge.common.FarmlandWaterManager" to "net.minecraftforge.common.FarmlandWaterManager",
            "net.neoforged.neoforge.common.IMinecartCollisionHandler" to "net.minecraftforge.common.IMinecartCollisionHandler",
            "net.neoforged.neoforge.common.LenientUnboundedMapCodec" to "net.minecraftforge.common.LenientUnboundedMapCodec",
            "net.neoforged.neoforge.common.SoundAction" to "net.minecraftforge.common.SoundAction",
            "net.neoforged.neoforge.common.UsernameCache" to "net.minecraftforge.common.UsernameCache",
            "net.neoforged.neoforge.common.VillagerTradingManager" to "net.minecraftforge.common.VillagerTradingManager",
            "net.neoforged.neoforge.common.WorldWorkerManager" to "net.minecraftforge.common.WorldWorkerManager",
            "net.neoforged.neoforge.common.brewing.BrewingRecipe" to "net.minecraftforge.common.brewing.BrewingRecipe",
            "net.neoforged.neoforge.common.brewing.BrewingRecipeRegistry" to "net.minecraftforge.common.brewing.BrewingRecipeRegistry",
            "net.neoforged.neoforge.common.brewing.IBrewingRecipe" to "net.minecraftforge.common.brewing.IBrewingRecipe",
            "net.neoforged.neoforge.common.command.EntitySelectorManager" to "net.minecraftforge.common.command.EntitySelectorManager",
            "net.neoforged.neoforge.common.command.IEntitySelectorType" to "net.minecraftforge.common.command.IEntitySelectorType",
            "net.neoforged.neoforge.common.crafting.CompoundIngredient" to "net.minecraftforge.common.crafting.CompoundIngredient",
            "net.neoforged.neoforge.common.crafting.DifferenceIngredient" to "net.minecraftforge.common.crafting.DifferenceIngredient",
            "net.neoforged.neoforge.common.crafting.IRecipeContainer" to "net.minecraftforge.common.crafting.IRecipeContainer",
            "net.neoforged.neoforge.common.crafting.IntersectionIngredient" to "net.minecraftforge.common.crafting.IntersectionIngredient",
            "net.neoforged.neoforge.common.data.DatapackBuiltinEntriesProvider" to "net.minecraftforge.common.data.DatapackBuiltinEntriesProvider",
            "net.neoforged.neoforge.common.data.JsonCodecProvider" to "net.minecraftforge.common.data.JsonCodecProvider",
            "net.neoforged.neoforge.common.data.ParticleDescriptionProvider" to "net.minecraftforge.common.data.ParticleDescriptionProvider",
            "net.neoforged.neoforge.common.data.SoundDefinition" to "net.minecraftforge.common.data.SoundDefinition",
            "net.neoforged.neoforge.common.data.SpriteSourceProvider" to "net.minecraftforge.common.data.SpriteSourceProvider",
            "net.neoforged.neoforge.common.loot.LootModifierManager" to "net.minecraftforge.common.loot.LootModifierManager",
            "net.neoforged.neoforge.common.loot.LootTableIdCondition" to "net.minecraftforge.common.loot.LootTableIdCondition",
            "net.neoforged.neoforge.common.property.Properties" to "net.minecraftforge.common.property.Properties",
            "net.neoforged.neoforge.common.ticket.AABBTicket" to "net.minecraftforge.common.ticket.AABBTicket",
            "net.neoforged.neoforge.common.ticket.ChunkTicketManager" to "net.minecraftforge.common.ticket.ChunkTicketManager",
            "net.neoforged.neoforge.common.ticket.ITicketGetter" to "net.minecraftforge.common.ticket.ITicketGetter",
            "net.neoforged.neoforge.common.ticket.ITicketManager" to "net.minecraftforge.common.ticket.ITicketManager",
            "net.neoforged.neoforge.common.ticket.SimpleTicket" to "net.minecraftforge.common.ticket.SimpleTicket",
            "net.neoforged.neoforge.common.util.BlockSnapshot" to "net.minecraftforge.common.util.BlockSnapshot",
            "net.neoforged.neoforge.common.util.CenterChunkPosComparator" to "net.minecraftforge.common.util.CenterChunkPosComparator",
            "net.neoforged.neoforge.common.util.ConcatenatedListView" to "net.minecraftforge.common.util.ConcatenatedListView",
            "net.neoforged.neoforge.common.util.DummySavedData" to "net.minecraftforge.common.util.DummySavedData",
            "net.neoforged.neoforge.common.util.HexDumper" to "net.minecraftforge.common.util.HexDumper",
            "net.neoforged.neoforge.common.util.ItemStackMap" to "net.minecraftforge.common.util.ItemStackMap",
            "net.neoforged.neoforge.common.util.JsonUtils" to "net.minecraftforge.common.util.JsonUtils",
            "net.neoforged.neoforge.common.util.LogMessageAdapter" to "net.minecraftforge.common.util.LogMessageAdapter",
            "net.neoforged.neoforge.common.util.LogicalSidedProvider" to "net.minecraftforge.common.util.LogicalSidedProvider",
            "net.neoforged.neoforge.common.util.MutableHashedLinkedMap" to "net.minecraftforge.common.util.MutableHashedLinkedMap",
            "net.neoforged.neoforge.common.util.RecipeMatcher" to "net.minecraftforge.common.util.RecipeMatcher",
            "net.neoforged.neoforge.common.util.Size2i" to "net.minecraftforge.common.util.Size2i",
            "net.neoforged.neoforge.common.util.SortedProperties" to "net.minecraftforge.common.util.SortedProperties",
            "net.neoforged.neoforge.common.util.TablePrinter" to "net.minecraftforge.common.util.TablePrinter",
            "net.neoforged.neoforge.common.util.TextTable" to "net.minecraftforge.common.util.TextTable",
            "net.neoforged.neoforge.common.util.TransformationHelper" to "net.minecraftforge.common.util.TransformationHelper",
            "net.neoforged.neoforge.common.util.TriPredicate" to "net.minecraftforge.common.util.TriPredicate",
            "net.neoforged.neoforge.common.world.BiomeGenerationSettingsBuilder" to "net.minecraftforge.common.world.BiomeGenerationSettingsBuilder",
            "net.neoforged.neoforge.common.world.BiomeSpecialEffectsBuilder" to "net.minecraftforge.common.world.BiomeSpecialEffectsBuilder",
            "net.neoforged.neoforge.common.world.ClimateSettingsBuilder" to "net.minecraftforge.common.world.ClimateSettingsBuilder",
            "net.neoforged.neoforge.common.world.MobSpawnSettingsBuilder" to "net.minecraftforge.common.world.MobSpawnSettingsBuilder",
            "net.neoforged.neoforge.common.world.ModifiableBiomeInfo" to "net.minecraftforge.common.world.ModifiableBiomeInfo",
            "net.neoforged.neoforge.common.world.ModifiableStructureInfo" to "net.minecraftforge.common.world.ModifiableStructureInfo",
            "net.neoforged.neoforge.common.world.NoneBiomeModifier" to "net.minecraftforge.common.world.NoneBiomeModifier",
            "net.neoforged.neoforge.common.world.NoneStructureModifier" to "net.minecraftforge.common.world.NoneStructureModifier",
            "net.neoforged.neoforge.common.world.PieceBeardifierModifier" to "net.minecraftforge.common.world.PieceBeardifierModifier",
            "net.neoforged.neoforge.common.world.StructureSettingsBuilder" to "net.minecraftforge.common.world.StructureSettingsBuilder",
            "net.neoforged.neoforge.data.loading.DatagenModLoader" to "net.minecraftforge.data.loading.DatagenModLoader",
            "net.neoforged.neoforge.energy.EmptyEnergyStorage" to "net.minecraftforge.energy.EmptyEnergyStorage",
            "net.neoforged.neoforge.forge.snapshots.ForgeSnapshotsMod" to "net.minecraftforge.forge.snapshots.ForgeSnapshotsMod",
            "net.neoforged.neoforge.forge.snapshots.ForgeSnapshotsModClient" to "net.minecraftforge.forge.snapshots.ForgeSnapshotsModClient",
            "net.neoforged.neoforge.gametest.BlockPosValueConverter" to "net.minecraftforge.gametest.BlockPosValueConverter",
            "net.neoforged.neoforge.gametest.GameTestHolder" to "net.minecraftforge.gametest.GameTestHolder",
            "net.neoforged.neoforge.gametest.PrefixGameTestTemplate" to "net.minecraftforge.gametest.PrefixGameTestTemplate",
            "net.neoforged.neoforge.internal.BrandingControl" to "net.minecraftforge.internal.BrandingControl",
            "net.neoforged.neoforge.logging.CrashReportExtender" to "net.minecraftforge.logging.CrashReportExtender",
            "net.neoforged.neoforge.logging.PacketDump" to "net.minecraftforge.logging.PacketDump",
            "net.neoforged.neoforge.resource.ResourcePackLoader" to "net.minecraftforge.resource.ResourcePackLoader",
        )

        private val EVENT_PAIRS: List<Pair<String, String>> = listOf(
            "net.neoforged.neoforge.event.DifficultyChangeEvent" to "net.minecraftforge.event.DifficultyChangeEvent",
            "net.neoforged.neoforge.event.GameShuttingDownEvent" to "net.minecraftforge.event.GameShuttingDownEvent",
            "net.neoforged.neoforge.event.GrindstoneEvent" to "net.minecraftforge.event.GrindstoneEvent",
            "net.neoforged.neoforge.event.ItemStackedOnOtherEvent" to "net.minecraftforge.event.ItemStackedOnOtherEvent",
            "net.neoforged.neoforge.event.ModMismatchEvent" to "net.minecraftforge.event.ModMismatchEvent",
            "net.neoforged.neoforge.event.PlayLevelSoundEvent" to "net.minecraftforge.event.PlayLevelSoundEvent",
            "net.neoforged.neoforge.event.RegisterGameTestsEvent" to "net.minecraftforge.event.RegisterGameTestsEvent",
            "net.neoforged.neoforge.event.RegisterStructureConversionsEvent" to "net.minecraftforge.event.RegisterStructureConversionsEvent",
            "net.neoforged.neoforge.event.VanillaGameEvent" to "net.minecraftforge.event.VanillaGameEvent",
            "net.neoforged.neoforge.event.brewing.PlayerBrewedPotionEvent" to "net.minecraftforge.event.brewing.PlayerBrewedPotionEvent",
            "net.neoforged.neoforge.event.brewing.PotionBrewEvent" to "net.minecraftforge.event.brewing.PotionBrewEvent",
            "net.neoforged.neoforge.event.enchanting.EnchantmentLevelSetEvent" to "net.minecraftforge.event.enchanting.EnchantmentLevelSetEvent",
            "net.neoforged.neoforge.event.entity.EntityAttributeModificationEvent" to "net.minecraftforge.event.entity.EntityAttributeModificationEvent",
            "net.neoforged.neoforge.event.entity.EntityEvent" to "net.minecraftforge.event.entity.EntityEvent",
            "net.neoforged.neoforge.event.entity.EntityMobGriefingEvent" to "net.minecraftforge.event.entity.EntityMobGriefingEvent",
            "net.neoforged.neoforge.event.entity.EntityMountEvent" to "net.minecraftforge.event.entity.EntityMountEvent",
            "net.neoforged.neoforge.event.entity.EntityStruckByLightningEvent" to "net.minecraftforge.event.entity.EntityStruckByLightningEvent",
            "net.neoforged.neoforge.event.entity.EntityTeleportEvent" to "net.minecraftforge.event.entity.EntityTeleportEvent",
            "net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent" to "net.minecraftforge.event.entity.EntityTravelToDimensionEvent",
            "net.neoforged.neoforge.event.entity.ProjectileImpactEvent" to "net.minecraftforge.event.entity.ProjectileImpactEvent",
            "net.neoforged.neoforge.event.entity.item.ItemEvent" to "net.minecraftforge.event.entity.item.ItemEvent",
            "net.neoforged.neoforge.event.entity.item.ItemExpireEvent" to "net.minecraftforge.event.entity.item.ItemExpireEvent",
            "net.neoforged.neoforge.event.entity.item.ItemTossEvent" to "net.minecraftforge.event.entity.item.ItemTossEvent",
            "net.neoforged.neoforge.event.entity.living.AnimalTameEvent" to "net.minecraftforge.event.entity.living.AnimalTameEvent",
            "net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent" to "net.minecraftforge.event.entity.living.BabyEntitySpawnEvent",
            "net.neoforged.neoforge.event.entity.living.EnderManAngerEvent" to "net.minecraftforge.event.entity.living.EnderManAngerEvent",
            "net.neoforged.neoforge.event.entity.living.LivingBreatheEvent" to "net.minecraftforge.event.entity.living.LivingBreatheEvent",
            "net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent" to "net.minecraftforge.event.entity.living.LivingChangeTargetEvent",
            "net.neoforged.neoforge.event.entity.living.LivingConversionEvent" to "net.minecraftforge.event.entity.living.LivingConversionEvent",
            "net.neoforged.neoforge.event.entity.living.LivingDestroyBlockEvent" to "net.minecraftforge.event.entity.living.LivingDestroyBlockEvent",
            "net.neoforged.neoforge.event.entity.living.LivingDrownEvent" to "net.minecraftforge.event.entity.living.LivingDrownEvent",
            "net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent" to "net.minecraftforge.event.entity.living.LivingEntityUseItemEvent",
            "net.neoforged.neoforge.event.entity.living.LivingEquipmentChangeEvent" to "net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent",
            "net.neoforged.neoforge.event.entity.living.LivingEvent" to "net.minecraftforge.event.entity.living.LivingEvent",
            "net.neoforged.neoforge.event.entity.living.LivingExperienceDropEvent" to "net.minecraftforge.event.entity.living.LivingExperienceDropEvent",
            "net.neoforged.neoforge.event.entity.living.LivingGetProjectileEvent" to "net.minecraftforge.event.entity.living.LivingGetProjectileEvent",
            "net.neoforged.neoforge.event.entity.living.LivingKnockBackEvent" to "net.minecraftforge.event.entity.living.LivingKnockBackEvent",
            "net.neoforged.neoforge.event.entity.living.LivingSwapItemsEvent" to "net.minecraftforge.event.entity.living.LivingSwapItemsEvent",
            "net.neoforged.neoforge.event.entity.living.LivingUseTotemEvent" to "net.minecraftforge.event.entity.living.LivingUseTotemEvent",
            "net.neoforged.neoforge.event.entity.living.MobEffectEvent" to "net.minecraftforge.event.entity.living.MobEffectEvent",
            "net.neoforged.neoforge.event.entity.living.MobSpawnEvent" to "net.minecraftforge.event.entity.living.MobSpawnEvent",
            "net.neoforged.neoforge.event.entity.player.AdvancementEvent" to "net.minecraftforge.event.entity.player.AdvancementEvent",
            "net.neoforged.neoforge.event.entity.player.AnvilRepairEvent" to "net.minecraftforge.event.entity.player.AnvilRepairEvent",
            "net.neoforged.neoforge.event.entity.player.ArrowLooseEvent" to "net.minecraftforge.event.entity.player.ArrowLooseEvent",
            "net.neoforged.neoforge.event.entity.player.ArrowNockEvent" to "net.minecraftforge.event.entity.player.ArrowNockEvent",
            "net.neoforged.neoforge.event.entity.player.ItemFishedEvent" to "net.minecraftforge.event.entity.player.ItemFishedEvent",
            "net.neoforged.neoforge.event.entity.player.PermissionsChangedEvent" to "net.minecraftforge.event.entity.player.PermissionsChangedEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerContainerEvent" to "net.minecraftforge.event.entity.player.PlayerContainerEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerDestroyItemEvent" to "net.minecraftforge.event.entity.player.PlayerDestroyItemEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerFlyableFallEvent" to "net.minecraftforge.event.entity.player.PlayerFlyableFallEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerNegotiationEvent" to "net.minecraftforge.event.entity.player.PlayerNegotiationEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerSetSpawnEvent" to "net.minecraftforge.event.entity.player.PlayerSetSpawnEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerSpawnPhantomsEvent" to "net.minecraftforge.event.entity.player.PlayerSpawnPhantomsEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerWakeUpEvent" to "net.minecraftforge.event.entity.player.PlayerWakeUpEvent",
            "net.neoforged.neoforge.event.entity.player.PlayerXpEvent" to "net.minecraftforge.event.entity.player.PlayerXpEvent",
            "net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent" to "net.minecraftforge.event.entity.player.TradeWithVillagerEvent",
            "net.neoforged.neoforge.event.furnace.FurnaceFuelBurnTimeEvent" to "net.minecraftforge.event.furnace.FurnaceFuelBurnTimeEvent",
            "net.neoforged.neoforge.event.level.AlterGroundEvent" to "net.minecraftforge.event.level.AlterGroundEvent",
            "net.neoforged.neoforge.event.level.ChunkDataEvent" to "net.minecraftforge.event.level.ChunkDataEvent",
            "net.neoforged.neoforge.event.level.ChunkTicketLevelUpdatedEvent" to "net.minecraftforge.event.level.ChunkTicketLevelUpdatedEvent",
            "net.neoforged.neoforge.event.level.ChunkWatchEvent" to "net.minecraftforge.event.level.ChunkWatchEvent",
            "net.neoforged.neoforge.event.level.NoteBlockEvent" to "net.minecraftforge.event.level.NoteBlockEvent",
            "net.neoforged.neoforge.event.level.PistonEvent" to "net.minecraftforge.event.level.PistonEvent",
            "net.neoforged.neoforge.event.level.SleepFinishedTimeEvent" to "net.minecraftforge.event.level.SleepFinishedTimeEvent",
            "net.neoforged.neoforge.event.server.ServerLifecycleEvent" to "net.minecraftforge.event.server.ServerLifecycleEvent",
            "net.neoforged.neoforge.event.village.VillageSiegeEvent" to "net.minecraftforge.event.village.VillageSiegeEvent",
            "net.neoforged.neoforge.event.village.VillagerTradesEvent" to "net.minecraftforge.event.village.VillagerTradesEvent",
            "net.neoforged.neoforge.event.village.WandererTradesEvent" to "net.minecraftforge.event.village.WandererTradesEvent",
        )

        private val FLUID_ITEM_PAIRS: List<Pair<String, String>> = listOf(
            "net.neoforged.neoforge.fluids.DispenseFluidContainer" to "net.minecraftforge.fluids.DispenseFluidContainer",
            "net.neoforged.neoforge.fluids.FluidActionResult" to "net.minecraftforge.fluids.FluidActionResult",
            "net.neoforged.neoforge.fluids.FluidInteractionRegistry" to "net.minecraftforge.fluids.FluidInteractionRegistry",
            "net.neoforged.neoforge.fluids.capability.IFluidHandlerItem" to "net.minecraftforge.fluids.capability.IFluidHandlerItem",
            "net.neoforged.neoforge.fluids.capability.templates.EmptyFluidHandler" to "net.minecraftforge.fluids.capability.templates.EmptyFluidHandler",
            "net.neoforged.neoforge.fluids.capability.templates.FluidHandlerItemStack" to "net.minecraftforge.fluids.capability.templates.FluidHandlerItemStack",
            "net.neoforged.neoforge.fluids.capability.templates.FluidHandlerItemStackSimple" to "net.minecraftforge.fluids.capability.templates.FluidHandlerItemStackSimple",
            "net.neoforged.neoforge.fluids.capability.templates.VoidFluidHandler" to "net.minecraftforge.fluids.capability.templates.VoidFluidHandler",
            "net.neoforged.neoforge.fluids.capability.wrappers.BlockWrapper" to "net.minecraftforge.fluids.capability.wrappers.BlockWrapper",
            "net.neoforged.neoforge.fluids.capability.wrappers.BucketPickupHandlerWrapper" to "net.minecraftforge.fluids.capability.wrappers.BucketPickupHandlerWrapper",
            "net.neoforged.neoforge.fluids.capability.wrappers.FluidBucketWrapper" to "net.minecraftforge.fluids.capability.wrappers.FluidBucketWrapper",
            "net.neoforged.neoforge.items.VanillaHopperItemHandler" to "net.minecraftforge.items.VanillaHopperItemHandler",
            "net.neoforged.neoforge.items.VanillaInventoryCodeHooks" to "net.minecraftforge.items.VanillaInventoryCodeHooks",
            "net.neoforged.neoforge.items.wrapper.CombinedInvWrapper" to "net.minecraftforge.items.wrapper.CombinedInvWrapper",
            "net.neoforged.neoforge.items.wrapper.EntityArmorInvWrapper" to "net.minecraftforge.items.wrapper.EntityArmorInvWrapper",
            "net.neoforged.neoforge.items.wrapper.EntityEquipmentInvWrapper" to "net.minecraftforge.items.wrapper.EntityEquipmentInvWrapper",
            "net.neoforged.neoforge.items.wrapper.EntityHandsInvWrapper" to "net.minecraftforge.items.wrapper.EntityHandsInvWrapper",
            "net.neoforged.neoforge.items.wrapper.InvWrapper" to "net.minecraftforge.items.wrapper.InvWrapper",
            "net.neoforged.neoforge.items.wrapper.PlayerArmorInvWrapper" to "net.minecraftforge.items.wrapper.PlayerArmorInvWrapper",
            "net.neoforged.neoforge.items.wrapper.PlayerInvWrapper" to "net.minecraftforge.items.wrapper.PlayerInvWrapper",
            "net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper" to "net.minecraftforge.items.wrapper.PlayerMainInvWrapper",
            "net.neoforged.neoforge.items.wrapper.PlayerOffhandInvWrapper" to "net.minecraftforge.items.wrapper.PlayerOffhandInvWrapper",
            "net.neoforged.neoforge.items.wrapper.RangedWrapper" to "net.minecraftforge.items.wrapper.RangedWrapper",
            "net.neoforged.neoforge.items.wrapper.RecipeWrapper" to "net.minecraftforge.items.wrapper.RecipeWrapper",
            "net.neoforged.neoforge.items.wrapper.SidedInvWrapper" to "net.minecraftforge.items.wrapper.SidedInvWrapper",
        )

        private val REGISTRY_SERVER_PAIRS: List<Pair<String, String>> = listOf(
            "net.neoforged.neoforge.registries.DataPackRegistriesHooks" to "net.minecraftforge.registries.DataPackRegistriesHooks",
            "net.neoforged.neoforge.registries.DataPackRegistryEvent" to "net.minecraftforge.registries.DataPackRegistryEvent",
            "net.neoforged.neoforge.registries.GameData" to "net.minecraftforge.registries.GameData",
            "net.neoforged.neoforge.registries.IdMappingEvent" to "net.minecraftforge.registries.IdMappingEvent",
            "net.neoforged.neoforge.registries.NewRegistryEvent" to "net.minecraftforge.registries.NewRegistryEvent",
            "net.neoforged.neoforge.registries.RegistryBuilder" to "net.minecraftforge.registries.RegistryBuilder",
            "net.neoforged.neoforge.registries.RegistryManager" to "net.minecraftforge.registries.RegistryManager",
            "net.neoforged.neoforge.registries.holdersets.AndHolderSet" to "net.minecraftforge.registries.holdersets.AndHolderSet",
            "net.neoforged.neoforge.registries.holdersets.AnyHolderSet" to "net.minecraftforge.registries.holdersets.AnyHolderSet",
            "net.neoforged.neoforge.registries.holdersets.CompositeHolderSet" to "net.minecraftforge.registries.holdersets.CompositeHolderSet",
            "net.neoforged.neoforge.registries.holdersets.HolderSetType" to "net.minecraftforge.registries.holdersets.HolderSetType",
            "net.neoforged.neoforge.registries.holdersets.ICustomHolderSet" to "net.minecraftforge.registries.holdersets.ICustomHolderSet",
            "net.neoforged.neoforge.registries.holdersets.NotHolderSet" to "net.minecraftforge.registries.holdersets.NotHolderSet",
            "net.neoforged.neoforge.registries.holdersets.OrHolderSet" to "net.minecraftforge.registries.holdersets.OrHolderSet",
            "net.neoforged.neoforge.server.LanguageHook" to "net.minecraftforge.server.LanguageHook",
            "net.neoforged.neoforge.server.command.CommandHelper" to "net.minecraftforge.server.command.CommandHelper",
            "net.neoforged.neoforge.server.command.ConfigCommand" to "net.minecraftforge.server.command.ConfigCommand",
            "net.neoforged.neoforge.server.command.DimensionsCommand" to "net.minecraftforge.server.command.DimensionsCommand",
            "net.neoforged.neoforge.server.command.EntityCommand" to "net.minecraftforge.server.command.EntityCommand",
            "net.neoforged.neoforge.server.command.EnumArgument" to "net.minecraftforge.server.command.EnumArgument",
            "net.neoforged.neoforge.server.command.GenerateCommand" to "net.minecraftforge.server.command.GenerateCommand",
            "net.neoforged.neoforge.server.command.ModIdArgument" to "net.minecraftforge.server.command.ModIdArgument",
            "net.neoforged.neoforge.server.command.ModListCommand" to "net.minecraftforge.server.command.ModListCommand",
            "net.neoforged.neoforge.server.command.TPSCommand" to "net.minecraftforge.server.command.TPSCommand",
            "net.neoforged.neoforge.server.command.TagsCommand" to "net.minecraftforge.server.command.TagsCommand",
            "net.neoforged.neoforge.server.command.TrackCommand" to "net.minecraftforge.server.command.TrackCommand",
            "net.neoforged.neoforge.server.console.ConsoleCommandCompleter" to "net.minecraftforge.server.console.ConsoleCommandCompleter",
            "net.neoforged.neoforge.server.console.TerminalHandler" to "net.minecraftforge.server.console.TerminalHandler",
            "net.neoforged.neoforge.server.loading.ServerModLoader" to "net.minecraftforge.server.loading.ServerModLoader",
            "net.neoforged.neoforge.server.permission.events.PermissionGatherEvent" to "net.minecraftforge.server.permission.events.PermissionGatherEvent",
            "net.neoforged.neoforge.server.permission.exceptions.UnregisteredPermissionException" to "net.minecraftforge.server.permission.exceptions.UnregisteredPermissionException",
            "net.neoforged.neoforge.server.permission.handler.DefaultPermissionHandler" to "net.minecraftforge.server.permission.handler.DefaultPermissionHandler",
            "net.neoforged.neoforge.server.permission.handler.IPermissionHandler" to "net.minecraftforge.server.permission.handler.IPermissionHandler",
            "net.neoforged.neoforge.server.permission.handler.IPermissionHandlerFactory" to "net.minecraftforge.server.permission.handler.IPermissionHandlerFactory",
            "net.neoforged.neoforge.server.permission.nodes.PermissionDynamicContext" to "net.minecraftforge.server.permission.nodes.PermissionDynamicContext",
            "net.neoforged.neoforge.server.permission.nodes.PermissionDynamicContextKey" to "net.minecraftforge.server.permission.nodes.PermissionDynamicContextKey",
            "net.neoforged.neoforge.server.permission.nodes.PermissionType" to "net.minecraftforge.server.permission.nodes.PermissionType",
            "net.neoforged.neoforge.server.permission.nodes.PermissionTypes" to "net.minecraftforge.server.permission.nodes.PermissionTypes",
            "net.neoforged.neoforge.server.timings.TimeTracker" to "net.minecraftforge.server.timings.TimeTracker",
        )

        private val ALL_WAVE16_PAIRS: List<Pair<String, String>> =
            COMMON_PAIRS + EVENT_PAIRS + FLUID_ITEM_PAIRS + REGISTRY_SERVER_PAIRS

        // JarTypeSolver holds open ZIP file handles until JVM exit on Windows; keep JARs out of @TempDir.
        private val sdkTempRoot: Path = Files.createTempDirectory("modporter-neo1211-forge1201-w16-contracts-").also {
            it.toFile().deleteOnExit()
        }

        private fun loadVerifiedApiTypes(): Pair<Map<String, String>, Map<String, Int>> {
            val stream = requireNotNull(
                Neo1211ToForge1201ApiPass::class.java.getResourceAsStream("/rules/neoforge1211toforge1201/api-types.json"),
            )
            val root = Json.parseToJsonElement(stream.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }).jsonObject
            val types = root.getValue("types").jsonArray
            val verified = linkedMapOf<String, String>()
            val targetCounts = linkedMapOf<String, Int>()
            for (el in types) {
                val obj = el.jsonObject
                val from = obj.getValue("from").jsonPrimitive.content
                val to = obj.getValue("to").jsonPrimitive.content
                targetCounts[to] = (targetCounts[to] ?: 0) + 1
                if (obj.size == 3 && obj["verifiedInBothSdks"]?.jsonPrimitive?.content == "true") {
                    verified[from] = to
                }
            }
            return verified to targetCounts
        }

        private val syntheticSdkJar: Path by lazy {
            val sources = ALL_WAVE16_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            compileStubJar(
                sdkTempRoot.resolve("synthetic-sdk-build"),
                sdkTempRoot.resolve("neoforge-21.1.230-w16-synthetic.jar"),
                sources,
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
            assertTrue(ok, "Synthetic NeoForge 1.21.1 Wave 16 SDK stub compilation failed for $outJar")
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

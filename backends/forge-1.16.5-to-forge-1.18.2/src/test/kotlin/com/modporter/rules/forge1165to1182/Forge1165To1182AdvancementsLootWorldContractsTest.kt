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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Advancements, command, loot, village, and world-storage synthetic-SDK positive and negative
 * contract suite covering all 246 Wave 15 declarative rule contracts (65 advancements/criteria,
 * 74 command/arguments/data accessors, 81 loot entries/conditions/functions, 7 village/POI, and
 * 19 world/map storage classes) on `forge-1.16.5-to-forge-1.18.2`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1165To1182AdvancementsLootWorldContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `binds all 246 Wave 15 advancements, command, loot, village, and world storage contracts to strictly 1-to-1 class-renames rows`() {
        val raw = requireNotNull(
            Forge1165To1182Mappings::class.java.getResourceAsStream("/routes/forge1165to1182/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw.filter { it.isNotBlank() }.map { line ->
            val cols = line.split('\t')
            cols[0] to cols[1]
        }
        val byFrom = rows.toMap()
        val targets = rows.map { it.second }

        assertEquals(246, ALL_WAVE15_PAIRS.size)
        for ((from, to) in ALL_WAVE15_PAIRS) {
            val actual = assertNotNull(byFrom[from], "Missing class-renames.tsv row for $from")
            assertEquals(to, actual, "Target mismatch in class-renames.tsv for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 246 Wave 15 advancements, command, loot, village, and world storage contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave15-adv-loot-world-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/advlootworld").createDirectories()

        val groups = listOf(
            "AdvancementContracts" to ADVANCEMENT_PAIRS,
            "CommandContracts" to COMMAND_MAIN_PAIRS,
            "CommandEmptyArgumentSerializerContract" to COMMAND_EMPTY_ARG_SERIALIZER_PAIR,
            "LootContracts" to LOOT_MAIN_PAIRS,
            "LootBuiltInTablesContract" to LOOT_BUILTIN_TABLES_PAIR,
            "VillageAndStorageContracts" to (VILLAGE_PAIRS + WORLD_STORAGE_PAIRS),
        )

        val generatedFiles = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.advlootworld;")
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
                },
            )
            file to pairs
        }

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        for ((file, pairs) in generatedFiles) {
            val out = file.readText()
            pairs.forEachIndexed { idx, (from, to) ->
                assertTrue("import $to;" in out, "Missing rewritten import $to in ${file.fileName}")
                assertFalse("import $from;" in out, "Stale import remained $from in ${file.fileName}")
                val targetSimple = to.substringAfterLast('.')
                assertTrue(
                    "public $targetSimple ref$idx;" in out || "public $to ref$idx;" in out,
                    "Expected rewritten field type $targetSimple (or $to) for ref$idx in ${file.fileName}",
                )
            }
        }

        val valRes = Forge1165To1182FmlValidationPass(ctx).analyze(modDir)
        assertEquals(0, valRes.errors.size, valRes.errors.joinToString("\n"))
    }

    @Test
    fun `leaves custom same-name classes untouched and withholds rewrites without SDK lock`() {
        val modDir = temp.resolve("wave15-adv-loot-world-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "AdvancementManager",
            "InventoryChangeTrigger",
            "ICommandSource",
            "BlockPosArgument",
            "ArgumentSerializer",
            "BlockDataAccessor",
            "LootTableManager",
            "LootTables",
            "MatchTool",
            "SetCount",
            "PointOfInterestManager",
            "GossipManager",
            "WorldSavedData",
            "SaveFormat",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave15Symbols.java")
        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave15Symbols {")
            customNames.forEachIndexed { idx, name ->
                appendLine("    public $name local$idx;")
            }
            appendLine("}")
        }
        unrelatedFile.writeText(beforeUnrelated)

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val out = unrelatedFile.readText()
        assertEquals(beforeUnrelated, out, "Unrelated custom symbols must stay unchanged")
        assertFalse("net.minecraft." in out, out)

        val missingSdkDir = temp.resolve("wave15-missing-sdk").createDirectories()
        val missingSdkPkg = missingSdkDir.resolve("src/main/java/com/example/nosdk").createDirectories()
        val sample = missingSdkPkg.resolve("NeedsSdk.java")
        val before = """
            package com.example.nosdk;

            import net.minecraft.world.storage.WorldSavedData;

            public class NeedsSdk {
                public WorldSavedData data;
            }
        """.trimIndent() + "\n"
        sample.writeText(before)

        val noSdkResult = Forge1165To1182TypedApiPass(Forge1165SdkContext(null)).analyze(missingSdkDir)
        assertTrue(noSdkResult.changes.isEmpty(), "Missing --sdk-lock must withhold all typed API rewrites")
        assertEquals(before, sample.readText(), "Source file must stay unchanged when SDK lock is missing")
    }

    companion object {
        private val ADVANCEMENT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.advancements.AdvancementManager" to "net.minecraft.server.ServerAdvancementManager",
            "net.minecraft.advancements.AdvancementTreeNode" to "net.minecraft.advancements.TreeNodePosition",
            "net.minecraft.advancements.FunctionManager" to "net.minecraft.server.ServerFunctionManager",
            "net.minecraft.advancements.ICriterionInstance" to "net.minecraft.advancements.CriterionTriggerInstance",
            "net.minecraft.advancements.ICriterionTrigger" to "net.minecraft.advancements.CriterionTrigger",
            "net.minecraft.advancements.IRequirementsStrategy" to "net.minecraft.advancements.RequirementsStrategy",
            "net.minecraft.advancements.PlayerAdvancements" to "net.minecraft.server.PlayerAdvancements",
            "net.minecraft.advancements.criterion.AbstractCriterionTrigger" to "net.minecraft.advancements.critereon.SimpleCriterionTrigger",
            "net.minecraft.advancements.criterion.BeeNestDestroyedTrigger" to "net.minecraft.advancements.critereon.BeeNestDestroyedTrigger",
            "net.minecraft.advancements.criterion.BlockPredicate" to "net.minecraft.advancements.critereon.BlockPredicate",
            "net.minecraft.advancements.criterion.BredAnimalsTrigger" to "net.minecraft.advancements.critereon.BredAnimalsTrigger",
            "net.minecraft.advancements.criterion.BrewedPotionTrigger" to "net.minecraft.advancements.critereon.BrewedPotionTrigger",
            "net.minecraft.advancements.criterion.ChangeDimensionTrigger" to "net.minecraft.advancements.critereon.ChangeDimensionTrigger",
            "net.minecraft.advancements.criterion.ChanneledLightningTrigger" to "net.minecraft.advancements.critereon.ChanneledLightningTrigger",
            "net.minecraft.advancements.criterion.ConstructBeaconTrigger" to "net.minecraft.advancements.critereon.ConstructBeaconTrigger",
            "net.minecraft.advancements.criterion.ConsumeItemTrigger" to "net.minecraft.advancements.critereon.ConsumeItemTrigger",
            "net.minecraft.advancements.criterion.CriterionInstance" to "net.minecraft.advancements.critereon.AbstractCriterionTriggerInstance",
            "net.minecraft.advancements.criterion.CuredZombieVillagerTrigger" to "net.minecraft.advancements.critereon.CuredZombieVillagerTrigger",
            "net.minecraft.advancements.criterion.DamagePredicate" to "net.minecraft.advancements.critereon.DamagePredicate",
            "net.minecraft.advancements.criterion.DamageSourcePredicate" to "net.minecraft.advancements.critereon.DamageSourcePredicate",
            "net.minecraft.advancements.criterion.DistancePredicate" to "net.minecraft.advancements.critereon.DistancePredicate",
            "net.minecraft.advancements.criterion.EffectsChangedTrigger" to "net.minecraft.advancements.critereon.EffectsChangedTrigger",
            "net.minecraft.advancements.criterion.EnchantedItemTrigger" to "net.minecraft.advancements.critereon.EnchantedItemTrigger",
            "net.minecraft.advancements.criterion.EnchantmentPredicate" to "net.minecraft.advancements.critereon.EnchantmentPredicate",
            "net.minecraft.advancements.criterion.EnterBlockTrigger" to "net.minecraft.advancements.critereon.EnterBlockTrigger",
            "net.minecraft.advancements.criterion.EntityEquipmentPredicate" to "net.minecraft.advancements.critereon.EntityEquipmentPredicate",
            "net.minecraft.advancements.criterion.EntityFlagsPredicate" to "net.minecraft.advancements.critereon.EntityFlagsPredicate",
            "net.minecraft.advancements.criterion.EntityHurtPlayerTrigger" to "net.minecraft.advancements.critereon.EntityHurtPlayerTrigger",
            "net.minecraft.advancements.criterion.EntityPredicate" to "net.minecraft.advancements.critereon.EntityPredicate",
            "net.minecraft.advancements.criterion.EntityTypePredicate" to "net.minecraft.advancements.critereon.EntityTypePredicate",
            "net.minecraft.advancements.criterion.FilledBucketTrigger" to "net.minecraft.advancements.critereon.FilledBucketTrigger",
            "net.minecraft.advancements.criterion.FishingRodHookedTrigger" to "net.minecraft.advancements.critereon.FishingRodHookedTrigger",
            "net.minecraft.advancements.criterion.FluidPredicate" to "net.minecraft.advancements.critereon.FluidPredicate",
            "net.minecraft.advancements.criterion.ImpossibleTrigger" to "net.minecraft.advancements.critereon.ImpossibleTrigger",
            "net.minecraft.advancements.criterion.InventoryChangeTrigger" to "net.minecraft.advancements.critereon.InventoryChangeTrigger",
            "net.minecraft.advancements.criterion.ItemDurabilityTrigger" to "net.minecraft.advancements.critereon.ItemDurabilityTrigger",
            "net.minecraft.advancements.criterion.ItemPredicate" to "net.minecraft.advancements.critereon.ItemPredicate",
            "net.minecraft.advancements.criterion.KilledByCrossbowTrigger" to "net.minecraft.advancements.critereon.KilledByCrossbowTrigger",
            "net.minecraft.advancements.criterion.KilledTrigger" to "net.minecraft.advancements.critereon.KilledTrigger",
            "net.minecraft.advancements.criterion.LevitationTrigger" to "net.minecraft.advancements.critereon.LevitationTrigger",
            "net.minecraft.advancements.criterion.LightPredicate" to "net.minecraft.advancements.critereon.LightPredicate",
            "net.minecraft.advancements.criterion.LocationPredicate" to "net.minecraft.advancements.critereon.LocationPredicate",
            "net.minecraft.advancements.criterion.MinMaxBounds" to "net.minecraft.advancements.critereon.MinMaxBounds",
            "net.minecraft.advancements.criterion.MinMaxBoundsWrapped" to "net.minecraft.advancements.critereon.WrappedMinMaxBounds",
            "net.minecraft.advancements.criterion.MobEffectsPredicate" to "net.minecraft.advancements.critereon.MobEffectsPredicate",
            "net.minecraft.advancements.criterion.NBTPredicate" to "net.minecraft.advancements.critereon.NbtPredicate",
            "net.minecraft.advancements.criterion.PlacedBlockTrigger" to "net.minecraft.advancements.critereon.PlacedBlockTrigger",
            "net.minecraft.advancements.criterion.PlayerEntityInteractionTrigger" to "net.minecraft.advancements.critereon.PlayerInteractTrigger",
            "net.minecraft.advancements.criterion.PlayerGeneratesContainerLootTrigger" to "net.minecraft.advancements.critereon.LootTableTrigger",
            "net.minecraft.advancements.criterion.PlayerHurtEntityTrigger" to "net.minecraft.advancements.critereon.PlayerHurtEntityTrigger",
            "net.minecraft.advancements.criterion.PlayerPredicate" to "net.minecraft.advancements.critereon.PlayerPredicate",
            "net.minecraft.advancements.criterion.PositionTrigger" to "net.minecraft.advancements.critereon.LocationTrigger",
            "net.minecraft.advancements.criterion.RecipeUnlockedTrigger" to "net.minecraft.advancements.critereon.RecipeUnlockedTrigger",
            "net.minecraft.advancements.criterion.RightClickBlockWithItemTrigger" to "net.minecraft.advancements.critereon.ItemUsedOnBlockTrigger",
            "net.minecraft.advancements.criterion.ShotCrossbowTrigger" to "net.minecraft.advancements.critereon.ShotCrossbowTrigger",
            "net.minecraft.advancements.criterion.SlideDownBlockTrigger" to "net.minecraft.advancements.critereon.SlideDownBlockTrigger",
            "net.minecraft.advancements.criterion.StatePropertiesPredicate" to "net.minecraft.advancements.critereon.StatePropertiesPredicate",
            "net.minecraft.advancements.criterion.SummonedEntityTrigger" to "net.minecraft.advancements.critereon.SummonedEntityTrigger",
            "net.minecraft.advancements.criterion.TameAnimalTrigger" to "net.minecraft.advancements.critereon.TameAnimalTrigger",
            "net.minecraft.advancements.criterion.TargetHitTrigger" to "net.minecraft.advancements.critereon.TargetBlockTrigger",
            "net.minecraft.advancements.criterion.ThrownItemPickedUpByEntityTrigger" to "net.minecraft.advancements.critereon.ItemPickedUpByEntityTrigger",
            "net.minecraft.advancements.criterion.TickTrigger" to "net.minecraft.advancements.critereon.TickTrigger",
            "net.minecraft.advancements.criterion.UsedEnderEyeTrigger" to "net.minecraft.advancements.critereon.UsedEnderEyeTrigger",
            "net.minecraft.advancements.criterion.UsedTotemTrigger" to "net.minecraft.advancements.critereon.UsedTotemTrigger",
            "net.minecraft.advancements.criterion.VillagerTradeTrigger" to "net.minecraft.advancements.critereon.TradeTrigger",
        )

        private val COMMAND_MAIN_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.command.CommandException" to "net.minecraft.commands.CommandRuntimeException",
            "net.minecraft.command.Commands" to "net.minecraft.commands.Commands",
            "net.minecraft.command.FunctionObject" to "net.minecraft.commands.CommandFunction",
            "net.minecraft.command.ICommandSource" to "net.minecraft.commands.CommandSource",
            "net.minecraft.command.ISuggestionProvider" to "net.minecraft.commands.SharedSuggestionProvider",
            "net.minecraft.command.ITimerCallback" to "net.minecraft.world.level.timers.TimerCallback",
            "net.minecraft.command.TimedFunction" to "net.minecraft.world.level.timers.FunctionCallback",
            "net.minecraft.command.TimedFunctionTag" to "net.minecraft.world.level.timers.FunctionTagCallback",
            "net.minecraft.command.TimerCallbackManager" to "net.minecraft.world.level.timers.TimerQueue",
            "net.minecraft.command.TimerCallbackSerializers" to "net.minecraft.world.level.timers.TimerCallbacks",
            "net.minecraft.command.TranslatableExceptionProvider" to "net.minecraft.commands.BrigadierExceptions",
            "net.minecraft.command.arguments.AngleArgument" to "net.minecraft.commands.arguments.AngleArgument",
            "net.minecraft.command.arguments.ArgumentTypes" to "net.minecraft.commands.synchronization.ArgumentTypes",
            "net.minecraft.command.arguments.BlockPosArgument" to "net.minecraft.commands.arguments.coordinates.BlockPosArgument",
            "net.minecraft.command.arguments.BlockPredicateArgument" to "net.minecraft.commands.arguments.blocks.BlockPredicateArgument",
            "net.minecraft.command.arguments.BlockStateArgument" to "net.minecraft.commands.arguments.blocks.BlockStateArgument",
            "net.minecraft.command.arguments.BlockStateInput" to "net.minecraft.commands.arguments.blocks.BlockInput",
            "net.minecraft.command.arguments.BlockStateParser" to "net.minecraft.commands.arguments.blocks.BlockStateParser",
            "net.minecraft.command.arguments.ColorArgument" to "net.minecraft.commands.arguments.ColorArgument",
            "net.minecraft.command.arguments.ColumnPosArgument" to "net.minecraft.commands.arguments.coordinates.ColumnPosArgument",
            "net.minecraft.command.arguments.ComponentArgument" to "net.minecraft.commands.arguments.ComponentArgument",
            "net.minecraft.command.arguments.DimensionArgument" to "net.minecraft.commands.arguments.DimensionArgument",
            "net.minecraft.command.arguments.EnchantmentArgument" to "net.minecraft.commands.arguments.ItemEnchantmentArgument",
            "net.minecraft.command.arguments.EntityAnchorArgument" to "net.minecraft.commands.arguments.EntityAnchorArgument",
            "net.minecraft.command.arguments.EntityArgument" to "net.minecraft.commands.arguments.EntityArgument",
            "net.minecraft.command.arguments.EntityOptions" to "net.minecraft.commands.arguments.selector.options.EntitySelectorOptions",
            "net.minecraft.command.arguments.EntitySelector" to "net.minecraft.commands.arguments.selector.EntitySelector",
            "net.minecraft.command.arguments.EntitySelectorParser" to "net.minecraft.commands.arguments.selector.EntitySelectorParser",
            "net.minecraft.command.arguments.EntitySummonArgument" to "net.minecraft.commands.arguments.EntitySummonArgument",
            "net.minecraft.command.arguments.FunctionArgument" to "net.minecraft.commands.arguments.item.FunctionArgument",
            "net.minecraft.command.arguments.GameProfileArgument" to "net.minecraft.commands.arguments.GameProfileArgument",
            "net.minecraft.command.arguments.IArgumentSerializer" to "net.minecraft.commands.synchronization.ArgumentSerializer",
            "net.minecraft.command.arguments.ILocationArgument" to "net.minecraft.commands.arguments.coordinates.Coordinates",
            "net.minecraft.command.arguments.IRangeArgument" to "net.minecraft.commands.arguments.RangeArgument",
            "net.minecraft.command.arguments.ItemArgument" to "net.minecraft.commands.arguments.item.ItemArgument",
            "net.minecraft.command.arguments.ItemInput" to "net.minecraft.commands.arguments.item.ItemInput",
            "net.minecraft.command.arguments.ItemParser" to "net.minecraft.commands.arguments.item.ItemParser",
            "net.minecraft.command.arguments.ItemPredicateArgument" to "net.minecraft.commands.arguments.item.ItemPredicateArgument",
            "net.minecraft.command.arguments.LocalLocationArgument" to "net.minecraft.commands.arguments.coordinates.LocalCoordinates",
            "net.minecraft.command.arguments.LocationInput" to "net.minecraft.commands.arguments.coordinates.WorldCoordinates",
            "net.minecraft.command.arguments.LocationPart" to "net.minecraft.commands.arguments.coordinates.WorldCoordinate",
            "net.minecraft.command.arguments.MessageArgument" to "net.minecraft.commands.arguments.MessageArgument",
            "net.minecraft.command.arguments.NBTCompoundTagArgument" to "net.minecraft.commands.arguments.CompoundTagArgument",
            "net.minecraft.command.arguments.NBTPathArgument" to "net.minecraft.commands.arguments.NbtPathArgument",
            "net.minecraft.command.arguments.NBTTagArgument" to "net.minecraft.commands.arguments.NbtTagArgument",
            "net.minecraft.command.arguments.ObjectiveArgument" to "net.minecraft.commands.arguments.ObjectiveArgument",
            "net.minecraft.command.arguments.ObjectiveCriteriaArgument" to "net.minecraft.commands.arguments.ObjectiveCriteriaArgument",
            "net.minecraft.command.arguments.OperationArgument" to "net.minecraft.commands.arguments.OperationArgument",
            "net.minecraft.command.arguments.ParticleArgument" to "net.minecraft.commands.arguments.ParticleArgument",
            "net.minecraft.command.arguments.PotionArgument" to "net.minecraft.commands.arguments.MobEffectArgument",
            "net.minecraft.command.arguments.ResourceLocationArgument" to "net.minecraft.commands.arguments.ResourceLocationArgument",
            "net.minecraft.command.arguments.RotationArgument" to "net.minecraft.commands.arguments.coordinates.RotationArgument",
            "net.minecraft.command.arguments.ScoreHolderArgument" to "net.minecraft.commands.arguments.ScoreHolderArgument",
            "net.minecraft.command.arguments.ScoreboardSlotArgument" to "net.minecraft.commands.arguments.ScoreboardSlotArgument",
            "net.minecraft.command.arguments.SlotArgument" to "net.minecraft.commands.arguments.SlotArgument",
            "net.minecraft.command.arguments.SuggestionProviders" to "net.minecraft.commands.synchronization.SuggestionProviders",
            "net.minecraft.command.arguments.SwizzleArgument" to "net.minecraft.commands.arguments.coordinates.SwizzleArgument",
            "net.minecraft.command.arguments.TeamArgument" to "net.minecraft.commands.arguments.TeamArgument",
            "net.minecraft.command.arguments.TimeArgument" to "net.minecraft.commands.arguments.TimeArgument",
            "net.minecraft.command.arguments.UUIDArgument" to "net.minecraft.commands.arguments.UuidArgument",
            "net.minecraft.command.arguments.Vec2Argument" to "net.minecraft.commands.arguments.coordinates.Vec2Argument",
            "net.minecraft.command.arguments.Vec3Argument" to "net.minecraft.commands.arguments.coordinates.Vec3Argument",
            "net.minecraft.command.arguments.serializers.BrigadierSerializers" to "net.minecraft.commands.synchronization.brigadier.BrigadierArgumentSerializers",
            "net.minecraft.command.arguments.serializers.DoubleArgumentSerializer" to "net.minecraft.commands.synchronization.brigadier.DoubleArgumentSerializer",
            "net.minecraft.command.arguments.serializers.FloatArgumentSerializer" to "net.minecraft.commands.synchronization.brigadier.FloatArgumentSerializer",
            "net.minecraft.command.arguments.serializers.IntArgumentSerializer" to "net.minecraft.commands.synchronization.brigadier.IntegerArgumentSerializer",
            "net.minecraft.command.arguments.serializers.LongArgumentSerializer" to "net.minecraft.commands.synchronization.brigadier.LongArgumentSerializer",
            "net.minecraft.command.arguments.serializers.StringArgumentSerializer" to "net.minecraft.commands.synchronization.brigadier.StringArgumentSerializer",
            "net.minecraft.command.impl.data.BlockDataAccessor" to "net.minecraft.server.commands.data.BlockDataAccessor",
            "net.minecraft.command.impl.data.DataCommand" to "net.minecraft.server.commands.data.DataCommands",
            "net.minecraft.command.impl.data.EntityDataAccessor" to "net.minecraft.server.commands.data.EntityDataAccessor",
            "net.minecraft.command.impl.data.IDataAccessor" to "net.minecraft.server.commands.data.DataAccessor",
            "net.minecraft.command.impl.data.StorageAccessor" to "net.minecraft.server.commands.data.StorageDataAccessor",
        )

        private val COMMAND_EMPTY_ARG_SERIALIZER_PAIR: List<Pair<String, String>> = listOf(
            "net.minecraft.command.arguments.ArgumentSerializer" to "net.minecraft.commands.synchronization.EmptyArgumentSerializer",
        )

        private val LOOT_MAIN_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.loot.AlternativesLootEntry" to "net.minecraft.world.level.storage.loot.entries.AlternativesEntry",
            "net.minecraft.loot.BinomialRange" to "net.minecraft.world.level.storage.loot.providers.number.BinomialDistributionGenerator",
            "net.minecraft.loot.ConditionArrayParser" to "net.minecraft.advancements.critereon.DeserializationContext",
            "net.minecraft.loot.ConditionArraySerializer" to "net.minecraft.advancements.critereon.SerializationContext",
            "net.minecraft.loot.DynamicLootEntry" to "net.minecraft.world.level.storage.loot.entries.DynamicLoot",
            "net.minecraft.loot.EmptyLootEntry" to "net.minecraft.world.level.storage.loot.entries.EmptyLootItem",
            "net.minecraft.loot.FishingPredicate" to "net.minecraft.advancements.critereon.FishingHookPredicate",
            "net.minecraft.loot.GroupLootEntry" to "net.minecraft.world.level.storage.loot.entries.EntryGroup",
            "net.minecraft.loot.ILootConditionConsumer" to "net.minecraft.world.level.storage.loot.predicates.ConditionUserBuilder",
            "net.minecraft.loot.ILootEntry" to "net.minecraft.world.level.storage.loot.entries.ComposableEntryContainer",
            "net.minecraft.loot.ILootFunctionConsumer" to "net.minecraft.world.level.storage.loot.functions.FunctionUserBuilder",
            "net.minecraft.loot.ILootGenerator" to "net.minecraft.world.level.storage.loot.entries.LootPoolEntry",
            "net.minecraft.loot.ILootSerializer" to "net.minecraft.world.level.storage.loot.Serializer",
            "net.minecraft.loot.IParameterized" to "net.minecraft.world.level.storage.loot.LootContextUser",
            "net.minecraft.loot.ItemLootEntry" to "net.minecraft.world.level.storage.loot.entries.LootItem",
            "net.minecraft.loot.LootConditionType" to "net.minecraft.world.level.storage.loot.predicates.LootItemConditionType",
            "net.minecraft.loot.LootEntry" to "net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer",
            "net.minecraft.loot.LootEntryManager" to "net.minecraft.world.level.storage.loot.entries.LootPoolEntries",
            "net.minecraft.loot.LootFunction" to "net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction",
            "net.minecraft.loot.LootFunctionType" to "net.minecraft.world.level.storage.loot.functions.LootItemFunctionType",
            "net.minecraft.loot.LootParameter" to "net.minecraft.world.level.storage.loot.parameters.LootContextParam",
            "net.minecraft.loot.LootParameterSet" to "net.minecraft.world.level.storage.loot.parameters.LootContextParamSet",
            "net.minecraft.loot.LootParameterSets" to "net.minecraft.world.level.storage.loot.parameters.LootContextParamSets",
            "net.minecraft.loot.LootParameters" to "net.minecraft.world.level.storage.loot.parameters.LootContextParams",
            "net.minecraft.loot.LootPool" to "net.minecraft.world.level.storage.loot.LootPool",
            "net.minecraft.loot.LootPoolEntryType" to "net.minecraft.world.level.storage.loot.entries.LootPoolEntryType",
            "net.minecraft.loot.LootPredicateManager" to "net.minecraft.world.level.storage.loot.PredicateManager",
            "net.minecraft.loot.LootSerializers" to "net.minecraft.world.level.storage.loot.Deserializers",
            "net.minecraft.loot.LootTable" to "net.minecraft.world.level.storage.loot.LootTable",
            "net.minecraft.loot.LootTableManager" to "net.minecraft.world.level.storage.loot.LootTables",
            "net.minecraft.loot.LootType" to "net.minecraft.world.level.storage.loot.SerializerType",
            "net.minecraft.loot.LootTypesManager" to "net.minecraft.world.level.storage.loot.GsonAdapterFactory",
            "net.minecraft.loot.ParentedLootEntry" to "net.minecraft.world.level.storage.loot.entries.CompositeEntryBase",
            "net.minecraft.loot.PiglinBarteringAddition" to "net.minecraft.data.loot.PiglinBarterLoot",
            "net.minecraft.loot.SequenceLootEntry" to "net.minecraft.world.level.storage.loot.entries.SequentialEntry",
            "net.minecraft.loot.StandaloneLootEntry" to "net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer",
            "net.minecraft.loot.TableLootEntry" to "net.minecraft.world.level.storage.loot.entries.LootTableReference",
            "net.minecraft.loot.TagLootEntry" to "net.minecraft.world.level.storage.loot.entries.TagEntry",
            "net.minecraft.loot.ValidationTracker" to "net.minecraft.world.level.storage.loot.ValidationContext",
            "net.minecraft.loot.conditions.Alternative" to "net.minecraft.world.level.storage.loot.predicates.AlternativeLootItemCondition",
            "net.minecraft.loot.conditions.BlockStateProperty" to "net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition",
            "net.minecraft.loot.conditions.DamageSourceProperties" to "net.minecraft.world.level.storage.loot.predicates.DamageSourceCondition",
            "net.minecraft.loot.conditions.EntityHasProperty" to "net.minecraft.world.level.storage.loot.predicates.LootItemEntityPropertyCondition",
            "net.minecraft.loot.conditions.EntityHasScore" to "net.minecraft.world.level.storage.loot.predicates.EntityHasScoreCondition",
            "net.minecraft.loot.conditions.ILootCondition" to "net.minecraft.world.level.storage.loot.predicates.LootItemCondition",
            "net.minecraft.loot.conditions.Inverted" to "net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition",
            "net.minecraft.loot.conditions.KilledByPlayer" to "net.minecraft.world.level.storage.loot.predicates.LootItemKilledByPlayerCondition",
            "net.minecraft.loot.conditions.LocationCheck" to "net.minecraft.world.level.storage.loot.predicates.LocationCheck",
            "net.minecraft.loot.conditions.LootConditionManager" to "net.minecraft.world.level.storage.loot.predicates.LootItemConditions",
            "net.minecraft.loot.conditions.MatchTool" to "net.minecraft.world.level.storage.loot.predicates.MatchTool",
            "net.minecraft.loot.conditions.RandomChance" to "net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition",
            "net.minecraft.loot.conditions.RandomChanceWithLooting" to "net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceWithLootingCondition",
            "net.minecraft.loot.conditions.Reference" to "net.minecraft.world.level.storage.loot.predicates.ConditionReference",
            "net.minecraft.loot.conditions.SurvivesExplosion" to "net.minecraft.world.level.storage.loot.predicates.ExplosionCondition",
            "net.minecraft.loot.conditions.TableBonus" to "net.minecraft.world.level.storage.loot.predicates.BonusLevelTableCondition",
            "net.minecraft.loot.conditions.TimeCheck" to "net.minecraft.world.level.storage.loot.predicates.TimeCheck",
            "net.minecraft.loot.conditions.WeatherCheck" to "net.minecraft.world.level.storage.loot.predicates.WeatherCheck",
            "net.minecraft.loot.functions.ApplyBonus" to "net.minecraft.world.level.storage.loot.functions.ApplyBonusCount",
            "net.minecraft.loot.functions.CopyBlockState" to "net.minecraft.world.level.storage.loot.functions.CopyBlockState",
            "net.minecraft.loot.functions.CopyName" to "net.minecraft.world.level.storage.loot.functions.CopyNameFunction",
            "net.minecraft.loot.functions.CopyNbt" to "net.minecraft.world.level.storage.loot.functions.CopyNbtFunction",
            "net.minecraft.loot.functions.EnchantRandomly" to "net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction",
            "net.minecraft.loot.functions.EnchantWithLevels" to "net.minecraft.world.level.storage.loot.functions.EnchantWithLevelsFunction",
            "net.minecraft.loot.functions.ExplorationMap" to "net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction",
            "net.minecraft.loot.functions.ExplosionDecay" to "net.minecraft.world.level.storage.loot.functions.ApplyExplosionDecay",
            "net.minecraft.loot.functions.FillPlayerHead" to "net.minecraft.world.level.storage.loot.functions.FillPlayerHead",
            "net.minecraft.loot.functions.ILootFunction" to "net.minecraft.world.level.storage.loot.functions.LootItemFunction",
            "net.minecraft.loot.functions.LimitCount" to "net.minecraft.world.level.storage.loot.functions.LimitCount",
            "net.minecraft.loot.functions.LootFunctionManager" to "net.minecraft.world.level.storage.loot.functions.LootItemFunctions",
            "net.minecraft.loot.functions.LootingEnchantBonus" to "net.minecraft.world.level.storage.loot.functions.LootingEnchantFunction",
            "net.minecraft.loot.functions.SetAttributes" to "net.minecraft.world.level.storage.loot.functions.SetAttributesFunction",
            "net.minecraft.loot.functions.SetContents" to "net.minecraft.world.level.storage.loot.functions.SetContainerContents",
            "net.minecraft.loot.functions.SetCount" to "net.minecraft.world.level.storage.loot.functions.SetItemCountFunction",
            "net.minecraft.loot.functions.SetDamage" to "net.minecraft.world.level.storage.loot.functions.SetItemDamageFunction",
            "net.minecraft.loot.functions.SetLootTable" to "net.minecraft.world.level.storage.loot.functions.SetContainerLootTable",
            "net.minecraft.loot.functions.SetLore" to "net.minecraft.world.level.storage.loot.functions.SetLoreFunction",
            "net.minecraft.loot.functions.SetNBT" to "net.minecraft.world.level.storage.loot.functions.SetNbtFunction",
            "net.minecraft.loot.functions.SetName" to "net.minecraft.world.level.storage.loot.functions.SetNameFunction",
            "net.minecraft.loot.functions.SetStewEffect" to "net.minecraft.world.level.storage.loot.functions.SetStewEffectFunction",
            "net.minecraft.loot.functions.Smelt" to "net.minecraft.world.level.storage.loot.functions.SmeltItemFunction",
        )

        private val LOOT_BUILTIN_TABLES_PAIR: List<Pair<String, String>> = listOf(
            "net.minecraft.loot.LootTables" to "net.minecraft.world.level.storage.loot.BuiltInLootTables",
        )

        private val VILLAGE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.village.GossipManager" to "net.minecraft.world.entity.ai.gossip.GossipContainer",
            "net.minecraft.village.GossipType" to "net.minecraft.world.entity.ai.gossip.GossipType",
            "net.minecraft.village.PointOfInterest" to "net.minecraft.world.entity.ai.village.poi.PoiRecord",
            "net.minecraft.village.PointOfInterestData" to "net.minecraft.world.entity.ai.village.poi.PoiSection",
            "net.minecraft.village.PointOfInterestManager" to "net.minecraft.world.entity.ai.village.poi.PoiManager",
            "net.minecraft.village.PointOfInterestType" to "net.minecraft.world.entity.ai.village.poi.PoiType",
            "net.minecraft.village.VillageSiege" to "net.minecraft.world.entity.ai.village.VillageSiege",
        )

        private val WORLD_STORAGE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.world.storage.CommandStorage" to "net.minecraft.world.level.storage.CommandStorage",
            "net.minecraft.world.storage.DerivedWorldInfo" to "net.minecraft.world.level.storage.DerivedLevelData",
            "net.minecraft.world.storage.DimensionSavedDataManager" to "net.minecraft.world.level.storage.DimensionDataStorage",
            "net.minecraft.world.storage.FolderName" to "net.minecraft.world.level.storage.LevelResource",
            "net.minecraft.world.storage.IServerConfiguration" to "net.minecraft.world.level.storage.WorldData",
            "net.minecraft.world.storage.IServerWorldInfo" to "net.minecraft.world.level.storage.ServerLevelData",
            "net.minecraft.world.storage.ISpawnWorldInfo" to "net.minecraft.world.level.storage.WritableLevelData",
            "net.minecraft.world.storage.IWorldInfo" to "net.minecraft.world.level.storage.LevelData",
            "net.minecraft.world.storage.MapBanner" to "net.minecraft.world.level.saveddata.maps.MapBanner",
            "net.minecraft.world.storage.MapData" to "net.minecraft.world.level.saveddata.maps.MapItemSavedData",
            "net.minecraft.world.storage.MapDecoration" to "net.minecraft.world.level.saveddata.maps.MapDecoration",
            "net.minecraft.world.storage.MapFrame" to "net.minecraft.world.level.saveddata.maps.MapFrame",
            "net.minecraft.world.storage.MapIdTracker" to "net.minecraft.world.level.saveddata.maps.MapIndex",
            "net.minecraft.world.storage.PlayerData" to "net.minecraft.world.level.storage.PlayerDataStorage",
            "net.minecraft.world.storage.SaveFormat" to "net.minecraft.world.level.storage.LevelStorageSource",
            "net.minecraft.world.storage.ServerWorldInfo" to "net.minecraft.world.level.storage.PrimaryLevelData",
            "net.minecraft.world.storage.VersionData" to "net.minecraft.world.level.storage.LevelVersion",
            "net.minecraft.world.storage.WorldSavedData" to "net.minecraft.world.level.saveddata.SavedData",
            "net.minecraft.world.storage.WorldSummary" to "net.minecraft.world.level.storage.LevelSummary",
        )

        private val ALL_WAVE15_PAIRS: List<Pair<String, String>> =
            ADVANCEMENT_PAIRS +
                COMMAND_MAIN_PAIRS +
                COMMAND_EMPTY_ARG_SERIALIZER_PAIR +
                LOOT_MAIN_PAIRS +
                LOOT_BUILTIN_TABLES_PAIR +
                VILLAGE_PAIRS +
                WORLD_STORAGE_PAIRS

        private val sdkTempRoot: Path by lazy {
            Files.createTempDirectory("modporter-f1165-w15-contracts-sdk-").also { it.toFile().deleteOnExit() }
        }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("sdk").createDirectories()
            val srcSources = ALL_WAVE15_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE15_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }

            val srcJar = compileStubJar(dir.resolve("src-1.16.5"), dir.resolve("forge-1.16.5-w15.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.18.2"), dir.resolve("forge-1.18.2-w15.jar"), dstSources)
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
            assertTrue(ok, "Synthetic Forge 1.16.5/1.18.2 Wave 15 SDK stub compilation failed for $outJar")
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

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
 * Core-systems synthetic-SDK positive and negative contract suite covering all 176 Wave 13
 * declarative rule contracts (37 crafting, 11 dispenser, 6 particles, 16 pathfinding,
 * 8 scoreboard, 5 stats/tags, 13 world border/raid/spawner, 15 inventory, 20 NBT,
 * 27 resources/metadata, and 18 text/chat classes) on `forge-1.16.5-to-forge-1.18.2`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1165To1182CoreSystemsContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `binds all 176 Wave 13 core-systems contracts to strictly 1-to-1 class-renames rows`() {
        val raw = requireNotNull(
            Forge1165To1182Mappings::class.java.getResourceAsStream("/routes/forge1165to1182/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw.filter { it.isNotBlank() }.map { line ->
            val cols = line.split('\t')
            cols[0] to cols[1]
        }
        val byFrom = rows.toMap()
        val targets = rows.map { it.second }

        assertEquals(176, ALL_WAVE13_PAIRS.size)
        for ((from, to) in ALL_WAVE13_PAIRS) {
            val actual = assertNotNull(byFrom[from], "Missing class-renames.tsv row for $from")
            assertEquals(to, actual, "Target mismatch in class-renames.tsv for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 176 Wave 13 core-systems contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave13-coresystems-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/coresystems").createDirectories()

        val groups = listOf(
            "CraftingContracts" to CRAFTING_PAIRS,
            "DispenserContracts" to DISPENSER_MAIN_PAIRS,
            "DispenserPositionImplContract" to DISPENSER_POSITION_IMPL_PAIR,
            "ParticlesPathfindingContracts" to (PARTICLE_PAIRS + PATHFINDING_PAIRS),
            "ScoreboardStatsTagsWorldContracts" to (SCOREBOARD_PAIRS + STATS_TAGS_PAIRS + WORLD_SUBSYSTEM_PAIRS),
            "InventoryContracts" to INVENTORY_PAIRS,
            "NbtContracts" to NBT_PAIRS,
            "ResourcesContracts" to RESOURCE_PAIRS,
            "TextChatContracts" to TEXT_PAIRS,
        )

        val generatedFiles = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.coresystems;")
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
        val modDir = temp.resolve("wave13-coresystems-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "FurnaceRecipe",
            "IRecipeSerializer",
            "IDispenseItemBehavior",
            "BasicParticleType",
            "PathNavigator",
            "ScoreObjective",
            "ServerStatisticsManager",
            "WorldEntitySpawner",
            "EquipmentSlotType",
            "CompressedStreamTools",
            "IResourceManager",
            "IFormattableTextComponent",
            "TextFormatting",
            "TagCollectionReader",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave13Symbols.java")
        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave13Symbols {")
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

        val missingSdkDir = temp.resolve("wave13-missing-sdk").createDirectories()
        val missingSdkPkg = missingSdkDir.resolve("src/main/java/com/example/nosdk").createDirectories()
        val sample = missingSdkPkg.resolve("NeedsSdk.java")
        val before = """
            package com.example.nosdk;

            import net.minecraft.nbt.CompressedStreamTools;

            public class NeedsSdk {
                public CompressedStreamTools io;
            }
        """.trimIndent() + "\n"
        sample.writeText(before)

        val noSdkResult = Forge1165To1182TypedApiPass(Forge1165SdkContext(null)).analyze(missingSdkDir)
        assertTrue(noSdkResult.changes.isEmpty(), "Missing --sdk-lock must withhold all typed API rewrites")
        assertEquals(before, sample.readText(), "Source file must stay unchanged when SDK lock is missing")
    }

    companion object {
        private val CRAFTING_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.item.crafting.AbstractCookingRecipe" to "net.minecraft.world.item.crafting.AbstractCookingRecipe",
            "net.minecraft.item.crafting.ArmorDyeRecipe" to "net.minecraft.world.item.crafting.ArmorDyeRecipe",
            "net.minecraft.item.crafting.BannerDuplicateRecipe" to "net.minecraft.world.item.crafting.BannerDuplicateRecipe",
            "net.minecraft.item.crafting.BlastingRecipe" to "net.minecraft.world.item.crafting.BlastingRecipe",
            "net.minecraft.item.crafting.BookCloningRecipe" to "net.minecraft.world.item.crafting.BookCloningRecipe",
            "net.minecraft.item.crafting.CampfireCookingRecipe" to "net.minecraft.world.item.crafting.CampfireCookingRecipe",
            "net.minecraft.item.crafting.CookingRecipeSerializer" to "net.minecraft.world.item.crafting.SimpleCookingSerializer",
            "net.minecraft.item.crafting.FireworkRocketRecipe" to "net.minecraft.world.item.crafting.FireworkRocketRecipe",
            "net.minecraft.item.crafting.FireworkStarFadeRecipe" to "net.minecraft.world.item.crafting.FireworkStarFadeRecipe",
            "net.minecraft.item.crafting.FireworkStarRecipe" to "net.minecraft.world.item.crafting.FireworkStarRecipe",
            "net.minecraft.item.crafting.FurnaceRecipe" to "net.minecraft.world.item.crafting.SmeltingRecipe",
            "net.minecraft.item.crafting.ICraftingRecipe" to "net.minecraft.world.item.crafting.CraftingRecipe",
            "net.minecraft.item.crafting.IRecipePlacer" to "net.minecraft.recipebook.PlaceRecipe",
            "net.minecraft.item.crafting.IRecipeSerializer" to "net.minecraft.world.item.crafting.RecipeSerializer",
            "net.minecraft.item.crafting.Ingredient" to "net.minecraft.world.item.crafting.Ingredient",
            "net.minecraft.item.crafting.MapCloningRecipe" to "net.minecraft.world.item.crafting.MapCloningRecipe",
            "net.minecraft.item.crafting.MapExtendingRecipe" to "net.minecraft.world.item.crafting.MapExtendingRecipe",
            "net.minecraft.item.crafting.RecipeBook" to "net.minecraft.stats.RecipeBook",
            "net.minecraft.item.crafting.RecipeBookCategory" to "net.minecraft.world.inventory.RecipeBookType",
            "net.minecraft.item.crafting.RecipeBookStatus" to "net.minecraft.stats.RecipeBookSettings",
            "net.minecraft.item.crafting.RecipeItemHelper" to "net.minecraft.world.entity.player.StackedContents",
            "net.minecraft.item.crafting.RecipeManager" to "net.minecraft.world.item.crafting.RecipeManager",
            "net.minecraft.item.crafting.RepairItemRecipe" to "net.minecraft.world.item.crafting.RepairItemRecipe",
            "net.minecraft.item.crafting.ServerRecipeBook" to "net.minecraft.stats.ServerRecipeBook",
            "net.minecraft.item.crafting.ServerRecipePlacer" to "net.minecraft.recipebook.ServerPlaceRecipe",
            "net.minecraft.item.crafting.ShapedRecipe" to "net.minecraft.world.item.crafting.ShapedRecipe",
            "net.minecraft.item.crafting.ShapelessRecipe" to "net.minecraft.world.item.crafting.ShapelessRecipe",
            "net.minecraft.item.crafting.ShieldRecipes" to "net.minecraft.world.item.crafting.ShieldDecorationRecipe",
            "net.minecraft.item.crafting.ShulkerBoxColoringRecipe" to "net.minecraft.world.item.crafting.ShulkerBoxColoring",
            "net.minecraft.item.crafting.SingleItemRecipe" to "net.minecraft.world.item.crafting.SingleItemRecipe",
            "net.minecraft.item.crafting.SmithingRecipe" to "net.minecraft.world.item.crafting.UpgradeRecipe",
            "net.minecraft.item.crafting.SmokingRecipe" to "net.minecraft.world.item.crafting.SmokingRecipe",
            "net.minecraft.item.crafting.SpecialRecipe" to "net.minecraft.world.item.crafting.CustomRecipe",
            "net.minecraft.item.crafting.SpecialRecipeSerializer" to "net.minecraft.world.item.crafting.SimpleRecipeSerializer",
            "net.minecraft.item.crafting.StonecuttingRecipe" to "net.minecraft.world.item.crafting.StonecutterRecipe",
            "net.minecraft.item.crafting.SuspiciousStewRecipe" to "net.minecraft.world.item.crafting.SuspiciousStewRecipe",
            "net.minecraft.item.crafting.TippedArrowRecipe" to "net.minecraft.world.item.crafting.TippedArrowRecipe",
        )

        private val DISPENSER_MAIN_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.dispenser.BeehiveDispenseBehavior" to "net.minecraft.core.dispenser.ShearsDispenseItemBehavior",
            "net.minecraft.dispenser.DefaultDispenseItemBehavior" to "net.minecraft.core.dispenser.DefaultDispenseItemBehavior",
            "net.minecraft.dispenser.DispenseBoatBehavior" to "net.minecraft.core.dispenser.BoatDispenseItemBehavior",
            "net.minecraft.dispenser.IBlockSource" to "net.minecraft.core.BlockSource",
            "net.minecraft.dispenser.IDispenseItemBehavior" to "net.minecraft.core.dispenser.DispenseItemBehavior",
            "net.minecraft.dispenser.IPosition" to "net.minecraft.core.Position",
            "net.minecraft.dispenser.OptionalDispenseBehavior" to "net.minecraft.core.dispenser.OptionalDispenseItemBehavior",
            "net.minecraft.dispenser.ProjectileDispenseBehavior" to "net.minecraft.core.dispenser.AbstractProjectileDispenseBehavior",
            "net.minecraft.dispenser.ProxyBlockSource" to "net.minecraft.core.BlockSourceImpl",
            "net.minecraft.dispenser.ShulkerBoxDispenseBehavior" to "net.minecraft.core.dispenser.ShulkerBoxDispenseBehavior",
        )

        private val DISPENSER_POSITION_IMPL_PAIR: List<Pair<String, String>> = listOf(
            "net.minecraft.dispenser.Position" to "net.minecraft.core.PositionImpl",
        )

        private val PARTICLE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.particles.BasicParticleType" to "net.minecraft.core.particles.SimpleParticleType",
            "net.minecraft.particles.BlockParticleData" to "net.minecraft.core.particles.BlockParticleOption",
            "net.minecraft.particles.IParticleData" to "net.minecraft.core.particles.ParticleOptions",
            "net.minecraft.particles.ItemParticleData" to "net.minecraft.core.particles.ItemParticleOption",
            "net.minecraft.particles.ParticleType" to "net.minecraft.core.particles.ParticleType",
            "net.minecraft.particles.RedstoneParticleData" to "net.minecraft.core.particles.DustParticleOptions",
        )

        private val PATHFINDING_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.pathfinding.ClimberPathNavigator" to "net.minecraft.world.entity.ai.navigation.WallClimberNavigation",
            "net.minecraft.pathfinding.FlaggedPathPoint" to "net.minecraft.world.level.pathfinder.Target",
            "net.minecraft.pathfinding.FlyingNodeProcessor" to "net.minecraft.world.level.pathfinder.FlyNodeEvaluator",
            "net.minecraft.pathfinding.FlyingPathNavigator" to "net.minecraft.world.entity.ai.navigation.FlyingPathNavigation",
            "net.minecraft.pathfinding.GroundPathNavigator" to "net.minecraft.world.entity.ai.navigation.GroundPathNavigation",
            "net.minecraft.pathfinding.NodeProcessor" to "net.minecraft.world.level.pathfinder.NodeEvaluator",
            "net.minecraft.pathfinding.Path" to "net.minecraft.world.level.pathfinder.Path",
            "net.minecraft.pathfinding.PathFinder" to "net.minecraft.world.level.pathfinder.PathFinder",
            "net.minecraft.pathfinding.PathHeap" to "net.minecraft.world.level.pathfinder.BinaryHeap",
            "net.minecraft.pathfinding.PathNavigator" to "net.minecraft.world.entity.ai.navigation.PathNavigation",
            "net.minecraft.pathfinding.PathNodeType" to "net.minecraft.world.level.pathfinder.BlockPathTypes",
            "net.minecraft.pathfinding.PathPoint" to "net.minecraft.world.level.pathfinder.Node",
            "net.minecraft.pathfinding.PathType" to "net.minecraft.world.level.pathfinder.PathComputationType",
            "net.minecraft.pathfinding.SwimNodeProcessor" to "net.minecraft.world.level.pathfinder.SwimNodeEvaluator",
            "net.minecraft.pathfinding.SwimmerPathNavigator" to "net.minecraft.world.entity.ai.navigation.WaterBoundPathNavigation",
            "net.minecraft.pathfinding.WalkNodeProcessor" to "net.minecraft.world.level.pathfinder.WalkNodeEvaluator",
        )

        private val SCOREBOARD_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.scoreboard.Score" to "net.minecraft.world.scores.Score",
            "net.minecraft.scoreboard.ScoreCriteria" to "net.minecraft.world.scores.criteria.ObjectiveCriteria",
            "net.minecraft.scoreboard.ScoreObjective" to "net.minecraft.world.scores.Objective",
            "net.minecraft.scoreboard.ScorePlayerTeam" to "net.minecraft.world.scores.PlayerTeam",
            "net.minecraft.scoreboard.Scoreboard" to "net.minecraft.world.scores.Scoreboard",
            "net.minecraft.scoreboard.ScoreboardSaveData" to "net.minecraft.world.scores.ScoreboardSaveData",
            "net.minecraft.scoreboard.ServerScoreboard" to "net.minecraft.server.ServerScoreboard",
            "net.minecraft.scoreboard.Team" to "net.minecraft.world.scores.Team",
        )

        private val STATS_TAGS_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.stats.IStatFormatter" to "net.minecraft.stats.StatFormatter",
            "net.minecraft.stats.ServerStatisticsManager" to "net.minecraft.stats.ServerStatsCounter",
            "net.minecraft.stats.StatisticsManager" to "net.minecraft.stats.StatsCounter",
            "net.minecraft.tags.NetworkTagManager" to "net.minecraft.tags.TagManager",
            "net.minecraft.tags.TagCollectionReader" to "net.minecraft.tags.TagLoader",
        )

        private val WORLD_SUBSYSTEM_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.world.border.BorderStatus" to "net.minecraft.world.level.border.BorderStatus",
            "net.minecraft.world.border.IBorderListener" to "net.minecraft.world.level.border.BorderChangeListener",
            "net.minecraft.world.border.WorldBorder" to "net.minecraft.world.level.border.WorldBorder",
            "net.minecraft.world.raid.Raid" to "net.minecraft.world.entity.raid.Raid",
            "net.minecraft.world.raid.RaidManager" to "net.minecraft.world.entity.raid.Raids",
            "net.minecraft.world.spawner.AbstractSpawner" to "net.minecraft.world.level.BaseSpawner",
            "net.minecraft.world.spawner.CatSpawner" to "net.minecraft.world.entity.npc.CatSpawner",
            "net.minecraft.world.spawner.ISpecialSpawner" to "net.minecraft.world.level.CustomSpawner",
            "net.minecraft.world.spawner.MobDensityTracker" to "net.minecraft.world.level.PotentialCalculator",
            "net.minecraft.world.spawner.PatrolSpawner" to "net.minecraft.world.level.levelgen.PatrolSpawner",
            "net.minecraft.world.spawner.PhantomSpawner" to "net.minecraft.world.level.levelgen.PhantomSpawner",
            "net.minecraft.world.spawner.WanderingTraderSpawner" to "net.minecraft.world.entity.npc.WanderingTraderSpawner",
            "net.minecraft.world.spawner.WorldEntitySpawner" to "net.minecraft.world.level.NaturalSpawner",
        )

        private val INVENTORY_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.inventory.CraftResultInventory" to "net.minecraft.world.inventory.ResultContainer",
            "net.minecraft.inventory.CraftingInventory" to "net.minecraft.world.inventory.CraftingContainer",
            "net.minecraft.inventory.DoubleSidedInventory" to "net.minecraft.world.CompoundContainer",
            "net.minecraft.inventory.EnderChestInventory" to "net.minecraft.world.inventory.PlayerEnderChestContainer",
            "net.minecraft.inventory.EquipmentSlotType" to "net.minecraft.world.entity.EquipmentSlot",
            "net.minecraft.inventory.IClearable" to "net.minecraft.world.Clearable",
            "net.minecraft.inventory.IInventoryChangedListener" to "net.minecraft.world.ContainerListener",
            "net.minecraft.inventory.IRecipeHelperPopulator" to "net.minecraft.world.inventory.StackedContentsCompatible",
            "net.minecraft.inventory.IRecipeHolder" to "net.minecraft.world.inventory.RecipeHolder",
            "net.minecraft.inventory.ISidedInventory" to "net.minecraft.world.WorldlyContainer",
            "net.minecraft.inventory.ISidedInventoryProvider" to "net.minecraft.world.WorldlyContainerHolder",
            "net.minecraft.inventory.Inventory" to "net.minecraft.world.SimpleContainer",
            "net.minecraft.inventory.InventoryHelper" to "net.minecraft.world.Containers",
            "net.minecraft.inventory.ItemStackHelper" to "net.minecraft.world.ContainerHelper",
            "net.minecraft.inventory.MerchantInventory" to "net.minecraft.world.inventory.MerchantContainer",
        )

        private val NBT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.nbt.ByteArrayNBT" to "net.minecraft.nbt.ByteArrayTag",
            "net.minecraft.nbt.ByteNBT" to "net.minecraft.nbt.ByteTag",
            "net.minecraft.nbt.CollectionNBT" to "net.minecraft.nbt.CollectionTag",
            "net.minecraft.nbt.CompressedStreamTools" to "net.minecraft.nbt.NbtIo",
            "net.minecraft.nbt.DoubleNBT" to "net.minecraft.nbt.DoubleTag",
            "net.minecraft.nbt.EndNBT" to "net.minecraft.nbt.EndTag",
            "net.minecraft.nbt.FloatNBT" to "net.minecraft.nbt.FloatTag",
            "net.minecraft.nbt.INBTType" to "net.minecraft.nbt.TagType",
            "net.minecraft.nbt.IntArrayNBT" to "net.minecraft.nbt.IntArrayTag",
            "net.minecraft.nbt.IntNBT" to "net.minecraft.nbt.IntTag",
            "net.minecraft.nbt.JsonToNBT" to "net.minecraft.nbt.TagParser",
            "net.minecraft.nbt.LongArrayNBT" to "net.minecraft.nbt.LongArrayTag",
            "net.minecraft.nbt.LongNBT" to "net.minecraft.nbt.LongTag",
            "net.minecraft.nbt.NBTDynamicOps" to "net.minecraft.nbt.NbtOps",
            "net.minecraft.nbt.NBTSizeTracker" to "net.minecraft.nbt.NbtAccounter",
            "net.minecraft.nbt.NBTTypes" to "net.minecraft.nbt.TagTypes",
            "net.minecraft.nbt.NBTUtil" to "net.minecraft.nbt.NbtUtils",
            "net.minecraft.nbt.NumberNBT" to "net.minecraft.nbt.NumericTag",
            "net.minecraft.nbt.ShortNBT" to "net.minecraft.nbt.ShortTag",
            "net.minecraft.nbt.StringNBT" to "net.minecraft.nbt.StringTag",
        )

        private val RESOURCE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.resources.AsyncReloader" to "net.minecraft.server.packs.resources.SimpleReloadInstance",
            "net.minecraft.resources.DebugAsyncReloader" to "net.minecraft.server.packs.resources.ProfiledReloadInstance",
            "net.minecraft.resources.FallbackResourceManager" to "net.minecraft.server.packs.resources.FallbackResourceManager",
            "net.minecraft.resources.FilePack" to "net.minecraft.server.packs.FilePackResources",
            "net.minecraft.resources.FolderPack" to "net.minecraft.server.packs.FolderPackResources",
            "net.minecraft.resources.FolderPackFinder" to "net.minecraft.server.packs.repository.FolderRepositorySource",
            "net.minecraft.resources.FunctionReloader" to "net.minecraft.server.ServerFunctionLibrary",
            "net.minecraft.resources.IAsyncReloader" to "net.minecraft.server.packs.resources.ReloadInstance",
            "net.minecraft.resources.IFutureReloadListener" to "net.minecraft.server.packs.resources.PreparableReloadListener",
            "net.minecraft.resources.IPackFinder" to "net.minecraft.server.packs.repository.RepositorySource",
            "net.minecraft.resources.IPackNameDecorator" to "net.minecraft.server.packs.repository.PackSource",
            "net.minecraft.resources.IResource" to "net.minecraft.server.packs.resources.Resource",
            "net.minecraft.resources.IResourceManager" to "net.minecraft.server.packs.resources.ResourceManager",
            "net.minecraft.resources.IResourceManagerReloadListener" to "net.minecraft.server.packs.resources.ResourceManagerReloadListener",
            "net.minecraft.resources.IResourcePack" to "net.minecraft.server.packs.PackResources",
            "net.minecraft.resources.PackCompatibility" to "net.minecraft.server.packs.repository.PackCompatibility",
            "net.minecraft.resources.ResourcePack" to "net.minecraft.server.packs.AbstractPackResources",
            "net.minecraft.resources.ResourcePackFileNotFoundException" to "net.minecraft.server.packs.ResourcePackFileNotFoundException",
            "net.minecraft.resources.ResourcePackInfo" to "net.minecraft.server.packs.repository.Pack",
            "net.minecraft.resources.ResourcePackList" to "net.minecraft.server.packs.repository.PackRepository",
            "net.minecraft.resources.ResourcePackType" to "net.minecraft.server.packs.PackType",
            "net.minecraft.resources.ServerPackFinder" to "net.minecraft.server.packs.repository.ServerPacksSource",
            "net.minecraft.resources.SimpleResource" to "net.minecraft.server.packs.resources.SimpleResource",
            "net.minecraft.resources.VanillaPack" to "net.minecraft.server.packs.VanillaPackResources",
            "net.minecraft.resources.data.IMetadataSectionSerializer" to "net.minecraft.server.packs.metadata.MetadataSectionSerializer",
            "net.minecraft.resources.data.PackMetadataSection" to "net.minecraft.server.packs.metadata.pack.PackMetadataSection",
            "net.minecraft.resources.data.PackMetadataSectionSerializer" to "net.minecraft.server.packs.metadata.pack.PackMetadataSectionSerializer",
        )

        private val TEXT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.util.text.CharacterManager" to "net.minecraft.client.StringSplitter",
            "net.minecraft.util.text.ChatType" to "net.minecraft.network.chat.ChatType",
            "net.minecraft.util.text.Color" to "net.minecraft.network.chat.TextColor",
            "net.minecraft.util.text.IFormattableTextComponent" to "net.minecraft.network.chat.MutableComponent",
            "net.minecraft.util.text.ITargetedTextComponent" to "net.minecraft.network.chat.ContextAwareComponent",
            "net.minecraft.util.text.ITextProperties" to "net.minecraft.network.chat.FormattedText",
            "net.minecraft.util.text.KeybindTextComponent" to "net.minecraft.network.chat.KeybindComponent",
            "net.minecraft.util.text.LanguageMap" to "net.minecraft.locale.Language",
            "net.minecraft.util.text.NBTTextComponent" to "net.minecraft.network.chat.NbtComponent",
            "net.minecraft.util.text.ScoreTextComponent" to "net.minecraft.network.chat.ScoreComponent",
            "net.minecraft.util.text.SelectorTextComponent" to "net.minecraft.network.chat.SelectorComponent",
            "net.minecraft.util.text.Style" to "net.minecraft.network.chat.Style",
            "net.minecraft.util.text.TextComponent" to "net.minecraft.network.chat.BaseComponent",
            "net.minecraft.util.text.TextComponentUtils" to "net.minecraft.network.chat.ComponentUtils",
            "net.minecraft.util.text.TextFormatting" to "net.minecraft.ChatFormatting",
            "net.minecraft.util.text.TextProcessing" to "net.minecraft.util.StringDecomposer",
            "net.minecraft.util.text.TextPropertiesManager" to "net.minecraft.client.ComponentCollector",
            "net.minecraft.util.text.TranslationTextComponentFormatException" to "net.minecraft.network.chat.TranslatableFormatException",
        )

        private val ALL_WAVE13_PAIRS: List<Pair<String, String>> =
            CRAFTING_PAIRS +
                DISPENSER_MAIN_PAIRS +
                DISPENSER_POSITION_IMPL_PAIR +
                PARTICLE_PAIRS +
                PATHFINDING_PAIRS +
                SCOREBOARD_PAIRS +
                STATS_TAGS_PAIRS +
                WORLD_SUBSYSTEM_PAIRS +
                INVENTORY_PAIRS +
                NBT_PAIRS +
                RESOURCE_PAIRS +
                TEXT_PAIRS

        // Forge1165SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f1165-coresystems-sdk-").also { it.toFile().deleteOnExit() }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcSources = ALL_WAVE13_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE13_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }

            val srcJar = compileStubJar(dir.resolve("src-1.16.5"), dir.resolve("forge-1.16.5-coresystems.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.18.2"), dir.resolve("forge-1.18.2-coresystems.jar"), dstSources)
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
            assertTrue(ok, "Synthetic Forge 1.16.5/1.18.2 Wave 13 SDK stub compilation failed for $outJar")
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

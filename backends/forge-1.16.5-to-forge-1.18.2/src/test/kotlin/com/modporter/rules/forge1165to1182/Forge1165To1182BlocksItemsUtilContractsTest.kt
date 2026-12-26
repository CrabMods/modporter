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
 * Blocks, items, and utility synthetic-SDK positive and negative contract suite covering all 425
 * Wave 19 declarative rule contracts (216 blocks/material/pattern/trees,
 * 88 items, and 121 util/concurrent/math/shapes/vector/registry
 * classes) on `forge-1.16.5-to-forge-1.18.2`, pushing total declarative rule contracts past 3,000.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1165To1182BlocksItemsUtilContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `binds all 425 Wave 19 block, item, and utility contracts to strictly 1-to-1 class-renames rows`() {
        val raw = requireNotNull(
            Forge1165To1182Mappings::class.java.getResourceAsStream("/routes/forge1165to1182/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw.filter { it.isNotBlank() }.map { line ->
            val cols = line.split('\t')
            cols[0] to cols[1]
        }
        val byFrom = rows.toMap()
        val targets = rows.map { it.second }

        assertEquals(425, ALL_WAVE19_PAIRS.size)
        for ((from, to) in ALL_WAVE19_PAIRS) {
            val actual = assertNotNull(byFrom[from], "Missing class-renames.tsv row for $from")
            assertEquals(to, actual, "Target mismatch in class-renames.tsv for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 425 Wave 19 block, item, and utility contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave19-biu-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/w19biu").createDirectories()

        val groups = listOf(
            "BlockMainContracts" to BLOCK_MAIN_PAIRS,
            "BlockSwapContracts" to BLOCK_SWAP_PAIRS,
            "ItemMainContracts" to ITEM_MAIN_PAIRS,
            "ItemSwapContract" to ITEM_SWAP_PAIR,
            "UtilCoreContracts" to UTIL_CORE_PAIRS,
            "UtilMathShapesRegistryContracts" to UTIL_MATH_REG_PAIRS,
        )

        val generatedFiles = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.w19biu;")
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
        val modDir = temp.resolve("wave19-biu-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "AnvilBlock",
            "KelpBlock",
            "CoralFanBlock",
            "BlockMatcher",
            "OakTree",
            "EnderPearlItem",
            "MapItem",
            "FilledMapItem",
            "DamageSource",
            "EntityPredicates",
            "MathHelper",
            "VoxelShapes",
            "Matrix4f",
            "DynamicRegistries",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave19Symbols.java")
        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave19Symbols {")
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
        assertFalse("com.mojang.math." in out, out)

        val missingSdkDir = temp.resolve("wave19-missing-sdk").createDirectories()
        val missingSdkPkg = missingSdkDir.resolve("src/main/java/com/example/nosdk").createDirectories()
        val sample = missingSdkPkg.resolve("NeedsSdk.java")
        val before = """
            package com.example.nosdk;

            import net.minecraft.util.math.MathHelper;

            public class NeedsSdk {
                public MathHelper math;
            }
        """.trimIndent() + "\n"
        sample.writeText(before)

        val noSdkResult = Forge1165To1182TypedApiPass(Forge1165SdkContext(null)).analyze(missingSdkDir)
        assertTrue(noSdkResult.changes.isEmpty(), "Missing --sdk-lock must withhold all typed API rewrites")
        assertEquals(before, sample.readText(), "Source file must stay unchanged when SDK lock is missing")
    }

    companion object {
        private val BLOCK_MAIN_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.block.AbstractBannerBlock" to "net.minecraft.world.level.block.AbstractBannerBlock",
            "net.minecraft.block.AbstractBodyPlantBlock" to "net.minecraft.world.level.block.GrowingPlantBodyBlock",
            "net.minecraft.block.AbstractButtonBlock" to "net.minecraft.world.level.block.ButtonBlock",
            "net.minecraft.block.AbstractChestBlock" to "net.minecraft.world.level.block.AbstractChestBlock",
            "net.minecraft.block.AbstractCoralPlantBlock" to "net.minecraft.world.level.block.BaseCoralPlantTypeBlock",
            "net.minecraft.block.AbstractFireBlock" to "net.minecraft.world.level.block.BaseFireBlock",
            "net.minecraft.block.AbstractFurnaceBlock" to "net.minecraft.world.level.block.AbstractFurnaceBlock",
            "net.minecraft.block.AbstractGlassBlock" to "net.minecraft.world.level.block.AbstractGlassBlock",
            "net.minecraft.block.AbstractPlantBlock" to "net.minecraft.world.level.block.GrowingPlantBlock",
            "net.minecraft.block.AbstractPressurePlateBlock" to "net.minecraft.world.level.block.BasePressurePlateBlock",
            "net.minecraft.block.AbstractRailBlock" to "net.minecraft.world.level.block.BaseRailBlock",
            "net.minecraft.block.AbstractSignBlock" to "net.minecraft.world.level.block.SignBlock",
            "net.minecraft.block.AbstractSkullBlock" to "net.minecraft.world.level.block.AbstractSkullBlock",
            "net.minecraft.block.AbstractTopPlantBlock" to "net.minecraft.world.level.block.GrowingPlantHeadBlock",
            "net.minecraft.block.AirBlock" to "net.minecraft.world.level.block.AirBlock",
            "net.minecraft.block.AnvilBlock" to "net.minecraft.world.level.block.AnvilBlock",
            "net.minecraft.block.AttachedStemBlock" to "net.minecraft.world.level.block.AttachedStemBlock",
            "net.minecraft.block.BambooBlock" to "net.minecraft.world.level.block.BambooBlock",
            "net.minecraft.block.BambooSaplingBlock" to "net.minecraft.world.level.block.BambooSaplingBlock",
            "net.minecraft.block.BannerBlock" to "net.minecraft.world.level.block.BannerBlock",
            "net.minecraft.block.BarrelBlock" to "net.minecraft.world.level.block.BarrelBlock",
            "net.minecraft.block.BarrierBlock" to "net.minecraft.world.level.block.BarrierBlock",
            "net.minecraft.block.BeaconBlock" to "net.minecraft.world.level.block.BeaconBlock",
            "net.minecraft.block.BedBlock" to "net.minecraft.world.level.block.BedBlock",
            "net.minecraft.block.BeehiveBlock" to "net.minecraft.world.level.block.BeehiveBlock",
            "net.minecraft.block.BeetrootBlock" to "net.minecraft.world.level.block.BeetrootBlock",
            "net.minecraft.block.BellBlock" to "net.minecraft.world.level.block.BellBlock",
            "net.minecraft.block.BlastFurnaceBlock" to "net.minecraft.world.level.block.BlastFurnaceBlock",
            "net.minecraft.block.BlockEventData" to "net.minecraft.world.level.BlockEventData",
            "net.minecraft.block.BlockRenderType" to "net.minecraft.world.level.block.RenderShape",
            "net.minecraft.block.BreakableBlock" to "net.minecraft.world.level.block.HalfTransparentBlock",
            "net.minecraft.block.BrewingStandBlock" to "net.minecraft.world.level.block.BrewingStandBlock",
            "net.minecraft.block.BubbleColumnBlock" to "net.minecraft.world.level.block.BubbleColumnBlock",
            "net.minecraft.block.CactusBlock" to "net.minecraft.world.level.block.CactusBlock",
            "net.minecraft.block.CakeBlock" to "net.minecraft.world.level.block.CakeBlock",
            "net.minecraft.block.CampfireBlock" to "net.minecraft.world.level.block.CampfireBlock",
            "net.minecraft.block.CarpetBlock" to "net.minecraft.world.level.block.WoolCarpetBlock",
            "net.minecraft.block.CarrotBlock" to "net.minecraft.world.level.block.CarrotBlock",
            "net.minecraft.block.CartographyTableBlock" to "net.minecraft.world.level.block.CartographyTableBlock",
            "net.minecraft.block.CarvedPumpkinBlock" to "net.minecraft.world.level.block.CarvedPumpkinBlock",
            "net.minecraft.block.CauldronBlock" to "net.minecraft.world.level.block.CauldronBlock",
            "net.minecraft.block.ChainBlock" to "net.minecraft.world.level.block.ChainBlock",
            "net.minecraft.block.ChestBlock" to "net.minecraft.world.level.block.ChestBlock",
            "net.minecraft.block.ChorusFlowerBlock" to "net.minecraft.world.level.block.ChorusFlowerBlock",
            "net.minecraft.block.ChorusPlantBlock" to "net.minecraft.world.level.block.ChorusPlantBlock",
            "net.minecraft.block.CocoaBlock" to "net.minecraft.world.level.block.CocoaBlock",
            "net.minecraft.block.CommandBlockBlock" to "net.minecraft.world.level.block.CommandBlock",
            "net.minecraft.block.ComparatorBlock" to "net.minecraft.world.level.block.ComparatorBlock",
            "net.minecraft.block.ComposterBlock" to "net.minecraft.world.level.block.ComposterBlock",
            "net.minecraft.block.ConcretePowderBlock" to "net.minecraft.world.level.block.ConcretePowderBlock",
            "net.minecraft.block.ConduitBlock" to "net.minecraft.world.level.block.ConduitBlock",
            "net.minecraft.block.CoralBlock" to "net.minecraft.world.level.block.CoralBlock",
            "net.minecraft.block.CoralFinBlock" to "net.minecraft.world.level.block.CoralFanBlock",
            "net.minecraft.block.CoralPlantBlock" to "net.minecraft.world.level.block.CoralPlantBlock",
            "net.minecraft.block.CoralWallFanBlock" to "net.minecraft.world.level.block.CoralWallFanBlock",
            "net.minecraft.block.CraftingTableBlock" to "net.minecraft.world.level.block.CraftingTableBlock",
            "net.minecraft.block.CryingObsidianBlock" to "net.minecraft.world.level.block.CryingObsidianBlock",
            "net.minecraft.block.DaylightDetectorBlock" to "net.minecraft.world.level.block.DaylightDetectorBlock",
            "net.minecraft.block.DeadBushBlock" to "net.minecraft.world.level.block.DeadBushBlock",
            "net.minecraft.block.DeadCoralPlantBlock" to "net.minecraft.world.level.block.BaseCoralPlantBlock",
            "net.minecraft.block.DeadCoralWallFanBlock" to "net.minecraft.world.level.block.BaseCoralWallFanBlock",
            "net.minecraft.block.DetectorRailBlock" to "net.minecraft.world.level.block.DetectorRailBlock",
            "net.minecraft.block.DirectionalBlock" to "net.minecraft.world.level.block.DirectionalBlock",
            "net.minecraft.block.DispenserBlock" to "net.minecraft.world.level.block.DispenserBlock",
            "net.minecraft.block.DoublePlantBlock" to "net.minecraft.world.level.block.DoublePlantBlock",
            "net.minecraft.block.DragonEggBlock" to "net.minecraft.world.level.block.DragonEggBlock",
            "net.minecraft.block.DropperBlock" to "net.minecraft.world.level.block.DropperBlock",
            "net.minecraft.block.EnchantingTableBlock" to "net.minecraft.world.level.block.EnchantmentTableBlock",
            "net.minecraft.block.EndGatewayBlock" to "net.minecraft.world.level.block.EndGatewayBlock",
            "net.minecraft.block.EndPortalBlock" to "net.minecraft.world.level.block.EndPortalBlock",
            "net.minecraft.block.EndPortalFrameBlock" to "net.minecraft.world.level.block.EndPortalFrameBlock",
            "net.minecraft.block.EndRodBlock" to "net.minecraft.world.level.block.EndRodBlock",
            "net.minecraft.block.EnderChestBlock" to "net.minecraft.world.level.block.EnderChestBlock",
            "net.minecraft.block.FarmlandBlock" to "net.minecraft.world.level.block.FarmBlock",
            "net.minecraft.block.FenceGateBlock" to "net.minecraft.world.level.block.FenceGateBlock",
            "net.minecraft.block.FireBlock" to "net.minecraft.world.level.block.FireBlock",
            "net.minecraft.block.FletchingTableBlock" to "net.minecraft.world.level.block.FletchingTableBlock",
            "net.minecraft.block.FlowerBlock" to "net.minecraft.world.level.block.FlowerBlock",
            "net.minecraft.block.FlowerPotBlock" to "net.minecraft.world.level.block.FlowerPotBlock",
            "net.minecraft.block.FourWayBlock" to "net.minecraft.world.level.block.CrossCollisionBlock",
            "net.minecraft.block.FrostedIceBlock" to "net.minecraft.world.level.block.FrostedIceBlock",
            "net.minecraft.block.FungusBlock" to "net.minecraft.world.level.block.FungusBlock",
            "net.minecraft.block.FurnaceBlock" to "net.minecraft.world.level.block.FurnaceBlock",
            "net.minecraft.block.GlassBlock" to "net.minecraft.world.level.block.GlassBlock",
            "net.minecraft.block.GlazedTerracottaBlock" to "net.minecraft.world.level.block.GlazedTerracottaBlock",
            "net.minecraft.block.GrassBlock" to "net.minecraft.world.level.block.GrassBlock",
            "net.minecraft.block.GrassPathBlock" to "net.minecraft.world.level.block.DirtPathBlock",
            "net.minecraft.block.GravelBlock" to "net.minecraft.world.level.block.GravelBlock",
            "net.minecraft.block.GrindstoneBlock" to "net.minecraft.world.level.block.GrindstoneBlock",
            "net.minecraft.block.HayBlock" to "net.minecraft.world.level.block.HayBlock",
            "net.minecraft.block.HoneyBlock" to "net.minecraft.world.level.block.HoneyBlock",
            "net.minecraft.block.HopperBlock" to "net.minecraft.world.level.block.HopperBlock",
            "net.minecraft.block.HorizontalBlock" to "net.minecraft.world.level.block.HorizontalDirectionalBlock",
            "net.minecraft.block.HorizontalFaceBlock" to "net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock",
            "net.minecraft.block.HugeMushroomBlock" to "net.minecraft.world.level.block.HugeMushroomBlock",
            "net.minecraft.block.IBeaconBeamColorProvider" to "net.minecraft.world.level.block.BeaconBeamBlock",
            "net.minecraft.block.IBucketPickupHandler" to "net.minecraft.world.level.block.BucketPickup",
            "net.minecraft.block.IGrowable" to "net.minecraft.world.level.block.BonemealableBlock",
            "net.minecraft.block.ILiquidContainer" to "net.minecraft.world.level.block.LiquidBlockContainer",
            "net.minecraft.block.ITileEntityProvider" to "net.minecraft.world.level.block.EntityBlock",
            "net.minecraft.block.IWaterLoggable" to "net.minecraft.world.level.block.SimpleWaterloggedBlock",
            "net.minecraft.block.IceBlock" to "net.minecraft.world.level.block.IceBlock",
            "net.minecraft.block.JigsawBlock" to "net.minecraft.world.level.block.JigsawBlock",
            "net.minecraft.block.JukeboxBlock" to "net.minecraft.world.level.block.JukeboxBlock",
            "net.minecraft.block.KelpTopBlock" to "net.minecraft.world.level.block.KelpBlock",
            "net.minecraft.block.LadderBlock" to "net.minecraft.world.level.block.LadderBlock",
            "net.minecraft.block.LecternBlock" to "net.minecraft.world.level.block.LecternBlock",
            "net.minecraft.block.LeverBlock" to "net.minecraft.world.level.block.LeverBlock",
            "net.minecraft.block.LilyPadBlock" to "net.minecraft.world.level.block.WaterlilyBlock",
            "net.minecraft.block.LoomBlock" to "net.minecraft.world.level.block.LoomBlock",
            "net.minecraft.block.MagmaBlock" to "net.minecraft.world.level.block.MagmaBlock",
            "net.minecraft.block.MelonBlock" to "net.minecraft.world.level.block.MelonBlock",
            "net.minecraft.block.MovingPistonBlock" to "net.minecraft.world.level.block.piston.MovingPistonBlock",
            "net.minecraft.block.MushroomBlock" to "net.minecraft.world.level.block.MushroomBlock",
            "net.minecraft.block.MyceliumBlock" to "net.minecraft.world.level.block.MyceliumBlock",
            "net.minecraft.block.NetherPortalBlock" to "net.minecraft.world.level.block.NetherPortalBlock",
            "net.minecraft.block.NetherRootsBlock" to "net.minecraft.world.level.block.RootsBlock",
            "net.minecraft.block.NetherSproutsBlock" to "net.minecraft.world.level.block.NetherSproutsBlock",
            "net.minecraft.block.NetherWartBlock" to "net.minecraft.world.level.block.NetherWartBlock",
            "net.minecraft.block.NetherrackBlock" to "net.minecraft.world.level.block.NetherrackBlock",
            "net.minecraft.block.NoteBlock" to "net.minecraft.world.level.block.NoteBlock",
            "net.minecraft.block.NyliumBlock" to "net.minecraft.world.level.block.NyliumBlock",
            "net.minecraft.block.ObserverBlock" to "net.minecraft.world.level.block.ObserverBlock",
            "net.minecraft.block.OreBlock" to "net.minecraft.world.level.block.OreBlock",
            "net.minecraft.block.PaneBlock" to "net.minecraft.world.level.block.IronBarsBlock",
            "net.minecraft.block.PistonBlock" to "net.minecraft.world.level.block.piston.PistonBaseBlock",
            "net.minecraft.block.PistonBlockStructureHelper" to "net.minecraft.world.level.block.piston.PistonStructureResolver",
            "net.minecraft.block.PistonHeadBlock" to "net.minecraft.world.level.block.piston.PistonHeadBlock",
            "net.minecraft.block.PlantBlockHelper" to "net.minecraft.world.level.block.NetherVines",
            "net.minecraft.block.PortalInfo" to "net.minecraft.world.level.portal.PortalInfo",
            "net.minecraft.block.PortalSize" to "net.minecraft.world.level.portal.PortalShape",
            "net.minecraft.block.PotatoBlock" to "net.minecraft.world.level.block.PotatoBlock",
            "net.minecraft.block.PoweredRailBlock" to "net.minecraft.world.level.block.PoweredRailBlock",
            "net.minecraft.block.PressurePlateBlock" to "net.minecraft.world.level.block.PressurePlateBlock",
            "net.minecraft.block.PumpkinBlock" to "net.minecraft.world.level.block.PumpkinBlock",
            "net.minecraft.block.RailBlock" to "net.minecraft.world.level.block.RailBlock",
            "net.minecraft.block.RailState" to "net.minecraft.world.level.block.RailState",
            "net.minecraft.block.RedstoneBlock" to "net.minecraft.world.level.block.PoweredBlock",
            "net.minecraft.block.RedstoneDiodeBlock" to "net.minecraft.world.level.block.DiodeBlock",
            "net.minecraft.block.RedstoneLampBlock" to "net.minecraft.world.level.block.RedstoneLampBlock",
            "net.minecraft.block.RedstoneOreBlock" to "net.minecraft.world.level.block.RedStoneOreBlock",
            "net.minecraft.block.RedstoneTorchBlock" to "net.minecraft.world.level.block.RedstoneTorchBlock",
            "net.minecraft.block.RedstoneWallTorchBlock" to "net.minecraft.world.level.block.RedstoneWallTorchBlock",
            "net.minecraft.block.RedstoneWireBlock" to "net.minecraft.world.level.block.RedStoneWireBlock",
            "net.minecraft.block.RepeaterBlock" to "net.minecraft.world.level.block.RepeaterBlock",
            "net.minecraft.block.RespawnAnchorBlock" to "net.minecraft.world.level.block.RespawnAnchorBlock",
            "net.minecraft.block.SandBlock" to "net.minecraft.world.level.block.SandBlock",
            "net.minecraft.block.ScaffoldingBlock" to "net.minecraft.world.level.block.ScaffoldingBlock",
            "net.minecraft.block.SeaPickleBlock" to "net.minecraft.world.level.block.SeaPickleBlock",
            "net.minecraft.block.ShulkerBoxBlock" to "net.minecraft.world.level.block.ShulkerBoxBlock",
            "net.minecraft.block.SilverfishBlock" to "net.minecraft.world.level.block.InfestedBlock",
            "net.minecraft.block.SixWayBlock" to "net.minecraft.world.level.block.PipeBlock",
            "net.minecraft.block.SkullBlock" to "net.minecraft.world.level.block.SkullBlock",
            "net.minecraft.block.SkullPlayerBlock" to "net.minecraft.world.level.block.PlayerHeadBlock",
            "net.minecraft.block.SkullWallPlayerBlock" to "net.minecraft.world.level.block.PlayerWallHeadBlock",
            "net.minecraft.block.SlimeBlock" to "net.minecraft.world.level.block.SlimeBlock",
            "net.minecraft.block.SmithingTableBlock" to "net.minecraft.world.level.block.SmithingTableBlock",
            "net.minecraft.block.SmokerBlock" to "net.minecraft.world.level.block.SmokerBlock",
            "net.minecraft.block.SnowBlock" to "net.minecraft.world.level.block.SnowLayerBlock",
            "net.minecraft.block.SnowyDirtBlock" to "net.minecraft.world.level.block.SnowyDirtBlock",
            "net.minecraft.block.SoulFireBlock" to "net.minecraft.world.level.block.SoulFireBlock",
            "net.minecraft.block.SoulSandBlock" to "net.minecraft.world.level.block.SoulSandBlock",
            "net.minecraft.block.SpawnerBlock" to "net.minecraft.world.level.block.SpawnerBlock",
            "net.minecraft.block.SpongeBlock" to "net.minecraft.world.level.block.SpongeBlock",
            "net.minecraft.block.SpreadableSnowyDirtBlock" to "net.minecraft.world.level.block.SpreadingSnowyDirtBlock",
            "net.minecraft.block.StainedGlassBlock" to "net.minecraft.world.level.block.StainedGlassBlock",
            "net.minecraft.block.StainedGlassPaneBlock" to "net.minecraft.world.level.block.StainedGlassPaneBlock",
            "net.minecraft.block.StandingSignBlock" to "net.minecraft.world.level.block.StandingSignBlock",
            "net.minecraft.block.StemBlock" to "net.minecraft.world.level.block.StemBlock",
            "net.minecraft.block.StemGrownBlock" to "net.minecraft.world.level.block.StemGrownBlock",
            "net.minecraft.block.StoneButtonBlock" to "net.minecraft.world.level.block.StoneButtonBlock",
            "net.minecraft.block.StonecutterBlock" to "net.minecraft.world.level.block.StonecutterBlock",
            "net.minecraft.block.StructureBlock" to "net.minecraft.world.level.block.StructureBlock",
            "net.minecraft.block.StructureVoidBlock" to "net.minecraft.world.level.block.StructureVoidBlock",
            "net.minecraft.block.SugarCaneBlock" to "net.minecraft.world.level.block.SugarCaneBlock",
            "net.minecraft.block.SweetBerryBushBlock" to "net.minecraft.world.level.block.SweetBerryBushBlock",
            "net.minecraft.block.TNTBlock" to "net.minecraft.world.level.block.TntBlock",
            "net.minecraft.block.TallFlowerBlock" to "net.minecraft.world.level.block.TallFlowerBlock",
            "net.minecraft.block.TallGrassBlock" to "net.minecraft.world.level.block.TallGrassBlock",
            "net.minecraft.block.TargetBlock" to "net.minecraft.world.level.block.TargetBlock",
            "net.minecraft.block.TorchBlock" to "net.minecraft.world.level.block.TorchBlock",
            "net.minecraft.block.TrapDoorBlock" to "net.minecraft.world.level.block.TrapDoorBlock",
            "net.minecraft.block.TrappedChestBlock" to "net.minecraft.world.level.block.TrappedChestBlock",
            "net.minecraft.block.TripWireBlock" to "net.minecraft.world.level.block.TripWireBlock",
            "net.minecraft.block.TripWireHookBlock" to "net.minecraft.world.level.block.TripWireHookBlock",
            "net.minecraft.block.TurtleEggBlock" to "net.minecraft.world.level.block.TurtleEggBlock",
            "net.minecraft.block.VineBlock" to "net.minecraft.world.level.block.VineBlock",
            "net.minecraft.block.WallBannerBlock" to "net.minecraft.world.level.block.WallBannerBlock",
            "net.minecraft.block.WallHeight" to "net.minecraft.world.level.block.state.properties.WallSide",
            "net.minecraft.block.WallSignBlock" to "net.minecraft.world.level.block.WallSignBlock",
            "net.minecraft.block.WallSkullBlock" to "net.minecraft.world.level.block.WallSkullBlock",
            "net.minecraft.block.WallTorchBlock" to "net.minecraft.world.level.block.WallTorchBlock",
            "net.minecraft.block.WebBlock" to "net.minecraft.world.level.block.WebBlock",
            "net.minecraft.block.WeightedPressurePlateBlock" to "net.minecraft.world.level.block.WeightedPressurePlateBlock",
            "net.minecraft.block.WetSpongeBlock" to "net.minecraft.world.level.block.WetSpongeBlock",
            "net.minecraft.block.WitherRoseBlock" to "net.minecraft.world.level.block.WitherRoseBlock",
            "net.minecraft.block.WitherSkeletonSkullBlock" to "net.minecraft.world.level.block.WitherSkullBlock",
            "net.minecraft.block.WitherSkeletonWallSkullBlock" to "net.minecraft.world.level.block.WitherWallSkullBlock",
            "net.minecraft.block.WoodButtonBlock" to "net.minecraft.world.level.block.WoodButtonBlock",
            "net.minecraft.block.WoodType" to "net.minecraft.world.level.block.state.properties.WoodType",
            "net.minecraft.block.material.PushReaction" to "net.minecraft.world.level.material.PushReaction",
            "net.minecraft.block.pattern.BlockMatcher" to "net.minecraft.world.level.block.state.predicate.BlockPredicate",
            "net.minecraft.block.pattern.BlockMaterialMatcher" to "net.minecraft.world.level.block.state.predicate.BlockMaterialPredicate",
            "net.minecraft.block.pattern.BlockPattern" to "net.minecraft.world.level.block.state.pattern.BlockPattern",
            "net.minecraft.block.pattern.BlockPatternBuilder" to "net.minecraft.world.level.block.state.pattern.BlockPatternBuilder",
            "net.minecraft.block.pattern.BlockStateMatcher" to "net.minecraft.world.level.block.state.predicate.BlockStatePredicate",
            "net.minecraft.block.trees.AcaciaTree" to "net.minecraft.world.level.block.grower.AcaciaTreeGrower",
            "net.minecraft.block.trees.BigTree" to "net.minecraft.world.level.block.grower.AbstractMegaTreeGrower",
            "net.minecraft.block.trees.BirchTree" to "net.minecraft.world.level.block.grower.BirchTreeGrower",
            "net.minecraft.block.trees.DarkOakTree" to "net.minecraft.world.level.block.grower.DarkOakTreeGrower",
            "net.minecraft.block.trees.JungleTree" to "net.minecraft.world.level.block.grower.JungleTreeGrower",
            "net.minecraft.block.trees.OakTree" to "net.minecraft.world.level.block.grower.OakTreeGrower",
            "net.minecraft.block.trees.SpruceTree" to "net.minecraft.world.level.block.grower.SpruceTreeGrower",
            "net.minecraft.block.trees.Tree" to "net.minecraft.world.level.block.grower.AbstractTreeGrower",
        )

        private val BLOCK_SWAP_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.block.CoralFanBlock" to "net.minecraft.world.level.block.BaseCoralFanBlock",
            "net.minecraft.block.KelpBlock" to "net.minecraft.world.level.block.KelpPlantBlock",
        )

        private val ITEM_MAIN_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.item.AbstractMapItem" to "net.minecraft.world.item.ComplexItem",
            "net.minecraft.item.AirItem" to "net.minecraft.world.item.AirItem",
            "net.minecraft.item.ArmorItem" to "net.minecraft.world.item.ArmorItem",
            "net.minecraft.item.ArmorMaterial" to "net.minecraft.world.item.ArmorMaterials",
            "net.minecraft.item.ArmorStandItem" to "net.minecraft.world.item.ArmorStandItem",
            "net.minecraft.item.ArrowItem" to "net.minecraft.world.item.ArrowItem",
            "net.minecraft.item.AxeItem" to "net.minecraft.world.item.AxeItem",
            "net.minecraft.item.BannerItem" to "net.minecraft.world.item.BannerItem",
            "net.minecraft.item.BannerPatternItem" to "net.minecraft.world.item.BannerPatternItem",
            "net.minecraft.item.BedItem" to "net.minecraft.world.item.BedItem",
            "net.minecraft.item.BlockItemUseContext" to "net.minecraft.world.item.context.BlockPlaceContext",
            "net.minecraft.item.BlockNamedItem" to "net.minecraft.world.item.ItemNameBlockItem",
            "net.minecraft.item.BoatItem" to "net.minecraft.world.item.BoatItem",
            "net.minecraft.item.BoneMealItem" to "net.minecraft.world.item.BoneMealItem",
            "net.minecraft.item.BookItem" to "net.minecraft.world.item.BookItem",
            "net.minecraft.item.ChorusFruitItem" to "net.minecraft.world.item.ChorusFruitItem",
            "net.minecraft.item.CompassItem" to "net.minecraft.world.item.CompassItem",
            "net.minecraft.item.CrossbowItem" to "net.minecraft.world.item.CrossbowItem",
            "net.minecraft.item.DebugStickItem" to "net.minecraft.world.item.DebugStickItem",
            "net.minecraft.item.DirectionalPlaceContext" to "net.minecraft.world.item.context.DirectionalPlaceContext",
            "net.minecraft.item.DyeItem" to "net.minecraft.world.item.DyeItem",
            "net.minecraft.item.DyeableArmorItem" to "net.minecraft.world.item.DyeableArmorItem",
            "net.minecraft.item.DyeableHorseArmorItem" to "net.minecraft.world.item.DyeableHorseArmorItem",
            "net.minecraft.item.EggItem" to "net.minecraft.world.item.EggItem",
            "net.minecraft.item.ElytraItem" to "net.minecraft.world.item.ElytraItem",
            "net.minecraft.item.EnchantedBookItem" to "net.minecraft.world.item.EnchantedBookItem",
            "net.minecraft.item.EnchantedGoldenAppleItem" to "net.minecraft.world.item.EnchantedGoldenAppleItem",
            "net.minecraft.item.EnderCrystalItem" to "net.minecraft.world.item.EndCrystalItem",
            "net.minecraft.item.EnderEyeItem" to "net.minecraft.world.item.EnderEyeItem",
            "net.minecraft.item.EnderPearlItem" to "net.minecraft.world.item.EnderpearlItem",
            "net.minecraft.item.ExperienceBottleItem" to "net.minecraft.world.item.ExperienceBottleItem",
            "net.minecraft.item.FilledMapItem" to "net.minecraft.world.item.MapItem",
            "net.minecraft.item.FireChargeItem" to "net.minecraft.world.item.FireChargeItem",
            "net.minecraft.item.FireworkRocketItem" to "net.minecraft.world.item.FireworkRocketItem",
            "net.minecraft.item.FireworkStarItem" to "net.minecraft.world.item.FireworkStarItem",
            "net.minecraft.item.FishBucketItem" to "net.minecraft.world.item.MobBucketItem",
            "net.minecraft.item.FishingRodItem" to "net.minecraft.world.item.FishingRodItem",
            "net.minecraft.item.FlintAndSteelItem" to "net.minecraft.world.item.FlintAndSteelItem",
            "net.minecraft.item.Foods" to "net.minecraft.world.food.Foods",
            "net.minecraft.item.GlassBottleItem" to "net.minecraft.world.item.BottleItem",
            "net.minecraft.item.HangingEntityItem" to "net.minecraft.world.item.HangingEntityItem",
            "net.minecraft.item.HoeItem" to "net.minecraft.world.item.HoeItem",
            "net.minecraft.item.HoneyBottleItem" to "net.minecraft.world.item.HoneyBottleItem",
            "net.minecraft.item.HorseArmorItem" to "net.minecraft.world.item.HorseArmorItem",
            "net.minecraft.item.IDyeableArmorItem" to "net.minecraft.world.item.DyeableLeatherItem",
            "net.minecraft.item.IItemPropertyGetter" to "net.minecraft.client.renderer.item.ItemPropertyFunction",
            "net.minecraft.item.ItemFrameItem" to "net.minecraft.world.item.ItemFrameItem",
            "net.minecraft.item.ItemModelsProperties" to "net.minecraft.client.renderer.item.ItemProperties",
            "net.minecraft.item.ItemUseContext" to "net.minecraft.world.item.context.UseOnContext",
            "net.minecraft.item.KnowledgeBookItem" to "net.minecraft.world.item.KnowledgeBookItem",
            "net.minecraft.item.LeadItem" to "net.minecraft.world.item.LeadItem",
            "net.minecraft.item.LilyPadItem" to "net.minecraft.world.item.WaterLilyBlockItem",
            "net.minecraft.item.LingeringPotionItem" to "net.minecraft.world.item.LingeringPotionItem",
            "net.minecraft.item.MerchantOffer" to "net.minecraft.world.item.trading.MerchantOffer",
            "net.minecraft.item.MerchantOffers" to "net.minecraft.world.item.trading.MerchantOffers",
            "net.minecraft.item.MilkBucketItem" to "net.minecraft.world.item.MilkBucketItem",
            "net.minecraft.item.MinecartItem" to "net.minecraft.world.item.MinecartItem",
            "net.minecraft.item.MusicDiscItem" to "net.minecraft.world.item.RecordItem",
            "net.minecraft.item.NameTagItem" to "net.minecraft.world.item.NameTagItem",
            "net.minecraft.item.OnAStickItem" to "net.minecraft.world.item.FoodOnAStickItem",
            "net.minecraft.item.OperatorOnlyItem" to "net.minecraft.world.item.GameMasterBlockItem",
            "net.minecraft.item.PotionItem" to "net.minecraft.world.item.PotionItem",
            "net.minecraft.item.SaddleItem" to "net.minecraft.world.item.SaddleItem",
            "net.minecraft.item.ScaffoldingItem" to "net.minecraft.world.item.ScaffoldingBlockItem",
            "net.minecraft.item.ShearsItem" to "net.minecraft.world.item.ShearsItem",
            "net.minecraft.item.ShieldItem" to "net.minecraft.world.item.ShieldItem",
            "net.minecraft.item.ShootableItem" to "net.minecraft.world.item.ProjectileWeaponItem",
            "net.minecraft.item.ShovelItem" to "net.minecraft.world.item.ShovelItem",
            "net.minecraft.item.SignItem" to "net.minecraft.world.item.SignItem",
            "net.minecraft.item.SimpleFoiledItem" to "net.minecraft.world.item.SimpleFoiledItem",
            "net.minecraft.item.SkullItem" to "net.minecraft.world.item.PlayerHeadItem",
            "net.minecraft.item.SnowballItem" to "net.minecraft.world.item.SnowballItem",
            "net.minecraft.item.SoupItem" to "net.minecraft.world.item.BowlFoodItem",
            "net.minecraft.item.SpawnEggItem" to "net.minecraft.world.item.SpawnEggItem",
            "net.minecraft.item.SpectralArrowItem" to "net.minecraft.world.item.SpectralArrowItem",
            "net.minecraft.item.SplashPotionItem" to "net.minecraft.world.item.SplashPotionItem",
            "net.minecraft.item.SuspiciousStewItem" to "net.minecraft.world.item.SuspiciousStewItem",
            "net.minecraft.item.TallBlockItem" to "net.minecraft.world.item.DoubleHighBlockItem",
            "net.minecraft.item.ThrowablePotionItem" to "net.minecraft.world.item.ThrowablePotionItem",
            "net.minecraft.item.TieredItem" to "net.minecraft.world.item.TieredItem",
            "net.minecraft.item.TippedArrowItem" to "net.minecraft.world.item.TippedArrowItem",
            "net.minecraft.item.ToolItem" to "net.minecraft.world.item.DiggerItem",
            "net.minecraft.item.TridentItem" to "net.minecraft.world.item.TridentItem",
            "net.minecraft.item.UseAction" to "net.minecraft.world.item.UseAnim",
            "net.minecraft.item.WallOrFloorItem" to "net.minecraft.world.item.StandingAndWallBlockItem",
            "net.minecraft.item.WritableBookItem" to "net.minecraft.world.item.WritableBookItem",
            "net.minecraft.item.WrittenBookItem" to "net.minecraft.world.item.WrittenBookItem",
        )

        private val ITEM_SWAP_PAIR: List<Pair<String, String>> = listOf(
            "net.minecraft.item.MapItem" to "net.minecraft.world.item.EmptyMapItem",
        )

        private val UTIL_CORE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.util.AabbHelper" to "net.minecraft.world.level.block.piston.PistonMath",
            "net.minecraft.util.ActionResult" to "net.minecraft.world.InteractionResultHolder",
            "net.minecraft.util.ArbitraryBitLengthIntArray" to "net.minecraft.util.datafix.PackedBitStorage",
            "net.minecraft.util.AxisRotation" to "net.minecraft.core.AxisCycle",
            "net.minecraft.util.BedExplosionDamageSource" to "net.minecraft.world.damagesource.BadRespawnPointDamage",
            "net.minecraft.util.BitArray" to "net.minecraft.util.BitStorage",
            "net.minecraft.util.BlockVoxelShape" to "net.minecraft.world.level.block.SupportType",
            "net.minecraft.util.CSVWriter" to "net.minecraft.util.CsvOutput",
            "net.minecraft.util.CachedBlockInfo" to "net.minecraft.world.level.block.state.pattern.BlockInWorld",
            "net.minecraft.util.ClassInheritanceMultiMap" to "net.minecraft.util.ClassInstanceMultiMap",
            "net.minecraft.util.ColorHelper" to "net.minecraft.util.FastColor",
            "net.minecraft.util.CombatEntry" to "net.minecraft.world.damagesource.CombatEntry",
            "net.minecraft.util.CombatRules" to "net.minecraft.world.damagesource.CombatRules",
            "net.minecraft.util.CombatTracker" to "net.minecraft.world.damagesource.CombatTracker",
            "net.minecraft.util.CooldownTracker" to "net.minecraft.world.item.ItemCooldowns",
            "net.minecraft.util.CryptManager" to "net.minecraft.util.Crypt",
            "net.minecraft.util.DefaultUncaughtExceptionHandler" to "net.minecraft.DefaultUncaughtExceptionHandler",
            "net.minecraft.util.DefaultWithNameUncaughtExceptionHandler" to "net.minecraft.DefaultUncaughtExceptionHandlerWithName",
            "net.minecraft.util.Direction8" to "net.minecraft.core.Direction8",
            "net.minecraft.util.DrinkHelper" to "net.minecraft.world.item.ItemUtils",
            "net.minecraft.util.EnchantmentNameParts" to "net.minecraft.client.gui.screens.inventory.EnchantmentNames",
            "net.minecraft.util.EntityDamageSource" to "net.minecraft.world.damagesource.EntityDamageSource",
            "net.minecraft.util.EntityPredicates" to "net.minecraft.world.entity.EntitySelector",
            "net.minecraft.util.EnumTypeAdapterFactory" to "net.minecraft.util.LowerCaseEnumTypeAdapterFactory",
            "net.minecraft.util.FastRandom" to "net.minecraft.util.LinearCongruentialGenerator",
            "net.minecraft.util.FileUtil" to "net.minecraft.FileUtil",
            "net.minecraft.util.FoodStats" to "net.minecraft.world.food.FoodData",
            "net.minecraft.util.GroundPathHelper" to "net.minecraft.world.entity.ai.util.GoalUtils",
            "net.minecraft.util.HandSide" to "net.minecraft.world.entity.HumanoidArm",
            "net.minecraft.util.ICharacterConsumer" to "net.minecraft.util.FormattedCharSink",
            "net.minecraft.util.IIntArray" to "net.minecraft.world.inventory.ContainerData",
            "net.minecraft.util.IItemProvider" to "net.minecraft.world.level.ItemLike",
            "net.minecraft.util.INameable" to "net.minecraft.world.Nameable",
            "net.minecraft.util.IObjectIntIterable" to "net.minecraft.core.IdMap",
            "net.minecraft.util.IProgressUpdate" to "net.minecraft.util.ProgressListener",
            "net.minecraft.util.IReorderingProcessor" to "net.minecraft.util.FormattedCharSequence",
            "net.minecraft.util.IStringSerializable" to "net.minecraft.util.StringRepresentable",
            "net.minecraft.util.IWorldPosCallable" to "net.minecraft.world.inventory.ContainerLevelAccess",
            "net.minecraft.util.IndirectEntityDamageSource" to "net.minecraft.world.damagesource.IndirectEntityDamageSource",
            "net.minecraft.util.IntArray" to "net.minecraft.world.inventory.SimpleContainerData",
            "net.minecraft.util.IntIdentityHashBiMap" to "net.minecraft.util.CrudeIncrementalIntIdentityHashBiMap",
            "net.minecraft.util.IntReferenceHolder" to "net.minecraft.world.inventory.DataSlot",
            "net.minecraft.util.JSONUtils" to "net.minecraft.util.GsonHelper",
            "net.minecraft.util.LazyValue" to "net.minecraft.util.LazyLoadedValue",
            "net.minecraft.util.LoggingPrintStream" to "net.minecraft.server.LoggedPrintStream",
            "net.minecraft.util.MinecraftVersion" to "net.minecraft.DetectedVersion",
            "net.minecraft.util.MovementInput" to "net.minecraft.client.player.Input",
            "net.minecraft.util.MovementInputFromOptions" to "net.minecraft.client.player.KeyboardInput",
            "net.minecraft.util.NonNullList" to "net.minecraft.core.NonNullList",
            "net.minecraft.util.ObjectIntIdentityMap" to "net.minecraft.core.IdMapper",
            "net.minecraft.util.RandomObjectDescriptor" to "net.minecraft.network.protocol.game.DebugEntityNameGenerator",
            "net.minecraft.util.ResourceLocation" to "net.minecraft.resources.ResourceLocation",
            "net.minecraft.util.ResourceLocationException" to "net.minecraft.ResourceLocationException",
            "net.minecraft.util.ScreenShotHelper" to "net.minecraft.client.Screenshot",
            "net.minecraft.util.SectionDistanceGraph" to "net.minecraft.server.level.SectionTracker",
            "net.minecraft.util.ServerCooldownTracker" to "net.minecraft.world.item.ServerItemCooldowns",
            "net.minecraft.util.Session" to "net.minecraft.client.User",
            "net.minecraft.util.SharedConstants" to "net.minecraft.SharedConstants",
            "net.minecraft.util.SharedSeedRandom" to "net.minecraft.world.level.levelgen.WorldgenRandom",
            "net.minecraft.util.SoundCategory" to "net.minecraft.sounds.SoundSource",
            "net.minecraft.util.StringUtils" to "net.minecraft.util.StringUtil",
            "net.minecraft.util.TeleportationRepositioner" to "net.minecraft.BlockUtil",
            "net.minecraft.util.TickRangeConverter" to "net.minecraft.util.TimeUtil",
            "net.minecraft.util.Timer" to "net.minecraft.client.Timer",
            "net.minecraft.util.TransportationHelper" to "net.minecraft.world.entity.vehicle.DismountHelper",
            "net.minecraft.util.TriplePermutation" to "com.mojang.math.SymmetricGroup3",
            "net.minecraft.util.UUIDCodec" to "net.minecraft.core.SerializableUUID",
            "net.minecraft.util.Util" to "net.minecraft.Util",
            "net.minecraft.util.WeightedRandom" to "net.minecraft.util.random.WeightedRandom",
            "net.minecraft.util.WeightedSpawnerEntity" to "net.minecraft.world.level.SpawnData",
            "net.minecraft.util.WorldOptimizer" to "net.minecraft.util.worldupdate.WorldUpgrader",
            "net.minecraft.util.concurrent.DelegatedTaskExecutor" to "net.minecraft.util.thread.ProcessorMailbox",
            "net.minecraft.util.concurrent.ITaskExecutor" to "net.minecraft.util.thread.ProcessorHandle",
            "net.minecraft.util.concurrent.ITaskQueue" to "net.minecraft.util.thread.StrictQueue",
            "net.minecraft.util.concurrent.RecursiveEventLoop" to "net.minecraft.util.thread.ReentrantBlockableEventLoop",
            "net.minecraft.util.concurrent.ThreadTaskExecutor" to "net.minecraft.util.thread.BlockableEventLoop",
            "net.minecraft.util.concurrent.TickDelayedTask" to "net.minecraft.server.TickTask",
        )

        private val UTIL_MATH_REG_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.util.math.BlockPosWrapper" to "net.minecraft.world.entity.ai.behavior.BlockPosTracker",
            "net.minecraft.util.math.ColumnPos" to "net.minecraft.server.level.ColumnPos",
            "net.minecraft.util.math.CubeCoordinateIterator" to "net.minecraft.core.Cursor3D",
            "net.minecraft.util.math.EntityPosWrapper" to "net.minecraft.world.entity.ai.behavior.EntityTracker",
            "net.minecraft.util.math.GlobalPos" to "net.minecraft.core.GlobalPos",
            "net.minecraft.util.math.IPosWrapper" to "net.minecraft.world.entity.ai.behavior.PositionTracker",
            "net.minecraft.util.math.MathHelper" to "net.minecraft.util.Mth",
            "net.minecraft.util.math.MutableBoundingBox" to "net.minecraft.world.level.levelgen.structure.BoundingBox",
            "net.minecraft.util.math.Rotations" to "net.minecraft.core.Rotations",
            "net.minecraft.util.math.SectionPos" to "net.minecraft.core.SectionPos",
            "net.minecraft.util.math.Tuple3d" to "com.mojang.math.Vector3d",
            "net.minecraft.util.math.shapes.BitSetVoxelShapePart" to "net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape",
            "net.minecraft.util.math.shapes.DoubleCubeMergingList" to "net.minecraft.world.phys.shapes.DiscreteCubeMerger",
            "net.minecraft.util.math.shapes.DoubleRangeList" to "net.minecraft.world.phys.shapes.CubePointRange",
            "net.minecraft.util.math.shapes.EntitySelectionContext" to "net.minecraft.world.phys.shapes.EntityCollisionContext",
            "net.minecraft.util.math.shapes.IBooleanFunction" to "net.minecraft.world.phys.shapes.BooleanOp",
            "net.minecraft.util.math.shapes.IDoubleListMerger" to "net.minecraft.world.phys.shapes.IndexMerger",
            "net.minecraft.util.math.shapes.ISelectionContext" to "net.minecraft.world.phys.shapes.CollisionContext",
            "net.minecraft.util.math.shapes.IndirectMerger" to "net.minecraft.world.phys.shapes.IndirectMerger",
            "net.minecraft.util.math.shapes.NonOverlappingMerger" to "net.minecraft.world.phys.shapes.NonOverlappingMerger",
            "net.minecraft.util.math.shapes.OffsetDoubleList" to "net.minecraft.world.phys.shapes.OffsetDoubleList",
            "net.minecraft.util.math.shapes.PartSplitVoxelShape" to "net.minecraft.world.phys.shapes.SubShape",
            "net.minecraft.util.math.shapes.SimpleDoubleMerger" to "net.minecraft.world.phys.shapes.IdenticalMerger",
            "net.minecraft.util.math.shapes.SplitVoxelShape" to "net.minecraft.world.phys.shapes.SliceShape",
            "net.minecraft.util.math.shapes.VoxelShapeArray" to "net.minecraft.world.phys.shapes.ArrayVoxelShape",
            "net.minecraft.util.math.shapes.VoxelShapeCube" to "net.minecraft.world.phys.shapes.CubeVoxelShape",
            "net.minecraft.util.math.shapes.VoxelShapePart" to "net.minecraft.world.phys.shapes.DiscreteVoxelShape",
            "net.minecraft.util.math.shapes.VoxelShapes" to "net.minecraft.world.phys.shapes.Shapes",
            "net.minecraft.util.math.vector.Matrix3f" to "com.mojang.math.Matrix3f",
            "net.minecraft.util.math.vector.Matrix4f" to "com.mojang.math.Matrix4f",
            "net.minecraft.util.math.vector.Orientation" to "com.mojang.math.OctahedralGroup",
            "net.minecraft.util.math.vector.Quaternion" to "com.mojang.math.Quaternion",
            "net.minecraft.util.math.vector.TransformationMatrix" to "com.mojang.math.Transformation",
            "net.minecraft.util.math.vector.Vector2f" to "net.minecraft.world.phys.Vec2",
            "net.minecraft.util.math.vector.Vector3f" to "com.mojang.math.Vector3f",
            "net.minecraft.util.math.vector.Vector3i" to "net.minecraft.core.Vec3i",
            "net.minecraft.util.math.vector.Vector4f" to "com.mojang.math.Vector4f",
            "net.minecraft.util.registry.Bootstrap" to "net.minecraft.server.Bootstrap",
            "net.minecraft.util.registry.DefaultedRegistry" to "net.minecraft.core.DefaultedRegistry",
            "net.minecraft.util.registry.DynamicRegistries" to "net.minecraft.core.RegistryAccess",
            "net.minecraft.util.registry.MutableRegistry" to "net.minecraft.core.WritableRegistry",
            "net.minecraft.util.registry.RegistryKeyCodec" to "net.minecraft.resources.RegistryFileCodec",
            "net.minecraft.util.registry.SimpleRegistry" to "net.minecraft.core.MappedRegistry",
            "net.minecraft.util.registry.WorldGenRegistries" to "net.minecraft.data.BuiltinRegistries",
        )

        private val ALL_WAVE19_PAIRS: List<Pair<String, String>> =
            BLOCK_MAIN_PAIRS +
                BLOCK_SWAP_PAIRS +
                ITEM_MAIN_PAIRS +
                ITEM_SWAP_PAIR +
                UTIL_CORE_PAIRS +
                UTIL_MATH_REG_PAIRS

        private val sdkTempRoot: Path by lazy {
            Files.createTempDirectory("modporter-f1165-w19-biu-contracts-sdk-").also { it.toFile().deleteOnExit() }
        }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("sdk").createDirectories()
            val srcSources = ALL_WAVE19_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE19_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }

            val srcJar = compileStubJar(dir.resolve("src-1.16.5"), dir.resolve("forge-1.16.5-w19-biu.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.18.2"), dir.resolve("forge-1.18.2-w19-biu.jar"), dstSources)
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
            assertTrue(ok, "Synthetic Forge 1.16.5/1.18.2 Wave 19 SDK stub compilation failed for $outJar")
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

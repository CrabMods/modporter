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
 * Subsystem synthetic-SDK positive and negative contract suite covering all 127 Wave 10
 * declarative rule contracts (36 enchantment, 34 container/menu, 5 fluid, 11 potion/effect,
 * and 41 tile entity classes) on `forge-1.16.5-to-forge-1.18.2`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1165To1182SubsystemContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `binds all 127 Wave 10 subsystem contracts to strictly 1-to-1 class-renames rows`() {
        val raw = requireNotNull(
            Forge1165To1182Mappings::class.java.getResourceAsStream("/routes/forge1165to1182/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw.filter { it.isNotBlank() }.map { line ->
            val cols = line.split('\t')
            cols[0] to cols[1]
        }
        val byFrom = rows.toMap()
        val targets = rows.map { it.second }

        assertEquals(127, ALL_WAVE10_PAIRS.size)
        for ((from, to) in ALL_WAVE10_PAIRS) {
            val actual = assertNotNull(byFrom[from], "Missing class-renames.tsv row for $from")
            assertEquals(to, actual, "Target mismatch in class-renames.tsv for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 127 Wave 10 enchantment, menu, fluid, potion, and tile entity contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave10-subsystems-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/subsystems").createDirectories()

        val groups = listOf(
            "EnchantmentSubsystemContracts" to ENCHANTMENT_PAIRS,
            "MenuSubsystemContracts" to CONTAINER_PAIRS,
            "FluidPotionSubsystemContracts" to (FLUID_PAIRS + POTION_PAIRS),
            "BlockEntitySubsystemContracts" to TILE_ENTITY_PAIRS,
        )

        val generatedFiles = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.subsystems;")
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
            for ((from, to) in pairs) {
                assertTrue("import $to;" in out, "Missing rewritten import $to in ${file.fileName}")
                assertFalse("import $from;" in out, "Stale import remained $from in ${file.fileName}")
                val targetSimple = to.substringAfterLast('.')
                assertTrue("public $targetSimple ref" in out, "Expected rewritten field type $targetSimple in ${file.fileName}")
            }
        }

        val valRes = Forge1165To1182FmlValidationPass(ctx).analyze(modDir)
        assertEquals(0, valRes.errors.size, valRes.errors.joinToString("\n"))
    }

    @Test
    fun `leaves custom same-name classes untouched and withholds rewrites without SDK lock`() {
        val modDir = temp.resolve("wave10-subsystems-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "SilkTouchEnchantment",
            "EnchantmentData",
            "RepairContainer",
            "INamedContainerProvider",
            "AbsorptionEffect",
            "PotionBrewing",
            "FlowingFluid",
            "BeaconTileEntity",
            "MobSpawnerTileEntity",
            "TileEntityMerger",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomSubsystemSymbols.java")
        unrelatedFile.writeText(
            buildString {
                appendLine("package com.example.use;")
                appendLine()
                for (name in customNames) {
                    appendLine("import com.example.custom.$name;")
                }
                appendLine()
                appendLine("public class CustomSubsystemSymbols {")
                customNames.forEachIndexed { idx, name ->
                    appendLine("    public $name local$idx;")
                }
                appendLine("}")
            },
        )

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val unrelatedOut = unrelatedFile.readText()
        for (name in customNames) {
            assertTrue("import com.example.custom.$name;" in unrelatedOut, unrelatedOut)
        }
        assertFalse("UntouchingEnchantment" in unrelatedOut, unrelatedOut)
        assertFalse("AnvilMenu" in unrelatedOut, unrelatedOut)
        assertFalse("SpawnerBlockEntity" in unrelatedOut, unrelatedOut)
        assertFalse("DoubleBlockCombiner" in unrelatedOut, unrelatedOut)

        val missingSdkDir = temp.resolve("wave10-missing-sdk").createDirectories()
        val missingPkg = missingSdkDir.resolve("src/main/java/com/example/missing").createDirectories()
        missingPkg.resolve("NeedsSdkLock.java").writeText(
            """
            package com.example.missing;

            import net.minecraft.enchantment.SilkTouchEnchantment;
            import net.minecraft.inventory.container.RepairContainer;
            import net.minecraft.tileentity.MobSpawnerTileEntity;

            public class NeedsSdkLock {
                public SilkTouchEnchantment ench;
                public RepairContainer anvil;
                public MobSpawnerTileEntity spawner;
            }
            """.trimIndent() + "\n",
        )
        val missingSdkRes = Forge1165To1182TypedApiPass(Forge1165SdkContext(null)).analyze(missingSdkDir)
        assertTrue(missingSdkRes.changes.isEmpty(), "Missing --sdk-lock must withhold all typed API rewrites")
    }

    companion object {
        private val ENCHANTMENT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.enchantment.AquaAffinityEnchantment" to "net.minecraft.world.item.enchantment.WaterWorkerEnchantment",
            "net.minecraft.enchantment.BindingCurseEnchantment" to "net.minecraft.world.item.enchantment.BindingCurseEnchantment",
            "net.minecraft.enchantment.ChannelingEnchantment" to "net.minecraft.world.item.enchantment.TridentChannelingEnchantment",
            "net.minecraft.enchantment.DamageEnchantment" to "net.minecraft.world.item.enchantment.DamageEnchantment",
            "net.minecraft.enchantment.DepthStriderEnchantment" to "net.minecraft.world.item.enchantment.WaterWalkerEnchantment",
            "net.minecraft.enchantment.EfficiencyEnchantment" to "net.minecraft.world.item.enchantment.DiggingEnchantment",
            "net.minecraft.enchantment.EnchantmentData" to "net.minecraft.world.item.enchantment.EnchantmentInstance",
            "net.minecraft.enchantment.EnchantmentHelper" to "net.minecraft.world.item.enchantment.EnchantmentHelper",
            "net.minecraft.enchantment.EnchantmentType" to "net.minecraft.world.item.enchantment.EnchantmentCategory",
            "net.minecraft.enchantment.Enchantments" to "net.minecraft.world.item.enchantment.Enchantments",
            "net.minecraft.enchantment.FireAspectEnchantment" to "net.minecraft.world.item.enchantment.FireAspectEnchantment",
            "net.minecraft.enchantment.FlameEnchantment" to "net.minecraft.world.item.enchantment.ArrowFireEnchantment",
            "net.minecraft.enchantment.FrostWalkerEnchantment" to "net.minecraft.world.item.enchantment.FrostWalkerEnchantment",
            "net.minecraft.enchantment.IArmorVanishable" to "net.minecraft.world.item.Wearable",
            "net.minecraft.enchantment.IVanishable" to "net.minecraft.world.item.Vanishable",
            "net.minecraft.enchantment.ImpalingEnchantment" to "net.minecraft.world.item.enchantment.TridentImpalerEnchantment",
            "net.minecraft.enchantment.InfinityEnchantment" to "net.minecraft.world.item.enchantment.ArrowInfiniteEnchantment",
            "net.minecraft.enchantment.KnockbackEnchantment" to "net.minecraft.world.item.enchantment.KnockbackEnchantment",
            "net.minecraft.enchantment.LootBonusEnchantment" to "net.minecraft.world.item.enchantment.LootBonusEnchantment",
            "net.minecraft.enchantment.LoyaltyEnchantment" to "net.minecraft.world.item.enchantment.TridentLoyaltyEnchantment",
            "net.minecraft.enchantment.LureEnchantment" to "net.minecraft.world.item.enchantment.FishingSpeedEnchantment",
            "net.minecraft.enchantment.MendingEnchantment" to "net.minecraft.world.item.enchantment.MendingEnchantment",
            "net.minecraft.enchantment.MultishotEnchantment" to "net.minecraft.world.item.enchantment.MultiShotEnchantment",
            "net.minecraft.enchantment.PiercingEnchantment" to "net.minecraft.world.item.enchantment.ArrowPiercingEnchantment",
            "net.minecraft.enchantment.PowerEnchantment" to "net.minecraft.world.item.enchantment.ArrowDamageEnchantment",
            "net.minecraft.enchantment.ProtectionEnchantment" to "net.minecraft.world.item.enchantment.ProtectionEnchantment",
            "net.minecraft.enchantment.PunchEnchantment" to "net.minecraft.world.item.enchantment.ArrowKnockbackEnchantment",
            "net.minecraft.enchantment.QuickChargeEnchantment" to "net.minecraft.world.item.enchantment.QuickChargeEnchantment",
            "net.minecraft.enchantment.RespirationEnchantment" to "net.minecraft.world.item.enchantment.OxygenEnchantment",
            "net.minecraft.enchantment.RiptideEnchantment" to "net.minecraft.world.item.enchantment.TridentRiptideEnchantment",
            "net.minecraft.enchantment.SilkTouchEnchantment" to "net.minecraft.world.item.enchantment.UntouchingEnchantment",
            "net.minecraft.enchantment.SoulSpeedEnchantment" to "net.minecraft.world.item.enchantment.SoulSpeedEnchantment",
            "net.minecraft.enchantment.SweepingEnchantment" to "net.minecraft.world.item.enchantment.SweepingEdgeEnchantment",
            "net.minecraft.enchantment.ThornsEnchantment" to "net.minecraft.world.item.enchantment.ThornsEnchantment",
            "net.minecraft.enchantment.UnbreakingEnchantment" to "net.minecraft.world.item.enchantment.DigDurabilityEnchantment",
            "net.minecraft.enchantment.VanishingCurseEnchantment" to "net.minecraft.world.item.enchantment.VanishingCurseEnchantment",
        )

        private val CONTAINER_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.inventory.container.AbstractFurnaceContainer" to "net.minecraft.world.inventory.AbstractFurnaceMenu",
            "net.minecraft.inventory.container.AbstractRepairContainer" to "net.minecraft.world.inventory.ItemCombinerMenu",
            "net.minecraft.inventory.container.BeaconContainer" to "net.minecraft.world.inventory.BeaconMenu",
            "net.minecraft.inventory.container.BlastFurnaceContainer" to "net.minecraft.world.inventory.BlastFurnaceMenu",
            "net.minecraft.inventory.container.BrewingStandContainer" to "net.minecraft.world.inventory.BrewingStandMenu",
            "net.minecraft.inventory.container.CartographyContainer" to "net.minecraft.world.inventory.CartographyTableMenu",
            "net.minecraft.inventory.container.ChestContainer" to "net.minecraft.world.inventory.ChestMenu",
            "net.minecraft.inventory.container.ClickType" to "net.minecraft.world.inventory.ClickType",
            "net.minecraft.inventory.container.CraftingResultSlot" to "net.minecraft.world.inventory.ResultSlot",
            "net.minecraft.inventory.container.DispenserContainer" to "net.minecraft.world.inventory.DispenserMenu",
            "net.minecraft.inventory.container.EnchantmentContainer" to "net.minecraft.world.inventory.EnchantmentMenu",
            "net.minecraft.inventory.container.FurnaceContainer" to "net.minecraft.world.inventory.FurnaceMenu",
            "net.minecraft.inventory.container.FurnaceFuelSlot" to "net.minecraft.world.inventory.FurnaceFuelSlot",
            "net.minecraft.inventory.container.FurnaceResultSlot" to "net.minecraft.world.inventory.FurnaceResultSlot",
            "net.minecraft.inventory.container.GrindstoneContainer" to "net.minecraft.world.inventory.GrindstoneMenu",
            "net.minecraft.inventory.container.HopperContainer" to "net.minecraft.world.inventory.HopperMenu",
            "net.minecraft.inventory.container.HorseInventoryContainer" to "net.minecraft.world.inventory.HorseInventoryMenu",
            "net.minecraft.inventory.container.IContainerListener" to "net.minecraft.world.inventory.ContainerListener",
            "net.minecraft.inventory.container.IContainerProvider" to "net.minecraft.world.inventory.MenuConstructor",
            "net.minecraft.inventory.container.INamedContainerProvider" to "net.minecraft.world.MenuProvider",
            "net.minecraft.inventory.container.LecternContainer" to "net.minecraft.world.inventory.LecternMenu",
            "net.minecraft.inventory.container.LoomContainer" to "net.minecraft.world.inventory.LoomMenu",
            "net.minecraft.inventory.container.MerchantContainer" to "net.minecraft.world.inventory.MerchantMenu",
            "net.minecraft.inventory.container.MerchantResultSlot" to "net.minecraft.world.inventory.MerchantResultSlot",
            "net.minecraft.inventory.container.PlayerContainer" to "net.minecraft.world.inventory.InventoryMenu",
            "net.minecraft.inventory.container.RecipeBookContainer" to "net.minecraft.world.inventory.RecipeBookMenu",
            "net.minecraft.inventory.container.RepairContainer" to "net.minecraft.world.inventory.AnvilMenu",
            "net.minecraft.inventory.container.ShulkerBoxContainer" to "net.minecraft.world.inventory.ShulkerBoxMenu",
            "net.minecraft.inventory.container.ShulkerBoxSlot" to "net.minecraft.world.inventory.ShulkerBoxSlot",
            "net.minecraft.inventory.container.SimpleNamedContainerProvider" to "net.minecraft.world.SimpleMenuProvider",
            "net.minecraft.inventory.container.SmithingTableContainer" to "net.minecraft.world.inventory.SmithingMenu",
            "net.minecraft.inventory.container.SmokerContainer" to "net.minecraft.world.inventory.SmokerMenu",
            "net.minecraft.inventory.container.StonecutterContainer" to "net.minecraft.world.inventory.StonecutterMenu",
            "net.minecraft.inventory.container.WorkbenchContainer" to "net.minecraft.world.inventory.CraftingMenu",
        )

        private val FLUID_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.fluid.EmptyFluid" to "net.minecraft.world.level.material.EmptyFluid",
            "net.minecraft.fluid.FlowingFluid" to "net.minecraft.world.level.material.FlowingFluid",
            "net.minecraft.fluid.Fluids" to "net.minecraft.world.level.material.Fluids",
            "net.minecraft.fluid.LavaFluid" to "net.minecraft.world.level.material.LavaFluid",
            "net.minecraft.fluid.WaterFluid" to "net.minecraft.world.level.material.WaterFluid",
        )

        private val POTION_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.potion.AbsorptionEffect" to "net.minecraft.world.effect.AbsoptionMobEffect",
            "net.minecraft.potion.AttackDamageEffect" to "net.minecraft.world.effect.AttackDamageMobEffect",
            "net.minecraft.potion.EffectType" to "net.minecraft.world.effect.MobEffectCategory",
            "net.minecraft.potion.EffectUtils" to "net.minecraft.world.effect.MobEffectUtil",
            "net.minecraft.potion.Effects" to "net.minecraft.world.effect.MobEffects",
            "net.minecraft.potion.HealthBoostEffect" to "net.minecraft.world.effect.HealthBoostMobEffect",
            "net.minecraft.potion.InstantEffect" to "net.minecraft.world.effect.InstantenousMobEffect",
            "net.minecraft.potion.Potion" to "net.minecraft.world.item.alchemy.Potion",
            "net.minecraft.potion.PotionBrewing" to "net.minecraft.world.item.alchemy.PotionBrewing",
            "net.minecraft.potion.PotionUtils" to "net.minecraft.world.item.alchemy.PotionUtils",
            "net.minecraft.potion.Potions" to "net.minecraft.world.item.alchemy.Potions",
        )

        private val TILE_ENTITY_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.tileentity.AbstractFurnaceTileEntity" to "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity",
            "net.minecraft.tileentity.BannerPattern" to "net.minecraft.world.level.block.entity.BannerPattern",
            "net.minecraft.tileentity.BannerTileEntity" to "net.minecraft.world.level.block.entity.BannerBlockEntity",
            "net.minecraft.tileentity.BarrelTileEntity" to "net.minecraft.world.level.block.entity.BarrelBlockEntity",
            "net.minecraft.tileentity.BeaconTileEntity" to "net.minecraft.world.level.block.entity.BeaconBlockEntity",
            "net.minecraft.tileentity.BedTileEntity" to "net.minecraft.world.level.block.entity.BedBlockEntity",
            "net.minecraft.tileentity.BeehiveTileEntity" to "net.minecraft.world.level.block.entity.BeehiveBlockEntity",
            "net.minecraft.tileentity.BellTileEntity" to "net.minecraft.world.level.block.entity.BellBlockEntity",
            "net.minecraft.tileentity.BlastFurnaceTileEntity" to "net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity",
            "net.minecraft.tileentity.BrewingStandTileEntity" to "net.minecraft.world.level.block.entity.BrewingStandBlockEntity",
            "net.minecraft.tileentity.CampfireTileEntity" to "net.minecraft.world.level.block.entity.CampfireBlockEntity",
            "net.minecraft.tileentity.ChestTileEntity" to "net.minecraft.world.level.block.entity.ChestBlockEntity",
            "net.minecraft.tileentity.CommandBlockLogic" to "net.minecraft.world.level.BaseCommandBlock",
            "net.minecraft.tileentity.CommandBlockTileEntity" to "net.minecraft.world.level.block.entity.CommandBlockEntity",
            "net.minecraft.tileentity.ComparatorTileEntity" to "net.minecraft.world.level.block.entity.ComparatorBlockEntity",
            "net.minecraft.tileentity.ConduitTileEntity" to "net.minecraft.world.level.block.entity.ConduitBlockEntity",
            "net.minecraft.tileentity.DaylightDetectorTileEntity" to "net.minecraft.world.level.block.entity.DaylightDetectorBlockEntity",
            "net.minecraft.tileentity.DispenserTileEntity" to "net.minecraft.world.level.block.entity.DispenserBlockEntity",
            "net.minecraft.tileentity.DropperTileEntity" to "net.minecraft.world.level.block.entity.DropperBlockEntity",
            "net.minecraft.tileentity.EnchantingTableTileEntity" to "net.minecraft.world.level.block.entity.EnchantmentTableBlockEntity",
            "net.minecraft.tileentity.EndGatewayTileEntity" to "net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity",
            "net.minecraft.tileentity.EndPortalTileEntity" to "net.minecraft.world.level.block.entity.TheEndPortalBlockEntity",
            "net.minecraft.tileentity.EnderChestTileEntity" to "net.minecraft.world.level.block.entity.EnderChestBlockEntity",
            "net.minecraft.tileentity.FurnaceTileEntity" to "net.minecraft.world.level.block.entity.FurnaceBlockEntity",
            "net.minecraft.tileentity.HopperTileEntity" to "net.minecraft.world.level.block.entity.HopperBlockEntity",
            "net.minecraft.tileentity.IChestLid" to "net.minecraft.world.level.block.entity.LidBlockEntity",
            "net.minecraft.tileentity.IHopper" to "net.minecraft.world.level.block.entity.Hopper",
            "net.minecraft.tileentity.JigsawTileEntity" to "net.minecraft.world.level.block.entity.JigsawBlockEntity",
            "net.minecraft.tileentity.JukeboxTileEntity" to "net.minecraft.world.level.block.entity.JukeboxBlockEntity",
            "net.minecraft.tileentity.LecternTileEntity" to "net.minecraft.world.level.block.entity.LecternBlockEntity",
            "net.minecraft.tileentity.LockableLootTileEntity" to "net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity",
            "net.minecraft.tileentity.LockableTileEntity" to "net.minecraft.world.level.block.entity.BaseContainerBlockEntity",
            "net.minecraft.tileentity.MobSpawnerTileEntity" to "net.minecraft.world.level.block.entity.SpawnerBlockEntity",
            "net.minecraft.tileentity.PistonTileEntity" to "net.minecraft.world.level.block.piston.PistonMovingBlockEntity",
            "net.minecraft.tileentity.ShulkerBoxTileEntity" to "net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity",
            "net.minecraft.tileentity.SignTileEntity" to "net.minecraft.world.level.block.entity.SignBlockEntity",
            "net.minecraft.tileentity.SkullTileEntity" to "net.minecraft.world.level.block.entity.SkullBlockEntity",
            "net.minecraft.tileentity.SmokerTileEntity" to "net.minecraft.world.level.block.entity.SmokerBlockEntity",
            "net.minecraft.tileentity.StructureBlockTileEntity" to "net.minecraft.world.level.block.entity.StructureBlockEntity",
            "net.minecraft.tileentity.TileEntityMerger" to "net.minecraft.world.level.block.DoubleBlockCombiner",
            "net.minecraft.tileentity.TrappedChestTileEntity" to "net.minecraft.world.level.block.entity.TrappedChestBlockEntity",
        )

        private val ALL_WAVE10_PAIRS: List<Pair<String, String>> =
            ENCHANTMENT_PAIRS + CONTAINER_PAIRS + FLUID_PAIRS + POTION_PAIRS + TILE_ENTITY_PAIRS

        // Forge1165SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f1165-subsystems-contracts-sdk-").also { it.toFile().deleteOnExit() }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcSources = ALL_WAVE10_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE10_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val srcJar = compileStubJar(dir.resolve("src-1.16.5"), dir.resolve("forge-1.16.5-subsystems.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.18.2"), dir.resolve("forge-1.18.2-subsystems.jar"), dstSources)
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
            assertTrue(ok, "Synthetic Forge 1.16.5/1.18.2 Wave 10 SDK stub compilation failed for $outJar")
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

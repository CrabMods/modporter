package com.modporter.rules.forge1122to1165

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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

/**
 * Subsystem synthetic-SDK positive and negative contract suite covering all 128 Wave 11
 * declarative rule contracts (19 Forge event/loader, 45 block, 14 tile entity, 10 NBT,
 * 25 item/enchantment, and 15 server packet types) on `forge-1.12.2-to-forge-1.16.5`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1122To1165SubsystemContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `class-renames table binds all 128 Wave 11 subsystem contracts as strictly 1-to-1 renames`() {
        val renames = Forge1122TypeAndMemberMap.fqnRenames
        val raw = requireNotNull(
            Forge1122TypeAndMemberMap::class.java.getResourceAsStream("/routes/forge1122to1165/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line ->
                val cols = line.split('\t')
                cols[0] to cols[1]
            }
        val targets = rows.map { it.second }

        assertEquals(128, ALL_WAVE11_PAIRS.size)
        for ((from, to) in ALL_WAVE11_PAIRS) {
            assertEquals(to, renames[from], "Expected exact 1.12.2 -> 1.16.5 rename for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 128 Wave 11 Forge, block, tile entity, NBT, item, enchantment, and packet contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave11-subsystems-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/subsystems").createDirectories()

        val forgeTopFile = pkg.resolve("ForgeTopLevelContracts.java")
        forgeTopFile.writeText(
            buildString {
                appendLine("package com.example.subsystems;")
                appendLine()
                for ((from, _) in FORGE_TOP_LEVEL_PAIRS) {
                    appendLine("import $from;")
                }
                appendLine()
                appendLine("public class ForgeTopLevelContracts {")
                FORGE_TOP_LEVEL_PAIRS.forEachIndexed { idx, (from, _) ->
                    val simple = from.substringAfterLast('.')
                    appendLine("    public $simple forge$idx;")
                }
                appendLine("}")
            },
        )

        val forgeNestedFile = pkg.resolve("ForgeNestedContracts.java")
        forgeNestedFile.writeText(
            """
            package com.example.subsystems;

            import net.minecraftforge.event.world.BlockEvent;
            import net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientConnectedToServerEvent;
            import net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientDisconnectionFromServerEvent;
            import net.minecraftforge.registries.IForgeRegistryEntry;

            public class ForgeNestedContracts {
                public IForgeRegistryEntry.Impl<?> regEntry;
                public BlockEvent.MultiPlaceEvent multiPlace;
                public BlockEvent.PlaceEvent placeEvent;
                public ClientConnectedToServerEvent loggedIn;
                public ClientDisconnectionFromServerEvent loggedOut;
            }
            """.trimIndent() + "\n",
        )

        val plainGroups = listOf(
            "BlockSubsystemContracts" to BLOCK_PAIRS,
            "TileEntitySubsystemContracts" to TILE_ENTITY_PAIRS,
            "NbtItemEnchantSubsystemContracts" to (NBT_PAIRS + ITEM_ENCHANT_PAIRS),
            "PacketSubsystemContracts" to PACKET_PAIRS,
        )

        val generatedPlain = plainGroups.map { (className, pairs) ->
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

        val pass = Forge1122To1165TypedApiPass(Forge1122SdkContext(syntheticSdkPair))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))
        assertTrue(result.changes.isNotEmpty(), "Expected typed API rewrites for Wave 11 1.12.2 contracts")
        assertTrue(result.changes.all { it.ruleId in pass.registeredRuleIds }, result.changes.map { it.ruleId }.toString())

        val forgeTopOut = forgeTopFile.readText()
        for ((from, to) in FORGE_TOP_LEVEL_PAIRS) {
            if (to.count { it == '.' } > from.count { it == '.' } && to.substringBeforeLast('.').substringAfterLast('.').first().isUpperCase()) {
                val outerTarget = to.substringBeforeLast('.')
                val nestedShort = outerTarget.substringAfterLast('.') + "." + to.substringAfterLast('.')
                assertTrue(
                    "import $to;" in forgeTopOut || ("import $outerTarget;" in forgeTopOut && nestedShort in forgeTopOut),
                    "Missing rewritten nested Forge target $to in:\n$forgeTopOut",
                )
            } else {
                assertTrue("import $to;" in forgeTopOut, "Missing rewritten Forge import $to")
            }
            assertFalse("import $from;" in forgeTopOut, "Stale Forge import remained: $from")
        }

        val forgeNestedOut = forgeNestedFile.readText()
        assertTrue("ForgeRegistryEntry" in forgeNestedOut, forgeNestedOut)
        assertTrue("EntityMultiPlaceEvent" in forgeNestedOut, forgeNestedOut)
        assertTrue("EntityPlaceEvent" in forgeNestedOut, forgeNestedOut)
        assertTrue("LoggedInEvent" in forgeNestedOut, forgeNestedOut)
        assertTrue("LoggedOutEvent" in forgeNestedOut, forgeNestedOut)
        assertFalse("IForgeRegistryEntry.Impl" in forgeNestedOut, forgeNestedOut)
        assertFalse("FMLNetworkEvent" in forgeNestedOut, forgeNestedOut)

        for ((file, pairs) in generatedPlain) {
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
    }

    @Test
    fun `leaves unrelated custom classes sharing Wave 11 1_12_2 simple names untouched`() {
        val modDir = temp.resolve("wave11-subsystems-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "ASMEventHandler",
            "ListenerList",
            "BlockAnvil",
            "BlockPistonBase",
            "TileEntityBeacon",
            "TileEntityMobSpawner",
            "NBTTagByte",
            "ItemElytra",
            "EnchantmentThorns",
            "SPacketChunkData",
            "SPacketSpawnMob",
            "RenderSpecificHandEvent",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave11Symbols.java")
        unrelatedFile.writeText(
            buildString {
                appendLine("package com.example.use;")
                appendLine()
                for (name in customNames) {
                    appendLine("import com.example.custom.$name;")
                }
                appendLine()
                appendLine("public class CustomWave11Symbols {")
                customNames.forEachIndexed { idx, name ->
                    appendLine("    public $name local$idx;")
                }
                appendLine("}")
            },
        )

        val pass = Forge1122To1165TypedApiPass(Forge1122SdkContext(syntheticSdkPair))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val unrelatedOut = unrelatedFile.readText()
        for (name in customNames) {
            assertTrue("import com.example.custom.$name;" in unrelatedOut, unrelatedOut)
        }
        assertFalse("net.minecraftforge.eventbus." in unrelatedOut, unrelatedOut)
        assertFalse("AnvilBlock" in unrelatedOut, unrelatedOut)
        assertFalse("PistonBlock" in unrelatedOut, unrelatedOut)
        assertFalse("BeaconTileEntity" in unrelatedOut, unrelatedOut)
        assertFalse("ByteNBT" in unrelatedOut, unrelatedOut)
        assertFalse("ElytraItem" in unrelatedOut, unrelatedOut)
        assertFalse("SChunkDataPacket" in unrelatedOut, unrelatedOut)
    }

    companion object {
        private val FORGE_TOP_LEVEL_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraftforge.fml.common.eventhandler.ASMEventHandler" to "net.minecraftforge.eventbus.ASMEventHandler",
            "net.minecraftforge.fml.common.eventhandler.ListenerList" to "net.minecraftforge.eventbus.ListenerList",
            "net.minecraftforge.event.entity.player.PlayerDropsEvent" to "net.minecraftforge.event.entity.living.LivingDropsEvent",
            "net.minecraftforge.event.entity.player.PlayerPickupXpEvent" to "net.minecraftforge.event.entity.player.PlayerXpEvent.PickupXp",
            "net.minecraftforge.fml.client.GuiModList" to "net.minecraftforge.fml.client.gui.screen.ModListScreen",
            "net.minecraftforge.client.event.MouseEvent" to "net.minecraftforge.client.event.InputEvent.RawMouseEvent",
            "net.minecraftforge.client.resource.VanillaResourceType" to "net.minecraftforge.resource.VanillaResourceType",
            "net.minecraftforge.client.resource.IResourceType" to "net.minecraftforge.resource.IResourceType",
            "net.minecraftforge.client.resource.ISelectiveResourceReloadListener" to "net.minecraftforge.resource.ISelectiveResourceReloadListener",
            "net.minecraftforge.common.EnumPlantType" to "net.minecraftforge.common.PlantType",
            "net.minecraftforge.client.event.RenderSpecificHandEvent" to "net.minecraftforge.client.event.RenderHandEvent",
            "net.minecraftforge.fml.client.config.GuiUtils" to "net.minecraftforge.fml.client.gui.GuiUtils",
            "net.minecraftforge.client.GuiIngameForge" to "net.minecraftforge.client.gui.ForgeIngameGui",
            "net.minecraftforge.fluids.Fluid" to "net.minecraft.fluid.Fluid",
        )

        private val FORGE_NESTED_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraftforge.registries.IForgeRegistryEntry.Impl" to "net.minecraftforge.registries.ForgeRegistryEntry",
            "net.minecraftforge.event.world.BlockEvent.MultiPlaceEvent" to "net.minecraftforge.event.world.BlockEvent.EntityMultiPlaceEvent",
            "net.minecraftforge.event.world.BlockEvent.PlaceEvent" to "net.minecraftforge.event.world.BlockEvent.EntityPlaceEvent",
            "net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientConnectedToServerEvent" to "net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedInEvent",
            "net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientDisconnectionFromServerEvent" to "net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedOutEvent",
        )

        private val BLOCK_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.block.BlockPressurePlate" to "net.minecraft.block.PressurePlateBlock",
            "net.minecraft.block.BlockRailBase" to "net.minecraft.block.AbstractRailBlock",
            "net.minecraft.block.BlockVine" to "net.minecraft.block.VineBlock",
            "net.minecraft.block.BlockAnvil" to "net.minecraft.block.AnvilBlock",
            "net.minecraft.block.BlockHugeMushroom" to "net.minecraft.block.HugeMushroomBlock",
            "net.minecraft.block.BlockSkull" to "net.minecraft.block.SkullBlock",
            "net.minecraft.block.BlockWeb" to "net.minecraft.block.WebBlock",
            "net.minecraft.block.BlockTNT" to "net.minecraft.block.TNTBlock",
            "net.minecraft.block.BlockBanner" to "net.minecraft.block.AbstractBannerBlock",
            "net.minecraft.block.BlockShulkerBox" to "net.minecraft.block.ShulkerBoxBlock",
            "net.minecraft.block.BlockStructureVoid" to "net.minecraft.block.StructureVoidBlock",
            "net.minecraft.block.BlockFire" to "net.minecraft.block.FireBlock",
            "net.minecraft.block.BlockPane" to "net.minecraft.block.PaneBlock",
            "net.minecraft.block.BlockBed" to "net.minecraft.block.BedBlock",
            "net.minecraft.block.BlockFlower" to "net.minecraft.block.FlowerBlock",
            "net.minecraft.block.BlockButton" to "net.minecraft.block.AbstractButtonBlock",
            "net.minecraft.block.BlockLever" to "net.minecraft.block.LeverBlock",
            "net.minecraft.block.BlockFenceGate" to "net.minecraft.block.FenceGateBlock",
            "net.minecraft.block.BlockSand" to "net.minecraft.block.SandBlock",
            "net.minecraft.block.BlockBasePressurePlate" to "net.minecraft.block.AbstractPressurePlateBlock",
            "net.minecraft.block.BlockGlass" to "net.minecraft.block.GlassBlock",
            "net.minecraft.block.BlockGrass" to "net.minecraft.block.GrassBlock",
            "net.minecraft.block.BlockStainedGlass" to "net.minecraft.block.StainedGlassBlock",
            "net.minecraft.block.BlockRail" to "net.minecraft.block.RailBlock",
            "net.minecraft.block.BlockAir" to "net.minecraft.block.AirBlock",
            "net.minecraft.block.BlockLadder" to "net.minecraft.block.LadderBlock",
            "net.minecraft.block.BlockTallGrass" to "net.minecraft.block.TallGrassBlock",
            "net.minecraft.block.BlockBreakable" to "net.minecraft.block.BreakableBlock",
            "net.minecraft.block.BlockJukebox" to "net.minecraft.block.JukeboxBlock",
            "net.minecraft.block.BlockCocoa" to "net.minecraft.block.CocoaBlock",
            "net.minecraft.block.BlockEndPortalFrame" to "net.minecraft.block.EndPortalFrameBlock",
            "net.minecraft.block.BlockEnderChest" to "net.minecraft.block.EnderChestBlock",
            "net.minecraft.block.BlockHopper" to "net.minecraft.block.HopperBlock",
            "net.minecraft.block.BlockPistonBase" to "net.minecraft.block.PistonBlock",
            "net.minecraft.block.BlockPistonExtension" to "net.minecraft.block.PistonHeadBlock",
            "net.minecraft.block.BlockPistonMoving" to "net.minecraft.block.MovingPistonBlock",
            "net.minecraft.block.BlockPortal" to "net.minecraft.block.NetherPortalBlock",
            "net.minecraft.block.BlockPumpkin" to "net.minecraft.block.CarvedPumpkinBlock",
            "net.minecraft.block.BlockRedstoneDiode" to "net.minecraft.block.RedstoneDiodeBlock",
            "net.minecraft.block.BlockSign" to "net.minecraft.block.AbstractSignBlock",
            "net.minecraft.block.BlockTripWireHook" to "net.minecraft.block.TripWireHookBlock",
            "net.minecraft.block.BlockRedstoneWire" to "net.minecraft.block.RedstoneWireBlock",
            "net.minecraft.block.BlockMobSpawner" to "net.minecraft.block.SpawnerBlock",
            "net.minecraft.block.BlockStandingSign" to "net.minecraft.block.StandingSignBlock",
            "net.minecraft.block.BlockWallSign" to "net.minecraft.block.WallSignBlock",
        )

        private val TILE_ENTITY_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.tileentity.TileEntityBeacon" to "net.minecraft.tileentity.BeaconTileEntity",
            "net.minecraft.tileentity.TileEntityBrewingStand" to "net.minecraft.tileentity.BrewingStandTileEntity",
            "net.minecraft.tileentity.TileEntityCommandBlock" to "net.minecraft.tileentity.CommandBlockTileEntity",
            "net.minecraft.tileentity.TileEntityDispenser" to "net.minecraft.tileentity.DispenserTileEntity",
            "net.minecraft.tileentity.TileEntityEnchantmentTable" to "net.minecraft.tileentity.EnchantingTableTileEntity",
            "net.minecraft.tileentity.TileEntityEnderChest" to "net.minecraft.tileentity.EnderChestTileEntity",
            "net.minecraft.tileentity.TileEntityBanner" to "net.minecraft.tileentity.BannerTileEntity",
            "net.minecraft.tileentity.TileEntityMobSpawner" to "net.minecraft.tileentity.MobSpawnerTileEntity",
            "net.minecraft.tileentity.TileEntityLockable" to "net.minecraft.tileentity.LockableTileEntity",
            "net.minecraft.tileentity.TileEntityLockableLoot" to "net.minecraft.tileentity.LockableLootTileEntity",
            "net.minecraft.tileentity.TileEntitySkull" to "net.minecraft.tileentity.SkullTileEntity",
            "net.minecraft.tileentity.TileEntitySign" to "net.minecraft.tileentity.SignTileEntity",
            "net.minecraft.tileentity.TileEntityBed" to "net.minecraft.tileentity.BedTileEntity",
            "net.minecraft.tileentity.MobSpawnerBaseLogic" to "net.minecraft.world.spawner.AbstractSpawner",
        )

        private val NBT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.nbt.NBTTagByte" to "net.minecraft.nbt.ByteNBT",
            "net.minecraft.nbt.NBTTagShort" to "net.minecraft.nbt.ShortNBT",
            "net.minecraft.nbt.NBTTagLong" to "net.minecraft.nbt.LongNBT",
            "net.minecraft.nbt.NBTTagFloat" to "net.minecraft.nbt.FloatNBT",
            "net.minecraft.nbt.NBTTagDouble" to "net.minecraft.nbt.DoubleNBT",
            "net.minecraft.nbt.NBTTagIntArray" to "net.minecraft.nbt.IntArrayNBT",
            "net.minecraft.nbt.NBTTagByteArray" to "net.minecraft.nbt.ByteArrayNBT",
            "net.minecraft.nbt.NBTTagLongArray" to "net.minecraft.nbt.LongArrayNBT",
            "net.minecraft.nbt.NBTPrimitive" to "net.minecraft.nbt.NumberNBT",
            "net.minecraft.nbt.NBTException" to "com.mojang.brigadier.exceptions.CommandSyntaxException",
        )

        private val ITEM_ENCHANT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.item.ItemDoor" to "net.minecraft.item.TallBlockItem",
            "net.minecraft.item.ItemEnchantedBook" to "net.minecraft.item.EnchantedBookItem",
            "net.minecraft.item.ItemNameTag" to "net.minecraft.item.NameTagItem",
            "net.minecraft.item.ItemDye" to "net.minecraft.item.BoneMealItem",
            "net.minecraft.item.ItemEnderPearl" to "net.minecraft.item.EnderPearlItem",
            "net.minecraft.item.ItemShears" to "net.minecraft.item.ShearsItem",
            "net.minecraft.item.ItemBanner" to "net.minecraft.item.BannerItem",
            "net.minecraft.item.ItemFlintAndSteel" to "net.minecraft.item.FlintAndSteelItem",
            "net.minecraft.item.ItemArrow" to "net.minecraft.item.ArrowItem",
            "net.minecraft.item.ItemLead" to "net.minecraft.item.LeadItem",
            "net.minecraft.item.ItemLingeringPotion" to "net.minecraft.item.LingeringPotionItem",
            "net.minecraft.item.ItemSplashPotion" to "net.minecraft.item.SplashPotionItem",
            "net.minecraft.item.ItemMap" to "net.minecraft.item.FilledMapItem",
            "net.minecraft.item.ItemTool" to "net.minecraft.item.ToolItem",
            "net.minecraft.item.ItemPotion" to "net.minecraft.item.PotionItem",
            "net.minecraft.item.ItemRecord" to "net.minecraft.item.MusicDiscItem",
            "net.minecraft.item.ItemElytra" to "net.minecraft.item.ElytraItem",
            "net.minecraft.item.ItemSkull" to "net.minecraft.item.SkullItem",
            "net.minecraft.item.ItemCompass" to "net.minecraft.item.CompassItem",
            "net.minecraft.item.ItemMapBase" to "net.minecraft.item.AbstractMapItem",
            "net.minecraft.item.ItemGlassBottle" to "net.minecraft.item.GlassBottleItem",
            "net.minecraft.enchantment.EnchantmentDamage" to "net.minecraft.enchantment.DamageEnchantment",
            "net.minecraft.enchantment.EnumEnchantmentType" to "net.minecraft.enchantment.EnchantmentType",
            "net.minecraft.enchantment.EnchantmentProtection" to "net.minecraft.enchantment.ProtectionEnchantment",
            "net.minecraft.enchantment.EnchantmentThorns" to "net.minecraft.enchantment.ThornsEnchantment",
        )

        private val PACKET_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.network.play.server.SPacketExplosion" to "net.minecraft.network.play.server.SExplosionPacket",
            "net.minecraft.network.play.server.SPacketUpdateTileEntity" to "net.minecraft.network.play.server.SUpdateTileEntityPacket",
            "net.minecraft.network.play.server.SPacketSoundEffect" to "net.minecraft.network.play.server.SPlaySoundEffectPacket",
            "net.minecraft.network.play.server.SPacketEntityStatus" to "net.minecraft.network.play.server.SEntityStatusPacket",
            "net.minecraft.network.play.server.SPacketChangeGameState" to "net.minecraft.network.play.server.SChangeGameStatePacket",
            "net.minecraft.network.play.server.SPacketChunkData" to "net.minecraft.network.play.server.SChunkDataPacket",
            "net.minecraft.network.play.server.SPacketEntityEffect" to "net.minecraft.network.play.server.SPlayEntityEffectPacket",
            "net.minecraft.network.play.server.SPacketRespawn" to "net.minecraft.network.play.server.SRespawnPacket",
            "net.minecraft.network.play.server.SPacketEntityVelocity" to "net.minecraft.network.play.server.SEntityVelocityPacket",
            "net.minecraft.network.play.server.SPacketSetPassengers" to "net.minecraft.network.play.server.SSetPassengersPacket",
            "net.minecraft.network.play.server.SPacketMaps" to "net.minecraft.network.play.server.SMapDataPacket",
            "net.minecraft.network.play.server.SPacketEntityMetadata" to "net.minecraft.network.play.server.SEntityMetadataPacket",
            "net.minecraft.network.play.server.SPacketEntityProperties" to "net.minecraft.network.play.server.SEntityPropertiesPacket",
            "net.minecraft.network.play.server.SPacketSpawnMob" to "net.minecraft.network.play.server.SSpawnMobPacket",
            "net.minecraft.network.play.server.SPacketEntityEquipment" to "net.minecraft.network.play.server.SEntityEquipmentPacket",
        )

        private val ALL_WAVE11_PAIRS: List<Pair<String, String>> =
            FORGE_TOP_LEVEL_PAIRS + FORGE_NESTED_PAIRS + BLOCK_PAIRS + TILE_ENTITY_PAIRS + NBT_PAIRS + ITEM_ENCHANT_PAIRS + PACKET_PAIRS

        // Forge1122SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f1122-subsystems-contracts-sdk-").also { it.toFile().deleteOnExit() }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val plainSrc = (FORGE_TOP_LEVEL_PAIRS + BLOCK_PAIRS + TILE_ENTITY_PAIRS + NBT_PAIRS + ITEM_ENCHANT_PAIRS + PACKET_PAIRS)
                .associate { (from, _) ->
                    val pkg = from.substringBeforeLast('.')
                    val simple = from.substringAfterLast('.')
                    from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
                }
            val srcSources = plainSrc + mapOf(
                "net/minecraftforge/registries/IForgeRegistryEntry.java" to "package net.minecraftforge.registries; public interface IForgeRegistryEntry<V> { public static class Impl<T> implements IForgeRegistryEntry<T> {} }",
                "net/minecraftforge/event/world/BlockEvent.java" to "package net.minecraftforge.event.world; public class BlockEvent { public static class MultiPlaceEvent {} public static class PlaceEvent {} }",
                "net/minecraftforge/fml/common/network/FMLNetworkEvent.java" to "package net.minecraftforge.fml.common.network; public class FMLNetworkEvent { public static class ClientConnectedToServerEvent {} public static class ClientDisconnectionFromServerEvent {} }",
            )
            val plainDst = (FORGE_TOP_LEVEL_PAIRS.filterNot { (_, to) ->
                to.endsWith(".PickupXp") || to.endsWith(".RawMouseEvent")
            } + BLOCK_PAIRS + TILE_ENTITY_PAIRS + NBT_PAIRS + ITEM_ENCHANT_PAIRS + PACKET_PAIRS)
                .associate { (_, to) ->
                    val pkg = to.substringBeforeLast('.')
                    val simple = to.substringAfterLast('.')
                    to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
                }
            val dstSources = plainDst + mapOf(
                "net/minecraftforge/event/entity/player/PlayerXpEvent.java" to "package net.minecraftforge.event.entity.player; public class PlayerXpEvent { public static class PickupXp {} }",
                "net/minecraftforge/client/event/InputEvent.java" to "package net.minecraftforge.client.event; public class InputEvent { public static class RawMouseEvent {} }",
                "net/minecraftforge/registries/ForgeRegistryEntry.java" to "package net.minecraftforge.registries; public abstract class ForgeRegistryEntry<V> {}",
                "net/minecraftforge/event/world/BlockEvent.java" to "package net.minecraftforge.event.world; public class BlockEvent { public static class EntityMultiPlaceEvent {} public static class EntityPlaceEvent {} }",
                "net/minecraftforge/client/event/ClientPlayerNetworkEvent.java" to "package net.minecraftforge.client.event; public class ClientPlayerNetworkEvent { public static class LoggedInEvent {} public static class LoggedOutEvent {} }",
            )

            val srcJar = compileStubJar(dir.resolve("src-1.12.2"), dir.resolve("forge-1.12.2-subsystems.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.16.5"), dir.resolve("forge-1.16.5-subsystems.jar"), dstSources)
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.12.2-to-forge-1.16.5",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.12.2"),
                PlatformCoordinate("forge", "1.16.5"),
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
            assertTrue(ok, "Synthetic Forge 1.12.2/1.16.5 Wave 11 SDK stub compilation failed for $outJar")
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

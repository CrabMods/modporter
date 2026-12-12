package com.modporter.rules.forge189to1122

import java.nio.file.Path

/** One explicit two-compiler transaction. The earlier, smaller profiles remain unchanged. */
internal class ForgeTypedStockBlocksCohortPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(
        inputs, blocks, profile,
        fields = listOf(blocks, ForgeVanillaItemsFields.schema, ForgeTypedEntityWorldFieldPass.worldField),
        explicitDescription = "Migrate exact stock Blocks, Items and Entity world fields in one source unit" to
            "Both compilers verify every edited field owner, descriptor and span. " +
            "A registry key match does not prove block states, behavior or save compatibility."
    ) {
    companion object {
        const val profile = "forge1122-typed-stock-blocks-items-world-v2"

        // Each row: stable_22 name, snapshot name, exact block type, shared SRG field, literal registry key.
        // The two names are independently bound, not inferred by uppercasing the old selector.
        // See scripts/audit-forge189-stock-blocks.py for the two <clinit> and mapping checks.
        private val data = """
            acacia_fence ACACIA_FENCE Block field_180405_aT acacia_fence
            acacia_fence_gate ACACIA_FENCE_GATE Block field_180387_bt acacia_fence_gate
            acacia_stairs ACACIA_STAIRS Block field_150400_ck acacia_stairs
            activator_rail ACTIVATOR_RAIL Block field_150408_cc activator_rail
            air AIR Block field_150350_a air
            anvil ANVIL Block field_150467_bQ anvil
            barrier BARRIER Block field_180401_cv barrier
            beacon BEACON BlockBeacon field_150461_bJ beacon
            bed BED Block field_150324_C bed
            bedrock BEDROCK Block field_150357_h bedrock
            birch_fence BIRCH_FENCE Block field_180404_aQ birch_fence
            birch_fence_gate BIRCH_FENCE_GATE Block field_180392_bq birch_fence_gate
            birch_stairs BIRCH_STAIRS Block field_150487_bG birch_stairs
            bookshelf BOOKSHELF Block field_150342_X bookshelf
            brewing_stand BREWING_STAND Block field_150382_bo brewing_stand
            brick_block BRICK_BLOCK Block field_150336_V brick_block
            brick_stairs BRICK_STAIRS Block field_150389_bf brick_stairs
            brown_mushroom BROWN_MUSHROOM BlockBush field_150338_P brown_mushroom
            brown_mushroom_block BROWN_MUSHROOM_BLOCK Block field_150420_aW brown_mushroom_block
            cactus CACTUS BlockCactus field_150434_aF cactus
            cake CAKE Block field_150414_aQ cake
            carpet CARPET Block field_150404_cg carpet
            carrots CARROTS Block field_150459_bM carrots
            cauldron CAULDRON BlockCauldron field_150383_bp cauldron
            chest CHEST BlockChest field_150486_ae chest
            clay CLAY Block field_150435_aG clay
            coal_block COAL_BLOCK Block field_150402_ci coal_block
            coal_ore COAL_ORE Block field_150365_q coal_ore
            cobblestone COBBLESTONE Block field_150347_e cobblestone
            cobblestone_wall COBBLESTONE_WALL Block field_150463_bK cobblestone_wall
            cocoa COCOA Block field_150375_by cocoa
            command_block COMMAND_BLOCK Block field_150483_bI command_block
            crafting_table CRAFTING_TABLE Block field_150462_ai crafting_table
            dark_oak_fence DARK_OAK_FENCE Block field_180406_aS dark_oak_fence
            dark_oak_fence_gate DARK_OAK_FENCE_GATE Block field_180385_bs dark_oak_fence_gate
            dark_oak_stairs DARK_OAK_STAIRS Block field_150401_cl dark_oak_stairs
            daylight_detector DAYLIGHT_DETECTOR BlockDaylightDetector field_150453_bW daylight_detector
            daylight_detector_inverted DAYLIGHT_DETECTOR_INVERTED BlockDaylightDetector field_180402_cm daylight_detector_inverted
            deadbush DEADBUSH BlockDeadBush field_150330_I deadbush
            detector_rail DETECTOR_RAIL Block field_150319_E detector_rail
            diamond_block DIAMOND_BLOCK Block field_150484_ah diamond_block
            diamond_ore DIAMOND_ORE Block field_150482_ag diamond_ore
            dirt DIRT Block field_150346_d dirt
            dispenser DISPENSER Block field_150367_z dispenser
            double_plant DOUBLE_PLANT BlockDoublePlant field_150398_cm double_plant
            double_stone_slab DOUBLE_STONE_SLAB BlockSlab field_150334_T double_stone_slab
            double_stone_slab2 DOUBLE_STONE_SLAB2 BlockSlab field_180388_cO double_stone_slab2
            double_wooden_slab DOUBLE_WOODEN_SLAB BlockSlab field_150373_bw double_wooden_slab
            dragon_egg DRAGON_EGG Block field_150380_bt dragon_egg
            dropper DROPPER Block field_150409_cd dropper
            emerald_block EMERALD_BLOCK Block field_150475_bE emerald_block
            emerald_ore EMERALD_ORE Block field_150412_bA emerald_ore
            enchanting_table ENCHANTING_TABLE Block field_150381_bn enchanting_table
            end_portal END_PORTAL Block field_150384_bq end_portal
            end_portal_frame END_PORTAL_FRAME Block field_150378_br end_portal_frame
            end_stone END_STONE Block field_150377_bs end_stone
            ender_chest ENDER_CHEST Block field_150477_bB ender_chest
            farmland FARMLAND Block field_150458_ak farmland
            fire FIRE BlockFire field_150480_ab fire
            flower_pot FLOWER_POT Block field_150457_bL flower_pot
            flowing_lava FLOWING_LAVA BlockDynamicLiquid field_150356_k flowing_lava
            flowing_water FLOWING_WATER BlockDynamicLiquid field_150358_i flowing_water
            furnace FURNACE Block field_150460_al furnace
            glass GLASS Block field_150359_w glass
            glass_pane GLASS_PANE Block field_150410_aZ glass_pane
            glowstone GLOWSTONE Block field_150426_aN glowstone
            gold_block GOLD_BLOCK Block field_150340_R gold_block
            gold_ore GOLD_ORE Block field_150352_o gold_ore
            golden_rail GOLDEN_RAIL Block field_150318_D golden_rail
            grass GRASS BlockGrass field_150349_c grass
            gravel GRAVEL Block field_150351_n gravel
            hardened_clay HARDENED_CLAY Block field_150405_ch hardened_clay
            hay_block HAY_BLOCK Block field_150407_cf hay_block
            heavy_weighted_pressure_plate HEAVY_WEIGHTED_PRESSURE_PLATE Block field_150443_bT heavy_weighted_pressure_plate
            hopper HOPPER BlockHopper field_150438_bZ hopper
            ice ICE Block field_150432_aD ice
            iron_bars IRON_BARS Block field_150411_aY iron_bars
            iron_block IRON_BLOCK Block field_150339_S iron_block
            iron_ore IRON_ORE Block field_150366_p iron_ore
            iron_trapdoor IRON_TRAPDOOR Block field_180400_cw iron_trapdoor
            jukebox JUKEBOX Block field_150421_aI jukebox
            jungle_fence JUNGLE_FENCE Block field_180403_aR jungle_fence
            jungle_fence_gate JUNGLE_FENCE_GATE Block field_180386_br jungle_fence_gate
            jungle_stairs JUNGLE_STAIRS Block field_150481_bH jungle_stairs
            ladder LADDER Block field_150468_ap ladder
            lapis_block LAPIS_BLOCK Block field_150368_y lapis_block
            lapis_ore LAPIS_ORE Block field_150369_x lapis_ore
            lava LAVA BlockStaticLiquid field_150353_l lava
            leaves LEAVES BlockLeaves field_150362_t leaves
            leaves2 LEAVES2 BlockLeaves field_150361_u leaves2
            lever LEVER Block field_150442_at lever
            light_weighted_pressure_plate LIGHT_WEIGHTED_PRESSURE_PLATE Block field_150445_bS light_weighted_pressure_plate
            lit_furnace LIT_FURNACE Block field_150470_am lit_furnace
            lit_pumpkin LIT_PUMPKIN Block field_150428_aP lit_pumpkin
            lit_redstone_lamp LIT_REDSTONE_LAMP Block field_150374_bv lit_redstone_lamp
            lit_redstone_ore LIT_REDSTONE_ORE Block field_150439_ay lit_redstone_ore
            log LOG Block field_150364_r log
            log2 LOG2 Block field_150363_s log2
            melon_block MELON_BLOCK Block field_150440_ba melon_block
            melon_stem MELON_STEM Block field_150394_bc melon_stem
            mob_spawner MOB_SPAWNER Block field_150474_ac mob_spawner
            monster_egg MONSTER_EGG Block field_150418_aU monster_egg
            mossy_cobblestone MOSSY_COBBLESTONE Block field_150341_Y mossy_cobblestone
            mycelium MYCELIUM BlockMycelium field_150391_bh mycelium
            nether_brick NETHER_BRICK Block field_150385_bj nether_brick
            nether_brick_fence NETHER_BRICK_FENCE Block field_150386_bk nether_brick_fence
            nether_brick_stairs NETHER_BRICK_STAIRS Block field_150387_bl nether_brick_stairs
            nether_wart NETHER_WART Block field_150388_bm nether_wart
            netherrack NETHERRACK Block field_150424_aL netherrack
            noteblock NOTEBLOCK Block field_150323_B noteblock
            oak_fence OAK_FENCE Block field_180407_aO fence
            oak_fence_gate OAK_FENCE_GATE Block field_180390_bo fence_gate
            oak_stairs OAK_STAIRS Block field_150476_ad oak_stairs
            obsidian OBSIDIAN Block field_150343_Z obsidian
            packed_ice PACKED_ICE Block field_150403_cj packed_ice
            piston PISTON BlockPistonBase field_150331_J piston
            piston_extension PISTON_EXTENSION BlockPistonMoving field_180384_M piston_extension
            piston_head PISTON_HEAD BlockPistonExtension field_150332_K piston_head
            planks PLANKS Block field_150344_f planks
            portal PORTAL BlockPortal field_150427_aO portal
            potatoes POTATOES Block field_150469_bN potatoes
            powered_comparator POWERED_COMPARATOR BlockRedstoneComparator field_150455_bV powered_comparator
            powered_repeater POWERED_REPEATER BlockRedstoneRepeater field_150416_aS powered_repeater
            prismarine PRISMARINE Block field_180397_cI prismarine
            pumpkin PUMPKIN Block field_150423_aK pumpkin
            pumpkin_stem PUMPKIN_STEM Block field_150393_bb pumpkin_stem
            quartz_block QUARTZ_BLOCK Block field_150371_ca quartz_block
            quartz_ore QUARTZ_ORE Block field_150449_bY quartz_ore
            quartz_stairs QUARTZ_STAIRS Block field_150370_cb quartz_stairs
            rail RAIL Block field_150448_aq rail
            red_flower RED_FLOWER BlockFlower field_150328_O red_flower
            red_mushroom RED_MUSHROOM BlockBush field_150337_Q red_mushroom
            red_mushroom_block RED_MUSHROOM_BLOCK Block field_150419_aX red_mushroom_block
            red_sandstone RED_SANDSTONE Block field_180395_cM red_sandstone
            red_sandstone_stairs RED_SANDSTONE_STAIRS Block field_180396_cN red_sandstone_stairs
            redstone_block REDSTONE_BLOCK Block field_150451_bX redstone_block
            redstone_lamp REDSTONE_LAMP Block field_150379_bu redstone_lamp
            redstone_ore REDSTONE_ORE Block field_150450_ax redstone_ore
            redstone_torch REDSTONE_TORCH Block field_150429_aA redstone_torch
            redstone_wire REDSTONE_WIRE BlockRedstoneWire field_150488_af redstone_wire
            reeds REEDS BlockReed field_150436_aH reeds
            sand SAND BlockSand field_150354_m sand
            sandstone SANDSTONE Block field_150322_A sandstone
            sandstone_stairs SANDSTONE_STAIRS Block field_150372_bz sandstone_stairs
            sapling SAPLING Block field_150345_g sapling
            sea_lantern SEA_LANTERN Block field_180398_cJ sea_lantern
            skull SKULL BlockSkull field_150465_bP skull
            slime_block SLIME_BLOCK Block field_180399_cE slime
            snow SNOW Block field_150433_aE snow
            snow_layer SNOW_LAYER Block field_150431_aC snow_layer
            soul_sand SOUL_SAND Block field_150425_aM soul_sand
            sponge SPONGE Block field_150360_v sponge
            spruce_fence SPRUCE_FENCE Block field_180408_aP spruce_fence
            spruce_fence_gate SPRUCE_FENCE_GATE Block field_180391_bp spruce_fence_gate
            spruce_stairs SPRUCE_STAIRS Block field_150485_bF spruce_stairs
            stained_glass STAINED_GLASS BlockStainedGlass field_150399_cn stained_glass
            stained_glass_pane STAINED_GLASS_PANE BlockStainedGlassPane field_150397_co stained_glass_pane
            stained_hardened_clay STAINED_HARDENED_CLAY Block field_150406_ce stained_hardened_clay
            standing_banner STANDING_BANNER Block field_180393_cK standing_banner
            standing_sign STANDING_SIGN Block field_150472_an standing_sign
            sticky_piston STICKY_PISTON BlockPistonBase field_150320_F sticky_piston
            stone STONE Block field_150348_b stone
            stone_brick_stairs STONE_BRICK_STAIRS Block field_150390_bg stone_brick_stairs
            stone_button STONE_BUTTON Block field_150430_aB stone_button
            stone_pressure_plate STONE_PRESSURE_PLATE Block field_150456_au stone_pressure_plate
            stone_slab STONE_SLAB BlockSlab field_150333_U stone_slab
            stone_slab2 STONE_SLAB2 BlockSlab field_180389_cP stone_slab2
            stone_stairs STONE_STAIRS Block field_150446_ar stone_stairs
            stonebrick STONEBRICK Block field_150417_aV stonebrick
            tallgrass TALLGRASS BlockTallGrass field_150329_H tallgrass
            tnt TNT Block field_150335_W tnt
            torch TORCH Block field_150478_aa torch
            trapdoor TRAPDOOR Block field_150415_aT trapdoor
            trapped_chest TRAPPED_CHEST Block field_150447_bR trapped_chest
            tripwire TRIPWIRE Block field_150473_bD tripwire
            tripwire_hook TRIPWIRE_HOOK BlockTripWireHook field_150479_bC tripwire_hook
            unlit_redstone_torch UNLIT_REDSTONE_TORCH Block field_150437_az unlit_redstone_torch
            unpowered_comparator UNPOWERED_COMPARATOR BlockRedstoneComparator field_150441_bU unpowered_comparator
            unpowered_repeater UNPOWERED_REPEATER BlockRedstoneRepeater field_150413_aR unpowered_repeater
            vine VINE Block field_150395_bd vine
            wall_banner WALL_BANNER Block field_180394_cL wall_banner
            wall_sign WALL_SIGN Block field_150444_as wall_sign
            water WATER BlockStaticLiquid field_150355_j water
            waterlily WATERLILY Block field_150392_bi waterlily
            web WEB Block field_150321_G web
            wheat WHEAT Block field_150464_aj wheat
            wooden_button WOODEN_BUTTON Block field_150471_bO wooden_button
            wooden_pressure_plate WOODEN_PRESSURE_PLATE Block field_150452_aw wooden_pressure_plate
            wooden_slab WOODEN_SLAB BlockSlab field_150376_bx wooden_slab
            wool WOOL Block field_150325_L wool
            yellow_flower YELLOW_FLOWER BlockFlower field_150327_N yellow_flower
        """.trimIndent()

        private val changedDoors = setOf(
            "acacia_door", "birch_door", "dark_oak_door", "iron_door", "jungle_door", "oak_door", "spruce_door"
        )

        internal val blocks = TypedRegistryFieldSchema(
            owner = "net.minecraft.init.Blocks",
            descriptorRoot = "net.minecraft.block.",
            fields = data.lineSequence().map { line ->
                val (old, target, type, srg, key) = line.split(' ')
                NativeRegistryField(old, target, type, srg, key)
            }.toList(),
            held = changedDoors.associateWith {
                "the native field descriptor changes from Block to BlockDoor; a simple rename may change overload selection"
            }
        )
    }
}

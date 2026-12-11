package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedItemsFieldPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, ForgeVanillaItemsFields.schema, profile) {
    companion object {
        const val profile = "forge1122-typed-item-fields-v1"
    }
}

internal object ForgeVanillaItemsFields {
    // Verified in both native SDKs and MCP maps, including <clinit>'s stock registry key.
    // Do not treat the old potion stack metadata scheme as a field-only migration.
    private val data = """
        acacia_door ACACIA_DOOR Item field_179572_au acacia_door
        apple APPLE Item field_151034_e apple
        armor_stand ARMOR_STAND ItemArmorStand field_179565_cj armor_stand
        arrow ARROW Item field_151032_g arrow
        baked_potato BAKED_POTATO Item field_151168_bH baked_potato
        banner BANNER Item field_179564_cE banner
        bed BED Item field_151104_aV bed
        beef BEEF Item field_151082_bd beef
        birch_door BIRCH_DOOR Item field_179568_as birch_door
        blaze_powder BLAZE_POWDER Item field_151065_br blaze_powder
        blaze_rod BLAZE_ROD Item field_151072_bj blaze_rod
        boat BOAT Item field_151124_az boat
        bone BONE Item field_151103_aS bone
        book BOOK Item field_151122_aG book
        bow BOW ItemBow field_151031_f bow
        bowl BOWL Item field_151054_z bowl
        bread BREAD Item field_151025_P bread
        brewing_stand BREWING_STAND Item field_151067_bt brewing_stand
        brick BRICK Item field_151118_aC brick
        bucket BUCKET Item field_151133_ar bucket
        cake CAKE Item field_151105_aU cake
        carrot CARROT Item field_151172_bF carrot
        carrot_on_a_stick CARROT_ON_A_STICK Item field_151146_bM carrot_on_a_stick
        cauldron CAULDRON Item field_151066_bu cauldron
        chainmail_boots CHAINMAIL_BOOTS ItemArmor field_151029_X chainmail_boots
        chainmail_chestplate CHAINMAIL_CHESTPLATE ItemArmor field_151023_V chainmail_chestplate
        chainmail_helmet CHAINMAIL_HELMET ItemArmor field_151020_U chainmail_helmet
        chainmail_leggings CHAINMAIL_LEGGINGS ItemArmor field_151022_W chainmail_leggings
        chest_minecart CHEST_MINECART Item field_151108_aI chest_minecart
        chicken CHICKEN Item field_151076_bf chicken
        clay_ball CLAY_BALL Item field_151119_aD clay_ball
        clock CLOCK Item field_151113_aN clock
        coal COAL Item field_151044_h coal
        command_block_minecart COMMAND_BLOCK_MINECART Item field_151095_cc command_block_minecart
        comparator COMPARATOR Item field_151132_bS comparator
        compass COMPASS Item field_151111_aL compass
        cooked_beef COOKED_BEEF Item field_151083_be cooked_beef
        cooked_chicken COOKED_CHICKEN Item field_151077_bg cooked_chicken
        cooked_fish COOKED_FISH Item field_179566_aV cooked_fish
        cooked_mutton COOKED_MUTTON Item field_179557_bn cooked_mutton
        cooked_porkchop COOKED_PORKCHOP Item field_151157_am cooked_porkchop
        cooked_rabbit COOKED_RABBIT Item field_179559_bp cooked_rabbit
        cookie COOKIE Item field_151106_aX cookie
        dark_oak_door DARK_OAK_DOOR Item field_179571_av dark_oak_door
        diamond DIAMOND Item field_151045_i diamond
        diamond_axe DIAMOND_AXE Item field_151056_x diamond_axe
        diamond_boots DIAMOND_BOOTS ItemArmor field_151175_af diamond_boots
        diamond_chestplate DIAMOND_CHESTPLATE ItemArmor field_151163_ad diamond_chestplate
        diamond_helmet DIAMOND_HELMET ItemArmor field_151161_ac diamond_helmet
        diamond_hoe DIAMOND_HOE Item field_151012_L diamond_hoe
        diamond_horse_armor DIAMOND_HORSE_ARMOR Item field_151125_bZ diamond_horse_armor
        diamond_leggings DIAMOND_LEGGINGS ItemArmor field_151173_ae diamond_leggings
        diamond_pickaxe DIAMOND_PICKAXE Item field_151046_w diamond_pickaxe
        diamond_shovel DIAMOND_SHOVEL Item field_151047_v diamond_shovel
        diamond_sword DIAMOND_SWORD Item field_151048_u diamond_sword
        dye DYE Item field_151100_aR dye
        egg EGG Item field_151110_aK egg
        emerald EMERALD Item field_151166_bC emerald
        ender_eye ENDER_EYE Item field_151061_bv ender_eye
        ender_pearl ENDER_PEARL Item field_151079_bi ender_pearl
        experience_bottle EXPERIENCE_BOTTLE Item field_151062_by experience_bottle
        feather FEATHER Item field_151008_G feather
        fermented_spider_eye FERMENTED_SPIDER_EYE Item field_151071_bq fermented_spider_eye
        filled_map FILLED_MAP ItemMap field_151098_aY filled_map
        fire_charge FIRE_CHARGE Item field_151059_bz fire_charge
        firework_charge FIREWORK_CHARGE Item field_151154_bQ firework_charge
        fireworks FIREWORKS Item field_151152_bP fireworks
        fish FISH Item field_151115_aP fish
        fishing_rod FISHING_ROD ItemFishingRod field_151112_aM fishing_rod
        flint FLINT Item field_151145_ak flint
        flint_and_steel FLINT_AND_STEEL Item field_151033_d flint_and_steel
        flower_pot FLOWER_POT Item field_151162_bE flower_pot
        furnace_minecart FURNACE_MINECART Item field_151109_aJ furnace_minecart
        ghast_tear GHAST_TEAR Item field_151073_bk ghast_tear
        glass_bottle GLASS_BOTTLE Item field_151069_bo glass_bottle
        glowstone_dust GLOWSTONE_DUST Item field_151114_aO glowstone_dust
        gold_ingot GOLD_INGOT Item field_151043_k gold_ingot
        gold_nugget GOLD_NUGGET Item field_151074_bl gold_nugget
        golden_apple GOLDEN_APPLE Item field_151153_ao golden_apple
        golden_axe GOLDEN_AXE Item field_151006_E golden_axe
        golden_boots GOLDEN_BOOTS ItemArmor field_151151_aj golden_boots
        golden_carrot GOLDEN_CARROT Item field_151150_bK golden_carrot
        golden_chestplate GOLDEN_CHESTPLATE ItemArmor field_151171_ah golden_chestplate
        golden_helmet GOLDEN_HELMET ItemArmor field_151169_ag golden_helmet
        golden_hoe GOLDEN_HOE Item field_151013_M golden_hoe
        golden_horse_armor GOLDEN_HORSE_ARMOR Item field_151136_bY golden_horse_armor
        golden_leggings GOLDEN_LEGGINGS ItemArmor field_151149_ai golden_leggings
        golden_pickaxe GOLDEN_PICKAXE Item field_151005_D golden_pickaxe
        golden_shovel GOLDEN_SHOVEL Item field_151011_C golden_shovel
        golden_sword GOLDEN_SWORD Item field_151010_B golden_sword
        gunpowder GUNPOWDER Item field_151016_H gunpowder
        hopper_minecart HOPPER_MINECART Item field_151140_bW hopper_minecart
        iron_axe IRON_AXE Item field_151036_c iron_axe
        iron_boots IRON_BOOTS ItemArmor field_151167_ab iron_boots
        iron_chestplate IRON_CHESTPLATE ItemArmor field_151030_Z iron_chestplate
        iron_door IRON_DOOR Item field_151139_aw iron_door
        iron_helmet IRON_HELMET ItemArmor field_151028_Y iron_helmet
        iron_hoe IRON_HOE Item field_151019_K iron_hoe
        iron_horse_armor IRON_HORSE_ARMOR Item field_151138_bX iron_horse_armor
        iron_ingot IRON_INGOT Item field_151042_j iron_ingot
        iron_leggings IRON_LEGGINGS ItemArmor field_151165_aa iron_leggings
        iron_pickaxe IRON_PICKAXE Item field_151035_b iron_pickaxe
        iron_shovel IRON_SHOVEL Item field_151037_a iron_shovel
        iron_sword IRON_SWORD Item field_151040_l iron_sword
        item_frame ITEM_FRAME Item field_151160_bD item_frame
        jungle_door JUNGLE_DOOR Item field_179567_at jungle_door
        lava_bucket LAVA_BUCKET Item field_151129_at lava_bucket
        lead LEAD Item field_151058_ca lead
        leather LEATHER Item field_151116_aA leather
        leather_boots LEATHER_BOOTS ItemArmor field_151021_T leather_boots
        leather_chestplate LEATHER_CHESTPLATE ItemArmor field_151027_R leather_chestplate
        leather_helmet LEATHER_HELMET ItemArmor field_151024_Q leather_helmet
        leather_leggings LEATHER_LEGGINGS ItemArmor field_151026_S leather_leggings
        magma_cream MAGMA_CREAM Item field_151064_bs magma_cream
        map MAP ItemEmptyMap field_151148_bJ map
        melon MELON Item field_151127_ba melon
        melon_seeds MELON_SEEDS Item field_151081_bc melon_seeds
        milk_bucket MILK_BUCKET Item field_151117_aB milk_bucket
        minecart MINECART Item field_151143_au minecart
        mushroom_stew MUSHROOM_STEW Item field_151009_A mushroom_stew
        mutton MUTTON Item field_179561_bm mutton
        name_tag NAME_TAG Item field_151057_cb name_tag
        nether_star NETHER_STAR Item field_151156_bN nether_star
        nether_wart NETHER_WART Item field_151075_bm nether_wart
        netherbrick NETHERBRICK Item field_151130_bT netherbrick
        oak_door OAK_DOOR Item field_179570_aq wooden_door
        painting PAINTING Item field_151159_an painting
        paper PAPER Item field_151121_aF paper
        poisonous_potato POISONOUS_POTATO Item field_151170_bI poisonous_potato
        porkchop PORKCHOP Item field_151147_al porkchop
        potato POTATO Item field_151174_bG potato
        prismarine_crystals PRISMARINE_CRYSTALS Item field_179563_cD prismarine_crystals
        prismarine_shard PRISMARINE_SHARD Item field_179562_cC prismarine_shard
        pumpkin_pie PUMPKIN_PIE Item field_151158_bO pumpkin_pie
        pumpkin_seeds PUMPKIN_SEEDS Item field_151080_bb pumpkin_seeds
        quartz QUARTZ Item field_151128_bU quartz
        rabbit RABBIT Item field_179558_bo rabbit
        rabbit_foot RABBIT_FOOT Item field_179556_br rabbit_foot
        rabbit_hide RABBIT_HIDE Item field_179555_bs rabbit_hide
        rabbit_stew RABBIT_STEW Item field_179560_bq rabbit_stew
        record_11 RECORD_11 Item field_151086_cn record_11
        record_13 RECORD_13 Item field_151096_cd record_13
        record_blocks RECORD_BLOCKS Item field_151094_cf record_blocks
        record_cat RECORD_CAT Item field_151093_ce record_cat
        record_chirp RECORD_CHIRP Item field_151091_cg record_chirp
        record_far RECORD_FAR Item field_151092_ch record_far
        record_mall RECORD_MALL Item field_151089_ci record_mall
        record_mellohi RECORD_MELLOHI Item field_151090_cj record_mellohi
        record_stal RECORD_STAL Item field_151087_ck record_stal
        record_strad RECORD_STRAD Item field_151088_cl record_strad
        record_wait RECORD_WAIT Item field_151084_co record_wait
        record_ward RECORD_WARD Item field_151085_cm record_ward
        redstone REDSTONE Item field_151137_ax redstone
        reeds REEDS Item field_151120_aE reeds
        repeater REPEATER Item field_151107_aW repeater
        rotten_flesh ROTTEN_FLESH Item field_151078_bh rotten_flesh
        saddle SADDLE Item field_151141_av saddle
        shears SHEARS ItemShears field_151097_aZ shears
        sign SIGN Item field_151155_ap sign
        skull SKULL Item field_151144_bL skull
        slime_ball SLIME_BALL Item field_151123_aH slime_ball
        snowball SNOWBALL Item field_151126_ay snowball
        spawn_egg SPAWN_EGG Item field_151063_bx spawn_egg
        speckled_melon SPECKLED_MELON Item field_151060_bw speckled_melon
        spider_eye SPIDER_EYE Item field_151070_bp spider_eye
        spruce_door SPRUCE_DOOR Item field_179569_ar spruce_door
        stick STICK Item field_151055_y stick
        stone_axe STONE_AXE Item field_151049_t stone_axe
        stone_hoe STONE_HOE Item field_151018_J stone_hoe
        stone_pickaxe STONE_PICKAXE Item field_151050_s stone_pickaxe
        stone_shovel STONE_SHOVEL Item field_151051_r stone_shovel
        stone_sword STONE_SWORD Item field_151052_q stone_sword
        string STRING Item field_151007_F string
        sugar SUGAR Item field_151102_aT sugar
        tnt_minecart TNT_MINECART Item field_151142_bV tnt_minecart
        water_bucket WATER_BUCKET Item field_151131_as water_bucket
        wheat WHEAT Item field_151015_O wheat
        wheat_seeds WHEAT_SEEDS Item field_151014_N wheat_seeds
        wooden_axe WOODEN_AXE Item field_151053_p wooden_axe
        wooden_hoe WOODEN_HOE Item field_151017_I wooden_hoe
        wooden_pickaxe WOODEN_PICKAXE Item field_151039_o wooden_pickaxe
        wooden_shovel WOODEN_SHOVEL Item field_151038_n wooden_shovel
        wooden_sword WOODEN_SWORD Item field_151041_m wooden_sword
        writable_book WRITABLE_BOOK Item field_151099_bA writable_book
        written_book WRITTEN_BOOK Item field_151164_bB written_book
    """.trimIndent()

    val schema = TypedRegistryFieldSchema("net.minecraft.init.Items", "net.minecraft.item.",
        data.lineSequence().map { line ->
            val (old, target, descriptor, srg, key) = line.split(' ')
            NativeRegistryField(old, target, descriptor, srg, key)
        }.toList(),
        held = mapOf(
            "enchanted_book" to "the legacy declaration descriptor differs; no verified field identity",
            "potionitem" to "the legacy potion metadata contract is not a field-only migration"
        )
    )
}

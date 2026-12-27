package com.modporter.rules.forge1122to189

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets.UTF_8
import java.util.zip.GZIPInputStream

/**
 * Declarative, SDK-verified mapping tables for Forge 1.12.2 -> Forge 1.8.9.
 * Loads strictly injective class renames and full-JVM-descriptor-qualified field
 * and method renames from bundled resources (zero anonymous `$1`/`$2` entries,
 * zero hardcoded mod names, zero unverified fallbacks).
 */
internal class Forge1122BackportMappings private constructor(
    val classRenames: Map<String, String>,
    val fieldRenames: Map<Pair<String, String>, FieldRenameEntry>,
    val methodRenames: Map<Triple<String, String, Int>, List<MethodRenameEntry>>,
    val srgToMcpFields: Map<String, String>,
    val srgToMcpMethods: Map<String, String>,
) {
    data class FieldRenameEntry(
        val owner1122: String,
        val fromName: String,
        val toName: String,
        val descriptor1122: String,
    )

    data class MethodRenameEntry(
        val owner1122: String,
        val fromName: String,
        val arity: Int,
        val toName: String,
        val descriptor1122: String,
        val descriptor189: String,
    ) {
        val paramTypes1122: List<String> by lazy { parseMethodParamTypes(descriptor1122) }
    }

    val classRenamesBySourceFqn: Map<String, String> =
        classRenames.entries.associate { (k, v) -> k.replace('$', '.') to v }

    fun targetClassFor(source1122BinaryOrSource: String): String? =
        classRenames[source1122BinaryOrSource] ?: classRenamesBySourceFqn[source1122BinaryOrSource]

    companion object {
        private const val CLASS_RENAMES_RESOURCE = "routes/forge1122to189/class-renames.tsv"
        private const val FIELD_RENAMES_RESOURCE = "routes/forge1122to189/field-renames.tsv.gz"
        private const val METHOD_RENAMES_RESOURCE = "routes/forge1122to189/method-renames.tsv.gz"
        private const val SRG_TO_MCP_189_RESOURCE = "routes/forge1122to189/srg-to-mcp-189.tsv.gz"
        private val ANONYMOUS_CLASS_RE = Regex("""\$\d+(?:$|\$)""")
        private val FULL_METHOD_DESC_RE = Regex("""^\([^)]*\)(?:V|\[*(?:[BCDFIJSZ]|L[^;]+;))$""")
        private val FIELD_DESC_RE = Regex("""^\[*(?:[BCDFIJSZ]|L[^;]+;)$""")

        val INSTANCE: Forge1122BackportMappings by lazy { load() }

        /** Parse JVM parameter descriptors into Java type names (e.g. `int`, `java.lang.String`, `int[]`). */
        fun parseMethodParamTypes(descriptor: String): List<String> {
            val end = descriptor.indexOf(')')
            require(descriptor.startsWith("(") && end > 0) { "Invalid JVM method descriptor: $descriptor" }
            val result = mutableListOf<String>()
            var i = 1
            while (i < end) {
                var dims = 0
                while (i < end && descriptor[i] == '[') {
                    dims++
                    i++
                }
                val base = when (descriptor[i++]) {
                    'B' -> "byte"
                    'C' -> "char"
                    'D' -> "double"
                    'F' -> "float"
                    'I' -> "int"
                    'J' -> "long"
                    'S' -> "short"
                    'Z' -> "boolean"
                    'L' -> {
                        val semi = descriptor.indexOf(';', i)
                        require(semi in i until end) { "Malformed object type in descriptor: $descriptor" }
                        val internal = descriptor.substring(i, semi)
                        i = semi + 1
                        internal.replace('/', '.')
                    }
                    else -> error("Unknown JVM descriptor char in $descriptor")
                }
                result += base + "[]".repeat(dims)
            }
            return result
        }

        /** Verified 1.12.2 `net.minecraft.init.Biomes.<CONST>` -> 1.8.9 `net.minecraft.world.biome.BiomeGenBase.<field>`. */
        val BIOME_CONSTANTS: Map<String, String> = mapOf(
            "OCEAN" to "ocean",
            "PLAINS" to "plains",
            "DESERT" to "desert",
            "EXTREME_HILLS" to "extremeHills",
            "FOREST" to "forest",
            "TAIGA" to "taiga",
            "SWAMPLAND" to "swampland",
            "RIVER" to "river",
            "HELL" to "hell",
            "SKY" to "sky",
            "FROZEN_OCEAN" to "frozenOcean",
            "FROZEN_RIVER" to "frozenRiver",
            "ICE_PLAINS" to "icePlains",
            "ICE_MOUNTAINS" to "iceMountains",
            "MUSHROOM_ISLAND" to "mushroomIsland",
            "MUSHROOM_ISLAND_SHORE" to "mushroomIslandShore",
            "BEACH" to "beach",
            "DESERT_HILLS" to "desertHills",
            "FOREST_HILLS" to "forestHills",
            "TAIGA_HILLS" to "taigaHills",
            "EXTREME_HILLS_EDGE" to "extremeHillsEdge",
            "JUNGLE" to "jungle",
            "JUNGLE_HILLS" to "jungleHills",
            "JUNGLE_EDGE" to "jungleEdge",
            "DEEP_OCEAN" to "deepOcean",
            "STONE_BEACH" to "stoneBeach",
            "COLD_BEACH" to "coldBeach",
            "BIRCH_FOREST" to "birchForest",
            "BIRCH_FOREST_HILLS" to "birchForestHills",
            "ROOFED_FOREST" to "roofedForest",
            "COLD_TAIGA" to "coldTaiga",
            "COLD_TAIGA_HILLS" to "coldTaigaHills",
            "REDWOOD_TAIGA" to "megaTaiga",
            "REDWOOD_TAIGA_HILLS" to "megaTaigaHills",
            "EXTREME_HILLS_WITH_TREES" to "extremeHillsPlus",
            "SAVANNA" to "savanna",
            "SAVANNA_PLATEAU" to "savannaPlateau",
            "MESA" to "mesa",
            "MESA_ROCK" to "mesaPlateau_F",
            "MESA_CLEAR_ROCK" to "mesaPlateau",
        )

        /** Verified 1.12.2 `net.minecraft.block.SoundType.<CONST>` -> 1.8.9 `net.minecraft.block.Block.<soundType>`. */
        val SOUND_TYPE_CONSTANTS: Map<String, String> = mapOf(
            "WOOD" to "soundTypeWood",
            "GROUND" to "soundTypeGravel",
            "PLANT" to "soundTypeGrass",
            "STONE" to "soundTypePiston",
            "METAL" to "soundTypeMetal",
            "GLASS" to "soundTypeGlass",
            "CLOTH" to "soundTypeCloth",
            "SAND" to "soundTypeSand",
            "SNOW" to "soundTypeSnow",
            "LADDER" to "soundTypeLadder",
            "ANVIL" to "soundTypeAnvil",
        )

        /** Verified 1.12.2 `net.minecraft.init.MobEffects.<CONST>` -> 1.8.9 `net.minecraft.potion.Potion.<field>`. */
        val MOB_EFFECT_CONSTANTS: Map<String, String> = mapOf(
            "SPEED" to "moveSpeed",
            "SLOWNESS" to "moveSlowdown",
            "HASTE" to "digSpeed",
            "MINING_FATIGUE" to "digSlowdown",
            "STRENGTH" to "damageBoost",
            "INSTANT_HEALTH" to "heal",
            "INSTANT_DAMAGE" to "harm",
            "JUMP_BOOST" to "jump",
            "NAUSEA" to "confusion",
            "REGENERATION" to "regeneration",
            "RESISTANCE" to "resistance",
            "FIRE_RESISTANCE" to "fireResistance",
            "WATER_BREATHING" to "waterBreathing",
            "INVISIBILITY" to "invisibility",
            "BLINDNESS" to "blindness",
            "NIGHT_VISION" to "nightVision",
            "HUNGER" to "hunger",
            "WEAKNESS" to "weakness",
            "POISON" to "poison",
            "WITHER" to "wither",
            "HEALTH_BOOST" to "healthBoost",
            "ABSORPTION" to "absorption",
            "SATURATION" to "saturation",
        )

        /** Verified 1.12.2 `net.minecraft.init.Enchantments.<CONST>` -> 1.8.9 `net.minecraft.enchantment.Enchantment.<field>`. */
        val ENCHANTMENT_CONSTANTS: Map<String, String> = mapOf(
            "PROTECTION" to "protection",
            "FIRE_PROTECTION" to "fireProtection",
            "FEATHER_FALLING" to "featherFalling",
            "BLAST_PROTECTION" to "blastProtection",
            "PROJECTILE_PROTECTION" to "projectileProtection",
            "RESPIRATION" to "respiration",
            "AQUA_AFFINITY" to "aquaAffinity",
            "THORNS" to "thorns",
            "DEPTH_STRIDER" to "depthStrider",
            "SHARPNESS" to "sharpness",
            "SMITE" to "smite",
            "BANE_OF_ARTHROPODS" to "baneOfArthropods",
            "KNOCKBACK" to "knockback",
            "FIRE_ASPECT" to "fireAspect",
            "LOOTING" to "looting",
            "EFFICIENCY" to "efficiency",
            "SILK_TOUCH" to "silkTouch",
            "UNBREAKING" to "unbreaking",
            "FORTUNE" to "fortune",
            "POWER" to "power",
            "PUNCH" to "punch",
            "FLAME" to "flame",
            "INFINITY" to "infinity",
            "LUCK_OF_THE_SEA" to "luckOfTheSea",
            "LURE" to "lure",
        )

        /** 1.9-1.12 vanilla types that do not exist in 1.8.9 and have no lossless backport equivalent. */
        val REMOVED_VANILLA_TYPES: Set<String> = setOf(
            "net.minecraft.item.ItemElytra",
            "net.minecraft.item.ItemShield",
            "net.minecraft.item.ItemLingeringPotion",
            "net.minecraft.item.ItemTippedArrow",
            "net.minecraft.item.ItemSpectralArrow",
            "net.minecraft.item.ItemChorusFruit",
            "net.minecraft.item.ItemEndCrystal",
            "net.minecraft.item.ItemShulkerBox",
            "net.minecraft.block.BlockShulkerBox",
            "net.minecraft.block.BlockObserver",
            "net.minecraft.block.BlockConcretePowder",
            "net.minecraft.block.BlockGlazedTerracotta",
            "net.minecraft.block.BlockStructure",
            "net.minecraft.block.BlockStructureVoid",
            "net.minecraft.block.BlockChorusFlower",
            "net.minecraft.block.BlockChorusPlant",
            "net.minecraft.block.BlockEndRod",
            "net.minecraft.block.BlockEndGateway",
            "net.minecraft.block.BlockMagma",
            "net.minecraft.block.BlockBone",
            "net.minecraft.block.BlockBeetroot",
            "net.minecraft.block.BlockFrostedIce",
            "net.minecraft.block.BlockGrassPath",
            "net.minecraft.entity.monster.EntityShulker",
            "net.minecraft.entity.monster.EntityEvoker",
            "net.minecraft.entity.monster.EntityVex",
            "net.minecraft.entity.monster.EntityVindicator",
            "net.minecraft.entity.monster.EntityIllusionIllager",
            "net.minecraft.entity.monster.EntityHusk",
            "net.minecraft.entity.monster.EntityStray",
            "net.minecraft.entity.monster.EntityPolarBear",
            "net.minecraft.entity.passive.EntityLlama",
            "net.minecraft.entity.passive.EntityParrot",
            "net.minecraft.entity.EntityAreaEffectCloud",
            "net.minecraft.entity.projectile.EntityShulkerBullet",
            "net.minecraft.entity.projectile.EntityDragonFireball",
            "net.minecraft.entity.projectile.EntityTippedArrow",
            "net.minecraft.entity.projectile.EntitySpectralArrow",
            "net.minecraft.entity.projectile.EntityLlamaSpit",
            "net.minecraft.entity.projectile.EntityEvokerFangs",
            "net.minecraft.potion.PotionUtils",
        )

        /** 1.9-1.12 packages absent from 1.8.9 that require explicit fail-closed refusal. */
        val REMOVED_VANILLA_PACKAGES: List<Pair<String, String>> = listOf(
            "net.minecraft.advancements." to "forge1122-189.refusal.advancements",
            "net.minecraft.world.storage.loot." to "forge1122-189.refusal.loot-tables",
            "net.minecraftforge.energy." to "forge1122-189.refusal.forge-energy",
            "net.minecraft.network.datasync." to "forge1122-189.refusal.removed-vanilla-api",
            "net.minecraftforge.client.settings." to "forge1122-189.refusal.removed-vanilla-api",
        )

        /** Verified 1.12.2 0-arg getters that were public fields in Forge 1.8.9 (verified against targetIndex at rewrite time). */
        val GETTER_TO_FIELD_RENAMES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraftforge.fml.client.event.ConfigChangedEvent" to "getModID") to "modID",
            ("net.minecraftforge.event.entity.EntityEvent" to "getEntity") to "entity",
            ("net.minecraftforge.event.entity.player.PlayerEvent" to "getEntityPlayer") to "entityPlayer",
            ("net.minecraftforge.event.world.WorldEvent" to "getWorld") to "world",
            ("net.minecraftforge.event.entity.player.PlayerInteractEvent" to "getWorld") to "world",
            ("net.minecraftforge.event.entity.player.PlayerInteractEvent" to "getPos") to "pos",
            ("net.minecraftforge.event.entity.player.PlayerInteractEvent" to "getFace") to "face",
            ("net.minecraftforge.event.entity.player.ItemTooltipEvent" to "getItemStack") to "itemStack",
            ("net.minecraftforge.event.entity.player.ItemTooltipEvent" to "getToolTip") to "toolTip",
            ("net.minecraftforge.event.entity.player.ItemTooltipEvent" to "isShowAdvancedItemTooltips") to "showAdvancedItemTooltips",
            ("net.minecraftforge.event.entity.player.ItemTooltipEvent" to "getEntityPlayer") to "entityPlayer",
            ("net.minecraftforge.common.config.Property" to "getComment") to "comment",
            ("net.minecraftforge.client.event.GuiOpenEvent" to "getGui") to "gui",
            ("net.minecraftforge.client.event.GuiScreenEvent" to "getGui") to "gui",
            ("net.minecraftforge.client.event.GuiScreenEvent\$ActionPerformedEvent" to "getButton") to "button",
            ("net.minecraftforge.client.event.GuiScreenEvent\$ActionPerformedEvent" to "getButtonList") to "buttonList",
            ("net.minecraftforge.client.event.GuiScreenEvent\$InitGuiEvent" to "getButtonList") to "buttonList",
            ("net.minecraftforge.event.entity.living.LivingEvent" to "getEntityLiving") to "entityLiving",
            ("net.minecraftforge.event.entity.living.LivingDeathEvent" to "getSource") to "source",
            ("net.minecraftforge.event.entity.living.LivingHurtEvent" to "getSource") to "source",
            ("net.minecraftforge.event.entity.living.LivingHurtEvent" to "getAmount") to "ammount",
            ("net.minecraftforge.event.entity.living.LivingDropsEvent" to "getSource") to "source",
            ("net.minecraftforge.event.entity.living.LivingDropsEvent" to "getDrops") to "drops",
            ("net.minecraftforge.event.entity.living.LivingDropsEvent" to "getLootingLevel") to "lootingLevel",
            ("net.minecraftforge.event.entity.living.LivingDropsEvent" to "isRecentlyHit") to "recentlyHit",
            ("net.minecraftforge.event.entity.living.LivingSetAttackTargetEvent" to "getTarget") to "target",
            ("net.minecraftforge.event.ServerChatEvent" to "getMessage") to "message",
            ("net.minecraftforge.event.ServerChatEvent" to "getUsername") to "username",
            ("net.minecraftforge.event.ServerChatEvent" to "getPlayer") to "player",
            ("net.minecraftforge.client.event.ClientChatReceivedEvent" to "getMessage") to "message",
            ("net.minecraftforge.client.event.ClientChatReceivedEvent" to "getType") to "type",
            ("net.minecraftforge.event.entity.EntityJoinWorldEvent" to "getWorld") to "world",
            ("net.minecraftforge.event.world.BlockEvent" to "getWorld") to "world",
            ("net.minecraftforge.event.world.BlockEvent" to "getPos") to "pos",
            ("net.minecraftforge.event.world.BlockEvent" to "getState") to "state",
            ("net.minecraftforge.client.event.RenderGameOverlayEvent" to "getPartialTicks") to "partialTicks",
            ("net.minecraftforge.client.event.RenderGameOverlayEvent" to "getResolution") to "resolution",
            ("net.minecraftforge.client.event.RenderGameOverlayEvent" to "getType") to "type",
            ("net.minecraftforge.event.entity.player.EntityItemPickupEvent" to "getItem") to "item",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "getLeft") to "left",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "getRight") to "right",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "getName") to "name",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "getOutput") to "output",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "getCost") to "cost",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "getMaterialCost") to "materialCost",
            ("net.minecraftforge.client.event.EntityViewRenderEvent" to "getRenderer") to "renderer",
            ("net.minecraftforge.client.event.EntityViewRenderEvent" to "getEntity") to "entity",
            ("net.minecraftforge.client.event.EntityViewRenderEvent" to "getRenderPartialTicks") to "renderPartialTicks",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$CameraSetup" to "getYaw") to "yaw",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$CameraSetup" to "getPitch") to "pitch",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$CameraSetup" to "getRoll") to "roll",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$FogDensity" to "getDensity") to "density",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$FogColors" to "getRed") to "red",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$FogColors" to "getGreen") to "green",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$FogColors" to "getBlue") to "blue",
            ("net.minecraftforge.event.entity.player.PlayerEvent\$NameFormat" to "getUsername") to "username",
            ("net.minecraftforge.event.entity.player.PlayerEvent\$NameFormat" to "getDisplayname") to "displayname",
            ("net.minecraftforge.event.entity.player.PlayerEvent\$BreakSpeed" to "getState") to "state",
            ("net.minecraftforge.event.entity.player.PlayerEvent\$BreakSpeed" to "getOriginalSpeed") to "originalSpeed",
            ("net.minecraftforge.event.entity.player.PlayerEvent\$BreakSpeed" to "getNewSpeed") to "newSpeed",
            ("net.minecraftforge.event.entity.player.PlayerEvent\$BreakSpeed" to "getPos") to "pos",
            ("net.minecraftforge.event.world.BlockEvent\$HarvestDropsEvent" to "getFortuneLevel") to "fortuneLevel",
            ("net.minecraftforge.event.world.BlockEvent\$HarvestDropsEvent" to "getDrops") to "drops",
            ("net.minecraftforge.event.world.BlockEvent\$HarvestDropsEvent" to "isSilkTouching") to "isSilkTouching",
            ("net.minecraftforge.event.world.BlockEvent\$HarvestDropsEvent" to "getDropChance") to "dropChance",
            ("net.minecraftforge.event.world.BlockEvent\$HarvestDropsEvent" to "getHarvester") to "harvester",
            ("net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent" to "getMouseX") to "mouseX",
            ("net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent" to "getMouseY") to "mouseY",
            ("net.minecraftforge.client.event.GuiScreenEvent\$DrawScreenEvent" to "getRenderPartialTicks") to "renderPartialTicks",
            ("net.minecraft.world.biome.Biome" to "getBiomeName") to "biomeName",
            ("net.minecraftforge.event.entity.EntityTravelToDimensionEvent" to "getDimension") to "dimension",
            ("net.minecraftforge.event.entity.player.FillBucketEvent" to "getEmptyBucket") to "current",
            ("net.minecraftforge.event.entity.player.FillBucketEvent" to "getWorld") to "world",
            ("net.minecraftforge.event.entity.player.FillBucketEvent" to "getTarget") to "target",
            ("net.minecraftforge.event.entity.player.FillBucketEvent" to "getFilledBucket") to "result",
            ("net.minecraftforge.client.event.MouseEvent" to "getX") to "x",
            ("net.minecraftforge.client.event.MouseEvent" to "getY") to "y",
            ("net.minecraftforge.client.event.MouseEvent" to "getDx") to "dx",
            ("net.minecraftforge.client.event.MouseEvent" to "getDy") to "dy",
            ("net.minecraftforge.client.event.MouseEvent" to "getDwheel") to "dwheel",
            ("net.minecraftforge.client.event.MouseEvent" to "getButton") to "button",
            ("net.minecraftforge.client.event.MouseEvent" to "isButtonstate") to "buttonstate",
            ("net.minecraftforge.client.event.MouseEvent" to "getNanoseconds") to "nanoseconds",
            ("net.minecraftforge.fml.common.network.FMLNetworkEvent" to "getHandler") to "handler",
            ("net.minecraftforge.fml.common.network.FMLNetworkEvent" to "getManager") to "manager",
            ("net.minecraftforge.event.world.ExplosionEvent" to "getWorld") to "world",
            ("net.minecraftforge.event.world.ExplosionEvent" to "getExplosion") to "explosion",
            ("net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent" to "isDirectory") to "isDirectory",
            ("net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent" to "getFingerprints") to "fingerprints",
            ("net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent" to "getSource") to "source",
            ("net.minecraftforge.fml.common.event.FMLFingerprintViolationEvent" to "getExpectedFingerprint") to "expectedFingerprint",
            ("net.minecraftforge.event.entity.living.LivingAttackEvent" to "getSource") to "source",
            ("net.minecraftforge.event.entity.living.LivingAttackEvent" to "getAmount") to "ammount",
            ("net.minecraftforge.client.event.RenderLivingEvent" to "getEntity") to "entity",
            ("net.minecraftforge.client.event.RenderLivingEvent" to "getRenderer") to "renderer",
            ("net.minecraftforge.client.event.RenderLivingEvent" to "getX") to "x",
            ("net.minecraftforge.client.event.RenderLivingEvent" to "getY") to "y",
            ("net.minecraftforge.client.event.RenderLivingEvent" to "getZ") to "z",
        )

        /** Verified 1.12.2 1-arg setters that were public fields in Forge 1.8.9 (rewritten only in ExpressionStmt, verified against targetIndex). */
        val SETTER_TO_FIELD_RENAMES: Map<Pair<String, String>, String> = mapOf(
            ("net.minecraftforge.common.config.Property" to "setComment") to "comment",
            ("net.minecraftforge.client.event.GuiOpenEvent" to "setGui") to "gui",
            ("net.minecraftforge.client.event.GuiScreenEvent\$ActionPerformedEvent" to "setButton") to "button",
            ("net.minecraftforge.client.event.GuiScreenEvent\$InitGuiEvent" to "setButtonList") to "buttonList",
            ("net.minecraftforge.event.entity.living.LivingHurtEvent" to "setAmount") to "ammount",
            ("net.minecraftforge.client.event.ClientChatReceivedEvent" to "setMessage") to "message",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "setOutput") to "output",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "setCost") to "cost",
            ("net.minecraftforge.event.AnvilUpdateEvent" to "setMaterialCost") to "materialCost",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$CameraSetup" to "setYaw") to "yaw",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$CameraSetup" to "setPitch") to "pitch",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$CameraSetup" to "setRoll") to "roll",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$FogDensity" to "setDensity") to "density",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$FogColors" to "setRed") to "red",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$FogColors" to "setGreen") to "green",
            ("net.minecraftforge.client.event.EntityViewRenderEvent\$FogColors" to "setBlue") to "blue",
            ("net.minecraftforge.event.entity.player.PlayerEvent\$NameFormat" to "setDisplayname") to "displayname",
            ("net.minecraftforge.event.entity.player.PlayerEvent\$BreakSpeed" to "setNewSpeed") to "newSpeed",
            ("net.minecraftforge.event.world.BlockEvent\$HarvestDropsEvent" to "setDropChance") to "dropChance",
            ("net.minecraftforge.event.entity.player.FillBucketEvent" to "setFilledBucket") to "result",
        )

        /** Verified 1.12.2 -> 1.8.9 exact-descriptor method renames (Forge-added or cross-SRG renames). */
        val EXTRA_METHOD_RENAMES: List<MethodRenameEntry> = listOf(
            MethodRenameEntry(
                "net.minecraft.world.WorldProvider", "getDimension", 0, "getDimensionId",
                "()I", "()I",
            ),
            MethodRenameEntry(
                "net.minecraft.world.WorldProvider", "getBiomeForCoords", 1, "getBiomeGenForCoords",
                "(Lnet/minecraft/util/math/BlockPos;)Lnet/minecraft/world/biome/Biome;",
                "(Lnet/minecraft/util/BlockPos;)Lnet/minecraft/world/biome/BiomeGenBase;",
            ),
            MethodRenameEntry(
                "net.minecraft.server.MinecraftServer", "getPlayerList", 0, "getConfigurationManager",
                "()Lnet/minecraft/server/management/PlayerList;",
                "()Lnet/minecraft/server/management/ServerConfigurationManager;",
            ),
            MethodRenameEntry(
                "net.minecraft.client.gui.GuiOptionsRowList", "createButton", 4, "func_148182_a",
                "(Lnet/minecraft/client/Minecraft;IILnet/minecraft/client/settings/GameSettings\$Options;)Lnet/minecraft/client/gui/GuiButton;",
                "(Lnet/minecraft/client/Minecraft;IILnet/minecraft/client/settings/GameSettings\$Options;)Lnet/minecraft/client/gui/GuiButton;",
            ),
            MethodRenameEntry(
                "net.minecraft.command.CommandBase", "notifyCommandListener", 4, "notifyOperators",
                "(Lnet/minecraft/command/ICommandSender;Lnet/minecraft/command/ICommand;Ljava/lang/String;[Ljava/lang/Object;)V",
                "(Lnet/minecraft/command/ICommandSender;Lnet/minecraft/command/ICommand;Ljava/lang/String;[Ljava/lang/Object;)V",
            ),
            MethodRenameEntry(
                "net.minecraft.command.CommandBase", "notifyCommandListener", 5, "notifyOperators",
                "(Lnet/minecraft/command/ICommandSender;Lnet/minecraft/command/ICommand;ILjava/lang/String;[Ljava/lang/Object;)V",
                "(Lnet/minecraft/command/ICommandSender;Lnet/minecraft/command/ICommand;ILjava/lang/String;[Ljava/lang/Object;)V",
            ),
            MethodRenameEntry(
                "net.minecraft.entity.player.EntityPlayer", "dropItem", 1, "dropOneItem",
                "(Z)Lnet/minecraft/entity/item/EntityItem;",
                "(Z)Lnet/minecraft/entity/item/EntityItem;",
            ),
            MethodRenameEntry(
                "net.minecraft.entity.player.EntityPlayer", "dropItem", 2, "dropPlayerItemWithRandomChoice",
                "(Lnet/minecraft/item/ItemStack;Z)Lnet/minecraft/entity/item/EntityItem;",
                "(Lnet/minecraft/item/ItemStack;Z)Lnet/minecraft/entity/item/EntityItem;",
            ),
            MethodRenameEntry(
                "net.minecraft.client.particle.Particle", "setExpired", 0, "setDead",
                "()V", "()V",
            ),
            MethodRenameEntry(
                "net.minecraft.client.particle.Particle", "isAlive", 0, "isEntityAlive",
                "()Z", "()Z",
            ),
        )

        /** Absent 1.9-1.12 types mapped to their exact refusal rule IDs (checked across imports, FQNs, and wildcards). */
        val ABSENT_API_TYPES: Map<String, String> = mapOf(
            "net.minecraft.util.SoundEvent" to "forge1122-189.refusal.sound-events",
            "net.minecraft.util.SoundCategory" to "forge1122-189.refusal.sound-events",
            "net.minecraft.init.SoundEvents" to "forge1122-189.refusal.sound-events",
            "net.minecraftforge.common.config.Config" to "forge1122-189.refusal.config-annotation",
            "net.minecraftforge.common.config.ConfigManager" to "forge1122-189.refusal.config-annotation",
            "net.minecraftforge.event.RegistryEvent" to "forge1122-189.refusal.registry-event",
            "net.minecraftforge.client.event.ModelRegistryEvent" to "forge1122-189.refusal.registry-event",
            "net.minecraftforge.fml.common.Mod.EventBusSubscriber" to "forge1122-189.refusal.registry-event",
            "net.minecraftforge.fml.common.registry.ForgeRegistries" to "forge1122-189.refusal.registry-event",
            "net.minecraftforge.fluids.capability.CapabilityFluidHandler" to "forge1122-189.refusal.fluid-capability",
            "net.minecraftforge.fluids.capability.IFluidHandler" to "forge1122-189.refusal.fluid-capability",
            "net.minecraft.util.NonNullList" to "forge1122-189.refusal.non-null-list",
            "net.minecraft.util.ActionResult" to "forge1122-189.refusal.action-result",
            "net.minecraft.util.EnumActionResult" to "forge1122-189.refusal.action-result",
            "net.minecraft.inventory.EntityEquipmentSlot" to "forge1122-189.refusal.offhand",
        ) + REMOVED_VANILLA_TYPES.associateWith { "forge1122-189.refusal.removed-vanilla-api" }

        private fun load(): Forge1122BackportMappings {
            val loader = Forge1122BackportMappings::class.java.classLoader
            val classRenames = linkedMapOf<String, String>()
            val seenTargets = hashSetOf<String>()
            val classStream = loader.getResourceAsStream(CLASS_RENAMES_RESOURCE)
                ?: error("Missing required resource: $CLASS_RENAMES_RESOURCE")
            BufferedReader(InputStreamReader(classStream, UTF_8)).useLines { lines ->
                for ((idx, raw) in lines.withIndex()) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split('\t')
                    require(parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                        "Invalid class-renames.tsv row at line ${idx + 1}: $raw"
                    }
                    val (src, tgt) = parts
                    require(!ANONYMOUS_CLASS_RE.containsMatchIn(src) && !ANONYMOUS_CLASS_RE.containsMatchIn(tgt)) {
                        "Anonymous class forbidden in class-renames.tsv:${idx + 1}: $raw"
                    }
                    require(src !in classRenames) {
                        "Non-injective duplicate source in class-renames.tsv: $src"
                    }
                    require(seenTargets.add(tgt)) {
                        "Non-injective duplicate target in class-renames.tsv: $tgt"
                    }
                    classRenames[src] = tgt
                }
            }

            val fieldRenames = linkedMapOf<Pair<String, String>, FieldRenameEntry>()
            val fieldStream = loader.getResourceAsStream(FIELD_RENAMES_RESOURCE)
                ?: error("Missing required resource: $FIELD_RENAMES_RESOURCE")
            BufferedReader(InputStreamReader(GZIPInputStream(fieldStream), UTF_8)).useLines { lines ->
                for ((idx, raw) in lines.withIndex()) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split('\t')
                    require(parts.size == 4) { "Invalid field row in field-renames.tsv.gz:${idx + 1}: $raw" }
                    val (owner, fromName, toName, desc) = parts
                    require(!ANONYMOUS_CLASS_RE.containsMatchIn(owner)) {
                        "Anonymous class forbidden in field-renames.tsv.gz:${idx + 1}: $owner"
                    }
                    require(FIELD_DESC_RE.matches(desc)) {
                        "Invalid JVM field descriptor in field-renames.tsv.gz:${idx + 1}: $desc"
                    }
                    val key = owner to fromName
                    require(key !in fieldRenames) { "Duplicate field rename $key in field-renames.tsv.gz" }
                    fieldRenames[key] = FieldRenameEntry(owner, fromName, toName, desc)
                }
            }

            val methodRenames = linkedMapOf<Triple<String, String, Int>, MutableList<MethodRenameEntry>>()
            val methodStream = loader.getResourceAsStream(METHOD_RENAMES_RESOURCE)
                ?: error("Missing required resource: $METHOD_RENAMES_RESOURCE")
            BufferedReader(InputStreamReader(GZIPInputStream(methodStream), UTF_8)).useLines { lines ->
                for ((idx, raw) in lines.withIndex()) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split('\t')
                    require(parts.size == 6) { "Invalid method row in method-renames.tsv.gz:${idx + 1}: $raw" }
                    val owner = parts[0]
                    val fromName = parts[1]
                    val arityStr = parts[2]
                    val toName = parts[3]
                    val desc1122 = parts[4]
                    val desc189 = parts[5]
                    require(!ANONYMOUS_CLASS_RE.containsMatchIn(owner)) {
                        "Anonymous class forbidden in method-renames.tsv.gz:${idx + 1}: $owner"
                    }
                    require(FULL_METHOD_DESC_RE.matches(desc1122) && FULL_METHOD_DESC_RE.matches(desc189)) {
                        "Method descriptor must include full parameter + return types in method-renames.tsv.gz:${idx + 1}: $desc1122 -> $desc189"
                    }
                    val arity = arityStr.toInt()
                    require(arity == Forge1122BackportSdkIndex.descriptorArity(desc1122)) {
                        "Arity mismatch in method-renames.tsv.gz:${idx + 1}: $arity vs $desc1122"
                    }
                    val entry = MethodRenameEntry(owner, fromName, arity, toName, desc1122, desc189)
                    methodRenames.getOrPut(Triple(owner, fromName, arity)) { mutableListOf() }.add(entry)
                }
            }
            for (extra in EXTRA_METHOD_RENAMES) {
                require(FULL_METHOD_DESC_RE.matches(extra.descriptor1122) && FULL_METHOD_DESC_RE.matches(extra.descriptor189)) {
                    "Invalid descriptor in EXTRA_METHOD_RENAMES: $extra"
                }
                require(extra.arity == Forge1122BackportSdkIndex.descriptorArity(extra.descriptor1122)) {
                    "Arity mismatch in EXTRA_METHOD_RENAMES: $extra"
                }
                val list = methodRenames.getOrPut(Triple(extra.owner1122, extra.fromName, extra.arity)) { mutableListOf() }
                if (list.none { it.descriptor1122 == extra.descriptor1122 && it.toName == extra.toName }) {
                    list.add(extra)
                }
            }
            val srgToMcpFields = hashMapOf<String, String>()
            val srgToMcpMethods = hashMapOf<String, String>()
            val srgStream = loader.getResourceAsStream(SRG_TO_MCP_189_RESOURCE)
                ?: error("Missing required resource: $SRG_TO_MCP_189_RESOURCE")
            BufferedReader(InputStreamReader(GZIPInputStream(srgStream), UTF_8)).useLines { lines ->
                for ((idx, raw) in lines.withIndex()) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#") || (idx == 0 && line.startsWith("kind\t"))) continue
                    val parts = line.split('\t')
                    require(parts.size == 3) { "Invalid row in srg-to-mcp-189.tsv.gz:${idx + 1}: $raw" }
                    val (kind, srgName, mcpName) = parts
                    require(srgName.isNotEmpty() && mcpName.isNotEmpty() && srgName != mcpName) {
                        "Invalid SRG/MCP entry in srg-to-mcp-189.tsv.gz:${idx + 1}: $raw"
                    }
                    when (kind) {
                        "F" -> {
                            require(srgName !in srgToMcpFields) { "Duplicate SRG field $srgName in srg-to-mcp-189.tsv.gz" }
                            srgToMcpFields[srgName] = mcpName
                        }
                        "M" -> {
                            require(srgName !in srgToMcpMethods) { "Duplicate SRG method $srgName in srg-to-mcp-189.tsv.gz" }
                            srgToMcpMethods[srgName] = mcpName
                        }
                        else -> error("Invalid kind '$kind' in srg-to-mcp-189.tsv.gz:${idx + 1}")
                    }
                }
            }
            return Forge1122BackportMappings(classRenames, fieldRenames, methodRenames, srgToMcpFields, srgToMcpMethods)
        }
    }
}

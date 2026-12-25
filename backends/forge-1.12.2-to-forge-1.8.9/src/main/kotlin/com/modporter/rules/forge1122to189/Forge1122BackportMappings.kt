package com.modporter.rules.forge1122to189

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets.UTF_8

/**
 * Declarative, SDK-verified mapping tables for Forge 1.12.2 -> Forge 1.8.9.
 * Loads strictly injective class renames and descriptor-qualified member renames
 * from bundled resources. Zero hardcoded mod names or unverified fallbacks.
 */
internal class Forge1122BackportMappings private constructor(
    val classRenames: Map<String, String>,
    val fieldRenames: Map<Pair<String, String>, String>,
    val methodRenames: Map<Triple<String, String, Int>, List<MethodRenameEntry>>,
) {
    data class MethodRenameEntry(
        val owner1122: String,
        val fromName: String,
        val descriptor1122: String,
        val toName: String,
        val arity: Int,
    )

    val classRenamesBySourceFqn: Map<String, String> =
        classRenames.entries.associate { (k, v) -> k.replace('$', '.') to v }

    fun targetClassFor(source1122BinaryOrSource: String): String? =
        classRenames[source1122BinaryOrSource] ?: classRenamesBySourceFqn[source1122BinaryOrSource]

    companion object {
        private const val CLASS_RENAMES_RESOURCE = "routes/forge1122to189/class-renames.tsv"
        private const val MEMBER_RENAMES_RESOURCE = "routes/forge1122to189/member-renames.tsv"

        val INSTANCE: Forge1122BackportMappings by lazy { load() }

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
        )

        /** 1.9-1.12 packages absent from 1.8.9 that require explicit fail-closed refusal. */
        val REMOVED_VANILLA_PACKAGES: List<Pair<String, String>> = listOf(
            "net.minecraft.advancements." to "forge1122-189.refusal.advancements",
            "net.minecraft.world.storage.loot." to "forge1122-189.refusal.loot-tables",
            "net.minecraftforge.energy." to "forge1122-189.refusal.forge-energy",
        )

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
                    require(src !in classRenames) {
                        "Non-injective duplicate source in class-renames.tsv: $src"
                    }
                    require(seenTargets.add(tgt)) {
                        "Non-injective duplicate target in class-renames.tsv: $tgt"
                    }
                    classRenames[src] = tgt
                }
            }

            val fieldRenames = linkedMapOf<Pair<String, String>, String>()
            val methodRenames = linkedMapOf<Triple<String, String, Int>, MutableList<MethodRenameEntry>>()
            val memberStream = loader.getResourceAsStream(MEMBER_RENAMES_RESOURCE)
                ?: error("Missing required resource: $MEMBER_RENAMES_RESOURCE")
            BufferedReader(InputStreamReader(memberStream, UTF_8)).useLines { lines ->
                for ((idx, raw) in lines.withIndex()) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split('\t')
                    when (parts[0]) {
                        "F" -> {
                            require(parts.size == 4) { "Invalid field row in member-renames.tsv:${idx + 1}" }
                            val key = parts[1] to parts[2]
                            require(key !in fieldRenames) { "Duplicate field rename $key in member-renames.tsv" }
                            fieldRenames[key] = parts[3]
                        }
                        "M" -> {
                            require(parts.size == 5) { "Invalid method row in member-renames.tsv:${idx + 1}" }
                            val owner = parts[1]
                            val from = parts[2]
                            val desc = parts[3]
                            val to = parts[4]
                            val arity = Forge1122BackportSdkIndex.descriptorArity(desc)
                            val entry = MethodRenameEntry(owner, from, desc, to, arity)
                            methodRenames.getOrPut(Triple(owner, from, arity)) { mutableListOf() }.add(entry)
                        }
                        else -> error("Unknown kind '${parts[0]}' in member-renames.tsv:${idx + 1}")
                    }
                }
            }
            return Forge1122BackportMappings(classRenames, fieldRenames, methodRenames)
        }
    }
}

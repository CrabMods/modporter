package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Migrates 1.12.2 resource packs & data structures (`assets/` -> `data/`, `.lang` -> `.json`,
 * `forge_marker: 1` blockstates, 1.16.5 `block/` & `item/` model/texture paths, recipes,
 * ore_dict -> item tags, and default block loot tables).
 */
internal class Forge1122To1165ResourcesAndDatapackPass(
    private val sdkContext: Forge1122SdkContext? = null,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 to 1.16.5 resources and datapack"
    override val order = 40
    override val migratesBuildRoot = false
    override val registeredRuleIds = setOf(
        RULE_LOWERCASE,
        RULE_LANG,
        RULE_BLOCKSTATE,
        RULE_MODEL,
        RULE_RECIPE,
        RULE_LOOT_TABLE,
    )

    companion object {
        const val RULE_LOWERCASE = "forge1122-1165.resource-lowercase"
        const val RULE_LANG = "forge1122-1165.lang-json"
        const val RULE_BLOCKSTATE = "forge1122-1165.blockstate"
        private val RESOURCE_LOCATION_ASSET_DIRS = setOf(
            "blockstates", "font", "lang", "models", "particles", "shaders", "sounds",
            "structures", "texts", "textures", "animations", "geo",
            "recipes", "advancements", "loot_tables", "tags", "worldgen",
        )

        const val RULE_MODEL = "forge1122-1165.model-paths"
        const val RULE_RECIPE = "forge1122-1165.datapack-recipes"
        const val RULE_LOOT_TABLE = "forge1122-1165.datapack-loot-tables"

        private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true; isLenient = true }

        private val vanillaBlockModelRenames = mapOf(
            "trapdoor_bottom" to "minecraft:block/template_trapdoor_bottom",
            "trapdoor_top" to "minecraft:block/template_trapdoor_top",
            "trapdoor_open" to "minecraft:block/template_trapdoor_open",
        )

        private val knownVanillaModels = setOf(
            "cube", "cube_all", "cube_column", "cube_bottom_top", "cube_top",
            "cube_mirrored", "cube_mirrored_all", "cube_directional", "cube_column_horizontal",
            "orientable", "cross", "tinted_cross", "carpet", "thin_block",
            "template_trapdoor_bottom", "template_trapdoor_top", "template_trapdoor_open",
            "generated", "handheld", "item/generated", "item/handheld",
            "builtin/generated", "builtin/entity",
        )

        private val variantSpecKeys = setOf(
            "model", "textures", "x", "y", "z", "uvlock", "weight",
            "transform", "custom", "submodel", "smooth_lighting", "gui3d",
        )

        private val DYE_COLOR_PEERS = setOf(
            "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink",
            "gray", "cyan", "purple", "blue", "brown", "green", "red", "black",
        )

        private fun isLegacySilverDyeValueSet(values: Set<String>): Boolean =
            "silver" in values && "light_gray" !in values && values.count { it in DYE_COLOR_PEERS } >= 2

        private val vanillaTextureRenames = mapOf(
            "minecraft:blocks/log_oak" to "minecraft:block/oak_log",
            "minecraft:blocks/log_oak_top" to "minecraft:block/oak_log_top",
            "minecraft:blocks/cobblestone" to "minecraft:block/cobblestone",
            "minecraft:blocks/stone" to "minecraft:block/stone",
            "minecraft:blocks/dirt" to "minecraft:block/dirt",
            "minecraft:blocks/grass_top" to "minecraft:block/grass_block_top",
            "minecraft:blocks/grass_side" to "minecraft:block/grass_block_side",
            "minecraft:blocks/furnace_front_off" to "minecraft:block/furnace_front",
            "minecraft:blocks/furnace_top" to "minecraft:block/furnace_top",
            "minecraft:blocks/furnace_side" to "minecraft:block/furnace_side",
            "minecraft:blocks/fire_layer_0" to "minecraft:block/fire_0",
            "minecraft:blocks/fire_layer_1" to "minecraft:block/fire_1",
            "minecraft:blocks/end_bricks" to "minecraft:block/end_stone_bricks",
            "minecraft:items/fish_cod_raw" to "minecraft:item/cod",
            "minecraft:items/paper" to "minecraft:item/paper",
            "minecraft:items/slimeball" to "minecraft:item/slime_ball",
            "minecraft:items/brewing_stand" to "minecraft:item/brewing_stand",
            "minecraft:blocks/gold_block" to "minecraft:block/gold_block",
            "minecraft:blocks/iron_block" to "minecraft:block/iron_block",
        ) + (DYE_COLOR_PEERS + "silver").associate { dye ->
            val target = if (dye == "silver") "light_gray" else dye
            "minecraft:blocks/wool_colored_$dye" to "minecraft:block/${target}_wool"
        } + listOf("oak", "acacia", "birch", "jungle", "spruce", "big_oak").associate { kind ->
            val tree = if (kind == "big_oak") "dark_oak" else kind
            "minecraft:blocks/planks_$kind" to "minecraft:block/${tree}_planks"
        }

        val oreDictToTag = mapOf(
            "ingotIron" to "forge:ingots/iron",
            "ingotGold" to "forge:ingots/gold",
            "ingotCopper" to "forge:ingots/copper",
            "ingotTin" to "forge:ingots/tin",
            "gemDiamond" to "forge:gems/diamond",
            "gemEmerald" to "forge:gems/emerald",
            "dustRedstone" to "forge:dusts/redstone",
            "dustGlowstone" to "forge:dusts/glowstone",
            "plankWood" to "minecraft:planks",
            "logWood" to "minecraft:logs",
            "stickWood" to "forge:rods/wooden",
            "cobblestone" to "forge:cobblestone",
            "stone" to "forge:stone",
            "sand" to "minecraft:sand",
            "chestWood" to "forge:chests/wooden",
            "paneGlass" to "forge:glass_panes",
            "blockGlass" to "forge:glass",
        )

        internal fun camelToSnake(s: String): String {
            val out = StringBuilder(s.length + 4)
            for (i in s.indices) {
                val c = s[i]
                if (c.isUpperCase()) {
                    if (i > 0 && s[i - 1] != '_') out.append('_')
                    out.append(c.lowercaseChar())
                } else {
                    out.append(c)
                }
            }
            return out.toString()
        }

        internal fun resolveOreDictTag(ore: String): String {
            oreDictToTag[ore]?.let { return it }
            return when {
                ore.startsWith("dye") && ore.length > 3 -> "forge:dyes/${camelToSnake(ore.removePrefix("dye"))}"
                ore.startsWith("ingot") && ore.length > 5 -> "forge:ingots/${camelToSnake(ore.removePrefix("ingot"))}"
                ore.startsWith("nugget") && ore.length > 6 -> "forge:nuggets/${camelToSnake(ore.removePrefix("nugget"))}"
                ore.startsWith("gem") && ore.length > 3 -> "forge:gems/${camelToSnake(ore.removePrefix("gem"))}"
                ore.startsWith("dust") && ore.length > 4 -> "forge:dusts/${camelToSnake(ore.removePrefix("dust"))}"
                ore.startsWith("ore") && ore.length > 3 -> "forge:ores/${camelToSnake(ore.removePrefix("ore"))}"
                ore.startsWith("blockGlass") -> "forge:glass"
                ore.startsWith("paneGlass") -> "forge:glass_panes"
                ore.startsWith("blockWool") || ore == "wool" -> "minecraft:wool"
                ore.startsWith("block") && ore.length > 5 -> "forge:storage_blocks/${camelToSnake(ore.removePrefix("block"))}"
                ore == "rodBlaze" -> "forge:rods/blaze"
                ore == "rodWooden" -> "forge:rods/wooden"
                ore == "slimeball" -> "forge:slimeballs"
                ore == "enderpearl" -> "forge:ender_pearls"
                ore == "leather" -> "forge:leather"
                ore == "feather" -> "forge:feathers"
                ore == "string" -> "forge:string"
                ore == "gunpowder" -> "forge:gunpowder"
                ore == "bone" -> "forge:bones"
                ore == "egg" -> "forge:eggs"
                ore == "obsidian" -> "forge:obsidian"
                ore == "netherrack" -> "forge:netherrack"
                ore == "workbench" || ore == "craftingTableWood" -> "forge:workbenches"
                else -> "forge:${camelToSnake(ore)}"
            }
        }

        internal fun flattenLegacyVanillaItemId(rawId: String, data: Int? = null): String {
            val norm = if (':' in rawId) rawId.lowercase() else "minecraft:${rawId.lowercase()}"
            val direct = mapOf(
                "minecraft:wooden_button" to "minecraft:oak_button",
                "minecraft:fence" to "minecraft:oak_fence",
                "minecraft:trapdoor" to "minecraft:oak_trapdoor",
                "minecraft:wooden_pressure_plate" to "minecraft:oak_pressure_plate",
                "minecraft:fence_gate" to "minecraft:oak_fence_gate",
                "minecraft:deadbush" to "minecraft:dead_bush",
                "minecraft:slime" to "minecraft:slime_block",
                "minecraft:reeds" to "minecraft:sugar_cane",
                "minecraft:web" to "minecraft:cobweb",
                "minecraft:waterlily" to "minecraft:lily_pad",
                "minecraft:tallgrass" to "minecraft:grass",
                "minecraft:yellow_flower" to "minecraft:dandelion",
                "minecraft:red_flower" to "minecraft:poppy",
                "minecraft:melon" to "minecraft:melon_slice",
                "minecraft:melon_block" to "minecraft:melon",
                "minecraft:speckled_melon" to "minecraft:glistering_melon_slice",
                "minecraft:noteblock" to "minecraft:note_block",
                "minecraft:brick_block" to "minecraft:bricks",
                "minecraft:nether_brick" to "minecraft:nether_bricks",
                "minecraft:red_nether_brick" to "minecraft:red_nether_bricks",
                "minecraft:magma" to "minecraft:magma_block",
                "minecraft:mob_spawner" to "minecraft:spawner",
                "minecraft:quartz_ore" to "minecraft:nether_quartz_ore",
                "minecraft:lit_pumpkin" to "minecraft:jack_o_lantern",
                "minecraft:hardened_clay" to "minecraft:terracotta",
                "minecraft:golden_rail" to "minecraft:powered_rail",
                "minecraft:snow_layer" to "minecraft:snow",
                "minecraft:snow" to "minecraft:snow_block",
            )
            direct[norm]?.let { return it }

            val idx = (data ?: 0).coerceAtLeast(0)
            val dye16 = listOf(
                "ink_sac", "red_dye", "green_dye", "cocoa_beans",
                "lapis_lazuli", "purple_dye", "cyan_dye", "light_gray_dye",
                "gray_dye", "pink_dye", "lime_dye", "yellow_dye",
                "light_blue_dye", "magenta_dye", "orange_dye", "bone_meal",
            )
            val colors16 = listOf(
                "white", "orange", "magenta", "light_blue",
                "yellow", "lime", "pink", "gray",
                "light_gray", "cyan", "purple", "blue",
                "brown", "green", "red", "black",
            )
            val bannerColors16 = listOf(
                "black", "red", "green", "brown",
                "blue", "purple", "cyan", "light_gray",
                "gray", "pink", "lime", "yellow",
                "light_blue", "magenta", "orange", "white",
            )
            val wood4 = listOf("oak", "spruce", "birch", "jungle")
            val wood2 = listOf("acacia", "dark_oak")
            return when (norm) {
                "minecraft:banner" -> if (data == null) {
                    "minecraft:white_banner"
                } else {
                    "minecraft:${bannerColors16.getOrElse(data.coerceAtLeast(0)) { "white" }}_banner"
                }
                "minecraft:dye" -> "minecraft:${dye16.getOrElse(idx) { "ink_sac" }}"
                "minecraft:fish" -> "minecraft:${listOf("cod", "salmon", "tropical_fish", "pufferfish").getOrElse(idx) { "cod" }}"
                "minecraft:cooked_fish" -> "minecraft:${listOf("cooked_cod", "cooked_salmon").getOrElse(idx) { "cooked_cod" }}"
                "minecraft:coal" -> if (idx == 1) "minecraft:charcoal" else "minecraft:coal"
                "minecraft:golden_apple" -> if (idx == 1) "minecraft:enchanted_golden_apple" else "minecraft:golden_apple"
                "minecraft:skull" -> "minecraft:${listOf("skeleton_skull", "wither_skeleton_skull", "zombie_head", "player_head", "creeper_head", "dragon_head").getOrElse(idx) { "skeleton_skull" }}"
                "minecraft:wool", "minecraft:stained_glass", "minecraft:stained_glass_pane",
                "minecraft:concrete", "minecraft:concrete_powder", "minecraft:carpet", "minecraft:bed" -> {
                    val color = colors16.getOrElse(idx) { "white" }
                    val suffix = norm.removePrefix("minecraft:")
                    "minecraft:${color}_$suffix"
                }
                "minecraft:stained_hardened_clay" -> "minecraft:${colors16.getOrElse(idx) { "white" }}_terracotta"
                "minecraft:planks", "minecraft:sapling", "minecraft:log", "minecraft:leaves" ->
                    "minecraft:${wood4.getOrElse(idx) { "oak" }}_${norm.removePrefix("minecraft:")}"
                "minecraft:log2" -> "minecraft:${wood2.getOrElse(idx) { "acacia" }}_log"
                "minecraft:leaves2" -> "minecraft:${wood2.getOrElse(idx) { "acacia" }}_leaves"
                "minecraft:stone" -> "minecraft:${listOf("stone", "granite", "polished_granite", "diorite", "polished_diorite", "andesite", "polished_andesite").getOrElse(idx) { "stone" }}"
                "minecraft:sand" -> if (idx == 1) "minecraft:red_sand" else "minecraft:sand"
                "minecraft:dirt" -> when (idx) {
                    1 -> "minecraft:coarse_dirt"
                    2 -> "minecraft:podzol"
                    else -> "minecraft:dirt"
                }
                else -> rawId
            }
        }
    }

    override fun isApplicable(projectDir: Path): Boolean =
        projectDir.resolve("src/main/resources").isDirectory() ||
            Forge1122ProjectMetadata.javaFiles(projectDir).isNotEmpty()

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, apply: Boolean): PassResult {
        val modDir = projectDir.toAbsolutePath().normalize()
        val resourcesRoot = modDir.resolve("src/main/resources")
        val assetsRoot = resourcesRoot.resolve("assets")
        val dataRoot = resourcesRoot.resolve("data")
        val changes = mutableListOf<Change>()
        if (!assetsRoot.isDirectory()) return PassResult(name, changes)

        // 1. Collect project asset paths before rewriting so target lookup knows local textures & models
        val namespaces = Files.list(assetsRoot).use { s ->
            s.filter { Files.isDirectory(it) }.map { it.fileName.toString().lowercase() }.toList()
        }

        val blockNamesByNamespace = mutableMapOf<String, MutableSet<String>>()

        // 2. Rename textures/blocks -> textures/block and textures/items -> textures/item first
        for (ns in namespaces) {
            val texRoot = assetsRoot.resolve(ns).resolve("textures")
            for ((legacySub, modernSub) in listOf("blocks" to "block", "items" to "item")) {
                val oldDir = texRoot.resolve(legacySub)
                if (!oldDir.isDirectory()) continue
                val files = mutableListOf<Path>()
                Files.walk(oldDir).use { s ->
                    s.filter { Files.isRegularFile(it) }.sorted().forEach(files::add)
                }
                for (oldFile in files) {
                    val rel = oldDir.relativize(oldFile).toString().replace('\\', '/').lowercase()
                    val newFile = texRoot.resolve(modernSub).resolve(rel)
                    changes += Change(newFile, 1, "Move 1.12.2 texture from $legacySub/ to $modernSub/", oldFile.toString(), newFile.toString(), Confidence.HIGH, RULE_MODEL)
                    if (apply) {
                        moveCaseSafe(oldFile, newFile)
                    }
                }
            }
        }

        // Normalize uppercase resource paths inside ResourceLocation asset folders (preserving custom classpath dirs)
        if (assetsRoot.isDirectory()) {
            val nsDirs = Files.list(assetsRoot).use { s ->
                s.filter { Files.isDirectory(it) }.sorted().toList()
            }
            for (nsDir in nsDirs) {
                val nsRaw = nsDir.fileName.toString()
                val nsLower = nsRaw.lowercase()
                val targetNsDir = if (nsRaw != nsLower) {
                    changes += Change(nsDir.resolveSibling(nsLower), 1, "Lowercase asset namespace directory for 1.16.5", nsRaw, nsLower, Confidence.HIGH, RULE_LOWERCASE)
                    if (apply) moveCaseSafe(nsDir, nsDir.resolveSibling(nsLower)) else nsDir
                } else {
                    nsDir
                }
                val children = Files.list(targetNsDir).use { s -> s.sorted().toList() }
                for (child in children) {
                    val childName = child.fileName.toString()
                    val childLower = childName.lowercase()
                    if (Files.isDirectory(child)) {
                        if (childLower in RESOURCE_LOCATION_ASSET_DIRS) {
                            val targetChild = if (childName != childLower) {
                                changes += Change(child.resolveSibling(childLower), 1, "Lowercase ResourceLocation category directory for 1.16.5", "$nsLower/$childName", "$nsLower/$childLower", Confidence.HIGH, RULE_LOWERCASE)
                                if (apply) moveCaseSafe(child, child.resolveSibling(childLower)) else child
                            } else {
                                child
                            }
                            lowercaseDirectory(targetChild, changes, apply)
                        }
                    } else if (Files.isRegularFile(child) && childName != childLower) {
                        val targetChild = child.resolveSibling(childLower)
                        changes += Change(targetChild, 1, "Lowercase resource path for 1.16.5", "$nsLower/$childName", "$nsLower/$childLower", Confidence.HIGH, RULE_LOWERCASE)
                        if (apply) {
                            moveCaseSafe(child, targetChild)
                        }
                    }
                }
            }
        }

        // 3. Convert .lang -> .json and rewrite existing model JSONs BEFORE blockstate expansion
        for (ns in namespaces) {
            val langDir = assetsRoot.resolve(ns).resolve("lang")
            if (langDir.isDirectory()) {
                val langFiles = Files.list(langDir).use { s ->
                    s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".lang", ignoreCase = true) }
                        .sorted().toList()
                }
                for (langFile in langFiles) {
                    val jsonName = Forge1122LegacyLangResourceStage.jsonName(langFile).lowercase()
                    val targetJson = langFile.resolveSibling(jsonName)
                    val rawBytes = Files.readAllBytes(langFile)
                    val parsedJson = runCatching {
                        Forge1122LegacyLangResourceStage.parse(rawBytes, allowEnhanced = true)
                    }.getOrElse {
                        parsePermissiveLang(rawBytes.toString(UTF_8))
                    }
                    val jsonBody = upgradeLangJsonKeys(parsedJson, ns)
                    if (!targetJson.isRegularFile() || targetJson.readText() != jsonBody) {
                        changes += Change(targetJson, 1, "Convert 1.12.2 .lang to 1.16.5 .json", langFile.toString(), jsonBody, Confidence.HIGH, RULE_LANG)
                        if (apply) {
                            Files.writeString(targetJson, jsonBody, UTF_8)
                            if (langFile != targetJson) Files.deleteIfExists(langFile)
                        }
                    }
                }
            }

            // Models (blocks/ -> block/, items/ -> item/ verified against local assets & targetAssets)
            val modelsDir = assetsRoot.resolve(ns).resolve("models")
            if (modelsDir.isDirectory()) {
                for (modelFile in walkJson(modelsDir)) {
                    val before = modelFile.readText()
                    val after = rewriteModelJson(before, assetsRoot, ns) ?: continue
                    if (after != before) {
                        changes += Change(modelFile, 1, "Update model parent and texture paths for 1.16.5", before, after, Confidence.HIGH, RULE_MODEL)
                        if (apply) Files.writeString(modelFile, after, UTF_8)
                    }
                }
                for (kind in listOf("block", "item")) {
                    val kindDir = modelsDir.resolve(kind)
                    if (!kindDir.isDirectory()) continue
                    for (silverFile in walkJson(kindDir)) {
                        val fileName = silverFile.fileName.toString()
                        if (!fileName.endsWith("_silver.json")) continue
                        val prefix = fileName.removeSuffix("_silver.json")
                        val dir = silverFile.parent
                        val aliasFile = dir.resolve("${prefix}_light_gray.json")
                        if (aliasFile.isRegularFile()) continue
                        val peerCount = DYE_COLOR_PEERS.count { peer -> dir.resolve("${prefix}_$peer.json").isRegularFile() }
                        if (peerCount < 2) continue
                        val relDir = kindDir.relativize(dir).toString().replace('\\', '/')
                        val targetParent = if (relDir.isEmpty()) "$ns:$kind/${prefix}_silver" else "$ns:$kind/$relDir/${prefix}_silver"
                        val aliasBody = prettyJson.encodeToString(
                            JsonObject.serializer(),
                            buildJsonObject { put("parent", targetParent) },
                        ) + "\n"
                        changes += Change(aliasFile, 1, "Synthesize light_gray model alias for legacy silver dye model", "", aliasBody, Confidence.HIGH, RULE_MODEL)
                        if (apply) {
                            Files.writeString(aliasFile, aliasBody, UTF_8)
                        }
                    }
                }
            }
        }

        // 4. Pre-index all blockstates across namespaces for cross-variant / cross-file #preset resolution,
        //    then expand forge_marker: 1 blockstates and synthesize missing block/item models.
        val allParsedBlockstates = LinkedHashMap<String, ParsedBlockstate>()
        val blockstateEntries = mutableListOf<Triple<String, String, Path>>()
        for (ns in namespaces) {
            val blockstateDir = assetsRoot.resolve(ns).resolve("blockstates")
            if (!blockstateDir.isDirectory()) continue
            for (bsFile in walkJson(blockstateDir)) {
                val blockId = bsFile.fileName.toString().removeSuffix(".json").lowercase()
                val bsText = bsFile.readText()
                if (!isFluidOnlyBlockstate(bsText)) {
                    blockNamesByNamespace.getOrPut(ns) { linkedSetOf() }.add(blockId)
                }
                blockstateEntries += Triple(ns, blockId, bsFile)
                parseBlockstateForIndex(bsText)?.let {
                    allParsedBlockstates["$ns:$blockId"] = it
                }
            }
        }
        val javaSrcRoot = modDir.resolve("src/main/java")
        val tntSubclassRegex = Regex("""\bextends\s+(?:net\.minecraft\.block\.)?(?:TNTBlock|BlockTNT)\b""")
        val hasTntBlockSubclass = javaSrcRoot.isDirectory() && Files.walk(javaSrcRoot).use { s ->
            s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }
                .anyMatch { p -> tntSubclassRegex.containsMatchIn(p.readText()) }
        }
        val synthesizedFiles = mutableMapOf<Path, String>()
        val atlasModels = mutableMapOf<String,MutableList<Forge1122AtlasVariants.Models>>()
        val owner = if (javaSrcRoot.isDirectory()) Forge1122ProjectMetadata.inspect(modDir) else null
        for ((ns, blockId, bsFile) in blockstateEntries) {
            val before = bsFile.readText()
            val expanded = rewriteBlockstateAndSynthesizeModels(
                raw = before,
                namespace = ns,
                blockId = blockId,
                assetsRoot = assetsRoot,
                allNamespaces = namespaces,
                allParsedBlockstates = allParsedBlockstates,
                synthesizedFiles = synthesizedFiles,
                hasTntBlockSubclass = hasTntBlockSubclass,
            ) ?: continue
            if (expanded.blockstateJson != before) {
                changes += Change(bsFile, 1, "Convert 1.12.2 blockstate for 1.16.5", before, expanded.blockstateJson, Confidence.HIGH, RULE_BLOCKSTATE)
                if (apply) Files.writeString(bsFile, expanded.blockstateJson, UTF_8)
            }
            val generated = expanded.newModelFiles.toMutableMap()
            val primary = assetsRoot.resolve("$ns/models/item/$blockId.json")
            if (owner?.modId == ns && owner.mainModClassFqn != null && primary in generated &&
                "minecraft:font/ascii" in before) {
                val spec = firstSpecObject(allParsedBlockstates["$ns:$blockId"]?.inventorySpecs?.get("inventory"))
                val plan = spec?.let { Forge1122AtlasVariants.plan(ns, blockId, it, assetsRoot, javaSrcRoot) }
                if (plan != null) {
                    if (plan.files.keys.any { it != primary && (it.isRegularFile() || it in synthesizedFiles) })
                        return PassResult(name, changes, listOf("Duplicate font model binding $ns:$blockId"))
                    generated.putAll(plan.files)
                    atlasModels.getOrPut(ns) { mutableListOf() }.add(plan)
                }
            }
            for ((genPath, genBody) in generated) {
                synthesizedFiles[genPath] = genBody
                val existed = genPath.isRegularFile()
                val oldBody = if (existed) genPath.readText() else ""
                if (oldBody != genBody) {
                    changes += Change(genPath, 1, "Synthesize concrete 1.16.5 model JSON from forge_marker blockstate", oldBody, genBody, Confidence.HIGH, RULE_MODEL)
                    if (apply) {
                        Files.createDirectories(genPath.parent)
                        Files.writeString(genPath, genBody, UTF_8)
                    }
                }
            }
        }

        // A manifest may only construct source-owned classes in this mod. Resource-only
        // conversions retain ordinary vanilla JSON and cannot install event subscribers.
        // 5-8. Recipes, advancements, loot tables per namespace
        for (ns in namespaces) {

            // 6. Move & convert assets/<ns>/recipes/*.json -> data/<ns>/recipes/*.json
            val oldRecipeDir = assetsRoot.resolve(ns).resolve("recipes")
            val localOwner = owner?.takeIf { it.modId == ns && it.mainModClassFqn != null }
            if (localOwner != null && ns in atlasModels) {
                val pkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(localOwner)
                val destination = javaSrcRoot.resolve(pkg.replace('.', '/')).resolve("ModporterAtlasModels.java")
                if (destination.isRegularFile()) return PassResult(name, changes, listOf("Duplicate atlas helper in $pkg"))
                val code = Forge1122AtlasVariants.render(pkg, ns, atlasModels.getValue(ns))
                changes += Change(destination, 1, "Bind indexed font model selection to the source stack accessor", "", code, Confidence.HIGH, RULE_MODEL)
                if (apply) Files.writeString(destination, code, UTF_8)
            }
            val factories = linkedMapOf<String, String>()
            val manifest = oldRecipeDir.resolve("_factories.json")
            if (manifest.isRegularFile()) {
                val spec = parseJsonObjectLenient(manifest.readText())
                    ?: return PassResult(name, changes, listOf("Malformed recipe factory manifest for $ns"))
                for ((key, value) in (spec["ingredients"] as? JsonObject).orEmpty()) {
                    val factory = value.jsonPrimitive.content
                    if (localOwner == null || factory !in localOwner.projectClassFqns ||
                        !key.matches(Regex("[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*")) ||
                        sdkContext?.isProvidedByCatalog("ModporterLegacyWorldCompat") == true)
                        return PassResult(name, changes, listOf("Unbound ingredient factory $ns:$key ($factory)"))
                    factories[key] = factory
                }
            }
            val dynamicDrops = localOwner != null && blockNamesByNamespace[ns].orEmpty().isNotEmpty()
            if (localOwner != null && (dynamicDrops || factories.isNotEmpty())) {
                val pkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(localOwner)
                val helper = javaSrcRoot.resolve(pkg.replace('.', '/')).resolve("ModporterLegacyData.java")
                val code = Forge1122DataFactories.render(pkg, ns, dynamicDrops, factories,
                    helper.resolveSibling("ModporterModBusRegistrations.java").isRegularFile())
                if (helper.isRegularFile() && helper.readText() != code && manifest.isRegularFile())
                    return PassResult(name, changes, listOf("Conflicting data helper in $pkg"))
                if (!helper.isRegularFile()) {
                    changes += Change(helper, 1, "Bind legacy ingredient factories and contextual block drops", "", code, Confidence.HIGH, RULE_LOOT_TABLE)
                    if (apply) {
                        Files.createDirectories(helper.parent)
                        Files.writeString(helper, code, UTF_8)
                    }
                }
            }
            if (oldRecipeDir.isDirectory()) {
                val recipeConstants = parseRecipeConstants(oldRecipeDir.resolve("_constants.json"))
                for (oldFile in walkJson(oldRecipeDir)) {
                    val rel = oldRecipeDir.relativize(oldFile).toString().replace('\\', '/').lowercase()
                    val fileNameLower = oldFile.fileName.toString().lowercase()
                    if (fileNameLower == "_constants.json" || fileNameLower == "_factories.json") {
                        val before = oldFile.readText()
                        changes += Change(oldFile, 1, "Remove obsolete 1.12.2 recipe manifest $fileNameLower", before, "", Confidence.HIGH, RULE_RECIPE)
                        if (apply) {
                            Files.deleteIfExists(oldFile)
                        }
                        continue
                    }
                    val newFile = dataRoot.resolve(ns).resolve("recipes").resolve(rel)
                    val before = oldFile.readText()
                    val after = rewriteRecipeJson(before, recipeConstants) { item ->
                        if (localOwner != null && item.matches(Regex("[a-z0-9_]+")) &&
                            assetsRoot.resolve("$ns/models/item/$item.json").isRegularFile() &&
                            sdkContext != null && "assets/minecraft/models/item/$item.json" !in sdkContext.targetAssets &&
                            sdkContext.targetAssets.isNotEmpty()) "$ns:$item" else item
                    }
                    changes += Change(newFile, 1, "Move and upgrade recipe JSON from assets to data/$ns/recipes", before, after, Confidence.HIGH, RULE_RECIPE)
                    if (apply) {
                        Files.createDirectories(newFile.parent)
                        Files.writeString(newFile, after, UTF_8)
                        Files.deleteIfExists(oldFile)
                    }
                }
            }

            // 7. Move assets/<ns>/advancements -> data/<ns>/advancements (stripping obsolete data fields)
            val oldAdvDir = assetsRoot.resolve(ns).resolve("advancements")
            if (oldAdvDir.isDirectory()) {
                for (oldFile in walkJson(oldAdvDir)) {
                    val rel = oldAdvDir.relativize(oldFile).toString().replace('\\', '/').lowercase()
                    val newFile = dataRoot.resolve(ns).resolve("advancements").resolve(rel)
                    val before = oldFile.readText()
                    val after = rewriteAdvancementJson(before)
                    changes += Change(newFile, 1, "Move advancement JSON from assets to data/$ns/advancements", before, after, Confidence.HIGH, RULE_RECIPE)
                    if (apply) {
                        Files.createDirectories(newFile.parent)
                        Files.writeString(newFile, after, UTF_8)
                        Files.deleteIfExists(oldFile)
                    }
                }
            }

            // 8. Move & upgrade assets/<ns>/loot_tables -> data/<ns>/loot_tables and synthesize default block drop loot tables
            val oldLootDir = assetsRoot.resolve(ns).resolve("loot_tables")
            if (oldLootDir.isDirectory()) {
                for (oldFile in walkJson(oldLootDir)) {
                    val rel = oldLootDir.relativize(oldFile).toString().replace('\\', '/').lowercase()
                    val newFile = dataRoot.resolve(ns).resolve("loot_tables").resolve(rel)
                    val before = oldFile.readText()
                    val after = upgradeLootTableJson(before, rel)
                    changes += Change(newFile, 1, "Move and upgrade loot table to data/$ns/loot_tables", before, after, Confidence.HIGH, RULE_LOOT_TABLE)
                    if (apply) {
                        Files.createDirectories(newFile.parent)
                        Files.writeString(newFile, after, UTF_8)
                        Files.deleteIfExists(oldFile)
                    }
                }
            }
            for (blockName in blockNamesByNamespace[ns].orEmpty()) {
                val blockLoot = dataRoot.resolve(ns).resolve("loot_tables/blocks/$blockName.json")
                if (!blockLoot.isRegularFile()) {
                    val body = defaultBlockLootTable("$ns:$blockName", dynamicDrops)
                    changes += Change(blockLoot, 1, "Generate default 1.16.5 block drop loot table for $ns:$blockName", "", body, Confidence.HIGH, RULE_LOOT_TABLE)
                    if (apply) {
                        Files.createDirectories(blockLoot.parent)
                        Files.writeString(blockLoot, body, UTF_8)
                    }
                }
            }
        }

        // 7. Normalize uppercase resource filenames under data/
        lowercaseDirectory(dataRoot, changes, apply)

        return PassResult(name, changes)
    }

    private fun moveCaseSafe(src: Path, dst: Path): Path {
        dst.parent?.let { Files.createDirectories(it) }
        val sameCaseInsensitiveTarget = Files.exists(dst) && runCatching { Files.isSameFile(src, dst) }.getOrDefault(false)
        if (sameCaseInsensitiveTarget && src.fileName.toString() != dst.fileName.toString()) {
            val tmp = src.resolveSibling(".__modporter_lc_${System.nanoTime()}_${src.fileName}")
            Files.move(src, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            Files.move(tmp, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            return dst
        }
        Files.move(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        return dst
    }

    private fun lowercaseDirectory(root: Path, changes: MutableList<Change>, apply: Boolean) {
        if (!root.isDirectory()) return
        // Rename subdirectories bottom-up first so case-only directory renames succeed on Windows NTFS
        val subDirs = mutableListOf<Path>()
        Files.walk(root).use { s ->
            s.filter { Files.isDirectory(it) && it != root }.forEach(subDirs::add)
        }
        for (dir in subDirs.sortedByDescending { it.nameCount }) {
            val rawName = dir.fileName.toString()
            val lowerName = rawName.lowercase()
            if (rawName != lowerName && apply && Files.isDirectory(dir)) {
                moveCaseSafe(dir, dir.resolveSibling(lowerName))
            }
        }
        val allFiles = mutableListOf<Path>()
        Files.walk(root).use { s ->
            s.filter { Files.isRegularFile(it) }.sorted().forEach(allFiles::add)
        }
        for (f in allFiles) {
            val rel = root.relativize(f).toString().replace('\\', '/')
            val lower = rel.lowercase()
            if (rel != lower) {
                val target = root.resolve(lower)
                changes += Change(target, 1, "Lowercase resource path for 1.16.5", rel, lower, Confidence.HIGH, RULE_LOWERCASE)
                if (apply) {
                    moveCaseSafe(f, target)
                }
            }
        }
    }

    private fun stripJsonComments(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        var inString = false
        var escaped = false
        while (i < raw.length) {
            val c = raw[i]
            if (inString) {
                sb.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (c == '"') {
                inString = true
                sb.append(c)
                i++
            } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '/') {
                i += 2
                while (i < raw.length && raw[i] != '\n' && raw[i] != '\r') i++
            } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '*') {
                i += 2
                while (i + 1 < raw.length && !(raw[i] == '*' && raw[i + 1] == '/')) {
                    if (raw[i] == '\n') sb.append('\n')
                    i++
                }
                i = (i + 2).coerceAtMost(raw.length)
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun parseJsonObjectLenient(raw: String): JsonObject? {
        val cleaned = stripJsonComments(raw)
        return runCatching { prettyJson.parseToJsonElement(cleaned).jsonObject }.getOrNull()
    }

    private fun parseRecipeConstants(constantsFile: Path): Map<String, JsonElement> {
        if (!constantsFile.isRegularFile()) return emptyMap()
        val cleaned = stripJsonComments(constantsFile.readText())
        val arr = runCatching { prettyJson.parseToJsonElement(cleaned).jsonArray }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, JsonElement>()
        for (elem in arr) {
            val obj = elem as? JsonObject ?: continue
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val ingredient = obj["ingredient"] ?: continue
            out[name.lowercase()] = ingredient
        }
        return out
    }

    private fun walkJson(dir: Path): List<Path> {
        val out = mutableListOf<Path>()
        Files.walk(dir).use { s ->
            s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json", ignoreCase = true) }
                .sorted().forEach(out::add)
        }
        return out
    }

    private fun upgradeLangJsonKeys(rawJson: String, ns: String): String {
        val obj = runCatching { prettyJson.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return rawJson
        val out = buildJsonObject {
            for ((k, v) in obj) {
                val upgraded = when {
                    k.startsWith("item.") && k.endsWith(".name") -> {
                        val mid = k.removePrefix("item.").removeSuffix(".name")
                        if ('.' !in mid) "item.$ns.${mid.lowercase()}" else k
                    }
                    k.startsWith("tile.") && k.endsWith(".name") -> {
                        val mid = k.removePrefix("tile.").removeSuffix(".name")
                        if ('.' !in mid) "block.$ns.${mid.lowercase()}" else k
                    }
                    k.startsWith("entity.") && k.endsWith(".name") -> {
                        val mid = k.removePrefix("entity.").removeSuffix(".name").substringAfter('.')
                        "entity.$ns.${mid.lowercase()}"
                    }
                    else -> k
                }
                put(upgraded, v)
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), out) + "\n"
    }

    private fun rewriteAdvancementJson(raw: String): String {
        val obj = parseJsonObjectLenient(raw) ?: return raw
        fun cleanElement(elem: JsonElement): JsonElement = when (elem) {
            is JsonObject -> buildJsonObject {
                val hasItem = "item" in elem
                for ((k, v) in elem) {
                    if (hasItem && k == "data") continue
                    put(k, cleanElement(v))
                }
            }
            is JsonArray -> JsonArray(elem.map(::cleanElement))
            else -> elem
        }
        return prettyJson.encodeToString(JsonObject.serializer(), cleanElement(obj).jsonObject) + "\n"
    }

    private fun upgradeLootTableJson(raw: String, relPath: String): String {
        val obj = parseJsonObjectLenient(raw) ?: return raw
        fun qualifyBuiltin(v: String): String = if (':' in v) v else "minecraft:$v"

        fun extractSetData(fnObj: JsonObject): Int? {
            val d = fnObj["data"] ?: return null
            return when (d) {
                is JsonPrimitive -> d.intOrNull
                is JsonObject -> d["min"]?.jsonPrimitive?.intOrNull
                else -> null
            }
        }

        fun upgradeElement(elem: JsonElement): JsonElement = when (elem) {
            is JsonObject -> buildJsonObject {
                val isItemEntry = elem["type"]?.jsonPrimitive?.contentOrNull in setOf("item", "minecraft:item") &&
                    elem["name"] is JsonPrimitive
                val entryFuncs = if (isItemEntry) elem["functions"] as? JsonArray else null
                val setDataVal = entryFuncs?.firstNotNullOfOrNull { fn ->
                    val fnObj = fn as? JsonObject ?: return@firstNotNullOfOrNull null
                    if (fnObj["function"]?.jsonPrimitive?.contentOrNull in setOf("set_data", "minecraft:set_data")) {
                        extractSetData(fnObj)
                    } else null
                }
                for ((k, v) in elem) {
                    when {
                        k == "type" && v is JsonPrimitive && v.isString -> {
                            val t = v.content
                            put(k, JsonPrimitive(if (t in setOf("item", "tag", "loot_table", "group", "alternatives", "sequence", "dynamic", "empty")) "minecraft:$t" else t))
                        }
                        k == "name" && isItemEntry && v is JsonPrimitive && v.isString -> {
                            put(k, JsonPrimitive(flattenLegacyVanillaItemId(v.content, setDataVal)))
                        }
                        k == "functions" && v is JsonArray && elem["type"]?.jsonPrimitive?.contentOrNull in setOf("empty", "minecraft:empty") -> {
                            // No stack exists on an empty loot entry. Metadata zero was a no-op.
                            val retained = v.filterNot { fn ->
                                fn is JsonObject && fn.keys == setOf("function", "data") &&
                                    fn["function"]?.jsonPrimitive?.contentOrNull in setOf("set_data", "minecraft:set_data") &&
                                    (fn["data"] as? JsonPrimitive)?.intOrNull == 0
                            }.map { upgradeElement(it) }
                            if (retained.isNotEmpty()) put(k, JsonArray(retained))
                        }
                        k == "functions" && isItemEntry && v is JsonArray -> {
                            val filtered = v.mapNotNull { fn ->
                                val fnObj = fn as? JsonObject
                                if (fnObj != null && fnObj["function"]?.jsonPrimitive?.contentOrNull in setOf("set_data", "minecraft:set_data")) {
                                    null
                                } else {
                                    upgradeElement(fn)
                                }
                            }
                            if (filtered.isNotEmpty()) {
                                put(k, JsonArray(filtered))
                            }
                        }
                        (k == "function" || k == "condition") && v is JsonPrimitive && v.isString -> {
                            put(k, JsonPrimitive(qualifyBuiltin(v.content)))
                        }
                        k == "properties" && v is JsonObject -> {
                            val propsOut = buildJsonObject {
                                var onFireVal: JsonElement? = null
                                for ((pk, pv) in v) {
                                    if (pk == "on_fire") {
                                        onFireVal = pv
                                    } else {
                                        put(pk, upgradeElement(pv))
                                    }
                                }
                                if (onFireVal != null) {
                                    put("flags", buildJsonObject { put("is_on_fire", onFireVal) })
                                }
                            }
                            put(k, propsOut)
                        }
                        else -> put(k, upgradeElement(v))
                    }
                }
            }
            is JsonArray -> JsonArray(elem.map(::upgradeElement))
            else -> elem
        }

        val upgradedBody = upgradeElement(obj).jsonObject
        val out = if ("type" !in upgradedBody) {
            val tableType = when {
                relPath.startsWith("entities/") -> "minecraft:entity"
                relPath.startsWith("chests/") -> "minecraft:chest"
                relPath.startsWith("blocks/") -> "minecraft:block"
                else -> "minecraft:generic"
            }
            buildJsonObject {
                put("type", tableType)
                for ((k, v) in upgradedBody) put(k, v)
            }
        } else {
            upgradedBody
        }
        return prettyJson.encodeToString(JsonObject.serializer(), out) + "\n"
    }

    private fun parsePermissiveLang(text: String): String {
        val map = buildJsonObject {
            for (rawLine in text.lines()) {
                val line = rawLine.trimEnd()
                if (line.isBlank() || line.startsWith("#") || line.startsWith("!")) continue
                val eq = line.indexOf('=')
                if (eq > 0) {
                    put(line.substring(0, eq).trim(), line.substring(eq + 1))
                }
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), map) + "\n"
    }

    private data class ParsedBlockstate(
        val isForgeMarker: Boolean,
        val defaults: JsonObject?,
        val propertyMaps: Map<String, Map<String, JsonElement>>,
        val explicitSelectors: Map<String, JsonElement>,
        val inventorySpecs: Map<String, JsonElement>,
        val namedPresets: Map<String, JsonElement>,
    )

    private data class ExpandedBlockstateResult(
        val blockstateJson: String,
        val newModelFiles: Map<Path, String>,
    )

    private fun isPropertyMapObject(key: String, value: JsonElement): Boolean {
        if ('=' in key) return false
        if (key == "inventory" || key.startsWith("inventory_") || key.startsWith("inventory-") || key == "normal") return false
        if (value !is JsonObject || value.isEmpty()) return false
        if (value.keys.any { it in variantSpecKeys || it.startsWith("_comment") }) return false
        return value.values.all { it is JsonObject || it is JsonArray }
    }

    private fun parseBlockstateForIndex(raw: String): ParsedBlockstate? {
        val root = parseJsonObjectLenient(raw) ?: return null
        val isForgeMarker = root["forge_marker"]?.jsonPrimitive?.intOrNull == 1
        val defaults = root["defaults"] as? JsonObject
        val variantsObj = root["variants"] as? JsonObject ?: return null
        val propertyMaps = linkedMapOf<String, Map<String, JsonElement>>()
        val explicitSelectors = linkedMapOf<String, JsonElement>()
        val inventorySpecs = linkedMapOf<String, JsonElement>()
        val namedPresets = linkedMapOf<String, JsonElement>()
        if (isForgeMarker) {
            for ((rawKey, propVal) in variantsObj) {
                val key = rawKey.lowercase()
                when {
                    key == "inventory" || key.startsWith("inventory_") || key.startsWith("inventory-") ->
                        inventorySpecs[key] = propVal
                    key == "normal" ->
                        explicitSelectors[""] = propVal
                    '=' in key ->
                        explicitSelectors[key] = propVal
                    isPropertyMapObject(key, propVal) -> {
                        val obj = propVal as JsonObject
                        val inner = linkedMapOf<String, JsonElement>()
                        for ((vk, vv) in obj) inner[vk.lowercase()] = vv
                        propertyMaps[key] = inner
                    }
                    else ->
                        namedPresets[key] = propVal
                }
            }
        } else {
            for ((rawKey, propVal) in variantsObj) {
                val key = if (rawKey.equals("normal", ignoreCase = true)) "" else rawKey.lowercase()
                explicitSelectors[key] = propVal
            }
        }
        return ParsedBlockstate(isForgeMarker, defaults, propertyMaps, explicitSelectors, inventorySpecs, namedPresets)
    }

    private fun firstSpecObject(elem: JsonElement?): JsonObject? = when (elem) {
        is JsonObject -> elem
        is JsonArray -> elem.firstOrNull { it is JsonObject } as? JsonObject
        else -> null
    }

    private fun mergeVariantSpecs(base: JsonObject?, overlay: JsonObject?): JsonObject {
        if (base == null) return overlay ?: JsonObject(emptyMap())
        if (overlay == null) return base
        val merged = linkedMapOf<String, JsonElement>()
        for ((k, v) in base) merged[k] = v
        for ((k, v) in overlay) {
            if (k == "textures" && v is JsonObject && merged["textures"] is JsonObject) {
                val baseTex = merged["textures"] as JsonObject
                val texMap = linkedMapOf<String, JsonElement>()
                for ((tk, tv) in baseTex) texMap[tk] = tv
                for ((tk, tv) in v) texMap[tk] = tv
                merged["textures"] = JsonObject(texMap)
            } else {
                merged[k] = v
            }
        }
        return JsonObject(merged)
    }

    private fun rewriteBlockstateAndSynthesizeModels(
        raw: String,
        namespace: String,
        blockId: String,
        assetsRoot: Path,
        allNamespaces: List<String>,
        allParsedBlockstates: Map<String, ParsedBlockstate>,
        synthesizedFiles: MutableMap<Path, String>,
        hasTntBlockSubclass: Boolean = false,
    ): ExpandedBlockstateResult? {
        val parsed = parseBlockstateForIndex(raw) ?: return null
        val newModelFiles = linkedMapOf<Path, String>()

        fun modelExists(ns: String, kind: String, relPath: String): Boolean {
            if (ns == "minecraft" && (relPath == "builtin/generated" || relPath == "builtin/entity")) return true
            val onDisk = assetsRoot.resolve("$ns/models/$kind/$relPath.json")
            if (onDisk.isRegularFile() || onDisk in synthesizedFiles || onDisk in newModelFiles) return true
            if (sdkContext != null) {
                return sdkContext.targetAssets.contains("assets/$ns/models/$kind/$relPath.json")
            }
            if (ns == "minecraft" && (relPath in knownVanillaModels || "$kind/$relPath" in knownVanillaModels)) {
                return true
            }
            return ns !in allNamespaces && !relPath.endsWith(".obj")
        }

        fun resolveCanonicalModel(rawModel: String, preferredNs: String, defaultKind: String): String? {
            val lower = rawModel.lowercase()
            if (':' !in lower) {
                vanillaBlockModelRenames[lower]?.let { return it }
                if (lower == "builtin/generated" || lower == "item/generated") return "minecraft:item/generated"
                if (lower == "builtin/entity") return "minecraft:builtin/entity"
                val stripped = lower.removePrefix("blocks/").removePrefix("block/")
                if (stripped in knownVanillaModels && modelExists("minecraft", "block", stripped)) {
                    return "minecraft:block/$stripped"
                }
                if (lower.startsWith("items/") || lower.startsWith("item/")) {
                    val itemRel = lower.removePrefix("items/").removePrefix("item/")
                    return if (modelExists(preferredNs, "item", itemRel)) "$preferredNs:item/$itemRel" else null
                }
                if (modelExists(preferredNs, defaultKind, stripped)) return "$preferredNs:$defaultKind/$stripped"
                val altKind = if (defaultKind == "block") "item" else "block"
                if (modelExists(preferredNs, altKind, stripped)) return "$preferredNs:$altKind/$stripped"
                if (modelExists("minecraft", defaultKind, stripped)) return "minecraft:$defaultKind/$stripped"
                return null
            }
            val ns = lower.substringBefore(':')
            val path = lower.substringAfter(':')
            if (ns == "minecraft") {
                val baseName = path.removePrefix("blocks/").removePrefix("block/")
                vanillaBlockModelRenames[baseName]?.let { return it }
                if (path == "builtin/generated" || path == "item/generated") return "minecraft:item/generated"
                if (path == "builtin/entity") return "minecraft:builtin/entity"
            }
            val normKind = when {
                path.startsWith("blocks/") || path.startsWith("block/") -> "block"
                path.startsWith("items/") || path.startsWith("item/") -> "item"
                else -> defaultKind
            }
            val rel = path.removePrefix("blocks/").removePrefix("block/").removePrefix("items/").removePrefix("item/")
            if (modelExists(ns, normKind, rel)) return "$ns:$normKind/$rel"
            val otherKind = if (normKind == "block") "item" else "block"
            if (normKind == defaultKind && !path.startsWith("block") && !path.startsWith("item") && modelExists(ns, otherKind, rel)) {
                return "$ns:$otherKind/$rel"
            }
            return null
        }

        fun lookupPresetSpec(ref: String, ctxNs: String, ctxId: String): Triple<JsonObject, String, String>? {
            if ('#' !in ref) return null
            val targetPart = ref.substringBefore('#').lowercase()
            val preset = ref.substringAfter('#').lowercase()
            val targetNs = if (targetPart.isEmpty()) ctxNs else if (':' in targetPart) targetPart.substringBefore(':') else ctxNs
            val targetId = if (targetPart.isEmpty()) ctxId else targetPart.substringAfter(':')
            val targetBs = allParsedBlockstates["$targetNs:$targetId"] ?: return null
            val direct = targetBs.namedPresets[preset]
                ?: targetBs.explicitSelectors[preset]
                ?: targetBs.inventorySpecs[preset]
                ?: if ('=' in preset) {
                    val pKey = preset.substringBefore('=')
                    val pVal = preset.substringAfter('=')
                    targetBs.propertyMaps[pKey]?.get(pVal)
                } else null
            val obj = firstSpecObject(direct)?.let { mergeVariantSpecs(targetBs.defaults, it) } ?: return null
            return Triple(obj, targetNs, targetId)
        }

        fun findCustomModelRefs(elem: JsonElement?): List<String> {
            val out = mutableListOf<String>()
            fun visit(e: JsonElement?) {
                when (e) {
                    is JsonObject -> {
                        val priorityKeys = listOf("base", "untexturedModel", "texturedModel", "gui", "normal")
                        for (k in priorityKeys) {
                            e[k]?.let { visit(it) }
                        }
                        for ((k, v) in e) {
                            if (k !in priorityKeys && !k.startsWith("_comment")) visit(v)
                        }
                    }
                    is JsonArray -> e.forEach(::visit)
                    is JsonPrimitive -> if (e.isString) {
                        val s = e.content
                        if ('#' in s || ':' in s || '/' in s) out += s
                    }
                    else -> {}
                }
            }
            visit(elem)
            return out
        }

        data class ResolvedVariant(
            val modelRef: String?,
            val textures: Map<String, String>,
            val x: JsonElement?,
            val y: JsonElement?,
            val uvlock: JsonElement?,
            val weight: JsonElement?,
        )

        fun resolveSpec(
            spec: JsonObject,
            ctxNs: String,
            ctxId: String,
            defaultKind: String,
            depth: Int = 0,
        ): ResolvedVariant {
            val texOut = linkedMapOf<String, String>()
            (spec["textures"] as? JsonObject)?.forEach { (tk, tv) ->
                if (tv is JsonPrimitive && tv.isString) {
                    texOut[tk] = rewriteTextureRef(tv.content, assetsRoot, ctxNs)
                }
            }
            val x = spec["x"]
            val y = spec["y"]
            val uvlock = spec["uvlock"]
            val weight = spec["weight"]
            val rawModel = spec["model"]?.jsonPrimitive?.contentOrNull

            if (depth < 8 && rawModel != null && '#' in rawModel) {
                lookupPresetSpec(rawModel, ctxNs, ctxId)?.let { (refObj, refNs, refId) ->
                    val merged = mergeVariantSpecs(refObj, JsonObject(spec.filterKeys { it != "model" && it != "custom" }))
                    val sub = resolveSpec(merged, refNs, refId, defaultKind, depth + 1)
                    if (sub.modelRef != null || sub.textures.isNotEmpty()) {
                        return sub.copy(
                            x = x ?: sub.x,
                            y = y ?: sub.y,
                            uvlock = uvlock ?: sub.uvlock,
                            weight = weight ?: sub.weight,
                        )
                    }
                }
            }

            if (rawModel != null && '#' !in rawModel) {
                resolveCanonicalModel(rawModel, ctxNs, defaultKind)?.let { validModel ->
                    return ResolvedVariant(validModel, texOut, x, y, uvlock, weight)
                }
            }

            if (depth < 8 && spec["custom"] != null) {
                for (cand in findCustomModelRefs(spec["custom"])) {
                    if ('#' in cand) {
                        lookupPresetSpec(cand, ctxNs, ctxId)?.let { (refObj, refNs, refId) ->
                            val sub = resolveSpec(refObj, refNs, refId, defaultKind, depth + 1)
                            if (sub.modelRef != null) {
                                val combinedTex = linkedMapOf<String, String>()
                                combinedTex.putAll(sub.textures)
                                combinedTex.putAll(texOut)
                                return ResolvedVariant(
                                    sub.modelRef,
                                    combinedTex,
                                    x ?: sub.x,
                                    y ?: sub.y,
                                    uvlock ?: sub.uvlock,
                                    weight ?: sub.weight,
                                )
                            }
                        }
                    } else {
                        resolveCanonicalModel(cand, ctxNs, defaultKind)?.let { validModel ->
                            return ResolvedVariant(validModel, texOut, x, y, uvlock, weight)
                        }
                    }
                }
            }

            return ResolvedVariant(null, texOut, x, y, uvlock, weight)
        }

        val generatedBySignature = LinkedHashMap<Pair<String, Map<String, String>>, String>()
        var genCounter = 0

        fun ensureBlockModelJson(resolved: ResolvedVariant): String {
            if (resolved.modelRef != null && resolved.modelRef.startsWith("$namespace:") &&
                !resolved.modelRef.startsWith("minecraft:") && resolved.textures.isEmpty() &&
                resolved.modelRef != "minecraft:builtin/entity"
            ) {
                return resolved.modelRef
            }
            if (resolved.modelRef != null && resolved.textures.isEmpty() && resolved.modelRef != "minecraft:builtin/entity") {
                return resolved.modelRef
            }
            val (parentModel, finalTextures) = if (resolved.modelRef != null && resolved.modelRef != "minecraft:builtin/entity") {
                resolved.modelRef to resolved.textures
            } else {
                val chosen = listOf("all", "side", "texture", "tex0", "top", "north", "layer0", "particle")
                    .firstNotNullOfOrNull { resolved.textures[it] }
                    ?: resolved.textures.values.firstOrNull()
                    ?: when {
                        assetsRoot.resolve("$namespace/textures/block/$blockId.png").isRegularFile() -> "$namespace:block/$blockId"
                        assetsRoot.resolve("$namespace/textures/item/$blockId.png").isRegularFile() -> "$namespace:item/$blockId"
                        else -> "minecraft:block/stone"
                    }
                val particle = resolved.textures["particle"] ?: chosen
                "minecraft:block/cube_all" to linkedMapOf("all" to chosen, "particle" to particle)
            }
            val sig = parentModel to finalTextures
            generatedBySignature[sig]?.let { return it }

            val baseBlockModelPath = assetsRoot.resolve("$namespace/models/block/$blockId.json")
            val genRelName = if (genCounter == 0 && !baseBlockModelPath.isRegularFile() && baseBlockModelPath !in synthesizedFiles && baseBlockModelPath !in newModelFiles) {
                blockId
            } else {
                var idx = genCounter + 1
                while (true) {
                    val cand = "${blockId}_variant_$idx"
                    val candPath = assetsRoot.resolve("$namespace/models/block/$cand.json")
                    if (!candPath.isRegularFile() && candPath !in synthesizedFiles && candPath !in newModelFiles) break
                    idx++
                }
                "${blockId}_variant_$idx"
            }
            genCounter++
            val genPath = assetsRoot.resolve("$namespace/models/block/$genRelName.json")
            val genObj = buildJsonObject {
                put("parent", parentModel)
                put("textures", buildJsonObject {
                    for ((tk, tv) in finalTextures) put(tk, tv)
                })
            }
            newModelFiles[genPath] = prettyJson.encodeToString(JsonObject.serializer(), genObj) + "\n"
            val fullModelId = "$namespace:block/$genRelName"
            generatedBySignature[sig] = fullModelId
            return fullModelId
        }

        fun materializeVariantElement(elem: JsonElement): JsonElement {
            fun convertOne(spec: JsonObject): JsonObject {
                val combined = mergeVariantSpecs(parsed.defaults, spec)
                val resolved = resolveSpec(combined, namespace, blockId, "block")
                val modelId = ensureBlockModelJson(resolved)
                return buildJsonObject {
                    put("model", modelId)
                    resolved.x?.let { put("x", it) }
                    resolved.y?.let { put("y", it) }
                    resolved.uvlock?.let { put("uvlock", it) }
                    resolved.weight?.let { put("weight", it) }
                }
            }
            return when (elem) {
                is JsonObject -> convertOne(elem)
                is JsonArray -> JsonArray(elem.map { if (it is JsonObject) convertOne(it) else it })
                else -> elem
            }
        }

        val expandedVariants = linkedMapOf<String, JsonElement>()
        if (parsed.isForgeMarker && parsed.propertyMaps.isNotEmpty()) {
            val sortedProps = parsed.propertyMaps.entries.sortedBy { it.key }
            var combinations: List<Pair<List<Pair<String, String>>, JsonObject>> = listOf(emptyList<Pair<String, String>>() to JsonObject(emptyMap()))
            for ((propName, valuesMap) in sortedProps) {
                val next = mutableListOf<Pair<List<Pair<String, String>>, JsonObject>>()
                val isSingleValueProp = valuesMap.size <= 1
                val renameSilver = isLegacySilverDyeValueSet(valuesMap.keys)
                val outPropName = if (hasTntBlockSubclass && propName == "explode" && valuesMap.keys.all { it == "true" || it == "false" }) "unstable" else propName
                for ((prefixPairs, prefixSpec) in combinations) {
                    for ((valName, valElem) in valuesMap) {
                        val valObj = firstSpecObject(valElem) ?: JsonObject(emptyMap())
                        val mappedValName = if (renameSilver && valName == "silver") "light_gray" else valName
                        val nextPairs = if (isSingleValueProp) prefixPairs else prefixPairs + (outPropName to mappedValName)
                        next += nextPairs to mergeVariantSpecs(prefixSpec, valObj)
                    }
                }
                combinations = next
            }
            for ((pairsList, combinedSpec) in combinations) {
                val variantKey = pairsList.joinToString(",") { "${it.first}=${it.second}" }
                expandedVariants[variantKey] = materializeVariantElement(combinedSpec)
            }
        } else {
            val selectorClauses = parsed.explicitSelectors.keys
                .filter { it.isNotEmpty() && '=' in it }
                .map { key -> key.split(',').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') } }
            val valueSetsByProp = linkedMapOf<String, MutableSet<String>>()
            for (clauseMap in selectorClauses) {
                for ((pk, pv) in clauseMap) {
                    valueSetsByProp.getOrPut(pk) { linkedSetOf() }.add(pv)
                }
            }
            val singleValueProps = valueSetsByProp.filterValues { it.size <= 1 }.keys
            val legacySilverProps = valueSetsByProp.filterValues { isLegacySilverDyeValueSet(it) }.keys
            val explodeRenameProps = if (hasTntBlockSubclass && valueSetsByProp["explode"]?.let { it.isNotEmpty() && it.all { v -> v == "true" || v == "false" } } == true) {
                setOf("explode")
            } else {
                emptySet()
            }
            for ((rawSelector, v) in parsed.explicitSelectors) {
                val selectorKey = if (rawSelector.isEmpty() || '=' !in rawSelector || (singleValueProps.isEmpty() && legacySilverProps.isEmpty() && explodeRenameProps.isEmpty())) {
                    rawSelector
                } else {
                    rawSelector.split(',').mapNotNull { part ->
                        if ('=' !in part) {
                            part
                        } else {
                            val pk = part.substringBefore('=')
                            val pv = part.substringAfter('=')
                            when {
                                pk in singleValueProps -> null
                                pk in explodeRenameProps -> "unstable=$pv"
                                pk in legacySilverProps && pv == "silver" -> "$pk=light_gray"
                                else -> part
                            }
                        }
                    }.joinToString(",")
                }
                val materialized = materializeVariantElement(v)
                expandedVariants.putIfAbsent(selectorKey, materialized)
            }
        }

        if (expandedVariants.isEmpty()) {
            expandedVariants[""] = materializeVariantElement(JsonObject(emptyMap()))
        }

        val itemModelPath = assetsRoot.resolve("$namespace/models/item/$blockId.json")
        if (!itemModelPath.isRegularFile() && itemModelPath !in synthesizedFiles && itemModelPath !in newModelFiles) {
            val invCandidate = parsed.inventorySpecs["inventory"]
                ?: parsed.inventorySpecs.entries.firstOrNull { (_, ve) ->
                    val s = firstSpecObject(ve) ?: return@firstOrNull false
                    val m = s["model"]?.jsonPrimitive?.contentOrNull ?: ""
                    !m.startsWith("forge:")
                }?.value
                ?: parsed.inventorySpecs.values.firstOrNull()
            val firstBlockVariantModel = firstSpecObject(expandedVariants[""] ?: expandedVariants.values.firstOrNull())
                ?.get("model")?.jsonPrimitive?.contentOrNull
            val itemObj: JsonObject? = if (invCandidate != null) {
                val invSpec = mergeVariantSpecs(parsed.defaults, firstSpecObject(invCandidate))
                val resolvedInv = resolveSpec(invSpec, namespace, blockId, "item")
                when {
                    resolvedInv.modelRef == "minecraft:item/generated" -> buildJsonObject {
                        put("parent", "minecraft:item/generated")
                        val layer0 = resolvedInv.textures["layer0"]
                            ?: if (assetsRoot.resolve("$namespace/textures/item/$blockId.png").isRegularFile()) "$namespace:item/$blockId" else null
                        if (layer0 != null || resolvedInv.textures.isNotEmpty()) {
                            put("textures", buildJsonObject {
                                for ((tk, tv) in resolvedInv.textures) put(tk, tv)
                                if ("layer0" !in resolvedInv.textures && layer0 != null) put("layer0", layer0)
                            })
                        }
                    }
                    resolvedInv.modelRef != null && resolvedInv.modelRef != "minecraft:builtin/entity" -> buildJsonObject {
                        put("parent", resolvedInv.modelRef)
                        if (resolvedInv.textures.isNotEmpty()) {
                            put("textures", buildJsonObject {
                                for ((tk, tv) in resolvedInv.textures) put(tk, tv)
                            })
                        }
                    }
                    assetsRoot.resolve("$namespace/textures/item/$blockId.png").isRegularFile() -> buildJsonObject {
                        put("parent", "minecraft:item/generated")
                        put("textures", buildJsonObject { put("layer0", "$namespace:item/$blockId") })
                    }
                    firstBlockVariantModel != null -> buildJsonObject {
                        put("parent", firstBlockVariantModel)
                    }
                    else -> null
                }
            } else if (assetsRoot.resolve("$namespace/textures/item/$blockId.png").isRegularFile()) {
                buildJsonObject {
                    put("parent", "minecraft:item/generated")
                    put("textures", buildJsonObject { put("layer0", "$namespace:item/$blockId") })
                }
            } else if (firstBlockVariantModel != null) {
                buildJsonObject {
                    put("parent", firstBlockVariantModel)
                }
            } else {
                null
            }
            if (itemObj != null) {
                newModelFiles[itemModelPath] = prettyJson.encodeToString(JsonObject.serializer(), itemObj) + "\n"
            }
        }

        val outObj = buildJsonObject {
            put("variants", JsonObject(expandedVariants))
        }
        val bsJson = prettyJson.encodeToString(JsonObject.serializer(), outObj) + "\n"
        return ExpandedBlockstateResult(bsJson, newModelFiles)
    }

    private fun rewriteModelJson(raw: String, assetsRoot: Path, defaultNs: String): String? {
        // The legacy model reader consumes one JSON object. Accept a single extra
        // closing brace only when the entire preceding text is one complete model.
        val obj = parseJsonObjectLenient(raw) ?: run {
            val trimmed = raw.trimEnd()
            if (!trimmed.endsWith('}')) return null
            val model = parseJsonObjectLenient(trimmed.dropLast(1)) ?: return null
            if (model["textures"] !is JsonObject ||
                (model["elements"] !is JsonArray && !(model["display"] is JsonObject && model["parent"] is JsonPrimitive))) return null
            model
        }
        var changed = false
        val newMap = LinkedHashMap<String, JsonElement>(obj.size)
        for ((k, v) in obj) {
            when {
                k.startsWith("_comment") -> {
                    changed = true
                }
                k == "parent" && v is JsonPrimitive && v.isString -> {
                    val oldParent = v.content
                    val newParent = rewriteParentRef(oldParent)
                    if (newParent != oldParent) changed = true
                    newMap[k] = JsonPrimitive(newParent)
                }
                k == "textures" && v is JsonObject -> {
                    val newTex = LinkedHashMap<String, JsonElement>(v.size)
                    for ((tk, tv) in v) {
                        if (tv is JsonPrimitive && tv.isString) {
                            val updatedTex = rewriteTextureRef(tv.content, assetsRoot, defaultNs)
                            if (updatedTex != tv.content) changed = true
                            newTex[tk] = JsonPrimitive(updatedTex)
                        } else {
                            newTex[tk] = tv
                        }
                    }
                    newMap[k] = JsonObject(newTex)
                }
                else -> newMap[k] = v
            }
        }
        if (!changed) return null
        return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(newMap)) + "\n"
    }

    private fun rewriteParentRef(parent: String): String {
        val lower = parent.lowercase()
        if (':' !in lower) {
            vanillaBlockModelRenames[lower]?.let { return it }
        }
        val (ns, path) = if (':' in lower) lower.substringBefore(':') to lower.substringAfter(':') else "minecraft" to lower
        return when {
            ns == "minecraft" -> {
                val base = path.removePrefix("blocks/").removePrefix("block/")
                vanillaBlockModelRenames[base] ?: when {
                    path == "item/generated" || path == "builtin/generated" -> "minecraft:item/generated"
                    path.startsWith("blocks/") -> "minecraft:block/$base"
                    path.startsWith("items/") -> "minecraft:item/${path.removePrefix("items/")}"
                    else -> "minecraft:$path"
                }
            }
            path.startsWith("blocks/") -> "$ns:block/${path.removePrefix("blocks/")}"
            path.startsWith("items/") -> "$ns:item/${path.removePrefix("items/")}"
            else -> "$ns:$path"
        }
    }

    private fun rewriteTextureRef(tex: String, assetsRoot: Path, defaultNs: String): String {
        if (tex.startsWith("#")) return tex
        val lower = tex.lowercase()
        if (':' !in lower) {
            vanillaTextureRenames["minecraft:$lower"]?.let { return it }
        } else {
            vanillaTextureRenames[lower]?.let { return it }
        }
        val withNs = if (':' in lower) lower else "$defaultNs:$lower"
        val ns = withNs.substringBefore(':')
        val path = withNs.substringAfter(':')
        val candidate = when {
            path.startsWith("blocks/") -> "$ns:block/${path.removePrefix("blocks/")}"
            path.startsWith("items/") -> "$ns:item/${path.removePrefix("items/")}"
            else -> return withNs
        }
        val assetPath = "assets/${candidate.substringBefore(':')}/textures/${candidate.substringAfter(':')}.png"
        val inProject = assetsRoot.parent.resolve(assetPath).isRegularFile()
        val inSdk = sdkContext?.targetAssets?.contains(assetPath) == true
        return if (inProject || inSdk || path.startsWith("blocks/") || path.startsWith("items/")) candidate else tex
    }

    private fun isFluidOnlyBlockstate(rawJson: String): Boolean {
        val obj = parseJsonObjectLenient(rawJson) ?: return false
        val models = mutableListOf<String>()
        fun collectModels(elem: JsonElement?) {
            when (elem) {
                is JsonObject -> {
                    elem["model"]?.jsonPrimitive?.contentOrNull?.lowercase()?.let(models::add)
                    for ((k, v) in elem) {
                        if (k != "model") collectModels(v)
                    }
                }
                is JsonArray -> elem.forEach(::collectModels)
                else -> Unit
            }
        }
        collectModels(obj["defaults"])
        collectModels(obj["variants"])
        return models.isNotEmpty() && models.all { it == "forge:fluid" || it == "forge:fluid_container" }
    }

    private fun extractSpawnEggItemId(elem: JsonObject): String? {
        val itemId = elem["item"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: return null
        if (itemId != "minecraft:spawn_egg") return null
        val nbtElem = elem["nbt"] ?: return null
        val rawEntityId = when (nbtElem) {
            is JsonPrimitive -> Regex("""EntityTag\s*:\s*\{[^}]*\bid\s*:\s*["']([^"']+)["']""")
                .find(nbtElem.content)?.groupValues?.get(1)
            is JsonObject -> (nbtElem["EntityTag"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
            else -> null
        }?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val normalized = if (':' in rawEntityId) rawEntityId else "minecraft:$rawEntityId"
        return "${normalized}_spawn_egg"
    }

    private fun rewriteRecipeJson(raw: String, recipeConstants: Map<String, JsonElement>, qualify: (String) -> String): String {
        val parsedObj = parseJsonObjectLenient(raw) ?: return raw
        val topType = parsedObj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val unwrapped = if (':' in topType && !topType.startsWith("minecraft:") && !topType.startsWith("forge:") && parsedObj["source"] is JsonObject) {
            parsedObj["source"]!!.jsonObject
        } else {
            parsedObj
        }
        val obj = unwrapped
        val outerConditions = if (unwrapped !== parsedObj) parsedObj["conditions"] as? JsonArray else null

        fun rewriteIngredient(elem: JsonElement, seenConstants: Set<String> = emptySet()): JsonElement = when (elem) {
            is JsonObject -> {
                val rawItem = elem["item"]?.jsonPrimitive?.contentOrNull
                val expandedConst = if (rawItem != null && rawItem.startsWith("#")) {
                    val constKey = rawItem.removePrefix("#").lowercase()
                    if (constKey !in seenConstants) {
                        recipeConstants[constKey]?.let { rewriteIngredient(it, seenConstants + constKey) }
                    } else null
                } else null
                if (expandedConst != null) {
                    expandedConst
                } else {
                    val type = elem["type"]?.jsonPrimitive?.contentOrNull
                    if (type == "forge:ore_dict") {
                        val ore = elem["ore"]?.jsonPrimitive?.contentOrNull ?: ""
                        buildJsonObject { put("tag", resolveOreDictTag(ore)) }
                    } else {
                        val spawnEggItem = extractSpawnEggItemId(elem)
                        val data = elem["data"]?.jsonPrimitive?.intOrNull
                        val item = spawnEggItem ?: rawItem?.lowercase()?.let { flattenLegacyVanillaItemId(qualify(it), data) }
                        if (item != null) buildJsonObject { put("item", item) } else elem
                    }
                }
            }
            is JsonArray -> JsonArray(elem.map { rewriteIngredient(it, seenConstants) })
            else -> elem
        }

        fun rewriteResult(elem: JsonElement): JsonElement = when (elem) {
            is JsonObject -> {
                val spawnEggItem = extractSpawnEggItemId(elem)
                val data = elem["data"]?.jsonPrimitive?.intOrNull
                val item = spawnEggItem ?: elem["item"]?.jsonPrimitive?.contentOrNull?.lowercase()?.let { flattenLegacyVanillaItemId(it, data) }
                if (item != null) {
                    buildJsonObject {
                        put("item", item)
                        elem["count"]?.let { put("count", it) }
                    }
                } else {
                    elem
                }
            }
            else -> rewriteIngredient(elem)
        }

        fun rewriteConditions(conds: JsonArray): JsonArray = JsonArray(
            conds.mapNotNull { condElem ->
                val condObj = condElem as? JsonObject ?: return@mapNotNull condElem
                val cType = condObj["type"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull condObj
                val mappedType = when (cType) {
                    "minecraft:item_exists" -> "forge:item_exists"
                    else -> cType
                }
                val cNs = mappedType.substringBefore(':', "minecraft")
                if (cNs != "forge" && cNs != "minecraft") {
                    null
                } else if (mappedType == cType) {
                    condObj
                } else {
                    buildJsonObject {
                        for ((ck, cv) in condObj) {
                            put(ck, if (ck == "type") JsonPrimitive(mappedType) else cv)
                        }
                    }
                }
            },
        )

        val combinedConditions = buildJsonArray {
            outerConditions?.let { rewriteConditions(it).forEach(::add) }
            (obj["conditions"] as? JsonArray)?.let { rewriteConditions(it).forEach(::add) }
        }
        val out = buildJsonObject {
            for ((k, v) in obj) {
                when (k) {
                    "type" -> {
                        val t = v.jsonPrimitive.contentOrNull.orEmpty()
                        val mapped = when (t) {
                            "crafting_shaped", "forge:ore_shaped" -> "minecraft:crafting_shaped"
                            "crafting_shapeless", "forge:ore_shapeless" -> "minecraft:crafting_shapeless"
                            else -> t
                        }
                        put(k, mapped)
                    }
                    "conditions" -> if (v is JsonArray) {
                        if (combinedConditions.isNotEmpty()) put(k, combinedConditions)
                    } else put(k, v)
                    "key" -> if (v is JsonObject) {
                        put(k, JsonObject(v.mapValues { (_, iv) -> rewriteIngredient(iv) }))
                    } else put(k, v)
                    "ingredients" -> if (v is JsonArray) {
                        put(k, JsonArray(v.map(::rewriteIngredient)))
                    } else put(k, v)
                    "result" -> put(k, rewriteResult(v))
                    else -> put(k, v)
                }
            }
            if ("conditions" !in obj && combinedConditions.isNotEmpty()) {
                put("conditions", combinedConditions)
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), out) + "\n"
    }

    private fun defaultBlockLootTable(blockId: String, dynamicDrops: Boolean): String {
        val json = buildJsonObject {
            put("type", "minecraft:block")
            put("pools", buildJsonArray {
                add(buildJsonObject {
                    put("rolls", 1)
                    put("entries", buildJsonArray {
                        add(buildJsonObject {
                            if (dynamicDrops) {
                                put("type", blockId.substringBefore(':') + ":modporter/self")
                            } else {
                                put("type", "minecraft:item")
                                put("name", blockId)
                            }
                        })
                    })
                    put("conditions", buildJsonArray {
                        add(buildJsonObject {
                            put("condition", "minecraft:survives_explosion")
                        })
                    })
                })
            })
        }
        return prettyJson.encodeToString(JsonObject.serializer(), json) + "\n"
    }
}

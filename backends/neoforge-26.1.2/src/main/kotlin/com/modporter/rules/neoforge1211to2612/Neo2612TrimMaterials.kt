package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlinx.serialization.json.*

/**
 * 1.21.1 trim materials in 26.1.2 (datagen family, round 6).
 *
 * 1.21.1 `TrimMaterial(String assetName, Holder<Item> ingredient, float itemModelIndex, Map<Holder<ArmorMaterial>, String>
 * overrideArmorMaterials, Component description)` (TrimMaterial.java:22-24, `create` :56-58) became 26.1.2
 * `TrimMaterial(MaterialAssetGroup assets, Component description)` with `MaterialAssetGroup(AssetInfo base,
 * Map<ResourceKey<EquipmentAsset>, AssetInfo> overrides)` (`create(String, Map<ResourceKey<EquipmentAsset>, String>)`). The asset
 * name and description carry over; the other three parts moved:
 *
 * - The ingredient. 1.21.1 SmithingTrimRecipe found an addition's material by `stack.is(material.ingredient())` over the
 *   registry; 26.1.2 reads the item's `provides_trim_material` component (SmithingTrimRecipe.java:64), which vanilla sets with
 *   `Item.Properties#trimMaterial`, a delayed holder component (Item.java:642-643, :702-705). The generated
 *   LegacyTrimMaterialIngredients sets the same component, from the same lookup, on the ingredient each of this mod's 1.21.1
 *   trim material JSON names.
 * - The item model index. 1.21.1 drew a trimmed item through its model's `trim_type` overrides: the property is the material's
 *   index clamped to [0, 1], and 0 without a trim (NEGATIVE_INFINITY clamped; ItemProperties.java:96-100,
 *   ClampedItemPropertyFunction), and the last override in file order whose threshold the value reaches wins, an override naming
 *   the base model drawing the base (ItemOverrides.java:56-73, :90-99). 26.1.2 selects item models by the `trim_material`
 *   component, so such a model becomes a `minecraft:select` on `minecraft:trim_material` whose cases give each material known to
 *   the port (the 1.21.1 vanilla ones and this mod's) the model 1.21.1 picked for its index, falling back to the model 1.21.1
 *   drew at 0. Trim materials of other mods fall back too: a platform-wide 26.1.2 change (vanilla item definitions list only
 *   their own materials), reported per model.
 * - The armour material overrides. 26.1.2 keys palette overrides by equipment asset; only an override map the port proves
 *   empty is carried (as the empty asset map), anything else fails closed.
 */
internal class Neo2612TrimMaterials {
    /** One trim material of this project, from its 1.21.1 JSON (`data/<namespace>/trim_material/<path>.json`). */
    class Material(val id: String, val file: Path, val index: Float, val ingredient: String)

    private val notes = linkedSetOf<String>()
    fun notes(): List<ReportNote> = notes.map { ReportNote(SECTION, it) }

    // ---- Resources --------------------------------------------------------------------------------------------------

    /**
     * This project's 1.21.1 trim materials, read from disk (before this pass rewrites any of them). Every file must hold the
     * 1.21.1 codec's fields only (TrimMaterial.java:25-35) and no material may be defined twice.
     */
    fun materials(roots: List<Path>): Map<String, Material> {
        val found = linkedMapOf<String, Material>()
        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            Files.list(data).use { namespaces -> namespaces.filter { it.isDirectory() }.sorted().toList() }.forEach { namespace ->
                val folder = namespace.resolve("trim_material")
                if (!folder.isDirectory()) return@forEach
                Files.walk(folder).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }.forEach { file ->
                    val id = namespace.name + ":" + folder.relativize(file).toString().replace('\\', '/').removeSuffix(".json")
                    val content = Json.parseToJsonElement(file.readText()).jsonObject
                    require(content.keys.all { it in FIELDS_1211 }) {
                        "Trim material $id ($file) has fields outside the 1.21.1 codec (${content.keys - FIELDS_1211}): it needs its own 26.1.2 contract"
                    }
                    val index = content["item_model_index"]?.jsonPrimitive?.floatOrNull
                    val ingredient = content["ingredient"]?.jsonPrimitive?.contentOrNull
                    require(index != null && index.isFinite() && ingredient != null && content["asset_name"] != null && content["description"] != null) {
                        "Trim material $id ($file) is not a 1.21.1 trim material (asset_name, ingredient, item_model_index and description are required)"
                    }
                    require((content["override_armor_materials"]?.jsonObject?.isEmpty() ?: true)) {
                        "Trim material $id ($file) overrides armour materials (${content["override_armor_materials"]}): 26.1.2 keys palette overrides by " +
                            "equipment asset (MaterialAssetGroup), and the port proves no armour material id of a data file to an equipment asset"
                    }
                    require(id !in found) { "Trim material $id is defined twice (${found.getValue(id).file} and $file)" }
                    // TrimMaterial is a record in both versions: 1.21.1 equality compared all five components, 26.1.2 compares the
                    // asset group and description. A distinct asset name keeps two materials unequal in both (smc counts materials
                    // in a HashSet<TrimMaterial>).
                    val asset = content["asset_name"]!!.jsonPrimitive.content
                    require(asset !in VANILLA_ASSET_NAMES && found.values.none { assetName(it.file) == asset }) {
                        "Trim material $id ($file) shares the asset name $asset with another trim material: 26.1.2 TrimMaterial equality " +
                            "(asset group and description) could hold where 1.21.1 equality (all five record components) did not"
                    }
                    found[id] = Material(id, file, index, if (':' in ingredient) ingredient else "minecraft:$ingredient")
                }
            }
        }
        val byIngredient = found.values.groupBy { it.ingredient }.filterValues { it.size > 1 }
        require(byIngredient.isEmpty()) {
            "Trim materials ${byIngredient.values.first().joinToString { it.id }} share the ingredient ${byIngredient.keys.first()}: 1.21.1 used the first in " +
                "registry order, a 26.1.2 item names one material"
        }
        found.values.firstOrNull { it.ingredient.startsWith("minecraft:") }?.let { material ->
            throw IllegalArgumentException("Trim material ${material.id} uses the vanilla item ${material.ingredient}: 1.21.1 matched vanilla materials " +
                "first, a 26.1.2 item carries one provides_trim_material component, so the vanilla item's own component would decide")
        }
        return found
    }

    private fun assetName(file: Path): String? = Json.parseToJsonElement(file.readText()).jsonObject["asset_name"]?.jsonPrimitive?.contentOrNull

    /**
     * This project's 1.21.1 trim patterns (`data/<namespace>/trim_pattern/<path>.json`) keep 1.21.1 record equality in 26.1.2:
     * 1.21.1 TrimPattern(assetId, templateItem, description, decal) compared all four, 26.1.2 TrimPattern(assetId, description,
     * decal) three (TrimPattern.java, sha256 5faecad7). A distinct asset id keeps two patterns unequal in both.
     */
    fun checkPatterns(roots: List<Path>): Set<String> {
        val seen = linkedMapOf<String, Path>()
        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            Files.list(data).use { namespaces -> namespaces.filter { it.isDirectory() }.sorted().toList() }.forEach { namespace ->
                val folder = namespace.resolve("trim_pattern")
                if (!folder.isDirectory()) return@forEach
                Files.walk(folder).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }.forEach { file ->
                    val asset = Json.parseToJsonElement(file.readText()).jsonObject["asset_id"]?.jsonPrimitive?.contentOrNull
                        ?: throw IllegalArgumentException("Trim pattern $file has no asset_id, which both codecs require")
                    val id = if (':' in asset) asset else "minecraft:$asset"
                    require(id.removePrefix("minecraft:") !in VANILLA_PATTERNS_1211 && id !in seen) {
                        "Trim pattern $file shares the asset id $id with ${seen[id] ?: "a vanilla pattern"}: 26.1.2 TrimPattern equality (asset id, " +
                            "description, decal) could hold where 1.21.1 equality (with the template item) did not"
                    }
                    seen[id] = file
                }
            }
        }
        return seen.keys
    }

    /** The 26.1.2 form of one 1.21.1 trim material JSON: asset name and description (MaterialAssetGroup.MAP_CODEC, TrimMaterial.DIRECT_CODEC). */
    fun migrated(file: Path): JsonObject {
        val content = Json.parseToJsonElement(file.readText()).jsonObject
        return JsonObject(content.filterKeys { it == "asset_name" || it == "description" })
    }

    /**
     * The 26.1.2 item model replacing the 1.21.1 `trim_type` [overrides] of [model], or null when they are not all single
     * `trim_type` predicates. [base] is the reference to the model itself, [reference] builds the reference to another model.
     */
    fun select(id: String, model: Path, overrides: List<JsonObject>, base: JsonObject, materials: Map<String, Material>, reference: (String) -> JsonObject): JsonObject? {
        if (overrides.isEmpty()) return null
        val parsed = overrides.map { override ->
            val predicates = override["predicate"] as? JsonObject ?: return null
            if (predicates.size != 1) return null
            val (key, value) = predicates.entries.single()
            if ((if (':' in key) key else "minecraft:$key") != TRIM_TYPE) return null
            val threshold = (value as? JsonPrimitive)?.floatOrNull ?: return null
            val target = (override["model"] as? JsonPrimitive)?.contentOrNull ?: return null
            require(threshold.isFinite()) { "Non-finite trim_type threshold in $model" }
            threshold to (if (':' in target) target else "minecraft:$target")
        }
        val self = base["model"]?.jsonPrimitive?.content
        // ItemOverrides.java:70-73: an override naming the base model bakes to null and draws the base.
        fun chosen(value: Float): String? = parsed.lastOrNull { it.first <= value }?.second?.takeIf { it != self }
        val known = VANILLA_1211 + materials.mapValues { it.value.index }
        val cases = linkedMapOf<String, MutableList<String>>()
        for ((material, index) in known) {
            val picked = chosen(index.coerceIn(0f, 1f)) ?: continue
            cases.getOrPut(picked) { mutableListOf() }.add(material)
        }
        val fallback = chosen(0f)?.let(reference) ?: base
        if (fallback !== base) notes += "$id: 1.21.1 drew ${chosen(0f)} for an untrimmed stack (trim_type 0); the 26.1.2 fallback keeps it"
        notes += "$id: 1.21.1 trim_type overrides became a select on " +
            "minecraft:trim_material over the 1.21.1 vanilla materials and ${materials.keys.sorted().ifEmpty { listOf("no mod material") }.joinToString()}; " +
            "trim materials of other mods and inline (unregistered) materials draw the fallback (platform-wide 26.1.2 change: the vanilla " +
            "trim_material property answers a registered key only, TrimMaterialProperty.java, and vanilla item definitions list only vanilla " +
            "materials), and 26.1.2's resin, which 1.21.1 lacked, draws it too"
        return buildJsonObject {
            put("type", "minecraft:select")
            put("property", "minecraft:trim_material")
            putJsonArray("cases") {
                for ((target, whens) in cases) add(buildJsonObject {
                    if (whens.size == 1) put("when", whens.single()) else putJsonArray("when") { whens.forEach { add(it) } }
                    put("model", reference(target))
                })
            }
            put("fallback", fallback)
        }
    }

    /**
     * A project `minecraft:armor_trims` atlas with the 1.21.1 trim pattern sprites renamed, or null when it names none. 1.21.1 drew
     * worn trims from `trims/models/armor/<pattern>` and `<pattern>_leggings`; 26.1.2 ArmorTrim#layerAssetId draws
     * `trims/entity/humanoid/<pattern>` and `trims/entity/humanoid_leggings/<pattern>` (EquipmentClientInfo.LayerType trim prefixes).
     * The textures of every 1.21.1 vanilla pattern are pixel-identical (RGBA) between the 1.21.1 (sha256 499f6897) and 26.1.2
     * (sha256 b1b31585) client jars, with no .mcmeta in either, so a paletted permutation of them yields the same sprites under the
     * 26.1.2 names. A sprite of this project's namespace is drawn by vanilla only when it is one of the project's own trim patterns
     * ([patterns], `<namespace>:<pattern>` asset ids): 1.21.1 vanilla drew `<ns>:trims/models/armor/<pattern>[_leggings]_<suffix>`,
     * 26.1.2 vanilla draws `<ns>:trims/entity/humanoid[_leggings]/<pattern>_<suffix>`. Such a sprite keeps its 1.21.1 entry (project
     * code may name it) and gains the 26.1.2 one, whose texture is a byte copy of the project's 1.21.1 texture (paletted permutations
     * read no .mcmeta in either version). Any other sprite of the project is named only by project code, which keeps its id: it
     * stays. A pattern sprite of another namespace, or of no 1.21.1 vanilla pattern, fails closed. Null when nothing changes; else
     * the migrated atlas and the texture copies (target file -> bytes).
     */
    fun atlas(file: Path, read: (Path) -> String, roots: List<Path> = emptyList(), patterns: Set<String> = emptySet(),
              namespaces: Set<String> = emptySet()): Pair<JsonObject, Map<Path, ByteArray>>? {
        val content = Json.parseToJsonElement(read(file)).jsonObject
        val sources = content["sources"]?.jsonArray ?: return null
        var changed = false
        val copies = linkedMapOf<Path, ByteArray>()
        val migrated = sources.map { source ->
            val entry = source as? JsonObject ?: return@map source
            val type = entry["type"]?.jsonPrimitive?.contentOrNull
            if (type != "paletted_permutations" && type != "minecraft:paletted_permutations") return@map source
            val textures = entry["textures"]?.jsonArray ?: return@map source
            JsonObject(entry + ("textures" to JsonArray(textures.flatMap { texture ->
                val id = texture.jsonPrimitive.content
                val namespace = if (':' in id) id.substringBefore(':') else "minecraft"
                val path = id.substringAfter(':')
                if (!path.startsWith(LEGACY_TRIM_SPRITES)) return@flatMap listOf(texture)
                val name = path.removePrefix(LEGACY_TRIM_SPRITES)
                if (namespace != "minecraft") {
                    require(namespace in namespaces) {
                        "Armour trim atlas $file names $id: 26.1.2 draws trim patterns from trims/entity/humanoid[_leggings], and the texture belongs to another namespace"
                    }
                    val asPattern = "$namespace:$name" in patterns
                    val asLeggings = name.endsWith("_leggings") && "$namespace:${name.removeSuffix("_leggings")}" in patterns
                    require(!(asPattern && asLeggings)) { "Armour trim atlas $file names $id, which is both a pattern sprite and another pattern's leggings sprite" }
                    // Named only by project code (e.g. a mixin returning its own sprite id): the 1.21.1 entry stays as it is.
                    if (!asPattern && !asLeggings) return@flatMap listOf(texture)
                    val pattern = if (asLeggings) name.removeSuffix("_leggings") else name
                    val target = "trims/entity/" + (if (asLeggings) "humanoid_leggings/" else "humanoid/") + pattern
                    val source = roots.map { it.resolve("assets/$namespace/textures/$path.png") }.firstOrNull { it.isRegularFile() }
                        ?: throw IllegalArgumentException("Armour trim atlas $file names $id, whose texture is no file of this project")
                    val existing = roots.map { it.resolve("assets/$namespace/textures/$target.png") }.firstOrNull { it.isRegularFile() }
                    require(existing == null || existing.readBytes().contentEquals(source.readBytes())) {
                        "Armour trim atlas $file: the 26.1.2 texture $existing of pattern $namespace:$pattern already exists with other bytes than $source"
                    }
                    if (existing == null) {
                        val root = roots.first { source.startsWith(it) }
                        copies[root.resolve("assets/$namespace/textures/$target.png")] = source.readBytes()
                    }
                    changed = true
                    return@flatMap listOf(texture, JsonPrimitive("$namespace:$target"))
                }
                val leggings = name.endsWith("_leggings")
                val pattern = name.removeSuffix("_leggings")
                require(pattern in VANILLA_PATTERNS_1211) { "Armour trim atlas $file names $id, which is no 1.21.1 vanilla trim pattern sprite" }
                changed = true
                listOf(JsonPrimitive((if (':' in id) "minecraft:" else "") + "trims/entity/" + (if (leggings) "humanoid_leggings/" else "humanoid/") + pattern))
            })))
        }
        if (!changed) return null
        notes += "${file.fileName}: 1.21.1 trim pattern sprites trims/models/armor/<pattern>[_leggings] became trims/entity/humanoid[_leggings]/<pattern> " +
            "(vanilla patterns: pixel-identical in both client jars" + (if (copies.isEmpty()) ")" else "; this project's patterns keep their 1.21.1 entry " +
            "and gain the 26.1.2 one from a byte copy of their texture: ${copies.keys.map { it.fileName.toString() }.sorted().joinToString()})")
        return JsonObject(content + ("sources" to JsonArray(migrated))) to copies
    }

    /** One paletted source of a project's 1.21.1 blocks atlas that 26.1.2 draws from its items atlas, with the sprite ids it adds. */
    class ItemAtlasSource(val source: JsonObject, val sprites: Set<String>, val textures: List<String>, val users: List<String>)

    /**
     * The paletted_permutations sources of the project's 1.21.1 blocks atlas definition in [root] that 26.1.2 draws from its items
     * atlas, and the sources that stay. [roots] are all resource roots of the project, [read] the current text of a file.
     *
     * The 1.21.1 blocks atlas stitched the item textures too: the client jar (sha256 499f6897) assets/minecraft/atlases/blocks.json
     * lists the `item/` directory and the paletted `trims/items/<piece>_trim` permutations. 26.1.2 moved both to the items atlas: its
     * client jar (sha256 b1b31585) assets/minecraft/atlases/items.json holds them, blocks.json keeps block/, entity/conduit/ and two
     * singles (AtlasManager.java:36-37: blocks and items are separate atlases, AtlasIds.ITEMS = minecraft:items). A 26.1.2 model
     * texture resolves in the blocks atlas, then in the items atlas (NeoForge's ModelManager material baker, MC-307221 fix), and an
     * item model whose quads span two atlases does not bake (CuboidItemModelWrapper#validateAtlasUsage, "Multiple atlases used in
     * model"). So a project source whose sprites only item models draw, each beside `item/` textures (which only the 26.1.2 items
     * atlas stitches), keeps drawing in 26.1.2 only from the items atlas, where vanilla moved its own item trim permutations.
     * PalettedPermutations is the same algorithm in both versions (26.1.2 adds `separator`, default "_"), and the vanilla palettes
     * are RGBA-equal in both client jars, so the moved sprites keep their ids and pixels. A source no project model draws stays.
     * Anything else that could tell the two placements apart fails closed.
     */
    fun itemAtlasPlan(root: Path, roots: List<Path>, read: (Path) -> String): Pair<List<ItemAtlasSource>, List<JsonElement>>? {
        val file = root.resolve(BLOCKS_ATLAS)
        if (!file.isRegularFile()) return null
        val sources = Json.parseToJsonElement(read(file)).jsonObject["sources"]?.jsonArray ?: return null
        val paletted = sources.filter { typeOf(it) == "minecraft:paletted_permutations" }
        if (paletted.isEmpty()) return null
        val models = projectModels(roots, read)
        val blockStateModels = blockStateModels(roots, read)
        val moved = mutableListOf<ItemAtlasSource>()
        val kept = mutableListOf<JsonElement>()
        for (element in sources) {
            if (typeOf(element) != "minecraft:paletted_permutations") { kept += element; continue }
            val source = element.jsonObject
            require(source.keys == setOf("type", "textures", "palette_key", "permutations")) {
                "Blocks atlas source of $file with ${source.keys} has no proven equal 26.1.2 reading (only 1.21.1 paletted_permutations sources are proven)"
            }
            val textures = source.getValue("textures").jsonArray.map { normalized(it.jsonPrimitive.content) }
            val sprites = textures.flatMap { texture -> source.getValue("permutations").jsonObject.keys.map { "${texture}_$it" } }.toSet()
            val users = models.filter { (_, model) -> model.textures.any { it in sprites } }.keys.sorted()
            if (users.isEmpty()) { kept += element; continue }
            for (user in users) {
                val model = models.getValue(user)
                val others = model.textures - sprites
                require(user.substringAfter(':').startsWith("item/") && user !in blockStateModels && models.values.none { it.parent == user } &&
                    others.isNotEmpty() && others.all { it.substringAfter(':').startsWith("item/") }) {
                    "Blocks atlas sprites ${sprites.sorted().take(3)}.. of $file are drawn by $user (textures ${model.textures.sorted()}), which is no item " +
                        "model drawing them beside item/ textures only (no block state or child model names it): 26.1.2 splits the 1.21.1 blocks atlas " +
                        "into blocks and items, and no single placement is proven for it"
                }
            }
            for (palette in listOf(source.getValue("palette_key")) + source.getValue("permutations").jsonObject.values) {
                val id = normalized(palette.jsonPrimitive.content)
                val own = roots.any { it.resolve("assets/${id.substringBefore(':')}/textures/${id.substringAfter(':')}.png").isRegularFile() }
                require(own || id.startsWith("minecraft:trims/color_palettes/") && id.removePrefix("minecraft:trims/color_palettes/") in VERIFIED_PALETTES) {
                    "Blocks atlas source of $file uses the palette $id, which is neither a project texture nor a vanilla palette proven RGBA-equal"
                }
            }
            moved += ItemAtlasSource(source, sprites, textures, users)
        }
        if (moved.isEmpty()) return null
        // Nothing else of the project may add, remove or shadow the moved sprite ids in either atlas.
        val items = root.resolve(ITEMS_ATLAS)
        val itemSources = if (items.isRegularFile()) Json.parseToJsonElement(read(items)).jsonObject["sources"]?.jsonArray
            ?: throw IllegalArgumentException("$items has no sources list") else JsonArray(emptyList())
        val movedSprites = moved.flatMap { it.sprites }.toSet()
        for ((where, other) in kept.map { file to it } + itemSources.map { items to it }) {
            when (val type = typeOf(other)) {
                "minecraft:directory" -> {
                    val folder = other.jsonObject["source"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Directory source of $where has no source")
                    val prefix = other.jsonObject["prefix"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Directory source of $where has no prefix")
                    require(where == items || !prefix.startsWith("item/") && !folder.trimEnd('/').let { it == "item" || it.startsWith("item/") }) {
                        "$where stitches the item/ textures into the blocks atlas, where 26.1.2 would draw them beside the moved sprites"
                    }
                    val added = directoryIds(roots, folder, prefix)
                    require(added.none { it in movedSprites }) { "Directory source of $where adds the moved sprite ids ${added.filter { it in movedSprites }}" }
                }
                "minecraft:single" -> {
                    val sprite = other.jsonObject["sprite"] ?: other.jsonObject["resource"]
                    require(sprite == null || normalized(sprite.jsonPrimitive.content) !in movedSprites) { "Single source of $where adds a moved sprite id ($sprite)" }
                }
                "minecraft:paletted_permutations" -> {
                    val textures = other.jsonObject["textures"]?.jsonArray.orEmpty().map { normalized(it.jsonPrimitive.content) }
                    val added = textures.flatMap { texture -> other.jsonObject["permutations"]?.jsonObject?.keys.orEmpty().map { "${texture}_$it" } }
                    require(added.none { it in movedSprites }) { "Paletted source of $where adds the moved sprite ids ${added.filter { it in movedSprites }}" }
                }
                else -> throw IllegalArgumentException("$where has a $type source, which could remove or shadow the moved item sprites; no placement is proven")
            }
        }
        return moved to kept
    }

    /** The files [itemAtlasPlan] writes for [root]: the blocks atlas without the moved sources, the items atlas with them appended. */
    fun itemAtlas(root: Path, roots: List<Path>, read: (Path) -> String): Map<Path, String> {
        val (moved, kept) = itemAtlasPlan(root, roots, read) ?: return emptyMap()
        val blocks = root.resolve(BLOCKS_ATLAS)
        val items = root.resolve(ITEMS_ATLAS)
        val pretty = Json { prettyPrint = true }
        val blocksDocument = Json.parseToJsonElement(read(blocks)).jsonObject
        val itemsDocument = if (items.isRegularFile()) Json.parseToJsonElement(read(items)).jsonObject else JsonObject(emptyMap())
        val itemSources = itemsDocument["sources"]?.jsonArray.orEmpty()
        for (source in moved) notes += "${BLOCKS_ATLAS}: the paletted item sprites of ${source.textures} (drawn by ${source.users.size} item model(s), e.g. " +
            "${source.users.first()}) moved to $ITEMS_ATLAS, where 26.1.2 stitches item textures (1.21.1 stitched them into the blocks atlas); like " +
            "every 26.1.2 item texture they are drawn from the items atlas, which 26.1.2 builds without mipmaps (platform-wide)"
        return linkedMapOf(
            blocks to pretty.encodeToString(JsonObject.serializer(), JsonObject(blocksDocument + ("sources" to JsonArray(kept)))) + "\n",
            items to pretty.encodeToString(JsonObject.serializer(), JsonObject(itemsDocument + ("sources" to JsonArray(itemSources + moved.map { it.source })))) + "\n")
    }

    private class ProjectModel(val textures: Set<String>, val parent: String?)

    /** Every model of the project's resources: its direct texture ids (slot references excluded) and its parent. */
    private fun projectModels(roots: List<Path>, read: (Path) -> String): Map<String, ProjectModel> {
        val found = linkedMapOf<String, ProjectModel>()
        for (root in roots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            Files.list(assets).use { namespaces -> namespaces.filter { it.isDirectory() }.sorted().toList() }.forEach { namespace ->
                val folder = namespace.resolve("models")
                if (!folder.isDirectory()) return@forEach
                Files.walk(folder).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }.forEach { file ->
                    val id = namespace.name + ":" + folder.relativize(file).toString().replace('\\', '/').removeSuffix(".json")
                    val content = Json.parseToJsonElement(read(file)).jsonObject
                    val textures = (content["textures"] as? JsonObject)?.values.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        .filter { !it.startsWith("#") }.map(::normalized).toSet()
                    found[id] = ProjectModel(textures, content["parent"]?.jsonPrimitive?.contentOrNull?.let(::normalized))
                }
            }
        }
        return found
    }

    /** Model ids the project's block state definitions name (variants and multipart, at any depth). */
    private fun blockStateModels(roots: List<Path>, read: (Path) -> String): Set<String> {
        val found = linkedSetOf<String>()
        fun collect(element: JsonElement) {
            when (element) {
                is JsonObject -> element.forEach { (key, value) -> if (key == "model" && value is JsonPrimitive) found += normalized(value.content) else collect(value) }
                is JsonArray -> element.forEach(::collect)
                else -> {}
            }
        }
        for (root in roots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            Files.list(assets).use { namespaces -> namespaces.filter { it.isDirectory() }.sorted().toList() }.forEach { namespace ->
                val folder = namespace.resolve("blockstates")
                if (folder.isDirectory()) Files.walk(folder).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }
                    .forEach { collect(Json.parseToJsonElement(read(it))) }
            }
        }
        return found
    }

    /** Sprite ids a directory source adds from the project's own textures (every namespace, as SpriteSources' lister does). */
    private fun directoryIds(roots: List<Path>, folder: String, prefix: String): Set<String> = roots.flatMap { root ->
        val assets = root.resolve("assets")
        if (!assets.isDirectory()) emptyList() else Files.list(assets).use { namespaces -> namespaces.filter { it.isDirectory() }.toList() }.flatMap { namespace ->
            val textures = namespace.resolve("textures").resolve(folder)
            if (!textures.isDirectory()) emptyList() else Files.walk(textures).use { files ->
                files.filter { it.isRegularFile() && it.extension == "png" }.map { namespace.name + ":" + prefix + textures.relativize(it).toString().replace('\\', '/').removeSuffix(".png") }.toList()
            }
        }
    }.toSet()

    private fun typeOf(source: JsonElement): String? = (source as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull?.let(::normalized)
    private fun normalized(id: String): String = if (':' in id) id else "minecraft:$id"

    /**
     * Lead decision (datagen round 7, vanilla armour icons): the generated client mixin LegacyTrimMaterialCasesMixin gives the vanilla
     * trim_material selects a case for each of this project's materials they lack, drawing the vanilla material 1.21.1's index rule
     * picked (template KDoc; scratch evidence dg7_vanilla_cases.py: 25 items x 10 materials equal); null without a trim material.
     */
    fun casesMixin(materials: Map<String, Material>): Neo2612GeneratedMixins.Mixin? {
        if (materials.isEmpty()) return null
        require(materials.size <= 10) { "More than ten trim materials need Map.ofEntries in $CASES_MIXIN" }
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$CASES_MIXIN.java.template")) { "Missing $CASES_MIXIN template" }
            .bufferedReader().use { it.readText() }
        val entries = materials.values.joinToString(",\n        ") { "Identifier.parse(\"${it.id}\"), ${it.index}F" }
        notes += "vanilla armour icons: $CASES_MIXIN (client) gives each vanilla trim_material select a case for ${materials.keys.sorted().joinToString()}, " +
            "drawing the vanilla material 1.21.1's item_model_index rule picked (the model of the largest vanilla index not above the material's; the " +
            "untrimmed fallback below 0.1); for the 25 vanilla trimmable items the 26.1.2 case models equal the 1.21.1 picks in parent, textures and pixels"
        return Neo2612GeneratedMixins.Mixin(CASES_MIXIN, template.replace("@ENTRIES@", entries), "net.minecraft.client.renderer.item.SelectItemModel\$UnbakedSwitch",
            "net/minecraft/client/renderer/item/SelectItemModel.java", SELECT_ITEM_MODEL_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = RULE)
    }

    /** The generated ingredient listener (path relative to the project, content), or null when the project defines no trim material. */
    fun generated(project: Path, materials: Map<String, Material>): Pair<Path, String>? {
        if (materials.isEmpty()) return null
        val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) { "Trim material ingredients need a literal owning mod_id" }
        val pkg = "com.modporter.generated.$modId.v2612.item"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyTrimMaterialIngredients.java.template")).bufferedReader().use { it.readText() }
        val entries = materials.values.joinToString(",\n        ") { "Identifier.parse(\"${it.ingredient}\"), material(\"${it.id}\")" }
        require(materials.size <= 10) { "More than ten trim materials need Map.ofEntries in LegacyTrimMaterialIngredients" }
        materials.values.forEach { notes += "${it.id}: its 1.21.1 ingredient ${it.ingredient} gets the 26.1.2 provides_trim_material component (LegacyTrimMaterialIngredients)" }
        val file = project.resolve("src/main/java/" + pkg.replace('.', '/') + "/LegacyTrimMaterialIngredients.java")
        return file to template.replace("@PACKAGE@", pkg).replace("@MODID@", modId).replace("@ENTRIES@", entries)
    }

    // ---- Source -----------------------------------------------------------------------------------------------------

    private val failures = mutableListOf<String>()
    fun errors(): List<String> = failures.distinct()
    // Sites by source position: the datagen family analyses its own parse of the sources, the API pass rewrites another one.
    private val creates = HashSet<String>()
    private val constructions = HashSet<String>()
    private val parameters = HashSet<String>()
    private val ownedTypes = HashSet<String>()

    private fun key(node: Node): String = node.findCompilationUnit().map { unit ->
        unit.packageDeclaration.map { it.nameAsString }.orElse("") + ":" + (unit.types.firstOrNull()?.nameAsString ?: "")
    }.orElse("") + "@" + node.range.map { "${it.begin.line}:${it.begin.column}-${it.end.line}:${it.end.column}" }.orElse("?") + "#" + node.javaClass.simpleName

    /** Whether [node] lies inside a type this rule rewrites (the armour family leaves those to it). */
    fun owns(node: Node): Boolean = ownedTypes.isNotEmpty() && generateSequence(node) { it.parentNode.orElse(null) }.any { key(it) in ownedTypes }

    fun analyze(units: List<CompilationUnit>, types: TypeSolver, project: Path? = null) {
        fun owner(call: MethodCallExpr): String? = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
        // Item sprites the project's blocks atlas stitched that the resource pass moves to the 26.1.2 items atlas: source code may
        // name them only as a model builder's texture (whose JSON output the move covers); a code lookup of them fails closed.
        val movedTextures = project?.let { root ->
            val roots = listOf(root.resolve("src/main/resources"), root.resolve("src/generated/resources")) + Neo2612CarriedOutputs.roots(root)
            roots.flatMap { resources -> runCatching { itemAtlasPlan(resources, roots) { it.readText() }?.first.orEmpty() }.getOrDefault(emptyList()) }
                .flatMap { it.textures }.map { it.substringAfter(':') }
        }.orEmpty()
        for (unit in units) {
            if (movedTextures.isNotEmpty()) for (literal in unit.findAll(com.github.javaparser.ast.expr.StringLiteralExpr::class.java)) {
                val named = movedTextures.firstOrNull { literal.value.contains(it) } ?: continue
                val texture = generateSequence<Node>(literal) { it.parentNode.orElse(null) }.filterIsInstance<MethodCallExpr>().firstOrNull { call ->
                    call.nameAsString == "texture" && call.arguments.size == 2 && call.getArgument(1).let { it === literal || it.isAncestorOf(literal) }
                }
                if (texture == null) failures += "`${literal}` (${where(literal)}) names the item sprite $named, which 26.1.2 stitches into the items atlas " +
                    "instead of the 1.21.1 blocks atlas: only a model builder's texture slot is proven to follow it"
            }
            trimTypeMembers(unit, types)
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "create" && call.arguments.size == 5) {
                    val declaring = owner(call)
                    if (declaring == TRIM_MATERIAL_1211) {
                        try { check(call, call.arguments, CREATE, types); creates += key(call) } catch (failure: IllegalArgumentException) { failures += failure.message ?: "TrimMaterial#create" }
                    } else if (declaring == null && call.scope.map { it.toString() in setOf("TrimMaterial", TRIM_MATERIAL_1211) }.orElse(false)) {
                        failures += "Unresolved 1.21.1 TrimMaterial#create `$call` (${where(call)}) has no proven 26.1.2 transport"
                    }
                } else if (call.nameAsString in RECORD_MEMBERS && call.arguments.isEmpty() && owner(call) == TRIM_MATERIAL_1211) {
                    failures += "1.21.1 TrimMaterial#${call.nameAsString} `$call` (${where(call)}) has no 26.1.2 counterpart: 26.1.2 TrimMaterial holds only " +
                        "its MaterialAssetGroup and description (the ingredient is the item's provides_trim_material component, the item model index is gone)"
                }
            }
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != TRIM_MATERIAL_1211) continue
                // The canonical constructor (assetName, ingredient, itemModelIndex, overrideArmorMaterials, description).
                if (creation.arguments.size != 5 || creation.anonymousClassBody.isPresent) {
                    failures += "1.21.1 `new TrimMaterial(..)` (${where(creation)}) is not the canonical record constructor"
                    continue
                }
                try { check(creation, creation.arguments, CANONICAL, types); constructions += key(creation) } catch (failure: IllegalArgumentException) {
                    failures += failure.message ?: "new TrimMaterial"
                }
            }
        }
    }

    /**
     * Members of the renamed 1.21.1 trim types (api-types.json: armortrim.{ArmorTrim, TrimMaterial, TrimMaterials, TrimPattern,
     * TrimPatterns} -> equipment.trim) whose 26.1.2 namesake differs. Kept with the same meaning: ArmorTrim(material, pattern),
     * material(), pattern(); TrimMaterial#description(); TrimPattern#assetId()/description()/decal()/copyWithStyle(..); the
     * TrimMaterials/TrimPatterns registry keys (same names and ids). Members 26.1.2 dropped do not compile (target compile gate);
     * the codecs and vanilla bootstraps keep a name with another meaning and fail closed here. The class names themselves moved
     * (platform-wide), so Object#toString of a 1.21.1 ArmorTrim, a class name with an identity hash, has no 26.1.2 counterpart in
     * vanilla either; 1.21.1 ArmorTrim equality also compared show_in_tooltip, state 26.1.2 moved to the tooltip_display component
     * (platform-wide), and agrees otherwise. ArmorTrim#innerTexture/outerTexture and project ArmorTrim mixins are the armour
     * family's (Neo2612ArmorMaterials).
     */
    private fun trimTypeMembers(unit: CompilationUnit, types: TypeSolver) {
        val changed = mapOf(
            TRIM_1211 to mapOf("CODEC" to "1.21.1 encoded show_in_tooltip, 26.1.2 has no such field (tooltips moved to the tooltip_display component)"),
            TRIM_MATERIAL_1211 to mapOf("DIRECT_CODEC" to "1.21.1 read ingredient and item_model_index, 26.1.2 reads a MaterialAssetGroup",
                "CODEC" to "an inline 1.21.1 material has another shape than a 26.1.2 one"),
            TRIM_PATTERN_1211 to mapOf("DIRECT_CODEC" to "1.21.1 read template_item, 26.1.2 does not", "CODEC" to "an inline 1.21.1 pattern has another shape than a 26.1.2 one"),
            "net.minecraft.world.item.armortrim.TrimMaterials" to mapOf("bootstrap" to "26.1.2 registers another vanilla set (resin)"),
            "net.minecraft.world.item.armortrim.TrimPatterns" to mapOf("bootstrap" to "26.1.2 registers the patterns without template items"))
        // These static members are reachable only by naming their type: an import or qualified name of the 1.21.1 package.
        val packageName = "net.minecraft.world.item.armortrim"
        if (unit.imports.none { it.nameAsString.startsWith(packageName) } && !unit.toString().contains(packageName)) return
        for (imported in unit.imports.filter { it.isStatic && it.nameAsString.startsWith("$packageName.") }) {
            val owner = if (imported.isAsterisk) imported.nameAsString else imported.nameAsString.substringBeforeLast('.')
            val member = if (imported.isAsterisk) null else imported.nameAsString.substringAfterLast('.')
            val why = changed[owner]?.let { members -> if (member == null) members.values.firstOrNull() else members[member] } ?: continue
            failures += "Static import `${imported.nameAsString}${if (imported.isAsterisk) ".*" else ""}` (${where(imported)}) names a 1.21.1 trim member with another 26.1.2 meaning: $why"
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (changed.values.none { access.nameAsString in it }) continue
            val field = runCatching { Neo2612Resolution.field(access, types).takeIf { it.isField }?.asField() }.getOrNull() ?: continue
            val owner = runCatching { field.declaringType().qualifiedName }.getOrNull() ?: continue
            changed[owner]?.get(field.name)?.let { why -> failures += "1.21.1 ${owner.substringAfterLast('.')}.${field.name} `$access` (${where(access)}) has another 26.1.2 meaning: $why" }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (changed.values.none { call.nameAsString in it }) continue
            val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
            changed[owner]?.get(call.nameAsString)?.let { why -> failures += "1.21.1 ${owner.substringAfterLast('.')}#${call.nameAsString} `$call` (${where(call)}) has another 26.1.2 meaning: $why" }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (changed.values.none { reference.identifier in it }) continue
            val owner = runCatching {
                when (val scope = reference.scope) {
                    is com.github.javaparser.ast.expr.TypeExpr -> scope.type.resolve().asReferenceType().qualifiedName
                    // A type named by a (qualified) name parses as a name expression.
                    else -> com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(reference, types)
                        .solveType(scope.toString()).correspondingDeclaration.qualifiedName
                }
            }.getOrNull() ?: continue
            changed[owner]?.get(reference.identifier)?.let { why -> failures += "1.21.1 ${owner.substringAfterLast('.')}::${reference.identifier} (${where(reference)}) has another 26.1.2 meaning: $why" }
        }
    }

    /** Argument positions of one 1.21.1 TrimMaterial factory: TrimMaterial#create or the canonical record constructor. */
    private class Shape(val name: Int, val ingredient: Int, val index: Int, val overrides: Int, val description: Int)

    private fun check(node: Node, arguments: List<Expression>, shape: Shape, types: TypeSolver) {
        val site = "${if (shape === CREATE) "TrimMaterial#create" else "new TrimMaterial"} `$node` (${where(node)})"
        for (index in listOf(shape.ingredient, shape.index)) require(pure(arguments[index])) {
            "$site: 26.1.2 TrimMaterial drops its 1.21.1 ${if (index == shape.ingredient) "ingredient" else "item model index"} argument, and " +
                "`${arguments[index]}` is not proven free of effects"
        }
        val overrides = arguments[shape.overrides]
        if (emptyMapLiteral(overrides, types)) return
        val name = overrides as? NameExpr ?: throw IllegalArgumentException("$site: its armour material overrides `$overrides` are not a map the port proves empty; " +
            "26.1.2 keys palette overrides by equipment asset (MaterialAssetGroup)")
        val parameter = runCatching { name.resolve().toAst().orElse(null) }.getOrNull() as? Parameter
            ?: throw IllegalArgumentException("$site: its armour material overrides `$name` are no parameter whose callers the port can enumerate")
        val method = parameter.parentNode.orElse(null) as? MethodDeclaration
            ?: throw IllegalArgumentException("$site: `$name` is no method parameter")
        val position = method.parameters.indexOf(parameter)
        val unit = method.findCompilationUnit().orElseThrow()
        require(method.isPrivate && !parameter.isVarArgs) { "$site: `${method.nameAsString}` is not private, so callers outside its file may pass armour material holders" }
        require(method.body.map { body -> body.findAll(NameExpr::class.java).count { it.nameAsString == name.nameAsString } == 1 }.orElse(false) &&
            method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == name.nameAsString }) {
            "$site: `${name.nameAsString}` is used elsewhere in ${method.nameAsString}"
        }
        require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == method.nameAsString }) { "$site: `${method.nameAsString}` is referenced as a function" }
        val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: throw IllegalArgumentException("$site: cannot resolve ${method.nameAsString}")
        val callers = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == method.nameAsString && it.arguments.size == method.parameters.size }
        for (caller in callers) {
            val target = runCatching { Neo2612Resolution.method(caller, types).qualifiedSignature }.getOrNull()
                ?: throw IllegalArgumentException("$site: cannot resolve `$caller` (${where(caller)}), which may call ${method.nameAsString}")
            if (target != signature) continue
            require(emptyMapLiteral(caller.getArgument(position), types)) {
                "$site: `$caller` (${where(caller)}) passes armour material overrides `${caller.getArgument(position)}` that the port does not prove empty"
            }
        }
        parameters += key(parameter)
        ownedTypes += key(parameter.type)
    }

    /** `java.util.Map.of()`: the immutable empty map. */
    private fun emptyMapLiteral(expression: Expression, types: TypeSolver): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString != "of" || call.arguments.isNotEmpty()) return false
        return runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == "java.util.Map"
    }

    /** A name, literal, field access or `get()`/`asItem()`/`value()` chain over one: evaluating it has no effect but a possible exception. */
    private fun pure(expression: Expression): Boolean = when (expression) {
        is NameExpr, is LiteralExpr -> true
        is FieldAccessExpr -> pure(expression.scope)
        is EnclosedExpr -> pure(expression.inner)
        is CastExpr -> pure(expression.expression)
        is UnaryExpr -> expression.operator == UnaryExpr.Operator.MINUS && pure(expression.expression)
        is MethodCallExpr -> expression.arguments.isEmpty() && expression.nameAsString in setOf("get", "asItem", "value") && expression.scope.map { pure(it) }.orElse(false)
        else -> false
    }

    fun plan(unit: CompilationUnit, reprints: MutableList<Expression>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        if (creates.isEmpty() && constructions.isEmpty() && parameters.isEmpty()) return emptyList()
        val sites: List<Pair<Expression, Shape>> = unit.findAll(MethodCallExpr::class.java).filter { key(it) in creates }.map { it to CREATE } +
            unit.findAll(ObjectCreationExpr::class.java).filter { key(it) in constructions }.map { it to CANONICAL }
        for ((site, shape) in sites) {
            val replacement = StaticJavaParser.parseExpression<ObjectCreationExpr>(
                "new net.minecraft.world.item.equipment.trim.TrimMaterial(net.minecraft.world.item.equipment.trim.MaterialAssetGroup.create(NAME, OVERRIDES), DESCRIPTION)")
            reprints += replacement
            actions += {
                // The arguments as they stand when this runs: another rule may have replaced a node inside them already.
                val arguments = if (site is MethodCallExpr) site.arguments else (site as ObjectCreationExpr).arguments
                val name = arguments[shape.name]
                val description = arguments[shape.description]
                val overrides = arguments[shape.overrides]
                val placeholder = NullLiteralExpr()
                site.replace(placeholder)
                for ((marker, value) in listOf("NAME" to name, "OVERRIDES" to overrides, "DESCRIPTION" to description)) {
                    replacement.findAll(NameExpr::class.java).first { it.nameAsString == marker }.replace(value)
                }
                placeholder.replace(replacement)
            }
            notes += "${if (shape === CREATE) "TrimMaterial#create" else "new TrimMaterial"} (${where(site)}) became new TrimMaterial(MaterialAssetGroup.create(..), " +
                "description): the ingredient moved to the item's provides_trim_material component, the item model index to the item models' trim_material selects"
        }
        val rewritten = unit.findAll(Parameter::class.java).filter { key(it) in parameters }
        for (parameter in rewritten) {
            actions += { parameter.setType(StaticJavaParser.parseType(EMPTY_OVERRIDES_TYPE)) }
            notes += "${(parameter.parentNode.orElse(null) as? MethodDeclaration)?.nameAsString}(.., ${parameter.nameAsString}) (${where(parameter)}) receives only " +
                "Map.of() and now types it as the 26.1.2 equipment asset override map: no armour material holder is mapped"
        }
        // Imports of the removed 1.21.1 armour material API (and Holder) that no code of the unit names once the types above change.
        if (actions.isNotEmpty()) {
            fun inside(node: Node) = rewritten.any { parameter -> generateSequence(node) { it.parentNode.orElse(null) }.any { it === parameter.type } }
            val used = (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).filter { !inside(it) }.map { it.nameAsString } +
                unit.findAll(NameExpr::class.java).filter { !inside(it) }.map { it.nameAsString }).toSet()
            val removable = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in CLEANED_IMPORTS && it.nameAsString.substringAfterLast('.') !in used }
            if (removable.isNotEmpty()) actions += { removable.forEach { it.remove() } }
        }
        return actions
    }

    private fun where(node: Node): String {
        val unit = node.findCompilationUnit().orElse(null)
        val file = unit?.let { cu -> cu.packageDeclaration.map { it.nameAsString.replace('.', '/') + "/" }.orElse("") +
            (cu.types.firstOrNull()?.nameAsString ?: "?") + ".java" } ?: "?"
        return "$file:${node.begin.map { it.line }.orElse(0)}"
    }

    companion object {
        const val SECTION = "Trim materials"
        const val RULE = "neo2612-trim-material"
        const val TRIM_TYPE = "minecraft:trim_type"
        const val TRIM_MATERIAL_1211 = "net.minecraft.world.item.armortrim.TrimMaterial"
        const val TRIM_PATTERN_1211 = "net.minecraft.world.item.armortrim.TrimPattern"
        const val TRIM_1211 = "net.minecraft.world.item.armortrim.ArmorTrim"
        const val CASES_MIXIN = "LegacyTrimMaterialCasesMixin"
        /** sha256 of net/minecraft/client/renderer/item/SelectItemModel.java in minecraft-patched-26.1.2.126-sources.jar. */
        const val SELECT_ITEM_MODEL_SHA256 = "e8467981801ffd760bab5ed79cb90d52810bd37fc7274e07ee7cc5249a15b28d"
        const val BLOCKS_ATLAS = "assets/minecraft/atlases/blocks.json"
        const val ITEMS_ATLAS = "assets/minecraft/atlases/items.json"
        /** 1.21.1 vanilla trim material asset names (TrimMaterials#bootstrap) and 26.1.2's added resin. */
        val VANILLA_ASSET_NAMES = setOf("quartz", "iron", "netherite", "redstone", "copper", "gold", "emerald", "diamond", "lapis", "amethyst", "resin")
        /**
         * Vanilla trim palettes RGBA-equal in the 1.21.1 (sha256 499f6897) and 26.1.2 (sha256 b1b31585) client jars
         * (assets/minecraft/textures/trims/color_palettes/<name>.png, datagen round 7 pixel comparison).
         */
        val VERIFIED_PALETTES = setOf("trim_palette", "quartz", "iron", "gold", "diamond", "netherite", "redstone", "copper", "emerald", "lapis", "amethyst",
            "iron_darker", "gold_darker", "diamond_darker", "netherite_darker")
        /** TrimMaterial#create(assetName, ingredient, itemModelIndex, description, overrides) (TrimMaterial.java:56). */
        private val CREATE = Shape(0, 1, 2, 4, 3)
        /** `new TrimMaterial(assetName, ingredient, itemModelIndex, overrideArmorMaterials, description)` (TrimMaterial.java:22-24). */
        private val CANONICAL = Shape(0, 1, 2, 3, 4)
        const val EMPTY_OVERRIDES_TYPE ="java.util.Map<net.minecraft.resources.ResourceKey<net.minecraft.world.item.equipment.EquipmentAsset>, String>"
        val RECORD_MEMBERS = setOf("assetName", "ingredient", "itemModelIndex", "overrideArmorMaterials")
        const val LEGACY_TRIM_SPRITES = "trims/models/armor/"
        /** Every trim pattern texture of the 1.21.1 client jar; each is RGBA-equal to its 26.1.2 trims/entity/humanoid[_leggings] counterpart. */
        val VANILLA_PATTERNS_1211 = setOf("bolt", "coast", "dune", "eye", "flow", "host", "raiser", "rib", "sentry", "shaper", "silence", "snout",
            "spire", "tide", "vex", "ward", "wayfinder", "wild")
        /** 1.21.1 imports a rewritten unit may no longer need: the armour material API 26.1.2 removed, and Holder. */
        val CLEANED_IMPORTS = setOf("net.minecraft.world.item.ArmorMaterial", "net.minecraft.world.item.ArmorMaterials", "net.minecraft.core.Holder")
        val FIELDS_1211 = setOf("asset_name", "ingredient", "item_model_index", "override_armor_materials", "description")
        /**
         * 1.21.1 vanilla trim materials and their item model index: TrimMaterials#bootstrap (TrimMaterials.java:33-42, sha256
         * 1edef37c8749fb98 in sourcesAndCompiledWithNeoForge 761b0b1d). Each id is a 26.1.2 vanilla trim material too.
         */
        val VANILLA_1211: Map<String, Float> = linkedMapOf("minecraft:quartz" to 0.1f, "minecraft:iron" to 0.2f, "minecraft:netherite" to 0.3f,
            "minecraft:redstone" to 0.4f, "minecraft:copper" to 0.5f, "minecraft:gold" to 0.6f, "minecraft:emerald" to 0.7f, "minecraft:diamond" to 0.8f,
            "minecraft:lapis" to 0.9f, "minecraft:amethyst" to 1.0f)
    }
}

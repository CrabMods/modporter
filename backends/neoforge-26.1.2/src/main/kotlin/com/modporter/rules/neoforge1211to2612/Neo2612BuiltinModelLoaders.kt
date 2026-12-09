package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Project model JSON of NeoForge 21.1's built-in model loaders and face data (client family, task 5, round 16).
 * 26.1.2 NeoForge registers only `neoforge:empty`, `neoforge:obj` and `neoforge:composite` as model loaders
 * (ClientNeoForgeMod 188-190); a model naming another `neoforge:` loader would silently fail to load.
 *
 * - Face data: 1.21.1 element and face `neoforge_data` (ExtraFaceData color, block_light, sky_light,
 *   ambient_occlusion; BlockElement 91, BlockElementFace 44; FaceBakery 63-67 bakes applyingLightmap(block, sky) and
 *   applyingColor) becomes 26.1.2 ExtraFaceData (color, light_emission, ambient_occlusion; CuboidModelElement 86,
 *   CuboidFace 56; FaceBakery 72-74 and 148). Both versions raise each lightmap component to the face light, so equal
 *   block and sky light is exactly a light emission; unequal lights fail closed. Keys 1.21.1's codec ignored are dropped.
 * - `neoforge:item_layers` (ItemLayerModel 21.1.230) built the vanilla generated layer geometry from layer0.. of its
 *   context with per-layer face data (`neoforge_data.layers`) and render types (`render_types`). 26.1.2 generated item
 *   geometry (ItemModelGenerator, layer0-layer4) reads per-layer face data from a layer texture object
 *   (NeoForgeModelProperties#deserializeItemLayerFaceData) and passes color, light emission and ambient occlusion to
 *   each quad (ItemLayerKey 239-240). The model keeps its parent chain, which must reach the generated root without
 *   elements; the datagen ItemLayerModelBuilder mapping applies: a layer with data or a render type needs its own
 *   texture on this model, an explicit render type must be `minecraft:translucent` on a sprite with translucent texels
 *   (26.1.2 picks the translucent item sheet from the sprite, ItemLayerKey), and layers without one take 26.1.2's choice
 *   with a platform note (1.21.1 drew them translucent like every 1.21.1 generated item; 26.1.2 vanilla items changed alike).
 * - `neoforge:composite` without children reaching mod geometry: 26.1.2's composite bakes every visible child into one
 *   quad collection (CompositeUnbakedModel) without per-child render types or item_render_order, so it is kept only when
 *   every child resolves the composite's own render type hint, no child names a loader and item_render_order is absent or
 *   the children order; any other composite becomes the legacy composite ([Neo2612LegacyGeometryResources]).
 * - `neoforge:empty`: both versions ignore the JSON and bake no quads with the missing particle (EmptyModel): kept.
 * - `neoforge:separate_transforms` and every other 1.21.1 `neoforge:` loader without a 26.1.2 loader fail closed.
 */
class Neo2612BuiltinModelLoaders {
    companion object {
        const val RULE = "neo2612-builtin-model-loaders"
        const val ITEM_LAYERS = "neoforge:item_layers"
        const val SEPARATE_TRANSFORMS = "neoforge:separate_transforms"
        const val COMPOSITE = "neoforge:composite"
        /** 26.1.2 loaders that read the 1.21.1 JSON alike ([COMPOSITE] only under the conditions above). */
        private val KEPT = setOf("neoforge:empty", "neoforge:obj")
        /** Vanilla models whose 1.21.1 and 26.1.2 chains reach builtin/generated without elements (identical JSON in both client jars). */
        private val GENERATED_ROOTS = setOf("minecraft:builtin/generated", "minecraft:item/generated", "minecraft:item/handheld")
        private const val TRANSLUCENT = "minecraft:translucent"
        private val FACE_KEYS = setOf("color", "block_light", "sky_light", "ambient_occlusion")
    }

    /** Report notes by project, once each (the resources pass analyzes and applies the same project). */
    private val notes = mutableMapOf<Path, MutableSet<String>>()
    fun notes(project: Path): List<ReportNote> = notes[project.toAbsolutePath().normalize()].orEmpty().map { ReportNote("Model loaders", it) }
    private fun note(project: Path, text: String) { notes.getOrPut(project.toAbsolutePath().normalize()) { linkedSetOf() } += text }

    private fun int(value: JsonElement?, where: String): Int? = value?.let {
        (it as? JsonPrimitive)?.intOrNull?.takeIf { light -> light in 0..15 } ?: throw IllegalArgumentException("$where: light $it is no 0-15 integer, which 1.21.1 ExtraFaceData rejected")
    }

    /**
     * 1.21.1 ExtraFaceData [data] as 26.1.2 ExtraFaceData, or why it has no exact form. A block face ([element]) is lit
     * from the sub-level smooth light, which 26.1.2 truncates to whole levels before raising it to the emission
     * (LightCoordsUtil#lightCoordsWithEmission), so only 0 and 15 agree (the baked family's ElementBuilder rule); an item
     * layer takes whole-level light and agrees for every equal level (ItemLayerModelBuilder).
     */
    private fun faceData(
        data: JsonElement,
        where: String,
        element: Boolean,
        project: Path? = null,
        mixins: Neo2612GeneratedMixins? = null
    ): JsonObject {
        val obj = data as? JsonObject ?: throw IllegalArgumentException("$where: neoforge_data $data is not the object 1.21.1 ExtraFaceData read")
        val allowLegacy = project != null && Neo2612FaceLightMixins.isRegistered(project, mixins)
        val hasModporter = "modporter_block_light" in obj || "modporter_sky_light" in obj
        val hasLegacy = "block_light" in obj || "sky_light" in obj
        val block: Int
        val sky: Int
        if (hasModporter) {
            require(allowLegacy) { "$where: modporter_block_light/modporter_sky_light requires LegacyQuadLightMixin registration" }
            block = int(obj["modporter_block_light"], where) ?: 0
            sky = int(obj["modporter_sky_light"], where) ?: 0
        } else if (!hasLegacy && "light_emission" in obj) {
            val emission = int(obj["light_emission"], where) ?: 0
            block = emission
            sky = emission
        } else {
            block = int(obj["block_light"], where) ?: 0
            sky = int(obj["sky_light"], where) ?: 0
        }
        val exact = block == sky && (!element || block == 0 || block == 15)
        require(exact || allowLegacy) {
            "$where: block light $block and sky light $sky; 26.1.2 face data has one light_emission raising both lightmap components" +
                (if (element) " after truncating the smooth light to whole levels, so only equal lights of 0 or 15 are exact" else ", so only equal lights are exact")
        }
        return buildJsonObject {
            obj["color"]?.let { put("color", it) }
            if (exact) {
                if (block != 0) put("light_emission", block)
            } else {
                put("modporter_block_light", block)
                put("modporter_sky_light", sky)
                if (project != null) {
                    note(project, "$where: block light $block and sky light $sky kept per component through generated LegacyQuadLightMixin (26.1.2 light_emission truncates smooth light and applies equally to block and sky light)")
                }
            }
            obj["ambient_occlusion"]?.let { put("ambient_occlusion", it) }
        }
    }

    /** [model] (a model object, inline or from a file) with its elements' face data in 26.1.2 form, inline children included. */
    fun migrateFaces(model: JsonObject, where: String, project: Path? = null, mixins: Neo2612GeneratedMixins? = null): JsonObject {
        var result = model
        (model["elements"] as? JsonArray)?.let { elements ->
            result = JsonObject(result + ("elements" to JsonArray(elements.mapIndexed { index, element ->
                val obj = element as? JsonObject ?: return@mapIndexed element
                var migrated = obj
                obj["neoforge_data"]?.let { migrated = JsonObject(migrated + ("neoforge_data" to faceData(it, "$where element $index", true, project, mixins))) }
                (obj["faces"] as? JsonObject)?.let { faces ->
                    migrated = JsonObject(migrated + ("faces" to JsonObject(faces.mapValues { (side, face) ->
                        val data = (face as? JsonObject)?.get("neoforge_data") ?: return@mapValues face
                        JsonObject(face + ("neoforge_data" to faceData(data, "$where element $index face $side", true, project, mixins)))
                    })))
                }
                migrated
            })))
        }
        // Inline models of the built-in parent loaders carry their own elements.
        for (key in listOf("children", "perspectives")) (model[key] as? JsonObject)?.let { inline ->
            result = JsonObject(result + (key to JsonObject(inline.mapValues { (name, child) -> (child as? JsonObject)?.let { migrateFaces(it, "$where $key.$name", project, mixins) } ?: child })))
        }
        (model["base"] as? JsonObject)?.let { result = JsonObject(result + ("base" to migrateFaces(it, "$where base", project, mixins))) }
        return result
    }

    private fun texture(roots: List<Path>, sprite: String): Path? {
        val id = Neo2612LegacyGeometryResources.modelId(sprite)
        return roots.distinct().map { it.resolve("assets/${id.substringBefore(':')}/textures/${id.substringAfter(':')}.png") }.firstOrNull { it.isRegularFile() }
    }

    /** Whether the project texture [sprite] has a texel with alpha strictly between 0 and 255 (26.1.2 NativeImage#computeTransparency). */
    private fun translucent(roots: List<Path>, sprite: String, where: String): Boolean {
        val file = texture(roots, sprite) ?: throw IllegalArgumentException("$where: render type $TRANSLUCENT needs the readable project texture $sprite to prove 26.1.2's sheet choice")
        val image = javax.imageio.ImageIO.read(file.toFile()) ?: throw IllegalArgumentException("$where: cannot read texture $file")
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val alpha = image.getRGB(x, y) ushr 24
            if (alpha != 0 && alpha != 255) return true
        }
        return false
    }

    /** Whether the chain of [id] reaches the generated root before any elements (project models, then [GENERATED_ROOTS]). */
    private fun generated(roots: List<Path>, id: String): Boolean {
        var current: String? = Neo2612LegacyGeometryResources.modelId(id)
        val seen = mutableSetOf<String>()
        while (current != null && seen.add(current)) {
            if (current in GENERATED_ROOTS) return true
            val content = Neo2612LegacyGeometryResources.model(roots, current) ?: return false
            if ("elements" in content) return false
            current = content["parent"]?.jsonPrimitive?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId)
        }
        return false
    }

    /** The 26.1.2 generated item model of the 1.21.1 item_layers [model] ([id]), or why it has none. */
    private fun itemLayers(project: Path, roots: List<Path>, id: String, model: JsonObject, mixins: Neo2612GeneratedMixins? = null): JsonObject {
        val where = "Model $id ($ITEM_LAYERS)"
        require(model["parent"]?.jsonPrimitive?.contentOrNull?.let { generated(roots, it) } == true && "elements" !in model) {
            "$where: its parent chain does not reach the generated item root (${GENERATED_ROOTS.joinToString()}) without elements, so 26.1.2 would not build the generated layer geometry the 1.21.1 loader built"
        }
        val renderTypes = mutableMapOf<Int, String>()
        (model["render_types"] as? JsonObject)?.forEach { (type, layers) ->
            for (layer in (layers as? JsonArray).orEmpty()) {
                val index = (layer as? JsonPrimitive)?.intOrNull ?: throw IllegalArgumentException("$where: render type layer $layer is no integer")
                require(renderTypes.put(index, Neo2612LegacyGeometryResources.modelId(type)) == null) { "$where: layer $index has two render types, which 1.21.1 rejected" }
            }
        }
        val data = (((model["neoforge_data"] as? JsonObject)?.get("layers")) as? JsonObject).orEmpty().mapKeys { (key, _) ->
            key.toIntOrNull() ?: throw IllegalArgumentException("$where: layer data key $key is no layer index")
        }
        val textures = (model["textures"] as? JsonObject).orEmpty().toMutableMap()
        val layers = textures.keys.mapNotNull { Regex("layer(\\d+)").matchEntire(it)?.groupValues?.get(1)?.toInt() }.toSortedSet()
        require(layers.all { it < 5 }) { "$where: layers ${layers.filter { it >= 5 }} lie beyond 26.1.2's generated layers layer0-layer4" }
        for (layer in (renderTypes.keys + data.keys).toSortedSet()) {
            val texture = (textures["layer$layer"] as? JsonPrimitive)?.contentOrNull
            require(texture != null && !texture.startsWith("#")) { "$where: item layer $layer has layer data but no texture of its own on this model" }
            val type = renderTypes[layer]
            var forceTranslucent = false
            if (type != null) {
                require(type == TRANSLUCENT) { "$where: item layer render type $type of layer $layer has no 26.1.2 item model contract" }
                if (!translucent(roots, texture, where)) {
                    require(Neo2612FaceLightMixins.isItemLayerTranslucentRegistered(project, mixins)) {
                        "$where: translucent item layer $layer uses texture $texture without translucent texels, which 26.1.2 draws with the cutout item sheet " +
                            "(the datagen ItemLayerModelBuilder refuses the same)"
                    }
                    forceTranslucent = true
                    note(project, "$where: translucent item layer $layer uses binary-alpha texture $texture with force_translucent=true honored by generated LegacyItemLayerForceTranslucentMixin")
                }
            }
            val face = data[layer]?.let { faceData(it, "$where layer $layer", false, project, mixins) }
            textures["layer$layer"] = if (!forceTranslucent && (face == null || face.isEmpty())) JsonPrimitive(texture) else buildJsonObject {
                put("sprite", texture)
                if (forceTranslucent) put("force_translucent", true)
                if (face != null && face.isNotEmpty()) put("neoforge_data", face)
            }
        }
        val defaults = layers.filter { it !in renderTypes }
        if (defaults.isNotEmpty()) note(project, "$where: layers $defaults had no render type; 1.21.1's loader drew them with the translucent item render type " +
            "(ItemLayerModel: RenderTypeGroup(translucent, ITEM_UNSORTED_TRANSLUCENT)) as 1.21.1 drew every generated item; platform: 26.1.2 generated layers " +
            "take the translucent item sheet only for a sprite with translucent texels and the cutout one otherwise (ItemModelGenerator.ItemLayerKey), as 26.1.2 vanilla items do")
        note(project, "$where: generated item geometry of its own parent chain with the 1.21.1 per-layer face data as 26.1.2 layer materials " +
            "(${(renderTypes.keys + data.keys).toSortedSet().joinToString { "layer$it" }.ifEmpty { "none" }})")
        return JsonObject(model - setOf("loader", "render_types", "neoforge_data") + ("textures" to JsonObject(textures)))
    }

    /** The nearest render_type of [content]'s chain (an inline child with its own parent chain), or null. */
    private fun hint(roots: List<Path>, content: JsonObject): String? =
        content["render_type"]?.jsonPrimitive?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId)
            ?: content["parent"]?.jsonPrimitive?.contentOrNull?.let { Neo2612LegacyGeometryResources.hint(roots, it) }

    /** Why 26.1.2's own composite would not bake [content] (model [id]) as 1.21.1 did, or null when it does. */
    fun compositeDifference(roots: List<Path>, id: String, content: JsonObject): String? {
        val children = content["children"] as? JsonObject ?: return "it has no children object"
        if (children.isEmpty()) return "its children object is empty"
        val own = Neo2612LegacyGeometryResources.hint(roots, id)
        for ((name, child) in children) {
            val obj = child as? JsonObject ?: return "child \"$name\" is no inline model"
            if ("loader" in obj) return "child \"$name\" names a loader"
            val type = hint(roots, obj)
            if (type != own) return "child \"$name\" has render type ${type ?: "none"} and the composite ${own ?: "none"} (26.1.2 bakes all children into one quad collection)"
        }
        val order = content["item_render_order"] ?: return null
        val names = (order as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull }
        return if (names == children.keys.toList()) null else "its item_render_order $order differs from the children order ${children.keys} (26.1.2 renders children in order)"
    }

    /** A model chain as both versions resolve it: its own object, then project parents up to a generated root. */
    private class Chain(val models: List<JsonObject>, val generated: Boolean) {
        /** 1.21.1 BlockModel#getGuiLight and 26.1.2 getTopGuiLight: the nearest gui_light, else the generated root's front, else side. */
        val guiLight: String get() = models.firstNotNullOfOrNull { it["gui_light"]?.jsonPrimitive?.contentOrNull } ?: if (generated) "front" else "side"
        val elements: JsonArray? get() = models.firstNotNullOfOrNull { it["elements"] as? JsonArray }
        /** The texture slot [name] resolved through `#` references (1.21.1 BlockModel#getMaterial), or null when unset. */
        fun texture(name: String, seen: Set<String> = emptySet()): String? {
            if (name in seen) return null
            val value = models.firstNotNullOfOrNull { (it["textures"] as? JsonObject)?.get(name) } ?: return null
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("texture slot $name is $value, not a 1.21.1 texture reference")
            return if (text.startsWith("#")) texture(text.substring(1), seen + name) else Neo2612LegacyGeometryResources.modelId(text)
        }
    }

    /** Project parents take precedence over pinned vanilla roots; unknown vanilla parents and loaders still refuse. */
    private fun chain(roots: List<Path>, model: JsonObject, allowLoader: Boolean = false): Chain? {
        val models = mutableListOf(model)
        var parent = model["parent"]?.jsonPrimitive?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId)
        while (parent != null) {
            if (parent in GENERATED_ROOTS) return Chain(models, true).takeIf { it.elements == null && (allowLoader || models.none { "loader" in it }) }
            val content = Neo2612LegacyGeometryResources.model(roots, parent) ?: Neo2612VanillaModelRoots.lookup(parent) ?: return null
            if (models.size > 64) return null
            models += content
            parent = content["parent"]?.jsonPrimitive?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId)
        }
        return Chain(models, false).takeIf { allowLoader || models.none { "loader" in it } }
    }

    /** The models of a separate_transforms item model's select, by project: model id to the JSON written there. */
    private val selects = mutableMapOf<Path, MutableMap<String, Map<String, JsonObject>>>()

    private val contexts = listOf("none", "thirdperson_lefthand", "thirdperson_righthand", "firstperson_lefthand", "firstperson_righthand", "head", "gui", "ground", "fixed")

    /**
     * The 26.1.2 item definition model of the 1.21.1 `neoforge:separate_transforms` item model [id], or null for any other
     * model. 1.21.1 SeparateTransformsModel (21.1.230) drew each display context with its perspective model (else the base
     * model) and that model's own transform (Baked#applyTransform), lit the GUI by the outer model's gui light (GuiGraphics
     * #renderItem reads the outer model's usesBlockLight) and gave item particles the outer particle, else the base model's,
     * else the missing texture (bake 41-45; BreakingItemParticle reads the outer model). 26.1.2 selects on the display
     * context (`minecraft:select`, `minecraft:display_context`) and takes the GUI light from the GUI context's model and the
     * particle from the ground context's model (BreakingItemParticle 83): those two get the 1.21.1 values explicitly when
     * their own chains differ (a model whose faces draw `#particle` cannot take another particle and fails closed).
     */
    fun itemDefinition(project: Path, roots: List<Path>, id: String, overridesTransported: Boolean, reference: (String) -> JsonObject,
                       allowCustomChild: (JsonObject) -> Boolean = { false }): JsonObject? {
        val outer = Neo2612LegacyGeometryResources.model(roots, id) ?: return null
        if ((outer["loader"] as? JsonPrimitive)?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId) != SEPARATE_TRANSFORMS) return null
        val where = "Model $id ($SEPARATE_TRANSFORMS)"
        require(overridesTransported || (outer["overrides"] as? JsonArray).isNullOrEmpty()) { "$where has item overrides, whose targets would need the same select; no transport yet" }
        for (other in Neo2612LegacyGeometryResources.models(roots)) {
            if (other == id) continue
            val content = Neo2612LegacyGeometryResources.model(roots, other) ?: continue
            require(content["parent"]?.jsonPrimitive?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId) != id) { "$where is the parent of $other, which 1.21.1 baked with this loader too" }
            require(overridesTransported || (content["overrides"] as? JsonArray).orEmpty().none { (it as? JsonObject)?.get("model")?.jsonPrimitive?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId) == id }) {
                "$where is an item override target of $other; a model reference cannot carry its select"
            }
        }
        for (root in roots.distinct()) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            val states = java.nio.file.Files.walk(assets).use { files ->
                files.filter { it.isRegularFile() && it.extension == "json" && it.toString().replace('\\', '/').contains("/blockstates/") }.toList()
            }
            for (file in states) for (match in Regex("\"model\"\\s*:\\s*\"([^\"]+)\"").findAll(file.readText())) {
                require(Neo2612LegacyGeometryResources.modelId(match.groupValues[1]) != id) { "$where is a block state model ($file), which 1.21.1 drew with its base model's quads" }
            }
        }
        val base = outer["base"] as? JsonObject ?: throw IllegalArgumentException("$where: base is not the inline model 1.21.1's loader read")
        val perspectives = (outer["perspectives"] as? JsonObject ?: throw IllegalArgumentException("$where: perspectives is not the object 1.21.1's loader read"))
            .filterKeys { it in contexts }.mapValues { (name, value) -> value as? JsonObject ?: throw IllegalArgumentException("$where: perspective $name is not an inline model") }
        fun chainOf(model: JsonObject, what: String, allowLoader: Boolean = false) = chain(roots, model, allowLoader) ?: throw IllegalArgumentException(
            "$where: the $what chain reaches a loader or a vanilla model other than an unchanged vanilla model chain (${GENERATED_ROOTS.joinToString()} or Neo2612VanillaModelRoots), whose 1.21.1 gui light and textures this port does not record")
        // The outer model's own geometry keys are the loader's; its chain still decides gui light and particle.
        val outerChain = chainOf(JsonObject(outer - setOf("loader", "base", "perspectives")), "outer")
        val baseChain = chainOf(base, "base")
        val missing = "minecraft:missingno"
        val particle = outerChain.texture("particle") ?: baseChain.texture("particle") ?: missing
        val files = linkedMapOf<String, JsonObject>()
        fun adjusted(model: JsonObject, chain: Chain, gui: Boolean, ground: Boolean, what: String): JsonObject {
            var result = model
            if (gui && chain.guiLight != outerChain.guiLight) {
                result = JsonObject(result + ("gui_light" to JsonPrimitive(outerChain.guiLight)))
                note(project, "$where: the GUI model ($what) takes the outer gui_light ${outerChain.guiLight} 1.21.1 lit the GUI with")
            }
            val own = chain.texture("particle") ?: (if (chain.generated) chain.texture("layer0") else null) ?: missing
            if (ground && own != particle) {
                val faces = chain.elements.orEmpty().flatMap { ((it as? JsonObject)?.get("faces") as? JsonObject)?.values.orEmpty() }
                require(faces.none { ((it as? JsonObject)?.get("texture") as? JsonPrimitive)?.contentOrNull == "#particle" }) {
                    "$where: the ground model ($what) draws #particle, so it cannot take 1.21.1's item particle $particle"
                }
                result = JsonObject(result + ("textures" to JsonObject((result["textures"] as? JsonObject).orEmpty() + ("particle" to JsonPrimitive(particle)))))
                note(project, "$where: the ground model ($what) takes 1.21.1's item particle $particle (26.1.2 reads item particles from the ground context's model)" +
                    if (particle == missing) "; 1.21.1 set no particle on the outer or base chain, so its item particles drew the missing texture" else "")
            }
            // This inline cuboid becomes a standalone target model. The target baker
            // asks for its particle even in display contexts that never spawn one.
            if (chain.elements != null && chain.texture("particle") == null &&
                (result["textures"] as? JsonObject)?.containsKey("particle") != true
            ) {
                result = JsonObject(result + ("textures" to JsonObject(
                    (result["textures"] as? JsonObject).orEmpty() + ("particle" to JsonPrimitive(missing))
                )))
            }
            return result
        }
        files[id] = adjusted(base, baseChain, "gui" !in perspectives, "ground" !in perspectives, "base")
        val targets = linkedMapOf<String, MutableList<String>>()
        for ((name, model) in perspectives) {
            val customChild = allowCustomChild(model)
            val result = adjusted(model, chainOf(model, "perspective $name", allowLoader = customChild), name == "gui", name == "ground", "perspective $name")
            if (customChild) {
                val customParent = result["parent"]?.jsonPrimitive?.contentOrNull
                require(result == model && result.keys == setOf("parent") && customParent != null) {
                    "$where: perspective $name reaches 1.21.1 custom geometry and would need an adjusted model copy"
                }
            }
            val parent = result["parent"]?.jsonPrimitive?.contentOrNull
            val target = if (result.keys == setOf("parent") && parent != null) Neo2612LegacyGeometryResources.modelId(parent) else {
                val file = "${id}_modporter_$name"
                require(Neo2612LegacyGeometryResources.model(roots, file) == null) { "$where: the perspective model id $file is taken" }
                files[file] = result
                file
            }
            targets.getOrPut(target) { mutableListOf() } += name
        }
        selects.getOrPut(project.toAbsolutePath().normalize()) { mutableMapOf() }[id] = files
        note(project, "$where: item definition minecraft:select on minecraft:display_context (${targets.values.joinToString { it.joinToString("/") }}; others the base " +
            "model now in $id); platform: the 26.1.2 display context on_shelf, which 1.21.1 lacked, draws the base model")
        return buildJsonObject {
            put("type", "minecraft:select"); put("property", "minecraft:display_context")
            putJsonArray("cases") {
                for ((target, names) in targets) add(buildJsonObject {
                    if (names.size == 1) put("when", names.single()) else put("when", JsonArray(names.map { JsonPrimitive(it) }))
                    put("model", reference(target))
                })
            }
            put("fallback", reference(id))
        }
    }

    /**
     * Rewrites the project's models: face data everywhere, item_layers into generated layer materials, a
     * separate_transforms item model into its base and perspective models ([itemDefinition]); fails closed for other
     * separate_transforms models and loaders without a 26.1.2 loader. Composites are [Neo2612LegacyGeometryResources]'.
     */
    fun migrate(project: Path, roots: List<Path>, read: (Path) -> String, mixins: Neo2612GeneratedMixins? = null, update: (Path, String) -> Unit) {
        for (id in Neo2612LegacyGeometryResources.models(roots)) {
            val file = roots.distinct().map { it.resolve("assets/${id.substringBefore(':')}/models/${id.substringAfter(':')}.json") }.firstOrNull { it.isRegularFile() } ?: continue
            val content = runCatching { Json.parseToJsonElement(read(file)).jsonObject }.getOrNull() ?: continue
            val loader = (content["loader"] as? JsonPrimitive)?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId)
            // A mod's own geometry reads its model in the 1.21.1 form (LegacyGeometries, LegacyBlockElement); composites are
            // kept or become legacy composites (1.21.1 children) in Neo2612LegacyGeometryResources.
            if (loader != null && (!loader.startsWith("neoforge:") || loader == COMPOSITE)) continue
            var migrated = migrateFaces(content, "Model $id", project, mixins)
            val selected = if (loader == SEPARATE_TRANSFORMS) selects[project.toAbsolutePath().normalize()]?.get(id) else null
            if (selected != null) {
                // The item definition selects these models; the outer file holds the base model.
                for ((model, json) in selected) {
                    val target = if (model == id) file else file.resolveSibling(model.substringAfterLast('/') + ".json")
                    update(target, Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), migrateFaces(json, "Model $model", project, mixins)) + "\n")
                }
                continue
            }
            when {
                loader == ITEM_LAYERS -> migrated = itemLayers(project, roots, id, migrated, mixins)
                loader == SEPARATE_TRANSFORMS -> throw IllegalArgumentException("Model $id is a $SEPARATE_TRANSFORMS model: 26.1.2 NeoForge registers no such loader " +
                    "(ClientNeoForgeMod 188-190), and only an item model no other model or block state names has its select transport (item definition " +
                    "minecraft:select on display_context over the base and perspective models)")
                loader != null && loader.startsWith("neoforge:") && loader !in KEPT && loader != COMPOSITE ->
                    throw IllegalArgumentException("Model $id names the 1.21.1 loader $loader, which 26.1.2 NeoForge does not register (ClientNeoForgeMod 188-190)")
            }
            if (migrated != content) update(file, Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), migrated) + "\n")
        }
    }
}

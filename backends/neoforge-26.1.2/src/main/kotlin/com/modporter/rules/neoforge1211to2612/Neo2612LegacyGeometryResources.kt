package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Model resources of NeoForge 21.1 custom geometry ([Neo2612BakedModels] binds its loaders in the API pass;
 * [Neo2612ResourcesPass] rewrites the definitions here).
 *
 * 1.21.1 baked a model with the custom geometry of the nearest model of its parent chain that had a `loader`
 * (BlockGeometryBakingContext.getCustomGeometry :55-56) and the context of the model itself. 26.1.2 model JSON
 * geometry is static, so every block state variant and item definition whose model reaches geometry of a loader
 * this mod registers is rewritten to the generated legacy geometry types (LegacyGeometries), which bake it as
 * 1.21.1 did. Shapes those types cannot bake fail closed: a weighted or multipart entry (the 1.21.1 bridge needs the
 * entry's block state), a separate_transforms model with children reaching the geometry, a loader object
 * (`{"id", "optional"}`), and a model with JSON overrides.
 *
 * A `neoforge:composite` model with a child reaching the geometry becomes a legacy composite (lead decision 4, round 15):
 * the file stays at the nearest model of the 1.21.1 chain declaring the loader (BlockGeometryBakingContext:55-56), its
 * loader becomes `<modid>:modporter_legacy_composite` (so 26.1.2's own `neoforge:composite` never reads it) and every
 * other key is kept: `children`, the ordered object of full 1.21.1 BlockModel JSON in GSON read order, each with its own
 * render_type, neoforge_data and loader (CompositeModel.Loader 338-368), the optional `item_render_order`, visibility,
 * transform, textures, display, gui_light and ao. The baked model family's generated loader reads it and registers that
 * id; until that loader exists in this build the rewrite fails closed, and JSON 1.21.1 itself could not read (no or empty
 * children, a non-object child, an item_render_order entry naming no child) fails closed too. A composite without such
 * children takes the same rewrite when 26.1.2's own composite would not bake it as 1.21.1 did (round 16,
 * [Neo2612BuiltinModelLoaders.compositeDifference]); the other NeoForge 21.1 built-in loaders and face data are that class's.
 */
class Neo2612LegacyGeometryResources {
    /** The mod's id and the ids of the 1.21.1 geometry loaders it registers. */
    data class Spec(val modId: String, val loaders: Set<String>) {
        val blockType get() = "$modId:modporter_legacy_geometry"
        val itemType get() = "$modId:modporter_legacy_geometry_item"
        val compositeLoader get() = "$modId:$LEGACY_COMPOSITE"
    }

    companion object {
        const val RULE = "neo2612-legacy-geometry-definitions"
        /** The path of the legacy composite loader id (`<modid>:modporter_legacy_composite`) the baked model family registers. */
        const val LEGACY_COMPOSITE = "modporter_legacy_composite"
        /** The baked model family's generated reader of the legacy composite format; its presence gates the rewrite. */
        const val COMPOSITE_LOADER_TEMPLATE = "LegacyCompositeModel"
        /** That template's text in this build, or null (tests replace it). */
        internal var compositeLoaderTemplate: () -> String? = {
            Neo2612LegacyGeometryResources::class.java.getResourceAsStream("/rules/neoforge1211to2612/$COMPOSITE_LOADER_TEMPLATE.java.template")
                ?.bufferedReader()?.use { it.readText() }
        }
        private const val COMPOSITE = "neoforge:composite"
        /** NeoForge 21.1 built-in loaders whose JSON names child models (CompositeModel, SeparateTransformsModel). */
        private val PARENTS = setOf(COMPOSITE, "neoforge:separate_transforms")

        fun modelId(raw: String) = if (':' in raw) raw else "minecraft:$raw"

        private fun json(path: Path): JsonObject? = runCatching { Json.parseToJsonElement(path.readText()).jsonObject }.getOrNull()

        /** The model JSON of [id] in the project's resource roots, or null (a vanilla or foreign model). */
        fun model(roots: List<Path>, id: String): JsonObject? {
            val namespace = id.substringBefore(':'); val path = id.substringAfter(':')
            return roots.map { it.resolve("assets/$namespace/models/$path.json") }.firstOrNull { it.isRegularFile() }?.let(::json)
        }

        /** The parent chain of [id] through the project's models, nearest first. */
        fun chain(roots: List<Path>, id: String): List<Pair<String, JsonObject>> {
            val result = mutableListOf<Pair<String, JsonObject>>()
            var current: String? = modelId(id)
            while (current != null && result.size < 64 && result.none { it.first == current }) {
                val content = model(roots, current) ?: break
                result += current to content
                current = content["parent"]?.jsonPrimitive?.contentOrNull?.let(::modelId)
            }
            return result
        }

        /** The `loader` of the nearest model of the chain that names one (1.21.1 getCustomGeometry), or null. */
        fun loader(roots: List<Path>, id: String): String? {
            for ((name, content) in chain(roots, id)) {
                val loader = content["loader"] ?: continue
                val value = (loader as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("Model $name names its loader as $loader; only a loader id has a 26.1.2 loader of the same id")
                return modelId(value)
            }
            return null
        }

        /** 1.21.1 BlockGeometryBakingContext.getRenderTypeHint: the nearest `render_type` of the chain, or null. */
        fun hint(roots: List<Path>, id: String): String? =
            chain(roots, id).firstNotNullOfOrNull { (_, content) -> content["render_type"]?.jsonPrimitive?.contentOrNull?.let(::modelId) }

        /** Every model of the project's roots, by id. */
        fun models(roots: List<Path>): List<String> = roots.distinct().flatMap { root ->
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) emptyList() else Files.list(assets).use { namespaces -> namespaces.filter { it.isDirectory() }.toList() }.flatMap { namespace ->
                val folder = namespace.resolve("models")
                if (!folder.isDirectory()) emptyList() else Files.walk(folder).use { files ->
                    files.filter { it.isRegularFile() && it.extension == "json" }.map { "${namespace.name}:" + folder.relativize(it).toString().replace('\\', '/').removeSuffix(".json") }.toList()
                }
            }
        }.distinct().sorted()
    }

    private val specs = mutableMapOf<Path, Spec>()

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    fun request(project: Path, spec: Spec?) {
        if (spec == null) specs.remove(key(project)) else specs[key(project)] = spec
    }

    fun spec(project: Path): Spec? = specs[key(project)]

    /**
     * Whether the model [id] reaches custom geometry of [spec] (fails closed for the shapes without transport). A model
     * whose nearest loader is a NeoForge built-in parent loader reaches it when one of its children does.
     */
    fun reaches(roots: List<Path>, spec: Spec, id: String, seen: Set<String> = emptySet()): Boolean {
        if (id in seen) return false
        val loader = loader(roots, id) ?: return false
        if (loader in spec.loaders || loader == spec.compositeLoader) return true
        if (loader !in PARENTS) return false
        val (owner, content) = chain(roots, id).first { "loader" in it.second }
        val childReaches = legacyChildren(roots, spec, content, seen + id)
        if (loader != COMPOSITE) {
            if (!childReaches) return false
            throw IllegalArgumentException("Model $id is a $loader model with a child reaching 1.21.1 custom geometry; its dynamic 1.21.1 model has no transport in this port yet")
        }
        if (!childReaches && builtins.compositeDifference(roots, owner, content) == null) return false
        requireCompositeLoader(spec, owner)
        legacyComposite(owner, content)
        return true
    }

    /** Whether [id] or any child reaches a custom mod geometry loader registered in [spec.loaders] (as opposed to only legacy composite). */
    fun reachesCustomLoader(roots: List<Path>, spec: Spec, id: String, seen: Set<String> = emptySet()): Boolean {
        if (id in seen) return false
        val loader = loader(roots, id) ?: return false
        if (loader in spec.loaders) return true
        if (loader !in PARENTS && loader != spec.compositeLoader) return false
        val (_, content) = chain(roots, id).first { "loader" in it.second }
        return customLoaderChildren(roots, spec, content, seen + id)
    }

    private fun customLoaderChildren(roots: List<Path>, spec: Spec, content: JsonObject, seen: Set<String>): Boolean {
        val children = (content["children"] as? JsonObject)?.values.orEmpty() + listOfNotNull(content["base"]) + (content["perspectives"] as? JsonObject)?.values.orEmpty()
        for (child in children) {
            val inline = child as? JsonObject
            val inlineLoader = (inline?.get("loader") as? JsonPrimitive)?.contentOrNull?.let(::modelId)
            if (inlineLoader != null && inlineLoader in spec.loaders) return true
            if (inline != null && (inlineLoader in PARENTS || inlineLoader == spec.compositeLoader) &&
                customLoaderChildren(roots, spec, inline, seen)) return true
            val reference = (child as? JsonPrimitive)?.contentOrNull ?: inline?.get("parent")?.jsonPrimitive?.contentOrNull ?: continue
            if (inlineLoader == null && reachesCustomLoader(roots, spec, modelId(reference), seen)) return true
        }
        return false
    }

    /** Whether a child of the built-in parent model [content] reaches the geometry (an inline model with its own loader, or by its parent chain). */
    private fun legacyChildren(roots: List<Path>, spec: Spec, content: JsonObject, seen: Set<String>): Boolean {
        val children = (content["children"] as? JsonObject)?.values.orEmpty() + listOfNotNull(content["base"]) + (content["perspectives"] as? JsonObject)?.values.orEmpty()
        for (child in children) {
            // A child is a model reference or an inline model, whose own loader is its nearest one.
            val inline = child as? JsonObject
            val inlineLoader = (inline?.get("loader") as? JsonPrimitive)?.contentOrNull?.let(::modelId)
            if (inlineLoader != null && inlineLoader in spec.loaders) return true
            val reference = (child as? JsonPrimitive)?.contentOrNull ?: inline?.get("parent")?.jsonPrimitive?.contentOrNull ?: continue
            if (inlineLoader == null && reaches(roots, spec, modelId(reference), seen)) return true
        }
        return false
    }

    /** The legacy composite loader is emitted only when the baked model family's generated loader registers its id in this build. */
    private fun requireCompositeLoader(spec: Spec, owner: String) {
        require(compositeLoaderTemplate()?.contains("\"$LEGACY_COMPOSITE\"") == true) {
            "Model $owner is a $COMPOSITE model with a child reaching 1.21.1 custom geometry: it needs the legacy composite loader ${spec.compositeLoader}, " +
                "which no generated 26.1.2 loader registers in this build (the baked model family's $COMPOSITE_LOADER_TEMPLATE.java.template is missing); " +
                "this port never emits a loader id nothing registers"
        }
    }

    /** [content] as 1.21.1 CompositeModel.Loader (338-368) read it, else why 1.21.1 could not: the legacy composite keeps exactly that JSON. */
    private fun legacyComposite(owner: String, content: JsonObject) {
        val children = content["children"] as? JsonObject
        require(children != null && children.isNotEmpty()) {
            "Model $owner is a $COMPOSITE model without a non-empty \"children\" object, which 1.21.1 CompositeModel.Loader rejected (343-345); the port does not invent the model it failed to load"
        }
        children.entries.firstOrNull { it.value !is JsonObject }?.let { (name, value) ->
            throw IllegalArgumentException("Model $owner: composite child \"$name\" is $value, not the BlockModel JSON object 1.21.1 CompositeModel.Loader deserialized (365)")
        }
        val order = content["item_render_order"] ?: return
        require(order is JsonArray && order.all { it is JsonPrimitive && it.isString && it.content in children }) {
            "Model $owner: item_render_order $order names something other than its children, which 1.21.1 CompositeModel.Loader rejected (347-356)"
        }
    }

    /**
     * The `neoforge:composite` model files of the project with a child reaching the geometry, or that 26.1.2's own
     * composite would not bake as 1.21.1 did ([Neo2612BuiltinModelLoaders.compositeDifference], round 16), rewritten to the
     * legacy composite loader with every other key kept; a composite 26.1.2 bakes alike keeps its loader with its children's
     * face data in 26.1.2 form. [update] receives each changed file.
     */
    fun migrateComposites(project: Path, roots: List<Path>, read: (Path) -> String, mixins: Neo2612GeneratedMixins? = null, update: (Path, String) -> Unit) {
        val spec = spec(project)
        compositeNotes.remove(key(project))
        for (id in models(roots)) {
            val file = roots.distinct().map { it.resolve("assets/${id.substringBefore(':')}/models/${id.substringAfter(':')}.json") }.firstOrNull { it.isRegularFile() } ?: continue
            val content = runCatching { Json.parseToJsonElement(read(file)).jsonObject }.getOrNull() ?: continue
            if ((content["loader"] as? JsonPrimitive)?.contentOrNull?.let(::modelId) != COMPOSITE) continue
            val difference = if (spec != null && legacyChildren(roots, spec, content, setOf(id))) "a child reaches 1.21.1 custom geometry"
                else builtins.compositeDifference(roots, id, content)
            if (difference == null) {
                val migrated = builtins.migrateFaces(content, "Model $id", project, mixins)
                if (migrated != content) update(file, Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), migrated) + "\n")
                compositeNotes.getOrPut(key(project)) { mutableListOf() } += com.modporter.core.pipeline.ReportNote("Model loaders", "Model $id keeps " +
                    "$COMPOSITE: every child resolves the composite's render type and item order, so 26.1.2's single quad collection draws as 1.21.1's composite did")
                continue
            }
            val modId = spec?.modId ?: requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) { "Model $id needs the legacy composite loader of a mod id" }
            val loader = "$modId:$LEGACY_COMPOSITE"
            require(compositeLoaderTemplate()?.contains("\"$LEGACY_COMPOSITE\"") == true) {
                "Model $id is a $COMPOSITE model that 26.1.2's composite would not bake as 1.21.1 did ($difference): it needs the legacy composite loader " +
                    "$loader, which no generated 26.1.2 loader registers in this build (the baked model family's $COMPOSITE_LOADER_TEMPLATE.java.template is " +
                    "missing); this port never emits a loader id nothing registers"
            }
            legacyComposite(id, content)
            update(file, Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(content + ("loader" to JsonPrimitive(loader)))) + "\n")
        }
    }

    /** NeoForge 21.1 built-in loaders and face data of the project's models (client family, round 16). */
    val builtins = Neo2612BuiltinModelLoaders()
    private val compositeNotes = mutableMapOf<Path, MutableList<com.modporter.core.pipeline.ReportNote>>()

    /** The report notes of this project's model rewrites. */
    fun notes(project: Path): List<com.modporter.core.pipeline.ReportNote> = builtins.notes(project) + compositeNotes[key(project)].orEmpty()

    private fun requireNoOverrides(roots: List<Path>, id: String) {
        val overrides = model(roots, id)?.get("overrides")
        require(overrides == null || overrides is JsonArray && overrides.isEmpty()) {
            "Model $id reaches 1.21.1 custom geometry and has JSON overrides, which its geometry received as baked item overrides; they have no transport in this port"
        }
    }

    /**
     * The 26.1.2 item definition model of an item model reaching the geometry, or of a 1.21.1 separate_transforms item
     * model ([Neo2612BuiltinModelLoaders.itemDefinition], whose case models [reference] names as the definition does), or null.
     */
    fun itemModel(project: Path, roots: List<Path>, id: String,
                  overridesTransported: Boolean = false,
                  reference: (String) -> JsonObject = { model -> buildJsonObject { put("type", "minecraft:model"); put("model", model) } }): JsonObject? {
        val spec = spec(project)
        val outer = model(roots, id)
        if ((outer?.get("loader") as? JsonPrimitive)?.contentOrNull?.let(::modelId) == Neo2612BuiltinModelLoaders.SEPARATE_TRANSFORMS) {
            val base = outer["base"] as? JsonObject
            fun separateRef(target: String): JsonObject {
                if (target == id) {
                    if (spec != null && base != null && legacyChildren(roots, spec, JsonObject(mapOf("base" to base)), setOf(id))) {
                        throw IllegalArgumentException("Model $id is a neoforge:separate_transforms model with a base child reaching 1.21.1 custom geometry; its dynamic 1.21.1 model has no transport in this port yet")
                    }
                    return reference(target)
                }
                if (spec != null && reaches(roots, spec, target)) {
                    requireNoOverrides(roots, target)
                    return buildJsonObject { put("type", spec.itemType); put("model", target) }
                }
                return reference(target)
            }
            return builtins.itemDefinition(project, roots, id, overridesTransported, ::separateRef) { child ->
                spec != null && legacyChildren(roots, spec, JsonObject(mapOf("base" to child)), setOf(id))
            }
        }
        if (spec == null || !reaches(roots, spec, id)) return builtins.itemDefinition(project, roots, id, overridesTransported, reference)
        requireNoOverrides(roots, id)
        return buildJsonObject { put("type", spec.itemType); put("model", id) }
    }

    /** Rewrites the block state definitions of the project's roots; [update] receives each changed file. */
    fun migrateBlockStates(project: Path, roots: List<Path>, read: (Path) -> String, mixins: Neo2612GeneratedMixins? = null, update: (Path, String) -> Unit) {
        // The models' NeoForge 21.1 built-in loaders and face data (every project, with or without its own geometry).
        builtins.migrate(project, roots, read, mixins, update)
        val spec = spec(project)
        if (spec != null) for (root in roots.distinct()) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            val files = Files.list(assets).use { namespaces -> namespaces.filter { it.isDirectory() }.toList() }.sorted().flatMap { namespace ->
                val folder = namespace.resolve("blockstates")
                if (!folder.isDirectory()) emptyList() else Files.walk(folder).use { walk -> walk.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }
            }
            for (file in files) {
                val document = runCatching { Json.parseToJsonElement(read(file)).jsonObject }.getOrNull() ?: continue
                var changed = false
                fun rewriteVariantObject(obj: JsonObject, where: String): JsonObject {
                    val model = obj["model"]?.jsonPrimitive?.contentOrNull ?: return obj
                    if (!reaches(roots, spec, modelId(model))) return obj
                    requireNoOverrides(roots, modelId(model))
                    if ((obj["type"] as? JsonPrimitive)?.contentOrNull == spec.blockType &&
                        (obj.keys - "type").all { it in setOf("model", "x", "y", "uvlock", "weight") }) {
                        return obj
                    }
                    require(obj.keys.all { it in setOf("model", "x", "y", "uvlock", "weight") }) {
                        "Block state $file $where has variant keys ${obj.keys} beyond a 1.21.1 variant"
                    }
                    changed = true
                    return JsonObject(mapOf("type" to JsonPrimitive(spec.blockType)) + obj)
                }
                fun entry(value: JsonElement, where: String): JsonElement {
                    return when (value) {
                        is JsonObject -> rewriteVariantObject(value, where)
                        is JsonArray -> JsonArray(value.map { element ->
                            val obj = element as? JsonObject ?: return@map element
                            val model = obj["model"]?.jsonPrimitive?.contentOrNull ?: return@map element
                            require(!reachesCustomLoader(roots, spec, modelId(model))) {
                                "Block state $file $where is a weighted variant list with model $model reaching 1.21.1 custom geometry; a weighted entry bakes without its block state"
                            }
                            rewriteVariantObject(obj, where)
                        })
                        else -> value
                    }
                }
                val variants = document["variants"] as? JsonObject
                val rewritten = variants?.let { JsonObject(it.mapValues { (key, value) -> entry(value, "variant \"$key\"") }) }
                (document["multipart"] as? JsonArray)?.forEachIndexed { index, part ->
                    val apply = (part as? JsonObject)?.get("apply") ?: return@forEachIndexed
                    val models = when (apply) { is JsonObject -> listOf(apply); is JsonArray -> apply.filterIsInstance<JsonObject>(); else -> emptyList() }
                    for (model in models.mapNotNull { it["model"]?.jsonPrimitive?.contentOrNull }) require(!reaches(roots, spec, modelId(model))) {
                        "Block state $file multipart case $index applies model $model reaching 1.21.1 custom geometry; a multipart entry bakes without its block state"
                    }
                }
                if (changed) update(file, Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(document + ("variants" to rewritten!!))) + "\n")
            }
        }
        // The composites those variants and item definitions reach become legacy composites.
        migrateComposites(project, roots, read, mixins, update)
    }
}

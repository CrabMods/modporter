package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Item definitions and pack metadata changed independently of Java API names. */
class Neo2612ResourcesPass(private val context: MigrationContext, private val visuals: Neo2612ItemVisuals? = null,
    private val gameTests: Neo2612GameTestStructures? = null,
    private val legacyItemModels: Neo2612LegacyItemModels? = null,
    /** Generated mixins registered by the API pass; their configuration is declared in the main neoforge.mods.toml. */
    private val mixins: Neo2612GeneratedMixins? = null,
    /** Coremod decisions of [Neo2612CoremodPass]; its value hooks are confirmed on the 26.1.2 closure and emitted here. */
    private val coremods: Neo2612Coremods? = null,
    /** The port's resolved 26.1.2 runtime closure ([Neo2612TargetRuntime]). */
    private val targetRuntime: ((Path) -> List<Path>)? = null,
    /** Equipment assets and layer textures of armour materials planned by the API pass. */
    private val equipment: Neo2612EquipmentAssets? = null,
    /** The migrated build's refmap-relevant configuration ([Neo2612MixinRefmaps.resolve]), resolved only when applying. */
    private val refmapBuild: ((Path) -> Neo2612MixinRefmaps.Build)? = null,
    /** Dimension type JSON migration; the API pass records each project's level data proof in it. */
    private val dimensionTypes: Neo2612DimensionTypes = Neo2612DimensionTypes(),
    /** The legacy cutout sprite source the API pass generated, added to the blocks atlas definition here. */
    private val cutoutAtlas: Neo2612CutoutAtlas? = null,
    /** NeoForge 21.1 geometry loaders the API pass bound; definitions of models reaching them are rewritten here. */
    private val legacyGeometry: Neo2612LegacyGeometryResources? = null,
    /** `gamerule` commands of the project's function files, with the mod rules and rule readers the API pass recorded. */
    private val gameRuleFunctions: Neo2612GameRuleFunctions = Neo2612GameRuleFunctions(),
    private val spawnEggs: Neo2612SpawnEggs? = null,
    private val tagProviders: Neo2612TagProviderContracts? = null,
    private val sharedResources: () -> List<Path> = { emptyList() },
    private val moveGeckoLibAssets: () -> Boolean = { false }) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 resources"
    override val order = 3
    private val json = Json { prettyPrint = true }
    private val namespaceRootLicense = Regex("(?i)licen[cs]e|copying|notice")
    // Match the game's UTF-8 reader. The marker is not JSON content. Preserve the
    // original resource bytes unless a migration actually changes the document.
    private fun resourceJson(text: String) = Json.parseToJsonElement(text.removePrefix("\uFEFF"))
    init { require(context.target.platform == "neoforge@26.1.2") }
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun process(project: Path, write: Boolean): PassResult {
        val updates = linkedMapOf<Path, String>()
        val resourceMoves = linkedMapOf<Path, Path>()
        val resourceDeletes = linkedSetOf<Path>()
        var mixinsDeclared = false
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val dimensionNotes = mutableListOf<ReportNote>()
        val functionNotes = mutableListOf<ReportNote>()
        val itemNotes = mutableListOf<ReportNote>()
        val tagNotes = mutableListOf<ReportNote>()
        val lootNotes = mutableListOf<ReportNote>()
        val namespaceRootNotes = mutableListOf<ReportNote>()
        val legacyRecipeTags = linkedSetOf<String>()
        // Carried data generator outputs (Neo2612CarriedOutputs) and embedded resource/data packs are migrated alongside main assets.
        val baseRoots = (listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")) +
            sharedResources() + Neo2612CarriedOutputs.roots(project)).distinct()
        val embeddedRoots = Neo2612EmbeddedPacks.roots(project, baseRoots)
        val roots = (baseRoots + embeddedRoots).distinct()
        val itemRoots = Neo2612ItemModelRoots(project, roots)
        fun update(file: Path, rawAfter: String, rule: String) {
            val after = itemRoots.definition(file, rawAfter)
            val before = if (file.exists()) file.readText() else ""
            if (before == after || updates[file] == after) return
            updates[file] = after
            changes += Change(file, 1, "Update resource contract for ${context.target.platform}", before, after, if (rule.contains("predicate") || (rule == "neo2612-item-definition" && visuals != null && (visuals.hasColors || visuals.properties.isNotEmpty()))) Confidence.MEDIUM else Confidence.HIGH, rule)
        }
        val vanillaGrassIsOverridden = roots.any {
            it.resolve("data/minecraft/worldgen/configured_feature/single_piece_of_grass.json").isRegularFile()
        }
        val vanillaSeagrassIsOverridden = roots.any {
            it.resolve("data/minecraft/worldgen/placed_feature/seagrass_simple.json").isRegularFile()
        }
        val featureCodecs by lazy { Neo2612WorldgenData.featureCodecs(project) }
        val hasAssets = roots.any { it.resolve("assets").isDirectory() }
        val hasData = roots.any { it.resolve("data").isDirectory() }
        val smithingPatterns = try { Neo2612TrimPatterns(roots) } catch (error: IllegalArgumentException) {
            errors += "Cannot prove smithing trim pattern transport: ${error.message}"
            null
        }
        // 1.21.1 trim materials of this project (Neo2612TrimMaterials), read before any of them is rewritten below.
        val trims = Neo2612TrimMaterials()
        var trimPatterns = emptySet<String>()
        val trimMaterials = try { trims.materials(roots).also { trimPatterns = trims.checkPatterns(roots) } } catch (error: IllegalArgumentException) {
            errors += "Cannot prove trim material transport: ${error.message}"
            emptyMap()
        }
        val trimTextures = linkedMapOf<Path, ByteArray>()
        val assetNamespaces = roots.flatMap { root -> root.resolve("assets").takeIf { it.isDirectory() }?.listDirectoryEntries().orEmpty() }
            .filter { it.isDirectory() }.map { it.name }.filter { it != "minecraft" }.toSet()
        val tintCount = if (visuals?.hasColors == true) roots.filter { it.resolve("assets").isDirectory() }.maxOfOrNull { root ->
            Files.walk(root.resolve("assets")).use { files -> files.filter { it.isRegularFile() && it.extension == "json" && it.toString().replace('\\', '/').contains("/models/") }.mapToInt { file ->
                val text = file.readText()
                val layers = Regex(""""layer(\d+)"\s*:""").findAll(text).map { it.groupValues[1].toInt() }
                val indices = Regex(""""tintindex"\s*:\s*(\d+)""").findAll(text).map { it.groupValues[1].toInt() }
                (layers + indices).maxOrNull()?.plus(1) ?: 0
            }.max().orElse(0) }
        }?.coerceAtLeast(if (visuals.spawnEggs) 2 else 1) ?: 0 else 0
        fun migrateLoot(file: Path, target: Path = file) {
            val before = resourceJson(updates[file] ?: file.readText())
            val payload = if (file == target) before else Neo2612LegacyLootTables.migrate(before, file.toString())
            val predicates = Neo2612LootEntityPredicates.migrate(payload, file.toString())
            val air = Neo2612AirLoot.migrateResource(predicates) {
                val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
                    "AIR loot entry requires the owning mod ID for its NeoForge codec: $file"
                }
                val (source, text) = Neo2612AirLoot.supportSource(project, modId)
                require((updates[source] ?: source.takeIf { it.exists() }?.readText())?.let { it == text } != false) {
                    "AIR loot codec support conflicts with existing source: $source"
                }
                update(source, text, Neo2612AirLoot.RESOURCE_RULE)
                "$modId:modporter_legacy_air"
            }
            if (file != target) {
                require(file !in updates && file !in resourceMoves && target !in updates && target !in resourceMoves.values) {
                    "Legacy loot table conflicts with another planned resource edit: $file -> $target"
                }
                resourceMoves[file] = target
                changes += Change(target, 1, "Move the checked-in loot table to its registered 26.1.2 resource path",
                    project.relativize(file).toString(), project.relativize(target).toString(), Confidence.HIGH, Neo2612LegacyLootTables.RULE)
            }
            if (air != before) {
                val rule = when {
                    file != target -> Neo2612LegacyLootTables.RULE
                    air != predicates -> Neo2612AirLoot.RESOURCE_RULE
                    else -> Neo2612LootEntityPredicates.RULE
                }
                update(target, json.encodeToString(JsonElement.serializer(), air) + "\n", rule)
            }
        }
        fun modelReference(id: String): JsonObject = buildJsonObject {
            put("type", "minecraft:model"); put("model", id)
            if (tintCount > 0) putJsonArray("tints") {
                repeat(tintCount) { layer -> add(buildJsonObject { put("type", requireNotNull(visuals).tintType); put("layer", layer) }) }
            }
        }
        // ItemOverrides.resolve selects a target ONCE, before SeparateTransformsModel.Baked#applyTransform. Its target's
        // own overrides are not resolved again. A target's display-context select is therefore a child of the outer
        // predicate selection, while each leaf still refers directly to model geometry.
        fun overrideReference(raw: String): JsonObject {
            val id = Neo2612LegacyGeometryResources.modelId(raw)
            legacyGeometry?.itemModel(project, roots, id, overridesTransported = true, reference = ::modelReference)?.let { return it }
            var parent: String? = id
            val seen = mutableSetOf<String>()
            var currentFile: Path? = null
            while (parent != null && seen.add(parent)) {
                if (parent in setOf("builtin/entity", "minecraft:builtin/entity")) {
                    val type = legacyItemModels?.type ?: throw IllegalArgumentException(
                        "Item override target $id reaches a special item renderer; its renderer needs a source-bound override transport")
                    if (currentFile != null) {
                        val doc = resourceJson(currentFile.readText()).jsonObject
                        if ("parent" in doc) {
                            update(currentFile, json.encodeToString(JsonObject.serializer(), JsonObject(doc - "parent")) + "\n", "neo2612-legacy-item-renderer-base")
                        }
                    }
                    // The existing renderer bridge dispatches the selected STACK's initializeClient extension, not an
                    // item inferred from this model's filename. A target model need not itself name a registered item.
                    // Requiring that extension on the stack prevents a silent fallback to empty geometry.
                    return buildJsonObject { put("type", type); put("base", id); put("custom_renderer_required", true) }
                }
                require(Neo2612VanillaBuiltinItemModels.lookup(parent) == null) {
                    "Item override target $id inherits a vanilla special item renderer; its parent resolution needs a source-bound override transport"
                }
                val file = roots.map { it.resolve("assets/${parent!!.substringBefore(':')}/models/${parent!!.substringAfter(':')}.json") }
                    .firstOrNull { it.isRegularFile() }
                if (file != null) currentFile = file
                parent = file?.let { resourceJson(it.readText()).jsonObject["parent"]?.jsonPrimitive?.contentOrNull }
                    ?.let(Neo2612LegacyGeometryResources::modelId)
            }
            return modelReference(id)
        }
        fun predicateDefinition(overrides: List<JsonObject>, fallback: JsonObject, model: Path): JsonObject {
            require(visuals != null) { "Item predicate overrides require a source-bound callback or pinned vanilla contract: $model" }
            if ("minecraft:custom_model_data" !in visuals.properties) {
                Neo2612ItemOverrideModels.customModelData(overrides, fallback, ::overrideReference)?.let { return it }
            }
            return Neo2612ItemOverrideModels.definition(Neo2612Datagen().modId(project), overrides, fallback,
                { property -> property in visuals.properties || visuals.requireVanillaProperty(project, property) }, ::overrideReference, model.toString())
        }
        for (root in roots) {
            if (!root.isDirectory()) continue
            try {
                // NeoForge 21.1.230 ran JavaScript coremods through net.neoforged:coremods 7.0.3 (a dependency in its
                // moddev-config.json). NeoForge 26.1.2.126 depends on no coremod engine and FML 11 reads no
                // META-INF/coremods.json, so the declared class transformations would silently stop applying.
                // Neo2612CoremodPass proves every coremod's 1.21.1 effect and removes the declarations it fully handles.
                val manifest = root.resolve("META-INF/coremods.json")
                val handled = coremods?.plan(project)?.removals.orEmpty().any { it == manifest.toAbsolutePath().normalize() }
                require(!manifest.exists() || handled) {
                    val names = runCatching { resourceJson(manifest.readText()).jsonObject.keys.joinToString() }.getOrDefault("")
                    "JavaScript coremods ($names) in $manifest have no 26.1.2 loader: NeoForge 26.1.2 ships no coremod engine, " +
                        "so their class transformations would silently stop; each needs a proven 1.21.1 identity or a mixin transport"
                }
                val metadata = root.resolve("pack.mcmeta")
                if (metadata.exists()) {
                    val document = resourceJson(metadata.readText()).jsonObject
                    require("overlays" !in document) { "Pack overlays require separately migrated format contracts: $metadata" }
                    val pack = document.getValue("pack").jsonObject
                    val profile = context.target
                    val resourceFormat = buildJsonArray { add(requireNotNull(profile.resourcePackFormat)); add(profile.resourcePackMinor ?: 0) }
                    val dataFormat = buildJsonArray { add(requireNotNull(profile.dataPackFormat)); add(profile.dataPackMinor ?: 0) }
                    val migratedPack = JsonObject(pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") } +
                        mapOf("min_format" to if (hasAssets || !hasData) resourceFormat else dataFormat,
                            "max_format" to if (hasData) dataFormat else resourceFormat))
                    val migrated = JsonObject(document + ("pack" to migratedPack))
                    if (migrated != document) update(metadata, json.encodeToString(JsonObject.serializer(), migrated) + "\n", "neo2612-pack-format")
                }
                val shoulderPlugin = root.resolve("shouldersurfing_plugin.json")
                if (shoulderPlugin.exists()) {
                    val document = resourceJson(shoulderPlugin.readText()).jsonObject
                    if ("entrypoint" in document && "entrypoints" !in document) {
                        val entrypoint = document["entrypoint"]?.jsonPrimitive?.takeIf { it.isString }?.content
                            ?: throw IllegalArgumentException("Invalid legacy ShoulderSurfing entrypoint in $shoulderPlugin")
                        val migrated = JsonObject((document - "entrypoint") + ("entrypoints" to buildJsonArray { add(entrypoint) }))
                        update(shoulderPlugin, json.encodeToString(JsonObject.serializer(), migrated) + "\n", "neo2612-shouldersurfing-plugin")
                    }
                }
                val assets = root.resolve("assets")
                if (assets.isDirectory()) Files.list(assets).use { namespaces ->
                    namespaces.filter { it.isDirectory() }.sorted().forEach { namespace ->
                        val models = namespace.resolve("models/item")
                        if (models.isDirectory()) {
                            val orphanBuiltinEntityIds: Set<String> = run {
                                val proven = legacyItemModels?.provenRegisteredItems
                                if (legacyItemModels?.type != null || proven == null || namespace.name != Neo2612ModMetadata.modIdOrNull(project)) {
                                    return@run emptySet()
                                }
                                val candidates = linkedMapOf<String, Path>()
                                Files.walk(models).use { scan ->
                                    scan.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { model ->
                                        val rel = models.relativize(model).toString().replace('\\', '/').removeSuffix(".json")
                                        if (rel in proven || itemRoots.isStandaloneModel("${namespace.name}:$rel")) return@forEach
                                        val doc = resourceJson(model.readText()).jsonObject
                                        if (doc["parent"]?.jsonPrimitive?.contentOrNull in setOf("builtin/entity", "minecraft:builtin/entity")) {
                                            candidates["${namespace.name}:item/$rel"] = model
                                        }
                                    }
                                }
                                if (candidates.isEmpty()) return@run emptySet()
                                val candidateFiles = candidates.values.toSet()
                                val externalRefs = mutableSetOf<String>()
                                fun collectModelRefs(element: JsonElement) {
                                    when (element) {
                                        is JsonObject -> element.forEach { (k, v) ->
                                            if (k == "model" && v is JsonPrimitive && v.isString) {
                                                externalRefs += Neo2612LegacyGeometryResources.modelId(v.content)
                                            } else {
                                                collectModelRefs(v)
                                            }
                                        }
                                        is JsonArray -> element.forEach(::collectModelRefs)
                                        else -> Unit
                                    }
                                }
                                for (scanRoot in roots) {
                                    val scanAssets = scanRoot.resolve("assets")
                                    if (!scanAssets.isDirectory()) continue
                                    Files.list(scanAssets).use { nsDirs ->
                                        nsDirs.filter { it.isDirectory() }.forEach { nsDir ->
                                            val blockstates = nsDir.resolve("blockstates")
                                            if (blockstates.isDirectory()) Files.walk(blockstates).use { bsFiles ->
                                                bsFiles.filter { it.isRegularFile() && it.extension == "json" }.forEach { file ->
                                                    collectModelRefs(resourceJson(file.readText()))
                                                }
                                            }
                                            val allModels = nsDir.resolve("models")
                                            if (allModels.isDirectory()) Files.walk(allModels).use { mFiles ->
                                                mFiles.filter { it.isRegularFile() && it.extension == "json" && it !in candidateFiles }.forEach { file ->
                                                    val doc = resourceJson(file.readText()).jsonObject
                                                    doc["parent"]?.jsonPrimitive?.contentOrNull?.let {
                                                        externalRefs += Neo2612LegacyGeometryResources.modelId(it)
                                                    }
                                                    doc["overrides"]?.jsonArray?.forEach { entry ->
                                                        (entry as? JsonObject)?.get("model")?.jsonPrimitive?.contentOrNull?.let {
                                                            externalRefs += Neo2612LegacyGeometryResources.modelId(it)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                candidates.keys - externalRefs
                            }
                            Files.walk(models).use { files ->
                                files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach modelLoop@ { model ->
                                    val relative = models.relativize(model)
                                    val output = namespace.resolve("items").resolve(relative)
                                    if (output.exists()) {
                                        require("model" in resourceJson(output.readText()).jsonObject) { "Invalid existing item definition: $output" }
                                        return@modelLoop
                                    }
                                    val content = resourceJson(model.readText()).jsonObject
                                    val overrides = content["overrides"]?.jsonArray.orEmpty()
                                    val id = "${namespace.name}:item/${relative.toString().replace('\\', '/').removeSuffix(".json")}"
                                    if (content["parent"]?.jsonPrimitive?.content in setOf("builtin/entity", "minecraft:builtin/entity")) {
                                        if (legacyItemModels?.type == null && id in orphanBuiltinEntityIds) {
                                            itemNotes += ReportNote("Orphan item models",
                                                "Skipped 26.1.2 item definition for provably unregistered, unreferenced 1.21.1 builtin/entity item model `$id` ($model); 1.21.1 never loaded unregistered models/item JSONs as item roots")
                                            return@modelLoop
                                        }
                                        // 1.21.1 drew a `builtin/entity` item through its client extension's custom
                                        // renderer after the model's display transform; the generated item model does
                                        // the same, with this model (minus the removed marker parent) as its base.
                                        val reasonSuffix = legacyItemModels?.provenRegisteredItemsReason?.let { " (closed-world item proof unavailable: $it)" } ?: ""
                                        val type = legacyItemModels?.type
                                            ?: throw IllegalArgumentException("Special item renderer requires an explicit target definition: $model$reasonSuffix")
                                        val baseModel = buildJsonObject { put("type", type); put("base", id) }
                                        val selected = if (overrides.isEmpty()) baseModel else predicateDefinition(overrides.map { it.jsonObject }, baseModel, model)
                                        update(model, json.encodeToString(JsonObject.serializer(), JsonObject(content - "parent" - "overrides")) + "\n", "neo2612-legacy-item-renderer-base")
                                        update(output, json.encodeToString(JsonObject.serializer(), buildJsonObject { put("model", selected) }) + "\n",
                                            if (overrides.isEmpty()) "neo2612-legacy-item-renderer" else "neo2612-item-predicate-source")
                                        return@modelLoop
                                    }
                                // The parent chain: the project's own models, then the first model the project does not
                                // declare, a 1.21.1 vanilla model (Neo2612VanillaBuiltinItemModels).
                                var ancestor = content["parent"]?.jsonPrimitive?.content?.let { if (':' in it) it else "minecraft:$it" }
                                val visited = mutableSetOf<String>()
                                while (ancestor != null && visited.add(ancestor)) {
                                    val ancestorId: String = ancestor
                                    val ancestorFile = roots.map { it.resolve("assets").resolve(ancestorId.substringBefore(':')).resolve("models").resolve(ancestorId.substringAfter(':') + ".json") }
                                        .firstOrNull { it.isRegularFile() } ?: break
                                    val ancestorDoc = resourceJson(ancestorFile.readText()).jsonObject
                                    val next = ancestorDoc["parent"]?.jsonPrimitive?.content
                                    if (next in setOf("builtin/entity", "minecraft:builtin/entity")) {
                                        val type = legacyItemModels?.type
                                            ?: throw IllegalArgumentException("Item model inherits a special item renderer and needs its own target definition: $model")
                                        val baseModel = buildJsonObject { put("type", type); put("base", id) }
                                        val selected = if (overrides.isEmpty()) baseModel else predicateDefinition(overrides.map { it.jsonObject }, baseModel, model)
                                        if (ancestorFile !in updates) {
                                            update(ancestorFile, json.encodeToString(JsonObject.serializer(), JsonObject(ancestorDoc - "parent")) + "\n", "neo2612-legacy-item-renderer-base")
                                        }
                                        if (overrides.isNotEmpty()) {
                                            update(model, json.encodeToString(JsonObject.serializer(), JsonObject(content - "overrides")) + "\n", "neo2612-item-predicate-source")
                                        }
                                        update(output, json.encodeToString(JsonObject.serializer(), buildJsonObject { put("model", selected) }) + "\n",
                                            if (overrides.isEmpty()) "neo2612-legacy-item-renderer" else "neo2612-item-predicate-source")
                                        return@modelLoop
                                    }
                                    ancestor = next?.let { if (':' in it) it else "minecraft:$it" }
                                }
                                val vanilla = ancestor?.let(Neo2612VanillaBuiltinItemModels::lookup)
                                if (ancestor != null && vanilla != null) {
                                    // 1.21.1 drew this item through its client extension's custom renderer after the display
                                    // transform the chain resolves; 26.1.2 dropped builtin/entity from the vanilla model.
                                    val type = legacyItemModels?.type ?: throw IllegalArgumentException(
                                        "Item model inherits the 1.21.1 builtin/entity renderer through $ancestor and needs an explicit target definition: $model")
                                    require(vanilla.sameResolution) {
                                        "Item model inherits the 1.21.1 builtin/entity renderer through $ancestor, whose 26.1.2 model resolves other display transforms or textures: $model"
                                    }
                                    val itemPath = relative.toString().replace('\\', '/').removeSuffix(".json")
                                    require(namespace.name == Neo2612ModMetadata.modIdOrNull(project) && itemPath in legacyItemModels?.customRendererItems.orEmpty()) {
                                        "Item model inherits the 1.21.1 builtin/entity renderer through $ancestor, and the custom renderer its item ran in 1.21.1 " +
                                            "cannot be identified: $model"
                                    }
                                    val baseModel = buildJsonObject { put("type", type); put("base", id); put("custom_renderer_required", true) }
                                    val selected = if (overrides.isEmpty()) baseModel else predicateDefinition(overrides.map { it.jsonObject }, baseModel, model)
                                    if (overrides.isNotEmpty()) {
                                        update(model, json.encodeToString(JsonObject.serializer(), JsonObject(content - "overrides")) + "\n", "neo2612-item-predicate-source")
                                    }
                                    update(output, json.encodeToString(JsonObject.serializer(), buildJsonObject { put("model", selected) }) + "\n",
                                        if (overrides.isEmpty()) "neo2612-legacy-item-renderer" else "neo2612-item-predicate-source")
                                    itemNotes += ReportNote("Item models", "`$id` reached builtin/entity in 1.21.1 through ${vanilla.chain.joinToString(" > ")}; its item " +
                                        "($itemPath, a replica custom-renderer item) draws through the generated custom renderer item model with this model as the base, whose " +
                                        "26.1.2 chain resolves the same display transforms, gui_light and textures; the item model fails if the rendered item has no custom " +
                                        "renderer" + (if (vanilla.added2612.isNotEmpty()) ". Platform-wide (vanilla 26.1.2 items of the same parent too): the 26.1.2 parent " +
                                        "adds the display contexts ${vanilla.added2612.joinToString()}, which 1.21.1 did not have" else ""))
                                    return@modelLoop
                                }
                                // An item model reaching NeoForge 21.1 custom geometry renders through the legacy geometry item type.
                                legacyGeometry?.itemModel(project, roots, id, overridesTransported = true, reference = ::modelReference)?.let { geometry ->
                                    val selected = if (overrides.isEmpty()) geometry else predicateDefinition(overrides.map { it.jsonObject }, geometry, model)
                                    update(output, json.encodeToString(JsonObject.serializer(), buildJsonObject { put("model", selected) }) + "\n", Neo2612LegacyGeometryResources.RULE)
                                    return@modelLoop
                                }
                                var selected: JsonObject = modelReference(id)
                                // 1.21.1 trim_type overrides select by trim material in 26.1.2 (Neo2612TrimMaterials).
                                val trimmed = trims.select(id, model, overrides.map { it.jsonObject }, selected, trimMaterials, ::modelReference)
                                if (trimmed != null) {
                                    selected = trimmed
                                    update(model, json.encodeToString(JsonObject.serializer(), JsonObject(content - "overrides")) + "\n", Neo2612TrimMaterials.RULE)
                                } else if (overrides.isNotEmpty()) {
                                    selected = predicateDefinition(overrides.map { it.jsonObject }, selected, model)
                                    update(model, json.encodeToString(JsonObject.serializer(), JsonObject(content - "overrides")) + "\n", "neo2612-item-predicate-source")
                                }
                                val definition = buildJsonObject { put("model", selected) }
                                update(output, json.encodeToString(JsonObject.serializer(), definition) + "\n", "neo2612-item-definition")
                            }
                            }
                        }
                    }
                }
                // 1.21.1 armour trim pattern sprites the project's armor_trims atlas names moved in 26.1.2 (Neo2612TrimMaterials).
                val trimAtlas = root.resolve("assets/minecraft/atlases/armor_trims.json")
                if (trimAtlas.isRegularFile()) trims.atlas(trimAtlas, { file -> updates[file] ?: file.readText() }, roots, trimPatterns, assetNamespaces)?.let { (migrated, copies) ->
                    update(trimAtlas, json.encodeToString(JsonObject.serializer(), migrated) + "\n", Neo2612TrimMaterials.RULE)
                    trimTextures += copies
                }
                // 1.21.1 paletted item sprites of the project's blocks atlas that 26.1.2 draws from its items atlas (Neo2612TrimMaterials).
                trims.itemAtlas(root, roots) { file -> updates[file] ?: file.readText() }.forEach { (file, text) -> update(file, text, Neo2612TrimMaterials.RULE) }
                // 1.21.1 vanilla texture and model ids that 26.1.2 renamed or dropped, after the item definitions above.
                errors += Neo2612VanillaResources.migrate(root, { file -> updates[file] ?: file.readText() }, updates.keys.toList(), { file, text ->
                    update(file, text, "neo2612-vanilla-resource-rename")
                }, spawnEggNamespace = if (visuals?.spawnEggs == true) Neo2612ModMetadata.modIdOrNull(project) else null,
                    // A resource the published jar leaves out reaches no player or consumer (lead decision 8).
                    excluded = { file -> Neo2612PublishedResources.exclusion(project, root.relativize(file).toString().replace('\\', '/')) },
                    carried = { file, reasons, exclusion ->
                        val relative = root.relativize(file).toString().replace('\\', '/')
                        dimensionNotes += ReportNote(Neo2612PublishedResources.SECTION, "$relative (${project.relativize(root).toString().replace('\\', '/')}) " +
                            "is carried unchanged: ${reasons.joinToString("; ")}; the published jar leaves it out ($exclusion), so only the project's own " +
                            "development runs load it, as they loaded the 1.21.1 file")
                    })
                // Recipe ingredients and bound loot predicates use the target codecs.
                val data = root.resolve("data")
                // 1.21.1 trim materials keep their asset name and description in 26.1.2 (Neo2612TrimMaterials).
                for (material in trimMaterials.values.filter { it.file.startsWith(root) }) {
                    update(material.file, json.encodeToString(JsonObject.serializer(), trims.migrated(material.file)) + "\n", Neo2612TrimMaterials.RULE)
                }
                // Dimension types changed codec (Neo2612DimensionTypes); 26.1.2 runs no DataFixer over them.
                try {
                    dimensionNotes += dimensionTypes.migrate(project, root, { file -> updates[file] ?: file.readText() }, { file, text ->
                        update(file, text, "neo2612-dimension-type")
                    }) { id -> Neo2612LevelInternals.naturalCoverage(project, id, mixins) }
                } catch (error: IllegalArgumentException) {
                    errors += error.message ?: "Unsupported dimension type in $root"
                }
                // Function files name game rules by their 1.21.1 names (Neo2612GameRuleFunctions); 26.1.2 loads them unchanged.
                try {
                    functionNotes += gameRuleFunctions.migrate(project, root, { file -> updates[file] ?: file.readText() }) { file, text ->
                        update(file, text, "neo2612-function-gamerules")
                    }
                } catch (error: IllegalArgumentException) {
                    errors += error.message ?: "Unsupported game rule command in $root"
                }
                try {
                    functionNotes += Neo2612CuriosFunctions.migrate(root, { file -> updates[file] ?: file.readText() }) { file, text ->
                        update(file, text, "neo2612-curios-function")
                    }
                } catch (error: IllegalArgumentException) {
                    errors += error.message ?: "Unsupported Curios command in $root"
                }
                // The project's own recipe types: ingredient keys bound to their serializer sources.
                val recipeFields = if (data.isDirectory()) Neo2612RecipeJsonFields(project) else null
                if (data.isDirectory()) Files.list(data).use { namespaces ->
                    namespaces.filter { it.isDirectory() }.sorted().forEach { namespace ->
                        for (kind in listOf("configured_feature", "placed_feature")) {
                            val features = namespace.resolve("worldgen/$kind")
                            if (features.isDirectory()) Files.walk(features).use { files ->
                                files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { file ->
                                    val before = resourceJson(updates[file] ?: file.readText())
                                    val migrated = Neo2612WorldgenData.feature(before, file.toString(), vanillaGrassIsOverridden, featureCodecs)
                                    if (migrated != before) {
                                        update(file, json.encodeToString(JsonElement.serializer(), migrated) + "\n", Neo2612WorldgenData.RULE)
                                    }
                                    val (after, usesLegacyPatch) = Neo2612RandomPatches.resource(project, migrated)
                                    if (usesLegacyPatch) {
                                        if (after != migrated) update(file, json.encodeToString(JsonElement.serializer(), after) + "\n", "neo2612-random-patch")
                                        Neo2612RandomPatches.support(project).forEach { (source, text) -> update(source, text, "neo2612-random-patch") }
                                    }
                                }
                            }
                        }
                        val biomes = namespace.resolve("worldgen/biome")
                        if (biomes.isDirectory()) Files.walk(biomes).use { files ->
                            files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { file ->
                                val before = resourceJson(updates[file] ?: file.readText()).jsonObject
                                val after = Neo2612WorldgenData.biome(before, file.toString(), vanillaSeagrassIsOverridden)
                                if (after != before) {
                                    update(file, json.encodeToString(JsonObject.serializer(), after) + "\n", Neo2612WorldgenData.RULE)
                                }
                            }
                        }
                        val noiseSettings = namespace.resolve("worldgen/noise_settings")
                        if (noiseSettings.isDirectory()) Files.walk(noiseSettings).use { files ->
                            files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach noiseLoop@ { file ->
                                val before = resourceJson(updates[file] ?: file.readText()).jsonObject
                                val after = try {
                                    Neo2612NoiseSettings.migrate(before, file.toString())
                                } catch (failure: IllegalArgumentException) {
                                    val relative = root.relativize(file).toString().replace('\\', '/')
                                    val exclusion = Neo2612PublishedResources.exclusion(project, relative) ?: throw failure
                                    dimensionNotes += ReportNote(Neo2612PublishedResources.SECTION, "$relative (${project.relativize(root).toString().replace('\\', '/')}) " +
                                        "is carried unchanged: ${failure.message}; the published jar leaves it out ($exclusion), so only the project's own " +
                                        "development runs load it, as they loaded the 1.21.1 file")
                                    return@noiseLoop
                                }
                                if (after != before) update(file, json.encodeToString(JsonObject.serializer(), after) + "\n", Neo2612NoiseSettings.RULE)
                            }
                        }
                        val lootTables = namespace.resolve("loot_table")
                        if (lootTables.isDirectory()) Files.walk(lootTables).use { files ->
                            files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { migrateLoot(it) }
                        }
                        val recipes = namespace.resolve("recipe")
                        if (recipes.isDirectory()) Files.walk(recipes).use { files ->
                            files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach recipeLoop@ { file ->
                                val content = resourceJson(file.readText()).jsonObject
                                val migrated = try {
                                    Neo2612RecipeData.migrate(content, file.toString(), recipeFields, smithingPatterns)
                                } catch (failure: IllegalArgumentException) {
                                    // A resource the published jar leaves out reaches no player or consumer (lead decision 8).
                                    val relative = root.relativize(file).toString().replace('\\', '/')
                                    val exclusion = Neo2612PublishedResources.exclusion(project, relative) ?: throw failure
                                    dimensionNotes += ReportNote(Neo2612PublishedResources.SECTION, "$relative (${project.relativize(root).toString().replace('\\', '/')}) " +
                                        "is carried unchanged: ${failure.message}; the published jar leaves it out ($exclusion), so only the project's own " +
                                        "development runs load it, as they loaded the 1.21.1 file")
                                    return@recipeLoop
                                }
                                val target = if (migrated != null) {
                                    tagProviders?.reconcileShapedRecipe(project, roots, file, migrated) ?: migrated
                                } else {
                                    content
                                }
                                val referenced = Neo2612RecipeData.referencedTags(
                                    target,
                                    recipeFields,
                                    includeExternalStandard = migrated == null
                                )
                                referenced.mapNotNullTo(legacyRecipeTags) { Neo2612RecipeTagAliases.legacyTag(it.content) }
                                if (migrated != null && target != content) {
                                    update(file, json.encodeToString(JsonObject.serializer(), target) + "\n", "neo2612-recipe-ingredients")
                                }
                            }
                        }
                    }
                }
                val toml = root.resolve("META-INF/neoforge.mods.toml")
                if (toml.exists()) {
                    var dependency: String? = null
                    val result = toml.readText().lineSequence().mapNotNull { line ->
                        if (line.trimStart().startsWith('#')) return@mapNotNull line
                        if (line.trimStart().startsWith("[[")) dependency = null
                        Regex("""^\s*modId\s*=\s*["']([^"']+)["']""").find(line)?.let { dependency = it.groupValues[1] }
                        when {
                            Regex("""^\s*modLoader\s*=""").containsMatchIn(line) -> {
                                require(Regex("""["']javafml["']""").containsMatchIn(line)) { "Unsupported language loader: $line" }
                                null
                            }
                            Regex("""^\s*loaderVersion\s*=""").containsMatchIn(line) -> null
                            dependency in setOf("minecraft", "neoforge") && line.contains("versionRange") && !line.contains("${'$'}{") -> {
                                val range = if (dependency == "minecraft") context.target.minecraftRange else context.target.loaderRange
                                line.replace(Regex("""versionRange\s*=\s*["'][^"']*["']"""), "versionRange=\"$range\"")
                            }
                            else -> line.replace(Regex("""^(\s*version\s*=\s*["'])1\.21\.1(?=-)""")) {
                                it.groupValues[1] + context.target.coordinate.minecraft
                            }
                        }
                    }.joinToString("\n")
                    val declared = if (root == project.resolve("src/main/resources") && mixins != null) mixins.declare(project, result).also { mixinsDeclared = true } else result
                    update(toml, declared, "neo2612-mod-metadata")
                }
            } catch (error: IllegalArgumentException) {
                errors += error.message ?: "Unsupported resource contract in $root"
            }
        }
        if (errors.isEmpty()) try {
            Neo2612RecipeTagAliases.plan(project, roots, legacyRecipeTags) { file -> updates[file] ?: file.readText() }
                .forEach { (file, content) -> update(file, json.encodeToString(JsonObject.serializer(), content) + "\n", Neo2612RecipeTagAliases.RULE) }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot preserve the original common recipe tag: ${error.message}"
        }
        if (errors.isEmpty()) try {
            Neo2612RemovedVanillaTags.plan(project, roots, { file -> updates[file] ?: file.readText() }, ::resourceJson)
                .forEach { (file, content) -> update(file, json.encodeToString(JsonObject.serializer(), content) + "\n", Neo2612RemovedVanillaTags.RULE) }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot restore removed vanilla tag: ${error.message}"
        }
        if (errors.isEmpty()) try {
            Neo2612DataComponentResources.plan(roots, { file -> updates[file] ?: file.readText() }, ::resourceJson)
                .forEach { (file, content) -> update(file, json.encodeToString(JsonElement.serializer(), content) + "\n", Neo2612DataComponentResources.RULE) }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot migrate 1.21.1 data component resources: ${error.message}"
        }
        if (errors.isEmpty()) try {
            Neo2612LegacyLootTables.moves(roots).forEach { (from, to) -> migrateLoot(from, to) }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot transport legacy loot tables: ${error.message}"
        }
        if (errors.isEmpty()) try {
            val optionalConditions = Neo2612OptionalDataConditions.plan(project, roots, { file -> updates[file] ?: file.readText() }, ::resourceJson)
            for ((file, content) in optionalConditions.updates) {
                update(file, json.encodeToString(JsonObject.serializer(), content) + "\n", Neo2612OptionalDataConditions.RULE)
            }
            lootNotes += optionalConditions.notes
        } catch (error: IllegalArgumentException) {
            errors += "Cannot guard optional integration data resources: ${error.message}"
        }
        if (errors.isEmpty()) try {
            val dimensionTags = Neo2612DimensionTags.plan(project, roots, { file -> updates[file] ?: file.readText() }, ::resourceJson)
            for ((file, content) in dimensionTags.updates) {
                update(file, json.encodeToString(JsonObject.serializer(), content) + "\n", Neo2612DimensionTags.RULE)
            }
            dimensionTags.supportSource?.let { (source, text) ->
                require((updates[source] ?: source.takeIf { it.exists() }?.readText())?.let { it == text } != false) {
                    "Dimension tag support conflicts with existing source: $source"
                }
                update(source, text, Neo2612DimensionTags.RULE)
            }
            tagNotes += dimensionTags.notes
        } catch (error: IllegalArgumentException) {
            errors += "Cannot migrate dimension tag resources: ${error.message}"
        }
        if (errors.isEmpty()) try {
            val biomeTags = Neo2612BiomeTags.plan(project, roots, { file -> updates[file] ?: file.readText() }, ::resourceJson)
            for ((file, content) in biomeTags.updates) {
                update(file, json.encodeToString(JsonObject.serializer(), content) + "\n", Neo2612BiomeTags.RULE)
            }
            tagNotes += biomeTags.notes
        } catch (error: IllegalArgumentException) {
            errors += "Cannot migrate biome tag resources: ${error.message}"
        }
        if (errors.isEmpty() && moveGeckoLibAssets()) try {
            for ((from, to) in Neo2612GeckoLibAssets.plan(roots)) {
                require(from !in updates && from !in resourceMoves && to !in updates && to !in resourceMoves.values) {
                    "GeckoLib asset conflicts with another resource edit: $from -> $to"
                }
                resourceMoves[from] = to
                changes += Change(to, 1, "Move GeckoLib asset to the 26.1.2 loader directory", "",
                    from.readText(), Confidence.HIGH, Neo2612GeckoLibAssets.RULE)
            }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot transport GeckoLib assets: ${error.message}"
        }
        if (errors.isEmpty()) try {
            val loot = Neo2612GlobalLootResources.plan(project, roots) { file -> updates[file] ?: file.readText() }
            for ((file, text) in loot.updates) update(file, text, Neo2612GlobalLootResources.RULE)
            for ((from, to) in loot.moves) {
                require(to !in updates && to !in resourceMoves.values && from !in updates) { "Global loot archive conflicts with another resource edit: $from -> $to" }
                resourceMoves[from] = to
                changes += Change(to, 1, "Retain source global loot selection outside active 26.1.2 modifier discovery", "", from.readText(), Confidence.HIGH, Neo2612GlobalLootResources.RULE)
            }
            lootNotes += loot.notes
        } catch (error: IllegalArgumentException) {
            errors += "Cannot transport global loot selection: ${error.message}"
        }
        if (errors.isEmpty()) try {
            migrateEnumExtensions(roots, { file -> updates[file] ?: file.readText() }, json) { file, text ->
                update(file, text, "neo2612-enum-extensions")
            }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot migrate META-INF/enumextensions.json: ${error.message}"
        }
        if (errors.isEmpty()) try {
            tagNotes += Neo2612BlockTagRenames.resources(roots, { file -> updates[file] ?: file.readText() },
                { file, text -> update(file, text, Neo2612BlockTagRenames.RULE) },
                { from, to ->
                    require(to !in updates && to !in resourceMoves.values) { "Renamed block tag conflicts with a planned resource: $to" }
                    resourceMoves[from] = to
                })
        } catch (error: IllegalArgumentException) {
            errors += "Cannot transport block tag identities: ${error.message}"
        }
        // The legacy baked model runtime's cutout sprite copies, after the vanilla texture renames of the definition above.
        if (errors.isEmpty() && cutoutAtlas != null) try {
            cutoutAtlas.migrate(project, baseRoots, { file -> updates[file] ?: file.readText() }) { file, text -> update(file, text, Neo2612CutoutAtlas.RULE) }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot add the legacy cutout sprite source to the blocks atlas: ${error.message}"
        }
        if (errors.isEmpty()) try {
            val standaloneAliases = if (Neo2612BlockModelAtlases.hasStandaloneUsers(project)) {
                Neo2612BlockModelAtlases.standaloneItemAliases(project, baseRoots) { file -> updates[file] ?: file.readText() }
            } else emptyMap()
            itemNotes += Neo2612BlockModelAtlases.migrate(project, baseRoots, { file -> updates[file] ?: file.readText() },
                { file -> file in updates || file.isRegularFile() }, cutoutAtlas, standaloneAliases, embeddedRoots) { file, text -> update(file, text, Neo2612BlockModelAtlases.RULE) }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot transport block model texture atlases: ${error.message}"
        }
        if (errors.isEmpty()) try {
            Neo2612LegacyModelMaterialDefaults.migrate(roots, { file -> updates[file] ?: file.readText() }) { file, text ->
                update(file, text, Neo2612LegacyModelMaterialDefaults.RULE)
            }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot preserve legacy material defaults: ${error.message}"
        }
        if (errors.isEmpty()) try {
            Neo2612VanillaSoundAssets.migrate(roots, { file -> updates[file] ?: file.readText() }, ::resourceJson, json) { file, text ->
                update(file, text, Neo2612VanillaSoundAssets.RULE)
            }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot migrate vanilla sound asset paths: ${error.message}"
        }
        // Block state variants whose model reaches NeoForge 21.1 custom geometry bake through the legacy geometry type.
        if (errors.isEmpty() && legacyGeometry != null) try {
            legacyGeometry.migrateBlockStates(project, roots, { file -> updates[file] ?: file.readText() }, mixins) { file, text -> update(file, text, Neo2612LegacyGeometryResources.RULE) }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot rewrite block states of 1.21.1 custom geometry: ${error.message}"
        }
        // The project's own mixin configurations: refmap declarations the migrated build provably does not emit.
        val refmapNotes = mutableListOf<ReportNote>()
        if (errors.isEmpty()) try {
            for ((configuration, retired) in mixins?.retired(project).orEmpty()) {
                val file = roots.map { it.resolve(configuration) }.firstOrNull { it.isRegularFile() }
                    ?: project.resolve("src/main/resources/$configuration")
                val model = resourceJson(updates[file] ?: file.readText()).jsonObject.toMutableMap()
                val sections = Neo2612GeneratedMixins.Side.entries.map { it.array }
                val removed = mutableListOf<String>()
                for (key in sections) {
                    val entries = model[key] as? JsonArray ?: continue
                    model[key] = JsonArray(entries.filterNot { entry ->
                        val member = entry.jsonPrimitive.content
                        (member in retired).also { if (it) removed += member }
                    })
                }
                require(removed.size == retired.size && removed.toSet() == retired) {
                    "Mixin configuration $configuration does not list each retired accessor exactly once"
                }
                update(file, json.encodeToString(JsonObject.serializer(), JsonObject(model)) + "\n", "neo2612-retired-mixin")
            }
            val tomls = buildList {
                listOf(project.resolve("src/main/resources/META-INF/neoforge.mods.toml"), project.resolve("src/main/templates/META-INF/neoforge.mods.toml"))
                    .filter { it.isRegularFile() }.mapTo(this) { updates[it] ?: it.readText() }
                Neo2612ModMetadata.processedDescriptor(project)?.let { add(it) }
            }
            val build = refmapBuild?.takeIf { write }?.let { resolver -> { resolver(project) } }
            refmapNotes += Neo2612MixinRefmaps.migrate(project, roots, tomls, build, { file -> updates[file] ?: file.readText() }) { file, text ->
                update(file, text, "neo2612-mixin-refmap")
            }
        } catch (error: Exception) {
            errors += "Cannot migrate mixin refmap declarations: ${error.message}"
        }
        val optionalMixinNotes = mutableListOf<ReportNote>()
        if (errors.isEmpty()) try {
            val tomls = buildList {
                listOf(project.resolve("src/main/resources/META-INF/neoforge.mods.toml"), project.resolve("src/main/templates/META-INF/neoforge.mods.toml"))
                    .filter { it.isRegularFile() }.mapTo(this) { updates[it] ?: it.readText() }
                Neo2612ModMetadata.processedDescriptor(project)?.let { add(it) }
            }
            optionalMixinNotes += Neo2612OptionalMixinPlugins.migrate(project, roots, tomls, { file -> updates[file] ?: file.readText() }) { file, text, rule ->
                update(file, text, rule)
            }
        } catch (error: Exception) {
            errors += "Cannot configure optional target mixin plugins: ${error.message}"
        }
        val coremodNotes = mutableListOf<ReportNote>()
        val hooks = coremods?.plan(project)?.hooks.orEmpty()
        if (errors.isEmpty() && hooks.isNotEmpty()) try {
            val generated = requireNotNull(mixins) { "Coremod translations need the generated mixin registry" }
            confirmCoremodHooks(project, hooks, generated, coremodNotes) { file, content -> update(file, content, "neo2612-coremods") }
        } catch (error: Exception) {
            errors += "Cannot translate JavaScript coremods: ${error.message}"
        }
        // Generated mixins: one separate configuration, declared by the main mods.toml (or its processed template).
        if (errors.isEmpty() && mixins != null && mixins.hasMain(project)) try {
            val (file, content) = requireNotNull(mixins.configuration(project))
            require(!file.exists() || file.readText() == content) { "Generated mixin configuration conflicts with an input file: $file" }
            update(file, content, "neo2612-generated-mixins")
            // A library port ships the configuration with its manifest; its consumers declare it (Neo2612LibraryMixinGuards).
            val manifest = mixins.libraryManifest(project)
            if (manifest != null) {
                require(!manifest.first.exists() || manifest.first.readText() == manifest.second) { "Library mixin manifest conflicts with an input file: ${manifest.first}" }
                update(manifest.first, manifest.second, LibraryMixins.RULE)
            } else if (!mixinsDeclared) {
                val template = project.resolve("src/main/templates/META-INF/neoforge.mods.toml")
                require(template.isRegularFile()) { "Generated mixins need a neoforge.mods.toml to declare ${mixins.configName(project)}" }
                update(template, mixins.declare(project, template.readText()), "neo2612-generated-mixins")
            }
        } catch (error: IllegalArgumentException) {
            errors += error.message ?: "Cannot declare generated mixins"
        }
        // Mixins owned by the mod of another source set (a library's test mod): its own configuration and mods.toml.
        if (errors.isEmpty() && mixins != null) try {
            for (owned in mixins.ownedConfigurations(project)) {
                require(!owned.file.exists() || owned.file.readText() == owned.text) { "Generated mixin configuration conflicts with an input file: ${owned.file}" }
                update(owned.file, owned.text, "neo2612-generated-mixins")
                require(owned.toml.isRegularFile()) { "Generated mixins of the ${owned.owner.modId} mod need its neoforge.mods.toml: ${owned.toml}" }
                update(owned.toml, mixins.declare(project, updates[owned.toml] ?: owned.toml.readText(), owned.owner), "neo2612-generated-mixins")
            }
        } catch (error: IllegalArgumentException) {
            errors += error.message ?: "Cannot declare generated mixins"
        }
        // The ingredients of this mod's trim materials become their items' provides_trim_material component.
        if (errors.isEmpty()) try {
            trims.generated(project, trimMaterials)?.let { (file, content) ->
                if (file.exists() && file.readText() != content) errors += "Generated trim material ingredients conflict with an input file: $file"
                else update(file, content, Neo2612TrimMaterials.RULE)
            }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot prove trim material transport: ${error.message}"
        }
        if (errors.isEmpty()) for ((file, content) in visuals?.generated(project).orEmpty()) {
            require(!file.exists() || file.readText() == content) { "Generated item visual helper conflicts with an input file: $file" }
            if (!file.exists()) update(file, content, "neo2612-item-predicate-helper")
        }
        if (errors.isEmpty()) visuals?.datagenContract(project)?.let { (file, content) ->
            if (file.exists() && file.readText() != content) errors += "Generated item visual contract conflicts with an input file: $file"
            else if (!file.exists()) update(file, content, "neo2612-item-visual-datagen-contract")
        }
        val binaries = linkedMapOf<Path, ByteArray>()
        // This project's 1.21.1 trim pattern textures, copied byte for byte to the 26.1.2 sprite paths (Neo2612TrimMaterials#atlas).
        if (errors.isEmpty()) for ((file, bytes) in trimTextures) {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            binaries[file] = bytes
            changes += Change(file, 1, "Copy this project's 1.21.1 trim pattern texture to its 26.1.2 sprite path", "", "sha256=$digest (${bytes.size} bytes)",
                Confidence.HIGH, Neo2612TrimMaterials.RULE)
        }
        if (errors.isEmpty()) gameTestStructures(project, binaries, changes, errors)
        if (errors.isEmpty()) for (output in equipment?.outputs.orEmpty()) {
            // Equipment JSON and pixel-identical layer textures (Neo2612ArmorMaterials); an input file must already hold the same bytes.
            if (output.file.exists()) {
                if (!output.file.readBytes().contentEquals(output.bytes)) errors += "Generated equipment asset conflicts with an input file: ${output.file}"
                continue
            }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(output.bytes).joinToString("") { "%02x".format(it) }
            binaries[output.file] = output.bytes
            changes += Change(output.file, 1, output.description, "", "sha256=$digest (${output.bytes.size} bytes)", Confidence.HIGH, "neo2612-equipment-assets")
        }
        // 1.21.1 template_spawn_egg textures, copied byte for byte into this mod (Neo2612SpawnEggs, vanilla-spawn-egg-textures.json).
        val eggNamespace = if (visuals?.spawnEggs == true) Neo2612ModMetadata.modIdOrNull(project) else null
        val eggOwners = listOfNotNull(eggNamespace?.let { Neo2612GeneratedMixins.Owner("main", it) }) + spawnEggs?.libraryAssetOwners().orEmpty()
        if (errors.isEmpty()) for (owner in eggOwners) for ((path, texture) in Neo2612VanillaResources.spawnEggTextures(owner.modId)) {
            val (bytes, digest) = texture
            val file = project.resolve("src/${owner.sourceSet}/resources").resolve(path)
            if (file.exists()) {
                if (!file.readBytes().contentEquals(bytes)) errors += "Spawn egg texture $file already exists with other bytes than the 1.21.1 template texture (sha256 $digest)"
                continue
            }
            binaries[file] = bytes
            changes += Change(file, 1, "Copy the 1.21.1 template_spawn_egg texture from minecraft_1.21.1_client.jar (sha256 ${Neo2612VanillaResources.sourceSha256})",
                "", "sha256=$digest (${bytes.size} bytes)", Confidence.HIGH, "neo2612-spawn-egg-textures")
        }
        if (errors.isEmpty()) {
            val modelSources = itemRoots.generated() + spawnEggs?.libraryAssetOwners().orEmpty()
                .flatMap { itemRoots.supportSources(it).entries }.associate { it.toPair() }
            for ((file, content) in modelSources) {
                if (file.exists() && file.readText() != content) errors += "Registered item model support conflicts with input: $file"
                else update(file, content, "neo2612-registered-item-model-roots")
            }
        }
        if (errors.isEmpty()) try {
            for (module in listOf(project, GradleModLayout.modModule(project)).distinct()) {
                val retained = Neo2612RetainedResources.plan(module) { file -> updates[file] ?: file.readText() } ?: continue
                update(retained.build, retained.script, Neo2612RetainedResources.RULE)
                for ((from, to) in retained.moves) {
                    require(from !in updates && from !in resourceMoves && to !in resourceMoves.values && to !in updates) {
                        "Retained datagen resource conflicts with another resource edit: $from -> $to"
                    }
                    resourceMoves[from] = to
                    changes += Change(to, 1, "Preserve input data outside the native datagen output directory",
                        module.relativize(from).toString(), module.relativize(to).toString(), Confidence.HIGH, Neo2612RetainedResources.RULE)
                }
            }
        } catch (error: IllegalArgumentException) {
            errors += "Cannot retain input datagen resources: ${error.message}"
        }
        if (errors.isEmpty()) for (root in roots) for (packDir in listOf("assets", "data")) {
            val dir = root.resolve(packDir)
            if (!dir.isDirectory()) continue
            for (entry in dir.listDirectoryEntries().sorted()) {
                if (!Files.isRegularFile(entry, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue
                if (namespaceRootLicense.containsMatchIn(entry.name)) continue
                val packRelative = "$packDir/${entry.name}"
                if (isReferencedInSources(project, packRelative)) continue
                resourceDeletes.add(entry)
                val rel = project.relativize(entry).toString().replace('\\', '/')
                changes += Change(
                    entry,
                    1,
                    "Remove unreferenced non-directory file from resource pack namespace root $packDir/ (rejected by Minecraft PathPackResources)",
                    rel,
                    "",
                    Confidence.HIGH,
                    "neo2612-namespace-root-stray-file"
                )
                namespaceRootNotes += ReportNote(
                    "Resource pack namespace roots",
                    "Removed unreferenced non-directory entry `$rel` directly under `$packDir/`; Minecraft PathPackResources requires namespace directories and rejects regular files at pack roots."
                )
            }
        }
        if (write && errors.isEmpty()) resourceDeletes.forEach { Files.deleteIfExists(it) }
        if (write && errors.isEmpty()) resourceMoves.forEach { (from, to) -> to.parent.createDirectories(); Files.move(from, to) }
        if (write && errors.isEmpty()) updates.forEach { (file, content) -> file.parent.createDirectories(); file.writeText(content) }
        if (write && errors.isEmpty()) binaries.forEach { (file, content) -> file.parent.createDirectories(); file.writeBytes(content) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors,
            notes = if (errors.isEmpty()) dimensionNotes + functionNotes + itemNotes + tagNotes + lootNotes + namespaceRootNotes + refmapNotes + optionalMixinNotes + coremodNotes + mixins?.notes(project).orEmpty() +
                legacyGeometry?.notes(project).orEmpty() + trims.notes() else emptyList())
    }

    private fun isReferencedInSources(project: Path, relativePath: String): Boolean {
        val candidates = mutableListOf<Path>()
        val src = project.resolve("src")
        if (src.isDirectory()) {
            Files.walk(src).use { stream ->
                stream.filter { it.isRegularFile() && it.extension in setOf("java", "kt", "gradle", "kts") }
                    .forEach { candidates.add(it) }
            }
        }
        listOf(project.resolve("build.gradle"), project.resolve("build.gradle.kts"))
            .filter { it.isRegularFile() }
            .forEach { candidates.add(it) }
        return candidates.any { file ->
            relativePath in file.readText().replace('\\', '/')
        }
    }

    /**
     * Each value hook of [Neo2612Coremods] becomes its generated `@ModifyVariable` mixin once the port's resolved 26.1.2
     * runtime closure shows the same method without exception handlers, with the same real instructions (labels, lines and
     * frames aside) up to and including the hooked load, and with that load as the slot's last use: the ordinal then
     * selects the same load of the same value, whose hooked result nothing else can observe through the slot.
     */
    private fun confirmCoremodHooks(project: Path, hooks: List<Neo2612Coremods.ValueHook>, generated: Neo2612GeneratedMixins,
                                    notes: MutableList<ReportNote>, emit: (Path, String) -> Unit) {
        val closure = requireNotNull(targetRuntime) { "Coremod translations need the 26.1.2 runtime closure" }(project)
        val stage = project.resolve(".modporter/coremods/target")
        stage.createDirectories()
        val classes = stage.resolve("classes.txt")
        classes.writeText(closure.joinToString("\n") + "\n")
        val probe = Neo2612Coremods.runProbe(stage, "MethodProbe", Neo2612Coremods.javaHome(25), closure,
            listOf(classes.toString()) + hooks.flatMap { listOf(it.owner, it.method, it.descriptor) })
        require(probe.getValue("schema").jsonPrimitive.content == "modporter.method-probe.v1")
        val methods = probe.getValue("methods").jsonArray.map { it.jsonObject }
        require(methods.size == hooks.size) { "The 26.1.2 method probe answered ${methods.size} of ${hooks.size} methods" }
        for ((hook, method) in hooks.zip(methods)) {
            val member = "${hook.owner}#${hook.method}${hook.descriptor}"
            require(method.getValue("status").jsonPrimitive.content == "present") {
                "JavaScript coremod `${hook.coremod}` changes $member, which the 26.1.2 runtime closure does not declare (${method.getValue("status").jsonPrimitive.content})"
            }
            val instructions = method.getValue("insns").jsonArray.map { it.jsonPrimitive.content }
            val load = hook.prefix.last()
            val position = instructions.indices.filter { instructions[it] == load }.getOrNull(hook.ordinal)
            require(position != null && Neo2612Coremods.real(instructions.subList(0, position + 1)) == hook.prefix &&
                method.getValue("tryCatchBlocks").jsonPrimitive.int == 0 && Neo2612Coremods.lastUse(instructions, position, hook.slot) &&
                (method.getValue("access").jsonPrimitive.int and 0x0008 != 0) == hook.static) {
                "JavaScript coremod `${hook.coremod}` hooks load ${hook.ordinal} of slot ${hook.slot} in $member, whose 26.1.2 instructions up to that load, " +
                    "exception handlers or later uses of the slot differ from 1.21.1 (1.21.1: ${hook.prefix.joinToString("; ")}; 26.1.2: " +
                    "${Neo2612Coremods.real(instructions.subList(0, (position ?: instructions.size - 1) + 1)).joinToString("; ")})"
            }
            val name = Neo2612Coremods.mixinName(hook)
            val source = Neo2612Coremods.mixinSource(hook)
            val classSource = method.getValue("classSource").jsonPrimitive.content
            val sha256 = method.getValue("classSha256").jsonPrimitive.content
            generated.register(project, Neo2612GeneratedMixins.Mixin(name, source, hook.owner.replace('/', '.'),
                "${hook.owner}.class in ${classSource.substringBefore("!/").substringAfterLast('\\').substringAfterLast('/')}", sha256,
                Neo2612Coremods.side(hook.owner), "JavaScript coremods"))
            val pkg = generated.packageName(project)
            val file = project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java")
            val content = source.replace("@PACKAGE@", pkg)
            require(!file.exists() || file.readText() == content) { "Generated coremod mixin conflicts with an input file: $file" }
            emit(file, content)
            notes += ReportNote(Neo2612Coremods.SECTION, "`${hook.coremod}`: $member has the same ${hook.prefix.size} real instructions up to load " +
                "${hook.ordinal} of slot ${hook.slot} on 1.21.1 (class sha256 ${hook.classSha256.take(16)}) and 26.1.2 (class sha256 ${sha256.take(16)}), " +
                "no exception handler and no later use of the slot; `$pkg.$name` applies ${hook.hookOwner.replace('/', '.')}.${hook.hook} at that load")
        }
    }

    /**
     * 1.21.1 GameTests loaded `<namespace>:<path>` from `gameteststructures/<path>.snbt` (the namespace is ignored)
     * before `data/<namespace>/structure/<path>.nbt`. 26.1.2 GameTest servers only load resource templates, as
     * binary NBT. Each structure a ported test names must therefore be a binary resource of its source set.
     */
    private fun migrateEnumExtensions(
        roots: List<Path>,
        read: (Path) -> String,
        prettyJson: kotlinx.serialization.json.Json,
        onUpdate: (Path, String) -> Unit
    ) {
        for (root in roots) {
            val file = root.resolve("META-INF/enumextensions.json")
            if (!file.isRegularFile()) continue
            val obj = resourceJson(read(file)) as? JsonObject
                ?: throw IllegalArgumentException("$file must contain a JSON object")
            val entries = obj["entries"] as? JsonArray ?: continue
            var changed = false
            val updatedEntries = buildList<kotlinx.serialization.json.JsonElement> {
                for (element in entries) {
                    val entry = element as? JsonObject ?: throw IllegalArgumentException("$file contains a non-object entry")
                    val enumTarget = (entry["enum"] as? JsonPrimitive)?.contentOrNull
                    if (enumTarget == "net/minecraft/client/RecipeBookCategories") {
                        changed = true
                        continue
                    }
                    if (enumTarget == "net/minecraft/client/model/HumanoidModel\$ArmPose" &&
                        (entry["constructor"] as? JsonPrimitive)?.contentOrNull == "(ZLnet/neoforged/neoforge/client/IArmPoseTransformer;)V"
                    ) {
                        val updatedMap = entry.toMutableMap()
                        updatedMap["constructor"] = JsonPrimitive("(ZZLnet/neoforged/neoforge/client/IArmPoseTransformer;)V")
                        val params = entry["parameters"]
                        if (params is JsonArray && params.size == 2) {
                            updatedMap["parameters"] = JsonArray(listOf(params[0], JsonPrimitive(false), params[1]))
                        }
                        add(JsonObject(updatedMap))
                        changed = true
                    } else {
                        add(entry)
                    }
                }
            }
            if (changed) {
                val nextObj = obj.toMutableMap().apply { put("entries", JsonArray(updatedEntries)) }
                onUpdate(file, prettyJson.encodeToString(JsonObject.serializer(), JsonObject(nextObj)) + "\n")
            }
        }
    }

    private fun gameTestStructures(project: Path, binaries: MutableMap<Path, ByteArray>, changes: MutableList<Change>, errors: MutableList<String>) {
        val required = gameTests?.required.orEmpty()
        val main = project.resolve("src/main/java").toAbsolutePath().normalize()
        for ((key, requirements) in required.groupBy { it.javaRoot.toAbsolutePath().normalize() to it.structure }) {
            val (javaRoot, structure) = key
            try {
                val roots = (if (javaRoot == main) listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources"))
                    else listOf(javaRoot.parent.resolve("resources"))).filter { it.isDirectory() }
                val namespace = structure.substringBefore(':'); val path = structure.substringAfter(':')
                val binary = roots.map { it.resolve("data/$namespace/structure/$path.nbt") }.filter { it.isRegularFile() }
                val text = roots.map { it.resolve("gameteststructures/$path.snbt") }.filter { it.isRegularFile() }
                val tests = requirements.joinToString { it.test }
                require(binary.size + text.size <= 1 || (binary.isEmpty() && text.size == 1)) {
                    "GameTest structure $structure has several 1.21.1 templates (${(binary + text).joinToString()}); the 1.21.1 lookup order cannot be kept in one resource"
                }
                if (binary.isNotEmpty()) continue
                require(text.size == 1) { "GameTest structure $structure for $tests has no template in ${roots.joinToString { project.relativize(it).toString() }}" }
                val source = text.single()
                val target = source.parent.parent.resolve("data/$namespace/structure/$path.nbt")
                val bytes = try { Neo2612LegacyStructureSnbt.convert(source.readText()) } catch (failure: Exception) {
                    throw IllegalArgumentException("1.21.1 could not load GameTest structure $source: ${failure.message}")
                }
                binaries[target] = bytes
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                changes += Change(target, 1, "Convert the 1.21.1 GameTest text structure ${project.relativize(source)} to a 26.1.2 binary resource template",
                    "", "binary NBT sha256=$digest (${bytes.size} bytes) for $tests", Confidence.HIGH, "neo2612-gametest-structure")
            } catch (failure: IllegalArgumentException) {
                errors += failure.message ?: "Unsupported GameTest structure $structure"
            }
        }
    }
}

/**
 * Resources the project's published jar leaves out: literal `exclude` patterns of the build script's `jar` task
 * (`jar { exclude(..) }`, `tasks.jar { .. }`, `tasks.named('jar') { .. }`), matched as Ant patterns against the resource path.
 */
internal object Neo2612PublishedResources {
    const val SECTION = "Resources outside the published jar"
    private val task = Regex("""(?m)^\s*(?:jar|tasks\.jar|tasks\.named\(\s*["']jar["']\s*\)|tasks\.named<Jar>\(\s*"jar"\s*\))\s*\{""")
    private val exclude = Regex("""\bexclude\s*\(?\s*((?:["'][^"'\n]+["']\s*,?\s*)+)\)?""")
    private val literal = Regex("""["']([^"'\n]+)["']""")

    /** The build script line and pattern excluding [resource] (a path relative to a resource root) from the jar, or null. */
    fun exclusion(project: Path, resource: String): String? {
        for (name in listOf("build.gradle", "build.gradle.kts")) {
            val script = project.resolve(name)
            if (!script.isRegularFile()) continue
            val text = script.readText()
            for (start in task.findAll(text)) {
                val open = start.range.last
                var depth = 0
                var end = text.length
                for (index in open until text.length) {
                    when (text[index]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) { end = index; break } } }
                }
                val body = text.substring(open, end)
                for (match in exclude.findAll(body)) for (pattern in literal.findAll(match.groupValues[1]).map { it.groupValues[1] }) {
                    if (ant(pattern).matches(resource)) {
                        val line = text.substring(0, open + match.range.first).count { it == '\n' } + 1
                        return "$name:$line jar excludes '$pattern'"
                    }
                }
            }
        }
        return null
    }

    private fun ant(pattern: String): Regex {
        val out = StringBuilder()
        var index = 0
        val text = pattern.trimStart('/')
        while (index < text.length) {
            when {
                text.startsWith("**/", index) -> { out.append("(?:.*/)?"); index += 3 }
                text.startsWith("**", index) -> { out.append(".*"); index += 2 }
                text[index] == '*' -> { out.append("[^/]*"); index++ }
                text[index] == '?' -> { out.append("[^/]"); index++ }
                else -> { out.append(Regex.escape(text[index].toString())); index++ }
            }
        }
        // Ant: a pattern ending in '/' matches everything below it.
        if (text.endsWith("/")) out.append(".*")
        return Regex(out.toString())
    }
}

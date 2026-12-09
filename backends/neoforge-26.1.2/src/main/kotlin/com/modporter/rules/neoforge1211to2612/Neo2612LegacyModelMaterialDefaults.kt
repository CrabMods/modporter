package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Serialize the old resolver's undefined-material default where the pinned vanilla parent requires that leaf. */
internal object Neo2612LegacyModelMaterialDefaults {
    const val RULE = "neo2612-legacy-model-material-defaults"
    private val contract by lazy { Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/legacy-model-material-defaults.json"))
        .bufferedReader().use { it.readText() }).jsonObject }
    private val PARTICLELESS_PARENTS by lazy {
        contract.getValue("particlelessParents").jsonArray.mapTo(linkedSetOf()) { it.jsonPrimitive.content }
    }
    private val ALLOWED_LOADERS = setOf("neoforge:obj", "neoforge:composite")

    private data class IndexedModel(val id: String, val namespace: String, val file: Path)

    private fun normId(raw: String): String = if (':' in raw) raw else "minecraft:$raw"

    fun migrate(roots: List<Path>, read: (Path) -> String, update: (Path, String) -> Unit) {
        val parents = contract.getValue("vanillaParents").jsonObject
        val fallback = contract.getValue("fallbackSprite")
        val json = Json { prettyPrint = true }
        val orderedRoots = roots.distinct().sortedBy { if (it.endsWith("src/generated/resources")) 1 else 0 }
        val allEntries = mutableListOf<IndexedModel>()
        val byId = linkedMapOf<String, IndexedModel>()
        val currentJson = linkedMapOf<Path, JsonObject>()
        val changedFiles = linkedSetOf<Path>()

        for (root in orderedRoots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            for (namespace in assets.listDirectoryEntries().filter { it.isDirectory() }.sortedBy { it.name }) {
                val models = namespace.resolve("models")
                if (!models.isDirectory()) continue
                Files.walk(models).use { files ->
                    files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { file ->
                        val rel = models.relativize(file).toString().replace('\\', '/').removeSuffix(".json")
                        val modelId = "${namespace.name}:$rel"
                        val entry = IndexedModel(modelId, namespace.name, file)
                        allEntries += entry
                        byId.putIfAbsent(modelId, entry)
                        currentJson[file] = Json.parseToJsonElement(read(file)).jsonObject
                    }
                }
            }
        }

        val visited = mutableSetOf<Path>()

        fun applyDefaults(modelObj: JsonObject, sourceFile: Path, ensureParentVisited: (String) -> Unit): JsonObject {
            require(modelObj["textures"] == null || modelObj["textures"] is JsonObject) {
                "Legacy material defaults require a source textures object: $sourceFile"
            }
            val loader = (modelObj["loader"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::normId)
            if (loader != null && loader !in ALLOWED_LOADERS && !loader.endsWith(":${Neo2612LegacyGeometryResources.LEGACY_COMPOSITE}")) return modelObj

            val rawParent = (modelObj["parent"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val parentId = rawParent?.let(::normId)
            if (parentId != null) ensureParentVisited(parentId)

            val textures = (modelObj["textures"] as? JsonObject).orEmpty().toMutableMap()
            val updated = modelObj.toMutableMap()
            var changed = false

            if (loader == null && parentId != null && parentId !in byId) {
                parents[parentId]?.jsonArray?.forEach { leaf ->
                    if (leaf.jsonPrimitive.content !in textures) {
                        textures[leaf.jsonPrimitive.content] = fallback
                        changed = true
                    }
                }
            }

            // Walk project parent chain using already-normalized in-memory JSON objects.
            val chain = mutableListOf<JsonObject>()
            val seenIds = mutableSetOf<String>()
            var extParent: String? = null
            var scanObj: JsonObject? = modelObj
            while (scanObj != null) {
                chain += scanObj
                val pRaw = (scanObj["parent"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: break
                val pId = normId(pRaw)
                if (!seenIds.add(pId)) break
                val parentEntry = byId[pId]
                if (parentEntry == null) {
                    extParent = pId
                    break
                }
                scanObj = currentJson[parentEntry.file]
            }

            val hasParticle = chain.any { node -> (node["textures"] as? JsonObject)?.containsKey("particle") == true }
            if (!hasParticle && "particle" !in textures) {
                val hasAllowedLoader = chain.any { node ->
                    (node["loader"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::normId) in ALLOWED_LOADERS
                }
                val hasElements = chain.any { "elements" in it }
                val needsParticle = modelObj.isEmpty() || hasAllowedLoader ||
                    (extParent == null && hasElements) ||
                    (extParent != null && extParent in PARTICLELESS_PARENTS)
                if (needsParticle) {
                    textures["particle"] = fallback
                    changed = true
                }
            }
            val hasMissing = chain.any { node -> (node["textures"] as? JsonObject)?.containsKey("missing") == true }
            if (!hasMissing && "missing" !in textures && chain.any(::referencesMissingSlot)) {
                textures["missing"] = fallback
                changed = true
            }

            val children = modelObj["children"] as? JsonObject
            if (children != null) {
                val newChildren = children.toMutableMap()
                var childrenChanged = false
                for ((childKey, childEl) in children) {
                    if (childEl is JsonObject) {
                        val updatedChild = applyDefaults(childEl, sourceFile, ensureParentVisited)
                        if (updatedChild != childEl) {
                            newChildren[childKey] = updatedChild
                            childrenChanged = true
                        }
                    }
                }
                if (childrenChanged) {
                    updated["children"] = JsonObject(newChildren)
                    changed = true
                }
            }

            if (!changed) return modelObj
            if (textures.isNotEmpty() || "textures" in modelObj) {
                updated["textures"] = JsonObject(textures)
            }
            return JsonObject(updated)
        }

        val activeStack = mutableSetOf<Path>()
        fun visit(entry: IndexedModel) {
            if (entry.file in visited || entry.file in activeStack) return
            if (entry.namespace == "minecraft") {
                visited.add(entry.file)
                return
            }
            activeStack.add(entry.file)
            val before = currentJson.getValue(entry.file)
            // A legacy particle-only block model supplied no baked geometry. Its block
            // entity renderer still draws independently in 26.1.2, using this model's
            // authored particle just as the regenerated BlockModelBuilder output does.
            val parent = (before["parent"] as? JsonPrimitive)?.contentOrNull?.let(::normId)
            val particleOnly = entry.id.substringAfter(':').startsWith("block/") &&
                before.keys == setOf("parent", "textures") &&
                (before["textures"] as? JsonObject)?.keys == setOf("particle")
            val model = if (parent == "minecraft:builtin/entity" && particleOnly) JsonObject(before - "parent") else before
            val after = applyDefaults(model, entry.file) { pid -> byId[pid]?.let(::visit) }
            activeStack.remove(entry.file)
            visited.add(entry.file)
            if (after != before) {
                currentJson[entry.file] = after
                changedFiles.add(entry.file)
            }
        }

        for (entry in allEntries) visit(entry)
        for (file in changedFiles) update(file, json.encodeToString(JsonObject.serializer(), currentJson.getValue(file)) + "\n")
    }

    private fun referencesMissingSlot(node: JsonObject): Boolean {
        val elements = node["elements"] as? JsonArray ?: return false
        return elements.any { element ->
            val faces = (element as? JsonObject)?.get("faces") as? JsonObject ?: return@any false
            faces.values.any { face ->
                ((face as? JsonObject)?.get("texture") as? JsonPrimitive)?.takeIf { it.isString }?.content == "#missing"
            }
        }
    }
}

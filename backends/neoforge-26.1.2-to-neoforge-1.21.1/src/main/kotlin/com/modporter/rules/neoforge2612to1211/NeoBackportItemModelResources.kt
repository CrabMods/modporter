package com.modporter.rules.neoforge2612to1211

import kotlinx.serialization.encodeToString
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
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Reverses exact forward-generated 26.1.2 `assets/<ns>/items/<item>.json` envelopes AND
 * source-provable native 26.1.2 item definitions:
 *   1. Exact `modporter_legacy_registered_item` + `minecraft:model`/`modporter_legacy_overrides`.
 *   2. Native plain `{"model":{"type":"minecraft:model","model":"<ns>:<path>"}}` (no tints/extras).
 *   3. Native `minecraft:select` on `minecraft:display_context` -> NeoForge 1.21.1
 *      `neoforge:separate_transforms` (verified against `neoforge-21.1.230-merged.jar`).
 *
 * Non-matching definitions remain in `unrestorableItemJsons` so compilation/port fails loudly.
 */
internal object NeoBackportItemModelResources {
    const val RULE_ID = "backport-item-model-overrides"
    private val VALID_DISPLAY_CONTEXTS = setOf(
        "none",
        "thirdperson_lefthand",
        "thirdperson_righthand",
        "firstperson_lefthand",
        "firstperson_righthand",
        "head",
        "gui",
        "ground",
        "fixed"
    )
    private val FRONT_LIT_PARENTS = setOf(
        "item/generated",
        "minecraft:item/generated",
        "item/handheld",
        "minecraft:item/handheld"
    )

    data class ModelEdit(val file: Path, val before: String, val after: String)

    data class Plan(
        val modelEdits: List<ModelEdit>,
        val restorableItemJsons: Map<Path, String>,
        val unrestorableItemJsons: List<Path> = emptyList()
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "    " }

    fun plan(project: Path): Plan {
        val srcDir = project.resolve("src")
        if (!Files.isDirectory(srcDir, NOFOLLOW_LINKS)) return Plan(emptyList(), emptyMap())

        val edits = mutableListOf<ModelEdit>()
        val restorable = linkedMapOf<Path, String>()
        val allItemJsons = mutableListOf<Path>()

        val resourceRoots = mutableListOf<Path>()
        Files.list(srcDir).use { top ->
            for (sourceSet in top.sorted().toList()) {
                if (!Files.isDirectory(sourceSet, NOFOLLOW_LINKS)) continue
                val resDir = sourceSet.resolve("resources")
                if (Files.isDirectory(resDir, NOFOLLOW_LINKS)) resourceRoots.add(resDir)
            }
        }
        val generatedRes = srcDir.resolve("generated/resources")
        if (Files.isDirectory(generatedRes, NOFOLLOW_LINKS) && generatedRes !in resourceRoots) {
            resourceRoots.add(generatedRes)
        }

        for (resRoot in resourceRoots) {
            val assetsDir = resRoot.resolve("assets")
            if (!Files.isDirectory(assetsDir, NOFOLLOW_LINKS)) continue
            Files.list(assetsDir).use { nsStream ->
                for (nsDir in nsStream.sorted().toList()) {
                    if (!Files.isDirectory(nsDir, NOFOLLOW_LINKS)) continue
                    val ns = nsDir.fileName.toString()
                    val itemsDir = nsDir.resolve("items")
                    if (!Files.isDirectory(itemsDir, NOFOLLOW_LINKS)) continue
                    val modelsItemDir = nsDir.resolve("models/item")
                    Files.walk(itemsDir).use { stream ->
                        val jsonFiles = stream.filter {
                            !Files.isSymbolicLink(it) && it.isRegularFile(NOFOLLOW_LINKS) && it.extension == "json"
                        }.sorted().toList()
                        for (itemJson in jsonFiles) {
                            allItemJsons.add(itemJson)
                            val relInsideItems = itemsDir.relativize(itemJson).toString().replace('\\', '/')
                            if (!relInsideItems.endsWith(".json")) continue
                            val itemPath = relInsideItems.removeSuffix(".json")
                            val siblingModel = modelsItemDir.resolve("$itemPath.json")
                            val before = runCatching { itemJson.readText() }.getOrNull() ?: continue
                            val parsed = runCatching { Json.parseToJsonElement(before).jsonObject }.getOrNull()
                                ?: continue
                            val outer = parsed["model"] as? JsonObject ?: continue
                            if (parsed.keys != setOf("model")) continue
                            val outerType = outer["type"]?.jsonPrimitive?.contentOrNull ?: continue
                            when (outerType) {
                                "$ns:modporter_legacy_registered_item" -> {
                                    if (!siblingModel.isRegularFile(NOFOLLOW_LINKS) || Files.isSymbolicLink(siblingModel)) {
                                        continue
                                    }
                                    if (outer["item"]?.jsonPrimitive?.contentOrNull != "$ns:$itemPath") continue
                                    if (outer.keys != setOf("type", "item", "model")) continue
                                    val inner = outer["model"] as? JsonObject ?: continue
                                    val innerType = inner["type"]?.jsonPrimitive?.contentOrNull ?: continue
                                    when (innerType) {
                                        "minecraft:model" -> {
                                            if (!isPlainLegacyModel(inner, ns, expectedModel = "$ns:item/$itemPath")) continue
                                            restorable[itemJson] = before
                                        }
                                        "$ns:modporter_legacy_overrides" -> {
                                            if (inner.keys != setOf("type", "fallback", "overrides")) continue
                                            val fallback = inner["fallback"] as? JsonObject ?: continue
                                            if (!isPlainLegacyModel(fallback, ns, expectedModel = "$ns:item/$itemPath")) continue
                                            val overridesArr = inner["overrides"] as? JsonArray ?: continue
                                            val restoredOverrides = parseOverrides(overridesArr, ns) ?: continue
                                            val modelBefore = siblingModel.readText()
                                            val modelObj = runCatching { Json.parseToJsonElement(modelBefore).jsonObject }.getOrNull()
                                                ?: continue
                                            if ("overrides" in modelObj) {
                                                continue
                                            }
                                            val updatedModel = JsonObject(modelObj.toMutableMap().apply {
                                                put("overrides", restoredOverrides)
                                            })
                                            val modelAfter = prettyJson.encodeToString(JsonObject.serializer(), updatedModel) + "\n"
                                            edits += ModelEdit(siblingModel, modelBefore, modelAfter)
                                            restorable[itemJson] = before
                                        }
                                        else -> continue
                                    }
                                }
                                "minecraft:model" -> {
                                    if (outer.keys != setOf("type", "model")) continue
                                    val target = outer["model"]?.jsonPrimitive?.contentOrNull ?: continue
                                    if (target == "$ns:item/$itemPath") {
                                        if (!siblingModel.isRegularFile(NOFOLLOW_LINKS) || Files.isSymbolicLink(siblingModel)) {
                                            continue
                                        }
                                        restorable[itemJson] = before
                                    } else {
                                        if (Files.exists(siblingModel, NOFOLLOW_LINKS)) continue
                                        if (resolveLocalModel(resRoot, target) == null) continue
                                        val created = prettyJson.encodeToString(
                                            JsonObject.serializer(),
                                            buildJsonObject { put("parent", JsonPrimitive(target)) }
                                        ) + "\n"
                                        edits += ModelEdit(siblingModel, "", created)
                                        restorable[itemJson] = before
                                    }
                                }
                                "minecraft:select" -> {
                                    val edit = planDisplayContextSelect(resRoot, ns, itemPath, siblingModel, outer)
                                        ?: continue
                                    edits += edit
                                    restorable[itemJson] = before
                                }
                                else -> continue
                            }
                        }
                    }
                }
            }
        }
        return Plan(edits, restorable, allItemJsons.filter { it !in restorable })
    }

    private fun resolveLocalModel(resRoot: Path, modelId: String): Path? {
        val parts = modelId.split(':')
        val targetNs: String
        val targetPath: String
        when (parts.size) {
            1 -> {
                targetNs = "minecraft"
                targetPath = parts[0]
            }
            2 -> {
                targetNs = parts[0]
                targetPath = parts[1]
            }
            else -> return null
        }
        if (targetNs.isBlank() || targetPath.isBlank() || ".." in targetPath.split('/')) return null
        if (!Regex("^[a-z0-9_.-]+$").matches(targetNs) || !Regex("^[a-z0-9_./-]+$").matches(targetPath)) return null
        val assetsRoot = resRoot.resolve("assets").toAbsolutePath().normalize()
        val candidate = assetsRoot.resolve("$targetNs/models/$targetPath.json").normalize()
        if (!candidate.startsWith(assetsRoot)) return null
        if (Files.isSymbolicLink(candidate) || !candidate.isRegularFile(NOFOLLOW_LINKS)) return null
        return candidate
    }

    private fun planDisplayContextSelect(
        resRoot: Path,
        ns: String,
        itemPath: String,
        siblingModel: Path,
        outer: JsonObject
    ): ModelEdit? {
        if (outer.keys != setOf("type", "property", "cases", "fallback")) return null
        if (outer["type"]?.jsonPrimitive?.contentOrNull != "minecraft:select") return null
        if (outer["property"]?.jsonPrimitive?.contentOrNull != "minecraft:display_context") return null
        val fallbackObj = outer["fallback"] as? JsonObject ?: return null
        if (fallbackObj.keys != setOf("type", "model")) return null
        if (fallbackObj["type"]?.jsonPrimitive?.contentOrNull != "minecraft:model") return null
        val fallbackTarget = fallbackObj["model"]?.jsonPrimitive?.contentOrNull ?: return null

        val siblingExists = Files.exists(siblingModel, NOFOLLOW_LINKS)
        val modelBefore: String
        val baseObj: JsonObject
        if (fallbackTarget == "$ns:item/$itemPath") {
            if (!siblingExists || Files.isSymbolicLink(siblingModel) || !siblingModel.isRegularFile(NOFOLLOW_LINKS)) {
                return null
            }
            modelBefore = siblingModel.readText()
            val parsedBase = runCatching { Json.parseToJsonElement(modelBefore).jsonObject }.getOrNull() ?: return null
            if ("loader" in parsedBase || "overrides" in parsedBase) return null
            baseObj = parsedBase
        } else {
            if (siblingExists) return null
            if (resolveLocalModel(resRoot, fallbackTarget) == null) return null
            modelBefore = ""
            baseObj = buildJsonObject { put("parent", JsonPrimitive(fallbackTarget)) }
        }

        val casesArr = outer["cases"] as? JsonArray ?: return null
        if (casesArr.isEmpty()) return null
        val seenContexts = linkedSetOf<String>()
        val perspectives = linkedMapOf<String, JsonElement>()
        for (caseEl in casesArr) {
            val caseObj = caseEl as? JsonObject ?: return null
            if (caseObj.keys != setOf("when", "model")) return null
            val caseModel = caseObj["model"] as? JsonObject ?: return null
            if (caseModel.keys != setOf("type", "model")) return null
            if (caseModel["type"]?.jsonPrimitive?.contentOrNull != "minecraft:model") return null
            val caseTarget = caseModel["model"]?.jsonPrimitive?.contentOrNull ?: return null
            if (caseTarget == "$ns:item/$itemPath") return null
            if (resolveLocalModel(resRoot, caseTarget) == null) return null

            val whenEl = caseObj["when"] ?: return null
            val whenList = when (whenEl) {
                is JsonPrimitive -> if (whenEl.isString) listOf(whenEl.content) else return null
                is JsonArray -> {
                    if (whenEl.isEmpty()) return null
                    whenEl.map { el ->
                        val p = el as? JsonPrimitive ?: return null
                        if (!p.isString) return null
                        p.content
                    }
                }
                else -> return null
            }
            val refObj = buildJsonObject { put("parent", JsonPrimitive(caseTarget)) }
            for (ctx in whenList) {
                if (ctx !in VALID_DISPLAY_CONTEXTS) return null
                if (!seenContexts.add(ctx)) return null
                perspectives[ctx] = refObj
            }
        }
        if (perspectives.isEmpty()) return null

        val guiLight = baseObj["gui_light"]?.jsonPrimitive?.contentOrNull
            ?: if (baseObj["parent"]?.jsonPrimitive?.contentOrNull in FRONT_LIT_PARENTS) "front" else null

        val combined = buildJsonObject {
            put("loader", JsonPrimitive("neoforge:separate_transforms"))
            if (guiLight != null) put("gui_light", JsonPrimitive(guiLight))
            put("base", baseObj)
            put("perspectives", JsonObject(perspectives))
        }
        val modelAfter = prettyJson.encodeToString(JsonObject.serializer(), combined) + "\n"
        return ModelEdit(siblingModel, modelBefore, modelAfter)
    }

    private fun isPlainLegacyModel(obj: JsonObject, ns: String, expectedModel: String? = null): Boolean {
        val allowedKeys = setOf("type", "model", "tints")
        if (!obj.keys.all { it in allowedKeys }) return false
        if (obj["type"]?.jsonPrimitive?.contentOrNull != "minecraft:model") return false
        val modelStr = obj["model"]?.jsonPrimitive?.contentOrNull ?: return false
        if (expectedModel != null && modelStr != expectedModel) return false
        val tints = obj["tints"]
        if (tints != null) {
            val arr = tints as? JsonArray ?: return false
            for (el in arr) {
                val t = el as? JsonObject ?: return false
                if (t.keys != setOf("type", "layer")) return false
                if (t["type"]?.jsonPrimitive?.contentOrNull != "$ns:modporter_legacy_tint") return false
                if (t["layer"]?.jsonPrimitive?.intOrNull == null) return false
            }
        }
        return true
    }

    private fun parseOverrides(arr: JsonArray, ns: String): JsonArray? {
        if (arr.isEmpty()) return null
        val out = buildJsonArray {
            for (entryEl in arr) {
                val entry = entryEl as? JsonObject ?: return null
                if (entry.keys != setOf("predicates", "model")) return null
                val preds = entry["predicates"] as? JsonArray ?: return null
                if (preds.isEmpty()) return null
                val modelObj = entry["model"] as? JsonObject ?: return null
                if (!isPlainLegacyModel(modelObj, ns)) return null
                val targetModel = modelObj["model"]?.jsonPrimitive?.contentOrNull ?: return null
                val predicateMap = buildJsonObject {
                    for (predEl in preds) {
                        val pred = predEl as? JsonObject ?: return null
                        if (pred.keys != setOf("property", "id", "threshold")) return null
                        if (pred["property"]?.jsonPrimitive?.contentOrNull != "$ns:modporter_legacy_property") return null
                        val id = pred["id"]?.jsonPrimitive?.contentOrNull ?: return null
                        val threshold = pred["threshold"] as? JsonPrimitive ?: return null
                        if (threshold.isString) return null
                        put(id, threshold)
                    }
                }
                add(buildJsonObject {
                    put("predicate", predicateMap)
                    put("model", JsonPrimitive(targetModel))
                })
            }
        }
        return out
    }
}

package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.SourceMask
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Bind material aliases to the slot declarations reached by source block-state model/parent/texture references. */
internal object Neo2612BlockModelAtlases {
    const val RULE = "neo2612-block-model-item-atlas"
    private val contract by lazy { Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/block-model-atlas.json"))
        .bufferedReader().use { it.readText() }).jsonObject }
    private const val STANDALONE_TARGET = "net.minecraft.client.resources.model.SimpleModelWrapper"
    private const val STANDALONE_SOURCE = "net/minecraft/client/resources/model/SimpleModelWrapper.java"
    private const val STANDALONE_SHA256 = "0d574f48181814d50369e12ab46788ccc67cbd86be538e1a25a23c1a599c136c"
    private val STANDALONE_USER_PATTERN = Regex("""\b(PartialModel|RegisterAdditional|RegisterStandalone)\b""")

    private fun setting(name: String) = contract.getValue(name).jsonPrimitive.content
    private fun id(raw: String): String {
        val result = if (':' in raw) raw else "minecraft:$raw"
        require(result.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) && result.substringAfter(':').split('/').none { it in setOf("", ".", "..") }) { "Unsafe block model material id: $raw" }
        return result
    }
    private data class Model(val file: Path, val json: JsonObject)
    private data class Slot(val model: Model, val key: String, val value: JsonElement)

    fun hasStandaloneUsers(project: Path): Boolean = Neo2612SourceSets.conventionalJavaRoots(project).any { root ->
        Neo2612SourceSets.javaFiles(root).any { file -> STANDALONE_USER_PATTERN.containsMatchIn(SourceMask.mask(file.readText())) }
    }

    fun standaloneItemAliases(project: Path, roots: List<Path>, read: (Path) -> String = { it.readText() }): Map<String, String> {
        val owner = Neo2612ModMetadata.modIdOrNull(project) ?: return emptyMap()
        val prefix = setting("aliasPrefix")
        val legacyPrefix = setting("legacyTexturePrefix")
        val uniqueRoots = roots.distinct()
        val result = sortedMapOf<String, String>()
        fun recordFromTextures(textures: JsonObject?) {
            for (value in textures.orEmpty().values) {
                val raw = when (value) {
                    is JsonPrimitive -> value.takeIf { it.isString }?.content
                    is JsonObject -> (value["sprite"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    else -> null
                } ?: continue
                if (raw.startsWith("#")) continue
                val sprite = id(raw)
                val ns = sprite.substringBefore(':')
                val path = sprite.substringAfter(':')
                val ownAliasPrefix = "$owner:$prefix"
                if (sprite.startsWith(ownAliasPrefix)) {
                    val tail = sprite.removePrefix(ownAliasPrefix)
                    if ('/' !in tail) continue
                    val orig = "${tail.substringBefore('/')}:${tail.substringAfter('/')}"
                    if (orig.substringAfter(':').startsWith(legacyPrefix) &&
                        uniqueRoots.count { it.resolve("assets/${orig.substringBefore(':')}/textures/${orig.substringAfter(':')}.png").isRegularFile() } == 1
                    ) {
                        result[orig] = sprite
                    }
                } else if (path.startsWith(legacyPrefix) &&
                    uniqueRoots.count { it.resolve("assets/$ns/textures/$path.png").isRegularFile() } == 1
                ) {
                    val alias = "$owner:$prefix$ns/$path"
                    require(uniqueRoots.none { it.resolve("assets/$owner/textures/${alias.substringAfter(':')}.png").exists() }) {
                        "Block atlas alias collides with an authored texture: $alias"
                    }
                    result[sprite] = alias
                }
            }
        }
        fun inspectModelObject(model: JsonObject) {
            if ("loader" in model) return
            recordFromTextures(model["textures"] as? JsonObject)
            (model["children"] as? JsonObject)?.values?.forEach { child ->
                (child as? JsonObject)?.let(::inspectModelObject)
            }
        }
        for (root in uniqueRoots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            for (namespace in assets.listDirectoryEntries().filter { it.isDirectory() }) {
                val models = namespace.resolve("models")
                if (!models.isDirectory()) continue
                Files.walk(models).use { paths ->
                    paths.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { path ->
                        val json = runCatching { Json.parseToJsonElement(read(path)).jsonObject }.getOrNull() ?: return@forEach
                        inspectModelObject(json)
                    }
                }
            }
        }
        val atlasFile = project.resolve("src/main/resources").resolve(setting("atlas"))
        if (atlasFile.isRegularFile()) {
            val atlasJson = runCatching { Json.parseToJsonElement(read(atlasFile)).jsonObject }.getOrNull()
            val ownPrefix = "$owner:$prefix"
            (atlasJson?.get("sources") as? JsonArray)?.forEach { entry ->
                val obj = entry as? JsonObject ?: return@forEach
                if ((obj["type"] as? JsonPrimitive)?.contentOrNull != setting("sourceType")) return@forEach
                val resource = (obj["resource"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val sprite = (obj["sprite"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                if (sprite.startsWith(ownPrefix) && id(resource).substringAfter(':').startsWith(legacyPrefix)) {
                    val tail = sprite.removePrefix(ownPrefix)
                    if ('/' in tail && id(resource) == "${tail.substringBefore('/')}:${tail.substringAfter('/')}") {
                        result[id(resource)] = id(sprite)
                    }
                }
            }
        }
        return result
    }

    fun registerStandaloneMixinIfNeeded(project: Path, mixins: Neo2612GeneratedMixins) {
        if (!hasStandaloneUsers(project)) return
        val roots = (listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")) +
            Neo2612CarriedOutputs.roots(project)).filter { it.isDirectory() }.distinct()
        val aliases = standaloneItemAliases(project, roots)
        if (aliases.isEmpty()) return
        val formatted = aliases.entries.joinToString(", ") { (k, v) -> "\"$k\", \"$v\"" }
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyStandaloneBlockAtlasMixin.java.template"))
            .bufferedReader().use { it.readText() }
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                "LegacyStandaloneBlockAtlasMixin",
                template.replace("@STANDALONE_ALIASES@", formatted),
                STANDALONE_TARGET,
                STANDALONE_SOURCE,
                STANDALONE_SHA256,
                Neo2612GeneratedMixins.Side.CLIENT,
                family = "standalone block model item-atlas sprites"
            )
        )
    }

    fun migrate(project: Path, roots: List<Path>, read: (Path) -> String, exists: (Path) -> Boolean,
                cutout: Neo2612CutoutAtlas?, standaloneAliases: Map<String, String> = emptyMap(),
                embeddedRoots: List<Path> = emptyList(),
                update: (Path, String) -> Unit): List<ReportNote> {
        val uniqueRoots = roots.distinct()
        val uniqueEmbeddedRoots = embeddedRoots.distinct()
        val collisionRoots = (uniqueRoots + uniqueEmbeddedRoots).distinct()
        val blockRoots = linkedSetOf<String>()
        val itemRoots = linkedSetOf<String>()
        fun applications(value: JsonElement) {
            if (value is JsonArray) value.forEach(::applications)
            if (value is JsonObject) (value["model"] as? JsonPrimitive)?.takeIf { it.isString }?.let { blockRoots += id(it.content) }
        }
        for (root in uniqueRoots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            for (namespace in assets.listDirectoryEntries().filter { it.isDirectory() }) {
                val states = namespace.resolve("blockstates")
                if (states.isDirectory()) {
                    Files.walk(states).use { paths -> paths.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { path ->
                        val json = Json.parseToJsonElement(read(path)).jsonObject
                        (json["variants"] as? JsonObject)?.values?.forEach(::applications)
                        (json["multipart"] as? JsonArray)?.forEach { part -> (part as? JsonObject)?.get("apply")?.let(::applications) }
                    } }
                }
                val itemModels = namespace.resolve("models/item")
                if (itemModels.isDirectory()) {
                    Files.walk(itemModels).use { paths -> paths.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { path ->
                        val rel = itemModels.relativize(path).toString().replace('\\', '/').removeSuffix(".json")
                        itemRoots += "${namespace.name}:item/$rel"
                    } }
                }
            }
        }
        val models = linkedMapOf<String, Model?>()
        fun model(name: String): Model? = models.getOrPut(name) {
            val candidates = uniqueRoots.map { it.resolve("assets/${name.substringBefore(':')}/models/${name.substringAfter(':')}.json") }.filter { it.isRegularFile() }
            require(candidates.size <= 1) { "Block model $name has several source definitions; their pack override order needs proof" }
            candidates.singleOrNull()?.let { Model(it, Json.parseToJsonElement(read(it)).jsonObject) }
        }
        val changes = linkedMapOf<Path, MutableMap<String, JsonElement>>()
        val aliases = sortedMapOf<String, String>()
        val mod = Neo2612ModMetadata.modIdOrNull(project)
        val prefix = setting("aliasPrefix")
        val legacyPrefix = setting("legacyTexturePrefix")
        fun validateAlias(name: String, sprite: String): String {
            val owner = requireNotNull(mod) { "Block model atlas aliases need a literal owning mod id" }
            val texture = uniqueRoots.map { it.resolve("assets/${sprite.substringBefore(':')}/textures/${sprite.substringAfter(':')}.png") }.filter { it.isRegularFile() }
            require(texture.size == 1) { "Block model item sprite $sprite needs one source-bound texture resource (or a pinned runtime resource): $name" }
            val alias = "$owner:$prefix${sprite.substringBefore(':')}/${sprite.substringAfter(':')}"
            require(collisionRoots.none { it.resolve("assets/$owner/textures/${alias.substringAfter(':')}.png").exists() }) { "Block atlas alias collides with an authored texture: $alias" }
            return alias
        }
        fun rewriteSlot(name: String, slot: Slot, sprite: String) {
            val alias = validateAlias(name, sprite)
            aliases[sprite] = alias
            val target = changes.getOrPut(slot.model.file) { slot.model.json.toMutableMap() }
            val currentTextures = ((target["textures"] as? JsonObject) ?: (slot.model.json["textures"] as JsonObject)).toMutableMap()
            currentTextures[slot.key] = if (slot.value is JsonObject) JsonObject(slot.value + ("sprite" to JsonPrimitive(alias))) else JsonPrimitive(alias)
            target["textures"] = JsonObject(currentTextures)
        }
        fun slotSprite(slot: Slot): String? {
            val raw = when (val texture = slot.value) {
                is JsonPrimitive -> texture.takeIf { it.isString }?.content
                is JsonObject -> (texture["sprite"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                else -> null
            } ?: return null
            return id(raw)
        }
        for (embedded in uniqueEmbeddedRoots) {
            val assets = embedded.resolve("assets")
            if (!assets.isDirectory()) continue
            for (namespace in assets.listDirectoryEntries().filter { it.isDirectory() }) {
                val blockModels = namespace.resolve("models/block")
                if (blockModels.isDirectory()) {
                    Files.walk(blockModels).use { paths ->
                        paths.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { path ->
                            val modelJson = Json.parseToJsonElement(read(path)).jsonObject
                            for (raw in (modelJson["textures"] as? JsonObject).orEmpty().values) {
                                val text = when (raw) {
                                    is JsonPrimitive -> raw.takeIf { it.isString }?.content
                                    is JsonObject -> (raw["sprite"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    else -> null
                                } ?: continue
                                if (text.startsWith("#")) continue
                                val sprite = id(text)
                                if (sprite.substringAfter(':').startsWith(legacyPrefix)) {
                                    throw IllegalArgumentException(
                                        "Embedded pack model $path references item sprite $sprite; embedded-pack block-atlas transport is not proved"
                                    )
                                }
                            }
                        }
                    }
                }
                val itemModels = namespace.resolve("models/item")
                if (itemModels.isDirectory()) {
                    Files.walk(itemModels).use { paths ->
                        paths.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { path ->
                            val modelJson = Json.parseToJsonElement(read(path)).jsonObject
                            if ("elements" !in modelJson) return@forEach
                            val textureMap = (modelJson["textures"] as? JsonObject).orEmpty()
                            fun resolveTexture(key: String, visited: MutableSet<String> = mutableSetOf()): String? {
                                if (!visited.add(key)) return null
                                val raw = textureMap[key] ?: return null
                                val text = when (raw) {
                                    is JsonPrimitive -> raw.takeIf { it.isString }?.content
                                    is JsonObject -> (raw["sprite"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    else -> null
                                } ?: return null
                                return if (text.startsWith("#")) resolveTexture(text.removePrefix("#"), visited) else id(text)
                            }
                            val faceSprites = linkedSetOf<String>()
                            for (element in (modelJson["elements"] as? JsonArray).orEmpty()) {
                                for (face in ((element as? JsonObject)?.get("faces") as? JsonObject).orEmpty().values) {
                                    val ref = ((face as? JsonObject)?.get("texture") as? JsonPrimitive)?.takeIf { it.isString }?.content
                                        ?: continue
                                    resolveTexture(ref.removePrefix("#"))?.let { faceSprites += it }
                                }
                            }
                            val hasItem = faceSprites.any { it.substringAfter(':').startsWith(legacyPrefix) }
                            val hasBlock = faceSprites.any {
                                val p = it.substringAfter(':')
                                p.startsWith("block/") || p.startsWith(prefix)
                            }
                            if (hasItem && hasBlock) {
                                val itemSprite = faceSprites.first { it.substringAfter(':').startsWith(legacyPrefix) }
                                throw IllegalArgumentException(
                                    "Embedded pack model $path references item sprite $itemSprite; embedded-pack block-atlas transport is not proved"
                                )
                            }
                        }
                    }
                }
            }
        }
        val seenRoots = mutableSetOf<String>()
        for (name in blockRoots.sorted()) {
            if (!seenRoots.add(name)) continue
            val chain = mutableListOf<Model>()
            val parents = mutableSetOf<String>()
            var current: String? = name
            while (current != null) {
                require(parents.add(current)) { "Block model parent cycle: $name -> $current" }
                val value = model(current) ?: break
                chain += value
                current = (value.json["parent"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::id)
            }
            if (chain.isEmpty()) continue
            val slots = linkedMapOf<String, Slot>()
            for (value in chain.asReversed()) for ((key, texture) in (value.json["textures"] as? JsonObject).orEmpty()) slots[key] = Slot(value, key, texture)
            val geometry = chain.firstOrNull { "elements" in it.json }
            val used = linkedSetOf("particle")
            if (geometry == null) used += slots.keys // A vanilla parent supplies the geometry; all declared slots remain in its domain.
            else for (element in (geometry.json["elements"] as? JsonArray).orEmpty()) {
                for (face in ((element as? JsonObject)?.get("faces") as? JsonObject).orEmpty().values) {
                    ((face as? JsonObject)?.get("texture") as? JsonPrimitive)?.takeIf { it.isString }?.let { used += it.content.removePrefix("#") }
                }
            }
            fun resolve(key: String, visited: MutableSet<String> = mutableSetOf()): Slot? {
                require(visited.add(key)) { "Block model texture reference cycle: $name #$key" }
                val slot = slots[key] ?: return null
                val reference = (slot.value as? JsonPrimitive)?.takeIf { it.isString }?.content
                return if (reference?.startsWith("#") == true) resolve(reference.removePrefix("#"), visited) else slot
            }
            for (key in used) {
                val slot = resolve(key) ?: continue
                val sprite = slotSprite(slot) ?: continue
                if (!sprite.substringAfter(':').startsWith(legacyPrefix)) continue
                require(chain.none { "loader" in it.json }) { "Custom geometry reaching item sprite $sprite needs its own atlas/material contract: $name" }
                require(slot.model.file.startsWith(project.resolve("src/main/resources"))) { "Generated block model materials need datagen atlas transport before regeneration: ${slot.model.file}" }
                rewriteSlot(name, slot, sprite)
            }
        }
        for (name in itemRoots.sorted()) {
            val chain = mutableListOf<Model>()
            val parents = mutableSetOf<String>()
            var externalParent: String? = null
            var current: String? = name
            while (current != null) {
                require(parents.add(current)) { "Item model parent cycle: $name -> $current" }
                val value = model(current)
                if (value == null) { externalParent = current; break }
                chain += value
                current = (value.json["parent"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::id)
            }
            if (chain.isEmpty() || chain.any { "loader" in it.json }) continue
            val slots = linkedMapOf<String, Slot>()
            for (value in chain.asReversed()) for ((key, texture) in (value.json["textures"] as? JsonObject).orEmpty()) slots[key] = Slot(value, key, texture)
            val geometry = chain.firstOrNull { "elements" in it.json }
            val faceUsed = linkedSetOf<String>()
            if (geometry != null) {
                for (element in (geometry.json["elements"] as? JsonArray).orEmpty()) {
                    for (face in ((element as? JsonObject)?.get("faces") as? JsonObject).orEmpty().values) {
                        ((face as? JsonObject)?.get("texture") as? JsonPrimitive)?.takeIf { it.isString }?.let { faceUsed += it.content.removePrefix("#") }
                    }
                }
            } else if (externalParent != null &&
                (externalParent.substringAfter(':').startsWith("block/") || externalParent.substringAfter(':').startsWith("item/"))
            ) {
                faceUsed += slots.keys - "particle"
            } else continue
            fun resolveItemSlot(key: String, visited: MutableSet<String> = mutableSetOf()): Slot? {
                require(visited.add(key)) { "Item model texture reference cycle: $name #$key" }
                val slot = slots[key] ?: return null
                val reference = (slot.value as? JsonPrimitive)?.takeIf { it.isString }?.content
                return if (reference?.startsWith("#") == true) resolveItemSlot(reference.removePrefix("#"), visited) else slot
            }
            val resolvedFaces = faceUsed.mapNotNull { key ->
                val slot = resolveItemSlot(key) ?: return@mapNotNull null
                val sprite = slotSprite(slot) ?: return@mapNotNull null
                slot to sprite
            }
            val hasItemFace = resolvedFaces.any { (_, sp) -> sp.substringAfter(':').startsWith(legacyPrefix) }
            val hasBlockFace = resolvedFaces.any { (_, sp) ->
                val path = sp.substringAfter(':')
                path.startsWith("block/") || path.startsWith(prefix)
            }
            if (!hasItemFace || !hasBlockFace) continue
            for ((slot, sprite) in resolvedFaces) {
                if (sprite.substringAfter(':').startsWith(legacyPrefix)) {
                    // The checked-in item model also ships when runData is never invoked.
                    rewriteSlot(name, slot, sprite)
                }
            }
            val particleSlot = resolveItemSlot("particle")
            val particleSprite = particleSlot?.let(::slotSprite)
            if (particleSlot != null && particleSprite != null &&
                particleSprite.substringAfter(':').startsWith(legacyPrefix)
            ) {
                rewriteSlot(name, particleSlot, particleSprite)
            }
        }
        for ((sprite, alias) in standaloneAliases) aliases.putIfAbsent(sprite, alias)
        if (aliases.isEmpty() && changes.isEmpty()) return emptyList()
        val owner = requireNotNull(mod) { "Block model atlas aliases need a literal owning mod id" }
        val main = project.resolve("src/main/resources")
        val atlasPath = setting("atlas")
        val files = uniqueRoots.map { it.resolve(atlasPath) }.filter(exists)
        require(files.size <= 1 && (files.isEmpty() || files.single() == main.resolve(atlasPath))) { "Blocks atlas outside the main resource root needs regeneration/pack-order transport" }
        val file = files.singleOrNull() ?: main.resolve(atlasPath)
        val document = if (exists(file)) Json.parseToJsonElement(read(file)).jsonObject else buildJsonObject { put("sources", JsonArray(emptyList())) }
        val sources = document["sources"] as? JsonArray ?: throw IllegalArgumentException("Blocks atlas has no sources array: $file")
        val copyType = cutout?.requested(project)
        val sourceType = setting("sourceType")
        val alreadyPresent = linkedMapOf<String, String>()
        val nonOwnSources = JsonArray(sources.filter { entry ->
            val obj = entry as? JsonObject ?: return@filter true
            if ((obj["type"] as? JsonPrimitive)?.contentOrNull != sourceType) return@filter true
            val resourceRaw = (obj["resource"] as? JsonPrimitive)?.contentOrNull ?: return@filter true
            val spriteRaw = (obj["sprite"] as? JsonPrimitive)?.contentOrNull ?: return@filter true
            val resource = runCatching { id(resourceRaw) }.getOrNull() ?: return@filter true
            val sprite = runCatching { id(spriteRaw) }.getOrNull() ?: return@filter true
            val expectedAlias = "$owner:$prefix${resource.substringBefore(':')}/${resource.substringAfter(':')}"
            if (resource.substringAfter(':').startsWith(legacyPrefix) && sprite == expectedAlias) {
                alreadyPresent[resource] = sprite
                false
            } else true
        })
        (cutout ?: Neo2612CutoutAtlas()).proveDisjointSources(roots, file, nonOwnSources, owner, prefix, copyType)
        val newAliases = aliases.filter { (resource, alias) -> alreadyPresent[resource] != alias }
        if (changes.isEmpty() && newAliases.isEmpty()) return emptyList()
        val single = newAliases.map { (resource, alias) -> buildJsonObject { put("type", sourceType); put("resource", resource); put("sprite", alias) } }
        val at = if (copyType != null && sources.lastOrNull()?.jsonObject?.get("type")?.jsonPrimitive?.content == copyType) sources.size - 1 else sources.size
        val merged = JsonObject(document + ("sources" to JsonArray(sources.take(at) + single + sources.drop(at))))
        val json = Json { prettyPrint = true }
        // Nothing is emitted until the whole graph and atlas have been proved.
        for ((path, value) in changes) update(path, json.encodeToString(JsonObject.serializer(), JsonObject(value)) + "\n")
        if (single.isNotEmpty()) update(file, json.encodeToString(JsonObject.serializer(), merged) + "\n")
        return listOf(ReportNote("Block model texture atlases", "${aliases.size} source item textures reached by block-state, mixed item or standalone model slots get unique blocks-atlas aliases through native SingleFile sources. Original PNG/animation resources, slot references, UVs and item-atlas ids remain intact. ${aliases.entries.joinToString { "${it.key} -> ${it.value}" }}"))
    }
}

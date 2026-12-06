package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Vanilla texture and model ids of the 1.21.1 client jar that the 26.1.2 client jar lacks
 * (vanilla-resource-renames.json; both jar hashes recorded). A project model, blockstate or item resource that
 * names one keeps its 1.21.1 effect only through a proven 26.1.2 rename: a texture that is new in 26.1.2, in the
 * same atlas directory, pixel-identical (dimensions and RGBA) and with an equal .png.mcmeta; a model that is new in
 * 26.1.2, in the same directory, with JSON equal to the 1.21.1 JSON after mapping. Every other reference, and every
 * project file overriding such an id, fails closed naming the resource.
 */
object Neo2612VanillaResources {
    /** Absent 1.21.1 ids of one kind and their proven 26.1.2 renames. */
    class Table(val kind: String, val absent: Set<String>, val renamed: Map<String, String>) {
        /** The 26.1.2 id of a 1.21.1 vanilla id: itself while 26.1.2 has it, its proven rename, or null. */
        fun target(id: String): String? = if (id !in absent) id else renamed[id]
    }

    private val hash = Regex("[0-9a-f]{64}")

    private val document: JsonObject by lazy {
        Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-resource-renames.json"))
            .bufferedReader().use { it.readText() }).jsonObject.also { table ->
            require(table["from"]?.jsonPrimitive?.content == "neoforge@1.21.1" && table["to"]?.jsonPrimitive?.content == "neoforge@26.1.2")
            require(listOf("sourceSha256", "targetSha256").all { table[it]?.jsonPrimitive?.content?.matches(hash) == true })
        }
    }

    val sourceSha256: String get() = document.getValue("sourceSha256").jsonPrimitive.content
    val targetSha256: String get() = document.getValue("targetSha256").jsonPrimitive.content

    val textures: Table by lazy { table("textures") }
    val models: Table by lazy { table("models") }

    private fun table(kind: String): Table {
        val section = document.getValue(kind).jsonObject
        val absent = section.getValue("absent").jsonArray.map { it.jsonPrimitive.content }.toSet()
        val renamed = section.getValue("renamed").jsonObject.mapValues { (id, proof) ->
            val record = proof.jsonObject
            val target = record.getValue("target").jsonPrimitive.content
            require(id in absent && target !in absent && target.startsWith("minecraft:") && target.substringBeforeLast('/') == id.substringBeforeLast('/')) {
                "Vanilla $kind rename $id -> $target is not a same-directory rename of an absent id"
            }
            require(listOf("sourceSha256", "targetSha256").all { record[it]?.jsonPrimitive?.content?.matches(hash) == true }) { "Vanilla $kind rename $id has no file hashes" }
            if (kind == "textures") {
                require(record["rgbaSha256"]?.jsonPrimitive?.content?.matches(hash) == true && record["size"]?.jsonArray?.size == 2) { "Vanilla texture rename $id has no pixel proof" }
                val atlases = record.getValue("atlases").jsonObject
                require(listOf("1.21.1", "26.1.2").all { atlases[it]?.jsonArray?.isNotEmpty() == true }) { "Vanilla texture rename $id has no atlas proof" }
            }
            target
        }
        return Table(kind.removeSuffix("s"), absent, renamed)
    }

    private fun id(value: String) = if (':' in value) value else "minecraft:$value"

    /** Resource folders whose JSON names models and textures: block and item models, blockstates, item definitions. */
    private val FOLDERS = listOf("models", "blockstates", "items")
    private val pretty = Json { prettyPrint = true }

    /**
     * Rewrites the 1.21.1 vanilla ids that the model, blockstate and item JSON of a resource [root] names to their
     * proven 26.1.2 ids. [current] reads a file as earlier rules of the pass left it, [pending] lists files the pass
     * creates, and [update] records a rewrite. Returns the resources this cannot prove.
     */
    private const val TEMPLATE_SPAWN_EGG = "minecraft:item/template_spawn_egg"

    private val spawnEggTable: JsonObject by lazy {
        Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-spawn-egg-textures.json"))
            .bufferedReader().use { it.readText() }).jsonObject.also { table ->
            require(table["from"]?.jsonPrimitive?.content == "neoforge@1.21.1" && table["sourceSha256"]?.jsonPrimitive?.content == sourceSha256) {
                "Spawn egg textures and the vanilla rename table read different 1.21.1 client jars"
            }
            require(table.getValue("model").jsonObject["parent"]?.jsonPrimitive?.content == "minecraft:item/generated")
        }
    }

    /**
     * The 1.21.1 template_spawn_egg textures copied into [namespace]: resource path under a resource root -> bytes and
     * sha256, each verified against the 1.21.1 client jar entry hash recorded in vanilla-spawn-egg-textures.json.
     */
    fun spawnEggTextures(namespace: String): Map<String, Pair<ByteArray, String>> =
        spawnEggTable.getValue("textures").jsonObject.values.associate { value ->
            val record = value.jsonObject
            val bytes = java.util.Base64.getDecoder().decode(record.getValue("base64").jsonPrimitive.content)
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            require(digest == record.getValue("sha256").jsonPrimitive.content) { "Embedded spawn egg texture ${record["entry"]} is not the 1.21.1 client jar's" }
            "assets/$namespace/textures/${record.getValue("path").jsonPrimitive.content}.png" to (bytes to digest)
        }

    /** The template's textures in [namespace]: layer key -> texture id. */
    private fun spawnEggLayers(namespace: String) = spawnEggTable.getValue("textures").jsonObject.mapValues { (_, value) ->
        "$namespace:" + value.jsonObject.getValue("path").jsonPrimitive.content
    }

    /**
     * [spawnEggNamespace] is the namespace holding the copied template_spawn_egg textures when the project builds
     * 1.21.1 spawn eggs (Neo2612SpawnEggs); a model inheriting the template then takes its 1.21.1 geometry: parent
     * item/generated, the template's two layers unless the model sets them.
     *
     * [excluded] names the build-script exclusion of a resource the project's published jar leaves out (lead decision:
     * such resources are carried unchanged and do not gate the port); a resource it names that this migration cannot
     * prove is left unchanged and reported to [carried] with the reasons instead of failing the pass.
     */
    fun migrate(root: Path, current: (Path) -> String, pending: Collection<Path>, update: (Path, String) -> Unit,
                spawnEggNamespace: String? = null, excluded: (Path) -> String? = { null },
                carried: (Path, List<String>, String) -> Unit = { _, _, _ -> }): List<String> {
        val assets = root.resolve("assets")
        if (!assets.isDirectory()) return emptyList()
        val errors = mutableListOf<String>()
        // The errors of one resource gate the pass, unless the published jar leaves that resource out: then it stays as it is.
        fun settle(file: Path, found: List<String>): Boolean {
            if (found.isEmpty()) return true
            val exclusion = excluded(file)
            if (exclusion == null) errors += found else carried(file, found, exclusion)
            return false
        }
        // A project file in the minecraft namespace overrides the vanilla resource; 26.1.2 no longer uses the 1.21.1 id.
        val overridden = mutableSetOf<String>()
        for ((folder, table, extensions) in listOf(Triple("textures", textures, listOf(".png", ".png.mcmeta")), Triple("models", models, listOf(".json")))) {
            val base = assets.resolve("minecraft/$folder")
            if (!base.isDirectory()) continue
            Files.walk(base).use { files -> files.filter { it.isRegularFile() }.sorted().toList() }.forEach { file ->
                val relative = base.relativize(file).toString().replace('\\', '/')
                val extension = extensions.firstOrNull { relative.endsWith(it) } ?: return@forEach
                val vanilla = "minecraft:" + relative.removeSuffix(extension)
                if (vanilla !in table.absent) return@forEach
                overridden += "${table.kind}:$vanilla"
                settle(file, listOf("Resource $file overrides 1.21.1 vanilla ${table.kind} $vanilla, which 26.1.2 no longer has" +
                    (table.renamed[vanilla]?.let { " (its 26.1.2 counterpart is $it)" } ?: "") + "; the override would silently stop applying"))
            }
        }
        val pendingJson = pending.filter { file -> file.startsWith(assets) && file.extension == "json" }
        val files = sortedSetOf<Path>()
        Files.list(assets).use { namespaces -> namespaces.filter { it.isDirectory() }.toList() }.forEach { namespace ->
            for (folder in FOLDERS) {
                val base = namespace.resolve(folder)
                if (base.isDirectory()) Files.walk(base).use { walk -> walk.filter { it.isRegularFile() && it.extension == "json" }.forEach { files.add(it) } }
                pendingJson.filter { it.startsWith(base) }.forEach { files.add(it) }
            }
        }
        for (file in files) {
            val found = mutableListOf<String>()
            // A resource with errors keeps its text when the published jar leaves it out; otherwise its errors gate the pass.
            fun write(text: String) { if (settle(file, found) || excluded(file) == null) update(file, text) }
            val text = current(file)
            val element = try { Json.parseToJsonElement(text) } catch (failure: Exception) {
                found += "Resource $file cannot be read as JSON to prove the 1.21.1 vanilla ids it names: ${failure.message?.lineSequence()?.firstOrNull()}"
                settle(file, found)
                continue
            }
            val renames = linkedMapOf<String, String>()
            fun reference(value: JsonPrimitive, table: Table, where: String): JsonPrimitive {
                val vanilla = id(value.content)
                if (vanilla !in table.absent || "${table.kind}:$vanilla" in overridden) return value
                val target = table.renamed[vanilla] ?: run {
                    found += "Resource $file names 1.21.1 vanilla ${table.kind} $vanilla at $where, which 26.1.2 lacks with no proven 26.1.2 ${table.kind} in its place"
                    return value
                }
                renames[value.content] = target
                return JsonPrimitive(target)
            }
            fun walk(node: JsonElement, where: String): JsonElement = when (node) {
                is JsonObject -> JsonObject(node.mapValues { (key, value) ->
                    val path = "$where/$key"
                    when {
                        key in setOf("parent", "model") && value is JsonPrimitive && value.isString -> reference(value, models, path)
                        key == "textures" && value is JsonObject -> JsonObject(value.mapValues { (name, texture) ->
                            if (texture is JsonPrimitive && texture.isString && !texture.content.startsWith("#")) reference(texture, textures, "$path/$name")
                            else walk(texture, "$path/$name")
                        })
                        else -> walk(value, path)
                    }
                })
                is JsonArray -> JsonArray(node.mapIndexed { index, value -> walk(value, "$where[$index]") })
                is JsonPrimitive -> node.also {
                    val vanilla = if (node.isString) id(node.content) else null
                    if (vanilla != null && (vanilla in textures.absent || vanilla in models.absent))
                        found += "Resource $file names 1.21.1 vanilla id $vanilla at $where, a position whose 26.1.2 meaning this port cannot prove"
                }
            }
            // 1.21.1 minecraft:item/template_spawn_egg: {"parent": "item/generated", "textures": {"layer0": "item/spawn_egg",
            // "layer1": "item/spawn_egg_overlay"}}; the model's own textures replace the template's.
            val parent = ((element as? JsonObject)?.get("parent") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::id)
            val spawnEgg = parent == TEMPLATE_SPAWN_EGG && "${models.kind}:$TEMPLATE_SPAWN_EGG" !in overridden && file.toString().replace('\\', '/').contains("/models/")
            val source = if (!spawnEgg) element else if (spawnEggNamespace == null) {
                found += "Resource $file inherits 1.21.1 $TEMPLATE_SPAWN_EGG, but this project builds no 1.21.1 spawn egg whose colours a 26.1.2 item tint keeps"
                settle(file, found)
                continue
            } else {
                val model = element.jsonObject
                val own = model["textures"]?.jsonObject.orEmpty()
                JsonObject(model.mapValues { (key, value) -> if (key == "parent") JsonPrimitive("minecraft:item/generated") else value } +
                    ("textures" to JsonObject(spawnEggLayers(spawnEggNamespace).mapValues { JsonPrimitive(it.value) } + own)))
            }
            val migrated = walk(source, "")
            if (spawnEgg) {
                write(pretty.encodeToString(JsonElement.serializer(), migrated) + "\n")
                continue
            }
            if (renames.isEmpty() || migrated == element) {
                settle(file, found)
                continue
            }
            // Keep the file's layout: each renamed literal occurs only where it was renamed when the reparsed text agrees.
            var rewritten = text
            for ((old, new) in renames) rewritten = rewritten.replace(JsonPrimitive(old).toString(), JsonPrimitive(new).toString())
            val exact = runCatching { Json.parseToJsonElement(rewritten) }.getOrNull() == migrated
            write(if (exact) rewritten else pretty.encodeToString(JsonElement.serializer(), migrated) + "\n")
        }
        return errors
    }
}

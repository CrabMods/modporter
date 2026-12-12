package com.modporter.rules.forge1122to1165

import com.modporter.rules.forge1122to1165.StockResourceFiles.expect
import com.modporter.rules.forge1122to1165.StockResourceFiles.read
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * An unchanged item model is a dependency, not a migration edit. A block parent
 * must already be covered by the block-model reader. A generated layer must be
 * covered by the same physical sprite reader as a direct block texture.
 */
internal class InventoryModelBindings private constructor(
    private val inputs: Map<Path, ByteArray>,
    private val blocks: Set<Path>,
    private val sprites: Set<Path>,
    private val artCheck: () -> Unit,
    private val layers: Int,
) {
    val summary = if (inputs.isEmpty()) "" else
        " Verified ${inputs.size} unchanged item models and $layers local layers. Stock art may differ."

    fun include(expected: MutableSet<Path>, required: MutableSet<Path>) {
        require(blocks.all { it in expected }) { "Unowned item-to-block model reference" }
        require(inputs.keys.all(expected::add)) { "Overlapping item model owners" }
        inputs.forEach(::expect)
        required.addAll(sprites)
        artCheck()
    }

    companion object {
        private val domain = Regex("[a-z0-9_][a-z0-9_.-]+")
        private val segment = Regex("[a-z0-9_][a-z0-9_.-]*")
        private val cameras = setOf("thirdperson_righthand", "thirdperson_lefthand", "firstperson_righthand",
            "firstperson_lefthand", "head", "gui", "ground", "fixed")

        private fun name(path: String): String {
            require(path.length in 1..240 && path.split('/').all(segment::matches) &&
                !path.endsWith(".png") && !path.endsWith(".json")) { "Invalid inventory model resource path: $path" }
            return path
        }

        private fun string(value: JsonElement?): String {
            require(value is JsonPrimitive && value.isString) { "Expected a literal item model reference" }
            return value.content
        }

        private fun display(element: JsonElement) {
            require(element is JsonObject && element.isNotEmpty() && element.keys.all { it in cameras }) {
                "Unsupported item display context"
            }
            for (view in element.values) {
                require(view is JsonObject && view.isNotEmpty())
                for ((key, vector) in view) {
                    val limit = when (key) {
                        "rotation" -> 360.0
                        "translation" -> 80.0
                        "scale" -> 4.0
                        else -> error("Unsupported item transform: $key")
                    }
                    require(vector is JsonArray && vector.size == 3 && vector.all {
                        it is JsonPrimitive && !it.isString && it.content.toDoubleOrNull()?.let { n -> n in -limit..limit } == true
                    }) { "Expected a bounded item transform triple" }
                }
            }
        }

        fun capture(root: Path, files: Set<Path>, clients: StockClientArchives, art: String?): InventoryModelBindings {
            val assets = root.resolve("assets")
            val inputs = linkedMapOf<Path, ByteArray>()
            val blocks = linkedSetOf<Path>()
            val sprites = linkedSetOf<Path>()
            val generated = linkedSetOf<String>()
            val stock = linkedSetOf<String>()
            var layers = 0
            var remaining = 4 * 1024 * 1024
            for (file in files.sorted()) {
                if (!file.startsWith(assets)) continue
                val relative = assets.relativize(file)
                if (relative.nameCount < 4 || relative.getName(1).toString() != "models" ||
                    relative.getName(2).toString() != "item") continue
                val ns = relative.getName(0).toString()
                require(domain.matches(ns) && ns != "minecraft" && file.fileName.toString().endsWith(".json") &&
                    inputs.size < 2048) { "Unsupported item model owner or file: $relative" }
                name(relative.subpath(3, relative.nameCount).joinToString("/").removeSuffix(".json"))
                val bytes = read(file)
                remaining -= bytes.size
                require(bytes.size <= 65536 && remaining >= 0) { "Inventory model cohort exceeds budget" }
                inputs[file] = bytes
                val model = StockModelTextures.readLiteral(bytes.decodeToString(throwOnInvalidSequence = true))
                require(model.keys.all { it == "parent" || it == "display" || it == "textures" }) {
                    "Custom model, predicate or geometry needs review: $relative"
                }
                model["display"]?.let(::display)
                val parent = string(model["parent"])
                val owner = parent.substringBefore(':', "minecraft")
                val id = name(parent.substringAfter(':'))
                val folder = assets.resolve(ns)
                when {
                    owner == "minecraft" && id.startsWith("item/") -> {
                        generated += id
                        val table = model["textures"]
                        require(table is JsonObject && table.size in 1..5) { "Expected one to five inventory layers" }
                        for (i in 0 until table.size) {
                            val sprite = string(table["layer$i"])
                            require(sprite.startsWith("$ns:")) { "Expected a direct local item layer: $sprite" }
                            sprites.add(folder.resolve("textures").resolve(name(sprite.substringAfter(':')) + ".png"))
                            layers++
                        }
                    }
                    id.startsWith("block/") && "textures" !in model -> when (owner) {
                        ns -> blocks.add(folder.resolve("models").resolve("$id.json"))
                        "minecraft" -> stock += id
                        else -> error("Foreign item model parent: $parent")
                    }
                    else -> error("Unverified item model parent or texture overrides: $parent")
                }
            }
            if (stock.isNotEmpty() || generated.isNotEmpty()) {
                val (old, target) = clients.verify()
                val atlas by lazy { StockTextureAtlas.load(clients, art) }
                ZipFile(old.toFile()).use { before ->
                    ZipFile(target.toFile()).use { after ->
                        val checked = mutableSetOf<String>()
                        for (id in generated) checkGenerated(id, before, after, checked)
                        for (id in stock) checkGeometry(id, before, after, atlas)
                    }
                }
            }
            return InventoryModelBindings(inputs, blocks, sprites, {
                if (stock.isNotEmpty()) StockTextureAtlas.verify(clients, art)
            }, layers)
        }

        private fun stockText(archive: ZipFile, id: String): String {
            val entry = requireNotNull(archive.getEntry("assets/minecraft/models/$id.json")) { "Missing stock parent: $id" }
            require(entry.size in 1L..65536L)
            val bytes = archive.getInputStream(entry).use { it.readNBytes(65537) }
            require(bytes.size.toLong() == entry.size)
            return bytes.decodeToString(throwOnInvalidSequence = true)
        }

        private fun checkGenerated(id: String, old: ZipFile, target: ZipFile, checked: MutableSet<String>) {
            val chain = linkedSetOf<String>()
            var parent = id
            while (parent !in checked && parent != "builtin/generated") {
                require(parent.startsWith("item/") && chain.size < 8 && chain.add(parent)) { "Not a generated parent: $id" }
                val source = StockModelTextures.readLiteral(stockText(old, parent))
                val next = StockModelTextures.readLiteral(stockText(target, parent))
                require(source.keys.all { it == "parent" || it == "display" }) { "Non-template parent: $parent" }
                parent = name(string(source["parent"]).removePrefix("minecraft:"))
                // 1.16.5 declares front lighting on the generated root. Do not
                // generalize this exception to arbitrary children or geometry.
                if (parent == "builtin/generated") {
                    require(string(next["gui_light"]) == "front" && next - "gui_light" == source)
                } else require(next == source) { "Changed generated stock template: $id" }
            }
            checked.addAll(chain)
        }

        private fun checkGeometry(id: String, old: ZipFile, target: ZipFile, atlas: StockTextureAtlas) {
            val model = StockModelTextures.parse(stockText(old, id), "minecraft", atlas)
            val mapped = StockModelTextures.readLiteral(model.text)
            val next = StockModelTextures.readLiteral(stockText(target, id))
            require("parent" !in mapped && "elements" in mapped && model.legacy == true &&
                mapped - "textures" == next - "textures") { "Changed or inherited stock item geometry: $id" }
            fun slots(obj: JsonObject) = (obj.getValue("textures") as JsonObject).mapValues { (_, v) ->
                string(v).removePrefix("minecraft:")
            }
            require(slots(next) == slots(mapped)) { "Stock inventory model textures do not match: $id" }
        }
    }
}

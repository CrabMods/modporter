package com.modporter.rules.forge1122to1165

import com.modporter.rules.forge1122to1165.StockResourceFiles.expect
import com.modporter.rules.forge1122to1165.StockResourceFiles.read
import java.nio.file.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The catalog and the namespace's actual Ogg bank form one read-only role.
 * Distinct events may share a file. Never deduplicate the ordered sound choices.
 */
internal class ClientSoundAssets private constructor(
    private val inputs: Map<Path, ByteArray>,
    private val events: Int,
    private val choices: Int,
    private val clips: Int,
    private val unlisted: Int,
) {
    val summary = if (inputs.isEmpty()) "" else
        " Checked $events sound events, $choices ordered choices and $clips unchanged Vorbis files " +
            "($unlisted not listed). Decoded sample equivalence and playback are not verified."

    fun include(expected: MutableSet<Path>) {
        require(inputs.keys.all(expected::add)) { "Overlapping sound asset owners" }
        inputs.forEach(::expect)
    }

    companion object {
        private val domain = Regex("[a-z0-9_][a-z0-9_.-]+")
        private val part = Regex("[a-z0-9_][a-z0-9_.-]*")

        private fun path(id: String): String {
            require(id.length in 1..240 && id.split('/').all(part::matches) && !id.endsWith(".ogg")) {
                "Unsafe or ambiguous sound path: $id"
            }
            return id
        }

        private fun literal(value: JsonElement?): String {
            require(value is JsonPrimitive && value.isString) { "Expected a literal sound identifier" }
            return value.content
        }

        internal fun catalog(bytes: ByteArray, namespace: String): Map<String, List<String>> {
            require(bytes.size in 1..262144 && domain.matches(namespace) && namespace != "minecraft") {
                "Unexpected sound catalog size or namespace"
            }
            val table = StockModelTextures.readLiteral(bytes.decodeToString(throwOnInvalidSequence = true))
            require(table.size in 1..2048) { "Expected a bounded sound event table" }
            return table.mapValues { (key, event) ->
                path(key)
                require(event is JsonObject && event.keys.all { it == "sounds" || it == "category" }) {
                    "Custom sound event fields: $key"
                }
                // This legacy annotation is not an event registration or a mixer choice.
                // Both client catalog readers ignore it; never turn it into a new setting.
                event["category"]?.let { require(part.matches(literal(it))) { "Invalid category label: $key" } }
                val samples = event["sounds"]
                require(samples is JsonArray && samples.size in 1..256) { "Expected a direct sound list: $key" }
                samples.map { entry ->
                    val id = if (entry is JsonObject) {
                        require(entry.keys == setOf("name")) { "Sound event indirection, streaming or custom choices: $key" }
                        literal(entry["name"])
                    } else literal(entry)
                    require(id.startsWith("$namespace:")) { "Foreign or unqualified sound sample: $id" }
                    path(id.substringAfter(':'))
                }
            }
        }

        fun capture(root: Path, files: Set<Path>): ClientSoundAssets {
            val assets = root.resolve("assets")
            val inputs = linkedMapOf<Path, ByteArray>()
            val expected = linkedSetOf<Path>()
            val folders = linkedSetOf<Path>()
            var budget = 16 * 1024 * 1024
            var events = 0
            var choices = 0
            var clips = 0
            fun retain(file: Path): ByteArray {
                val bytes = read(file)
                budget -= bytes.size
                require(budget >= 0 && inputs.put(file, bytes) == null) { "Invalid or excessive sound cohort" }
                return bytes
            }
            for (file in files.sorted()) {
                if (!file.startsWith(assets) || assets.relativize(file).nameCount != 2 ||
                    file.fileName.toString() != "sounds.json") continue
                val folder = file.parent.resolve("sounds")
                folders.add(folder)
                val table = catalog(retain(file), file.parent.fileName.toString())
                events += table.size
                for (options in table.values) {
                    choices += options.size
                    require(choices <= 8192) { "Excessive sound choices" }
                    for (id in options) expected.add(folder.resolve("$id.ogg"))
                }
            }
            val missing = expected - files
            require(missing.isEmpty()) { "Missing sound sample: " + root.relativize(missing.first()) }
            val held = mutableListOf<String>()
            for (file in files.sorted()) {
                if (!file.startsWith(assets)) continue
                val local = assets.relativize(file)
                if (local.nameCount < 3 || local.getName(1).toString() != "sounds") continue
                require(assets.resolve(local.subpath(0, 2)) in folders && file.fileName.toString().endsWith(".ogg") &&
                    ++clips <= 2048) { "No checked local sound bank covers $local" }
                path(local.subpath(2, local.nameCount).joinToString("/").removeSuffix(".ogg"))
                val bytes = retain(file)
                try {
                    VorbisResource.check(bytes)
                } catch (e: IllegalArgumentException) {
                    if (held.size < 4) held += "$local: " + (e.message ?: "Invalid Vorbis resource")
                }
            }
            require(held.isEmpty()) { held.joinToString("; ") }
            return ClientSoundAssets(inputs, events, choices, clips, clips - expected.size)
        }
    }
}

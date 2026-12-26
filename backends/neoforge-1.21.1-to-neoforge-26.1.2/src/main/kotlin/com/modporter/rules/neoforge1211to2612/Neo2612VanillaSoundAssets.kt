// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries

/**
 * Rewrites vanilla 1.21.1 sound asset file paths in `assets/<ns>/sounds.json` that Mojang relocated or renamed
 * between Minecraft 1.21.1 (asset index 17) and Minecraft 26.1.2 (asset index 30).
 * Only vanilla (`minecraft:` or unprefixed) file entries are updated; custom namespaces and `"type": "event"`
 * references stay untouched.
 */
internal object Neo2612VanillaSoundAssets {
    const val RULE = "neo2612-vanilla-sound-assets"

    private val RENAMES: Map<String, String> = buildMap {
        // entity/leashknot -> renamed place1..3 to leash1..3 and break1..3 to break
        for (i in 1..3) put("entity/leashknot/place$i", "entity/leashknot/leash$i")
        for (i in 1..3) put("entity/leashknot/break$i", "entity/leashknot/break")
        // entity/glow_squid -> mob/glow_squid
        for (i in 1..5) put("entity/glow_squid/ambient$i", "mob/glow_squid/ambient$i")
        for (i in 1..3) put("entity/glow_squid/death$i", "mob/glow_squid/death$i")
        for (i in 1..4) put("entity/glow_squid/hurt$i", "mob/glow_squid/hurt$i")
        for (i in 1..3) put("entity/glow_squid/squirt$i", "mob/glow_squid/squirt$i")
        // entity/squid -> mob/squid
        for (i in 1..5) put("entity/squid/ambient$i", "mob/squid/ambient$i")
        for (i in 1..3) put("entity/squid/death$i", "mob/squid/death$i")
        for (i in 1..4) put("entity/squid/hurt$i", "mob/squid/hurt$i")
        for (i in 1..3) put("entity/squid/squirt$i", "mob/squid/squirt$i")
        // entity/horse/eat -> mob/horse/eat
        for (i in 1..5) put("entity/horse/eat$i", "mob/horse/eat$i")
        // entity/pufferfish -> mob/pufferfish
        for (i in 1..2) put("entity/pufferfish/blow_out$i", "mob/pufferfish/blow_out$i")
        for (i in 1..2) put("entity/pufferfish/blow_up$i", "mob/pufferfish/blow_up$i")
        for (i in 1..2) put("entity/pufferfish/death$i", "mob/pufferfish/death$i")
        for (i in 1..4) put("entity/pufferfish/flop$i", "mob/pufferfish/flop$i")
        for (i in 1..2) put("entity/pufferfish/hurt$i", "mob/pufferfish/hurt$i")
        for (i in 1..2) put("entity/pufferfish/sting$i", "mob/pufferfish/sting$i")
        // entity/rabbit/attack -> mob/rabbit/attack
        for (i in 1..4) put("entity/rabbit/attack$i", "mob/rabbit/attack$i")
        // entity/guardian/ambient -> mob/guardian/guardian_idle
        for (i in 1..4) put("entity/guardian/ambient$i", "mob/guardian/guardian_idle$i")
        // mob/wolf -> mob/wolf/classic
        for (i in 1..3) put("mob/wolf/bark$i", "mob/wolf/classic/bark$i")
        put("mob/wolf/death", "mob/wolf/classic/death")
        for (i in 1..3) put("mob/wolf/growl$i", "mob/wolf/classic/growl$i")
        for (i in 1..3) put("mob/wolf/hurt$i", "mob/wolf/classic/hurt$i")
        put("mob/wolf/panting", "mob/wolf/classic/panting")
        put("mob/wolf/whine", "mob/wolf/classic/whine")
    }

    private fun renamePath(raw: String): String? {
        val explicitVanilla = raw.startsWith("minecraft:")
        if (!explicitVanilla && ':' in raw) return null
        val path = if (explicitVanilla) raw.removePrefix("minecraft:") else raw
        val mapped = RENAMES[path] ?: return null
        return if (explicitVanilla) "minecraft:$mapped" else mapped
    }

    fun migrate(
        roots: List<Path>,
        read: (Path) -> String,
        parse: (String) -> JsonElement,
        pretty: Json,
        emit: (Path, String) -> Unit
    ) {
        for (root in roots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            for (nsDir in assets.listDirectoryEntries().filter { it.isDirectory() }.sorted()) {
                val soundsFile = nsDir.resolve("sounds.json")
                if (!soundsFile.isRegularFile()) continue
                val parsed = runCatching { parse(read(soundsFile)) }.getOrNull() as? JsonObject ?: continue
                var changed = false
                val updatedRoot = buildJsonObject {
                    for ((eventKey, eventValue) in parsed) {
                        val eventObj = eventValue as? JsonObject
                        val soundsArr = eventObj?.get("sounds") as? JsonArray
                        if (eventObj == null || soundsArr == null) {
                            put(eventKey, eventValue)
                            continue
                        }
                        var eventChanged = false
                        val seenPaths = mutableSetOf<String>()
                        val newSounds = buildJsonArray {
                            for (entry in soundsArr) {
                                when {
                                    entry is JsonPrimitive && entry.isString -> {
                                        val mapped = renamePath(entry.content)
                                        if (mapped != null) {
                                            eventChanged = true
                                            // Avoid duplicate identical entries (e.g. break1/2/3 all mapping to break).
                                            if (seenPaths.add(mapped)) add(JsonPrimitive(mapped))
                                        } else {
                                            add(entry)
                                        }
                                    }
                                    entry is JsonObject -> {
                                        val entryType = (entry["type"] as? JsonPrimitive)?.contentOrNull
                                        val namePrim = entry["name"] as? JsonPrimitive
                                        val mapped = if ((entryType == null || entryType == "file") && namePrim?.isString == true) {
                                            renamePath(namePrim.content)
                                        } else null
                                        if (mapped != null) {
                                            eventChanged = true
                                            add(buildJsonObject {
                                                for ((k, v) in entry) {
                                                    put(k, if (k == "name") JsonPrimitive(mapped) else v)
                                                }
                                            })
                                        } else {
                                            add(entry)
                                        }
                                    }
                                    else -> add(entry)
                                }
                            }
                        }
                        if (eventChanged) {
                            changed = true
                            put(eventKey, buildJsonObject {
                                for ((k, v) in eventObj) {
                                    put(k, if (k == "sounds") newSounds else v)
                                }
                            })
                        } else {
                            put(eventKey, eventValue)
                        }
                    }
                }
                if (changed) {
                    emit(soundsFile, pretty.encodeToString(JsonObject.serializer(), updatedRoot) + "\n")
                }
            }
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Bring checked-in legacy tables and their vanilla entry codecs into the target loot-table registry layout. */
internal object Neo2612LegacyLootTables {
    const val RULE = "neo2612-legacy-loot-tables"

    fun moves(roots: List<Path>): Map<Path, Path> {
        val moves = linkedMapOf<Path, Path>()
        val claimed = hashSetOf<Path>()
        val uniqueRoots = roots.filter { it.isDirectory() }
            .distinctBy { it.toAbsolutePath().normalize() }
            .map { it to it.toAbsolutePath().normalize() }
        val topRoots = uniqueRoots.filter { (_, norm) ->
            uniqueRoots.none { (_, other) -> other != norm && norm.startsWith(other) }
        }
        val seenPacks = hashSetOf<Path>()
        val allPacks = mutableListOf<Pair<Path, Path>>()
        for ((root, rootNorm) in uniqueRoots) {
            if (seenPacks.add(rootNorm)) allPacks += root to rootNorm
            // A subdirectory with its own pack metadata can be selected as a built-in mod pack.
            for (sub in root.listDirectoryEntries()
                .filter { it.isDirectory() && it.resolve("pack.mcmeta").isRegularFile() }.sorted()) {
                val subNorm = sub.toAbsolutePath().normalize()
                if (seenPacks.add(subNorm)) allPacks += sub to subNorm
            }
        }
        for ((pack, packNorm) in allPacks) {
            val topRoot = topRoots.firstOrNull { (_, norm) -> packNorm == norm || packNorm.startsWith(norm) }?.first ?: pack
            val data = pack.resolve("data")
            if (!data.isDirectory()) continue
            for (namespace in data.listDirectoryEntries().filter { it.isDirectory() }.sorted()) {
                val legacy = namespace.resolve("loot_tables")
                if (!legacy.isDirectory()) continue
                Files.walk(legacy).use { files ->
                    files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { file ->
                        val target = namespace.resolve("loot_table").resolve(legacy.relativize(file))
                        val relative = topRoot.relativize(target)
                        require(claimed.add(relative) && topRoots.none { (r, _) -> r.resolve(relative).exists() }) {
                            "Legacy loot table conflicts with an existing target resource: $file -> $target"
                        }
                        moves[file] = target
                    }
                }
            }
        }
        return moves
    }

    fun migrate(value: JsonElement, where: String): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map { migrate(it, where) })
        is JsonObject -> {
            val children = JsonObject(value.mapValues { (_, child) -> migrate(child, where) })
            when {
                id(children["type"]) == "minecraft:loot_table" && "name" in children -> {
                    val name = children.getValue("name")
                    require(id(name) != null && "value" !in children) {
                        "Legacy nested loot table needs one referenced table ID: $where"
                    }
                    JsonObject(children - "name" + ("value" to name))
                }
                id(children["function"]) == "minecraft:looting_enchant" -> {
                    require("count" in children && "enchantment" !in children &&
                        children.keys.all { it in setOf("function", "count", "limit", "conditions") }) {
                        "Legacy looting count function has unsupported fields: $where"
                    }
                    // EnchantedCountIncreaseFunction#lootingMultiplier selects the vanilla looting enchantment.
                    JsonObject(children + mapOf(
                        "function" to JsonPrimitive("minecraft:enchanted_count_increase"),
                        "enchantment" to JsonPrimitive("minecraft:looting")
                    ))
                }
                else -> children
            }
        }
        else -> value
    }

    private fun id(value: JsonElement?): String? =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let {
            if (':' in it) it else "minecraft:$it"
        }
}

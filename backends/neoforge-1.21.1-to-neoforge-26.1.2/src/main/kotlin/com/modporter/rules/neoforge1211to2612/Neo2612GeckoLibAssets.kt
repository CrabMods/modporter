package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

/** Move GeckoLib assets to the pinned loader's new directories while keeping their bytes. */
internal object Neo2612GeckoLibAssets {
    const val RULE = "neo2612-geckolib-asset-directory"
    private data class Layout(
        val source: String, val target: String, val suffix: String, val jsonKey: String,
        val aliasSuffixes: List<String>
    )

    private val layouts = listOf(
        Layout("geo", "geckolib/models", ".geo.json", "minecraft:geometry", listOf(".geo.json", ".json")),
        Layout("animations", "geckolib/animations", ".animation.json", "animations", listOf(".animation.json", ".animations.json", ".json"))
    )

    fun plan(roots: List<Path>): Map<Path, Path> {
        val results = linkedMapOf<Path, Path>()
        val resourceIds = mutableSetOf<Path>()
        for (root in roots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            for (namespace in assets.listDirectoryEntries().filter { it.isDirectory() }.sorted()) for (layout in layouts) {
                val sourceRoot = namespace.resolve(layout.source)
                if (!sourceRoot.isDirectory()) continue
                val files = Files.walk(sourceRoot).use { stream ->
                    stream.filter { it.isRegularFile() && it.name.endsWith(layout.suffix) }.sorted().toList()
                }
                for (file in files) {
                    val body = Json.parseToJsonElement(file.readText()) as? JsonObject ?: continue
                    if (layout.jsonKey !in body) continue
                    val relative = sourceRoot.relativize(file)
                    val stem = relative.toString().removeSuffix(layout.suffix)
                    val targetId = Path.of("assets", namespace.name, layout.target, stem)
                    require(resourceIds.add(targetId) && roots.none { other ->
                        layout.aliasSuffixes.any { suffix -> other.resolve("$targetId$suffix").exists() }
                    }) { "GeckoLib asset id collides at $targetId while moving $file" }
                    results[file] = root.resolve("$targetId${layout.suffix}")
                }
            }
        }
        return results
    }
}

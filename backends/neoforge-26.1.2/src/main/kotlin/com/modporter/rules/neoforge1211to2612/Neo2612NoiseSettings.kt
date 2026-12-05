package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Migrates `data/<namespace>/worldgen/noise_settings/` JSON files from the 1.21.1 `NoiseRouter` codec to the 26.1.2 codec.
 *
 * In 26.1.2 (`NoiseRouter.CODEC`), `noise_router.initial_density_without_jaggedness` was removed and replaced by the required
 * `noise_router.preliminary_surface_level` density function.
 * - Constant values `<= 0.390625` (including `0`, as in Nether/End/Caves presets) become `0.0` (matching vanilla 26.1.2
 *   `NoiseRouterData`).
 * - General expressions become `minecraft:find_top_surface` over `[noise.min_y, noise.min_y + noise.height]` at cell
 *   height `noise.size_vertical * 4`, checking `density = (-0.390625 + initial_density_without_jaggedness) > 0.0`
 *   (`NoiseRouterData.preliminarySurfaceLevel` / `DensityFunctions.FindTopSurface`).
 */
object Neo2612NoiseSettings {
    const val RULE = "neo2612-noise-settings"

    private const val THRESHOLD = 0.390625

    fun migrate(content: JsonObject, path: String): JsonObject {
        val router = content["noise_router"]?.jsonObject ?: return content
        if ("initial_density_without_jaggedness" !in router) return content

        val updatedRouter = if ("preliminary_surface_level" in router) {
            buildJsonObject {
                for ((key, value) in router) {
                    if (key != "initial_density_without_jaggedness") put(key, value)
                }
            }
        } else {
            val initial = router.getValue("initial_density_without_jaggedness")
            val numeric = (initial as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
            val preliminary: JsonElement = if (numeric != null && numeric <= THRESHOLD) {
                JsonPrimitive(0.0)
            } else {
                val noise = requireNotNull(content["noise"]?.jsonObject) {
                    "$path: missing noise settings block for initial_density_without_jaggedness migration"
                }
                val minY = requireNotNull(noise["min_y"]?.jsonPrimitive?.intOrNull) { "$path: missing noise.min_y" }
                val height = requireNotNull(noise["height"]?.jsonPrimitive?.intOrNull) { "$path: missing noise.height" }
                val sizeVertical = requireNotNull(noise["size_vertical"]?.jsonPrimitive?.intOrNull) { "$path: missing noise.size_vertical" }
                require(sizeVertical > 0) { "$path: invalid noise.size_vertical $sizeVertical" }
                buildJsonObject {
                    put("type", "minecraft:find_top_surface")
                    put("density", buildJsonObject {
                        put("type", "minecraft:add")
                        put("argument1", -THRESHOLD)
                        put("argument2", initial)
                    })
                    put("upper_bound", (minY + height).toDouble())
                    put("lower_bound", minY)
                    put("cell_height", sizeVertical * 4)
                }
            }
            buildJsonObject {
                for ((key, value) in router) {
                    if (key == "initial_density_without_jaggedness") {
                        put("preliminary_surface_level", preliminary)
                    } else {
                        put(key, value)
                    }
                }
            }
        }

        return buildJsonObject {
            for ((key, value) in content) {
                put(key, if (key == "noise_router") updatedRouter else value)
            }
        }
    }
}

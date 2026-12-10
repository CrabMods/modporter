package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Registers [LegacyFaceBakeryUvBoundsMixin] when project cuboid model JSONs author face UVs outside `[0, 16]`.
 *
 * In 1.21.1 such faces baked normally; in 26.1.2 `FaceBakery#computeMaterialTransparency` forwards unclamped UVs
 * to `NativeImage#computeTransparency`, throwing `IllegalArgumentException` and dropping the baked model.
 */
internal object Neo2612OutOfBoundsModelUvs {
    private const val FACE_BAKERY_TARGET = "net.minecraft.client.resources.model.cuboid.FaceBakery"
    private const val FACE_BAKERY_SOURCE = "net/minecraft/client/resources/model/cuboid/FaceBakery.java"
    private const val FACE_BAKERY_SHA256 = "6c3d2857c2b0df34696cd26fdf253465a0d9b9da3f52ca0b44a401f17d6f96f0"

    fun registerIfNeeded(project: Path, mixins: Neo2612GeneratedMixins) {
        if (Neo2612ModMetadata.modIdOrNull(project) == null && Neo2612ModMetadata.supportOwner(project) == null) return
        val roots = (listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")) +
            Neo2612CarriedOutputs.roots(project)).filter { it.isDirectory() }.distinct()
        if (!hasOutOfBoundsUv(roots)) return
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFaceBakeryUvBoundsMixin.java.template"))
            .bufferedReader().use { it.readText() }
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyFaceBakeryUvBoundsMixin", source, FACE_BAKERY_TARGET,
            FACE_BAKERY_SOURCE, FACE_BAKERY_SHA256, Neo2612GeneratedMixins.Side.CLIENT,
            family = "out-of-bounds cuboid model UVs"))
    }

    internal fun hasOutOfBoundsUv(roots: List<Path>): Boolean {
        for (root in roots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            val found = Files.list(assets).use { namespaces ->
                namespaces.filter { it.isDirectory() }.toList().any { namespace ->
                    val models = namespace.resolve("models")
                    models.isDirectory() && Files.walk(models).use { files ->
                        files.filter { it.isRegularFile() && it.extension == "json" }.anyMatch { file ->
                            val json = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return@anyMatch false
                            containsOutOfBoundsUv(json)
                        }
                    }
                }
            }
            if (found) return true
        }
        return false
    }

    private fun containsOutOfBoundsUv(model: JsonObject): Boolean {
        val elements = model["elements"] as? JsonArray
        if (elements != null) {
            for (element in elements) {
                val faces = (element as? JsonObject)?.get("faces") as? JsonObject ?: continue
                for (face in faces.values) {
                    val uv = (face as? JsonObject)?.get("uv") as? JsonArray ?: continue
                    if (uv.any { coord ->
                            val value = (coord as? JsonPrimitive)?.doubleOrNull ?: return@any false
                            value < 0.0 || value > 16.0
                        }) return true
                }
            }
        }
        for (containerKey in listOf("children", "perspectives")) {
            val obj = model[containerKey] as? JsonObject ?: continue
            if (obj.values.any { (it as? JsonObject)?.let(::containsOutOfBoundsUv) == true }) return true
        }
        val base = model["base"] as? JsonObject
        return base != null && containsOutOfBoundsUv(base)
    }
}

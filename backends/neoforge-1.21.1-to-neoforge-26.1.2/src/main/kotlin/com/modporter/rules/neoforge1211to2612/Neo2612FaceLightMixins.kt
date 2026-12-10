package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Registers the client-side per-component baked face light mixins when a project authors non-exact 1.21.1
 * {@code neoforge_data} face light (partial block face light `1..14` or unequal block/sky light `0..15`)
 * in model JSONs or datagen builders.
 */
internal object Neo2612FaceLightMixins {
    private const val CUBOID_FACE_TARGET = "net.minecraft.client.resources.model.cuboid.CuboidFace\$Deserializer"
    private const val CUBOID_FACE_SOURCE = "net/minecraft/client/resources/model/cuboid/CuboidFace.java"
    private const val CUBOID_FACE_SHA256 = "209599fc342f1d338d8d8585b4bf301122a3d52243ccf3b2b35f74b8f572291a"

    private const val ELEMENT_TARGET = "net.minecraft.client.resources.model.cuboid.CuboidModelElement\$Deserializer"
    private const val ELEMENT_SOURCE = "net/minecraft/client/resources/model/cuboid/CuboidModelElement.java"
    private const val ELEMENT_SHA256 = "613fbb2b65be4fb222c46af986c60d933487812f6b3b1cf24a007b8e1d8b8153"

    private const val CUBOID_MODEL_TARGET = "net.minecraft.client.resources.model.cuboid.CuboidModel\$Deserializer"
    private const val CUBOID_MODEL_SOURCE = "net/minecraft/client/resources/model/cuboid/CuboidModel.java"
    private const val CUBOID_MODEL_SHA256 = "c91bebbfc5f40473f713c37db8f8bb3735579837ad071d46385a0119b20b92e7"

    private const val QUAD_INSTANCE_TARGET = "com.mojang.blaze3d.vertex.QuadInstance"
    private const val QUAD_INSTANCE_SOURCE = "com/mojang/blaze3d/vertex/QuadInstance.java"
    private const val QUAD_INSTANCE_SHA256 = "004da2acf9aaacd99bbe0ffe88b836b2657dfdaee8c569dbb3537d232d6a4376"

    private const val ITEM_LAYER_KEY_TARGET = "net.minecraft.client.resources.model.cuboid.ItemModelGenerator\$ItemLayerKey"
    private const val ITEM_LAYER_KEY_SOURCE = "net/minecraft/client/resources/model/cuboid/ItemModelGenerator.java"
    private const val ITEM_LAYER_KEY_SHA256 = "3be41f878611cdf295ac52efff02ccb30dc441a2559e8ae5592e2fc160584c32"

    private const val FAMILY = "1.21.1 per-component smooth face light"
    private const val ITEM_LAYER_TRANSLUCENT_FAMILY = "1.21.1 item_layers explicit translucent render type"

    fun registerIfNeeded(project: Path, mixins: Neo2612GeneratedMixins, datagen: Neo2612Datagen) {
        if (Neo2612ModMetadata.modIdOrNull(project) == null && Neo2612ModMetadata.supportOwner(project) == null) return
        val roots = (listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")) +
            Neo2612CarriedOutputs.roots(project)).filter { it.isDirectory() }.distinct()
        fun tpl(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
        val needsMixins = hasNonExactModelLight(roots) || datagen.usesEmissivity || datagen.usesItemEmissive
        if (needsMixins) {
            datagen.faceLightMixins = true
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "LegacyCuboidFaceLightMixin", tpl("LegacyCuboidFaceLightMixin"), CUBOID_FACE_TARGET,
                CUBOID_FACE_SOURCE, CUBOID_FACE_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = FAMILY))
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "LegacyElementFaceLightMixin", tpl("LegacyElementFaceLightMixin"), ELEMENT_TARGET,
                ELEMENT_SOURCE, ELEMENT_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = FAMILY))
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "LegacyItemLayerFaceLightMixin", tpl("LegacyItemLayerFaceLightMixin"), CUBOID_MODEL_TARGET,
                CUBOID_MODEL_SOURCE, CUBOID_MODEL_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = FAMILY))
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "LegacyQuadLightMixin", tpl("LegacyQuadLightMixin"), QUAD_INSTANCE_TARGET,
                QUAD_INSTANCE_SOURCE, QUAD_INSTANCE_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = FAMILY))
        }
        val needsItemLayerTranslucent = hasForceTranslucentItemLayer(roots) || datagen.usesItemLayerRenderType
        if (needsItemLayerTranslucent) {
            datagen.itemLayerTranslucentMixin = true
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "LegacyItemLayerForceTranslucentMixin", tpl("LegacyItemLayerForceTranslucentMixin"), ITEM_LAYER_KEY_TARGET,
                ITEM_LAYER_KEY_SOURCE, ITEM_LAYER_KEY_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = ITEM_LAYER_TRANSLUCENT_FAMILY))
        }
    }

    fun isRegistered(project: Path, mixins: Neo2612GeneratedMixins?): Boolean =
        mixins != null && mixins.registered(project).any { it.name == "LegacyQuadLightMixin" }

    fun isItemLayerTranslucentRegistered(project: Path, mixins: Neo2612GeneratedMixins?): Boolean =
        mixins != null && mixins.registered(project).any { it.name == "LegacyItemLayerForceTranslucentMixin" }

    internal fun hasForceTranslucentItemLayer(roots: List<Path>): Boolean {
        for (root in roots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            val found = Files.list(assets).use { namespaces ->
                namespaces.filter { it.isDirectory() }.toList().any { namespace ->
                    val models = namespace.resolve("models")
                    models.isDirectory() && Files.walk(models).use { files ->
                        files.filter { it.isRegularFile() && it.extension == "json" }.anyMatch { file ->
                            val json = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return@anyMatch false
                            val loader = (json["loader"] as? JsonPrimitive)?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId)
                            if (loader == Neo2612BuiltinModelLoaders.ITEM_LAYERS) {
                                val renderTypes = json["render_types"] as? JsonObject
                                if (renderTypes?.keys?.any { Neo2612LegacyGeometryResources.modelId(it) == "minecraft:translucent" } == true) return@anyMatch true
                            }
                            (json["textures"] as? JsonObject)?.entries?.any { (key, value) ->
                                key.startsWith("layer") && ((value as? JsonObject)?.get("force_translucent") as? JsonPrimitive)?.booleanOrNull == true
                            } == true
                        }
                    }
                }
            }
            if (found) return true
        }
        return false
    }

    internal fun hasNonExactModelLight(roots: List<Path>): Boolean {
        for (root in roots) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            val found = Files.list(assets).use { namespaces ->
                namespaces.filter { it.isDirectory() }.toList().any { namespace ->
                    val models = namespace.resolve("models")
                    models.isDirectory() && Files.walk(models).use { files ->
                        files.filter { it.isRegularFile() && it.extension == "json" }.anyMatch { file ->
                            val json = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return@anyMatch false
                            val loader = (json["loader"] as? JsonPrimitive)?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId)
                            if (loader != null && !loader.startsWith("neoforge:")) return@anyMatch false
                            containsNonExactFaceLight(json)
                        }
                    }
                }
            }
            if (found) return true
        }
        return false
    }

    private fun light(data: JsonObject, element: Boolean): Boolean {
        if ("modporter_block_light" in data || "modporter_sky_light" in data) return true
        val block = (data["block_light"] as? JsonPrimitive)?.intOrNull ?: 0
        val sky = (data["sky_light"] as? JsonPrimitive)?.intOrNull ?: 0
        return block != sky || (element && block in 1..14)
    }

    private fun containsNonExactFaceLight(model: JsonObject): Boolean {
        val loader = (model["loader"] as? JsonPrimitive)?.contentOrNull?.let(Neo2612LegacyGeometryResources::modelId)
        if (loader == Neo2612BuiltinModelLoaders.ITEM_LAYERS) {
            val layers = ((model["neoforge_data"] as? JsonObject)?.get("layers") as? JsonObject).orEmpty()
            if (layers.values.any { (it as? JsonObject)?.let { data -> light(data, element = false) } == true }) return true
        }
        (model["textures"] as? JsonObject)?.values?.forEach { tex ->
            val data = (tex as? JsonObject)?.get("neoforge_data") as? JsonObject ?: return@forEach
            if (light(data, element = false)) return true
        }
        (model["elements"] as? JsonArray)?.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            (obj["neoforge_data"] as? JsonObject)?.let { if (light(it, element = true)) return true }
            (obj["faces"] as? JsonObject)?.values?.forEach { face ->
                ((face as? JsonObject)?.get("neoforge_data") as? JsonObject)?.let { if (light(it, element = true)) return true }
            }
        }
        for (key in listOf("children", "perspectives")) {
            val inline = model[key] as? JsonObject ?: continue
            if (inline.values.any { (it as? JsonObject)?.let(::containsNonExactFaceLight) == true }) return true
        }
        val base = model["base"] as? JsonObject
        return base != null && containsNonExactFaceLight(base)
    }
}

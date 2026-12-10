package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Path
import kotlin.io.path.*

/** Newly generated item definitions keep 1.21.1's registry-rooted discovery, including dynamic registrations. */
internal class Neo2612ItemModelRoots(private val project: Path) {
    private val owner = Neo2612ModMetadata.modIdOrNull(project)
    private var used = false
    private val path = Regex("src/(?:main|generated|carried)/resources/assets/([^/]+)/items/(.+)\\.json")
    fun definition(file: Path, text: String): String {
        val mod = owner ?: return text
        if (file.exists()) return text // Preserve explicitly authored native item definitions.
        val relative = project.relativize(file).toString().replace('\\', '/')
        val match = path.matchEntire(relative) ?: return text
        val value = Json.parseToJsonElement(text).jsonObject
        val model = value["model"] ?: return text
        used = true
        val type = "$mod:modporter_legacy_registered_item"
        if ((model as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull == type) return text
        val root = buildJsonObject { put("type", type); put("item", "${match.groupValues[1]}:${match.groupValues[2]}"); put("model", model) }
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(value + ("model" to root))) + "\n"
    }
    fun generated(): Map<Path, String> {
        val mod = owner ?: return emptyMap()
        // Library datagen providers use the consuming mod's namespace, including projects with no committed models.
        val datagen = Neo2612SourceSets.conventionalJavaRoots(project).take(1).flatMap { Neo2612SourceSets.javaFiles(it) }
            .any { it.readText().contains("LegacyItemModelProvider") }
        if (!used && !datagen) return emptyMap()
        return supportSources(Neo2612GeneratedMixins.Owner("main", mod))
    }

    fun supportSources(owner: Neo2612GeneratedMixins.Owner): Map<Path, String> {
        val pkg = "com.modporter.generated.${owner.modId}.v2612.models"
        return listOf("LegacyRegisteredItemModel", "LegacyPredicateItemModel").associate { name ->
            val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@MODID@", owner.modId)
            project.resolve("src/${owner.sourceSet}/java/${pkg.replace('.', '/')}/$name.java") to text
        }
    }
}

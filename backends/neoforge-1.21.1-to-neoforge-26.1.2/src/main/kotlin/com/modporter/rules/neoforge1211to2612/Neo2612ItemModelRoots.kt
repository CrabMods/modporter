package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Newly generated item definitions keep 1.21.1's registry-rooted discovery, including dynamic registrations. */
internal class Neo2612ItemModelRoots(
    private val project: Path,
    private val resourceRoots: List<Path> = defaultRoots(project),
) {
    private val owner = Neo2612ModMetadata.modIdOrNull(project)
    private var used = false
    private val path = Regex("src/(?:main|generated|carried)/resources/assets/([^/]+)/items/(.+)\\.json")
    private val standaloneModels: Set<String> by lazy { discoverStandaloneModels(resourceRoots) }

    fun isStandaloneModel(itemId: String): Boolean = itemId in standaloneModels

    fun definition(file: Path, text: String): String {
        val mod = owner ?: return text
        if (file.exists()) return text // Preserve explicitly authored native item definitions.
        val relative = project.relativize(file).toString().replace('\\', '/')
        val match = path.matchEntire(relative) ?: return text
        val itemId = "${match.groupValues[1]}:${match.groupValues[2]}"
        if (itemId in standaloneModels) return text
        val value = Json.parseToJsonElement(text).jsonObject
        val model = value["model"] ?: return text
        used = true
        val type = "$mod:modporter_legacy_registered_item"
        if ((model as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull == type) return text
        val root = buildJsonObject { put("type", type); put("item", itemId); put("model", model) }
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

    companion object {
        private val BOOK_JSON = Regex("(?:data|assets)/[^/]+/patchouli_books/.+/book\\.json")

        private fun defaultRoots(project: Path): List<Path> = (
            listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")) +
                Neo2612CarriedOutputs.roots(project)
            ).distinct()

        /** Models referenced by data/assets Patchouli books are looked up directly via ModelManager without owning a registered Item. */
        private fun discoverStandaloneModels(roots: List<Path>): Set<String> = buildSet {
            for (root in roots) {
                for (dir in listOf("data", "assets")) {
                    val base = root.resolve(dir)
                    if (!base.isDirectory()) continue
                    Files.walk(base).use { files ->
                        files.filter { it.isRegularFile() }.forEach { file ->
                            val rel = root.relativize(file).toString().replace('\\', '/')
                            if (!BOOK_JSON.matches(rel)) return@forEach
                            val obj = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return@forEach
                            val raw = obj["model"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            if (raw.isNotEmpty()) add(if (':' in raw) raw else "minecraft:$raw")
                        }
                    }
                }
            }
        }
    }
}

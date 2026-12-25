package com.modporter.rules.forge1182to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Downgrades Forge 1.18.2 pack.mcmeta (resource pack format 8 -> 6, data pack format 9 -> 6)
 * and explicitly refuses 1.17/1.18-only vanilla resource IDs or negative-height worldgen JSON.
 */
internal class Forge1182ToForge1165ResourcePass(
    private val sdkContext: Forge1182BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.16.5 Resource & Data JSON backport"
    override val order = 20
    override val registeredRuleIds = setOf(
        RULE_PACK_MCMETA,
        RULE_UNSUPPORTED_117_118_RESOURCE,
    )

    companion object {
        const val RULE_PACK_MCMETA = "forge1182-1165.resource.pack-mcmeta"
        const val RULE_UNSUPPORTED_117_118_RESOURCE = "forge1182-1165.refusal.unsupported-117-118-resource"
        private val prettyJson = Json { prettyPrint = true }
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        for (root in Forge1182BackportJavaLayout.resourceRoots(project)) {
            val mcmeta = root.resolve("pack.mcmeta")
            if (Files.isRegularFile(mcmeta)) {
                val before = Files.readString(mcmeta, UTF_8)
                val (after, refusal) = rewritePackMcmeta(before)
                if (refusal != null) {
                    errors += "${project.relativize(mcmeta)}: $refusal"
                } else if (after != before) {
                    changes += Change(
                        project.relativize(mcmeta),
                        1,
                        "Backport pack.mcmeta pack_format to 6 (data/res 1.16.5)",
                        "pack_format 8 / data 9",
                        "pack_format 6",
                        Confidence.HIGH,
                        RULE_PACK_MCMETA,
                    )
                    if (apply) Files.writeString(mcmeta, after, UTF_8)
                }
            }

            // Scan data/ and assets/ JSON files for 1.17/1.18-only vanilla IDs and negative min_y worldgen
            for (sub in listOf("data", "assets")) {
                val subDir = root.resolve(sub)
                if (!Files.isDirectory(subDir)) continue
                Files.walk(subDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                        .sorted()
                        .forEach { jsonFile ->
                            val rel = project.relativize(jsonFile).toString().replace('\\', '/')
                            val text = String(Files.readAllBytes(jsonFile), UTF_8)
                            for (resId in Forge1182ToForge1165Mappings.UNSUPPORTED_117_118_RESOURCE_IDS) {
                                if (Regex(""""${Regex.escape(resId)}"""").containsMatchIn(text)) {
                                    errors += "$rel: [NON_LOSSLESS_FEATURE] references 1.17/1.18-only vanilla ID '$resId' (no 1.16.5 equivalent)"
                                }
                            }
                            if ("/worldgen/" in "/$rel") {
                                val minYMatch = Regex(""""min_y"\s*:\s*(-\d+)""").find(text)
                                if (minYMatch != null) {
                                    errors += "$rel: [NON_LOSSLESS_FEATURE] uses negative world height min_y=${minYMatch.groupValues[1]} (1.16.5 requires y >= 0)"
                                }
                            }
                            if ("/worldgen/placed_feature/" in "/$rel") {
                                errors += "$rel: [NON_LOSSLESS_FEATURE] 1.18 placed_feature worldgen schema cannot be losslessly backported to 1.16.5"
                            }
                        }
                }
            }
        }

        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    internal fun rewritePackMcmeta(source: String): Pair<String, String?> {
        val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull()
            ?: return source to "Invalid JSON in pack.mcmeta"
        val packObj = parsed["pack"] as? JsonObject
            ?: return source to "Missing 'pack' object in pack.mcmeta"

        val fmt = (packObj["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        if (fmt != null && fmt > 9) {
            return source to "Unsupported future pack_format=$fmt (expected <= 9 for 1.18.2 -> 1.16.5)"
        }
        val dataFmt = (packObj["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        if (dataFmt != null && dataFmt > 9) {
            return source to "Unsupported future forge:data_pack_format=$dataFmt (expected <= 9 for 1.18.2 -> 1.16.5)"
        }

        val updatedPack = LinkedHashMap<String, JsonElement>(packObj)
        var changed = false
        if (fmt != 6 && fmt != null) {
            updatedPack["pack_format"] = JsonPrimitive(6)
            changed = true
        }
        if ("forge:data_pack_format" in updatedPack) {
            updatedPack.remove("forge:data_pack_format")
            changed = true
        }
        if ("forge:resource_pack_format" in updatedPack) {
            val resFmt = (updatedPack["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (resFmt != null && resFmt > 8) {
                return source to "Unsupported future forge:resource_pack_format=$resFmt (expected <= 8 for 1.18.2 -> 1.16.5)"
            }
            updatedPack.remove("forge:resource_pack_format")
            changed = true
        }
        if (!changed) return source to null
        val updatedRoot = LinkedHashMap<String, JsonElement>(parsed)
        updatedRoot["pack"] = JsonObject(updatedPack)
        return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedRoot)) + "\n" to null
    }
}

package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Migrates pack.mcmeta formats from NeoForge 26.1.2 (resource 84.0, data 101.1)
 * to NeoForge 26.2 (resource 88.0, data 107.1), leaving unrelated packs untouched.
 */
class Neo262ResourcesPass(private val context: MigrationContext) : ProjectScopedPass {
    override val name = "NeoForge 26.2 resources"
    override val order = 3
    override val registeredRuleIds = setOf(RULE_PACK_MCMETA, RULE_PACK_MCMETA_REFUSED)

    private val prettyJson = Json { prettyPrint = true }

    init {
        require(context.source.platform == Neo262Rules.SOURCE_PLATFORM && context.target.platform == Neo262Rules.TARGET_PLATFORM)
    }

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, write = false)
    override fun apply(projectDir: Path) = process(projectDir, write = true)

    private fun process(project: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val edits = linkedMapOf<Path, String>()

        val modRoot = GradleModLayout.modModule(project)
        val roots = listOf(
            modRoot.resolve("src/main/resources"),
            modRoot.resolve("src/generated/resources"),
            project.resolve("src/main/resources"),
            project.resolve("src/generated/resources"),
        ).distinct().filter { it.isDirectory() }

        for (resRoot in roots) {
            val packMcmeta = resRoot.resolve("pack.mcmeta")
            if (!packMcmeta.isRegularFile()) continue
            val before = packMcmeta.readText()
            val cleaned = before.removePrefix("\uFEFF")
            val parsed = try {
                Json.parseToJsonElement(cleaned).jsonObject
            } catch (e: Exception) {
                refusals += RuleRefusal(RULE_PACK_MCMETA_REFUSED, packMcmeta, 1, "Unparseable pack.mcmeta: ${e.message}")
                continue
            }
            val packObj = parsed["pack"]?.jsonObject ?: continue
            val updatedPack = migratePackSection(packObj, packMcmeta, refusals) ?: continue
            if (updatedPack != packObj) {
                val updatedDoc = JsonObject(parsed + ("pack" to updatedPack))
                val after = prettyJson.encodeToString(JsonObject.serializer(), updatedDoc) + "\n"
                edits[packMcmeta] = after
                changes += Change(
                    packMcmeta,
                    1,
                    "Update pack.mcmeta format bounds for Minecraft 26.2",
                    before,
                    after,
                    Confidence.HIGH,
                    RULE_PACK_MCMETA,
                )
            }
        }

        if (write && refusals.isEmpty()) {
            for ((file, content) in edits) {
                file.parent?.let { Files.createDirectories(it) }
                file.writeText(content)
            }
        }
        return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    private fun migratePackSection(
        pack: JsonObject,
        file: Path,
        refusals: MutableList<RuleRefusal>,
    ): JsonObject? {
        val entries = linkedMapOf<String, JsonElement>()
        var changed = false
        for ((key, value) in pack) {
            when (key) {
                "pack_format", "min_format", "max_format" -> {
                    val mapped = mapFormatElement(value)
                    if (mapped == null) {
                        refusals += RuleRefusal(
                            RULE_PACK_MCMETA_REFUSED,
                            file,
                            1,
                            "Unsupported pack.$key value for 26.1.2 -> 26.2 migration: $value",
                        )
                        return null
                    }
                    if (mapped != value) changed = true
                    entries[key] = mapped
                }
                else -> entries[key] = value
            }
        }
        return if (changed) JsonObject(entries) else pack
    }

    private fun mapFormatElement(el: JsonElement): JsonElement? {
        return when (el) {
            is JsonPrimitive -> {
                if (el.isString) return null
                val num = el.intOrNull ?: return null
                when (num) {
                    Neo262Rules.SOURCE_RESOURCE_FORMAT_MAJOR -> JsonPrimitive(Neo262Rules.TARGET_RESOURCE_FORMAT_MAJOR)
                    Neo262Rules.SOURCE_DATA_FORMAT_MAJOR -> JsonPrimitive(Neo262Rules.TARGET_DATA_FORMAT_MAJOR)
                    else -> el
                }
            }
            is JsonArray -> {
                if (el.size != 2) return null
                val major = (el[0] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
                val minor = (el[1] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
                when {
                    major == Neo262Rules.SOURCE_RESOURCE_FORMAT_MAJOR && minor == Neo262Rules.SOURCE_RESOURCE_FORMAT_MINOR ->
                        buildJsonArray {
                            add(Neo262Rules.TARGET_RESOURCE_FORMAT_MAJOR)
                            add(Neo262Rules.TARGET_RESOURCE_FORMAT_MINOR)
                        }
                    major == Neo262Rules.SOURCE_DATA_FORMAT_MAJOR && minor == Neo262Rules.SOURCE_DATA_FORMAT_MINOR ->
                        buildJsonArray {
                            add(Neo262Rules.TARGET_DATA_FORMAT_MAJOR)
                            add(Neo262Rules.TARGET_DATA_FORMAT_MINOR)
                        }
                    else -> el
                }
            }
            else -> null
        }
    }

    companion object {
        const val RULE_PACK_MCMETA = "neo262-pack-mcmeta"
        const val RULE_PACK_MCMETA_REFUSED = "neo262-pack-mcmeta-unsupported"
    }
}

package com.modporter.rules.neoforge262to2612

import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Backports pack.mcmeta formats from NeoForge 26.2 (resource 88.0, data 107.1)
 * to NeoForge 26.1.2 (resource 84.0, data 101.1) and reverses moved class names / JVM
 * descriptors in Access Transformer configs (*accesstransformer.cfg).
 * Note: NeoForge 26.1.2 already loads loot_modifiers JSON files natively without
 * a legacy global_loot_modifiers.json manifest.
 */
class Neo262To2612ResourcesPass internal constructor(
    private val context: MigrationContext,
    private val staging: Neo262To2612StagingCoordinator? = null,
) : ProjectScopedPass {
    constructor(context: MigrationContext) : this(context, null)
    override val name = "NeoForge 26.2 -> 26.1.2 resources"
    override val order = 3
    override val registeredRuleIds = setOf(
        RULE_PACK_MCMETA,
        RULE_PACK_MCMETA_REFUSED,
        RULE_ACCESS_TRANSFORMER,
    )

    private val prettyJson = Json { prettyPrint = true }
    private val catalog by lazy { Neo262To2612ApiPass.loadCatalog() }
    private val typeRenamesDot: Map<String, String> by lazy {
        catalog.types.associate { it.from to it.to }
    }
    private val typeRenamesInternal: Map<String, String> by lazy {
        catalog.types.associate { it.from.replace('.', '/') to it.to.replace('.', '/') }
    }

    init {
        require(context.source.platform == Neo262To2612Rules.SOURCE_PLATFORM && context.target.platform == Neo262To2612Rules.TARGET_PLATFORM)
    }

    override fun finishProject(projectDir: Path) {
        staging?.flushIfReady()
    }
    override fun analyze(projectDir: Path) = process(projectDir, write = false)
    override fun apply(projectDir: Path) = process(projectDir, write = true)

    private fun process(project: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val edits = linkedMapOf<Path, String>()

        val modRoot = GradleModLayout.modModule(project)
        val roots = buildList {
            add(modRoot.resolve("src/main/resources"))
            add(modRoot.resolve("src/generated/resources"))
            if (!modRoot.resolve("src/main/resources").isDirectory() && modRoot.resolve("resources").isDirectory()) {
                add(modRoot.resolve("resources"))
            }
            add(project.resolve("src/main/resources"))
            add(project.resolve("src/generated/resources"))
            if (!project.resolve("src/main/resources").isDirectory() && project.resolve("resources").isDirectory()) {
                add(project.resolve("resources"))
            }
        }.distinct().filter { it.isDirectory() }

        for (resRoot in roots) {
            migrateAccessTransformers(resRoot, edits, changes)
            val packMcmeta = resRoot.resolve("pack.mcmeta")
            if (!packMcmeta.isRegularFile()) continue
            val before = packMcmeta.readText()
            val cleaned = before.removePrefix("\uFEFF")
            val parsed = try {
                Json.parseToJsonElement(cleaned).jsonObject
            } catch (e: Exception) {
                refusals += RuleRefusal(RULE_PACK_MCMETA_REFUSED, packMcmeta, 1, "[NON_LOSSLESS_FEATURE] Unparseable pack.mcmeta: ${e.message}")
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
                    "Backport pack.mcmeta format bounds for Minecraft 26.1.2",
                    before,
                    after,
                    Confidence.HIGH,
                    RULE_PACK_MCMETA,
                )
            }
        }

        val hasBlocking = refusals.isNotEmpty()
        if (staging != null) {
            staging.recordPass(name, write, if (hasBlocking) emptyMap() else edits, hasBlocking)
        } else if (write && !hasBlocking) {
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
                            "[NON_LOSSLESS_FEATURE] Unsupported pack.$key value for 26.2 -> 26.1.2 backport: $value",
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
                    Neo262To2612Rules.SOURCE_RESOURCE_FORMAT_MAJOR -> JsonPrimitive(Neo262To2612Rules.TARGET_RESOURCE_FORMAT_MAJOR)
                    Neo262To2612Rules.SOURCE_DATA_FORMAT_MAJOR -> JsonPrimitive(Neo262To2612Rules.TARGET_DATA_FORMAT_MAJOR)
                    else -> el
                }
            }
            is JsonArray -> {
                if (el.size != 2) return null
                val major = (el[0] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
                val minor = (el[1] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return null
                when {
                    major == Neo262To2612Rules.SOURCE_RESOURCE_FORMAT_MAJOR && minor == Neo262To2612Rules.SOURCE_RESOURCE_FORMAT_MINOR ->
                        buildJsonArray {
                            add(Neo262To2612Rules.TARGET_RESOURCE_FORMAT_MAJOR)
                            add(Neo262To2612Rules.TARGET_RESOURCE_FORMAT_MINOR)
                        }
                    major == Neo262To2612Rules.SOURCE_DATA_FORMAT_MAJOR && minor == Neo262To2612Rules.SOURCE_DATA_FORMAT_MINOR ->
                        buildJsonArray {
                            add(Neo262To2612Rules.TARGET_DATA_FORMAT_MAJOR)
                            add(Neo262To2612Rules.TARGET_DATA_FORMAT_MINOR)
                        }
                    else -> el
                }
            }
            else -> null
        }
    }

    private fun migrateAccessTransformers(
        resRoot: Path,
        edits: MutableMap<Path, String>,
        changes: MutableList<Change>,
    ) {
        val candidates = buildList {
            val metaInf = resRoot.resolve("META-INF")
            if (metaInf.isDirectory()) {
                Files.list(metaInf).use { s ->
                    s.filter { it.isRegularFile() && it.name.endsWith("accesstransformer.cfg") }.sorted().forEach { add(it) }
                }
            }
            Files.list(resRoot).use { s ->
                s.filter { it.isRegularFile() && it.name.endsWith("accesstransformer.cfg") }.sorted().forEach { add(it) }
            }
        }.distinct()

        for (atFile in candidates) {
            val before = atFile.readText()
            val after = migrateAccessTransformerText(before)
            if (after != before) {
                edits[atFile] = after
                changes += Change(
                    atFile,
                    1,
                    "Backport moved class names and JVM descriptors in access transformer config to 26.1.2",
                    before,
                    after,
                    Confidence.HIGH,
                    RULE_ACCESS_TRANSFORMER,
                )
            }
        }
    }

    internal fun migrateAccessTransformerText(text: String): String {
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        val updated = lines.map { line ->
            val hashIdx = line.indexOf('#')
            val code = if (hashIdx >= 0) line.substring(0, hashIdx) else line
            val comment = if (hashIdx >= 0) line.substring(hashIdx) else ""
            val m = AT_LINE.matchEntire(code) ?: return@map line
            val lead = m.groupValues[1]
            val modifier = m.groupValues[2]
            val sep1 = m.groupValues[3]
            val owner = m.groupValues[4]
            val rest = m.groupValues[5]
            val newOwner = typeRenamesDot[owner] ?: owner
            val newRest = JVM_CLASS_DESC.replace(rest) { dm ->
                val internal = dm.groupValues[1]
                val mapped = typeRenamesInternal[internal]
                if (mapped != null) "L$mapped;" else dm.value
            }
            if (newOwner == owner && newRest == rest) line else "$lead$modifier$sep1$newOwner$newRest$comment"
        }
        return updated.joinToString(eol) + if (trailing) eol else ""
    }

    companion object {
        const val RULE_PACK_MCMETA = "neoforge-26.2-to-neoforge-26.1.2.resources.pack-mcmeta"
        const val RULE_PACK_MCMETA_REFUSED = "neoforge-26.2-to-neoforge-26.1.2.refuse.pack-mcmeta-unsupported"
        const val RULE_ACCESS_TRANSFORMER = "neoforge-26.2-to-neoforge-26.1.2.resources.access-transformer-type-rename"

        private val AT_LINE = Regex("""^(\s*)([a-zA-Z0-9+-]+)(\s+)([A-Za-z0-9_.$]+)(.*)$""")
        private val JVM_CLASS_DESC = Regex("""L([A-Za-z0-9_$/]+);""")
    }
}

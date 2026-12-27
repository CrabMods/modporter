package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Migrates pack.mcmeta formats from NeoForge 26.1.2 (resource 84.0, data 101.1)
 * to NeoForge 26.2 (resource 88.0, data 107.1) and updates moved class names / JVM
 * descriptors in Access Transformer configs (*.cfg), leaving unrelated files untouched.
 */
class Neo262ResourcesPass(private val context: MigrationContext) : ProjectScopedPass {
    override val name = "NeoForge 26.2 resources"
    override val order = 3
    override val registeredRuleIds = setOf(
        RULE_PACK_MCMETA,
        RULE_PACK_MCMETA_REFUSED,
        RULE_ACCESS_TRANSFORMER,
        RULE_REMOVE_LEGACY_GLM_MANIFEST,
        RULE_REFUSE_LEGACY_GLM_MANIFEST,
        RULE_REFUSE_ENTITY_PREDICATE_TYPE_SPECIFIC_JSON,
    )

    private val prettyJson = Json { prettyPrint = true }
    private val catalog by lazy { Neo262ApiPass.loadCatalog() }
    private val typeRenamesDot: Map<String, String> by lazy {
        catalog.types.associate { it.from to it.to }
    }
    private val typeRenamesInternal: Map<String, String> by lazy {
        catalog.types.associate { it.from.replace('.', '/') to it.to.replace('.', '/') }
    }

    init {
        require(context.source.platform == Neo262Rules.SOURCE_PLATFORM && context.target.platform == Neo262Rules.TARGET_PLATFORM)
    }

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = Neo262Project(projectDir).single(false, ::plan)
    override fun apply(projectDir: Path) = Neo262Project(projectDir).single(true, ::plan)

    internal fun plan(project: Path, view: Neo262Project): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val edits = linkedMapOf<Path, String>()
        val deletions = linkedSetOf<Path>()

        val modRoot = GradleModLayout.modModule(project)
        val roots = listOf(
            modRoot.resolve("src/main/resources"),
            modRoot.resolve("src/generated/resources"),
            project.resolve("src/main/resources"),
            project.resolve("src/generated/resources"),
        ).distinct().filter { it.isDirectory() }

        for (resRoot in roots) {
            migrateAccessTransformers(resRoot, view, edits, changes)
            migrateGlobalLootModifiers(resRoot, view, roots, deletions, changes, refusals)
            auditEntityPredicateJson(resRoot, view, refusals)
            val packMcmeta = resRoot.resolve("pack.mcmeta")
            if (!packMcmeta.isRegularFile()) continue
            val before = view.read(packMcmeta)
            val cleaned = before.removePrefix("\uFEFF")
            val parsed = try {
                Json.parseToJsonElement(cleaned).jsonObject
            } catch (e: Exception) {
                refusals += RuleRefusal(RULE_PACK_MCMETA_REFUSED, packMcmeta, jsonLine(cleaned, e), "Unparseable pack.mcmeta.")
                continue
            }
            val packObj = parsed["pack"] ?: continue
            if (packObj !is JsonObject) {
                refusals += RuleRefusal(RULE_PACK_MCMETA_REFUSED, packMcmeta, 1, "Expected a pack object.")
                continue
            }
            val updatedPack = migratePackSection(packObj, packMcmeta, refusals) ?: continue
            if (updatedPack != packObj) {
                val updatedDoc = JsonObject(parsed + ("pack" to updatedPack))
                val after = prettyJson.encodeToString(JsonObject.serializer(), updatedDoc) + "\n"
                edits[packMcmeta] = after
                changes += Change(
                    packMcmeta,
                    1,
                    "Update pack.mcmeta format bounds for Minecraft 26.2",
                    "Source pack format bounds",
                    "26.2 pack format bounds",
                    Confidence.HIGH,
                    RULE_PACK_MCMETA,
                )
            }
        }

        view.stage(edits, deletions)
        return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    private fun migrateGlobalLootModifiers(
        resRoot: Path,
        view: Neo262Project,
        allRoots: List<Path>,
        deletions: MutableSet<Path>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val glmFile = resRoot.resolve("data/neoforge/loot_modifiers/global_loot_modifiers.json")
        if (!glmFile.isRegularFile()) return
        val before = view.read(glmFile)
        val parsed = try {
            Json.parseToJsonElement(before.removePrefix("\uFEFF")).jsonObject
        } catch (e: Exception) {
            refusals += RuleRefusal(
                RULE_REFUSE_LEGACY_GLM_MANIFEST,
                glmFile,
                jsonLine(before, e),
                "[NON_LOSSLESS_FEATURE] Unparseable legacy global_loot_modifiers.json.",
            )
            return
        }
        val extraKeys = parsed.keys - setOf("entries", "replace")
        if (extraKeys.isNotEmpty()) {
            refusals += RuleRefusal(
                RULE_REFUSE_LEGACY_GLM_MANIFEST,
                glmFile,
                1,
                "[NON_LOSSLESS_FEATURE] Legacy global_loot_modifiers.json contains unexpected keys.",
            )
            return
        }
        val replaceEl = parsed["replace"]
        if (replaceEl != null) {
            val replaceBool = (replaceEl as? JsonPrimitive)?.booleanOrNull
            if (replaceBool == null || replaceBool) {
                refusals += RuleRefusal(
                    RULE_REFUSE_LEGACY_GLM_MANIFEST,
                    glmFile,
                    1,
                    "[NON_LOSSLESS_FEATURE] Legacy global_loot_modifiers.json requires replace to be false.",
                )
                return
            }
        }
        val entriesArr = parsed["entries"] as? JsonArray
        if (entriesArr == null) {
            refusals += RuleRefusal(
                RULE_REFUSE_LEGACY_GLM_MANIFEST,
                glmFile,
                1,
                "[NON_LOSSLESS_FEATURE] Legacy global_loot_modifiers.json is missing an 'entries' array.",
            )
            return
        }
        for (el in entriesArr) {
            val id = (el as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (id == null || !id.contains(':')) {
                refusals += RuleRefusal(
                    RULE_REFUSE_LEGACY_GLM_MANIFEST,
                    glmFile,
                    1,
                    "[NON_LOSSLESS_FEATURE] Invalid GLM entry in global_loot_modifiers.json.",
                )
                return
            }
            val ns = id.substringBefore(':')
            val path = id.substringAfter(':')
            val relTarget = "data/$ns/loot_modifiers/$path.json"
            if (allRoots.none { it.resolve(relTarget).isRegularFile() }) {
                refusals += RuleRefusal(
                    RULE_REFUSE_LEGACY_GLM_MANIFEST,
                    glmFile,
                    1,
                    "[NON_LOSSLESS_FEATURE] Legacy global_loot_modifiers.json references a missing project resource.",
                )
                return
            }
        }
        deletions.add(glmFile)
        changes += Change(
            glmFile,
            1,
            "Remove obsolete NeoForge 26.1.2 global_loot_modifiers.json manifest (NeoForge 26.2 LootModifierManager auto-loads data/*/loot_modifiers/*.json directly)",
            "Legacy manifest",
            "",
            Confidence.HIGH,
            RULE_REMOVE_LEGACY_GLM_MANIFEST,
        )
    }

    // kotlinx.serialization includes raw input in its exception. Extract only the numeric position.
    private fun jsonLine(text: String, error: Exception): Int {
        val offset = error.message?.substringBefore('\n')?.let { JSON_OFFSET.find(it) }
            ?.groupValues?.get(1)?.toIntOrNull() ?: text.length
        return text.take(offset.coerceIn(0, text.length)).count { it == '\n' } + 1
    }

    private fun auditEntityPredicateJson(
        resRoot: Path,
        view: Neo262Project,
        refusals: MutableList<RuleRefusal>,
    ) {
        val dataDir = resRoot.resolve("data")
        if (!dataDir.isDirectory()) return
        val namespaces = Files.list(dataDir).use { s -> s.filter { it.isDirectory() }.sorted().toList() }
        for (nsDir in namespaces) {
            for (sub in listOf("advancement", "loot_table", "predicate")) {
                val targetDir = nsDir.resolve(sub)
                if (!targetDir.isDirectory()) continue
                val files = Files.walk(targetDir).use { s ->
                    s.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList()
                }
                for (jf in files) {
                    val text = view.read(jf).removePrefix("\uFEFF")
                    if (!text.contains("\"type_specific\"")) continue
                    val parsed = try {
                        Json.parseToJsonElement(text)
                    } catch (e: kotlinx.serialization.SerializationException) {
                        refusals += RuleRefusal(
                            RULE_REFUSE_ENTITY_PREDICATE_TYPE_SPECIFIC_JSON, jf, jsonLine(text, e),
                            "Malformed predicate JSON containing 'type_specific'.",
                        )
                        continue
                    }
                    if (containsJsonKey(parsed, "type_specific")) {
                        refusals += RuleRefusal(
                            RULE_REFUSE_ENTITY_PREDICATE_TYPE_SPECIFIC_JSON,
                            jf,
                            text.substringBefore("\"type_specific\"").count { it == '\n' } + 1,
                            "[NON_LOSSLESS_FEATURE] EntityPredicate JSON uses legacy 'type_specific' object removed in 26.2 (26.2 flattens entity sub-predicates directly into the EntityPredicate map).",
                        )
                    }
                }
            }
        }
    }

    private fun containsJsonKey(el: JsonElement, key: String): Boolean = when (el) {
        is JsonObject -> key in el || el.values.any { containsJsonKey(it, key) }
        is JsonArray -> el.any { containsJsonKey(it, key) }
        else -> false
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
                            "Unsupported pack.$key value for 26.1.2 -> 26.2 migration.",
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

    private fun migrateAccessTransformers(
        resRoot: Path,
        view: Neo262Project,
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
            val before = view.read(atFile)
            val after = migrateAccessTransformerText(before)
            if (after != before) {
                edits[atFile] = after
                changes += Change(
                    atFile,
                    1,
                    "Update moved class names and JVM descriptors in access transformer config",
                    "26.1.2 access transformer types",
                    "26.2 access transformer types",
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
        private val JSON_OFFSET = Regex("""\boffset (\d+)""")
        const val RULE_PACK_MCMETA = "neo262-pack-mcmeta"
        const val RULE_PACK_MCMETA_REFUSED = "neo262-pack-mcmeta-unsupported"
        const val RULE_ACCESS_TRANSFORMER = "neoforge-26.1.2-to-neoforge-26.2.resources.access-transformer-type-rename"
        const val RULE_REMOVE_LEGACY_GLM_MANIFEST = "neoforge-26.1.2-to-neoforge-26.2.resources.remove-legacy-glm-manifest"
        const val RULE_REFUSE_LEGACY_GLM_MANIFEST = "neoforge-26.1.2-to-neoforge-26.2.refuse.legacy-glm-manifest"
        const val RULE_REFUSE_ENTITY_PREDICATE_TYPE_SPECIFIC_JSON = "neoforge-26.1.2-to-neoforge-26.2.refuse.entity-predicate-type-specific-json"

        private val AT_LINE = Regex("""^(\s*)([a-zA-Z0-9+-]+)(\s+)([A-Za-z0-9_.$]+)(.*)$""")
        private val JVM_CLASS_DESC = Regex("""L([A-Za-z0-9_$/]+);""")
    }
}

package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/** Edit only the single unqualified top-level Loom closure. Reparse even a no-op. */
internal fun bindLoomWidener(source: String, name: String): String {
    require(Regex("""[a-z0-9_-]+\.accesswidener""").matches(name))
    val path = "src/main/resources/$name"
    val dialect = GradleDslDialect.GROOVY
    fun parse(text: String) = GradleDslParser.parse(text, dialect).requireBalanced()
    fun inspect(text: String): Pair<Int?, Boolean> {
        val doc = parse(text)
        val blocks = doc.allBlocks.filter { it.name == "loom" }
        val block = blocks.singleOrNull()
        require(blocks.isEmpty() || (block != null && block in doc.topLevelBlocks &&
            block.qualifiedHeader == "loom" && block.closureParameters.isEmpty()))
        val tokens = doc.tokens.filterNot { it.isTrivia }
        require(tokens.count { it.text == "loom" } == blocks.size)
        val uses = tokens.filter { it.text == "accessWidenerPath" }
        if (uses.isEmpty()) return block?.bodyStartOffset to false
        val assignment = doc.assignments(listOf("loom"), "accessWidenerPath").singleOrNull()
        require(block != null && assignment != null && uses.size == 1 && assignment in block.statements)
        val rhs = requireNotNull(assignment.assignmentValueSpan)
        val value = tokens.filter { it.startOffset >= rhs.startOffset && it.endOffset <= rhs.endOffset }
        require(value.size == 4 && value[0].text == "file" && value[1].text == "(" &&
            value[2].unquotedLiteralOrNull(dialect) == path && value[3].text == ")")
        return block.bodyStartOffset to true
    }
    val (offset, bound) = inspect(source)
    if (bound) return source
    val nl = if ("\r\n" in source) "\r\n" else "\n"
    val line = "    accessWidenerPath = file(\"$path\")"
    val at = offset ?: source.length
    val insert = if (offset == null) "${nl}loom {$nl$line$nl}$nl" else "$nl$line$nl"
    val updated = GradleDslParser.applyEdits(source, listOf(GradleDslTextEdit(at, at, insert)))
    require(inspect(updated).second)
    return updated
}

/**
 * Migrates NeoForge 1.21.1 metadata and resources to Fabric 1.21.1:
 * - `META-INF/neoforge.mods.toml` -> `fabric.mod.json`
 * - Lossless `META-INF/accesstransformer.cfg` -> `<modid>.accesswidener` (explicit refusal on wildcards,
 *   non-lossless visibility modifiers, or unresolvable Mojang members!)
 * - `*.mixins.json` `compatibilityLevel` -> `JAVA_21`
 * - Post-migration check refusing leftover `net.neoforged.*` / `cpw.mods.*` imports
 */
internal class NeoForgeToFabricResourcePass(
    private val sdk: NeoForgeToFabricSdkContext,
) : ProjectScopedPass {
    override val abortOnErrors = false
    override fun finishProject(projectDir: Path) = sdk.clearStaged(projectDir)

    override val name = "NeoForge 1.21.1 -> Fabric 1.21.1 Resources & Validation"
    override val order = 40

    override val registeredRuleIds = setOf(
        "neo2fabric.res.fabric-mod-json",
        "neo2fabric.res.access-widener",
        "neo2fabric.res.biome-modifier",
        "neo2fabric.res.refuse-biome-modifier",
        "neo2fabric.res.resource-conditions",
        "neo2fabric.res.language-pack-format",
        "neo2fabric.res.refuse-language-pack",
        "neo2fabric.res.refuse-resource-conditions",
        "neo2fabric.res.mixin-compat",
        "neo2fabric.res.refuse-access-transformer",
        "neo2fabric.res.refuse-missing-metadata",
        "neo2fabric.res.refuse-missing-target-sdk",
        "neo2fabric.res.validate-clean-imports",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    override fun isApplicable(projectDir: Path): Boolean =
        sdk.isMigratedProject(projectDir) ||
            NeoForgeToFabricProjectLayout.isNeoForgeProject(projectDir) ||
            projectDir.toAbsolutePath().normalize().resolve("src/main/resources/META-INF/neoforge.mods.toml").isRegularFile() ||
            projectDir.toAbsolutePath().normalize().resolve("src/main/templates/META-INF/neoforge.mods.toml").isRegularFile()

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@1.21.1" &&
            context.target.platform == "fabric@1.21.1"

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    // Direct pass invocations have the same lifecycle as Pipeline, including failures.
    private fun execute(projectDir: Path, write: Boolean): PassResult = try {
        migrate(projectDir, write)
    } catch (failure: Throwable) {
        finishProject(projectDir)
        throw failure
    }

    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = sdk.inspectSource(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        try {
            sdk.verifyMetadataInputs(root)
        } catch (failure: Exception) {
            val rule = if (!info.parsedToml?.accessTransformers.isNullOrEmpty())
                "neo2fabric.res.refuse-access-transformer" else "neo2fabric.res.refuse-missing-metadata"
            refusals.add(RuleRefusal(rule, info.modsToml ?: root, 1,
                "Source metadata changed between passes (${failure.javaClass.simpleName})."))
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = true)
        }
        val cachedProps = sdk.cachedProperties(root) ?: info.properties
        val parsed = sdk.cachedModsToml(root) ?: info.parsedToml
        val hadToml = sdk.hadSourceModsTomlFile(root) || info.modsToml != null
        val primaryMod = if (hadToml) {
            parsed?.mods?.firstOrNull()
        } else {
            cachedProps["mod_id"]?.takeIf { it.isNotBlank() && !it.contains("\${") }?.let { propModId ->
                NeoForgeToFabricProjectLayout.ModTomlEntry(
                    modId = propModId,
                    version = cachedProps["mod_version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
                        ?: cachedProps["version"]?.takeIf { it.isNotBlank() && !it.contains("\${") },
                    displayName = cachedProps["mod_name"]?.takeIf { it.isNotBlank() && !it.contains("\${") } ?: propModId,
                    description = cachedProps["mod_description"]?.takeIf { !it.contains("\${") } ?: "",
                    authors = cachedProps["mod_authors"]
                        ?.takeIf { !it.contains("\${") }
                        ?.split(',')
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty(),
                    license = cachedProps["mod_license"]?.takeIf { it.isNotBlank() && !it.contains("\${") },
                    logoFile = null,
                    issueTrackerUrl = null,
                    displayUrl = null,
                )
            }
        }
        val modId = primaryMod?.modId?.takeIf { it.isNotBlank() && !it.contains("\${") }
        if (modId.isNullOrBlank()) {
            val msg = if (hadToml) {
                "[MALFORMED_SOURCE_METADATA] Present META-INF/neoforge.mods.toml has no valid [[mods]] modId entry; refusing to fall back to gradle.properties or delete it."
            } else {
                "[MISSING_SOURCE_METADATA] Missing explicit modId in neoforge.mods.toml and gradle.properties; refusing to guess a default mod id."
            }
            refusals.add(
                RuleRefusal(
                    "neo2fabric.res.refuse-missing-metadata",
                    info.modsToml ?: root,
                    1,
                    msg
                )
            )
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = true)
        }

        // 1. Access transformers -> *.accesswidener (lossless only; else explicit refusal!)
        val resolvedAts = try {
            info.modsToml?.let { sdk.rememberOriginal(root, OriginalFile.capture(root, it)) }
            info.accessTransformers(parsed).onEach { sdk.rememberOriginal(root, it) }
        } catch (ex: Exception) {
            refusals.add(RuleRefusal("neo2fabric.res.refuse-access-transformer", info.modsToml ?: root, 1,
                "Cannot establish access transformer ownership (${ex.javaClass.simpleName})."))
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = true)
        }
        var accessWidenerName: String? = null
        val activeJavaFiles = sdk.effectiveJavaFiles(root, info.allJavaFiles)
        val activeJavaText = activeJavaFiles.mapNotNull { sdk.readEffectiveText(root, it) }.joinToString("\n")
        val autoAwEntries = sdk.autoAccessWidenerEntries(root)
            .filter { entry ->
                val parts = entry.split('\t')
                val memberName = parts.getOrNull(3)
                memberName != null && Regex("""\b${Regex.escape(memberName)}\b""").containsMatchIn(activeJavaText)
            }
            .sorted()
        if (resolvedAts.isNotEmpty() || autoAwEntries.isNotEmpty()) {
            val awLines = linkedSetOf("accessWidener\tv2\tnamed")
            var awRefused = false
            val convertedFiles = linkedSetOf<Path>()
            for (input in resolvedAts) {
                val atFile = input.path
                val text = checkNotNull(input.bytes).decodeToString(throwOnInvalidSequence = true)
                for ((idx, rawLine) in text.lineSequence().withIndex()) {
                    val lineNum = idx + 1
                    val line = rawLine.substringBefore('#').trim()
                    if (line.isEmpty()) continue
                    if (line.contains('*')) {
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.res.refuse-access-transformer",
                                atFile,
                                lineNum,
                                "Wildcard access transformer entry '$line' has no lossless Fabric accesswidener equivalent."
                            )
                        )
                        awRefused = true
                        continue
                    }
                    val converted = convertAccessTransformerLine(line, sdk.mappingTable)
                    if (converted == null) {
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.res.refuse-access-transformer",
                                atFile,
                                lineNum,
                                "Access transformer entry '$line' cannot be losslessly mapped to a Fabric v2 named accesswidener."
                            )
                        )
                        awRefused = true
                    } else {
                        converted.lineSequence().forEach { awLines.add(it) }
                        convertedFiles.add(atFile)
                    }
                }
            }
            for (autoEntry in autoAwEntries) {
                awLines.add(autoEntry)
            }
            if (!awRefused && awLines.size > 1) {
                accessWidenerName = "$modId.accesswidener"
                val awPath = info.primaryResourceRoot.resolve(accessWidenerName)
                val desiredAwText = awLines.joinToString("\n") + "\n"
                val existingAwText = sdk.readEffectiveText(root, awPath)
                if (existingAwText != null && existingAwText.replace("\r\n", "\n") != desiredAwText) {
                    refusals.add(
                        RuleRefusal(
                            "neo2fabric.res.refuse-access-transformer",
                            awPath,
                            1,
                            "[AMBIGUOUS_TARGET] Pre-existing access widener '$accessWidenerName' conflicts with generated entries; refusing to overwrite."
                        )
                    )
                    awRefused = true
                    accessWidenerName = null
                }
                if (!awRefused && accessWidenerName != null) {
                    val awSourceLabel = if (resolvedAts.isNotEmpty()) "META-INF/accesstransformer.cfg" else "NeoForge SDK bytecode visibility diff"
                    changes.add(
                        Change(
                            awPath,
                            1,
                            "Generate Fabric v2 named accesswidener from lossless AT / SDK bytecode visibility diff",
                            awSourceLabel,
                            accessWidenerName,
                            Confidence.HIGH,
                            "neo2fabric.res.access-widener",
                        )
                    )
                    accepted.add("neo2fabric.res.access-widener")
                    sdk.setAccessWidener(root, accessWidenerName)
                    sdk.stageWrite(root, awPath, desiredAwText)
                    convertedFiles.forEach { sdk.stageDelete(root, it) }
                    // Ensure build.gradle wires loom.accessWidenerPath when generated from SDK diff without an explicit AT file
                    val buildGradleFile = root.resolve("build.gradle")
                    val bgTxt = sdk.readEffectiveText(root, buildGradleFile)
                    try {
                        val updated = bindLoomWidener(requireNotNull(bgTxt), accessWidenerName)
                        if (updated != bgTxt) sdk.stageWrite(root, buildGradleFile, updated)
                    } catch (_: IllegalArgumentException) {
                        refusals.add(RuleRefusal("neo2fabric.res.refuse-access-transformer", buildGradleFile, 1,
                            "Cannot prove a unique Loom access widener binding."))
                    }
                }
            }
        }

        // 1.5. NeoForge biome_modifier JSONs -> Fabric BiomeModifications (neoforge:add_spawns, neoforge:add_features) or explicit refusal
        val biomeModifierRoots = (info.resourceRoots + listOf(root.resolve("src/generated/resources"))).distinct()
            .filter { Files.isDirectory(it) }
        val biomeModifierFiles = mutableListOf<Path>()
        for (resRoot in biomeModifierRoots) {
            Files.walk(resRoot).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.toString().replace('\\', '/').contains("/neoforge/biome_modifier/") && it.fileName.toString().endsWith(".json") }
                    .forEach { biomeModifierFiles.add(it) }
            }
        }
        val genStepMap = mapOf(
            "raw_generation" to "RAW_GENERATION",
            "lakes" to "LAKES",
            "local_modifications" to "LOCAL_MODIFICATIONS",
            "underground_structures" to "UNDERGROUND_STRUCTURES",
            "surface_structures" to "SURFACE_STRUCTURES",
            "strongholds" to "STRONGHOLDS",
            "underground_ores" to "UNDERGROUND_ORES",
            "underground_decoration" to "UNDERGROUND_DECORATION",
            "fluid_springs" to "FLUID_SPRINGS",
            "vegetal_decoration" to "VEGETAL_DECORATION",
            "top_layer_modification" to "TOP_LAYER_MODIFICATION",
        )
        if (biomeModifierFiles.isNotEmpty()) {
            val bmEntries = mutableListOf<String>()
            var usesGenStep = false
            val migratedBmFiles = mutableListOf<Path>()
            for (bmFile in biomeModifierFiles.sorted()) {
                val parsedBm = runCatching { Json.parseToJsonElement(checkNotNull(sdk.readEffectiveText(root, bmFile))).jsonObject }.getOrNull()
                val bmType = parsedBm?.get("type")?.let { (it as? JsonPrimitive)?.content }
                if (parsedBm == null || bmType !in setOf("neoforge:add_spawns", "neoforge:add_features")) {
                    refusals.add(
                        RuleRefusal(
                            "neo2fabric.res.refuse-biome-modifier",
                            bmFile,
                            1,
                            "[NON_LOSSLESS_FEATURE] NeoForge biome modifier type '${bmType ?: "invalid"}' in '${bmFile.fileName}' has no lossless automatic Fabric BiomeModifications mapping."
                        )
                    )
                    continue
                }
                val selectorExpr = parseBiomeSelectorExpr(parsedBm["biomes"])
                if (selectorExpr == null) {
                    refusals.add(
                        RuleRefusal(
                            "neo2fabric.res.refuse-biome-modifier",
                            bmFile,
                            1,
                            "[NON_LOSSLESS_FEATURE] Unsupported 'biomes' selector in '${bmFile.fileName}'."
                        )
                    )
                    continue
                }
                if (bmType == "neoforge:add_features") {
                    val stepRaw = (parsedBm["step"] as? JsonPrimitive)?.content?.trim()?.lowercase()
                    val stepEnum = stepRaw?.let { genStepMap[it] }
                    val featuresEl = parsedBm["features"]
                    val featureIds = when (featuresEl) {
                        is JsonPrimitive -> if (featuresEl.isString) listOf(featuresEl.content.trim()) else emptyList()
                        is JsonArray -> featuresEl.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }
                        else -> emptyList()
                    }
                    if (stepEnum == null || featureIds.isEmpty() || featureIds.any { it.startsWith("#") || it.isBlank() }) {
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.res.refuse-biome-modifier",
                                bmFile,
                                1,
                                "[NON_LOSSLESS_FEATURE] Incomplete or tag-based 'features'/'step' in '${bmFile.fileName}'."
                            )
                        )
                        continue
                    }
                    usesGenStep = true
                    for (fid in featureIds) {
                        val (fNs, fPath) = splitResourceLocation(fid)
                        bmEntries.add(
                            "BiomeModifications.addFeature($selectorExpr, GenerationStep.Feature.$stepEnum, " +
                                "RegistryKey.of(RegistryKeys.PLACED_FEATURE, Identifier.of(\"$fNs\", \"$fPath\")));"
                        )
                    }
                    migratedBmFiles.add(bmFile)
                    continue
                }
                val spawnersEl = parsedBm["spawners"]
                val spawnerObjs = when (spawnersEl) {
                    is JsonObject -> listOf(spawnersEl)
                    is JsonArray -> spawnersEl.mapNotNull { it as? JsonObject }
                    else -> emptyList()
                }
                if (spawnerObjs.isEmpty()) {
                    refusals.add(
                        RuleRefusal(
                            "neo2fabric.res.refuse-biome-modifier",
                            bmFile,
                            1,
                            "[NON_LOSSLESS_FEATURE] Missing/invalid 'spawners' in '${bmFile.fileName}'."
                        )
                    )
                    continue
                }
                var allSpawnersOk = true
                for (sp in spawnerObjs) {
                    val entityId = (sp["type"] as? JsonPrimitive)?.content
                    val weight = (sp["weight"] as? JsonPrimitive)?.content?.toIntOrNull()
                    val minCount = (sp["minCount"] as? JsonPrimitive)?.content?.toIntOrNull()
                    val maxCount = (sp["maxCount"] as? JsonPrimitive)?.content?.toIntOrNull()
                    if (entityId == null || weight == null || minCount == null || maxCount == null) {
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.res.refuse-biome-modifier",
                                bmFile,
                                1,
                                "[NON_LOSSLESS_FEATURE] Incomplete spawner entry in '${bmFile.fileName}'."
                            )
                        )
                        allSpawnersOk = false
                        continue
                    }
                    val (ns, path) = splitResourceLocation(entityId)
                    bmEntries.add(
                        "Registries.ENTITY_TYPE.getOrEmpty(Identifier.of(\"$ns\", \"$path\")).ifPresent(_et -> " +
                            "BiomeModifications.addSpawn($selectorExpr, _et.getSpawnGroup(), _et, $weight, $minCount, $maxCount));"
                    )
                }
                if (allSpawnersOk) migratedBmFiles.add(bmFile)
            }
            if (bmEntries.isNotEmpty() && refusals.none { it.ruleId == "neo2fabric.res.refuse-biome-modifier" }) {
                val firstEp = sdk.mainEntrypoints(root).firstOrNull()
                val bmPkg = firstEp?.substringBeforeLast('.', "")?.takeIf { it.isNotEmpty() } ?: "com.modporter.generated.$modId"
                val bmFqn = "$bmPkg.ModPorterBiomeModifiers"
                val bmJavaPath = info.primaryJavaRoot.resolve("${bmPkg.replace('.', '/')}/ModPorterBiomeModifiers.java")
                val bmCode = buildString {
                    appendLine("package $bmPkg;")
                    appendLine()
                    appendLine("import net.fabricmc.api.ModInitializer;")
                    appendLine("import net.fabricmc.fabric.api.biome.v1.BiomeModifications;")
                    appendLine("import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;")
                    appendLine("import net.minecraft.registry.Registries;")
                    appendLine("import net.minecraft.registry.RegistryKey;")
                    appendLine("import net.minecraft.registry.RegistryKeys;")
                    appendLine("import net.minecraft.registry.tag.TagKey;")
                    appendLine("import net.minecraft.util.Identifier;")
                    if (usesGenStep) {
                        appendLine("import net.minecraft.world.gen.GenerationStep;")
                    }
                    appendLine()
                    appendLine("public final class ModPorterBiomeModifiers implements ModInitializer {")
                    appendLine("    @Override")
                    appendLine("    public void onInitialize() {")
                    for (stmt in bmEntries) {
                        appendLine("        $stmt")
                    }
                    appendLine("    }")
                    appendLine("}")
                }
                sdk.addMainEntrypoint(root, bmFqn)
                changes.add(
                    Change(
                        bmJavaPath,
                        1,
                        "Convert ${migratedBmFiles.size} NeoForge biome modifier(s) to Fabric BiomeModifications",
                        "neoforge/biome_modifier/*.json",
                        bmFqn,
                        Confidence.HIGH,
                        "neo2fabric.res.biome-modifier",
                    )
                )
                accepted.add("neo2fabric.res.biome-modifier")
                sdk.stageWrite(root, bmJavaPath, bmCode)
                migratedBmFiles.forEach { sdk.stageDelete(root, it) }
            }
        }

        // 1.75. NeoForge data JSON "neoforge:conditions" -> Fabric "fabric:load_conditions" (fail-closed on unsupported conditions)
        for (resRoot in biomeModifierRoots) {
            val dataDir = resRoot.resolve("data")
            if (!Files.isDirectory(dataDir)) continue
            val condFiles = mutableListOf<Path>()
            Files.walk(dataDir).use { stream ->
                stream.filter { p ->
                    Files.isRegularFile(p) &&
                        p.fileName.toString().endsWith(".json") &&
                        !p.toString().replace('\\', '/').contains("/neoforge/biome_modifier/")
                }.forEach { condFiles.add(it) }
            }
            for (condFile in condFiles.sorted()) {
                val raw = sdk.readEffectiveText(root, condFile) ?: continue
                if (!raw.contains("\"neoforge:conditions\"")) continue
                val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                if (obj == null) {
                    refusals.add(
                        RuleRefusal(
                            "neo2fabric.res.refuse-resource-conditions",
                            condFile,
                            1,
                            "[NON_LOSSLESS_FEATURE] Malformed JSON in '${condFile.fileName}' containing neoforge:conditions."
                        )
                    )
                    continue
                }
                val rawConds = obj["neoforge:conditions"] as? JsonArray
                if (rawConds == null) {
                    refusals.add(
                        RuleRefusal(
                            "neo2fabric.res.refuse-resource-conditions",
                            condFile,
                            1,
                            "[NON_LOSSLESS_FEATURE] Unsupported non-top-level or non-array 'neoforge:conditions' in '${condFile.fileName}'."
                        )
                    )
                    continue
                }
                val mapped = mutableListOf<JsonObject>()
                var unsupportedReason: String? = null
                for (c in rawConds) {
                    val conv = convertNeoForgeCondition(c)
                    if (conv == null) {
                        val cType = ((c as? JsonObject)?.get("type") as? JsonPrimitive)?.content ?: c.toString()
                        unsupportedReason = cType
                        break
                    }
                    mapped.add(conv)
                }
                if (unsupportedReason != null) {
                    refusals.add(
                        RuleRefusal(
                            "neo2fabric.res.refuse-resource-conditions",
                            condFile,
                            1,
                            "[NON_LOSSLESS_FEATURE] Unsupported NeoForge resource condition '$unsupportedReason' in '${condFile.fileName}'; no provably lossless Fabric fabric:load_conditions mapping."
                        )
                    )
                    continue
                }
                val updatedMap = linkedMapOf<String, JsonElement>()
                for ((k, v) in obj) {
                    if (k == "neoforge:conditions") {
                        updatedMap["fabric:load_conditions"] = JsonArray(mapped)
                    } else {
                        updatedMap[k] = v
                    }
                }
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedMap)) + "\n"
                sdk.stageWrite(root, condFile, rendered)
                changes.add(
                    Change(
                        condFile,
                        1,
                        "Convert NeoForge neoforge:conditions to Fabric fabric:load_conditions",
                        "neoforge:conditions",
                        "fabric:load_conditions",
                        Confidence.HIGH,
                        "neo2fabric.res.resource-conditions",
                    )
                )
                accepted.add("neo2fabric.res.resource-conditions")
            }
        }

        migrateLanguagePack(info, modId, changes, accepted, refusals)

        // 2. META-INF/neoforge.mods.toml (or source gradle.properties mod metadata) -> fabric.mod.json
        val fmjPath = info.primaryResourceRoot.resolve("fabric.mod.json")
        run {
            val rawResolvedVersion = primaryMod.version?.takeIf { it.isNotBlank() && !it.contains("\${") }
                ?: cachedProps["mod_version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
                ?: cachedProps["version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
                ?: info.explicitBuildVersion
            val resolvedVersion = rawResolvedVersion?.let(NeoForgeToFabricProjectLayout::normalizeFabricSemver)
            val resolvedLicense = primaryMod.license?.takeIf { it.isNotBlank() && !it.contains("\${") }
                ?: parsed?.license?.takeIf { it.isNotBlank() && !it.contains("\${") }
            val loaderVersion = sdk.targetModsById["fabricloader"]?.version?.takeIf { it.isNotBlank() }
            if (resolvedVersion.isNullOrBlank()) {
                refusals.add(
                    RuleRefusal(
                        "neo2fabric.res.refuse-missing-metadata",
                        info.modsToml ?: fmjPath,
                        1,
                        "[MISSING_SOURCE_METADATA] Missing explicit mod version in neoforge.mods.toml / gradle.properties; refusing to guess a default version for fabric.mod.json."
                    )
                )
            }
            if (resolvedLicense.isNullOrBlank()) {
                refusals.add(
                    RuleRefusal(
                        "neo2fabric.res.refuse-missing-metadata",
                        info.modsToml ?: fmjPath,
                        1,
                        "[MISSING_SOURCE_METADATA] Missing explicit license in neoforge.mods.toml; refusing to guess a default license for fabric.mod.json."
                    )
                )
            }
            if (loaderVersion.isNullOrBlank()) {
                refusals.add(
                    RuleRefusal(
                        "neo2fabric.res.refuse-missing-target-sdk",
                        fmjPath,
                        1,
                        "[MISSING_TARGET_SDK] Target Fabric 1.21.1 SDK lock is missing fabricloader version; refusing to guess a default loader version for fabric.mod.json."
                    )
                )
            }
            if (!resolvedVersion.isNullOrBlank() && !resolvedLicense.isNullOrBlank() && !loaderVersion.isNullOrBlank()) {
                val mainEps = sdk.mainEntrypoints(root).toList()
                val clientEps = sdk.clientEntrypoints(root).toList()
                val serverEps = sdk.serverEntrypoints(root).toList()
                val gametestEps = sdk.gameTestEntrypoints(root).toList()
                val mixinNames = info.mixinConfigs.map { it.fileName.toString() }.distinct()
                val envStr = if (mainEps.isEmpty() && clientEps.isEmpty() && serverEps.isNotEmpty()) "server" else "*"

                val fmjObj = buildJsonObject {
                    put("schemaVersion", JsonPrimitive(1))
                    put("id", JsonPrimitive(primaryMod.modId))
                    put("version", JsonPrimitive(resolvedVersion))
                    put("name", JsonPrimitive(primaryMod.displayName))
                    if (primaryMod.description.isNotBlank()) {
                        put("description", JsonPrimitive(primaryMod.description))
                    }
                    if (primaryMod.authors.isNotEmpty()) {
                        put("authors", buildJsonArray { primaryMod.authors.forEach { add(JsonPrimitive(it)) } })
                    }
                    if (!primaryMod.displayUrl.isNullOrBlank() || !primaryMod.issueTrackerUrl.isNullOrBlank()) {
                        put("contact", buildJsonObject {
                            primaryMod.displayUrl?.takeIf { it.isNotBlank() }?.let { put("homepage", JsonPrimitive(it)) }
                            primaryMod.issueTrackerUrl?.takeIf { it.isNotBlank() }?.let { put("issues", JsonPrimitive(it)) }
                        })
                    }
                    put("license", JsonPrimitive(resolvedLicense))
                    primaryMod.logoFile?.takeIf { logo ->
                        info.resourceRoots.any { it.resolve(logo).isRegularFile() }
                    }?.let { put("icon", JsonPrimitive(it)) }
                    put("environment", JsonPrimitive(envStr))
                    if (mainEps.isNotEmpty() || clientEps.isNotEmpty() || serverEps.isNotEmpty() || gametestEps.isNotEmpty()) {
                        put("entrypoints", buildJsonObject {
                            if (mainEps.isNotEmpty()) put("main", buildJsonArray { mainEps.forEach { add(JsonPrimitive(it)) } })
                            if (clientEps.isNotEmpty()) put("client", buildJsonArray { clientEps.forEach { add(JsonPrimitive(it)) } })
                            if (serverEps.isNotEmpty()) put("server", buildJsonArray { serverEps.forEach { add(JsonPrimitive(it)) } })
                            if (gametestEps.isNotEmpty()) put("fabric-gametest", buildJsonArray { gametestEps.forEach { add(JsonPrimitive(it)) } })
                        })
                    }
                    if (mixinNames.isNotEmpty()) {
                        put("mixins", buildJsonArray { mixinNames.forEach { add(JsonPrimitive(it)) } })
                    }
                    if (accessWidenerName != null) {
                        put("accessWidener", JsonPrimitive(accessWidenerName))
                    }
                    put("depends", buildJsonObject {
                        put("fabricloader", JsonPrimitive(">=$loaderVersion"))
                        put("minecraft", JsonPrimitive("~1.21.1"))
                        put("java", JsonPrimitive(">=21"))
                        put("fabric-api", JsonPrimitive("*"))
                        for (dep in parsed?.dependenciesByMod?.get(primaryMod.modId).orEmpty()) {
                            if (dep.modId in setOf("neoforge", "minecraft", "forge")) continue
                            if (dep.type == "required") {
                                put(dep.modId, JsonPrimitive(dep.versionRange?.let(::mavenRangeToSemver) ?: "*"))
                            }
                        }
                    })
                    val recommends = parsed?.dependenciesByMod?.get(primaryMod.modId).orEmpty().filter { it.type == "optional" && it.modId !in setOf("neoforge", "minecraft") }
                    if (recommends.isNotEmpty()) {
                        put("suggests", buildJsonObject {
                            for (dep in recommends) {
                                put(dep.modId, JsonPrimitive(dep.versionRange?.let(::mavenRangeToSemver) ?: "*"))
                            }
                        })
                    }
                    val breaks = parsed?.dependenciesByMod?.get(primaryMod.modId).orEmpty().filter { it.type == "incompatible" }
                    if (breaks.isNotEmpty()) {
                        put("breaks", buildJsonObject {
                            for (dep in breaks) {
                                put(dep.modId, JsonPrimitive(dep.versionRange?.let(::mavenRangeToSemver) ?: "*"))
                            }
                        })
                    }
                }
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), fmjObj) + "\n"
                changes.add(
                    Change(
                        fmjPath,
                        1,
                        "Generate fabric.mod.json from META-INF/neoforge.mods.toml",
                        "META-INF/neoforge.mods.toml",
                        "fabric.mod.json (${primaryMod.modId} $resolvedVersion)",
                        Confidence.HIGH,
                        "neo2fabric.res.fabric-mod-json",
                    )
                )
                accepted.add("neo2fabric.res.fabric-mod-json")
                sdk.stageWrite(root, fmjPath, rendered)
                info.modsToml?.let { sdk.stageDelete(root, it) }
            }
        }

        // 3. Update *.mixins.json compatibilityLevel -> JAVA_21 and strip stale NeoForge refmap entries
        for (cfgPath in info.mixinConfigs) {
            val cfgText = sdk.readEffectiveText(root, cfgPath) ?: continue
            val obj = runCatching { Json.parseToJsonElement(cfgText).jsonObject.toMutableMap() }.getOrNull() ?: continue
            var mixinChanged = false
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat != "JAVA_21") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_21")
                mixinChanged = true
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Set mixin config compatibilityLevel to JAVA_21",
                        "${cfgPath.fileName} ($oldCompat)",
                        "${cfgPath.fileName} (JAVA_21)",
                        Confidence.HIGH,
                        "neo2fabric.res.mixin-compat",
                    )
                )
            }
            val oldRefmap = (obj["refmap"] as? JsonPrimitive)?.content
            if (oldRefmap != null) {
                obj.remove("refmap")
                mixinChanged = true
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Remove stale NeoForge refmap entry so Fabric Loom injects the generated refmap",
                        "refmap=$oldRefmap",
                        "(Loom managed refmap)",
                        Confidence.HIGH,
                        "neo2fabric.res.mixin-compat",
                    )
                )
            }
            if (mixinChanged) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                accepted.add("neo2fabric.res.mixin-compat")
                sdk.stageWrite(root, cfgPath, rendered)
            }
        }

        // 4. Validate zero leftover net.neoforged.* or cpw.mods.* imports remain across staged Java files
        if (write || sdk.deferFlushToFinalPass) {
            val parser = JavaParser(
                ParserConfiguration()
                    .setCharacterEncoding(UTF_8)
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            )
            val validationJavaFiles = sdk.effectiveJavaFiles(root, info.allJavaFiles)
            for (javaFile in validationJavaFiles) {
                val text = sdk.readEffectiveText(root, javaFile) ?: continue
                val res = parser.parse(text)
                if (!res.isSuccessful || res.result.isEmpty) continue
                val cu = res.result.get()
                for (imp in cu.imports) {
                    val n = imp.nameAsString
                    if (n.startsWith("net.neoforged.") || n.startsWith("cpw.mods.")) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        refusals.add(
                            RuleRefusal(
                                "neo2fabric.res.validate-clean-imports",
                                javaFile,
                                line,
                                "Unmigrated NeoForge/FML import remains after conversion: $n"
                            )
                        )
                    }
                }
            }
            if (refusals.none { it.ruleId == "neo2fabric.res.validate-clean-imports" }) {
                accepted.add("neo2fabric.res.validate-clean-imports")
                notes.add(ReportNote("Validation", "Verified zero net.neoforged.* or cpw.mods.* imports remain across ${validationJavaFiles.size} Java files."))
            }
        }

        return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = true)
    }

    // Format 15 and 34 use the same flat string dictionaries. This proof does not
    // cover models, data packs, overlays or resources owned by another namespace.
    private fun migrateLanguagePack(
        info: NeoForgeToFabricProjectLayout.ProjectInfo,
        modId: String,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val roots = info.resourceRoots
        val manifests = roots.map { it.resolve("pack.mcmeta") }.filter { it.isRegularFile() }
        if (manifests.isEmpty() || roots.any { Files.exists(it.resolve("data")) }) return
        val languages = mutableMapOf<String, Path>()
        fun refuse(path: Path, detail: String) {
            refusals.add(RuleRefusal("neo2fabric.res.refuse-language-pack", path, 1,
                "[NON_LOSSLESS_FEATURE] Cannot verify language-only pack conversion: $detail"))
        }
        val languagePath = Regex("""${Regex.escape(modId)}/lang/[a-z0-9_]+\.json""")
        for (dir in roots.map { it.resolve("assets") }.filter { Files.exists(it) }) {
            Files.walk(dir).use { paths ->
                for (file in paths.iterator()) {
                    if (Files.isSymbolicLink(file)) return refuse(file, "linked asset")
                    if (Files.isDirectory(file)) continue
                    val path = dir.relativize(file).joinToString("/")
                    if (!languagePath.matches(path)) return
                    if (languages.put(path, file) != null) return refuse(file, "duplicate language path")
                }
            }
        }
        if (languages.isEmpty()) return
        val manifest = manifests.first()
        if (manifests.size != 1 || Files.isSymbolicLink(manifest)) return refuse(manifest, "ambiguous pack metadata")
        val text = checkNotNull(sdk.readEffectiveText(info.root, manifest))
        val pack = runCatching { Json.parseToJsonElement(text).jsonObject["pack"]?.jsonObject }.getOrNull()
            ?: return refuse(manifest, "invalid pack metadata")
        if (pack["pack_format"] != JsonPrimitive(15)) return
        val description = pack["description"] as? JsonPrimitive
        if (description?.isString != true) return refuse(manifest, "expected a plain description")
        // Match the complete object so duplicate keys cannot disappear in a JSON round trip.
        val desc = """"description"\s*:\s*${Regex.escape(description.toString())}"""
        val format = """"pack_format"\s*:\s*15"""
        val shape = Regex("""\s*\{\s*"pack"\s*:\s*\{\s*(?:$desc\s*,\s*$format|$format\s*,\s*$desc)\s*}\s*}\s*""")
        if (!shape.matches(text)) return refuse(manifest, "additional or ambiguous pack fields")
        for (file in languages.values) {
            val entries = runCatching { Json.parseToJsonElement(checkNotNull(sdk.readEffectiveText(info.root, file))).jsonObject }.getOrNull()
            if (entries == null || entries.values.any { it !is JsonPrimitive || !it.isString }) {
                return refuse(file, "expected a flat dictionary of strings")
            }
        }
        val rendered = text.replaceFirst(Regex(format), "\"pack_format\": 34")
        sdk.stageWrite(info.root, manifest, rendered)
        val rule = "neo2fabric.res.language-pack-format"
        changes.add(Change(manifest, 1, "Update language-only resource pack for Minecraft 1.21.1",
            "pack_format=15", "pack_format=34", Confidence.HIGH, rule))
        accepted.add(rule)
    }

    /**
     * Converts a single NeoForge access transformer entry to Fabric `accessWidener v2 named`.
     * Returns null when the entry cannot be losslessly converted (e.g. non-public downgrade,
     * unknown modifier, or unresolvable descriptor/member when mapping table is loaded).
     */
    internal fun convertAccessTransformerLine(
        line: String,
        table: NeoForgeToFabricSdkContext.MappingTable,
    ): String? {
        val parts = line.split(Regex("""\s+"""))
        if (parts.size < 2) return null
        val modToken = parts[0]
        val isFinalRemoved = modToken.endsWith("-f")
        val isFinalAdded = modToken.endsWith("+f")
        if (isFinalAdded) return null // Access wideners cannot add final!
        val access = modToken.removeSuffix("-f")
        val awAccess = when (access) {
            "public" -> if (isFinalRemoved) "mutable" else "accessible"
            else -> return null // protected/default/private wideners are not lossless in Fabric AW
        }
        val ownerMojDot = parts[1].replace('/', '.')
        val ownerYarnInternal = if (table.isEmpty) {
            parts[1].replace('.', '/')
        } else {
            table.mapClassInternal(parts[1]) ?: return null
        }

        // Class-level widener: `public net.minecraft.world.item.Item` or `public-f ...`
        if (parts.size == 2) {
            return if (isFinalRemoved) {
                "accessible\tclass\t$ownerYarnInternal\nextendable\tclass\t$ownerYarnInternal"
            } else {
                "accessible\tclass\t$ownerYarnInternal"
            }
        }

        if (parts.size != 3) return null
        val member = parts[2]
        val lparen = member.indexOf('(')
        if (lparen >= 0) {
            // Method widener requires descriptor for Fabric AW v2
            if (isFinalRemoved) return null
            val mojName = member.substring(0, lparen)
            val mojDesc = member.substring(lparen)
            if (table.isEmpty) {
                return "accessible\tmethod\t$ownerYarnInternal\t$mojName\t$mojDesc"
            }
            val yarnDesc = table.mapDescriptor(mojDesc)
            val yarnName = if (mojName == "<init>") {
                "<init>"
            } else {
                val arity = NeoForgeToFabricSdkContext.MappingTable.countDescriptorParams(mojDesc)
                val pTypes = NeoForgeToFabricSdkContext.MappingTable.descriptorParamTypes(mojDesc)
                table.resolveUniqueMethod(ownerMojDot, mojName, arity, emptyList(), pTypes, mojDesc)?.yarnName ?: return null
            }
            return "accessible\tmethod\t$ownerYarnInternal\t$yarnName\t$yarnDesc"
        } else {
            // Field widener requires field descriptor in Fabric AW v2!
            if (table.isEmpty) return null // cannot emit field descriptor without mapping table
            val mapped = table.resolveUniqueField(ownerMojDot, member) ?: return null
            return if (isFinalRemoved) {
                "accessible\tfield\t$ownerYarnInternal\t${mapped.yarnName}\t${mapped.yarnDesc}\n" +
                    "mutable\tfield\t$ownerYarnInternal\t${mapped.yarnName}\t${mapped.yarnDesc}"
            } else {
                "$awAccess\tfield\t$ownerYarnInternal\t${mapped.yarnName}\t${mapped.yarnDesc}"
            }
        }
    }

    private fun splitResourceLocation(raw: String): Pair<String, String> {
        val idx = raw.indexOf(':')
        return if (idx >= 0) raw.substring(0, idx) to raw.substring(idx + 1) else "minecraft" to raw
    }

    private fun parseBiomeSelectorExpr(el: kotlinx.serialization.json.JsonElement?): String? {
        return when (el) {
            is JsonPrimitive -> {
                if (!el.isString) return null
                val s = el.content.trim()
                if (s.startsWith("#")) {
                    val (ns, path) = splitResourceLocation(s.substring(1))
                    "BiomeSelectors.tag(TagKey.of(RegistryKeys.BIOME, Identifier.of(\"$ns\", \"$path\")))"
                } else {
                    val (ns, path) = splitResourceLocation(s)
                    "BiomeSelectors.includeByKey(RegistryKey.of(RegistryKeys.BIOME, Identifier.of(\"$ns\", \"$path\")))"
                }
            }
            is JsonArray -> {
                val keys = el.mapNotNull { item ->
                    val p = item as? JsonPrimitive ?: return@mapNotNull null
                    if (!p.isString || p.content.trim().startsWith("#")) return@mapNotNull null
                    val (ns, path) = splitResourceLocation(p.content.trim())
                    "RegistryKey.of(RegistryKeys.BIOME, Identifier.of(\"$ns\", \"$path\"))"
                }
                if (keys.size != el.size || keys.isEmpty()) null
                else "BiomeSelectors.includeByKey(${keys.joinToString(", ")})"
            }
            is JsonObject -> {
                val t = (el["type"] as? JsonPrimitive)?.content?.trim()
                when (t) {
                    "neoforge:any" -> "BiomeSelectors.all()"
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun convertNeoForgeCondition(el: JsonElement): JsonObject? {
        val obj = el as? JsonObject ?: return null
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
        return when (type) {
            "neoforge:mod_loaded" -> {
                val modId = (obj["modid"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return null
                buildJsonObject {
                    put("condition", JsonPrimitive("fabric:all_mods_loaded"))
                    put("values", buildJsonArray { add(JsonPrimitive(modId)) })
                }
            }
            "neoforge:true" -> buildJsonObject {
                put("condition", JsonPrimitive("fabric:true"))
            }
            "neoforge:false" -> buildJsonObject {
                put("condition", JsonPrimitive("fabric:not"))
                put("value", buildJsonObject { put("condition", JsonPrimitive("fabric:true")) })
            }
            "neoforge:not" -> {
                val inner = obj["value"]?.let(::convertNeoForgeCondition) ?: return null
                buildJsonObject {
                    put("condition", JsonPrimitive("fabric:not"))
                    put("value", inner)
                }
            }
            "neoforge:and" -> {
                val vals = obj["values"] as? JsonArray ?: return null
                val mapped = vals.map { convertNeoForgeCondition(it) ?: return null }
                buildJsonObject {
                    put("condition", JsonPrimitive("fabric:and"))
                    put("values", JsonArray(mapped))
                }
            }
            "neoforge:or" -> {
                val vals = obj["values"] as? JsonArray ?: return null
                val mapped = vals.map { convertNeoForgeCondition(it) ?: return null }
                buildJsonObject {
                    put("condition", JsonPrimitive("fabric:or"))
                    put("values", JsonArray(mapped))
                }
            }
            "neoforge:item_exists" -> {
                val itemId = (obj["item"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return null
                buildJsonObject {
                    put("condition", JsonPrimitive("fabric:registry_contains"))
                    put("registry", JsonPrimitive("minecraft:item"))
                    put("values", buildJsonArray { add(JsonPrimitive(itemId)) })
                }
            }
            else -> null
        }
    }

    internal fun mavenRangeToSemver(range: String): String {
        val t = range.trim()
        val m = Regex("""^\[([^,)\]]+),\s*\)$""").matchEntire(t)
        if (m != null) return ">=${m.groupValues[1].trim()}"
        val exact = Regex("""^\[([^,)\]]+)]$""").matchEntire(t)
        if (exact != null) return exact.groupValues[1].trim()
        return "*"
    }
}

package com.modporter.resources

import com.modporter.core.pipeline.*
import com.modporter.mapping.MappingDatabase
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import mu.KotlinLogging
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.io.path.*

private val logger = KotlinLogging.logger {}
private val RESOURCE_JSON = Json {
    prettyPrint = true
}
private val COMMON_TAG_ROOTS = listOf(
    "bones",
    "chests",
    "cobblestone",
    "crops",
    "dusts",
    "dyes",
    "eggs",
    "ender_pearls",
    "end_stones",
    "feathers",
    "fences",
    "gems",
    "glass",
    "glass_panes",
    "gravel",
    "ingots",
    "leather",
    "nether_stars",
    "nuggets",
    "ores",
    "raw_materials",
    "rods",
    "sand",
    "seeds",
    "storage_blocks",
    "stone",
    "string"
)
private val COMMON_TAG_NAMESPACE_PATTERN = Regex(
    """([#"])(?:forge|neoforge):(${COMMON_TAG_ROOTS.joinToString("|") { Regex.escape(it) }})(?=[/"\]\s,}])"""
)
private val FLATTENABLE_WORLDGEN_VALUE_PROVIDER_TYPES = setOf(
    "biased_to_bottom",
    "trapezoid",
    "uniform",
    "very_biased_to_bottom"
)
internal val TAG_REFERENCE_VALUE_KEYS = setOf(
    "blockTag",
    "fluidTag",
    "itemTag",
    "tag"
)
private val INGREDIENT_LIST_KEYS = setOf(
    "ingredients",
    "repair_ingredients"
)
private val COMMON_TAG_PATH_RENAMES = mapOf(
    "berries" to "foods/berry",
    "bread" to "foods/bread",
    "cobblestone" to "cobblestones",
    "cooked_bacon" to "foods/cooked_bacon",
    "cooked_beef" to "foods/cooked_beef",
    "cooked_chicken" to "foods/cooked_chicken",
    "cooked_cod" to "foods/cooked_cod",
    "cooked_eggs" to "foods/cooked_egg",
    "cooked_fishes" to "foods/cooked_fish",
    "cooked_mutton" to "foods/cooked_mutton",
    "cooked_pork" to "foods/cooked_pork",
    "cooked_salmon" to "foods/cooked_salmon",
    "cookies" to "foods/cookie",
    "dough" to "foods/dough",
    "dough/wheat" to "foods/dough/wheat",
    "fruits" to "foods/fruit",
    "glass" to "glass_blocks",
    "gravel" to "gravels",
    "leather" to "leathers",
    "milk" to "drinks/milk",
    "netherrack" to "netherracks",
    "pasta" to "foods/pasta",
    "pies" to "foods/pie",
    "raw_bacon" to "foods/raw_bacon",
    "raw_beef" to "foods/raw_beef",
    "raw_chicken" to "foods/raw_chicken",
    "raw_cod" to "foods/raw_cod",
    "raw_fishes" to "foods/raw_fish",
    "raw_mutton" to "foods/raw_mutton",
    "raw_pork" to "foods/raw_pork",
    "raw_salmon" to "foods/raw_salmon",
    "salad_ingredients" to "foods/leafy_green",
    "sand" to "sands",
    "sandstone" to "sandstone/blocks",
    "soups" to "foods/soup",
    "stone" to "stones",
    "string" to "strings",
    "tools/bows" to "tools/bow",
    "tools/brushes" to "tools/brush",
    "tools/crossbows" to "tools/crossbow",
    "tools/fishing_rods" to "tools/fishing_rod",
    "tools/knives" to "tools/knife",
    "tools/shears" to "tools/shear",
    "tools/shields" to "tools/shield",
    "tools/tridents" to "tools/spear",
    "tools/wrenches" to "tools/wrench",
    "vegetables" to "foods/vegetable"
)
private val COMMON_TAG_PATH_PREFIX_RENAMES = mapOf(
    "cobblestone/" to "cobblestones/",
    "glass/" to "glass_blocks/",
    "gravel/" to "gravels/",
    "sand/" to "sands/"
)
internal fun normalizeCommonTagPath(path: String): String {
    COMMON_TAG_PATH_RENAMES[path]?.let { return it }
    for ((from, to) in COMMON_TAG_PATH_PREFIX_RENAMES) {
        if (path.startsWith(from)) return to + path.removePrefix(from)
    }
    return path
}

/** True when [normalizeCommonTagPath] leaves every path that starts with [prefix] unchanged. */
internal fun commonTagPathPrefixIsStable(prefix: String): Boolean =
    COMMON_TAG_PATH_RENAMES.keys.none { it.startsWith(prefix) } &&
        COMMON_TAG_PATH_PREFIX_RENAMES.keys.none { it.startsWith(prefix) || prefix.startsWith(it) }

/**
 * Legacy Forge/NeoForge common tag references in data: `#forge:x` anywhere, and a bare
 * `forge:x` under a key that names a tag ([TAG_REFERENCE_VALUE_KEYS]), move to `c:` with the
 * 1.21 common-tag path renames.
 */
internal fun normalizeLegacyTagReference(currentKey: String?, value: String): String {
    return when {
        value.startsWith("#forge:") -> "#c:${normalizeCommonTagPath(value.removePrefix("#forge:"))}"
        value.startsWith("#neoforge:") -> "#c:${normalizeCommonTagPath(value.removePrefix("#neoforge:"))}"
        value.startsWith("#c:") -> "#c:${normalizeCommonTagPath(value.removePrefix("#c:"))}"
        currentKey != null && currentKey in TAG_REFERENCE_VALUE_KEYS && value.startsWith("forge:") ->
            "c:${normalizeCommonTagPath(value.removePrefix("forge:"))}"
        currentKey != null && currentKey in TAG_REFERENCE_VALUE_KEYS && value.startsWith("neoforge:") ->
            "c:${normalizeCommonTagPath(value.removePrefix("neoforge:"))}"
        currentKey != null && currentKey in TAG_REFERENCE_VALUE_KEYS && value.startsWith("c:") ->
            "c:${normalizeCommonTagPath(value.removePrefix("c:"))}"
        else -> value
    }
}

internal val RESOURCE_ID_RENAMES_121 = mapOf(
    "minecraft:grass" to "minecraft:short_grass",
    "minecraft:block/grass" to "minecraft:block/short_grass"
)
private val MODEL_EXTENSION_RENAMES_121 = linkedMapOf(
    "\"forge_data\"" to "\"neoforge_data\"",
    "\"forge:composite\"" to "\"neoforge:composite\"",
    "\"forge:elements\"" to "\"neoforge:elements\"",
    "\"forge:empty\"" to "\"neoforge:empty\"",
    "\"forge:fluid_container\"" to "\"neoforge:fluid_container\"",
    "\"forge:item_layers\"" to "\"neoforge:item_layers\"",
    "\"forge:obj\"" to "\"neoforge:obj\"",
    "\"forge:separate_transforms\"" to "\"neoforge:separate_transforms\""
)

/**
 * Pass 5: Resource file migration.
 * Handles data folder renames, mods.toml migration, and pack format updates.
 */
class ResourceMigrationPass(
    private val mappingDb: MappingDatabase,
    private val addToolCredit: Boolean = false,
    private val toolCreditName: String = "ModPorter",
    private val toolCreditUrl: String = "https://github.com/CrabMods/modporter",
    private val targetProfile: com.modporter.platforms.PlatformProfile = com.modporter.platforms.PlatformProfiles.neo1211
) : Pass {
    init {
        require(targetProfile.coordinate == com.modporter.platforms.PlatformProfiles.neo1211.coordinate) {
            "Legacy resource rules only implement neoforge@1.21.1; requested ${targetProfile.platform}"
        }
    }
    override val name = "Resource Migration"
    override val order = 5

    internal var layoutMutationHook: ((Path) -> Unit)? = null
    internal var afterTempPublishHook: ((Path) -> Unit)? = null
    internal var dryRunOverlay: com.modporter.core.transforms.DryRunSourceOverlay? = null

    private fun Path.readText(): String = dryRunOverlay?.readText(this) ?: Files.readString(this)

    private fun readJavaSourceText(file: Path): String = dryRunOverlay?.readText(file) ?: Files.readString(file)

    /**
     * Project-level pre-write gate for symlinked resource roots and escaping ancestors (called by
     * `LegacyMigrationInventoryPrepass` at order = -1 so no earlier Java/build pass mutates files
     * when a resource root symlink is present).
     */
    internal fun preflightResourceRootSymlinks(projectDir: Path): List<String> {
        val blockers = mutableListOf<String>()
        val moduleDir = com.modporter.core.pipeline.GradleModLayout.modModule(projectDir)
        val roots = linkedSetOf(projectDir, moduleDir)
        for (root in roots) {
            val normalizedProjectRoot = root.toAbsolutePath().normalize()
            val canonicalProjectRoot = runCatching { normalizedProjectRoot.toRealPath() }.getOrNull()
            for (rawResourceDir in findResourceDirs(root)) {
                val normalizedResourceDir = rawResourceDir.toAbsolutePath().normalize()
                validateAncestorChain(
                    normalizedResourceDir,
                    normalizedProjectRoot,
                    canonicalProjectRoot,
                    normalizedResourceDir.toString(),
                    blockers
                )
                if (Files.isSymbolicLink(normalizedResourceDir)) {
                    blockers.add("Resource migration refused: resource root $normalizedResourceDir is a symbolic link")
                } else if (Files.exists(normalizedResourceDir, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isDirectory(normalizedResourceDir, LinkOption.NOFOLLOW_LINKS)
                ) {
                    blockers.add("Resource migration refused: resource root $normalizedResourceDir is not a directory")
                } else if (canonicalProjectRoot != null && Files.exists(normalizedResourceDir, LinkOption.NOFOLLOW_LINKS)) {
                    val realRoot = runCatching { normalizedResourceDir.toRealPath() }.getOrNull()
                    if (realRoot == null || !realRoot.startsWith(canonicalProjectRoot)) {
                        blockers.add("Resource migration refused: resource root $normalizedResourceDir resolves outside project root")
                    }
                }
            }
        }
        return blockers.distinct()
    }

    override fun analyze(projectDir: Path): PassResult = processResources(projectDir, dryRun = true)
    override fun apply(projectDir: Path): PassResult = processResources(projectDir, dryRun = false)

    private fun processResources(projectDir: Path, dryRun: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val renames = mappingDb.getAllResourceRenames()
        val folderRenames = renames.filter { it.key != "META-INF/mods.toml" }

        // Find resource directories
        val resourceDirs = findResourceDirs(projectDir)
        val templateDirs = listOf(
            projectDir.resolve("src/main/templates"),
            projectDir.resolve("src/generated/templates")
        )
        val museumItemRegistry by lazy { LegacyMuseumItemRegistry(collectJavaSourceInfos(projectDir).map { it.content }) }

        // Preflight all layout moves, merges, tag normalizations, and mods.toml renames before any mutation.
        val layoutPlan = planResourceLayout(projectDir, resourceDirs, templateDirs, folderRenames)
        if (!layoutPlan.accepted) {
            return PassResult(name, layoutPlan.changes, layoutPlan.blockers)
        }
        changes.addAll(layoutPlan.changes)
        if (!dryRun) {
            try {
                applyResourceLayout(projectDir, layoutPlan, layoutMutationHook)
            } catch (rolledBack: ResourceLayoutRolledBackException) {
                errors.add(rolledBack.message ?: "Resource layout migration failed and rolled back cleanly")
                return PassResult(name, emptyList(), errors)
            }
        }

        for (resourceDir in resourceDirs) {
            val modsToml = resourceDir.resolve("META-INF/mods.toml").toAbsolutePath().normalize()
            val neoforgeModsToml = resourceDir.resolve("META-INF/neoforge.mods.toml").toAbsolutePath().normalize()
            if (addToolCredit) {
                val virtualNeoforge = if (dryRun) layoutPlan.writes[neoforgeModsToml]?.let(::decodeUtf8Strict) else null
                when {
                    virtualNeoforge != null -> appendToolCredit(neoforgeModsToml, projectDir, changes, dryRun, virtualNeoforge)
                    Files.isRegularFile(neoforgeModsToml, LinkOption.NOFOLLOW_LINKS) ->
                        appendToolCredit(neoforgeModsToml, projectDir, changes, dryRun)
                    Files.isRegularFile(modsToml, LinkOption.NOFOLLOW_LINKS) ->
                        appendToolCredit(modsToml, projectDir, changes, dryRun)
                }
            }

            // Transform JSON data files & .mcfunction files: conditions, recipe format, namespace (dry-run == apply parity)
            val dataDir = resourceDir.resolve("data")
            if (Files.isDirectory(dataDir, LinkOption.NOFOLLOW_LINKS)) {
                val virtualData = if (dryRun) {
                    layoutPlan.postLayoutDataFiles[dataDir.toAbsolutePath().normalize()]
                } else null
                transformDataJsonFiles(dataDir, projectDir, changes, errors, dryRun = dryRun, virtualDataFiles = virtualData)
                transformDataFunctionFiles(dataDir, projectDir, changes, errors, dryRun = dryRun, virtualDataFiles = virtualData)
                generateMissingSourceDefinedBlockTags(
                    projectDir,
                    resourceDir,
                    changes,
                    errors,
                    dryRun,
                    postLayoutDataFiles = if (dryRun) layoutPlan.postLayoutDataFiles else null
                )
                migrateBannerPatternDataResources(projectDir, dataDir, changes, errors, dryRun)
                migrateMuseumExhibits(projectDir, dataDir, changes, errors, dryRun) { item -> museumItemRegistry.blockEntityType(item) }
            }

            val assetsDir = resourceDir.resolve("assets")
            if (Files.isDirectory(assetsDir, LinkOption.NOFOLLOW_LINKS)) {
                migrateLegacyFogDistanceShaders(projectDir, assetsDir, changes, errors, dryRun)
                transformAssetJsonFiles(assetsDir, projectDir, resourceDirs, changes, errors, dryRun)
                fillMissingSoundSubtitleTranslations(projectDir, assetsDir, changes, errors, dryRun)
                generateMissingItemModels(projectDir, resourceDir, changes, errors, dryRun)
                normalizeItemTextureMipDimensions(projectDir, assetsDir, changes, errors, dryRun)
            }

            // Update pack.mcmeta
            val packMcmeta = resourceDir.resolve("pack.mcmeta")
            if (Files.isRegularFile(packMcmeta, LinkOption.NOFOLLOW_LINKS)) {
                changes.add(Change(
                    file = packMcmeta, line = 0,
                    description = "Update pack_format: 15 -> 48 (data pack) with supported_formats 34-48",
                    before = "\"pack_format\": 15",
                    after = "\"pack_format\": 48",
                    confidence = Confidence.HIGH,
                    ruleId = "res-pack-format"
                ))
                if (!dryRun) {
                    updatePackFormat(packMcmeta, projectDir)
                }
            }
        }

        val structureNbtPlan = LegacyStructureNbtMigration.plan(resourceDirs)
        if (structureNbtPlan.blockers.isNotEmpty()) {
            errors += structureNbtPlan.blockers.map { "Legacy structure NBT migration refused: $it" }
        } else {
            structureNbtPlan.files.forEach { file ->
                changes += Change(
                    file = file.path,
                    line = 0,
                    description = "Migrate ${file.counts.describe()} in structure NBT",
                    before = file.originalSha256,
                    after = file.migratedSha256,
                    confidence = Confidence.HIGH,
                    ruleId = LegacyStructureNbtMigration.RULE_ID
                )
            }
            if (!dryRun) {
                LegacyStructureNbtMigration.apply(structureNbtPlan)
            }
        }

        generateMissingLiquidBlockAssets(projectDir, resourceDirs, changes, errors, dryRun)
        generateMissingLightBlockAssets(projectDir, resourceDirs, changes, errors, dryRun)
        generateLegacyNitrogenFuelSprites(projectDir, resourceDirs, changes, errors, dryRun)

        // Apply optional tool credit to template mods.toml files (rename/content already handled in layoutPlan)
        migrateTemplateFiles(projectDir, templateDirs, layoutPlan, changes, dryRun)

        migrateCustomEnchantmentData(projectDir, changes, errors)

        return PassResult(name, changes, errors)
    }

    private fun migrateLegacyFogDistanceShaders(
        projectDir: Path,
        assetsDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
        val vertexShaders = Files.walk(assetsDir).use { paths ->
            paths.filter { !Files.isSymbolicLink(it) && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".vsh") }
                .sorted()
                .toList()
        }
        val uniformPattern = Regex(
            """(?m)^[ \t]*uniform\s+mat3\s+IViewRotMat\s*;\s*\r?\n"""
        )
        val legacyCallPattern = Regex(
            """(?<![A-Za-z0-9_$])fog_distance(?![A-Za-z0-9_$])\s*\(\s*ModelViewMat\s*,\s*IViewRotMat\s*\*\s*([A-Za-z_$][\w$]*)\s*,\s*FogShape\s*\)"""
        )
        val viewRotationName = Regex("""\bIViewRotMat\b""")

        vertexShaders.forEach { vertexShader ->
            val source = vertexShader.readText()
            if (!source.contains("fog_distance") || !source.contains("IViewRotMat")) {
                return@forEach
            }
            val executableSource = maskGlslComments(source)
            val uniforms = uniformPattern.findAll(executableSource).toList()
            val calls = legacyCallPattern.findAll(executableSource).toList()
            val references = viewRotationName.findAll(executableSource).toList()
            if (uniforms.size != 1 || calls.size != 1 || references.size != 2) {
                errors +=
                    "Cannot migrate legacy fog_distance shader $vertexShader: expected one IViewRotMat " +
                        "uniform and one exact legacy call with no other IViewRotMat references"
                return@forEach
            }

            val programJson = vertexShader.resolveSibling(
                vertexShader.fileName.toString().removeSuffix(".vsh") + ".json"
            )
            if (!programJson.exists()) {
                errors +=
                    "Cannot migrate legacy fog_distance shader $vertexShader: paired program JSON is missing"
                return@forEach
            }
            val programSource = programJson.readText()
            val program = parseResourceJson(programSource) as? JsonObject
            val programUniforms = program?.get("uniforms") as? JsonArray
            if (program == null || programUniforms == null) {
                errors +=
                    "Cannot migrate legacy fog_distance shader $vertexShader: paired program JSON has no uniforms array"
                return@forEach
            }
            val rotationUniforms = programUniforms.filter { uniform ->
                (uniform as? JsonObject)
                    ?.get("name")
                    .let { it as? JsonPrimitive }
                    ?.contentOrNull == "IViewRotMat"
            }
            if (rotationUniforms.size != 1) {
                errors +=
                    "Cannot migrate legacy fog_distance shader $vertexShader: paired program JSON must declare " +
                        "IViewRotMat exactly once"
                return@forEach
            }

            val position = calls.single().groupValues[1]
            var migratedVertex = source
            listOf(
                calls.single().range to "fog_distance($position, FogShape)",
                uniforms.single().range to ""
            ).sortedByDescending { it.first.first }
                .forEach { (range, replacement) ->
                    migratedVertex = migratedVertex.replaceRange(range, replacement)
                }
            val migratedProgram = JsonObject(
                program.mapValues { (key, value) ->
                    if (key == "uniforms") {
                        JsonArray(programUniforms.filterNot { uniform ->
                            (uniform as? JsonObject)
                                ?.get("name")
                                .let { it as? JsonPrimitive }
                                ?.contentOrNull == "IViewRotMat"
                        })
                    } else {
                        value
                    }
                }
            )
            val migratedProgramSource =
                RESOURCE_JSON.encodeToString(JsonElement.serializer(), migratedProgram) + "\n"

            changes += Change(
                file = vertexShader,
                line = source.lineSequence()
                    .takeWhile { !it.contains("fog_distance") }
                    .count() + 1,
                description = "Migrate the legacy three-argument fog_distance shader call",
                before = calls.single().value,
                after = "fog_distance($position, FogShape)",
                confidence = Confidence.HIGH,
                ruleId = "res-shader-fog-distance-121"
            )
            changes += Change(
                file = programJson,
                line = 0,
                description = "Remove the obsolete IViewRotMat shader uniform",
                before = "\"name\": \"IViewRotMat\"",
                after = "removed",
                confidence = Confidence.HIGH,
                ruleId = "res-shader-fog-distance-121"
            )
            if (!dryRun) {
                writeOwnedResourceText(vertexShader, migratedVertex, lexicalProjectRoot, canonicalProjectRoot)
                writeOwnedResourceText(programJson, migratedProgramSource, lexicalProjectRoot, canonicalProjectRoot)
            }
        }
    }

    private fun maskGlslComments(source: String): String {
        val masked = source.toCharArray()
        var index = 0
        while (index < source.length) {
            if (index + 1 < source.length && source[index] == '/' && source[index + 1] == '/') {
                masked[index] = ' '
                masked[index + 1] = ' '
                index += 2
                while (index < source.length && source[index] != '\n' && source[index] != '\r') {
                    masked[index] = ' '
                    index++
                }
                continue
            }
            if (index + 1 < source.length && source[index] == '/' && source[index + 1] == '*') {
                masked[index] = ' '
                masked[index + 1] = ' '
                index += 2
                while (index < source.length) {
                    if (index + 1 < source.length && source[index] == '*' && source[index + 1] == '/') {
                        masked[index] = ' '
                        masked[index + 1] = ' '
                        index += 2
                        break
                    }
                    if (source[index] != '\n' && source[index] != '\r') {
                        masked[index] = ' '
                    }
                    index++
                }
                continue
            }
            index++
        }
        return masked.concatToString()
    }

    private sealed class TagParseResult {
        data class Valid(
            val values: List<JsonElement>,
            val explicitReplace: Boolean?,
            val effectiveReplace: Boolean,
            val extraKeys: Set<String>
        ) : TagParseResult()

        data class Invalid(val reason: String) : TagParseResult()
    }

    private sealed class TagMergeResult {
        data class Merged(val bytes: ByteArray) : TagMergeResult()
        data class Refused(val reason: String) : TagMergeResult()
    }

    private data class AppliedFileWrite(
        val path: Path,
        val existedBefore: Boolean,
        val previousBytes: ByteArray?,
        val writtenSha256: String
    )

    private class ResourceLayoutRolledBackException(message: String, cause: Throwable) : RuntimeException(message, cause)

    private data class ResourceLayoutPlan(
        val changes: List<Change>,
        val createdDirs: List<Path>,
        val writes: LinkedHashMap<Path, ByteArray>,
        val originalHashes: Map<Path, String>,
        val deletes: List<Path>,
        val deleteWitnesses: Map<Path, Pair<Path, String>>,
        val prunedDirs: List<Path>,
        val postLayoutDataFiles: Map<Path, Map<Path, ByteArray>>,
        val blockers: List<String>
    ) {
        val accepted: Boolean get() = blockers.isEmpty()
    }

    private fun validateAncestorChain(
        path: Path,
        projectRoot: Path,
        canonicalProjectRoot: Path?,
        label: String,
        blockers: MutableList<String>
    ) {
        val normalizedRoot = projectRoot.toAbsolutePath().normalize()
        val normalizedPath = path.toAbsolutePath().normalize()
        // P0-1 (task-10605): Unconditionally reject any path escaping the normalized project root
        // (e.g. via `..` segments in generated resource paths) BEFORE walking ancestors.
        if (!normalizedPath.startsWith(normalizedRoot)) {
            blockers.add("Resource migration refused: path $normalizedPath of $label escapes project root")
            return
        }
        var cursor: Path? = normalizedPath.parent
        var nearestExisting: Path? = null
        while (cursor != null) {
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                if (nearestExisting == null) nearestExisting = cursor
                if (Files.isSymbolicLink(cursor)) {
                    blockers.add("Resource migration refused: symbolic link ancestor $cursor of $label is not admitted")
                    return
                }
                if (!Files.isDirectory(cursor, LinkOption.NOFOLLOW_LINKS)) {
                    blockers.add("Resource migration refused: ancestor $cursor of $label is not a directory")
                    return
                }
            }
            if (cursor == normalizedRoot) break
            cursor = cursor.parent
        }
        if (canonicalProjectRoot != null && nearestExisting != null) {
            val realNearest = runCatching { nearestExisting.toRealPath() }.getOrNull()
            if (realNearest == null || !realNearest.startsWith(canonicalProjectRoot)) {
                blockers.add(
                    "Resource migration refused: ancestor $nearestExisting of $label resolves outside project root"
                )
            }
        }
    }

    private fun recordRelocationTarget(relocationTargets: MutableMap<Path, Path>, from: Path, to: Path) {
        val normFrom = from.toAbsolutePath().normalize()
        val normTo = to.toAbsolutePath().normalize()
        for ((orig, mapped) in relocationTargets.entries.toList()) {
            if (mapped == normFrom) {
                relocationTargets[orig] = normTo
            }
        }
        if (normFrom !in relocationTargets) {
            relocationTargets[normFrom] = normTo
        }
    }

    private fun planResourceLayout(
        projectDir: Path,
        resourceDirs: List<Path>,
        templateDirs: List<Path>,
        folderRenames: Map<String, String>
    ): ResourceLayoutPlan {
        val normalizedProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { normalizedProjectRoot.toRealPath() }.getOrNull()
        val changes = mutableListOf<Change>()
        val blockers = mutableListOf<String>()
        val writes = linkedMapOf<Path, ByteArray>()
        val originalHashes = linkedMapOf<Path, String>()
        val deletes = linkedSetOf<Path>()
        val deleteWitnesses = linkedMapOf<Path, Pair<Path, String>>()
        val requiredDirs = linkedSetOf<Path>()
        val candidatePrunedDirs = linkedSetOf<Path>()
        val postLayoutDataFiles = linkedMapOf<Path, Map<Path, ByteArray>>()

        for (rawResourceDir in resourceDirs.map { it.toAbsolutePath().normalize() }.distinct()) {
            // P0-3: Unconditionally validate the resource root itself and all of its ancestors
            // even when data/, assets/, mods.toml, and pack.mcmeta are all absent (e.g. symlink to empty external dir).
            if (Files.isSymbolicLink(rawResourceDir)) {
                blockers.add("Resource migration refused: resource root $rawResourceDir is a symbolic link")
                continue
            }
            if (Files.exists(rawResourceDir, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isDirectory(rawResourceDir, LinkOption.NOFOLLOW_LINKS)
            ) {
                blockers.add("Resource migration refused: resource root $rawResourceDir is not a directory")
                continue
            }
            validateAncestorChain(rawResourceDir, normalizedProjectRoot, canonicalProjectRoot, rawResourceDir.toString(), blockers)
            if (canonicalProjectRoot != null && Files.exists(rawResourceDir, LinkOption.NOFOLLOW_LINKS)) {
                val realRoot = runCatching { rawResourceDir.toRealPath() }.getOrNull()
                if (realRoot == null || !realRoot.startsWith(canonicalProjectRoot)) {
                    blockers.add("Resource migration refused: resource root $rawResourceDir resolves outside project root")
                    continue
                }
            }

            // 1. META-INF/mods.toml -> META-INF/neoforge.mods.toml (fail closed on differing existing target)
            val modsToml = rawResourceDir.resolve("META-INF/mods.toml").normalize()
            if (Files.exists(modsToml, LinkOption.NOFOLLOW_LINKS)) {
                val target = rawResourceDir.resolve("META-INF/neoforge.mods.toml").normalize()
                changes.add(Change(
                    file = modsToml, line = 0,
                    description = "Rename mods.toml -> neoforge.mods.toml",
                    before = "META-INF/mods.toml",
                    after = "META-INF/neoforge.mods.toml",
                    confidence = Confidence.HIGH,
                    ruleId = "res-mods-toml"
                ))
                if (!Files.isRegularFile(modsToml, LinkOption.NOFOLLOW_LINKS)) {
                    blockers.add("Resource migration refused [res-mods-toml] $modsToml: source mods.toml is not a regular file")
                } else {
                    val sourceBytes = Files.readAllBytes(modsToml)
                    val decoded = decodeUtf8Strict(sourceBytes)
                    if (decoded == null) {
                        blockers.add("Resource migration refused [res-mods-toml] $modsToml: source mods.toml is not valid UTF-8")
                    } else if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                            blockers.add(
                                "Resource migration refused [res-mods-toml] $target: target already exists and is not a regular file"
                            )
                        } else {
                            val targetBytes = Files.readAllBytes(target)
                            if (sourceBytes.contentEquals(targetBytes)) {
                                val transformed = transformModsTomlContent(decoded).toByteArray(Charsets.UTF_8)
                                deletes.add(modsToml)
                                originalHashes[modsToml] = sha256Hex(sourceBytes)
                                if (!transformed.contentEquals(targetBytes)) {
                                    writes[target] = transformed
                                    originalHashes[target] = sha256Hex(targetBytes)
                                    deleteWitnesses[modsToml] = target to sha256Hex(transformed)
                                } else {
                                    deleteWitnesses[modsToml] = target to sha256Hex(targetBytes)
                                }
                            } else {
                                blockers.add(
                                    "Resource migration refused [res-mods-toml] $target: target META-INF/neoforge.mods.toml " +
                                        "already exists with differing content from $modsToml"
                                )
                            }
                        }
                    } else {
                        val transformed = transformModsTomlContent(decoded).toByteArray(Charsets.UTF_8)
                        writes[target] = transformed
                        deletes.add(modsToml)
                        originalHashes[modsToml] = sha256Hex(sourceBytes)
                        deleteWitnesses[modsToml] = target to sha256Hex(transformed)
                    }
                }
            }

            // 2. Plan data/ folder renames, data/forge/ split, and data/c/tags path normalization in memory
            val packMcmetaPath = rawResourceDir.resolve("pack.mcmeta").normalize()
            if (Files.isSymbolicLink(packMcmetaPath)) {
                blockers.add("Resource migration refused: pack.mcmeta $packMcmetaPath is a symbolic link")
            }

            val assetsDir = rawResourceDir.resolve("assets").normalize()
            if (Files.isSymbolicLink(assetsDir)) {
                blockers.add("Resource migration refused: assets directory $assetsDir is a symbolic link")
            } else if (Files.isDirectory(assetsDir, LinkOption.NOFOLLOW_LINKS)) {
                validateAncestorChain(assetsDir, normalizedProjectRoot, canonicalProjectRoot, assetsDir.toString(), blockers)
                Files.walk(assetsDir).use { stream ->
                    stream.sorted().forEach { entry ->
                        val normalized = entry.toAbsolutePath().normalize()
                        if (Files.isSymbolicLink(normalized)) {
                            blockers.add("Resource migration refused: symbolic link inside assets directory $normalized")
                        }
                    }
                }
            }

            val dataDir = rawResourceDir.resolve("data").normalize()
            if (Files.isSymbolicLink(dataDir)) {
                blockers.add("Resource migration refused: data directory $dataDir is a symbolic link")
            } else if (Files.isDirectory(dataDir, LinkOption.NOFOLLOW_LINKS)) {
                validateAncestorChain(dataDir, normalizedProjectRoot, canonicalProjectRoot, dataDir.toString(), blockers)
                val initialDataFiles = linkedMapOf<Path, ByteArray>()
                val allExistingDirs = mutableListOf<Path>()
                val symlinkPaths = mutableSetOf<Path>()

                Files.walk(dataDir).use { stream ->
                    stream.sorted().forEach { entry ->
                        val normalized = entry.toAbsolutePath().normalize()
                        when {
                            Files.isSymbolicLink(normalized) -> {
                                symlinkPaths.add(normalized)
                                blockers.add("Resource migration refused: symbolic link inside data directory $normalized")
                            }
                            Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS) -> allExistingDirs.add(normalized)
                            Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS) ->
                                initialDataFiles[normalized] = Files.readAllBytes(normalized)
                        }
                    }
                }

                val workingFiles = LinkedHashMap<Path, ByteArray>(initialDataFiles)
                val relocationTargets = linkedMapOf<Path, Path>()
                val dataRequiredDirs = linkedSetOf<Path>()
                val dataPrunedDirs = linkedSetOf<Path>()

                // 2a. Data folder renames (plural -> singular)
                val dirsWithinDepth = allExistingDirs.filter { dir ->
                    dir == dataDir || dataDir.relativize(dir).nameCount <= 10
                }
                for ((from, to) in folderRenames) {
                    val toLastSegment = to.substringAfterLast("/")
                    for (dir in dirsWithinDepth) {
                        val relative = dataDir.relativize(dir).toString().replace('\\', '/')
                        if (relative.endsWith("/$from") || relative == from) {
                            val targetPath = dir.parent.resolve(toLastSegment).normalize()
                            changes.add(Change(
                                file = dir, line = 0,
                                description = "Rename data folder: $from -> $to",
                                before = dir.toString(),
                                after = targetPath.toString(),
                                confidence = Confidence.HIGH,
                                ruleId = "res-folder-rename"
                            ))
                            planMergeDirectory(
                                source = dir,
                                target = targetPath,
                                workingFiles = workingFiles,
                                relocationTargets = relocationTargets,
                                symlinkPaths = symlinkPaths,
                                allExistingDirs = allExistingDirs,
                                requiredTargetDirs = dataRequiredDirs,
                                candidatePrunedDirs = dataPrunedDirs,
                                blockers = blockers
                            )
                        }
                    }
                }

                // 2b. Migrate data/forge/ -> data/c/tags/ (strict tag merge) + data/neoforge/ (non-tag)
                val forgeDataDir = rawResourceDir.resolve("data/forge").normalize()
                if (Files.exists(forgeDataDir, LinkOption.NOFOLLOW_LINKS) ||
                    workingFiles.keys.any { it.startsWith(forgeDataDir) }
                ) {
                    migrateForgeDataDir(
                        forgeDataDir = forgeDataDir,
                        resourceDir = rawResourceDir,
                        workingFiles = workingFiles,
                        relocationTargets = relocationTargets,
                        symlinkPaths = symlinkPaths,
                        allExistingDirs = allExistingDirs,
                        changes = changes,
                        blockers = blockers,
                        requiredTargetDirs = dataRequiredDirs,
                        candidatePrunedDirs = dataPrunedDirs
                    )
                }

                // 2c. Normalize common tag file paths under data/c/tags/ (strict tag merge including N-to-1)
                normalizeCommonTagFilePaths(
                    resourceDir = rawResourceDir,
                    workingFiles = workingFiles,
                    relocationTargets = relocationTargets,
                    symlinkPaths = symlinkPaths,
                    changes = changes,
                    blockers = blockers,
                    candidatePrunedDirs = dataPrunedDirs
                )

                // Capture sorted post-layout data snapshot for strict dry-run == apply parity (P1-3)
                val sortedPostLayout = LinkedHashMap<Path, ByteArray>(workingFiles.size).apply {
                    workingFiles.entries.sortedBy { it.key.toString() }.forEach { (k, v) -> put(k, v) }
                }
                postLayoutDataFiles[dataDir] = sortedPostLayout

                // P1-1 & P1-3 (task-10605): Strict UTF-8 + RFC-8259 validation across ALL data/*.json files pre-write:
                // rejects invalid UTF-8, leading UTF-8 BOM, trailing garbage after root JSON value, duplicate object keys,
                // AND post-rename key collisions (recipes/conditions, loot tables, global loot modifiers, AND nested advancements).
                for ((path, bytes) in sortedPostLayout) {
                    if (!path.toString().endsWith(".json")) continue
                    val text = decodeUtf8Strict(bytes)
                    if (text == null) {
                        blockers.add(
                            "Resource migration refused [res-json-strict] $path: malformed UTF-8 in JSON $path"
                        )
                        continue
                    }
                    val strictErr = validateStrictRfc8259Json(text)
                    if (strictErr != null) {
                        if (blockers.none { path.toString() in it && strictErr in it }) {
                            blockers.add(
                                "Resource migration refused [res-json-strict] $path: $strictErr in JSON $path"
                            )
                        }
                        continue
                    }
                    val fp = path.toString().replace("\\", "/")
                    val isAdv = fp.contains("/advancement/")
                    val isLt = fp.contains("/loot_table/") || fp.contains("/loot_tables/")
                    val isLm = fp.contains("/loot_modifiers/") && !fp.endsWith("/global_loot_modifiers.json")
                    if (isLm && text.contains("\"neoforge:conditions\"") && text.contains("\"conditions\"")) {
                        val parsed = parseResourceJson(text)
                        val collision = parsed?.let { findPostRenameAdvancementOrGlmCollision(it, isAdvancement = false) }
                        if (collision != null) {
                            blockers.add(
                                "Resource migration refused [res-json-post-rename-duplicate-key] $path: $collision in $path"
                            )
                            continue
                        }
                    }
                    if (isAdv && text.contains("\"neoforge:conditions\"") && text.contains("\"conditions\"")) {
                        val parsed = parseResourceJson(text)
                        val collision = parsed?.let { findPostRenameAdvancementOrGlmCollision(it, isAdvancement = true) }
                        if (collision != null) {
                            blockers.add(
                                "Resource migration refused [res-json-post-rename-duplicate-key] $path: $collision in $path"
                            )
                            continue
                        }
                    }
                    if (isLt && text.contains("\"neoforge:conditions\"")) {
                        val renamed = text.replace("\"neoforge:conditions\"", "\"conditions\"")
                        val postErr = validateStrictRfc8259Json(renamed)
                        if (postErr != null) {
                            blockers.add(
                                "Resource migration refused [res-json-post-rename-duplicate-key] $path: $postErr after loot table conditions rename in $path"
                            )
                            continue
                        }
                    }
                    if (!isAdv && !isLt && !isLm && text.contains("\"conditions\"")) {
                        val renamed = text
                            .replace("\"conditions\"", "\"neoforge:conditions\"")
                            .replace("\"forge:", "\"neoforge:")
                        val postErr = validateStrictRfc8259Json(renamed)
                        if (postErr != null) {
                            blockers.add(
                                "Resource migration refused [res-json-post-rename-duplicate-key] $path: $postErr after conditions/forge namespace rename in $path"
                            )
                            continue
                        }
                    } else if (text.contains("\"forge:")) {
                        val renamed = text.replace("\"forge:", "\"neoforge:")
                        val postErr = validateStrictRfc8259Json(renamed)
                        if (postErr != null) {
                            blockers.add(
                                "Resource migration refused [res-json-post-rename-duplicate-key] $path: $postErr after forge namespace rename in $path"
                            )
                            continue
                        }
                    }
                }

                // Compute exact file diffs against initial snapshot + delete witnesses (P0-1)
                for ((path, bytes) in workingFiles) {
                    val original = initialDataFiles[path]
                    if (original == null || !original.contentEquals(bytes)) {
                        writes[path] = bytes
                        if (original != null) {
                            originalHashes[path] = sha256Hex(original)
                        }
                    }
                }
                for (origPath in initialDataFiles.keys) {
                    if (origPath !in workingFiles) {
                        deletes.add(origPath)
                        originalHashes[origPath] = sha256Hex(initialDataFiles.getValue(origPath))
                        val witnessTarget = relocationTargets[origPath]
                        if (witnessTarget != null && witnessTarget in workingFiles) {
                            deleteWitnesses[origPath] = witnessTarget to sha256Hex(workingFiles.getValue(witnessTarget))
                        }
                    }
                }

                // Keep only target dirs that do not conflict with pruned empty dirs or still have files
                requiredDirs.addAll(dataRequiredDirs)
                for (dir in dataPrunedDirs) {
                    if (dir !in dataRequiredDirs && workingFiles.keys.none { it.startsWith(dir) }) {
                        candidatePrunedDirs.add(dir)
                    }
                }
            }
        }

        // 3. Template META-INF/mods.toml -> META-INF/neoforge.mods.toml (fail closed if target exists)
        for (rawTemplateDir in templateDirs.map { it.toAbsolutePath().normalize() }.distinct()) {
            if (Files.isSymbolicLink(rawTemplateDir)) {
                blockers.add("Resource migration refused: template root $rawTemplateDir is a symbolic link")
                continue
            }
            if (Files.exists(rawTemplateDir, LinkOption.NOFOLLOW_LINKS)) {
                validateAncestorChain(rawTemplateDir, normalizedProjectRoot, canonicalProjectRoot, rawTemplateDir.toString(), blockers)
            }
            val modsToml = rawTemplateDir.resolve("META-INF/mods.toml").normalize()
            if (!Files.exists(modsToml, LinkOption.NOFOLLOW_LINKS)) continue

            val target = rawTemplateDir.resolve("META-INF/neoforge.mods.toml").normalize()
            changes.add(Change(
                file = modsToml, line = 0,
                description = "Rename template mods.toml -> neoforge.mods.toml",
                before = "templates/META-INF/mods.toml",
                after = "templates/META-INF/neoforge.mods.toml",
                confidence = Confidence.HIGH,
                ruleId = "res-template-mods-toml"
            ))

            if (!Files.isRegularFile(modsToml, LinkOption.NOFOLLOW_LINKS)) {
                blockers.add(
                    "Resource migration refused [res-template-mods-toml] $modsToml: source template mods.toml is not a regular file"
                )
                continue
            }
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                blockers.add(
                    "Resource migration refused [res-template-mods-toml] $target: target template META-INF/neoforge.mods.toml already exists"
                )
                continue
            }
            val sourceBytes = Files.readAllBytes(modsToml)
            val decoded = decodeUtf8Strict(sourceBytes)
            if (decoded == null) {
                blockers.add(
                    "Resource migration refused [res-template-mods-toml] $modsToml: source template mods.toml is not valid UTF-8"
                )
                continue
            }
            val transformed = transformModsTomlContent(transformTemplateVariablesContent(decoded))
                .toByteArray(Charsets.UTF_8)
            writes[target] = transformed
            deletes.add(modsToml)
            originalHashes[modsToml] = sha256Hex(sourceBytes)
            deleteWitnesses[modsToml] = target to sha256Hex(transformed)
        }

        // Validate target paths and ALL existing ancestors up to project root even when intermediate dirs are absent (P0-3)
        for (target in writes.keys) {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
            ) {
                blockers.add("Resource migration refused: target $target already exists and is not a regular file")
            }
            validateAncestorChain(target, normalizedProjectRoot, canonicalProjectRoot, target.toString(), blockers)
        }
        for (dir in requiredDirs) {
            if (Files.isSymbolicLink(dir)) {
                blockers.add("Resource migration refused: target directory $dir is a symbolic link")
            } else if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
            ) {
                blockers.add("Resource migration refused: target directory $dir exists and is not a directory")
            }
            validateAncestorChain(dir, normalizedProjectRoot, canonicalProjectRoot, dir.toString(), blockers)
        }
        for (src in deletes) {
            validateAncestorChain(src, normalizedProjectRoot, canonicalProjectRoot, src.toString(), blockers)
        }
        for ((_, witness) in deleteWitnesses) {
            validateAncestorChain(witness.first, normalizedProjectRoot, canonicalProjectRoot, witness.first.toString(), blockers)
        }

        val sortedWrites = LinkedHashMap<Path, ByteArray>(writes.size).apply {
            writes.entries.sortedBy { it.key.toString() }.forEach { (k, v) -> put(k, v) }
        }
        val sortedPrunedDirs = candidatePrunedDirs
            .sortedWith(compareByDescending<Path> { it.nameCount }.thenBy { it.toString() })

        return ResourceLayoutPlan(
            changes = changes,
            createdDirs = requiredDirs.sortedBy { it.toString() },
            writes = sortedWrites,
            originalHashes = originalHashes,
            deletes = deletes.filter { it !in sortedWrites }.sortedBy { it.toString() },
            deleteWitnesses = deleteWitnesses,
            prunedDirs = sortedPrunedDirs,
            postLayoutDataFiles = postLayoutDataFiles,
            blockers = blockers.distinct()
        )
    }

    private fun planMergeDirectory(
        source: Path,
        target: Path,
        workingFiles: LinkedHashMap<Path, ByteArray>,
        relocationTargets: MutableMap<Path, Path>,
        symlinkPaths: Set<Path>,
        allExistingDirs: List<Path>,
        requiredTargetDirs: MutableSet<Path>,
        candidatePrunedDirs: MutableSet<Path>,
        blockers: MutableList<String>
    ) {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            blockers.add(
                "Resource migration refused [res-folder-rename] $target: target already exists and is not a directory"
            )
            return
        }
        val sourceSymlinks = symlinkPaths.filter { it == source || it.startsWith(source) }
        if (sourceSymlinks.isNotEmpty()) {
            blockers.add(
                "Resource migration refused [res-folder-rename] $source: symbolic link input is not admitted (${sourceSymlinks.first()})"
            )
            return
        }
        val targetSymlinks = symlinkPaths.filter { it == target || it.startsWith(target) }
        if (targetSymlinks.isNotEmpty()) {
            blockers.add(
                "Resource migration refused [res-folder-rename] $target: symbolic link target is not admitted (${targetSymlinks.first()})"
            )
            return
        }

        requiredTargetDirs.add(target)
        allExistingDirs.filter { it == source || it.startsWith(source) }.forEach { dir ->
            candidatePrunedDirs.add(dir)
        }
        val sourceFiles = workingFiles.keys.filter { it.startsWith(source) }.sortedBy { it.toString() }
        for (file in sourceFiles) {
            val relative = source.relativize(file)
            val destination = target.resolve(relative).normalize()
            val incomingBytes = workingFiles.getValue(file)
            val existingBytes = workingFiles[destination]
            if (existingBytes == null) {
                workingFiles[destination] = incomingBytes
                workingFiles.remove(file)
                recordRelocationTarget(relocationTargets, file, destination)
            } else if (existingBytes.contentEquals(incomingBytes)) {
                workingFiles.remove(file)
                recordRelocationTarget(relocationTargets, file, destination)
            } else {
                blockers.add(
                    "Resource migration refused [res-folder-rename] $destination: conflicting file content " +
                        "while merging $file into existing $destination"
                )
            }
        }
    }

    private fun normalizeCommonTagFilePaths(
        resourceDir: Path,
        workingFiles: LinkedHashMap<Path, ByteArray>,
        relocationTargets: MutableMap<Path, Path>,
        symlinkPaths: Set<Path>,
        changes: MutableList<Change>,
        blockers: MutableList<String>,
        candidatePrunedDirs: MutableSet<Path>
    ) {
        val commonTagsDir = resourceDir.resolve("data/c/tags").normalize()
        val tagSymlinks = symlinkPaths.filter { it.startsWith(commonTagsDir) }
        if (tagSymlinks.isNotEmpty()) {
            blockers.add(
                "Resource migration refused [res-common-tag-path] ${tagSymlinks.first()}: symbolic link tag input is not admitted"
            )
            return
        }

        val tagFiles = workingFiles.keys
            .filter { it.startsWith(commonTagsDir) && it.toString().endsWith(".json") }
            .sortedBy { it.toString() }
        if (tagFiles.isEmpty()) return

        val incomingByTarget = linkedMapOf<Path, MutableList<Path>>()
        for (file in tagFiles) {
            val relative = commonTagsDir.relativize(file).toString().replace('\\', '/')
            val segments = relative.split('/')
            if (segments.size < 2) continue
            val registry = segments.first()
            val tagPath = segments.drop(1).joinToString("/").removeSuffix(".json")
            val normalizedTagPath = normalizeCommonTagPath(tagPath)
            if (normalizedTagPath == tagPath) continue
            val target = commonTagsDir.resolve(registry).resolve("$normalizedTagPath.json").normalize()
            changes.add(Change(
                file = file,
                line = 0,
                description = "Common tag path: $tagPath -> $normalizedTagPath",
                before = "c:$tagPath",
                after = "c:$normalizedTagPath",
                confidence = Confidence.HIGH,
                ruleId = "res-common-tag-path"
            ))
            incomingByTarget.getOrPut(target) { mutableListOf() }.add(file)
        }

        for ((target, sources) in incomingByTarget) {
            var accumulatorBytes: ByteArray? = workingFiles[target]
            var accumulatorLabel = target.toString()
            var failed = false

            if (accumulatorBytes == null && sources.size == 1) {
                val src = sources.single()
                val srcBytes = workingFiles.getValue(src)
                when (val parsed = parseStrictTagJson(srcBytes, src.toString(), requireValuesArray = false)) {
                    is TagParseResult.Invalid -> {
                        blockers.add("Resource migration refused [res-common-tag-path] $src: ${parsed.reason}")
                        failed = true
                    }
                    is TagParseResult.Valid -> {
                        accumulatorBytes = srcBytes
                    }
                }
            } else {
                for (src in sources) {
                    val srcBytes = workingFiles.getValue(src)
                    val current = accumulatorBytes
                    if (current == null) {
                        when (val parsed = parseStrictTagJson(srcBytes, src.toString(), requireValuesArray = true)) {
                            is TagParseResult.Invalid -> {
                                blockers.add("Resource migration refused [res-common-tag-path] $target: ${parsed.reason}")
                                failed = true
                                break
                            }
                            is TagParseResult.Valid -> {
                                accumulatorBytes = srcBytes
                                accumulatorLabel = src.toString()
                            }
                        }
                    } else {
                        when (val merged = mergeTagJsonStrict(current, srcBytes, accumulatorLabel, src.toString())) {
                            is TagMergeResult.Merged -> {
                                accumulatorBytes = merged.bytes
                                accumulatorLabel = "$accumulatorLabel + $src"
                            }
                            is TagMergeResult.Refused -> {
                                blockers.add("Resource migration refused [res-common-tag-path] $target: ${merged.reason}")
                                failed = true
                                break
                            }
                        }
                    }
                }
            }

            if (!failed && accumulatorBytes != null) {
                workingFiles[target] = accumulatorBytes
                for (src in sources) {
                    workingFiles.remove(src)
                    recordRelocationTarget(relocationTargets, src, target)
                    var parent = src.parent
                    while (parent != null && parent.startsWith(commonTagsDir) && parent != commonTagsDir) {
                        candidatePrunedDirs.add(parent)
                        parent = parent.parent
                    }
                }
            }
        }
    }

    /**
     * Strict RFC-8259 JSON validator (P1-1):
     * - Rejects leading UTF-8 BOM (U+FEFF) so BOM can never bypass duplicate-key detection.
     * - Rejects duplicate keys in any JSON object at any nesting depth (including escaped `\uXXXX` equivalents).
     * - Rejects trailing non-whitespace content after the single root JSON value.
     * Returns `null` when valid, or an explicit refusal reason string when invalid.
     */
    private fun validateStrictRfc8259Json(text: String): String? {
        if (text.startsWith('\uFEFF')) {
            return "leading UTF-8 BOM (U+FEFF) is forbidden by RFC-8259"
        }
        var pos = 0
        val len = text.length

        fun skipWs() {
            while (pos < len && text[pos] in charArrayOf(' ', '\t', '\r', '\n')) pos++
        }

        fun readString(): Pair<String?, String?> {
            skipWs()
            if (pos >= len || text[pos] != '"') return null to "expected JSON string"
            pos++
            val sb = StringBuilder()
            while (pos < len) {
                val ch = text[pos++]
                when {
                    ch == '"' -> return sb.toString() to null
                    ch == '\\' -> {
                        if (pos >= len) return null to "unterminated escape in JSON string"
                        when (val esc = text[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > len) return null to "truncated \\u escape in JSON string"
                                val hex = text.substring(pos, pos + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                    return null to "invalid \\u escape in JSON string"
                                }
                                val code = hex.toInt(16)
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null to "invalid escape '\\$esc' in JSON string"
                        }
                    }
                    ch.code < 0x20 -> return null to "unescaped control character in JSON string"
                    else -> sb.append(ch)
                }
            }
            return null to "unterminated JSON string"
        }

        fun readNumber(): String? {
            if (pos < len && text[pos] == '-') pos++
            if (pos >= len) return "invalid JSON number"
            if (text[pos] == '0') {
                pos++
            } else if (text[pos] in '1'..'9') {
                while (pos < len && text[pos] in '0'..'9') pos++
            } else {
                return "invalid JSON number"
            }
            if (pos < len && text[pos] == '.') {
                pos++
                if (pos >= len || text[pos] !in '0'..'9') return "invalid fractional JSON number"
                while (pos < len && text[pos] in '0'..'9') pos++
            }
            if (pos < len && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (pos < len && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= len || text[pos] !in '0'..'9') return "invalid exponent in JSON number"
                while (pos < len && text[pos] in '0'..'9') pos++
            }
            return null
        }

        fun scanValue(): String? {
            skipWs()
            if (pos >= len) return "unexpected end of JSON"
            return when (text[pos]) {
                '{' -> {
                    pos++
                    val seen = hashSetOf<String>()
                    skipWs()
                    if (pos < len && text[pos] == '}') {
                        pos++
                        return null
                    }
                    while (pos < len) {
                        val (key, strErr) = readString()
                        if (strErr != null || key == null) return strErr ?: "malformed JSON object key"
                        if (!seen.add(key)) return "duplicate key '$key'"
                        skipWs()
                        if (pos >= len || text[pos] != ':') return "expected ':' after JSON object key '$key'"
                        pos++
                        scanValue()?.let { return it }
                        skipWs()
                        if (pos >= len) return "unterminated JSON object"
                        if (text[pos] == ',') {
                            pos++
                            continue
                        }
                        if (text[pos] == '}') {
                            pos++
                            return null
                        }
                        return "expected ',' or '}' in JSON object"
                    }
                    "unterminated JSON object"
                }
                '[' -> {
                    pos++
                    skipWs()
                    if (pos < len && text[pos] == ']') {
                        pos++
                        return null
                    }
                    while (pos < len) {
                        scanValue()?.let { return it }
                        skipWs()
                        if (pos >= len) return "unterminated JSON array"
                        if (text[pos] == ',') {
                            pos++
                            continue
                        }
                        if (text[pos] == ']') {
                            pos++
                            return null
                        }
                        return "expected ',' or ']' in JSON array"
                    }
                    "unterminated JSON array"
                }
                '"' -> readString().second
                't' -> if (text.startsWith("true", pos)) { pos += 4; null } else "invalid JSON literal"
                'f' -> if (text.startsWith("false", pos)) { pos += 5; null } else "invalid JSON literal"
                'n' -> if (text.startsWith("null", pos)) { pos += 4; null } else "invalid JSON literal"
                '-', in '0'..'9' -> readNumber()
                else -> "unexpected token '${text[pos]}' in JSON"
            }
        }

        scanValue()?.let { return it }
        skipWs()
        if (pos != len) {
            return "trailing content after root JSON value"
        }
        return null
    }

    private fun parseStrictTagJson(
        bytes: ByteArray,
        label: String,
        requireValuesArray: Boolean = true
    ): TagParseResult {
        val text = decodeUtf8Strict(bytes)
            ?: return TagParseResult.Invalid("malformed UTF-8 in tag JSON $label")
        validateStrictRfc8259Json(text)?.let { reason ->
            return TagParseResult.Invalid("malformed tag JSON ($reason) in $label")
        }
        val element = parseResourceJson(text)
            ?: return TagParseResult.Invalid("malformed tag JSON in $label")
        val root = element as? JsonObject
            ?: return TagParseResult.Invalid("tag JSON root must be an object in $label")

        val replaceElement = root["replace"]
        val explicitReplace: Boolean? = if (replaceElement == null) {
            null
        } else {
            val primitive = replaceElement as? JsonPrimitive
            if (primitive == null || primitive.isString || primitive.booleanOrNull == null) {
                return TagParseResult.Invalid("tag JSON 'replace' must be a boolean in $label")
            }
            primitive.booleanOrNull!!
        }

        val valuesElement = root["values"]
        val values: List<JsonElement> = if (valuesElement == null) {
            if (!requireValuesArray && root["remove"] is JsonArray) {
                emptyList()
            } else {
                return TagParseResult.Invalid("tag JSON missing required 'values' array in $label")
            }
        } else {
            val array = valuesElement as? JsonArray
                ?: return TagParseResult.Invalid("tag JSON 'values' must be an array in $label")
            for (entry in array) {
                val validEntry = (entry is JsonPrimitive && entry.isString) || entry is JsonObject
                if (!validEntry) {
                    return TagParseResult.Invalid("tag JSON 'values' contains non-string/non-object entry in $label")
                }
            }
            array.toList()
        }

        val extraKeys = root.keys - setOf("values", "replace")
        return TagParseResult.Valid(
            values = values,
            explicitReplace = explicitReplace,
            effectiveReplace = explicitReplace ?: false,
            extraKeys = extraKeys
        )
    }

    private fun mergeTagJsonStrict(
        existingBytes: ByteArray,
        incomingBytes: ByteArray,
        existingLabel: String,
        incomingLabel: String
    ): TagMergeResult {
        val existing = when (val parsed = parseStrictTagJson(existingBytes, existingLabel, requireValuesArray = true)) {
            is TagParseResult.Invalid -> return TagMergeResult.Refused(parsed.reason)
            is TagParseResult.Valid -> parsed
        }
        val incoming = when (val parsed = parseStrictTagJson(incomingBytes, incomingLabel, requireValuesArray = true)) {
            is TagParseResult.Invalid -> return TagMergeResult.Refused(parsed.reason)
            is TagParseResult.Valid -> parsed
        }
        if (existing.effectiveReplace != incoming.effectiveReplace) {
            return TagMergeResult.Refused(
                "conflicting 'replace' flags (${existing.effectiveReplace} in $existingLabel vs " +
                    "${incoming.effectiveReplace} in $incomingLabel)"
            )
        }
        if (existingBytes.contentEquals(incomingBytes)) {
            return TagMergeResult.Merged(existingBytes)
        }
        val extraKeys = (existing.extraKeys + incoming.extraKeys).sorted()
        if (extraKeys.isNotEmpty()) {
            return TagMergeResult.Refused(
                "unproven or conflicting non-values key(s) ${extraKeys.joinToString(", ")} while merging " +
                    "$incomingLabel into $existingLabel"
            )
        }
        val mergedValues = linkedSetOf<JsonElement>()
        mergedValues.addAll(existing.values)
        mergedValues.addAll(incoming.values)

        val merged = linkedMapOf<String, JsonElement>()
        if (existing.explicitReplace != null || incoming.explicitReplace != null) {
            merged["replace"] = JsonPrimitive(existing.effectiveReplace)
        }
        merged["values"] = JsonArray(mergedValues.toList())
        val encoded = RESOURCE_JSON.encodeToString(JsonElement.serializer(), JsonObject(merged)) + "\n"
        return TagMergeResult.Merged(encoded.toByteArray(Charsets.UTF_8))
    }

    private fun applyResourceLayout(
        projectDir: Path,
        plan: ResourceLayoutPlan,
        mutationHook: ((Path) -> Unit)? = null
    ) {
        require(plan.accepted) { "Resource layout plan refused: ${plan.blockers.joinToString("; ")}" }

        val normalizedProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { normalizedProjectRoot.toRealPath() }.getOrNull()

        // Pre-verify unchanged inputs before mutating anything on disk
        for ((path, expectedSha) in plan.originalHashes) {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ||
                sha256Hex(Files.readAllBytes(path)) != expectedSha
            ) {
                throw IllegalStateException("Resource changed after preflight planning: $path")
            }
        }
        for (target in plan.writes.keys) {
            if (target !in plan.originalHashes && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalStateException("Target path appeared after preflight planning: $target")
            }
        }

        val createdDirs = mutableListOf<Path>()
        val writtenFiles = mutableListOf<AppliedFileWrite>()
        val deletedFiles = mutableListOf<Pair<Path, ByteArray>>()
        val removedDirs = mutableListOf<Path>()

        fun verifyOwnedPathNow(path: Path) {
            val normalized = path.toAbsolutePath().normalize()
            val pathBlockers = mutableListOf<String>()
            validateAncestorChain(normalized, normalizedProjectRoot, canonicalProjectRoot, normalized.toString(), pathBlockers)
            if (Files.isSymbolicLink(normalized)) {
                pathBlockers.add("Resource migration refused: path $normalized is a symbolic link")
            }
            if (pathBlockers.isNotEmpty()) {
                throw IllegalStateException(pathBlockers.first())
            }
        }

        fun ensureDirTracked(dir: Path) {
            val normalized = dir.toAbsolutePath().normalize()
            verifyOwnedPathNow(normalized)
            val missing = mutableListOf<Path>()
            var cursor: Path? = normalized
            while (cursor != null && !Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                missing.add(cursor)
                cursor = cursor.parent
            }
            for (d in missing.asReversed()) {
                verifyOwnedPathNow(d)
                Files.createDirectory(d)
                createdDirs.add(d)
            }
        }

        try {
            for (dir in plan.createdDirs) {
                ensureDirTracked(dir)
            }
            for ((target, bytes) in plan.writes) {
                ensureDirTracked(target.parent)
                val expectedOriginalSha = plan.originalHashes[target]
                mutationHook?.invoke(target)
                verifyOwnedPathNow(target)
                val writtenSha = sha256Hex(bytes)
                if (expectedOriginalSha == null) {
                    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                        throw IllegalStateException("Refusing to overwrite unexpected target file: $target")
                    }
                    // Register writtenFiles IMMEDIATELY after createLink/move publishes target (before temp cleanup: P1-2)
                    writeNewFileExclusively(target, bytes, prePublishCheck = { verifyOwnedPathNow(target) }) {
                        writtenFiles.add(
                            AppliedFileWrite(
                                path = target,
                                existedBefore = false,
                                previousBytes = null,
                                writtenSha256 = writtenSha
                            )
                        )
                    }
                } else {
                    // Write temp file first, then perform final pre-swap verification immediately before move (P0-2;
                    // shared PhysicalFileIdentity integration deferred until 5a719f8a lands).
                    replaceVerifiedFileAtomically(
                        target = target,
                        expectedSha256 = expectedOriginalSha,
                        bytes = bytes,
                        prePublishCheck = { verifyOwnedPathNow(target) }
                    ) { previousBytes ->
                        writtenFiles.add(
                            AppliedFileWrite(
                                path = target,
                                existedBefore = true,
                                previousBytes = previousBytes,
                                writtenSha256 = writtenSha
                            )
                        )
                    }
                }
            }
            for (src in plan.deletes) {
                val expectedSrcSha = requireNotNull(plan.originalHashes[src]) {
                    "Missing preflight hash for source file scheduled for deletion: $src"
                }
                mutationHook?.invoke(src)
                verifyOwnedPathNow(src)
                // P0-1: Before deleting deduplicated/moved source, verify destination witness still exists & matches expected SHA-256
                plan.deleteWitnesses[src]?.let { (witnessPath, expectedWitnessSha) ->
                    verifyOwnedPathNow(witnessPath)
                    if (!Files.isRegularFile(witnessPath, LinkOption.NOFOLLOW_LINKS) ||
                        sha256Hex(Files.readAllBytes(witnessPath)) != expectedWitnessSha
                    ) {
                        throw IllegalStateException(
                            "Refusing to delete source $src: target witness $witnessPath is missing or modified"
                        )
                    }
                }
                if (!Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) {
                    throw IllegalStateException("Refusing to delete missing or non-regular source file: $src")
                }
                val currentBytes = Files.readAllBytes(src)
                if (sha256Hex(currentBytes) != expectedSrcSha) {
                    throw IllegalStateException("Refusing to delete source modified after preflight: $src")
                }
                verifyOwnedPathNow(src)
                Files.delete(src)
                deletedFiles.add(src to currentBytes)
            }
            for (dir in plan.prunedDirs) {
                if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                    verifyOwnedPathNow(dir)
                    val empty = Files.list(dir).use { !it.findFirst().isPresent }
                    if (empty) {
                        Files.delete(dir)
                        removedDirs.add(dir)
                    }
                }
            }
        } catch (failure: Exception) {
            var rollbackFailure: Throwable? = null
            fun recordRollbackError(error: Throwable) {
                if (rollbackFailure == null) rollbackFailure = error else rollbackFailure!!.addSuppressed(error)
            }

            for (dir in removedDirs.asReversed()) {
                runCatching {
                    verifyOwnedPathNow(dir)
                    if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
                        Files.createDirectory(dir)
                    }
                }.onFailure(::recordRollbackError)
            }
            for ((path, prevBytes) in deletedFiles.asReversed()) {
                runCatching {
                    createOwnedDirectories(path.parent, normalizedProjectRoot, canonicalProjectRoot)
                    verifyOwnedPathNow(path)
                    if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                        throw IllegalStateException(
                            "Rollback refused to overwrite foreign file at deleted source path: $path"
                        )
                    }
                    writeNewFileExclusively(path, prevBytes, prePublishCheck = { verifyOwnedPathNow(path) })
                }.onFailure(::recordRollbackError)
            }
            for (write in writtenFiles.asReversed()) {
                runCatching {
                    verifyOwnedPathNow(write.path)
                    if (write.existedBefore) {
                        // Write temp file first, then verify writtenSha256 immediately before restoring previousBytes (P0-2)
                        replaceVerifiedFileAtomically(
                            target = write.path,
                            expectedSha256 = write.writtenSha256,
                            bytes = requireNotNull(write.previousBytes),
                            mismatchMessagePrefix = "Rollback refused to modify foreign content",
                            prePublishCheck = { verifyOwnedPathNow(write.path) }
                        )
                    } else {
                        if (!Files.isRegularFile(write.path, LinkOption.NOFOLLOW_LINKS)) {
                            throw IllegalStateException(
                                "Rollback refused: written target is missing or non-regular: ${write.path}"
                            )
                        }
                        val currentSha = sha256Hex(Files.readAllBytes(write.path))
                        if (currentSha != write.writtenSha256) {
                            throw IllegalStateException(
                                "Rollback refused to modify foreign content at ${write.path} " +
                                    "(expected ${write.writtenSha256}, found $currentSha)"
                            )
                        }
                        verifyOwnedPathNow(write.path)
                        Files.delete(write.path)
                    }
                }.onFailure(::recordRollbackError)
            }
            for (dir in createdDirs.asReversed()) {
                runCatching {
                    if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                        verifyOwnedPathNow(dir)
                        val empty = Files.list(dir).use { !it.findFirst().isPresent }
                        if (empty) Files.delete(dir)
                    }
                }.onFailure(::recordRollbackError)
            }

            val rbError = rollbackFailure
            if (rbError != null) {
                failure.addSuppressed(rbError)
                throw failure
            }
            throw ResourceLayoutRolledBackException(
                "Resource layout migration failed and rolled back cleanly: ${failure.message}",
                failure
            )
        }
    }

    private fun writeNewFileExclusively(
        target: Path,
        bytes: ByteArray,
        prePublishCheck: (() -> Unit)? = null,
        onPublished: (() -> Unit)? = null
    ) {
        prePublishCheck?.invoke()
        val temp = Files.createTempFile(target.parent, ".${target.fileName}.", ".modporter.tmp")
        try {
            Files.write(temp, bytes)
            prePublishCheck?.invoke()
            try {
                Files.createLink(target, temp)
            } catch (_: UnsupportedOperationException) {
                Files.move(temp, target)
            }
            // Record publication BEFORE temp cleanup so cleanup errors still roll back the published target (P1-2)
            onPublished?.invoke()
            afterTempPublishHook?.invoke(target)
        } finally {
            // P0-2 (task-10605): Revalidate owned ancestor chain right before deleting temp file so
            // post-publish ancestor replacement can never redirect Files.deleteIfExists(temp) outside root.
            prePublishCheck?.invoke()
            Files.deleteIfExists(temp)
        }
    }

    private fun replaceVerifiedFileAtomically(
        target: Path,
        expectedSha256: String,
        bytes: ByteArray,
        mismatchMessagePrefix: String = "Refusing to overwrite target modified after preflight",
        prePublishCheck: (() -> Unit)? = null,
        onPublished: ((ByteArray) -> Unit)? = null
    ) {
        prePublishCheck?.invoke()
        // Write full payload to temp file BEFORE the final verification to minimize check-then-act window (P0-2)
        val temp = Files.createTempFile(target.parent, ".${target.fileName}.", ".modporter.tmp")
        try {
            Files.write(temp, bytes)
            prePublishCheck?.invoke()
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalStateException("$mismatchMessagePrefix (missing or non-regular): $target")
            }
            val currentBytes = Files.readAllBytes(target)
            val currentSha = sha256Hex(currentBytes)
            if (currentSha != expectedSha256) {
                throw IllegalStateException(
                    "$mismatchMessagePrefix at $target (expected $expectedSha256, found $currentSha)"
                )
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
            onPublished?.invoke(currentBytes)
            afterTempPublishHook?.invoke(target)
        } finally {
            // P0-2 (task-10605): Revalidate owned ancestor chain right before temp cleanup.
            prePublishCheck?.invoke()
            Files.deleteIfExists(temp)
        }
    }

    private fun decodeUtf8Strict(bytes: ByteArray): String? =
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun findResourceDirs(projectDir: Path): List<Path> {
        val dirs = mutableListOf<Path>()
        val mainResources = projectDir.resolve("src/main/resources")
        if (Files.exists(mainResources, LinkOption.NOFOLLOW_LINKS)) dirs.add(mainResources)
        val genResources = projectDir.resolve("src/generated/resources")
        if (Files.exists(genResources, LinkOption.NOFOLLOW_LINKS)) dirs.add(genResources)
        // Every other source set with resources (game-test mods such as src/bucketTest) ships the
        // same mod metadata and data packs, which the loader reads with the 1.21 layout.
        val src = projectDir.resolve("src")
        if (Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)) {
            runCatching {
                Files.list(src).use { sets ->
                    sets.filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(it) }
                        .map { it.resolve("resources") }
                        .filter {
                            Files.exists(it, LinkOption.NOFOLLOW_LINKS) &&
                                it !in dirs &&
                                it.parent.fileName.toString() != "references"
                        }
                        .sorted()
                        .forEach { dirs.add(it) }
                }
            }
        }
        // Discover custom resource roots configured via sourceSets.main.resources.srcDirs (e.g. `resources/`).
        for (buildFile in listOf("build.gradle", "build.gradle.kts")) {
            val script = projectDir.resolve(buildFile)
            if (!Files.isRegularFile(script, LinkOption.NOFOLLOW_LINKS)) continue
            val text = runCatching { script.readText() }.getOrDefault("")
            Regex("""sourceSets\.main\.resources\.srcDirs\s*(?:\+=|=)\s*['"]([^'"]+)['"]""")
                .findAll(text)
                .forEach { m ->
                    val candidate = projectDir.resolve(m.groupValues[1]).normalize()
                    if (candidate.startsWith(projectDir.normalize()) &&
                        Files.exists(candidate, LinkOption.NOFOLLOW_LINKS) &&
                        candidate !in dirs
                    ) {
                        dirs.add(candidate)
                    }
                }
        }
        val topResources = projectDir.resolve("resources")
        if ((Files.isDirectory(topResources, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(topResources)) &&
            topResources !in dirs &&
            (Files.isSymbolicLink(topResources) ||
                topResources.resolve("META-INF/mods.toml").exists() ||
                topResources.resolve("META-INF/neoforge.mods.toml").exists() ||
                topResources.resolve("pack.mcmeta").exists())
        ) {
            dirs.add(topResources)
        }
        return dirs
    }

    /**
     * Append optional tool credits to migrated template mods.toml files (rename and content
     * migration are preflighted and applied transactionally in [planResourceLayout]).
     */
    private fun migrateTemplateFiles(
        projectDir: Path,
        templateDirs: List<Path>,
        layoutPlan: ResourceLayoutPlan,
        changes: MutableList<Change>,
        dryRun: Boolean
    ) {
        if (!addToolCredit) return
        for (templateDir in templateDirs) {
            val modsToml = templateDir.resolve("META-INF/mods.toml").toAbsolutePath().normalize()
            val target = templateDir.resolve("META-INF/neoforge.mods.toml").toAbsolutePath().normalize()
            val virtualTarget = if (dryRun) layoutPlan.writes[target]?.let(::decodeUtf8Strict) else null
            when {
                virtualTarget != null -> appendToolCredit(target, projectDir, changes, dryRun, virtualTarget)
                Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) ->
                    appendToolCredit(target, projectDir, changes, dryRun)
                Files.isRegularFile(modsToml, LinkOption.NOFOLLOW_LINKS) ->
                    appendToolCredit(modsToml, projectDir, changes, dryRun)
            }
        }
    }

    /**
     * Fix Groovy template variable references in template mods.toml content.
     * e.g., ${forge_version_range} -> ${neoforge_version_range}
     *        ${forge_version} -> ${neo_forge_version}
     */
    private fun transformTemplateVariablesContent(rawContent: String): String {
        var content = rawContent
        content = content.replace("\${forge_version_range}", "\${neoforge_version_range}")
        content = content.replace("\${forge_version}", "\${neo_forge_version}")
        return content
    }

    /**
     * Full mods.toml → neoforge.mods.toml content transformation.
     *
     * Changes applied:
     * 1. loaderVersion: [47,) → [1,)
     * 2. modId="forge" → modId="neoforge" in dependencies
     * 3. mandatory=true → type="required", mandatory=false → type="optional"
     * 4. Forge dependency versionRange → [21.1,)
     * 5. Minecraft dependency versionRange → [1.21.1,1.22)
     * 6. Remove displayTest field
     * 7. Remove clientSideOnly field
     */
    internal fun transformModsToml(file: Path) {
        file.writeText(transformModsTomlContent(file.readText()))
    }

    private fun transformModsTomlContent(rawContent: String): String {
        var content = rawContent

        // 1. Update loader version range: [47,) or similar Forge ranges → [1,) (official NeoForge MDK value)
        content = content.replace(
            Regex("""loaderVersion\s*=\s*"\[[\d,.]+\)""""),
            """loaderVersion="[1,)""""
        )

        // 2. Update Forge dependency modId to NeoForge inside dependency tables.

        // 3. Replace mandatory=true/false with type="required"/"optional".
        // Some Forge mods already carry a NeoForge-style type field; in that case mandatory
        // must be removed instead of converted, otherwise the TOML table has duplicate keys.
        content = migrateMandatoryFields(content)

        // 4. Update NeoForge dependency versionRange
        // 5. Update Minecraft dependency versionRange
        content = updateDependencyBlocks(content)

        // 6. Remove displayTest line (removed in NeoForge)
        content = content.replace(
            Regex("""^\s*displayTest\s*=\s*"[^"]*"\s*$""", RegexOption.MULTILINE),
            ""
        )

        // 7. Remove clientSideOnly line (removed in NeoForge)
        content = content.replace(
            Regex("""^\s*clientSideOnly\s*=\s*(true|false)\s*$""", RegexOption.MULTILINE),
            ""
        )

        // 8. Fix Groovy template variable references
        content = content.replace("\${forge_version_range}", "\${neoforge_version_range}")
        content = content.replace("\${forge_version}", "\${neo_forge_version}")

        // Clean up any double blank lines left from removals
        content = content.replace(Regex("""\n{3,}"""), "\n\n")

        return content
    }

    private fun appendToolCredit(
        file: Path,
        projectDir: Path,
        changes: MutableList<Change>,
        dryRun: Boolean,
        virtualContent: String? = null
    ) {
        val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
        val before = virtualContent ?: file.readText()
        val after = appendToolCreditToModsToml(before)
        if (after == before) return
        changes.add(Change(
            file = file,
            line = 0,
            description = "Append ModPorter tool credit to mod metadata",
            before = "credits",
            after = toolCreditText(),
            confidence = Confidence.HIGH,
            ruleId = "res-tool-credit"
        ))
        if (!dryRun) {
            writeOwnedResourceText(file, after, lexicalProjectRoot, canonicalProjectRoot)
        }
    }

    internal fun appendToolCreditToModsToml(content: String): String {
        val credit = toolCreditText()
        if (content.contains(toolCreditUrl) || content.contains("Ported with $toolCreditName")) return content

        val simpleCredits = Regex("""(?m)^([ \t]*credits\s*=\s*")([^"\r\n]*)(".*)$""")
        simpleCredits.find(content)?.let { match ->
            val current = match.groupValues[2].trim()
            val separator = if (current.isBlank()) "" else "; "
            val replacement = "${match.groupValues[1]}${current}${separator}${escapeTomlBasicString(credit)}${match.groupValues[3]}"
            return content.substring(0, match.range.first) + replacement + content.substring(match.range.last + 1)
        }

        val literalCredits = Regex(
            """^([ \t]*credits\s*=\s*''')(.*?)('''[ \t]*(?:#.*)?$)""",
            setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL)
        )
        literalCredits.find(content)?.let { match ->
            val current = match.groupValues[2].trim()
            val separator = if (current.isBlank()) "" else "; "
            val replacement = "${match.groupValues[1]}${current}${separator}$credit${match.groupValues[3]}"
            return content.substring(0, match.range.first) + replacement + content.substring(match.range.last + 1)
        }

        val modsHeader = Regex("""(?m)^[ \t]*\[\[\s*mods\s*]][ \t]*(?:#.*)?$""").find(content)
            ?: return content
        val nextTable = Regex("""(?m)^[ \t]*\[\[""")
            .find(content, modsHeader.range.last + 1)
            ?.range
            ?.first
            ?: content.length
        val modBlock = content.substring(modsHeader.range.first, nextTable)
        val insertRelative = Regex("""(?m)^[ \t]*(?:authors|description)\s*=""")
            .find(modBlock)
            ?.range
            ?.first
            ?: modBlock.length
        val indent = Regex("""(?m)^([ \t]*)modId\s*=""")
            .find(modBlock)
            ?.groupValues
            ?.get(1)
            ?: ""
        val insertAt = modsHeader.range.first + insertRelative
        val prefix = content.substring(0, insertAt)
        val suffix = content.substring(insertAt)
        val newlineBefore = if (prefix.endsWith("\n") || prefix.isEmpty()) "" else "\n"
        val newlineAfter = if (suffix.startsWith("\n") || suffix.isEmpty()) "" else "\n"
        return prefix + newlineBefore + indent + "credits=\"${escapeTomlBasicString(credit)}\"" + "\n" + newlineAfter + suffix
    }

    private fun toolCreditText(): String = "Ported with $toolCreditName: $toolCreditUrl"

    private fun escapeTomlBasicString(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun migrateCustomEnchantmentData(projectDir: Path, changes: MutableList<Change>, errors: MutableList<String>) {
        val srcDir = projectDir.resolve("src/main/java")
        if (!srcDir.exists()) return

        val javaSources = srcDir.toFile().walkTopDown()
            .filter { it.isFile && it.extension == "java" }
            .map { it.toPath() to readJavaSourceText(it.toPath()) }
            .toList()
        if (javaSources.isEmpty()) return

        val modIds = detectJavaModIds(javaSources)
        val enchantmentKeys = linkedSetOf<CustomEnchantmentKey>()
        val keyPattern = Regex(
            """(?:net\.minecraft\.resources\.)?ResourceKey<Enchantment>\s+(\w+)\s*=\s*[\s\S]*?(?:net\.minecraft\.resources\.)?ResourceLocation\.fromNamespaceAndPath\(\s*([^,]+?)\s*,\s*"([^"]+)"\s*\)"""
        )

        for ((_, content) in javaSources) {
            val code = maskJavaComments(content)
            val executableCode = maskJavaCommentsAndLiterals(content)
            val packageName = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")
                .find(code)
                ?.groupValues
                ?.get(1)
                .orEmpty()
            for (match in keyPattern.findAll(code)) {
                val executableSegment = executableCode.substring(match.range.first, match.range.last + 1)
                if (!executableSegment.contains("ResourceKey") ||
                    !executableSegment.contains("Enchantment") ||
                    !executableSegment.contains("ResourceLocation") ||
                    !executableSegment.contains("fromNamespaceAndPath")
                ) {
                    continue
                }
                val modId = resolveModIdExpression(
                    match.groupValues[2],
                    modIds,
                    code,
                    match.range.first,
                    packageName
                ) ?: continue
                enchantmentKeys.add(CustomEnchantmentKey(modId, match.groupValues[3]))
            }
        }

        if (enchantmentKeys.isEmpty()) return

        for (key in enchantmentKeys) {
            if (customEnchantmentDataExists(projectDir, key)) continue

            changes.add(Change(
                file = projectDir.resolve("src/generated/resources/data/${key.modId}/enchantment/${key.name}.json"),
                line = 0,
                description = "Require source-derived data-driven custom enchantment '${key.modId}:${key.name}'",
                before = "(missing)",
                after = "data/${key.modId}/enchantment/${key.name}.json",
                confidence = Confidence.HIGH,
                ruleId = "res-custom-enchantment-data"
            ))
            errors.add("Missing source-derived data-driven custom enchantment JSON for '${key.modId}:${key.name}'")
        }
    }

    private fun customEnchantmentDataExists(projectDir: Path, key: CustomEnchantmentKey): Boolean =
        listOf(
            projectDir.resolve("src/main/resources"),
            projectDir.resolve("src/generated/resources")
        ).any { root -> root.resolve("data/${key.modId}/enchantment/${key.name}.json").exists() }

    private fun isSafeResourcePathSegmentSequence(namespace: String, path: String): Boolean {
        if (namespace.isBlank() || namespace in setOf(".", "..") || namespace.contains('/') || namespace.contains('\\')) {
            return false
        }
        val segments = path.split('/')
        return segments.isNotEmpty() && segments.all { it.isNotBlank() && it != "." && it != ".." && !it.contains('\\') }
    }

    private fun generateMissingSourceDefinedBlockTags(
        projectDir: Path,
        resourceDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean,
        postLayoutDataFiles: Map<Path, Map<Path, ByteArray>>? = null
    ) {
        try {
            val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
            val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
            val javaSources = collectJavaSourceInfos(projectDir)
            if (javaSources.isEmpty()) return
            val ownedNamespaces = detectJavaModIds(javaSources.map { it.file to it.content })
                .values
                .toSet()
            if (ownedNamespaces.isEmpty()) return

            val blockTags = collectSourceDefinedBlockTags(javaSources)
                .filter { it.namespace in ownedNamespaces }
                .toSet()
            for (tag in blockTags) {
                if (!isSafeResourcePathSegmentSequence(tag.namespace, tag.path)) {
                    errors.add(
                        "Resource migration refused [res-source-defined-block-tag]: unsafe path segments in " +
                            "source-defined block tag '${tag.namespace}:${tag.path}'"
                    )
                    continue
                }
                if (sourceDefinedBlockTagExists(projectDir, tag, postLayoutDataFiles)) continue
                val target = resourceDir.resolve("data/${tag.namespace}/tags/block/${tag.path}.json")
                val pathBlockers = mutableListOf<String>()
                validateAncestorChain(target, lexicalProjectRoot, canonicalProjectRoot, target.toString(), pathBlockers)
                if (pathBlockers.isNotEmpty()) {
                    errors.addAll(pathBlockers)
                    continue
                }
                changes.add(Change(
                    file = target,
                    line = 0,
                    description = "Create empty data pack definition for source-defined block tag '${tag.namespace}:${tag.path}'",
                    before = "(missing)",
                    after = "data/${tag.namespace}/tags/block/${tag.path}.json",
                    confidence = Confidence.HIGH,
                    ruleId = "res-source-defined-block-tag"
                ))
                if (!dryRun) {
                    writeOwnedResourceText(target, emptyTagJson(), lexicalProjectRoot, canonicalProjectRoot, createParents = true)
                }
            }
        } catch (e: Exception) {
            errors.add("Failed to generate source-defined block tag resources: ${e.message}")
        }
    }

    private fun collectSourceDefinedBlockTags(javaSources: List<JavaSourceInfo>): Set<SourceDefinedBlockTag> {
        val tags = linkedSetOf<SourceDefinedBlockTag>()
        val literalPairPatterns = listOf(
            Regex("""\b(?:[A-Za-z_$][\w$]*\.)?(?:modBlockTag|blockTag)\s*\(\s*"([a-z0-9_.-]+)"\s*,\s*"([a-z0-9_./-]+)"\s*\)"""),
            Regex("""\bBlockTags\.create\s*\(\s*(?:ResourceLocation|net\.minecraft\.resources\.ResourceLocation)\.fromNamespaceAndPath\s*\(\s*"([a-z0-9_.-]+)"\s*,\s*"([a-z0-9_./-]+)"\s*\)\s*\)"""),
            Regex("""\bTagKey\.create\s*\(\s*(?:Registries|net\.minecraft\.core\.registries\.Registries)\.BLOCK\s*,\s*(?:ResourceLocation|net\.minecraft\.resources\.ResourceLocation)\.fromNamespaceAndPath\s*\(\s*"([a-z0-9_.-]+)"\s*,\s*"([a-z0-9_./-]+)"\s*\)\s*\)""")
        )
        for (source in javaSources) {
            val executableCode = source.executableCode
            if (!executableCode.contains("BlockTag") &&
                !executableCode.contains("BlockTags.create") &&
                !executableCode.contains("Registries.BLOCK")) {
                continue
            }
            for (pattern in literalPairPatterns) {
                pattern.findAll(source.code).forEach { match ->
                    val executableSegment = executableCode.substring(match.range.first, match.range.last + 1)
                    if (!executableSegment.contains("BlockTag") &&
                        !executableSegment.contains("BlockTags.create") &&
                        !executableSegment.contains("Registries.BLOCK")) {
                        return@forEach
                    }
                    val path = match.groupValues[2].trim('/')
                    if (path.isNotBlank()) {
                        tags += SourceDefinedBlockTag(match.groupValues[1], path)
                    }
                }
            }
        }
        return tags
    }

    private fun sourceDefinedBlockTagExists(
        projectDir: Path,
        tag: SourceDefinedBlockTag,
        postLayoutDataFiles: Map<Path, Map<Path, ByteArray>>? = null
    ): Boolean =
        listOf(
            projectDir.resolve("src/main/resources"),
            projectDir.resolve("src/generated/resources")
        ).any { root ->
            val dataRoot = root.resolve("data").toAbsolutePath().normalize()
            val target = root.resolve("data/${tag.namespace}/tags/block/${tag.path}.json").toAbsolutePath().normalize()
            val planned = postLayoutDataFiles?.get(dataRoot)
            if (planned != null) {
                target in planned
            } else {
                Files.exists(target, LinkOption.NOFOLLOW_LINKS)
            }
        }

    private fun emptyTagJson(): String = "{\n    \"values\": []\n}\n"

    private data class SourceDefinedBlockTag(val namespace: String, val path: String)

    private fun generateMissingLiquidBlockAssets(
        projectDir: Path,
        resourceDirs: List<Path>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        if (resourceDirs.isEmpty()) return
        try {
            val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
            val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
            val liquidBlocks = collectRegisteredLiquidBlocks(projectDir)
            if (liquidBlocks.isEmpty()) return

            val targetRoot = resourceDirs.firstOrNull { Files.isDirectory(it.resolve("assets"), LinkOption.NOFOLLOW_LINKS) }
                ?: resourceDirs.first()
            for (block in liquidBlocks) {
                if (!isSafeResourcePathSegmentSequence(block.namespace, block.path)) {
                    errors.add(
                        "Resource migration refused [res-liquid-blockstate-level-variants]: unsafe path segments in " +
                            "registered LiquidBlock '${block.namespace}:${block.path}'"
                    )
                    continue
                }
                val blockstateRelative = "assets/${block.namespace}/blockstates/${block.path}.json"
                val modelRelative = "assets/${block.namespace}/models/block/${block.path}.json"
                val existingBlockstate = resourceDirs
                    .map { it.resolve(blockstateRelative) }
                    .firstOrNull { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                val blockstateFile = existingBlockstate ?: targetRoot.resolve(blockstateRelative)
                if (existingBlockstate == null) {
                    if (!dryRun) {
                        writeOwnedResourceText(
                            blockstateFile,
                            liquidBlockStateJson(block.namespace, block.path),
                            lexicalProjectRoot,
                            canonicalProjectRoot,
                            createParents = true
                        )
                    }
                    changes.add(Change(
                        file = blockstateFile,
                        line = 0,
                        description = "Create LiquidBlock blockstate level variants for '${block.namespace}:${block.path}'",
                        before = "(missing blockstate)",
                        after = blockstateRelative,
                        confidence = Confidence.HIGH,
                        ruleId = "res-liquid-blockstate-level-variants"
                    ))
                } else {
                    val original = blockstateFile.readText()
                    val migrated = addLiquidBlockStateLevelVariants(original, block.namespace, block.path)
                    if (migrated != null && migrated != original) {
                        if (!dryRun) {
                            writeOwnedResourceText(blockstateFile, migrated, lexicalProjectRoot, canonicalProjectRoot)
                        }
                        changes.add(Change(
                            file = blockstateFile,
                            line = 0,
                            description = "Complete LiquidBlock blockstate level variants for '${block.namespace}:${block.path}'",
                            before = "missing level variants",
                            after = "level=0..15",
                            confidence = Confidence.HIGH,
                            ruleId = "res-liquid-blockstate-level-variants"
                        ))
                    }
                }

                val existingModel = resourceDirs
                    .map { it.resolve(modelRelative) }
                    .firstOrNull { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                if (existingModel == null) {
                    val modelFile = targetRoot.resolve(modelRelative)
                    if (!dryRun) {
                        writeOwnedResourceText(
                            modelFile,
                            liquidBlockModelJson(),
                            lexicalProjectRoot,
                            canonicalProjectRoot,
                            createParents = true
                        )
                    }
                    changes.add(Change(
                        file = modelFile,
                        line = 0,
                        description = "Create minimal LiquidBlock model for '${block.namespace}:${block.path}'",
                        before = "(missing block model)",
                        after = modelRelative,
                        confidence = Confidence.HIGH,
                        ruleId = "res-liquid-block-model"
                    ))
                }
            }
        } catch (e: Exception) {
            errors.add("Failed to generate LiquidBlock asset resources: ${e.message}")
        }
    }

    private fun collectRegisteredLiquidBlocks(projectDir: Path): Set<RegisteredLiquidBlock> {
        val javaSources = collectJavaSourceInfos(projectDir)
        if (javaSources.isEmpty()) return emptySet()
        val modIds = detectJavaModIds(javaSources.map { it.file to it.content })
        if (modIds.isEmpty()) return emptySet()

        val blocks = linkedSetOf<RegisteredLiquidBlock>()
        val deferredRegisterPattern = Regex(
            """\b([A-Za-z_$][\w$]*)\s*=\s*(?:(?:[A-Za-z_$][\w$]*\.)*)DeferredRegister\.create\s*\("""
        )
        val registerPattern = Regex("""(?<![A-Za-z0-9_$.])([A-Za-z_$][\w$]*)\.register\s*\(\s*"([a-z0-9_./-]+)"\s*,""")

        for (source in javaSources) {
            if (!source.executableCode.contains("DeferredRegister") ||
                !source.executableCode.contains("LiquidBlock")) {
                continue
            }
            val blockRegistries = linkedMapOf<String, String>()
            for (match in deferredRegisterPattern.findAll(source.code)) {
                val openParen = source.code.indexOf('(', match.range.first)
                val closeParen = findMatchingJavaParen(source.code, openParen)
                if (openParen < 0 || closeParen < 0) continue
                val executableSegment = source.executableCode.substring(match.range.first, closeParen + 1)
                if (!executableSegment.contains("DeferredRegister") ||
                    !executableSegment.contains("create") ||
                    !executableSegment.contains("BLOCK")) {
                    continue
                }
                val args = splitTopLevelJavaArguments(source.code.substring(openParen + 1, closeParen))
                if (args.size < 2 || !isBlockRegistryArgument(args[0])) continue
                val namespace = resolveModIdExpression(
                    args[1],
                    modIds,
                    source.code,
                    match.range.first,
                    source.packageName
                ) ?: continue
                blockRegistries[match.groupValues[1]] = namespace
            }
            if (blockRegistries.isEmpty()) continue

            for (match in registerPattern.findAll(source.code)) {
                val namespace = blockRegistries[match.groupValues[1]] ?: continue
                val openParen = source.code.indexOf('(', match.range.first)
                val closeParen = findMatchingJavaParen(source.code, openParen)
                if (openParen < 0 || closeParen < 0) continue
                val executableSegment = source.executableCode.substring(match.range.first, closeParen + 1)
                if (!executableSegment.contains(".register") ||
                    !executableSegment.contains("new") ||
                    !executableSegment.contains("LiquidBlock")) {
                    continue
                }
                blocks += RegisteredLiquidBlock(namespace, match.groupValues[2].trim('/'))
            }
        }
        return blocks
    }

    private fun isBlockRegistryArgument(argument: String): Boolean {
        val compact = argument.replace(Regex("""\s+"""), "")
        return compact == "Registries.BLOCK" ||
            compact == "BuiltInRegistries.BLOCK" ||
            compact == "net.minecraft.core.registries.Registries.BLOCK" ||
            compact == "net.minecraft.core.registries.BuiltInRegistries.BLOCK"
    }

    private fun addLiquidBlockStateLevelVariants(content: String, namespace: String, path: String): String? {
        val root = parseResourceJson(content) as? JsonObject ?: return null
        val variants = root["variants"] as? JsonObject ?: return null
        val entries = linkedMapOf<String, JsonElement>()
        var changed = false
        for ((key, value) in variants) {
            if (key.isBlank()) {
                changed = true
            } else {
                entries[key] = value
            }
        }
        for (level in 0..15) {
            val key = "level=$level"
            if (entries[key] == null) {
                entries[key] = liquidBlockVariant(namespace, path)
                changed = true
            }
        }
        if (!changed) return content

        val migrated = linkedMapOf<String, JsonElement>()
        for ((key, value) in root) {
            migrated[key] = if (key == "variants") JsonObject(entries) else value
        }
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), JsonObject(migrated)) + "\n"
    }

    private fun liquidBlockStateJson(namespace: String, path: String): String {
        val variants = linkedMapOf<String, JsonElement>()
        for (level in 0..15) {
            variants["level=$level"] = liquidBlockVariant(namespace, path)
        }
        val root = JsonObject(mapOf("variants" to JsonObject(variants)))
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), root) + "\n"
    }

    private fun liquidBlockVariant(namespace: String, path: String): JsonObject =
        JsonObject(mapOf("model" to JsonPrimitive("$namespace:block/$path")))

    private fun liquidBlockModelJson(): String = """
{
  "textures": {
    "particle": "minecraft:block/water_still"
  }
}
""".trimIndent() + "\n"

    private data class RegisteredLiquidBlock(val namespace: String, val path: String)

    private fun generateMissingLightBlockAssets(
        projectDir: Path,
        resourceDirs: List<Path>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        if (resourceDirs.isEmpty()) return
        try {
            val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
            val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
            val lightBlocks = collectRegisteredLightBlocks(projectDir)
            if (lightBlocks.isEmpty()) return

            val targetRoot = resourceDirs.firstOrNull { Files.isDirectory(it.resolve("assets"), LinkOption.NOFOLLOW_LINKS) }
                ?: resourceDirs.first()
            for (block in lightBlocks) {
                if (!isSafeResourcePathSegmentSequence(block.namespace, block.path)) {
                    errors.add(
                        "Resource migration refused [res-light-blockstate-level-variants]: unsafe path segments in " +
                            "registered LightBlock '${block.namespace}:${block.path}'"
                    )
                    continue
                }
                val blockstateRelative = "assets/${block.namespace}/blockstates/${block.path}.json"
                val existingBlockstate = resourceDirs
                    .map { it.resolve(blockstateRelative) }
                    .firstOrNull { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                val blockstateFile = existingBlockstate ?: targetRoot.resolve(blockstateRelative)
                if (existingBlockstate == null) {
                    if (!dryRun) {
                        writeOwnedResourceText(
                            blockstateFile,
                            lightBlockStateJson(),
                            lexicalProjectRoot,
                            canonicalProjectRoot,
                            createParents = true
                        )
                    }
                    changes.add(Change(
                        file = blockstateFile,
                        line = 0,
                        description = "Create LightBlock blockstate level variants for '${block.namespace}:${block.path}'",
                        before = "(missing blockstate)",
                        after = blockstateRelative,
                        confidence = Confidence.HIGH,
                        ruleId = "res-light-blockstate-level-variants"
                    ))
                } else {
                    val original = blockstateFile.readText()
                    val migrated = addLightBlockStateLevelVariants(original)
                    if (migrated != null && migrated != original) {
                        if (!dryRun) {
                            writeOwnedResourceText(blockstateFile, migrated, lexicalProjectRoot, canonicalProjectRoot)
                        }
                        changes.add(Change(
                            file = blockstateFile,
                            line = 0,
                            description = "Complete LightBlock blockstate level variants for '${block.namespace}:${block.path}'",
                            before = "missing level variants",
                            after = "level=0..15",
                            confidence = Confidence.HIGH,
                            ruleId = "res-light-blockstate-level-variants"
                        ))
                    }
                }
            }
        } catch (e: Exception) {
            errors.add("Failed to generate LightBlock asset resources: ${e.message}")
        }
    }

    private fun collectRegisteredLightBlocks(projectDir: Path): Set<RegisteredLightBlock> {
        val javaSources = collectJavaSourceInfos(projectDir)
        if (javaSources.isEmpty()) return emptySet()
        val modIds = detectJavaModIds(javaSources.map { it.file to it.content })
        if (modIds.isEmpty()) return emptySet()
        val sourceIndex = JavaSourceIndex(javaSources)

        val blocks = linkedSetOf<RegisteredLightBlock>()
        val deferredRegisterPattern = Regex(
            """\b([A-Za-z_$][\w$]*)\s*=\s*(?:(?:[A-Za-z_$][\w$]*\.)*)DeferredRegister\.create\s*\("""
        )
        val registerPattern = Regex(
            """(?<![A-Za-z0-9_$.])([A-Za-z_$][\w$]*)\.register\s*\(\s*"([a-z0-9_./-]+)"\s*,\s*(?:(?:\(\)\s*->\s*new\s+([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)?))|([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)?)::new)"""
        )

        for (source in javaSources) {
            if (!source.executableCode.contains("DeferredRegister") ||
                !source.executableCode.contains(".register(")) {
                continue
            }
            val blockRegistries = linkedMapOf<String, String>()
            for (match in deferredRegisterPattern.findAll(source.code)) {
                val openParen = source.code.indexOf('(', match.range.first)
                val closeParen = findMatchingJavaParen(source.code, openParen)
                if (openParen < 0 || closeParen < 0) continue
                val executableSegment = source.executableCode.substring(match.range.first, closeParen + 1)
                if (!executableSegment.contains("DeferredRegister") ||
                    !executableSegment.contains("create") ||
                    !executableSegment.contains("BLOCK")) {
                    continue
                }
                val args = splitTopLevelJavaArguments(source.code.substring(openParen + 1, closeParen))
                if (args.size < 2 || !isBlockRegistryArgument(args[0])) continue
                val namespace = resolveModIdExpression(
                    args[1],
                    modIds,
                    source.code,
                    match.range.first,
                    source.packageName
                ) ?: continue
                blockRegistries[match.groupValues[1]] = namespace
            }
            if (blockRegistries.isEmpty()) continue

            for (match in registerPattern.findAll(source.code)) {
                val namespace = blockRegistries[match.groupValues[1]] ?: continue
                val executableSegment = source.executableCode.substring(match.range.first, match.range.last + 1)
                if (!executableSegment.contains(".register(") ||
                    (!executableSegment.contains("new") && !executableSegment.contains("::new"))) {
                    continue
                }
                val factoryType = match.groupValues[3].ifBlank { match.groupValues[4] }
                if (!javaTypeExtendsLightBlock(factoryType, source, sourceIndex)) continue
                blocks += RegisteredLightBlock(namespace, match.groupValues[2].trim('/'))
            }
        }
        return blocks
    }

    private fun javaTypeExtendsLightBlock(
        reference: String,
        context: JavaSourceInfo,
        index: JavaSourceIndex,
        visited: Set<String> = emptySet()
    ): Boolean {
        val clean = sanitizeJavaTypeReference(reference)
        if (isVanillaLightBlockReference(clean, context, index)) return true
        val source = resolveJavaTypeReference(clean, context, index) ?: return false
        if (source.fqName in visited) return false
        val classBlock = extractJavaClassBlock(source.executableCode, source.simpleName) ?: return false
        val superclass = directSuperclassReference(classBlock, source.simpleName) ?: return false
        return javaTypeExtendsLightBlock(superclass, source, index, visited + source.fqName)
    }

    private fun isVanillaLightBlockReference(
        reference: String,
        context: JavaSourceInfo,
        index: JavaSourceIndex
    ): Boolean {
        val clean = sanitizeJavaTypeReference(reference)
        if (clean == "net.minecraft.world.level.block.LightBlock") return true
        if (clean != "LightBlock") return false
        if (resolveJavaTypeReference(clean, context, index) != null) return false
        return context.imports[clean] == "net.minecraft.world.level.block.LightBlock" ||
            "net.minecraft.world.level.block" in context.wildcardImports
    }

    private fun addLightBlockStateLevelVariants(content: String): String? {
        val root = parseResourceJson(content) as? JsonObject ?: return null
        val variants = root["variants"] as? JsonObject ?: return null
        val entries = linkedMapOf<String, JsonElement>()
        var changed = false
        for ((key, value) in variants) {
            if (key.isBlank()) {
                changed = true
            } else {
                entries[key] = value
            }
        }
        for (level in 0..15) {
            val levelKey = "level=$level"
            if (entries[levelKey] == null) {
                entries[levelKey] = lightBlockVariant(level)
                changed = true
            }
        }
        if (!changed) return content

        val migrated = linkedMapOf<String, JsonElement>()
        for ((key, value) in root) {
            migrated[key] = if (key == "variants") JsonObject(entries) else value
        }
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), JsonObject(migrated)) + "\n"
    }

    private fun lightBlockStateJson(): String {
        val variants = linkedMapOf<String, JsonElement>()
        for (level in 0..15) {
            variants["level=$level"] = lightBlockVariant(level)
        }
        val root = JsonObject(mapOf("variants" to JsonObject(variants)))
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), root) + "\n"
    }

    private fun lightBlockVariant(level: Int): JsonObject =
        JsonObject(mapOf("model" to JsonPrimitive("minecraft:block/light_${level.toString().padStart(2, '0')}")))

    private data class RegisteredLightBlock(val namespace: String, val path: String)

    /** Museum Curator 1.4.3 makes the top-level items list mandatory, including insert-only exhibits. */
    private fun migrateMuseumExhibits(
        projectDir: Path,
        dataDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean,
        blockEntityType: (String) -> String?
    ) {
        val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
        val exhibits = Files.list(dataDir).use { folders ->
            folders.map { it.resolve("museumexhibits") }
                .filter { !Files.isSymbolicLink(it) && Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                .toList()
        }
        for (folder in exhibits) Files.walk(folder).use { paths ->
            paths.filter { !Files.isSymbolicLink(it) && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.extension == "json" }.forEach { file ->
                try {
                    val exhibit = parseResourceJson(file.readText()) as? JsonObject ?: return@forEach
                    if (listOf("collection", "name").any { key ->
                            (exhibit[key] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } != true
                        }) return@forEach
                    val groups = exhibit["insertGroups"] as? JsonArray
                    val addItems = "items" !in exhibit && !groups.isNullOrEmpty() &&
                        groups.all { (it as? JsonObject)?.get("items") is JsonArray }
                    val withItems = if (addItems) JsonObject(exhibit + ("items" to JsonArray(emptyList()))) else exhibit
                    fun normalizeItems(value: JsonElement): JsonElement = if (value is JsonArray) {
                        JsonArray(value.map { migrateMuseumItemComponents(it, blockEntityType) })
                    } else value
                    val updated = JsonObject(withItems.mapValues { (key, value) ->
                        when {
                            key == "items" -> normalizeItems(value)
                            key == "insertGroups" && value is JsonArray -> JsonArray(value.map { group ->
                                if (group !is JsonObject) group else JsonObject(group.mapValues { (nestedKey, nestedValue) ->
                                    when (nestedKey) {
                                        "items" -> normalizeItems(nestedValue)
                                        "relativeTo" -> migrateMuseumItemComponents(nestedValue, blockEntityType)
                                        else -> nestedValue
                                    }
                                })
                            })
                            else -> value
                        }
                    })
                    if (updated == exhibit) return@forEach
                    if (!dryRun) {
                        writeOwnedResourceText(
                            file,
                            RESOURCE_JSON.encodeToString(JsonObject.serializer(), updated) + "\n",
                            lexicalProjectRoot,
                            canonicalProjectRoot
                        )
                    }
                    if (addItems) changes += Change(
                        file = file, line = 1,
                        description = "Supply the required empty items list for a Museum Curator insert-only exhibit",
                        before = "insertGroups only",
                        after = "insertGroups and items: []",
                        confidence = Confidence.HIGH,
                        ruleId = "res-museum-exhibit-items"
                    )
                    if (updated != withItems) changes += Change(
                        file = file, line = 1,
                        description = "Move Museum Curator item filters from legacy NBT to 1.21.1 data components",
                        before = "legacy item tags",
                        after = "typed data component filters",
                        confidence = Confidence.HIGH,
                        ruleId = "res-museum-item-components"
                    )
                } catch (e: Exception) {
                    errors += "Failed to migrate Museum Curator exhibit $file: ${e.message}"
                }
            }
        }
    }

    private fun migrateMuseumItemComponents(value: JsonElement, blockEntityType: (String) -> String?): JsonElement {
        val item = value as? JsonObject ?: return value
        val tags = item["tags"] as? JsonObject ?: return item
        if ("StoredEnchantments" !in tags && "BlockEntityTag" !in tags) return item
        val id = (item["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("A legacy Museum Curator filter needs a literal item id")
        val components = tags.toMutableMap()
        tags["StoredEnchantments"]?.let { legacy ->
            require("minecraft:stored_enchantments" !in tags) { "Conflicting stored enchantment filters for $id" }
            val list = legacy as? JsonArray ?: throw IllegalArgumentException("Stored enchantments must be a list for $id")
            val levels = linkedMapOf<String, JsonElement>()
            for (entry in list) {
                val enchantment = entry as? JsonObject
                val name = (enchantment?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
                val level = (enchantment?.get("lvl") as? JsonPrimitive)?.intOrNull
                require(name != null && name.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) &&
                    level != null && level in 0..255 && name !in levels) { "Unproven stored enchantment filter for $id: $entry" }
                levels[name] = JsonPrimitive(level)
            }
            components.remove("StoredEnchantments")
            components["minecraft:stored_enchantments"] = buildJsonObject { put("levels", JsonObject(levels)) }
        }
        tags["BlockEntityTag"]?.let { legacy ->
            require("minecraft:block_entity_data" !in tags) { "Conflicting block entity filters for $id" }
            val data = legacy as? JsonObject ?: throw IllegalArgumentException("Block entity data must be an object for $id")
            val type = (data["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: blockEntityType(id)
            require(type != null && type.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+"))) {
                "No source block entity registration binds the Museum Curator item $id"
            }
            components.remove("BlockEntityTag")
            components["minecraft:block_entity_data"] = JsonObject(data + ("id" to JsonPrimitive(type)))
        }
        return JsonObject(item + ("tags" to JsonObject(components)))
    }

    private fun migrateBannerPatternDataResources(
        projectDir: Path,
        dataDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        try {
            val main = projectDir.resolve("src/main/resources/data")
            val generated = projectDir.resolve("src/generated/resources/data")
            // The tag provider checks ExistingFileHelper before the generator writes
            // its outputs. Supply synthesized definitions through the authored input
            // pack when that pack is explicitly declared as an existing resource root.
            val fromGeneratedTags = dataDir == generated
            val lookup = if (fromGeneratedTags && main.parent.isDirectory()) {
                listOf("build.gradle", "build.gradle.kts").any { name ->
                    val script = projectDir.resolve(name)
                    if (!script.isRegularFile()) return@any false
                    val text = script.readText()
                    val live = com.modporter.platforms.SourceMask.mask(text)
                    Regex("""["']--existing["']\s*,\s*(?:project\.)?file\s*\(\s*["'](?:\./)?src/main/resources/?["']\s*\)""")
                        .findAll(com.modporter.platforms.SourceMask.mask(text, literals = false)).any { match ->
                            Regex("""\bfile\s*\(""").containsMatchIn(live.substring(match.range))
                        }
                }
            } else false
            Files.walk(dataDir).use { paths -> paths
                .filter { !Files.isSymbolicLink(it) && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().replace("\\", "/").contains("/tags/banner_pattern/pattern_item/") }
                .filter { it.toString().endsWith(".json") }
                .forEach { tagFile ->
                    val root = parseResourceJson(tagFile.readText()) as? JsonObject ?: return@forEach
                    val values = root["values"] as? JsonArray ?: return@forEach
                    for (value in values) {
                        val id = (value as? JsonPrimitive)
                            ?.takeIf { it.isString }
                            ?.content
                            ?.takeUnless { it.startsWith("#") }
                            ?: continue
                        val namespace = id.substringBefore(':', missingDelimiterValue = "")
                        val path = id.substringAfter(':', missingDelimiterValue = "")
                        if (namespace.isBlank() || path.isBlank()) continue

                        require(namespace.matches(Regex("[a-z0-9_.-]+")) && namespace !in setOf(".", "..") &&
                            path.split('/').all { it.matches(Regex("[a-z0-9_.-]+")) && it != "." && it != ".." }) {
                            "Invalid banner pattern location '$id'"
                        }
                        val relative = "$namespace/banner_pattern/$path.json"
                        val target = (if (lookup) main else dataDir).resolve(relative)
                        if (target.exists() || (dataDir == main || dataDir == generated) &&
                            (main.resolve(relative).exists() || generated.resolve(relative).exists())) continue

                        val content = bannerPatternJson(namespace, path)
                        changes.add(Change(
                            file = target,
                            line = 1,
                            description = "Create data-driven banner pattern '$id' referenced by pattern item tags",
                            before = "(missing)",
                            after = "data/$namespace/banner_pattern/$path.json",
                            confidence = Confidence.HIGH,
                            ruleId = "res-banner-pattern-data-resource"
                        ))
                        if (!dryRun) {
                            val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
                            val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
                            writeOwnedResourceText(target, content, lexicalProjectRoot, canonicalProjectRoot, createParents = true)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            errors.add("Failed to migrate banner pattern data resources: ${e.message}")
        }
    }

    private fun bannerPatternJson(namespace: String, path: String): String = """
{
  "asset_id": "$namespace:$path",
  "translation_key": "block.minecraft.banner.$namespace.$path"
}
""".trimIndent() + "\n"

    private fun detectJavaModIds(javaSources: List<Pair<Path, String>>): Map<String, String> {
        val ids = mutableMapOf<String, String>()
        for ((_, content) in javaSources) {
            val code = maskJavaComments(content)
            val executableCode = maskJavaCommentsAndLiterals(content)
            val packageName = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")
                .find(code)
                ?.groupValues
                ?.get(1)
                .orEmpty()
            Regex("static\\s+final\\s+String\\s+(MODID|MOD_ID)\\s*=\\s*\"([^\"]+)\"")
                .findAll(code)
                .filter { match ->
                    val executableSegment = executableCode.substring(match.range.first, match.range.last + 1)
                    executableSegment.contains("static") &&
                        executableSegment.contains("final") &&
                        executableSegment.contains("String") &&
                        executableSegment.contains("=")
                }
                .forEach { match ->
                    val ownerClass = javaTypeNameContainingOffset(code, match.range.first)
                        ?: return@forEach
                    ids["$ownerClass.${match.groupValues[1]}"] = match.groupValues[2]
                    if (packageName.isNotBlank()) {
                        ids["$packageName.$ownerClass.${match.groupValues[1]}"] = match.groupValues[2]
                    }
                }
            val typeDeclarations = findJavaTypeDeclarations(code)
            Regex("""@Mod\s*\(\s*"([^"]+)"\s*\)""")
                .findAll(code)
                .forEach { match ->
                    val declaration = typeDeclarations.firstOrNull { declaration ->
                        declaration.kind == "class" &&
                            declaration.start > match.range.last &&
                            executableCode.substring(match.range.last + 1, declaration.start)
                                .none { it == ';' || it == '{' || it == '}' }
                    } ?: return@forEach
                    val executableSegment = executableCode.substring(match.range.first, declaration.openBrace + 1)
                    if (!executableSegment.contains("@Mod") ||
                        !executableSegment.contains("class")) {
                        return@forEach
                    }
                    ids[declaration.name] = match.groupValues[1]
                    if (packageName.isNotBlank()) {
                        ids["$packageName.${declaration.name}"] = match.groupValues[1]
                    }
                }
        }
        return ids
    }

    private data class JavaTypeDeclaration(
        val kind: String,
        val name: String,
        val start: Int,
        val openBrace: Int,
        val closeBrace: Int
    )

    private fun findJavaTypeDeclarations(source: String): List<JavaTypeDeclaration> {
        val executableSource = maskJavaCommentsAndLiterals(source)
        val declarations = mutableListOf<JavaTypeDeclaration>()
        val typePattern = Regex("""\b(class|interface|enum|record)\s+([A-Za-z_$][\w$]*)\b""")
        for (match in typePattern.findAll(executableSource)) {
            val openBrace = executableSource.indexOf('{', match.range.last)
            val closeBrace = if (openBrace >= 0) findMatchingJavaBrace(executableSource, openBrace) else -1
            if (openBrace >= 0 && closeBrace > openBrace) {
                declarations += JavaTypeDeclaration(
                    kind = match.groupValues[1],
                    name = match.groupValues[2],
                    start = match.range.first,
                    openBrace = openBrace,
                    closeBrace = closeBrace
                )
            }
        }
        return declarations
    }

    private fun javaTypeNameContainingOffset(source: String, offset: Int): String? {
        val executableSource = maskJavaCommentsAndLiterals(source)
        var containingType: JavaTypeDeclaration? = null
        for (declaration in findJavaTypeDeclarations(source)) {
            if (offset in declaration.openBrace..declaration.closeBrace &&
                executableSource.substring(declaration.start, declaration.openBrace + 1).contains(declaration.kind)) {
                if (containingType == null || declaration.openBrace > containingType.openBrace) {
                    containingType = declaration
                }
            }
        }
        return containingType?.name
    }

    private fun resolveModIdExpression(
        expression: String,
        modIds: Map<String, String>,
        source: String,
        offset: Int,
        packageName: String
    ): String? {
        val trimmed = expression.trim()
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.trim('"')
        }
        if (trimmed.contains('.')) {
            return modIds[trimmed]
        }
        val owner = javaTypeNameContainingOffset(source, offset) ?: return null
        return modIds["$owner.$trimmed"]
            ?: packageName.takeIf { it.isNotBlank() }?.let { modIds["$it.$owner.$trimmed"] }
    }

    private data class CustomEnchantmentKey(val modId: String, val name: String)

    private fun migrateMandatoryFields(content: String): String {
        val output = mutableListOf<String>()
        val block = mutableListOf<String>()
        var blockIsDependency = false

        fun flushBlock() {
            if (block.isEmpty()) return
            if (!blockIsDependency) {
                output.addAll(block)
                block.clear()
                return
            }
            val hasType = block.any { Regex("""^\s*type\s*=""").containsMatchIn(it) }
            for (line in block) {
                val mandatory = Regex("""^(\s*)mandatory\s*=\s*(true|false).*$""").find(line)
                if (mandatory == null) {
                    output.add(line)
                    continue
                }

                if (!hasType) {
                    val value = if (mandatory.groupValues[2] == "true") "required" else "optional"
                    output.add("${mandatory.groupValues[1]}type=\"$value\"")
                }
            }
            block.clear()
        }

        for (line in content.lines()) {
            if (isTomlTableHeader(line)) {
                flushBlock()
                blockIsDependency = isTomlDependencyArrayHeader(line)
            }
            block.add(line)
        }
        flushBlock()

        return output.joinToString("\n")
    }

    /**
     * Update dependency metadata from fields in the same TOML dependency table.
     */
    private fun updateDependencyBlocks(content: String): String {
        val lines = content.lines().toMutableList()
        var inDependencyBlock = false
        var currentDepModId: String? = null

        for (i in lines.indices) {
            val line = lines[i]

            if (isTomlTableHeader(line)) {
                inDependencyBlock = isTomlDependencyArrayHeader(line)
                currentDepModId = null
            }
            if (!inDependencyBlock) continue

            // Detect dependency modId
            val modIdMatch = Regex("""modId\s*=\s*"([^"]+)"""").find(line)
            if (modIdMatch != null) {
                currentDepModId = if (modIdMatch.groupValues[1] == "forge") "neoforge" else modIdMatch.groupValues[1]
                if (modIdMatch.groupValues[1] == "forge") {
                    lines[i] = line.replace(
                        Regex("""modId\s*=\s*"forge""""),
                        """modId="neoforge""""
                    )
                }
            }

            // Update versionRange based on which dependency we're in
            // Skip lines with template variables (${...}) — they use Groovy expansion
            if (currentDepModId != null && line.contains("versionRange") && !line.contains("\${")) {
                when (currentDepModId) {
                    "neoforge" -> {
                        lines[i] = line.replace(
                            Regex("""versionRange\s*=\s*"[^"]*""""),
                            """versionRange="${targetProfile.loaderRange}""""
                        )
                    }
                    "minecraft" -> {
                        lines[i] = line.replace(
                            Regex("""versionRange\s*=\s*"\[1\.20[^"]*""""),
                            """versionRange="${targetProfile.minecraftRange}""""
                        )
                    }
                    "mysterious_mountain_lib" -> {
                        lines[i] = line.replace(
                            Regex("""versionRange\s*=\s*"[^"]*""""),
                            """versionRange="[1.0.0,)""""
                        )
                    }
                    "terrablender" -> {
                        lines[i] = line.replace(
                            Regex("""versionRange\s*=\s*"[^"]*""""),
                            """versionRange="[4.0.0,)""""
                        )
                    }
                }
            }
        }

        return lines.joinToString("\n")
    }

    private fun isTomlTableHeader(line: String): Boolean {
        return Regex("""^\s*(?:\[\s*[^]\r\n#]+\]|\[\[\s*[^]\r\n#]+\]\])\s*(?:#.*)?$""").matches(line)
    }

    private fun isTomlDependencyArrayHeader(line: String): Boolean =
        Regex("""^\s*\[\[\s*dependencies\.[^]\r\n#]+\]\]\s*(?:#.*)?$""").matches(line)

    /**
     * Split data/forge/ into data/c/ (tags) and data/neoforge/ (everything else) during preflight.
     * In NeoForge 1.21.1, forge: tags moved to the unified c: (common) namespace,
     * while non-tag data (loot modifiers, biome modifiers) uses neoforge: namespace.
     */
    private fun migrateForgeDataDir(
        forgeDataDir: Path,
        resourceDir: Path,
        workingFiles: LinkedHashMap<Path, ByteArray>,
        relocationTargets: MutableMap<Path, Path>,
        symlinkPaths: Set<Path>,
        allExistingDirs: List<Path>,
        changes: MutableList<Change>,
        blockers: MutableList<String>,
        requiredTargetDirs: MutableSet<Path>,
        candidatePrunedDirs: MutableSet<Path>
    ) {
        val forgeSymlinks = symlinkPaths.filter { it == forgeDataDir || it.startsWith(forgeDataDir) }
        if (forgeSymlinks.isNotEmpty()) {
            blockers.add(
                "Resource migration refused [res-forge-namespace] $forgeDataDir: symbolic link input is not admitted (${forgeSymlinks.first()})"
            )
            return
        }

        val tagsDir = forgeDataDir.resolve("tags").normalize()
        val cTagsDir = resourceDir.resolve("data/c/tags").normalize()
        val neoforgeDataDir = resourceDir.resolve("data/neoforge").normalize()

        // Any directories inside data/forge/ planned by folder renames will be moved out and pruned.
        requiredTargetDirs.removeIf { it == forgeDataDir || it.startsWith(forgeDataDir) }
        allExistingDirs.filter { it == forgeDataDir || it.startsWith(forgeDataDir) }.forEach { dir ->
            candidatePrunedDirs.add(dir)
        }

        // Move/merge tags/ -> data/c/tags/
        val forgeTagFiles = workingFiles.keys.filter { it.startsWith(tagsDir) }.sortedBy { it.toString() }
        if (forgeTagFiles.isNotEmpty() || Files.isDirectory(tagsDir, LinkOption.NOFOLLOW_LINKS)) {
            changes.add(Change(
                file = tagsDir, line = 0,
                description = "Migrate data/forge/tags/ -> data/c/tags/ (common tag namespace)",
                before = "data/forge/tags/", after = "data/c/tags/",
                confidence = Confidence.HIGH, ruleId = "res-forge-to-c-tags"
            ))
            requiredTargetDirs.add(cTagsDir)
            for (file in forgeTagFiles) {
                val relative = tagsDir.relativize(file)
                val target = cTagsDir.resolve(relative).normalize()
                val incomingBytes = workingFiles.getValue(file)
                val existingBytes = workingFiles[target]
                val isJson = file.toString().endsWith(".json")

                if (existingBytes == null) {
                    if (isJson) {
                        when (val parsed = parseStrictTagJson(incomingBytes, file.toString(), requireValuesArray = false)) {
                            is TagParseResult.Invalid -> {
                                blockers.add("Resource migration refused [res-forge-to-c-tags] $file: ${parsed.reason}")
                                continue
                            }
                            is TagParseResult.Valid -> Unit
                        }
                    }
                    workingFiles[target] = incomingBytes
                    workingFiles.remove(file)
                    recordRelocationTarget(relocationTargets, file, target)
                } else if (isJson) {
                    when (val merged = mergeTagJsonStrict(existingBytes, incomingBytes, target.toString(), file.toString())) {
                        is TagMergeResult.Merged -> {
                            workingFiles[target] = merged.bytes
                            workingFiles.remove(file)
                            recordRelocationTarget(relocationTargets, file, target)
                        }
                        is TagMergeResult.Refused -> {
                            blockers.add("Resource migration refused [res-forge-to-c-tags] $target: ${merged.reason}")
                        }
                    }
                } else if (existingBytes.contentEquals(incomingBytes)) {
                    workingFiles.remove(file)
                    recordRelocationTarget(relocationTargets, file, target)
                } else {
                    blockers.add(
                        "Resource migration refused [res-forge-to-c-tags] $target: conflicting non-JSON file " +
                            "content between $file and existing $target"
                    )
                }
            }
        }

        // Move remaining non-tag content -> data/neoforge/ (fail closed on differing target)
        val remaining = workingFiles.keys
            .filter { it.startsWith(forgeDataDir) && !it.startsWith(tagsDir) }
            .sortedBy { it.toString() }
        if (remaining.isNotEmpty()) {
            changes.add(Change(
                file = forgeDataDir, line = 0,
                description = "Migrate data/forge/ (non-tags) -> data/neoforge/",
                before = "data/forge/", after = "data/neoforge/",
                confidence = Confidence.HIGH, ruleId = "res-forge-to-neoforge"
            ))
            requiredTargetDirs.add(neoforgeDataDir)
            for (file in remaining) {
                val relative = forgeDataDir.relativize(file)
                val target = neoforgeDataDir.resolve(relative).normalize()
                val incomingBytes = workingFiles.getValue(file)
                val existingBytes = workingFiles[target]
                if (existingBytes == null) {
                    workingFiles[target] = incomingBytes
                    workingFiles.remove(file)
                    recordRelocationTarget(relocationTargets, file, target)
                } else if (existingBytes.contentEquals(incomingBytes)) {
                    workingFiles.remove(file)
                    recordRelocationTarget(relocationTargets, file, target)
                } else {
                    blockers.add(
                        "Resource migration refused [res-forge-to-neoforge] $target: conflicting non-tag content " +
                            "between $file and existing $target"
                    )
                }
            }
        }
    }

    /**
     * Transform JSON data files for NeoForge 1.21.1 compatibility:
     * - Recipe results: "item" key → "id" key
     * - Smelting results: plain string → {"id": "..."} object
     * - Forge conditions: "conditions" → "neoforge:conditions"
     * - Condition types: "forge:" prefix → "neoforge:" prefix
     */
    internal fun transformDataJsonFiles(
        dataDir: Path,
        projectDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean = false,
        virtualDataFiles: Map<Path, ByteArray>? = null
    ) {
        val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { projectDir.toRealPath() }.getOrNull()
        val normalizedDataDir = dataDir.toAbsolutePath().normalize()
        fun ownsDataFile(file: Path, category: String): Boolean {
            val lexical = file.toAbsolutePath().normalize()
            val relative = normalizedDataDir.relativize(lexical)
            if (relative.nameCount < 3 || relative.getName(1).toString() != category) return false
            if (virtualDataFiles != null) {
                return lexical.startsWith(lexicalProjectRoot)
            }
            return canonicalProjectRoot != null &&
                Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                runCatching {
                    val real = file.toRealPath()
                    lexical.startsWith(lexicalProjectRoot) &&
                        real == canonicalProjectRoot.resolve(lexicalProjectRoot.relativize(lexical))
                }.getOrDefault(false)
        }
        val codeAwardedAdvancements = detectCodeAwardedAdvancements(projectDir)
        val recipeCodecHints = collectRecipeDataCodecHints(projectDir)
        val jsonEntries: List<Pair<Path, () -> ByteArray>> = if (virtualDataFiles != null) {
            virtualDataFiles.entries
                .filter { it.key.toString().endsWith(".json") }
                .sortedBy { it.key.toString() }
                .map { (path, bytes) -> path to { bytes } }
        } else {
            Files.walk(dataDir).use { stream ->
                stream.filter { it.toString().endsWith(".json") }
                    .sorted()
                    .toList()
                    .mapNotNull { path ->
                        val normalized = path.toAbsolutePath().normalize()
                        val pathBlockers = mutableListOf<String>()
                        if (Files.isSymbolicLink(normalized)) {
                            errors.add("Resource migration refused: symbolic link inside data directory $normalized")
                            null
                        } else if (!Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
                            null
                        } else {
                            validateAncestorChain(normalized, lexicalProjectRoot, canonicalProjectRoot, normalized.toString(), pathBlockers)
                            if (pathBlockers.isNotEmpty()) {
                                errors.addAll(pathBlockers)
                                null
                            } else {
                                normalized to { Files.readAllBytes(normalized) }
                            }
                        }
                    }
            }
        }
        jsonEntries.forEach { (file, readBytes) ->
                try {
                    val rawBytes = readBytes()
                    var content = decodeUtf8Strict(rawBytes) ?: run {
                        errors.add("Resource migration refused [res-json-strict] $file: malformed UTF-8 in JSON $file")
                        return@forEach
                    }
                    validateStrictRfc8259Json(content)?.let { reason ->
                        errors.add("Resource migration refused [res-json-strict] $file: $reason in JSON $file")
                        return@forEach
                    }
                    var modified = false
                    val filePath = file.toString().replace("\\", "/")
                    val isRecipeFile = filePath.contains("/recipe/")
                    val isLootTableFile = filePath.contains("/loot_table/") || filePath.contains("/loot_tables/")
                    val isLootModifierFile = filePath.contains("/loot_modifiers/") &&
                        !filePath.endsWith("/global_loot_modifiers.json")
                    val isAdvancementFile = filePath.contains("/advancement/")
                    val isWorldgenFile = filePath.contains("/worldgen/")
                    val isDimensionTypeFile = filePath.contains("/dimension_type/")

                    // Recipe result: "item" → "id" in result objects
                    // Match "result": {"item": "..." pattern and change to "result": {"id": "..."
                    // Forge recipe/loot conditions → NeoForge conditions
                    // Only rename "conditions" in non-advancement files (advancements use "conditions" for triggers)
                    if (isRecipeFile && content.contains("\"result\"")) {
                        val newContent = migrateRecipeResultEntries(content, recipeCodecHints, ownsDataFile(file, "recipe"))
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Minecraft recipe result entries: \"item\" -> \"id\"",
                                before = "\"result\": {\"item\": \"mod:item\"}",
                                after = "\"result\": {\"id\": \"mod:item\"}",
                                confidence = Confidence.HIGH,
                                ruleId = "res-recipe-result-entry-id"
                            ))
                        }
                    }

                    if (isRecipeFile && recipeCodecHints.hasCompoundTagFields && content.contains("\"tag\"")) {
                        val newContent = migrateRecipeCompoundTagFields(content, recipeCodecHints)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Recipe CompoundTag codec field: legacy SNBT string -> JSON object",
                                before = "\"tag\": \"{Foo:1b}\"",
                                after = "\"tag\": {\"Foo\": 1}",
                                confidence = Confidence.HIGH,
                                ruleId = "res-recipe-snbt-compound-tag"
                            ))
                        }
                    }

                    if (isLootTableFile && content.contains("\"neoforge:conditions\"")) {
                        val newContent = content.replace("\"neoforge:conditions\"", "\"conditions\"")
                        if (newContent != content) {
                            validateStrictRfc8259Json(newContent)?.let { reason ->
                                errors.add("Resource migration refused [res-json-post-rename-duplicate-key] $file: $reason after loot table conditions rename in $file")
                                return@forEach
                            }
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Loot table: restore vanilla \"conditions\" key",
                                before = "\"neoforge:conditions\"", after = "\"conditions\"",
                                confidence = Confidence.HIGH,
                                ruleId = "res-loot-table-conditions-key"
                            ))
                        }
                    }

                    if (isLootTableFile && ownsDataFile(file, "loot_table")) {
                        val newContent = LegacyNestedLootTableReferences.migrate(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Loot table: migrate unqualified vanilla nested reference in its entry slot",
                                before = "\"type\": \"loot_table\", \"name\": \"mod:table\"",
                                after = "\"type\": \"loot_table\", \"value\": \"mod:table\"",
                                confidence = Confidence.HIGH,
                                ruleId = "res-loot-table-unqualified-entry-name-to-value"
                            ))
                        }
                    }

                    if (isLootTableFile &&
                        content.contains("\"minecraft:loot_table\"") &&
                        content.contains("\"name\"")
                    ) {
                        val newContent = migrateLootTableEntryNames(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Loot table entry: \"name\" -> \"value\" for nested loot table references",
                                before = "\"type\": \"minecraft:loot_table\", \"name\": \"mod:table\"",
                                after = "\"type\": \"minecraft:loot_table\", \"value\": \"mod:table\"",
                                confidence = Confidence.HIGH,
                                ruleId = "res-loot-table-entry-name-to-value"
                            ))
                        }
                    }

                    if (isLootTableFile && content.contains("\"minecraft:random_chance_with_looting\"")) {
                        val newContent = migrateRandomChanceWithLootingConditions(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Loot condition: random_chance_with_looting -> random_chance_with_enchanted_bonus",
                                before = "\"condition\": \"minecraft:random_chance_with_looting\"",
                                after = "\"condition\": \"minecraft:random_chance_with_enchanted_bonus\"",
                                confidence = Confidence.HIGH,
                                ruleId = "res-loot-random-chance-with-looting-121"
                            ))
                        }
                    }

                    if (!isAdvancementFile && !isLootTableFile && !isLootModifierFile && content.contains("\"conditions\"")) {
                        val newContent = content
                            .replace("\"conditions\"", "\"neoforge:conditions\"")
                            .replace("\"forge:", "\"neoforge:")
                        if (newContent != content) {
                            validateStrictRfc8259Json(newContent)?.let { reason ->
                                errors.add("Resource migration refused [res-json-post-rename-duplicate-key] $file: $reason after conditions/forge namespace rename in $file")
                                return@forEach
                            }
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Forge conditions -> NeoForge conditions",
                                before = "\"conditions\"", after = "\"neoforge:conditions\"",
                                confidence = Confidence.HIGH,
                                ruleId = "res-conditions-namespace"
                            ))
                        }
                    }

                    // Advancement trigger: "neoforge:conditions" → "conditions", "tag" → "items" with # prefix
                    if (isLootModifierFile &&
                        (content.contains("\"neoforge:conditions\"") || content.contains("\"condition\""))
                    ) {
                        val newContent = migrateGlobalLootModifierJson(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Global loot modifier conditions: NeoForge wrapper -> loot condition codec",
                                before = "\"neoforge:conditions\": [{\"condition\": \"...\"}]",
                                after = "\"conditions\": [{\"type\": \"...\"}]",
                                confidence = Confidence.HIGH,
                                ruleId = "res-glm-loot-conditions-121"
                            ))
                        }
                    }

                    if (isAdvancementFile) {
                        // Fix over-renamed trigger conditions while preserving top-level NeoForge load conditions.
                        if (content.contains("\"neoforge:conditions\"")) {
                            val newContent = migrateAdvancementConditionKeys(content)
                            if (newContent != content) {
                                content = newContent
                                modified = true
                                changes.add(Change(
                                    file = file, line = 0,
                                    description = "Advancement trigger: restore nested \"conditions\" key",
                                    before = "\"neoforge:conditions\"", after = "\"conditions\"",
                                    confidence = Confidence.HIGH,
                                    ruleId = "res-advancement-conditions-fix"
                                ))
                            }
                        }
                        // Tag syntax in item predicates: "tag": "xxx" → "items": "#xxx"
                        if (content.contains("\"advancements\"") && content.contains("\"advancement\"")) {
                            val newContent = unwrapSingleConditionalAdvancement(content)
                            if (newContent != content) {
                                content = newContent
                                modified = true
                                changes.add(Change(
                                    file = file, line = 0,
                                    description = "Advancement: unwrap single conditional advancement",
                                    before = "\"advancements\": [{\"advancement\": {...}, \"conditions\": [...]}]",
                                    after = "advancement with top-level \"neoforge:conditions\"",
                                    confidence = Confidence.HIGH,
                                    ruleId = "res-advancement-unwrap-single-conditional"
                                ))
                            }
                        }
                        val tagPattern = Regex(""""tag"\s*:\s*"([^"]+)"""")
                        if (tagPattern.containsMatchIn(content)) {
                            val newContent = tagPattern.replace(content) { match ->
                                """"items": "#${match.groupValues[1]}""""
                            }
                            if (newContent != content) {
                                content = newContent
                                modified = true
                                changes.add(Change(
                                    file = file, line = 0,
                                    description = "Advancement item predicate: \"tag\" -> \"items\" with # prefix",
                                    before = "\"tag\": \"...\"", after = "\"items\": \"#...\"",
                                    confidence = Confidence.HIGH,
                                    ruleId = "res-advancement-tag-to-items"
                                ))
                            }
                        }
                        val iconItemPattern = Regex("""("icon"\s*:\s*\{[^}]*)"item"(\s*:)""")
                        if (iconItemPattern.containsMatchIn(content)) {
                            val newContent = iconItemPattern.replace(content, """$1"id"$2""")
                            if (newContent != content) {
                                content = newContent
                                modified = true
                                changes.add(Change(
                                    file = file, line = 0,
                                    description = "Advancement display icon: \"item\" -> \"id\"",
                                    before = "\"icon\": {\"item\": \"...\"}",
                                    after = "\"icon\": {\"id\": \"...\"}",
                                    confidence = Confidence.HIGH,
                                    ruleId = "res-advancement-icon-id"
                                ))
                            }
                        }
                        val topLevelIdPattern = Regex("""^\s*\{\s*"id"\s*:\s*"[^"]+"\s*,\s*""")
                        if (topLevelIdPattern.containsMatchIn(content)) {
                            val newContent = topLevelIdPattern.replace(content, "{\n  ")
                            if (newContent != content) {
                                content = newContent
                                modified = true
                                changes.add(Change(
                                    file = file, line = 0,
                                    description = "Remove legacy top-level advancement id field",
                                    before = "\"id\": \"mod:advancement\"",
                                    after = "(advancement id comes from file path)",
                                    confidence = Confidence.HIGH,
                                    ruleId = "res-advancement-remove-top-level-id"
                                ))
                            }
                        }
                        val advancementId = advancementIdFromPath(dataDir, file)
                        val criteria = codeAwardedAdvancements[advancementId].orEmpty()
                        if (criteria.isNotEmpty()) {
                            val triggerPattern = Regex(""""trigger"\s*:\s*"${Regex.escape(advancementId)}"""")
                            val hasAwardedCriterion = criteria.any { criterion ->
                                Regex(""""${Regex.escape(criterion)}"\s*:""").containsMatchIn(content)
                            }
                            if (hasAwardedCriterion && triggerPattern.containsMatchIn(content)) {
                                val newContent = triggerPattern.replace(content, """"trigger": "minecraft:impossible"""")
                                if (newContent != content) {
                                    content = newContent
                                    modified = true
                                    changes.add(Change(
                                        file = file, line = 0,
                                        description = "Code-awarded advancement trigger -> minecraft:impossible",
                                        before = "\"trigger\": \"$advancementId\"",
                                        after = "\"trigger\": \"minecraft:impossible\"",
                                        confidence = Confidence.HIGH,
                                        ruleId = "res-advancement-code-awarded-trigger"
                                    ))
                                }
                            }
                        }
                    }

                    if (isRecipeFile) {
                        val stainedGlassContent = migrateLegacyStainedGlassRecipeIngredients(content)
                        if (stainedGlassContent != content) {
                            content = stainedGlassContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Preserve legacy Forge item tags NeoForge split into several tags as native tag intersections",
                                before = "Legacy Forge item tag split by NeoForge",
                                after = "Native glass kind and dyed tag intersection",
                                confidence = Confidence.HIGH,
                                ruleId = "res-create-stained-glass-intersection"
                            ))
                        }
                    }

                    // forge: namespace in condition types (without touching conditions key)
                    if (content.contains("\"forge:")) {
                        val newContent = content.replace("\"forge:", "\"neoforge:")
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "forge: namespace -> neoforge: in JSON",
                                before = "\"forge:", after = "\"neoforge:",
                                confidence = Confidence.HIGH,
                                ruleId = "res-forge-namespace-json"
                            ))
                        }
                    }

                    val commonTagContent = normalizeCommonTagNamespaces(content)
                    if (commonTagContent != content) {
                        content = commonTagContent
                        modified = true
                        changes.add(Change(
                            file = file, line = 0,
                            description = "Common item tag namespace: forge/neoforge -> c",
                            before = "forge:ingots or neoforge:ingots",
                            after = "c:ingots",
                            confidence = Confidence.HIGH,
                            ruleId = "res-common-tag-namespace"
                        ))
                    }

                    val tagReferenceContent = normalizeTagReferenceNamespaces(content)
                    if (tagReferenceContent != content) {
                        content = tagReferenceContent
                        modified = true
                        changes.add(Change(
                            file = file, line = 0,
                            description = "Tag references: forge/neoforge -> c namespace",
                            before = "forge:tag or neoforge:tag",
                            after = "c:tag",
                            confidence = Confidence.HIGH,
                            ruleId = "res-tag-reference-c-namespace"
                        ))
                    }

                    val resourceIdContent = renameLegacyResourceIds(content)
                    if (resourceIdContent != content) {
                        content = resourceIdContent
                        modified = true
                        changes.add(Change(
                            file = file, line = 0,
                            description = "Legacy vanilla resource ids -> 1.21.1 ids",
                            before = "minecraft:grass",
                            after = "minecraft:short_grass",
                            confidence = Confidence.HIGH,
                            ruleId = "res-legacy-resource-id-renames-121"
                        ))
                    }

                    if (isRecipeFile && (
                        content.contains("partial_nbt") ||
                            content.contains("\"forge:nbt\"") ||
                            content.contains("\"neoforge:nbt\"")
                    )) {
                        val newContent = migratePartialNbtIngredients(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Recipe ingredient: legacy NBT -> NeoForge data component ingredient",
                                before = "\"type\": \"forge:partial_nbt\" or \"forge:nbt\"",
                                after = "\"type\": \"neoforge:components\"",
                                confidence = Confidence.HIGH,
                                ruleId = "res-recipe-partial-nbt-component-ingredient"
                            ))
                        }
                    }

                    if (isRecipeFile && content.contains(":uncrafting\"")) {
                        val newContent = migrateUncraftingRecipeInputWrappers(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Uncrafting recipe: legacy input wrapper -> 1.21 input_count field",
                                before = "\"input\": {\"ingredient\": {\"item\": \"...\"}}",
                                after = "\"input\": {\"item\": \"...\"}, \"input_count\": ...",
                                confidence = Confidence.HIGH,
                                ruleId = "res-uncrafting-recipe-input-count-121"
                            ))
                        }
                    }

                    if (isRecipeFile && content.contains("\"neoforge:conditional\"")) {
                        val newContent = unwrapSingleConditionalRecipe(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Recipe: unwrap single neoforge conditional recipe",
                                before = "\"type\": \"neoforge:conditional\"",
                                after = "inner recipe with top-level \"neoforge:conditions\"",
                                confidence = Confidence.HIGH,
                                ruleId = "res-recipe-unwrap-single-conditional"
                            ))
                        }
                    }

                    if (isLootTableFile) {
                        val migrated = LegacyBlockLoot.migrate(content)
                        if (migrated != content) {
                            changes += Change(file, 0, "Move tool predicates and container loot to native item components",
                                content, migrated, Confidence.HIGH, "res-block-loot-components")
                            content = migrated
                            modified = true
                        }
                    }
                    // Loot function renames: set_nbt -> set_custom_data, copy_nbt -> copy_custom_data
                    if (content.contains("set_nbt") || content.contains("copy_nbt")) {
                        val newContent = content
                            .replace("\"minecraft:set_nbt\"", "\"minecraft:set_custom_data\"")
                            .replace("\"minecraft:copy_nbt\"", "\"minecraft:copy_custom_data\"")
                            .replace("\"set_nbt\"", "\"set_custom_data\"")
                            .replace("\"copy_nbt\"", "\"copy_custom_data\"")
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Loot function: set_nbt/copy_nbt -> set_custom_data/copy_custom_data",
                                before = "set_nbt/copy_nbt", after = "set_custom_data/copy_custom_data",
                                confidence = Confidence.HIGH,
                                ruleId = "res-loot-nbt-rename"
                            ))
                        }
                    }

                    if (isLootTableFile && content.contains("\"minecraft:looting_enchant\"")) {
                        val newContent = migrateLootTableFunctionNames(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Loot function: looting_enchant -> enchanted_count_increase",
                                before = "\"function\": \"minecraft:looting_enchant\"",
                                after = "\"function\": \"minecraft:enchanted_count_increase\", \"enchantment\": \"minecraft:looting\"",
                                confidence = Confidence.HIGH,
                                ruleId = "res-loot-looting-enchant-function"
                            ))
                        }
                    }

                    if ((isWorldgenFile || isDimensionTypeFile) &&
                        content.contains("\"value\"") &&
                        (content.contains("\"min_inclusive\"") || content.contains("\"max_inclusive\""))
                    ) {
                        val newContent = flattenWorldgenProviderValueObjects(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "Worldgen provider: flatten legacy value min/max object",
                                before = "\"value\": {\"min_inclusive\": ..., \"max_inclusive\": ...}",
                                after = "\"min_inclusive\": ..., \"max_inclusive\": ...",
                                confidence = Confidence.HIGH,
                                ruleId = "res-worldgen-provider-value-flatten"
                            ))
                        }
                    }

                    if (isWorldgenFile && content.contains(":no_structure\"")) {
                        val newContent = flattenNoStructurePlacementModifiers(content)
                        if (newContent != content) {
                            content = newContent
                            modified = true
                            changes.add(Change(
                                file = file, line = 0,
                                description = "no_structure placement modifier: flatten legacy value object",
                                before = "\"type\": \"<namespace>:no_structure\", \"value\": {...}",
                                after = "\"type\": \"<namespace>:no_structure\", \"additional_clearance\": ...",
                                confidence = Confidence.HIGH,
                                ruleId = "res-no-structure-placement-flatten"
                            ))
                        }
                    }

                    if (modified) {
                        validateStrictRfc8259Json(content)?.let { reason ->
                            errors.add("Resource migration refused [res-json-post-rename-duplicate-key] $file: $reason after JSON transform in $file")
                            return@forEach
                        }
                        if (!dryRun) {
                            writeOwnedResourceText(file, content, lexicalProjectRoot, canonicalProjectRoot)
                        }
                    }
                } catch (e: Exception) {
                    errors.add("Failed to transform ${file.fileName}: ${e.message}")
                }
            }
    }

    private fun createOwnedDirectories(
        dir: Path,
        lexicalProjectRoot: Path,
        canonicalProjectRoot: Path?
    ) {
        val normalized = dir.toAbsolutePath().normalize()
        val pathBlockers = mutableListOf<String>()
        validateAncestorChain(normalized, lexicalProjectRoot, canonicalProjectRoot, normalized.toString(), pathBlockers)
        if (Files.isSymbolicLink(normalized)) {
            pathBlockers.add("Resource migration refused: directory $normalized is a symbolic link")
        } else if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)
        ) {
            pathBlockers.add("Resource migration refused: path $normalized exists and is not a directory")
        }
        if (pathBlockers.isNotEmpty()) {
            throw IllegalStateException(pathBlockers.first())
        }
        val missing = mutableListOf<Path>()
        var cursor: Path? = normalized
        while (cursor != null && !Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
            missing.add(cursor)
            cursor = cursor.parent
        }
        for (segment in missing.asReversed()) {
            val segBlockers = mutableListOf<String>()
            validateAncestorChain(segment, lexicalProjectRoot, canonicalProjectRoot, segment.toString(), segBlockers)
            if (Files.isSymbolicLink(segment)) {
                segBlockers.add("Resource migration refused: directory $segment is a symbolic link")
            }
            if (segBlockers.isNotEmpty()) {
                throw IllegalStateException(segBlockers.first())
            }
            Files.createDirectory(segment)
        }
    }

    private fun writeOwnedResourceText(
        file: Path,
        content: String,
        lexicalProjectRoot: Path,
        canonicalProjectRoot: Path?,
        createParents: Boolean = false
    ) {
        val normalized = file.toAbsolutePath().normalize()
        if (createParents && normalized.parent != null) {
            createOwnedDirectories(normalized.parent, lexicalProjectRoot, canonicalProjectRoot)
        }
        if (Files.isSymbolicLink(normalized)) {
            throw IllegalStateException("Resource migration refused: symbolic link write target $normalized")
        }
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IllegalStateException("Resource migration refused: non-regular write target $normalized")
        }
        val pathBlockers = mutableListOf<String>()
        validateAncestorChain(normalized, lexicalProjectRoot, canonicalProjectRoot, normalized.toString(), pathBlockers)
        if (pathBlockers.isNotEmpty()) {
            throw IllegalStateException(pathBlockers.first())
        }
        normalized.writeText(content)
    }

    private fun writeOwnedResourcePng(
        file: Path,
        image: BufferedImage,
        lexicalProjectRoot: Path,
        canonicalProjectRoot: Path?,
        createParents: Boolean = false
    ) {
        val normalized = file.toAbsolutePath().normalize()
        if (createParents && normalized.parent != null) {
            createOwnedDirectories(normalized.parent, lexicalProjectRoot, canonicalProjectRoot)
        }
        if (Files.isSymbolicLink(normalized)) {
            throw IllegalStateException("Resource migration refused: symbolic link write target $normalized")
        }
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IllegalStateException("Resource migration refused: non-regular write target $normalized")
        }
        val pathBlockers = mutableListOf<String>()
        validateAncestorChain(normalized, lexicalProjectRoot, canonicalProjectRoot, normalized.toString(), pathBlockers)
        if (pathBlockers.isNotEmpty()) {
            throw IllegalStateException(pathBlockers.first())
        }
        ImageIO.write(image, "png", normalized.toFile())
    }

    private fun transformDataFunctionFiles(
        dataDir: Path,
        projectDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean = false,
        virtualDataFiles: Map<Path, ByteArray>? = null
    ) {
        val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
        val fnEntries: List<Pair<Path, () -> String>> = if (virtualDataFiles != null) {
            virtualDataFiles.entries
                .filter { it.key.toString().endsWith(".mcfunction") }
                .sortedBy { it.key.toString() }
                .map { (path, bytes) -> path to { bytes.toString(Charsets.UTF_8) } }
        } else {
            Files.walk(dataDir).use { stream ->
                stream.filter { it.toString().endsWith(".mcfunction") }
                    .sorted()
                    .toList()
                    .mapNotNull { path ->
                        val normalized = path.toAbsolutePath().normalize()
                        if (Files.isSymbolicLink(normalized)) {
                            errors.add("Resource migration refused: symbolic link inside data directory $normalized")
                            null
                        } else if (!Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) {
                            null
                        } else {
                            val pathBlockers = mutableListOf<String>()
                            validateAncestorChain(normalized, lexicalProjectRoot, canonicalProjectRoot, normalized.toString(), pathBlockers)
                            if (pathBlockers.isNotEmpty()) {
                                errors.addAll(pathBlockers)
                                null
                            } else {
                                normalized to { normalized.readText() }
                            }
                        }
                    }
            }
        }
        fnEntries.forEach { (file, readContent) ->
                try {
                    val original = readContent()
                    var content = original
                    val appliedRules = linkedSetOf<String>()

                    val tagContent = normalizeMcfunctionTagReferences(content)
                    if (tagContent != content) {
                        content = tagContent
                        appliedRules += "res-mcfunction-common-tag-reference"
                    }

                    val itemStackContent = migrateMcfunctionItemStackNbt(content)
                    if (itemStackContent != content) {
                        content = itemStackContent
                        appliedRules += "res-mcfunction-itemstack-components"
                    }

                    if (content != original) {
                        if (!dryRun) {
                            writeOwnedResourceText(file, content, lexicalProjectRoot, canonicalProjectRoot)
                        }
                        if ("res-mcfunction-common-tag-reference" in appliedRules) {
                            changes.add(Change(
                                file = file,
                                line = 0,
                                description = "Command tag references: forge/neoforge/common singular paths -> c namespace 1.21 paths",
                                before = "#forge:stone or #c:string",
                                after = "#c:stones or #c:strings",
                                confidence = Confidence.HIGH,
                                ruleId = "res-mcfunction-common-tag-reference"
                            ))
                        }
                        if ("res-mcfunction-itemstack-components" in appliedRules) {
                            changes.add(Change(
                                file = file,
                                line = 0,
                                description = "Command item stack NBT -> 1.21 data component syntax",
                                before = "mod:item{Unbreakable:1}",
                                after = "mod:item[minecraft:unbreakable={}]",
                                confidence = Confidence.HIGH,
                                ruleId = "res-mcfunction-itemstack-components"
                            ))
                        }
                    }
                } catch (e: Exception) {
                    errors.add("Failed to transform function ${file.fileName}: ${e.message}")
                }
            }
    }

    private fun normalizeMcfunctionTagReferences(content: String): String =
        Regex("""#(?:forge|neoforge|c):([A-Za-z0-9_./-]+)""").replace(content) { match ->
            "#c:${normalizeCommonTagPath(match.groupValues[1])}"
        }

    private fun migrateMcfunctionItemStackNbt(content: String): String {
        val result = StringBuilder()
        var cursor = 0
        val idPattern = Regex("""[A-Za-z0-9_.-]+:[A-Za-z0-9_./-]+""")
        while (cursor < content.length) {
            val match = idPattern.find(content, cursor) ?: break
            val idStart = match.range.first
            val idEnd = match.range.last + 1
            if (idStart > cursor) {
                result.append(content, cursor, idStart)
            }

            val previous = content.getOrNull(idStart - 1)
            val next = content.getOrNull(idEnd)
            if (previous != null && isResourceLocationCommandChar(previous) || next != '{') {
                result.append(match.value)
                cursor = idEnd
                continue
            }

            val closeBrace = findMatchingSnbtBrace(content, idEnd)
            if (closeBrace < 0) {
                result.append(match.value)
                cursor = idEnd
                continue
            }

            val nbt = content.substring(idEnd, closeBrace + 1)
            val components = legacyItemNbtToCommandComponents(nbt)
            if (components == null) {
                result.append(match.value)
                result.append(nbt)
            } else {
                result.append(match.value)
                result.append(components)
            }
            cursor = closeBrace + 1
        }
        if (cursor < content.length) {
            result.append(content, cursor, content.length)
        }
        return result.toString()
    }

    private fun isResourceLocationCommandChar(char: Char): Boolean =
        char.isLetterOrDigit() || char == '_' || char == '-' || char == '.' || char == '/' || char == ':'

    private fun findMatchingSnbtBrace(source: String, openBrace: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (index in openBrace until source.length) {
            val char = source[index]
            if (escaped) {
                escaped = false
                continue
            }
            when {
                char == '\\' && inString -> escaped = true
                char == '"' -> inString = !inString
                !inString && char == '{' -> depth++
                !inString && char == '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
        }
        return -1
    }

    private fun legacyItemNbtToCommandComponents(nbt: String): String? {
        val trimmed = nbt.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        val body = trimmed.substring(1, trimmed.length - 1).trim()
        if (body.isEmpty()) return null

        val components = mutableListOf<String>()
        val customData = mutableListOf<String>()
        for (entry in splitTopLevelSnbtEntries(body)) {
            val colon = findTopLevelSnbtColon(entry)
            if (colon <= 0) return null
            val key = unquoteSnbtString(entry.substring(0, colon).trim())
            val rawValue = entry.substring(colon + 1).trim()
            when (key) {
                "Unbreakable" -> {
                    if (isTruthySnbtValue(rawValue)) {
                        components += "minecraft:unbreakable={}"
                    }
                }
                "Damage" -> {
                    val damage = parseSnbtInt(rawValue) ?: return null
                    components += "minecraft:damage=$damage"
                }
                else -> customData += entry
            }
        }
        if (customData.isNotEmpty()) {
            components += "minecraft:custom_data={${customData.joinToString(",")}}"
        }
        if (components.isEmpty()) return "[]"
        return components.joinToString(prefix = "[", postfix = "]")
    }

    private fun isTruthySnbtValue(value: String): Boolean {
        val normalized = value.trim().lowercase()
        if (normalized == "true") return true
        if (normalized == "false") return false
        return parseSnbtInt(normalized)?.let { it != 0 } ?: false
    }

    private fun collectRecipeDataCodecHints(projectDir: Path): RecipeDataCodecHints {
        val javaSources = collectJavaSourceInfos(projectDir)
        val sourceHints = if (javaSources.isEmpty()) {
            RecipeDataCodecHints.EMPTY
        } else {
            val index = JavaSourceIndex(javaSources)
            val stringConstants = collectJavaStringConstants(javaSources.map { it.content })
            val registryNamespaces = collectRecipeSerializerRegistryNamespaces(javaSources, stringConstants)
            if (registryNamespaces.isEmpty()) {
                RecipeDataCodecHints.EMPTY
            } else {
                val itemStackFields = linkedMapOf<String, MutableSet<String>>()
                val itemStackListEntryFields = linkedMapOf<String, MutableMap<String, MutableSet<String>>>()
                val compoundTagFields = linkedMapOf<String, MutableSet<String>>()
                val registerPattern = Regex(
                    """\b([A-Za-z_$][\w$]*)\.register\(\s*"([^"]+)"\s*,\s*(?:(?:\(\)\s*->\s*new\s+([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)?))|([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)?)::new)"""
                )

                for (source in javaSources) {
                    if (!source.executableCode.contains(".register(")) continue
                    registerPattern.findAll(source.code)
                        .filter { match ->
                            val executableSegment = source.executableCode.substring(match.range.first, match.range.last + 1)
                            executableSegment.contains(".register(") &&
                                (executableSegment.contains("new") || executableSegment.contains("::new"))
                        }
                        .forEach { match ->
                            val namespace = registryNamespaces[match.groupValues[1]] ?: return@forEach
                            val serializerId = match.groupValues[2]
                            val factoryReference = match.groupValues[3].ifBlank { match.groupValues[4] }
                            val fields = recipeCodecFieldsForFactory(factoryReference, source, index)
                            if (fields.isEmpty) return@forEach

                            val typeId = "$namespace:$serializerId"
                            if (fields.itemStackFields.isNotEmpty()) {
                                itemStackFields.getOrPut(typeId) { linkedSetOf() }.addAll(fields.itemStackFields)
                            }
                            fields.itemStackFieldsByListField.forEach { (listField, entryFields) ->
                                itemStackListEntryFields
                                    .getOrPut(typeId) { linkedMapOf() }
                                    .getOrPut(listField) { linkedSetOf() }
                                    .addAll(entryFields)
                            }
                            if (fields.compoundTagFields.isNotEmpty()) {
                                compoundTagFields.getOrPut(typeId) { linkedSetOf() }.addAll(fields.compoundTagFields)
                            }
                        }
                }

                RecipeDataCodecHints(
                    itemStackFieldsByType = itemStackFields.mapValues { it.value.toSet() },
                    itemStackListEntryFieldsByType = itemStackListEntryFields.mapValues { (_, fieldsByList) ->
                        fieldsByList.mapValues { it.value.toSet() }
                    },
                    compoundTagFieldsByType = compoundTagFields.mapValues { it.value.toSet() }
                )
            }
        }
        val dependencyHints = collectDependencyRecipeDataShapeHints(projectDir)
        return sourceHints + dependencyHints
    }

    private fun collectDependencyRecipeDataShapeHints(projectDir: Path): RecipeDataCodecHints {
        val itemStackFields = linkedMapOf<String, MutableSet<String>>()
        val itemStackListEntryFields = linkedMapOf<String, MutableMap<String, MutableSet<String>>>()

        for (jar in collectGradleDependencyJars(projectDir).distinct()) {
            try {
                ZipFile(jar.toFile()).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name.replace('\\', '/')
                        if (entry.isDirectory || !name.endsWith(".json")) continue
                        if (!name.startsWith("data/") && !name.contains("/data/")) continue
                        if (!name.contains("/recipe/") && !name.contains("/recipes/")) continue
                        val content = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                        val root = parseResourceJson(content) as? JsonObject ?: continue
                        collectRecipeShapeHints(root, itemStackFields, itemStackListEntryFields)
                    }
                }
            } catch (_: Exception) {
                continue
            }
        }

        if (itemStackFields.isEmpty() && itemStackListEntryFields.isEmpty()) return RecipeDataCodecHints.EMPTY
        return RecipeDataCodecHints(
            itemStackFieldsByType = itemStackFields.mapValues { it.value.toSet() },
            itemStackListEntryFieldsByType = itemStackListEntryFields.mapValues { (_, fieldsByList) ->
                fieldsByList.mapValues { it.value.toSet() }
            }
        )
    }

    private fun collectRecipeShapeHints(
        element: JsonElement,
        itemStackFields: MutableMap<String, MutableSet<String>>,
        itemStackListEntryFields: MutableMap<String, MutableMap<String, MutableSet<String>>>
    ) {
        when (element) {
            is JsonArray -> element.forEach { collectRecipeShapeHints(it, itemStackFields, itemStackListEntryFields) }
            is JsonObject -> {
                val recipeType = (element["type"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                if (recipeType != null) {
                    for ((key, value) in element) {
                        when (value) {
                            is JsonObject -> {
                                if (isTargetItemStackObject(value)) {
                                    itemStackFields.getOrPut(recipeType) { linkedSetOf() }.add(key)
                                }
                            }
                            is JsonArray -> {
                                val entryFields = targetItemStackEntryFields(value)
                                if (entryFields.isNotEmpty()) {
                                    itemStackListEntryFields
                                        .getOrPut(recipeType) { linkedMapOf() }
                                        .getOrPut(key) { linkedSetOf() }
                                        .addAll(entryFields)
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                element.values.forEach { collectRecipeShapeHints(it, itemStackFields, itemStackListEntryFields) }
            }
            else -> Unit
        }
    }

    private fun targetItemStackEntryFields(entries: JsonArray): Set<String> {
        val fields = linkedSetOf<String>()
        for (entry in entries) {
            val entryObject = entry as? JsonObject ?: continue
            for ((key, value) in entryObject) {
                if (value is JsonObject && isTargetItemStackObject(value)) {
                    fields += key
                }
            }
        }
        return fields
    }

    private fun isTargetItemStackObject(element: JsonObject): Boolean {
        val id = element["id"] as? JsonPrimitive ?: return false
        return id.isString
    }

    private fun collectGradleDependencyJars(projectDir: Path): List<Path> {
        val buildFiles = listOf("build.gradle", "build.gradle.kts")
            .map { projectDir.resolve(it) }
            .filter { it.exists() }
        if (buildFiles.isEmpty()) return emptyList()

        val jars = linkedSetOf<Path>()
        for (file in buildFiles) {
            val content = file.readText()
            collectGradleFileDependencies(projectDir, content).forEach { jars.add(it) }
            collectGradleCoordinateDependencies(content).forEach { coordinate ->
                jars.addAll(gradleCacheJarsForCoordinate(coordinate))
            }
        }
        return jars.toList()
    }

    private fun collectGradleFileDependencies(projectDir: Path, content: String): List<Path> {
        val jars = mutableListOf<Path>()
        val pattern = Regex("""files\s*\(\s*['"]([^'"]+\.jar)['"]\s*\)""")
        for (match in pattern.findAll(content)) {
            val pathText = match.groupValues[1]
            val path = Paths.get(pathText)
            val resolved = if (path.isAbsolute) path else projectDir.resolve(pathText)
            if (resolved.exists() && Files.isRegularFile(resolved)) {
                jars.add(resolved)
            }
        }
        return jars
    }

    private fun collectGradleCoordinateDependencies(content: String): List<String> {
        val coordinates = linkedSetOf<String>()
        val quotePattern = Regex("""['"]([A-Za-z0-9_.-]+(?:\.[A-Za-z0-9_.-]+)*:[A-Za-z0-9_.-]+:[^'"\s)]+)['"]""")
        for (match in quotePattern.findAll(content)) {
            coordinates += match.groupValues[1].substringBeforeLast('@')
        }
        return coordinates.toList()
    }

    private fun gradleCacheJarsForCoordinate(coordinate: String): List<Path> {
        val parts = coordinate.split(':')
        if (parts.size < 3) return emptyList()
        val group = parts[0]
        val artifact = parts[1]
        val version = parts[2].substringBefore(':')
        val gradleHome = System.getenv("GRADLE_USER_HOME")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
            ?: Paths.get(System.getProperty("user.home"), ".gradle")
        val moduleDir = gradleHome.resolve("caches/modules-2/files-2.1/$group/$artifact/$version")
        if (!moduleDir.exists()) return emptyList()
        val expectedName = "$artifact-$version.jar"
        return Files.walk(moduleDir).use { files ->
            files
                .filter { Files.isRegularFile(it) && it.fileName.toString() == expectedName }
                .toList()
        }
    }

    private fun collectRecipeSerializerRegistryNamespaces(
        sources: List<JavaSourceInfo>,
        stringConstants: Map<String, String>
    ): Map<String, String> {
        val registries = linkedMapOf<String, String>()
        val createPattern = Regex(
            """(?s)\b([A-Za-z_$][\w$]*)\s*=\s*DeferredRegister\.create\(\s*[^,]+,\s*([^)]+?)\s*\)\s*;"""
        )
        for (source in sources) {
            if (!source.executableCode.contains("DeferredRegister") || !source.executableCode.contains("RecipeSerializer")) continue
            for (match in createPattern.findAll(source.code)) {
                val executableSegment = source.executableCode.substring(match.range.first, match.range.last + 1)
                if (!executableSegment.contains("DeferredRegister") || !executableSegment.contains("create")) {
                    continue
                }
                val namespace = resolveJavaStringExpression(
                    match.groupValues[2].trim(),
                    stringConstants,
                    source.code,
                    match.range.first,
                    source.packageName
                ) ?: continue
                registries[match.groupValues[1]] = namespace
            }
        }
        return registries
    }

    private fun recipeCodecFieldsForFactory(
        factoryReference: String,
        context: JavaSourceInfo,
        index: JavaSourceIndex
    ): RecipeCodecFieldSet {
        val source = resolveJavaTypeReference(factoryReference, context, index) ?: return RecipeCodecFieldSet.EMPTY
        val nestedClass = nestedClassName(factoryReference, source)
        return recipeCodecFieldsForType(source, nestedClass, index, visited = linkedSetOf())
    }

    private fun recipeCodecFieldsForType(
        source: JavaSourceInfo,
        nestedClass: String?,
        index: JavaSourceIndex,
        visited: MutableSet<String>
    ): RecipeCodecFieldSet {
        val key = "${source.fqName}#${nestedClass.orEmpty()}"
        if (!visited.add(key)) return RecipeCodecFieldSet.EMPTY

        val className = nestedClass ?: source.simpleName
        val classRange = javaClassBlockRange(source.executableCode, className)
        val classBlock = classRange?.let { source.code.substring(it) } ?: source.code
        val executableClassBlock = classRange?.let { source.executableCode.substring(it) } ?: source.executableCode
        var fields = recipeCodecFieldsInBlock(classBlock, executableClassBlock)
        fields += recipeListEntryCodecFieldsInBlock(classBlock, executableClassBlock, source, index, visited)

        val superclass = directSuperclassReference(executableClassBlock, className)
        if (superclass != null) {
            val parent = resolveJavaTypeReference(superclass, source, index)
            if (parent != null) {
                fields += recipeCodecFieldsForType(parent, nestedClass = null, index, visited)
            }
        }
        return fields
    }

    private fun recipeCodecFieldsInBlock(block: String, executableBlock: String): RecipeCodecFieldSet {
        val itemStackFields = Regex(
            """\bItemStack\s*\.\s*CODEC\s*\.\s*(?:optionalFieldOf|fieldOf)\s*\(\s*"([^"]+)""""
        )
            .findAll(block)
            .filter { match ->
                val executableSegment = executableBlock.substring(match.range.first, match.range.last + 1)
                executableSegment.contains("ItemStack") &&
                    executableSegment.contains("CODEC") &&
                    (executableSegment.contains("fieldOf") || executableSegment.contains("optionalFieldOf"))
            }
            .map { it.groupValues[1] }
            .toSet()
        val compoundTagFields = Regex(
            """\bCompoundTag\s*\.\s*CODEC\s*\.\s*(?:optionalFieldOf|fieldOf)\s*\(\s*"([^"]+)""""
        )
            .findAll(block)
            .filter { match ->
                val executableSegment = executableBlock.substring(match.range.first, match.range.last + 1)
                executableSegment.contains("CompoundTag") &&
                    executableSegment.contains("CODEC") &&
                    (executableSegment.contains("fieldOf") || executableSegment.contains("optionalFieldOf"))
            }
            .map { it.groupValues[1] }
            .toSet()
        return RecipeCodecFieldSet(itemStackFields = itemStackFields, compoundTagFields = compoundTagFields)
    }

    private fun recipeListEntryCodecFieldsInBlock(
        block: String,
        executableBlock: String,
        context: JavaSourceInfo,
        index: JavaSourceIndex,
        visited: MutableSet<String>
    ): RecipeCodecFieldSet {
        val listEntryFields = linkedMapOf<String, MutableSet<String>>()
        val codecListPattern = Regex(
            """\b([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)?)\s*\.\s*CODEC\s*\.\s*listOf\s*\(\s*\)\s*\.\s*(?:optionalFieldOf|fieldOf)\s*\(\s*"([^"]+)""""
        )
        codecListPattern.findAll(block)
            .filter { match ->
                val executableSegment = executableBlock.substring(match.range.first, match.range.last + 1)
                executableSegment.contains("CODEC") &&
                    executableSegment.contains("listOf") &&
                    (executableSegment.contains("fieldOf") || executableSegment.contains("optionalFieldOf"))
            }
            .forEach { match ->
                val entryType = resolveRecipeCodecOwner(match.groupValues[1], context, index) ?: return@forEach
                val entryFields = recipeCodecFieldsForType(entryType.first, entryType.second, index, visited)
                if (entryFields.itemStackFields.isEmpty()) return@forEach
                listEntryFields
                    .getOrPut(match.groupValues[2]) { linkedSetOf() }
                    .addAll(entryFields.itemStackFields)
            }
        return RecipeCodecFieldSet(itemStackFieldsByListField = listEntryFields.mapValues { it.value.toSet() })
    }

    private fun directSuperclassReference(classBlock: String, className: String): String? =
        Regex("""\bclass\s+${Regex.escape(className)}\b[^{]*\bextends\s+([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)?)""")
            .find(classBlock)
            ?.groupValues
            ?.get(1)

    private fun collectJavaSourceInfos(projectDir: Path): List<JavaSourceInfo> {
        val sourceRoots = listOf(
            projectDir.resolve("src/main/java"),
            projectDir.resolve("src/generated/java")
        ).filter { it.exists() }
        if (sourceRoots.isEmpty()) return emptyList()

        return sourceRoots.flatMap { root ->
            Files.walk(root).use { files ->
                files
                    .filter { Files.isRegularFile(it) && it.toString().endsWith(".java") }
                    .toList()
                    .mapNotNull { javaSourceInfo(it) }
            }
        }
    }

    private fun javaSourceInfo(file: Path): JavaSourceInfo? {
        val content = readJavaSourceText(file)
        val code = maskJavaComments(content)
        val executableCode = maskJavaCommentsAndLiterals(content)
        val packageName = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")
            .find(executableCode)
            ?.groupValues
            ?.get(1)
            .orEmpty()
        val simpleName = sourceDeclaredJavaTypeName(executableCode) ?: return null
        val imports = linkedMapOf<String, String>()
        val wildcardImports = linkedSetOf<String>()
        Regex("""(?m)^\s*import\s+(?!static)([\w.]+(?:\.\*)?)\s*;""")
            .findAll(executableCode)
            .forEach { match ->
                val imported = match.groupValues[1]
                if (imported.endsWith(".*")) {
                    wildcardImports += imported.removeSuffix(".*")
                } else {
                    imports[imported.substringAfterLast('.')] = imported
                }
            }
        val fqName = if (packageName.isBlank()) simpleName else "$packageName.$simpleName"
        return JavaSourceInfo(file, content, code, executableCode, packageName, simpleName, fqName, imports, wildcardImports)
    }

    private fun sourceDeclaredJavaTypeName(executableCode: String): String? {
        val declarations = topLevelJavaTypeDeclarations(executableCode)
        if (declarations.isEmpty()) return null
        val publicDeclarations = declarations.filter { it.isPublic }
        return when {
            publicDeclarations.size == 1 -> publicDeclarations.single().name
            publicDeclarations.size > 1 -> null
            declarations.size == 1 -> declarations.single().name
            else -> null
        }
    }

    private fun topLevelJavaTypeDeclarations(executableCode: String): List<JavaDeclaredType> {
        val identifier = """[A-Za-z_$][\w$]*"""
        val declaration = Regex(
            """(?m)^[ \t]*(?:(?:@(?:$identifier\.)*$identifier(?:\s*\([^;\r\n]*\))?|public|protected|private|abstract|final|static|sealed|non-sealed)\s+)*(class|interface|enum|record)\s+($identifier)\b"""
        )
        return declaration.findAll(executableCode).mapNotNull { match ->
            if (javaBraceDepthBefore(executableCode, match.range.first) != 0) return@mapNotNull null
            val openBrace = executableCode.indexOf('{', match.range.last + 1)
            if (openBrace < 0) return@mapNotNull null
            val closeBrace = findMatchingJavaBrace(executableCode, openBrace)
            if (closeBrace < 0) return@mapNotNull null
            JavaDeclaredType(
                name = match.groupValues[2],
                isPublic = Regex("""\bpublic\b""").containsMatchIn(match.value)
            )
        }.toList()
    }

    private fun javaBraceDepthBefore(source: String, offset: Int): Int {
        var depth = 0
        var index = 0
        while (index < offset && index < source.length) {
            when (source[index]) {
                '{' -> depth++
                '}' -> if (depth > 0) depth--
            }
            index++
        }
        return depth
    }

    private fun resolveJavaTypeReference(
        reference: String,
        context: JavaSourceInfo,
        index: JavaSourceIndex
    ): JavaSourceInfo? {
        val clean = sanitizeJavaTypeReference(reference)
        if (clean.isBlank()) return null
        val segments = clean.split('.').filter { it.isNotBlank() }
        if (segments.isEmpty()) return null

        for (end in segments.size downTo 1) {
            val candidate = segments.take(end).joinToString(".")
            index.byFqName[candidate]?.let { return it }
            if (end == 1) {
                resolveSimpleJavaType(candidate, context, index)?.let { return it }
            }
        }

        return resolveSimpleJavaType(segments.first(), context, index)
    }

    private fun resolveRecipeCodecOwner(
        reference: String,
        context: JavaSourceInfo,
        index: JavaSourceIndex
    ): Pair<JavaSourceInfo, String?>? {
        val clean = sanitizeJavaTypeReference(reference)
        if (clean.isBlank()) return null
        resolveJavaTypeReference(clean, context, index)?.let { source ->
            return source to nestedClassName(clean, source)
        }
        val simpleName = clean.substringAfterLast('.')
        if (javaClassBlockRange(context.executableCode, simpleName) != null) {
            return context to simpleName
        }
        return null
    }

    private fun resolveSimpleJavaType(
        simpleName: String,
        context: JavaSourceInfo,
        index: JavaSourceIndex
    ): JavaSourceInfo? {
        context.imports[simpleName]?.let { fqName ->
            index.byFqName[fqName]?.let { return it }
        }

        if (context.packageName.isNotBlank()) {
            index.byFqName["${context.packageName}.$simpleName"]?.let { return it }
        }

        val wildcardMatches = context.wildcardImports
            .mapNotNull { packageName -> index.byFqName["$packageName.$simpleName"] }
            .distinctBy { it.fqName }
        if (wildcardMatches.size == 1) return wildcardMatches.single()

        return null
    }

    private fun sanitizeJavaTypeReference(reference: String): String =
        reference
            .trim()
            .removePrefix("new ")
            .substringBefore("<")
            .removeSuffix("::new")
            .removeSuffix(".class")
            .trim()

    private fun nestedClassName(reference: String, topLevel: JavaSourceInfo): String? {
        val clean = sanitizeJavaTypeReference(reference)
        val afterFqName = clean.removePrefix("${topLevel.fqName}.")
        if (afterFqName != clean) return afterFqName.substringBefore('.').takeIf { it.isNotBlank() }
        val afterSimpleName = clean.removePrefix("${topLevel.simpleName}.")
        if (afterSimpleName != clean) return afterSimpleName.substringBefore('.').takeIf { it.isNotBlank() }
        return null
    }

    private fun extractJavaClassBlock(source: String, className: String): String? {
        val range = javaClassBlockRange(source, className) ?: return null
        return source.substring(range)
    }

    private fun javaClassBlockRange(source: String, className: String): IntRange? {
        val classMatch = Regex("""\bclass\s+${Regex.escape(className)}\b""").find(source) ?: return null
        val openBrace = source.indexOf('{', classMatch.range.last + 1)
        if (openBrace < 0) return null
        val closeBrace = findMatchingJavaBrace(source, openBrace)
        if (closeBrace < 0) return null
        return classMatch.range.first..closeBrace
    }

    private fun findMatchingJavaBrace(source: String, openBrace: Int): Int {
        var depth = 0
        var index = openBrace
        var inString = false
        var inChar = false
        var inLineComment = false
        var inBlockComment = false
        var escaped = false
        while (index < source.length) {
            val char = source[index]
            val next = source.getOrNull(index + 1)
            when {
                !inString && !inChar && !inLineComment && !inBlockComment &&
                    char == '"' && next == '"' && source.getOrNull(index + 2) == '"' -> {
                    index = source.indexOf("\"\"\"", index + 3).let { if (it < 0) source.length else it + 3 }
                    continue
                }
                inLineComment -> {
                    if (char == '\n' || char == '\r') inLineComment = false
                }
                inBlockComment -> {
                    if (char == '*' && next == '/') {
                        inBlockComment = false
                        index++
                    }
                }
                escaped -> escaped = false
                inString -> when (char) {
                    '\\' -> escaped = true
                    '"' -> inString = false
                }
                inChar -> when (char) {
                    '\\' -> escaped = true
                    '\'' -> inChar = false
                }
                char == '/' && next == '/' -> {
                    inLineComment = true
                    index++
                }
                char == '/' && next == '*' -> {
                    inBlockComment = true
                    index++
                }
                char == '"' -> inString = true
                char == '\'' -> inChar = true
                char == '{' -> depth++
                char == '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
            index++
        }
        return -1
    }

    private fun findMatchingJavaParen(source: String, openParen: Int): Int {
        if (openParen < 0 || source.getOrNull(openParen) != '(') return -1
        var depth = 0
        var index = openParen
        var inString = false
        var inChar = false
        var inLineComment = false
        var inBlockComment = false
        var escaped = false
        while (index < source.length) {
            val char = source[index]
            val next = source.getOrNull(index + 1)
            when {
                inLineComment -> {
                    if (char == '\n' || char == '\r') inLineComment = false
                }
                inBlockComment -> {
                    if (char == '*' && next == '/') {
                        inBlockComment = false
                        index++
                    }
                }
                escaped -> escaped = false
                inString -> when (char) {
                    '\\' -> escaped = true
                    '"' -> inString = false
                }
                inChar -> when (char) {
                    '\\' -> escaped = true
                    '\'' -> inChar = false
                }
                char == '/' && next == '/' -> {
                    inLineComment = true
                    index++
                }
                char == '/' && next == '*' -> {
                    inBlockComment = true
                    index++
                }
                char == '"' -> inString = true
                char == '\'' -> inChar = true
                char == '(' -> depth++
                char == ')' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
            index++
        }
        return -1
    }

    private fun splitTopLevelJavaArguments(arguments: String): List<String> {
        val result = mutableListOf<String>()
        var depthParen = 0
        var depthBrace = 0
        var depthBracket = 0
        var start = 0
        var index = 0
        var inString = false
        var inChar = false
        var escaped = false
        while (index < arguments.length) {
            val char = arguments[index]
            when {
                escaped -> escaped = false
                inString -> when (char) {
                    '\\' -> escaped = true
                    '"' -> inString = false
                }
                inChar -> when (char) {
                    '\\' -> escaped = true
                    '\'' -> inChar = false
                }
                char == '"' -> inString = true
                char == '\'' -> inChar = true
                char == '(' -> depthParen++
                char == ')' -> if (depthParen > 0) depthParen--
                char == '{' -> depthBrace++
                char == '}' -> if (depthBrace > 0) depthBrace--
                char == '[' -> depthBracket++
                char == ']' -> if (depthBracket > 0) depthBracket--
                char == ',' && depthParen == 0 && depthBrace == 0 && depthBracket == 0 -> {
                    result += arguments.substring(start, index).trim()
                    start = index + 1
                }
            }
            index++
        }
        result += arguments.substring(start).trim()
        return result.filter { it.isNotBlank() }
    }

    private fun migrateRecipeResultEntries(
        content: String,
        recipeCodecHints: RecipeDataCodecHints,
        allowUnqualifiedVanillaCrafting: Boolean
    ): String {
        val root = parseResourceJson(content) ?: return content
        val result = migrateRecipeResultEntries(root, currentRecipeType = null, recipeCodecHints)
        // An unqualified serializer ID is in minecraft, not the data pack's own namespace.
        // Add only the known vanilla crafting root result; don't reinterpret a nested custom field.
        val unqualified = if (allowUnqualifiedVanillaCrafting) {
            migrateUnqualifiedVanillaCraftingResult(result.element)
        } else {
            JsonElementMigration(result.element, changed = false)
        }
        if (!result.changed && !unqualified.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), unqualified.element) + "\n"
    }

    private fun migrateUnqualifiedVanillaCraftingResult(element: JsonElement): JsonElementMigration {
        val root = element as? JsonObject ?: return JsonElementMigration(element, changed = false)
        val type = root["type"] as? JsonPrimitive ?: return JsonElementMigration(element, changed = false)
        if (!type.isString || (type.content != "crafting_shaped" && type.content != "crafting_shapeless")) {
            return JsonElementMigration(element, changed = false)
        }
        val result = root["result"] as? JsonObject ?: return JsonElementMigration(element, changed = false)
        val item = result["item"] as? JsonPrimitive ?: return JsonElementMigration(element, changed = false)
        if (!item.isString || item.content.isEmpty() || "id" in result) {
            return JsonElementMigration(element, changed = false)
        }
        val migrated = migrateRecipeResultValue(result)
        if (!migrated.changed) return JsonElementMigration(element, changed = false)
        val entries = LinkedHashMap(root)
        entries["result"] = migrated.element
        return JsonElementMigration(JsonObject(entries), changed = true)
    }

    private fun migrateRecipeResultEntries(
        element: JsonElement,
        currentRecipeType: String?,
        recipeCodecHints: RecipeDataCodecHints
    ): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = migrateRecipeResultEntries(child, currentRecipeType, recipeCodecHints)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val objectType = (element["type"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                val recipeType = objectType ?: currentRecipeType
                val entries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val listEntryFields = recipeCodecHints.itemStackListEntryFields(recipeType, key)
                    val result = if (listEntryFields.isNotEmpty() && value is JsonArray) {
                        migrateRecipeListEntryItemStackFields(value, listEntryFields)
                    } else if (shouldMigrateRecipeItemStackField(recipeType, key, recipeCodecHints)) {
                        migrateRecipeResultValue(value)
                    } else {
                        migrateRecipeResultEntries(value, recipeType, recipeCodecHints)
                    }
                    changed = changed || result.changed
                    entries[key] = result.element
                }
                JsonElementMigration(JsonObject(entries), changed)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun migrateRecipeListEntryItemStackFields(
        element: JsonArray,
        stackFields: Set<String>
    ): JsonElementMigration {
        var changed = false
        val values = element.map { entry ->
            val entryObject = entry as? JsonObject ?: return@map entry
            val presentStackFields = stackFields.filter { it in entryObject }
            if (presentStackFields.isEmpty()) return@map entry

            val count = entryObject["count"]
            val fieldsFoldingCount = presentStackFields
                .filter { field -> count != null && canFoldLegacyItemStackCount(entryObject.getValue(field)) }
                .toSet()
            var entryChanged = false
            val entries = linkedMapOf<String, JsonElement>()
            for ((key, value) in entryObject) {
                when {
                    key in presentStackFields -> {
                        val migrated = migrateRecipeItemStackFieldValue(
                            value,
                            count.takeIf { key in fieldsFoldingCount }
                        )
                        entryChanged = entryChanged || migrated.changed
                        entries[key] = migrated.element
                    }
                    key == "count" && fieldsFoldingCount.isNotEmpty() -> {
                        entryChanged = true
                    }
                    else -> entries[key] = value
                }
            }
            changed = changed || entryChanged
            if (entryChanged) JsonObject(entries) else entry
        }
        return JsonElementMigration(JsonArray(values), changed)
    }

    private fun canFoldLegacyItemStackCount(element: JsonElement): Boolean =
        when (element) {
            is JsonPrimitive -> element.isString
            is JsonObject -> "count" !in element && ("item" in element || "id" in element)
            else -> false
        }

    private fun migrateRecipeItemStackFieldValue(element: JsonElement, count: JsonElement?): JsonElementMigration {
        val migrated = migrateRecipeResultValue(element)
        if (count == null || migrated.element !is JsonObject || "count" in migrated.element) {
            return migrated
        }
        val entries = linkedMapOf<String, JsonElement>()
        for ((key, value) in migrated.element) {
            entries[key] = value
        }
        entries["count"] = count
        return JsonElementMigration(JsonObject(entries), changed = true)
    }

    private fun shouldMigrateRecipeItemStackField(
        type: String?,
        fieldName: String,
        recipeCodecHints: RecipeDataCodecHints
    ): Boolean =
        (fieldName == "result" && type?.startsWith("minecraft:") == true) ||
            (type != null && fieldName in recipeCodecHints.itemStackFields(type))

    private fun migrateRecipeResultValue(element: JsonElement): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = migrateRecipeResultValue(child)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                val hasId = "id" in element
                if (!element.containsKey("item") || hasId) {
                    return JsonElementMigration(element, changed = false)
                }
                val entries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    if (key == "item") {
                        entries["id"] = value
                    } else {
                        entries[key] = value
                    }
                }
                JsonElementMigration(JsonObject(entries), changed = true)
            }
            is JsonPrimitive -> {
                if (!element.isString) return JsonElementMigration(element, changed = false)
                val entries = linkedMapOf<String, JsonElement>()
                entries["id"] = element
                JsonElementMigration(JsonObject(entries), changed = true)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun migrateRecipeCompoundTagFields(
        content: String,
        recipeCodecHints: RecipeDataCodecHints
    ): String {
        val root = parseResourceJson(content) ?: return content
        val result = migrateRecipeCompoundTagFields(root, currentRecipeType = null, recipeCodecHints)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun migrateRecipeCompoundTagFields(
        element: JsonElement,
        currentRecipeType: String?,
        recipeCodecHints: RecipeDataCodecHints
    ): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = migrateRecipeCompoundTagFields(child, currentRecipeType, recipeCodecHints)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val objectType = (element["type"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                val recipeType = objectType ?: currentRecipeType
                val entries = linkedMapOf<String, JsonElement>()
                val compoundFields = recipeCodecHints.compoundTagFields(recipeType)
                for ((key, value) in element) {
                    val result = if (key in compoundFields) {
                        migrateSnbtCompoundTagValue(value)
                    } else {
                        migrateRecipeCompoundTagFields(value, recipeType, recipeCodecHints)
                    }
                    changed = changed || result.changed
                    entries[key] = result.element
                }
                JsonElementMigration(JsonObject(entries), changed)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun migrateSnbtCompoundTagValue(element: JsonElement): JsonElementMigration {
        val primitive = element as? JsonPrimitive ?: return JsonElementMigration(element, changed = false)
        if (!primitive.isString) return JsonElementMigration(element, changed = false)
        val compound = parseSnbtCompoundJson(primitive.content) ?: return JsonElementMigration(element, changed = false)
        return JsonElementMigration(compound, changed = true)
    }

    private fun migratePartialNbtIngredients(content: String): String {
        val root = parseResourceJson(content) ?: return content
        val result = migratePartialNbtIngredients(root, currentKey = null, arrayMayBeIngredient = false)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun migratePartialNbtIngredients(
        element: JsonElement,
        currentKey: String?,
        arrayMayBeIngredient: Boolean
    ): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val childMayBeIngredient = arrayMayBeIngredient || currentKey in INGREDIENT_LIST_KEYS
                val values = element.map { child ->
                    val result = migratePartialNbtIngredients(child, currentKey = null, arrayMayBeIngredient = childMayBeIngredient)
                    changed = changed || result.changed
                    result.element
                }
                val migratedArray = JsonArray(values)
                if (arrayMayBeIngredient && values.any { it.isNeoForgeCustomIngredient() }) {
                    val compound = linkedMapOf<String, JsonElement>()
                    compound["type"] = JsonPrimitive("neoforge:compound")
                    compound["children"] = migratedArray
                    JsonElementMigration(JsonObject(compound), changed = true)
                } else {
                    JsonElementMigration(migratedArray, changed)
                }
            }
            is JsonObject -> {
                migratePartialNbtIngredientObject(element)?.let {
                    return JsonElementMigration(it, changed = true)
                }

                var changed = false
                val entries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = migratePartialNbtIngredients(value, currentKey = key, arrayMayBeIngredient = false)
                    entries[key] = result.element
                    changed = changed || result.changed
                }
                JsonElementMigration(JsonObject(entries), changed)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun migratePartialNbtIngredientObject(element: JsonObject): JsonObject? {
        val type = (element["type"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?: return null
        if (type !in setOf("forge:partial_nbt", "neoforge:partial_nbt", "forge:nbt", "neoforge:nbt")) return null

        val item = (element["item"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?: return null
        val components = when (val rawNbt = element["nbt"]) {
            is JsonPrimitive -> rawNbt.takeIf { it.isString }?.content?.let(::partialNbtToComponents)
            is JsonObject -> partialNbtObjectToComponents(rawNbt)
            else -> null
        } ?: return null
        if (components.isEmpty()) return null

        val migrated = linkedMapOf<String, JsonElement>()
        migrated["type"] = JsonPrimitive("neoforge:components")
        migrated["components"] = components
        migrated["items"] = JsonPrimitive(item)
        return JsonObject(migrated)
    }

    private fun partialNbtObjectToComponents(nbt: JsonObject): JsonObject? {
        if (nbt.isEmpty()) return null
        val components = linkedMapOf<String, JsonElement>()
        val customData = linkedMapOf<String, JsonElement>()
        for ((key, value) in nbt) {
            when (key) {
                "Damage" -> {
                    val damage = (value as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: continue
                    if (damage >= 0) components["minecraft:damage"] = JsonPrimitive(damage)
                }
                "Potion" -> {
                    val potion = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                    components["minecraft:potion_contents"] = JsonObject(mapOf("potion" to JsonPrimitive(potion)))
                }
                else -> customData[key] = value
            }
        }
        if (customData.isNotEmpty()) {
            components["minecraft:custom_data"] = JsonObject(customData)
        }
        return JsonObject(components)
    }

    private fun parseSnbtCompoundJson(value: String): JsonObject? {
        val trimmed = value.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        val body = trimmed.substring(1, trimmed.length - 1).trim()
        if (body.isEmpty()) return JsonObject(emptyMap())

        val entries = linkedMapOf<String, JsonElement>()
        for (entry in splitTopLevelSnbtEntries(body)) {
            val colon = findTopLevelSnbtColon(entry)
            if (colon <= 0) return null
            val key = unquoteSnbtString(entry.substring(0, colon).trim())
            val element = parseSnbtJsonElement(entry.substring(colon + 1).trim()) ?: return null
            entries[key] = element
        }
        return JsonObject(entries)
    }

    private fun parseSnbtJsonElement(value: String): JsonElement? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return parseSnbtCompoundJson(trimmed)
        }
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            return parseSnbtArrayJson(trimmed)
        }
        if (trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"') {
            return JsonPrimitive(unquoteSnbtString(trimmed))
        }
        return parseSnbtNumberPrimitive(trimmed)
            ?: when (trimmed.lowercase()) {
                "true" -> JsonPrimitive(true)
                "false" -> JsonPrimitive(false)
                else -> JsonPrimitive(trimmed)
            }
    }

    private fun parseSnbtArrayJson(value: String): JsonArray? {
        val trimmed = value.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return null
        val body = trimmed.substring(1, trimmed.length - 1).trim()
        val arrayBody = if (body.length > 2 && body[1] == ';' && body[0] in charArrayOf('B', 'b', 'I', 'i', 'L', 'l')) {
            body.substring(2).trim()
        } else {
            body
        }
        if (arrayBody.isEmpty()) return JsonArray(emptyList())

        val values = splitTopLevelSnbtEntries(arrayBody).map { entry ->
            parseSnbtJsonElement(entry) ?: return null
        }
        return JsonArray(values)
    }

    private fun findTopLevelSnbtColon(value: String): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (index in value.indices) {
            val char = value[index]
            if (escaped) {
                escaped = false
                continue
            }
            when {
                char == '\\' && inString -> escaped = true
                char == '"' -> inString = !inString
                !inString && (char == '{' || char == '[') -> depth++
                !inString && (char == '}' || char == ']') -> depth--
                !inString && depth == 0 && char == ':' -> return index
            }
        }
        return -1
    }

    private fun partialNbtToComponents(nbt: String): JsonObject? {
        val trimmed = nbt.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null

        val body = trimmed.substring(1, trimmed.length - 1).trim()
        if (body.isEmpty()) return JsonObject(emptyMap())

        val components = linkedMapOf<String, JsonElement>()
        val customData = linkedMapOf<String, JsonElement>()
        for (entry in splitTopLevelSnbtEntries(body)) {
            val colon = findTopLevelSnbtColon(entry)
            if (colon <= 0) continue
            val key = entry.substring(0, colon).trim().trim('"')
            val value = entry.substring(colon + 1).trim()
            when (key) {
                "Damage" -> {
                    val damage = parseSnbtInt(value) ?: continue
                    components["minecraft:damage"] = JsonPrimitive(damage)
                }
                "Potion" -> {
                    components["minecraft:potion_contents"] = JsonObject(mapOf(
                        "potion" to JsonPrimitive(unquoteSnbtString(value))
                    ))
                }
                else -> {
                    customData[key] = parseSnbtJsonPrimitive(value)
                }
            }
        }
        if (customData.isNotEmpty()) {
            components["minecraft:custom_data"] = JsonObject(customData)
        }
        return JsonObject(components)
    }

    private fun splitTopLevelSnbtEntries(body: String): List<String> {
        val entries = mutableListOf<String>()
        var start = 0
        var depth = 0
        var inString = false
        var escaped = false
        for (index in body.indices) {
            val char = body[index]
            if (escaped) {
                escaped = false
                continue
            }
            when {
                char == '\\' && inString -> escaped = true
                char == '"' -> inString = !inString
                !inString && (char == '{' || char == '[') -> depth++
                !inString && (char == '}' || char == ']') -> depth--
                !inString && depth == 0 && char == ',' -> {
                    entries.add(body.substring(start, index).trim())
                    start = index + 1
                }
            }
        }
        entries.add(body.substring(start).trim())
        return entries.filter { it.isNotEmpty() }
    }

    private fun parseSnbtInt(value: String): Int? =
        value.trim().trimEnd('b', 'B', 's', 'S', 'l', 'L').toIntOrNull()

    private fun parseSnbtNumberPrimitive(value: String): JsonPrimitive? {
        val normalized = value.trim()
        if (normalized.isEmpty()) return null
        val suffix = normalized.last()
        val unsigned = when (suffix) {
            'b', 'B', 's', 'S', 'l', 'L', 'f', 'F', 'd', 'D' -> normalized.dropLast(1)
            else -> normalized
        }
        return when {
            suffix in charArrayOf('f', 'F', 'd', 'D') ||
                unsigned.contains('.') ||
                unsigned.indexOf('e', ignoreCase = true) >= 0 ->
                unsigned.toDoubleOrNull()?.let { JsonPrimitive(it) }
            suffix in charArrayOf('l', 'L') ->
                unsigned.toLongOrNull()?.let { JsonPrimitive(it) }
            else ->
                unsigned.toIntOrNull()?.let { JsonPrimitive(it) }
                    ?: unsigned.toLongOrNull()?.let { JsonPrimitive(it) }
        }
    }

    private fun parseSnbtJsonPrimitive(value: String): JsonElement {
        val normalized = value.trim()
        parseSnbtNumberPrimitive(normalized)?.let { return it }
        return when (normalized.lowercase()) {
            "true" -> JsonPrimitive(true)
            "false" -> JsonPrimitive(false)
            else -> JsonPrimitive(unquoteSnbtString(normalized))
        }
    }

    private fun unquoteSnbtString(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"') {
            trimmed.substring(1, trimmed.length - 1).replace("\\\"", "\"")
        } else {
            trimmed
        }
    }

    private fun JsonElement.isNeoForgeCustomIngredient(): Boolean {
        val objectValue = this as? JsonObject ?: return false
        val ingredientType = ((objectValue["type"] ?: objectValue["neoforge:ingredient_type"]) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?: return false
        return ingredientType.startsWith("neoforge:")
    }

    private fun migrateUncraftingRecipeInputWrappers(content: String): String {
        val root = parseResourceJson(content) as? JsonObject ?: return content
        val type = (root["type"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
        if (type?.endsWith(":uncrafting") != true) return content

        var changed = false
        var pendingInputCount: JsonElement? = null
        val entries = linkedMapOf<String, JsonElement>()
        for ((key, value) in root) {
            when (key) {
                "input" -> {
                    val input = value as? JsonObject
                    val ingredient = input?.get("ingredient")
                    if (ingredient != null) {
                        entries["input"] = unwrapIngredientWrapper(ingredient)
                        pendingInputCount = input["count"]
                        changed = true
                    } else {
                        entries[key] = value
                    }
                    if (pendingInputCount != null) {
                        entries["input_count"] = pendingInputCount!!
                    }
                }
                "key" -> {
                    val keyObject = value as? JsonObject
                    if (keyObject == null) {
                        entries[key] = value
                    } else {
                        val migratedKey = linkedMapOf<String, JsonElement>()
                        for ((symbol, ingredient) in keyObject) {
                            val simplified = unwrapIngredientWrapper(ingredient)
                            migratedKey[symbol] = simplified
                            changed = changed || simplified != ingredient
                        }
                        entries[key] = JsonObject(migratedKey)
                    }
                }
                else -> entries[key] = value
            }
        }
        if (!changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), JsonObject(entries)) + "\n"
    }

    private fun unwrapIngredientWrapper(element: JsonElement): JsonElement {
        val objectValue = element as? JsonObject ?: return element
        val nested = objectValue["ingredient"]
        if (nested != null && objectValue.keys.all { it == "ingredient" }) {
            return unwrapIngredientWrapper(nested)
        }
        return element
    }

    private fun findPostRenameAdvancementOrGlmCollision(
        element: JsonElement,
        isAdvancement: Boolean,
        depth: Int = 0
    ): String? {
        return when (element) {
            is JsonObject -> {
                if (!isAdvancement && depth == 0) {
                    if (element.containsKey("neoforge:conditions") && element.containsKey("conditions")) {
                        return "duplicate key 'conditions' after global loot modifier rename"
                    }
                    return null
                }
                if (isAdvancement && depth > 0 && element.containsKey("neoforge:conditions") && element.containsKey("conditions")) {
                    return "duplicate key 'conditions' after advancement condition rename"
                }
                for (value in element.values) {
                    findPostRenameAdvancementOrGlmCollision(value, isAdvancement, depth + 1)?.let { return it }
                }
                null
            }
            is JsonArray -> {
                for (child in element) {
                    findPostRenameAdvancementOrGlmCollision(child, isAdvancement, depth + 1)?.let { return it }
                }
                null
            }
            else -> null
        }
    }

    private fun migrateGlobalLootModifierJson(content: String): String {
        val root = parseResourceJson(content) as? JsonObject ?: return content
        if (!root.containsKey("type")) return content

        if (root.containsKey("neoforge:conditions") && root.containsKey("conditions")) {
            throw IllegalStateException(
                "Resource migration refused [res-json-post-rename-duplicate-key]: duplicate key 'conditions' after global loot modifier rename"
            )
        }
        val conditions = root["neoforge:conditions"] ?: root["conditions"] ?: return content
        val migratedConditions = migrateGlobalLootConditions(conditions)
        val hadNeoForgeConditions = root.containsKey("neoforge:conditions")
        if (!hadNeoForgeConditions && !migratedConditions.changed) return content

        val entries = linkedMapOf<String, JsonElement>()
        var wroteConditions = false
        for ((key, value) in root) {
            when (key) {
                "neoforge:conditions" -> {
                    if (!wroteConditions) {
                        entries["conditions"] = migratedConditions.element
                        wroteConditions = true
                    }
                }
                "conditions" -> {
                    entries["conditions"] = migratedConditions.element
                    wroteConditions = true
                }
                else -> entries[key] = value
            }
        }
        if (!wroteConditions) {
            entries["conditions"] = migratedConditions.element
        }

        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), JsonObject(entries)) + "\n"
    }

    private fun migrateGlobalLootConditions(element: JsonElement): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = migrateGlobalLootConditions(child)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val entries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = migrateGlobalLootConditions(value)
                    if (key == "condition") {
                        val condition = normalizeGlobalLootConditionType(result.element)
                        entries[key] = condition
                        changed = changed || result.changed || condition != result.element
                    } else {
                        entries[key] = result.element
                        changed = changed || result.changed
                    }
                }
                JsonElementMigration(JsonObject(entries), changed)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun normalizeGlobalLootConditionType(element: JsonElement): JsonElement {
        val value = (element as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?: return element
        val normalized = if (":" in value) value else "minecraft:$value"
        return JsonPrimitive(
            when (normalized) {
                "minecraft:alternative" -> "minecraft:any_of"
                else -> normalized
            }
        )
    }

    private fun normalizeTagReferenceNamespaces(content: String): String {
        val root = parseResourceJson(content) ?: return content
        val result = normalizeTagReferenceNamespaces(root, currentKey = null)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun normalizeTagReferenceNamespaces(element: JsonElement, currentKey: String?): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = normalizeTagReferenceNamespaces(child, currentKey)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val type = (element["type"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                val entries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val childKey = if (key == "name" && type == "minecraft:tag") "tag" else key
                    val result = normalizeTagReferenceNamespaces(value, childKey)
                    changed = changed || result.changed
                    entries[key] = result.element
                }
                JsonElementMigration(JsonObject(entries), changed)
            }
            is JsonPrimitive -> {
                if (!element.isString) return JsonElementMigration(element, changed = false)
                val value = element.content
                val normalized = normalizeTagReferenceString(currentKey, value)
                if (normalized == value) {
                    JsonElementMigration(element, changed = false)
                } else {
                    JsonElementMigration(JsonPrimitive(normalized), changed = true)
                }
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun normalizeTagReferenceString(currentKey: String?, value: String): String =
        normalizeLegacyTagReference(currentKey, value)

    private fun renameLegacyResourceIds(content: String): String {
        if (RESOURCE_ID_RENAMES_121.keys.none { content.contains("\"$it\"") }) return content
        val root = parseResourceJson(content) ?: return content
        val result = renameLegacyResourceIds(root)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun renameLegacyResourceIds(element: JsonElement): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = renameLegacyResourceIds(child)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val entries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = renameLegacyResourceIds(value)
                    changed = changed || result.changed
                    entries[key] = result.element
                }
                JsonElementMigration(JsonObject(entries), changed)
            }
            is JsonPrimitive -> {
                if (!element.isString) return JsonElementMigration(element, changed = false)
                val renamed = RESOURCE_ID_RENAMES_121[element.content] ?: return JsonElementMigration(element, changed = false)
                JsonElementMigration(JsonPrimitive(renamed), changed = true)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun migrateAdvancementConditionKeys(content: String): String {
        val root = parseResourceJson(content) ?: return content
        val result = migrateAdvancementConditionKeys(root, depth = 0)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun migrateAdvancementConditionKeys(element: JsonElement, depth: Int): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = migrateAdvancementConditionKeys(child, depth + 1)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val entries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = migrateAdvancementConditionKeys(value, depth + 1)
                    val migratedKey = if (key == "neoforge:conditions" && depth > 0) {
                        changed = true
                        "conditions"
                    } else {
                        key
                    }
                    if (migratedKey in entries) {
                        throw IllegalStateException(
                            "Resource migration refused [res-json-post-rename-duplicate-key]: duplicate key '$migratedKey' after advancement condition rename"
                        )
                    }
                    entries[migratedKey] = result.element
                    changed = changed || result.changed
                }
                JsonElementMigration(JsonObject(entries), changed)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun unwrapSingleConditionalAdvancement(content: String): String {
        val root = parseResourceJson(content) as? JsonObject ?: return content
        val advancements = root["advancements"] as? JsonArray ?: return content
        if (advancements.size != 1) return content

        val conditionalEntry = advancements.single() as? JsonObject ?: return content
        val advancement = conditionalEntry["advancement"] as? JsonObject ?: return content
        val conditions = conditionalEntry["neoforge:conditions"] ?: conditionalEntry["conditions"]

        val unwrapped = linkedMapOf<String, JsonElement>()
        if (conditions != null) {
            unwrapped["neoforge:conditions"] = conditions
        }
        for ((key, value) in advancement) {
            if ((key == "neoforge:conditions" || key == "conditions") && conditions != null) continue
            unwrapped[key] = value
        }
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), JsonObject(unwrapped)) + "\n"
    }

    private fun unwrapSingleConditionalRecipe(content: String): String {
        val root = parseResourceJson(content) as? JsonObject ?: return content
        val type = (root["type"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
        if (type != "neoforge:conditional") return content

        val recipes = root["recipes"] as? JsonArray ?: return content
        if (recipes.size != 1) return content

        val conditionalEntry = recipes.single() as? JsonObject ?: return content
        val recipe = conditionalEntry["recipe"] as? JsonObject ?: return content
        val conditions = conditionalEntry["neoforge:conditions"] ?: conditionalEntry["conditions"]

        val unwrapped = linkedMapOf<String, JsonElement>()
        if (conditions != null) {
            unwrapped["neoforge:conditions"] = conditions
        }
        for ((key, value) in recipe) {
            if (key == "neoforge:conditions" && conditions != null) continue
            unwrapped[key] = value
        }
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), JsonObject(unwrapped)) + "\n"
    }

    private fun migrateLootTableEntryNames(content: String): String {
        val root = parseResourceJson(content) ?: return content
        val result = migrateLootTableEntryNames(root)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun migrateLootTableEntryNames(element: JsonElement): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = migrateLootTableEntryNames(child)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val migratedEntries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = migrateLootTableEntryNames(value)
                    changed = changed || result.changed
                    migratedEntries[key] = result.element
                }

                val type = (migratedEntries["type"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                if (type != "minecraft:loot_table" ||
                    "name" !in migratedEntries ||
                    "value" in migratedEntries
                ) {
                    return JsonElementMigration(JsonObject(migratedEntries), changed)
                }

                val rewritten = linkedMapOf<String, JsonElement>()
                for ((key, value) in migratedEntries) {
                    rewritten[if (key == "name") "value" else key] = value
                }
                JsonElementMigration(JsonObject(rewritten), changed = true)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun migrateRandomChanceWithLootingConditions(content: String): String {
        val root = parseResourceJson(content) ?: return content
        val result = migrateRandomChanceWithLootingConditions(root)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun migrateRandomChanceWithLootingConditions(element: JsonElement): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = migrateRandomChanceWithLootingConditions(child)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val migratedEntries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = migrateRandomChanceWithLootingConditions(value)
                    changed = changed || result.changed
                    migratedEntries[key] = result.element
                }

                val condition = (migratedEntries["condition"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                if (condition != "minecraft:random_chance_with_looting") {
                    return JsonElementMigration(JsonObject(migratedEntries), changed)
                }

                val chance = jsonNumber(migratedEntries["chance"]) ?: return JsonElementMigration(JsonObject(migratedEntries), changed)
                val multiplier = jsonNumber(migratedEntries["looting_multiplier"]) ?: 0.0
                val enchantedChance = JsonObject(linkedMapOf(
                    "type" to JsonPrimitive("minecraft:linear"),
                    "base" to JsonPrimitive(chance + multiplier),
                    "per_level_above_first" to JsonPrimitive(multiplier)
                ))

                val rewritten = linkedMapOf<String, JsonElement>()
                for ((key, value) in migratedEntries) {
                    when (key) {
                        "condition" -> {
                            rewritten["condition"] = JsonPrimitive("minecraft:random_chance_with_enchanted_bonus")
                            rewritten["enchanted_chance"] = enchantedChance
                            rewritten["enchantment"] = JsonPrimitive("minecraft:looting")
                            rewritten["unenchanted_chance"] = JsonPrimitive(chance)
                        }
                        "chance", "looting_multiplier" -> Unit
                        else -> rewritten[key] = value
                    }
                }
                JsonElementMigration(JsonObject(rewritten), changed = true)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun jsonNumber(element: JsonElement?): Double? =
        (element as? JsonPrimitive)?.content?.toDoubleOrNull()

    private fun migrateLootTableFunctionNames(content: String): String {
        val root = parseResourceJson(content) ?: return content
        val result = migrateLootTableFunctionNames(root)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun migrateLootTableFunctionNames(element: JsonElement): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = migrateLootTableFunctionNames(child)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val migratedEntries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = migrateLootTableFunctionNames(value)
                    changed = changed || result.changed
                    migratedEntries[key] = result.element
                }

                val functionValue = (migratedEntries["function"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                if (functionValue != "minecraft:looting_enchant") {
                    return JsonElementMigration(JsonObject(migratedEntries), changed)
                }

                val hasEnchantment = migratedEntries.containsKey("enchantment")
                val rewritten = linkedMapOf<String, JsonElement>()
                var insertedEnchantment = false
                for ((key, value) in migratedEntries) {
                    if (key == "function") {
                        rewritten[key] = JsonPrimitive("minecraft:enchanted_count_increase")
                    } else {
                        rewritten[key] = value
                    }
                    if (key == "count" && !hasEnchantment) {
                        rewritten["enchantment"] = JsonPrimitive("minecraft:looting")
                        insertedEnchantment = true
                    }
                }
                if (!hasEnchantment && !insertedEnchantment) {
                    rewritten["enchantment"] = JsonPrimitive("minecraft:looting")
                }
                JsonElementMigration(JsonObject(rewritten), changed = true)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun flattenWorldgenProviderValueObjects(content: String): String {
        val root = parseResourceJson(content) ?: return content
        val result = flattenWorldgenProviderValueObjects(root)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun flattenNoStructurePlacementModifiers(content: String): String {
        val root = parseResourceJson(content) ?: return content
        val result = flattenNoStructurePlacementModifiers(root)
        if (!result.changed) return content
        return RESOURCE_JSON.encodeToString(JsonElement.serializer(), result.element) + "\n"
    }

    private fun parseResourceJson(content: String): JsonElement? =
        try {
            RESOURCE_JSON.parseToJsonElement(content)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun flattenWorldgenProviderValueObjects(element: JsonElement): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = flattenWorldgenProviderValueObjects(child)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val migratedEntries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = flattenWorldgenProviderValueObjects(value)
                    changed = changed || result.changed
                    migratedEntries[key] = result.element
                }

                val type = (migratedEntries["type"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                val valueObject = migratedEntries["value"] as? JsonObject
                if (type != null &&
                    isFlattenableWorldgenValueProviderType(type) &&
                    valueObject != null &&
                    hasInclusiveBounds(valueObject) &&
                    valueObject.keys.none { migratedEntries.containsKey(it) }
                ) {
                    val flattened = linkedMapOf<String, JsonElement>()
                    for ((key, value) in migratedEntries) {
                        if (key == "value") {
                            for ((valueKey, valueValue) in valueObject) {
                                flattened[valueKey] = valueValue
                            }
                        } else {
                            flattened[key] = value
                        }
                    }
                    JsonElementMigration(JsonObject(flattened), true)
                } else {
                    JsonElementMigration(JsonObject(migratedEntries), changed)
                }
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun isFlattenableWorldgenValueProviderType(type: String): Boolean {
        val vanillaType = type.removePrefix("minecraft:")
        return vanillaType in FLATTENABLE_WORLDGEN_VALUE_PROVIDER_TYPES
    }

    private fun hasInclusiveBounds(valueObject: JsonObject): Boolean =
        "min_inclusive" in valueObject || "max_inclusive" in valueObject

    private fun flattenNoStructurePlacementModifiers(element: JsonElement): JsonElementMigration {
        return when (element) {
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val result = flattenNoStructurePlacementModifiers(child)
                    changed = changed || result.changed
                    result.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            is JsonObject -> {
                var changed = false
                val migratedEntries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    val result = flattenNoStructurePlacementModifiers(value)
                    changed = changed || result.changed
                    migratedEntries[key] = result.element
                }

                val type = (migratedEntries["type"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                if (type?.endsWith(":no_structure") != true) {
                    return JsonElementMigration(JsonObject(migratedEntries), changed)
                }

                val valueObject = migratedEntries["value"] as? JsonObject
                val flattened = linkedMapOf<String, JsonElement>()
                for ((key, value) in migratedEntries) {
                    if (key == "value" && valueObject != null) {
                        for ((valueKey, valueValue) in valueObject) {
                            flattened.putIfAbsent(valueKey, valueValue)
                        }
                    } else if (key != "value") {
                        flattened[key] = value
                    }
                }
                if ("occupies_vegetation" !in flattened) {
                    flattened["occupies_vegetation"] = JsonPrimitive(false)
                }
                if ("structures_allowed" !in flattened) {
                    flattened["structures_allowed"] = JsonArray(emptyList())
                }
                JsonElementMigration(JsonObject(flattened), changed || valueObject != null ||
                    "occupies_vegetation" !in migratedEntries ||
                    "structures_allowed" !in migratedEntries)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private data class RecipeDataCodecHints(
        val itemStackFieldsByType: Map<String, Set<String>> = emptyMap(),
        val itemStackListEntryFieldsByType: Map<String, Map<String, Set<String>>> = emptyMap(),
        val compoundTagFieldsByType: Map<String, Set<String>> = emptyMap()
    ) {
        val hasCompoundTagFields: Boolean
            get() = compoundTagFieldsByType.isNotEmpty()

        fun itemStackFields(type: String?): Set<String> =
            if (type == null) emptySet() else itemStackFieldsByType[type].orEmpty()

        fun itemStackListEntryFields(type: String?, listFieldName: String): Set<String> =
            if (type == null) emptySet() else itemStackListEntryFieldsByType[type]?.get(listFieldName).orEmpty()

        fun compoundTagFields(type: String?): Set<String> =
            if (type == null) emptySet() else compoundTagFieldsByType[type].orEmpty()

        operator fun plus(other: RecipeDataCodecHints): RecipeDataCodecHints =
            RecipeDataCodecHints(
                itemStackFieldsByType =
                    (itemStackFieldsByType.keys + other.itemStackFieldsByType.keys).associateWith { key ->
                        itemStackFieldsByType[key].orEmpty() + other.itemStackFieldsByType[key].orEmpty()
                    },
                itemStackListEntryFieldsByType =
                    (itemStackListEntryFieldsByType.keys + other.itemStackListEntryFieldsByType.keys).associateWith { type ->
                        val left = itemStackListEntryFieldsByType[type].orEmpty()
                        val right = other.itemStackListEntryFieldsByType[type].orEmpty()
                        (left.keys + right.keys).associateWith { field ->
                            left[field].orEmpty() + right[field].orEmpty()
                        }
                    },
                compoundTagFieldsByType =
                    (compoundTagFieldsByType.keys + other.compoundTagFieldsByType.keys).associateWith { key ->
                        compoundTagFieldsByType[key].orEmpty() + other.compoundTagFieldsByType[key].orEmpty()
                    }
            )

        companion object {
            val EMPTY = RecipeDataCodecHints()
        }
    }

    private data class RecipeCodecFieldSet(
        val itemStackFields: Set<String> = emptySet(),
        val itemStackFieldsByListField: Map<String, Set<String>> = emptyMap(),
        val compoundTagFields: Set<String> = emptySet()
    ) {
        val isEmpty: Boolean
            get() = itemStackFields.isEmpty() && itemStackFieldsByListField.isEmpty() && compoundTagFields.isEmpty()

        operator fun plus(other: RecipeCodecFieldSet): RecipeCodecFieldSet =
            RecipeCodecFieldSet(
                itemStackFields = itemStackFields + other.itemStackFields,
                itemStackFieldsByListField =
                    (itemStackFieldsByListField.keys + other.itemStackFieldsByListField.keys).associateWith { key ->
                        itemStackFieldsByListField[key].orEmpty() + other.itemStackFieldsByListField[key].orEmpty()
                    },
                compoundTagFields = compoundTagFields + other.compoundTagFields
            )

        companion object {
            val EMPTY = RecipeCodecFieldSet()
        }
    }

    private data class JavaSourceInfo(
        val file: Path,
        val content: String,
        val code: String,
        val executableCode: String,
        val packageName: String,
        val simpleName: String,
        val fqName: String,
        val imports: Map<String, String>,
        val wildcardImports: Set<String>
    )

    private data class JavaDeclaredType(
        val name: String,
        val isPublic: Boolean
    )

    private data class JavaSourceIndex(
        val sources: List<JavaSourceInfo>
    ) {
        val byFqName: Map<String, JavaSourceInfo> = sources.associateBy { it.fqName }
    }

    private data class JsonElementMigration(val element: JsonElement, val changed: Boolean)

    private fun transformAssetJsonFiles(
        assetsDir: Path,
        projectDir: Path,
        resourceRoots: List<Path>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
        Files.walk(assetsDir).use { stream ->
            stream.filter { it.toString().endsWith(".json") }
                .sorted()
                .forEach { file ->
                    val normalized = file.toAbsolutePath().normalize()
                    if (Files.isSymbolicLink(normalized)) {
                        errors.add("Resource migration refused: symbolic link inside assets directory $normalized")
                        return@forEach
                    }
                    if (!Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)) return@forEach
                    val pathBlockers = mutableListOf<String>()
                    validateAncestorChain(normalized, lexicalProjectRoot, canonicalProjectRoot, normalized.toString(), pathBlockers)
                    if (pathBlockers.isNotEmpty()) {
                        errors.addAll(pathBlockers)
                        return@forEach
                    }
                    try {
                        val content = normalized.readText()
                        var newContent = content
                        val applied = mutableListOf<Pair<String, String>>()
                        val textureRewrites = mutableListOf<Pair<String, String>>()
                        for ((from, to) in MODEL_EXTENSION_RENAMES_121) {
                            if (newContent.contains(from)) {
                                newContent = newContent.replace(from, to)
                                applied.add(from to to)
                            }
                        }
                        val resourceIdContent = renameLegacyResourceIds(newContent)
                        val resourceIdsChanged = resourceIdContent != newContent
                        if (resourceIdsChanged) {
                            newContent = resourceIdContent
                        }
                        val textureReferenceContent = migrateModelTextureReferencesThatPointToModels(
                            file = normalized,
                            assetsDir = assetsDir,
                            resourceRoots = resourceRoots,
                            content = newContent,
                            rewrites = textureRewrites
                        )
                        val textureReferencesChanged = textureReferenceContent != newContent
                        if (textureReferencesChanged) {
                            newContent = textureReferenceContent
                        }
                        if (newContent != content) {
                            if (!dryRun) {
                                writeOwnedResourceText(normalized, newContent, lexicalProjectRoot, canonicalProjectRoot)
                            }
                            if (applied.isNotEmpty()) {
                                changes.add(Change(
                                    file = normalized, line = 0,
                                    description = "Model extension namespace: Forge -> NeoForge",
                                    before = applied.joinToString(", ") { it.first },
                                    after = applied.joinToString(", ") { it.second },
                                    confidence = Confidence.HIGH,
                                    ruleId = "res-model-extension-neoforge-namespace"
                                ))
                            }
                            if (resourceIdsChanged) {
                                changes.add(Change(
                                    file = normalized, line = 0,
                                    description = "Legacy vanilla asset resource ids -> 1.21.1 ids",
                                    before = "minecraft:block/grass",
                                    after = "minecraft:block/short_grass",
                                    confidence = Confidence.HIGH,
                                    ruleId = "res-legacy-resource-id-renames-121"
                                ))
                            }
                            if (textureReferencesChanged) {
                                changes.add(Change(
                                    file = normalized, line = 0,
                                    description = "Resolve model texture references that point to model files",
                                    before = textureRewrites.joinToString(", ") { it.first },
                                    after = textureRewrites.joinToString(", ") { it.second },
                                    confidence = Confidence.HIGH,
                                    ruleId = "res-model-texture-reference-model-target"
                                ))
                            }
                        }
                    } catch (e: Exception) {
                        errors.add("Failed to transform asset ${normalized.fileName}: ${e.message}")
                    }
                }
        }
    }

    private fun migrateModelTextureReferencesThatPointToModels(
        file: Path,
        assetsDir: Path,
        resourceRoots: List<Path>,
        content: String,
        rewrites: MutableList<Pair<String, String>>
    ): String {
        val normalizedPath = file.toString().replace('\\', '/')
        if (!normalizedPath.contains("/models/") || !content.contains("\"textures\"")) return content
        val namespace = assetNamespaceForFile(assetsDir, file) ?: return content
        val root = parseResourceJson(content) ?: return content
        val migration = migrateModelTextureReferences(root, namespace, resourceRoots, rewrites)
        return if (migration.changed) {
            RESOURCE_JSON.encodeToString(JsonElement.serializer(), migration.element) + "\n"
        } else {
            content
        }
    }

    private fun migrateModelTextureReferences(
        element: JsonElement,
        defaultNamespace: String,
        resourceRoots: List<Path>,
        rewrites: MutableList<Pair<String, String>>
    ): JsonElementMigration {
        return when (element) {
            is JsonObject -> {
                var changed = false
                val entries = linkedMapOf<String, JsonElement>()
                for ((key, value) in element) {
                    if (key == "textures" && value is JsonObject) {
                        val textureEntries = linkedMapOf<String, JsonElement>()
                        var textureChanged = false
                        for ((textureKey, textureValue) in value) {
                            val primitive = textureValue as? JsonPrimitive
                            val reference = primitive
                                ?.takeIf { it.isString }
                                ?.content
                            val replacement = reference
                                ?.takeUnless { it.startsWith("#") }
                                ?.let {
                                    resolveTextureReferenceThatTargetsModel(
                                        reference = it,
                                        defaultNamespace = defaultNamespace,
                                        textureKey = textureKey,
                                        resourceRoots = resourceRoots,
                                        visitedModels = linkedSetOf()
                                    )
                                }
                            if (replacement != null && replacement != reference) {
                                textureEntries[textureKey] = JsonPrimitive(replacement)
                                rewrites.add(reference to replacement)
                                textureChanged = true
                            } else {
                                textureEntries[textureKey] = textureValue
                            }
                        }
                        entries[key] = if (textureChanged) JsonObject(textureEntries) else value
                        changed = changed || textureChanged
                    } else {
                        val child = migrateModelTextureReferences(value, defaultNamespace, resourceRoots, rewrites)
                        entries[key] = child.element
                        changed = changed || child.changed
                    }
                }
                JsonElementMigration(JsonObject(entries), changed)
            }
            is JsonArray -> {
                var changed = false
                val values = element.map { child ->
                    val migrated = migrateModelTextureReferences(child, defaultNamespace, resourceRoots, rewrites)
                    changed = changed || migrated.changed
                    migrated.element
                }
                JsonElementMigration(JsonArray(values), changed)
            }
            else -> JsonElementMigration(element, changed = false)
        }
    }

    private fun resolveTextureReferenceThatTargetsModel(
        reference: String,
        defaultNamespace: String,
        textureKey: String,
        resourceRoots: List<Path>,
        visitedModels: MutableSet<String>
    ): String? {
        val ref = parseResourceReference(reference, defaultNamespace) ?: return null
        if (resourceExists(resourceRoots, ref.namespace, "textures/${ref.path}.png")) return null
        val modelFile = findResourceFile(resourceRoots, ref.namespace, "models/${ref.path}.json") ?: return null
        val modelId = "${ref.namespace}:${ref.path}"
        if (!visitedModels.add(modelId)) return null
        val model = parseResourceJson(modelFile.readText()) as? JsonObject ?: return null
        val textureValue = resolvedModelTextureValue(model["textures"] as? JsonObject, textureKey) ?: return null
        val textureRef = parseResourceReference(textureValue, ref.namespace) ?: return null
        if (resourceExists(resourceRoots, textureRef.namespace, "textures/${textureRef.path}.png") ||
            textureRef.namespace == "minecraft"
        ) {
            return "${textureRef.namespace}:${textureRef.path}"
        }
        return resolveTextureReferenceThatTargetsModel(
            reference = textureValue,
            defaultNamespace = ref.namespace,
            textureKey = textureKey,
            resourceRoots = resourceRoots,
            visitedModels = visitedModels
        )
    }

    private fun resolvedModelTextureValue(textures: JsonObject?, preferredKey: String): String? {
        if (textures == null) return null
        val candidateKeys = (listOf(preferredKey, "layer0", "particle") + textures.keys).distinct()
        for (key in candidateKeys) {
            val value = resolveTextureAlias(textures, key, linkedSetOf())
            if (value != null) return value
        }
        return null
    }

    private fun resolveTextureAlias(textures: JsonObject, key: String, visitedKeys: MutableSet<String>): String? {
        if (!visitedKeys.add(key)) return null
        val value = (textures[key] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?: return null
        return if (value.startsWith("#")) {
            resolveTextureAlias(textures, value.removePrefix("#"), visitedKeys)
        } else {
            value
        }
    }

    private fun assetNamespaceForFile(assetsDir: Path, file: Path): String? {
        val relative = assetsDir.relativize(file)
        return if (relative.nameCount > 0) relative.getName(0).toString() else null
    }

    private data class ResourceReference(val namespace: String, val path: String)

    private fun parseResourceReference(value: String, defaultNamespace: String): ResourceReference? {
        if (value.isBlank() || value.startsWith("#")) return null
        val parts = value.split(':', limit = 2)
        val namespace = if (parts.size == 2) parts[0] else defaultNamespace
        val path = if (parts.size == 2) parts[1] else parts[0]
        if (namespace.isBlank() || path.isBlank()) return null
        if (path.contains("..") || path.startsWith("/") || path.endsWith("/")) return null
        return ResourceReference(namespace, path)
    }

    private fun resourceExists(resourceRoots: List<Path>, namespace: String, relativePath: String): Boolean =
        findResourceFile(resourceRoots, namespace, relativePath) != null

    private fun findResourceFile(resourceRoots: List<Path>, namespace: String, relativePath: String): Path? =
        resourceRoots
            .asSequence()
            .map { it.resolve("assets").resolve(namespace).resolve(relativePath) }
            .firstOrNull { it.exists() }

    private fun fillMissingSoundSubtitleTranslations(
        projectDir: Path,
        assetsDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        try {
            val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
            val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
            Files.list(assetsDir).use { namespaces ->
                namespaces
                    .filter { !Files.isSymbolicLink(it) && Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                    .sorted()
                    .forEach { namespaceDir ->
                        val soundsFile = namespaceDir.resolve("sounds.json")
                        if (!Files.isRegularFile(soundsFile, LinkOption.NOFOLLOW_LINKS)) return@forEach

                        val subtitles = soundSubtitleKeys(soundsFile)
                        if (subtitles.isEmpty()) return@forEach

                        val langFile = namespaceDir.resolve("lang/en_us.json")
                        val existing = if (Files.isRegularFile(langFile, LinkOption.NOFOLLOW_LINKS)) {
                            parseResourceJson(langFile.readText()) as? JsonObject ?: return@forEach
                        } else if (Files.exists(langFile, LinkOption.NOFOLLOW_LINKS)) {
                            errors.add("Resource migration refused: non-regular or symlink lang file $langFile")
                            return@forEach
                        } else {
                            JsonObject(emptyMap())
                        }

                        val entries = linkedMapOf<String, JsonElement>()
                        for ((key, value) in existing) {
                            entries[key] = value
                        }

                        val missing = subtitles.filter { it !in entries }.sorted()
                        if (missing.isEmpty()) return@forEach

                        for (subtitle in missing) {
                            entries[subtitle] = JsonPrimitive(humanizeSubtitleKey(subtitle))
                        }

                        if (!dryRun) {
                            writeOwnedResourceText(
                                langFile,
                                RESOURCE_JSON.encodeToString(JsonElement.serializer(), JsonObject(entries)) + "\n",
                                lexicalProjectRoot,
                                canonicalProjectRoot,
                                createParents = true
                            )
                        }
                        changes.add(Change(
                            file = langFile,
                            line = 0,
                            description = "Add missing sound subtitle translations",
                            before = "(missing subtitle keys)",
                            after = missing.joinToString(", "),
                            confidence = Confidence.HIGH,
                            ruleId = "res-sound-subtitle-lang"
                        ))
                    }
            }
        } catch (e: Exception) {
            errors.add("Failed to fill sound subtitle translations: ${e.message}")
        }
    }

    private fun soundSubtitleKeys(soundsFile: Path): Set<String> {
        val root = parseResourceJson(soundsFile.readText()) as? JsonObject ?: return emptySet()
        return root.values
            .mapNotNull { sound ->
                (sound as? JsonObject)
                    ?.get("subtitle")
                    ?.jsonPrimitive
                    ?.takeIf { it.isString }
                    ?.content
            }
            .toSet()
    }

    private fun humanizeSubtitleKey(key: String): String {
        val tail = key.substringAfterLast('.').substringAfterLast(':').ifBlank { key }
        return tail
            .split('_', '-')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                part.replaceFirstChar { char ->
                    if (char.isLowerCase()) char.titlecase() else char.toString()
                }
            }
            .ifBlank { key }
    }

    private fun generateMissingItemModels(
        projectDir: Path,
        resourceDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        try {
            val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
            val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
            val itemRegistrations = detectRegisteredItems(projectDir)
            if (itemRegistrations.isEmpty()) return

            val assetsRoot = resourceDir.resolve("assets")
            if (!Files.isDirectory(assetsRoot, LinkOption.NOFOLLOW_LINKS)) return
            val resourceRoots = findResourceDirs(projectDir)

            Files.list(assetsRoot).use { namespaces ->
                namespaces
                    .filter { !Files.isSymbolicLink(it) && Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                    .sorted()
                    .forEach { namespaceDir ->
                        val modId = namespaceDir.fileName.toString()
                        val modelDir = namespaceDir.resolve("models/item")
                        val textureDir = namespaceDir.resolve("textures/item")
                        if (!Files.isDirectory(textureDir, LinkOption.NOFOLLOW_LINKS)) return@forEach

                        for (item in itemRegistrations) {
                            if (!isSafeResourcePathSegmentSequence(modId, item.id)) {
                                errors.add("Resource migration refused [res-create-missing-item-model]: unsafe path segments in item '${modId}:${item.id}'")
                                continue
                            }
                            val modelFile = modelDir.resolve("${item.id}.json")
                            val modelRelativePath = "assets/$modId/models/item/${item.id}.json"
                            if (resourceRoots.any { Files.exists(it.resolve(modelRelativePath), LinkOption.NOFOLLOW_LINKS) }) continue

                            val texture = when {
                                Files.isRegularFile(textureDir.resolve("${item.id}.png"), LinkOption.NOFOLLOW_LINKS) -> item.id
                                else -> null
                            } ?: continue

                            if (!dryRun) {
                                writeOwnedResourceText(
                                    modelFile,
                                    itemModelJson(modId, texture),
                                    lexicalProjectRoot,
                                    canonicalProjectRoot,
                                    createParents = true
                                )
                            }
                            changes.add(Change(
                                file = modelFile,
                                line = 0,
                                description = "Create missing item model for registered item '${item.id}'",
                                before = "(missing model)",
                                after = modelRelativePath,
                                confidence = Confidence.HIGH,
                                ruleId = "res-create-missing-item-model"
                            ))
                        }
                    }
            }
        } catch (e: Exception) {
            errors.add("Failed to generate missing item models: ${e.message}")
        }
    }

    private fun detectRegisteredItems(projectDir: Path): List<RegisteredItem> {
        val srcDir = projectDir.resolve("src/main/java")
        if (!srcDir.exists()) return emptyList()

        val items = linkedMapOf<String, RegisteredItem>()
        val registerPattern = Regex("""ITEMS\.register\(\s*"([^"]+)"\s*,\s*\(\)\s*->\s*new\s+([\w$.]+)""")
        Files.walk(srcDir).use { sources ->
            sources
                .filter { Files.isRegularFile(it) && it.toString().endsWith(".java") }
                .forEach { file ->
                    val source = file.readText()
                    val code = maskJavaComments(source)
                    val executableCode = maskJavaCommentsAndLiterals(source)
                    registerPattern.findAll(code)
                        .filter { match ->
                            val executableSegment = executableCode.substring(match.range.first, match.range.last + 1)
                            executableSegment.contains("ITEMS.register(") &&
                                executableSegment.contains("new")
                        }
                        .forEach { match ->
                            val id = match.groupValues[1]
                            items.putIfAbsent(id, RegisteredItem(id))
                        }
                }
        }
        return items.values.toList()
    }

    private fun itemModelJson(modId: String, texture: String): String = """
{
  "parent": "minecraft:item/generated",
  "textures": {
    "layer0": "$modId:item/$texture"
  }
}
""".trimIndent() + "\n"

    private data class RegisteredItem(val id: String)

    private data class NitrogenFuelSpriteSpec(
        val namespace: String,
        val menuTexturePath: String,
        val spriteStem: String
    )

    private fun generateLegacyNitrogenFuelSprites(
        projectDir: Path,
        resourceDirs: List<Path>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        try {
            val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
            val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
            val specs = collectNitrogenFuelSpriteSpecs(projectDir, errors)
            if (specs.isEmpty()) return

            val assetRoots = resourceDirs
                .map { it.resolve("assets") }
                .filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
            if (assetRoots.isEmpty()) return

            specs.forEach { spec ->
                val sourceAssetsDir = assetRoots.firstOrNull { assetsDir ->
                    Files.isRegularFile(assetsDir.resolve(spec.namespace).resolve(spec.menuTexturePath), LinkOption.NOFOLLOW_LINKS)
                }
                if (sourceAssetsDir == null) {
                    errors.add(
                        "Cannot generate Nitrogen fuel sprites for namespace '${spec.namespace}': " +
                            "legacy texture is missing from all resource roots at ${spec.menuTexturePath}"
                    )
                    return@forEach
                }

                val sourceTexture = sourceAssetsDir.resolve(spec.namespace).resolve(spec.menuTexturePath)

                val iconTarget = sourceAssetsDir
                    .resolve(spec.namespace)
                    .resolve("textures/gui/sprites/modporter/nitrogen_fuel_${spec.spriteStem}_icon.png")
                val backgroundTarget = sourceAssetsDir
                    .resolve(spec.namespace)
                    .resolve("textures/gui/sprites/modporter/nitrogen_fuel_${spec.spriteStem}_background.png")

                cropNitrogenFuelSprite(
                    sourceTexture,
                    iconTarget,
                    x = 176,
                    y = 0,
                    width = 14,
                    height = 14,
                    changes = changes,
                    description = "Generate Nitrogen fuel icon sprite from legacy menu texture",
                    ruleId = "res-nitrogen-fuel-icon-sprite",
                    lexicalProjectRoot = lexicalProjectRoot,
                    canonicalProjectRoot = canonicalProjectRoot,
                    dryRun = dryRun
                )
                cropNitrogenFuelSprite(
                    sourceTexture,
                    backgroundTarget,
                    x = 56,
                    y = 35,
                    width = 14,
                    height = 14,
                    changes = changes,
                    description = "Generate Nitrogen fuel background sprite from legacy menu texture",
                    ruleId = "res-nitrogen-fuel-background-sprite",
                    lexicalProjectRoot = lexicalProjectRoot,
                    canonicalProjectRoot = canonicalProjectRoot,
                    dryRun = dryRun
                )
            }
        } catch (e: Exception) {
            errors.add("Failed to generate Nitrogen fuel sprites: ${e.message}")
        }
    }

    private fun collectNitrogenFuelSpriteSpecs(
        projectDir: Path,
        errors: MutableList<String>
    ): Set<NitrogenFuelSpriteSpec> {
        val sourceRoots = listOf(
            projectDir.resolve("src/main/java"),
            projectDir.resolve("src/generated/java")
        ).filter { it.exists() }
        if (sourceRoots.isEmpty()) return emptySet()

        val javaSources = sourceRoots.flatMap { root ->
            Files.walk(root).use { files ->
                files
                    .filter { Files.isRegularFile(it) && it.extension == "java" }
                    .toList()
            }
        }
        if (javaSources.isEmpty()) return emptySet()

        val sourceTexts = javaSources.associateWith { readJavaSourceText(it) }
        val commentMaskedSources = sourceTexts.mapValues { (_, source) -> maskJavaComments(source) }
        val executableMaskedSources = sourceTexts.mapValues { (_, source) -> maskJavaCommentsAndLiterals(source) }
        val stringConstants = collectJavaStringConstants(commentMaskedSources.values)
        val specs = linkedSetOf<NitrogenFuelSpriteSpec>()
        val resourceLocationExpression =
            """(?:new\s+ResourceLocation|ResourceLocation\.fromNamespaceAndPath|net\.minecraft\.resources\.ResourceLocation\.fromNamespaceAndPath)"""
        val texturePattern = Regex(
            """\bResourceLocation\s+[A-Za-z_$][\w$]*\s*=\s*$resourceLocationExpression\s*\(\s*([^,\r\n]+?)\s*,\s*"textures/gui/menu/([^"]+?)\.png"\s*\)\s*;"""
        )

        for ((javaFile, source) in commentMaskedSources) {
            if (!containsNitrogenFuelCategoryApiUse(source)) {
                continue
            }
            val executableSource = executableMaskedSources.getValue(javaFile)
            val packageName = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")
                .find(source)
                ?.groupValues
                ?.get(1)
                .orEmpty()
            for (match in texturePattern.findAll(source)) {
                val executableSegment = executableSource.substring(match.range.first, match.range.last + 1)
                if (!executableSegment.contains("ResourceLocation") ||
                    (!executableSegment.contains("fromNamespaceAndPath") &&
                        !executableSegment.contains("new ResourceLocation"))
                ) {
                    continue
                }
                val namespaceExpression = match.groupValues[1].trim()
                val namespace = resolveJavaStringExpression(
                    namespaceExpression,
                    stringConstants,
                    source,
                    match.range.first,
                    packageName
                )
                if (namespace == null) {
                    errors.add(
                        "Cannot resolve Nitrogen fuel texture namespace expression '$namespaceExpression' " +
                            "for textures/gui/menu/${match.groupValues[2]}.png"
                    )
                    continue
                }
                val textureTail = match.groupValues[2]
                val spriteStem = textureTail
                    .substringAfterLast('/')
                    .replace(Regex("""[^A-Za-z0-9_]+"""), "_")
                    .trim('_')
                if (spriteStem.isBlank()) {
                    errors.add(
                        "Cannot derive Nitrogen fuel sprite name from legacy texture path " +
                            "textures/gui/menu/$textureTail.png"
                    )
                    continue
                }
                specs += NitrogenFuelSpriteSpec(
                    namespace = namespace,
                    menuTexturePath = "textures/gui/menu/$textureTail.png",
                    spriteStem = spriteStem
                )
            }
        }
        return specs
    }

    private fun containsNitrogenFuelCategoryApiUse(source: String): Boolean {
        val code = maskJavaCommentsAndLiterals(source)
        return containsNitrogenFuelCategoryApiUse(code, "jei") ||
            containsNitrogenFuelCategoryApiUse(code, "rei")
    }

    private fun containsNitrogenFuelCategoryApiUse(code: String, integration: String): Boolean {
        val fqType =
            """com\.aetherteam\.nitrogen\.integration\.${Regex.escape(integration)}\.categories\.fuel\.AbstractFuelCategory"""
        val hasImport = Regex("""(?m)^\s*import\s+$fqType\s*;""").containsMatchIn(code)
        val simpleTypeUse = Regex("""\bextends\s+AbstractFuelCategory\b|\bnew\s+AbstractFuelCategory\s*\(""")
            .containsMatchIn(code)
        val qualifiedTypeUse = Regex("""\bextends\s+$fqType\b|\bnew\s+$fqType\s*\(""")
            .containsMatchIn(code)
        return qualifiedTypeUse || (hasImport && simpleTypeUse)
    }

    private fun collectJavaStringConstants(sources: Iterable<String>): Map<String, String> {
        val constants = linkedMapOf<String, String>()
        val packagePattern = Regex("""(?m)^package\s+([\w.]+)\s*;""")
        val constantPattern = Regex(
            """\b(?:public|protected|private)?\s*static\s+final\s+String\s+([A-Za-z_$][\w$]*)\s*=\s*"([^"]+)""""
        )
        sources.forEach { rawSource ->
            val source = maskJavaComments(rawSource)
            val executableSource = maskJavaCommentsAndLiterals(rawSource)
            val packageName = packagePattern.find(source)?.groupValues?.get(1).orEmpty()
            constantPattern.findAll(source)
                .filter { match ->
                    val executableSegment = executableSource.substring(match.range.first, match.range.last + 1)
                    executableSegment.contains("static") &&
                        executableSegment.contains("final") &&
                        executableSegment.contains("String") &&
                        executableSegment.contains("=")
                }
                .forEach { match ->
                    val name = match.groupValues[1]
                    val value = match.groupValues[2]
                    val className = javaTypeNameContainingOffset(source, match.range.first)
                    if (className != null) {
                        constants["$className.$name"] = value
                        if (packageName.isNotBlank()) {
                            constants["$packageName.$className.$name"] = value
                        }
                    }
                }
        }
        return constants
    }

    private fun resolveJavaStringExpression(
        expression: String,
        constants: Map<String, String>,
        source: String,
        offset: Int,
        packageName: String
    ): String? {
        val trimmed = expression.trim()
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.trim('"')
        }
        if (trimmed.contains('.')) {
            return constants[trimmed]
        }
        val owner = javaTypeNameContainingOffset(source, offset) ?: return null
        return constants["$owner.$trimmed"]
            ?: packageName.takeIf { it.isNotBlank() }?.let { constants["$it.$owner.$trimmed"] }
    }

    private fun maskJavaComments(source: String): String {
        val chars = source.toCharArray()
        var index = 0
        while (index < chars.size) {
            when {
                index + 1 < chars.size && chars[index] == '/' && chars[index + 1] == '/' -> {
                    chars[index] = ' '
                    chars[index + 1] = ' '
                    index += 2
                    while (index < chars.size && chars[index] != '\n' && chars[index] != '\r') {
                        chars[index++] = ' '
                    }
                }
                index + 1 < chars.size && chars[index] == '/' && chars[index + 1] == '*' -> {
                    chars[index] = ' '
                    chars[index + 1] = ' '
                    index += 2
                    while (index + 1 < chars.size && !(chars[index] == '*' && chars[index + 1] == '/')) {
                        if (chars[index] != '\n' && chars[index] != '\r') chars[index] = ' '
                        index++
                    }
                    if (index + 1 < chars.size) {
                        chars[index] = ' '
                        chars[index + 1] = ' '
                        index += 2
                    }
                }
                else -> index++
            }
        }
        return String(chars)
    }

    private fun maskJavaCommentsAndLiterals(source: String): String {
        val chars = maskJavaComments(source).toCharArray()
        var index = 0
        while (index < chars.size) {
            if (index + 2 < chars.size && chars[index] == '"' && chars[index + 1] == '"' && chars[index + 2] == '"') {
                chars[index] = ' '
                chars[index + 1] = ' '
                chars[index + 2] = ' '
                index += 3
                while (index + 2 < chars.size && !(chars[index] == '"' && chars[index + 1] == '"' && chars[index + 2] == '"')) {
                    if (chars[index] != '\n' && chars[index] != '\r') chars[index] = ' '
                    index++
                }
                if (index + 2 < chars.size) {
                    chars[index] = ' '
                    chars[index + 1] = ' '
                    chars[index + 2] = ' '
                    index += 3
                }
            } else if (chars[index] == '"' || chars[index] == '\'') {
                val quote = chars[index]
                chars[index++] = ' '
                var escaped = false
                while (index < chars.size) {
                    val current = chars[index]
                    if (current != '\n' && current != '\r') chars[index] = ' '
                    index++
                    if (escaped) {
                        escaped = false
                    } else if (current == '\\') {
                        escaped = true
                    } else if (current == quote) {
                        break
                    }
                }
            } else {
                index++
            }
        }
        return String(chars)
    }

    private fun cropNitrogenFuelSprite(
        sourceTexture: Path,
        target: Path,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        changes: MutableList<Change>,
        description: String,
        ruleId: String,
        lexicalProjectRoot: Path,
        canonicalProjectRoot: Path?,
        dryRun: Boolean
    ) {
        val sourceImage = ImageIO.read(sourceTexture.toFile())
            ?: error("Cannot read legacy Nitrogen fuel texture: $sourceTexture")
        if (sourceImage.width < x + width || sourceImage.height < y + height) {
            error("Legacy Nitrogen fuel texture is too small for required crop $x,$y ${width}x$height: $sourceTexture")
        }

        val targetImage = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = targetImage.createGraphics()
        try {
            graphics.drawImage(sourceImage, 0, 0, width, height, x, y, x + width, y + height, null)
        } finally {
            graphics.dispose()
        }

        val existed = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        if (!dryRun) {
            writeOwnedResourcePng(target, targetImage, lexicalProjectRoot, canonicalProjectRoot, createParents = true)
        }
        changes.add(Change(
            file = target,
            line = 0,
            description = description,
            before = if (existed) target.toString() else "(missing sprite)",
            after = "${sourceTexture.fileName}:$x,$y ${width}x$height",
            confidence = Confidence.HIGH,
            ruleId = ruleId
        ))
    }

    private fun normalizeItemTextureMipDimensions(
        projectDir: Path,
        assetsDir: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
        dryRun: Boolean
    ) {
        try {
            val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
            val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
            Files.walk(assetsDir).use { stream ->
                stream
                    .filter { !Files.isSymbolicLink(it) && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().replace('\\', '/').contains("/textures/item/") }
                    .filter { it.fileName.toString().endsWith(".png", ignoreCase = true) }
                    .sorted()
                    .forEach { file ->
                        val image = ImageIO.read(file.toFile()) ?: return@forEach
                        val targetWidth = nextMultipleOf16(image.width)
                        val targetHeight = nextMultipleOf16(image.height)
                        if (targetWidth == image.width && targetHeight == image.height) return@forEach

                        val resized = BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB)
                        val graphics = resized.createGraphics()
                        try {
                            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                            graphics.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY)
                            graphics.drawImage(image, 0, 0, targetWidth, targetHeight, null)
                        } finally {
                            graphics.dispose()
                        }
                        if (!dryRun) {
                            writeOwnedResourcePng(file, resized, lexicalProjectRoot, canonicalProjectRoot)
                        }
                        changes.add(Change(
                            file = file,
                            line = 0,
                            description = "Resize item texture to a 16x mipmap-compatible dimension",
                            before = "${image.width}x${image.height}",
                            after = "${targetWidth}x${targetHeight}",
                            confidence = Confidence.HIGH,
                            ruleId = "res-item-texture-mip-dimensions"
                        ))
                    }
            }
        } catch (e: Exception) {
            errors.add("Failed to normalize item texture mip dimensions: ${e.message}")
        }
    }

    private fun nextMultipleOf16(value: Int): Int =
        if (value <= 0) 16 else ((value + 15) / 16) * 16

    private fun normalizeCommonTagNamespaces(content: String): String =
        COMMON_TAG_NAMESPACE_PATTERN.replace(content) { match ->
            "${match.groupValues[1]}c:${match.groupValues[2]}"
        }

    private fun detectCodeAwardedAdvancements(projectDir: Path): Map<String, Set<String>> {
        val sourceDirs = listOf(
            projectDir.resolve("src/main/java"),
            projectDir.resolve("src/main/kotlin")
        ).filter { it.exists() }
        if (sourceDirs.isEmpty()) return emptyMap()

        val result = linkedMapOf<String, MutableSet<String>>()
        val constantPattern = Regex("""static\s+final\s+String\s+(\w+)\s*=\s*"([^"]+)"""")
        val callPattern = Regex("""tryAwardAdvancement\s*\(\s*[^,]+,\s*([^,]+),\s*"([^"]+)"""")

        for (sourceDir in sourceDirs) {
            Files.walk(sourceDir)
                .filter { Files.isRegularFile(it) && (it.toString().endsWith(".java") || it.toString().endsWith(".kt")) }
                .forEach { file ->
                    val content = readJavaSourceText(file)
                    val code = maskJavaComments(content)
                    val executableCode = maskJavaCommentsAndLiterals(content)
                    val packageName = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")
                        .find(code)
                        ?.groupValues
                        ?.get(1)
                        .orEmpty()
                    val constants = linkedMapOf<String, String>()
                    constantPattern.findAll(code)
                        .filter { match ->
                            val executableSegment = executableCode.substring(match.range.first, match.range.last + 1)
                            executableSegment.contains("static") &&
                                executableSegment.contains("final") &&
                                executableSegment.contains("String") &&
                                executableSegment.contains("=")
                        }
                        .forEach { match ->
                            val name = match.groupValues[1]
                            val value = match.groupValues[2]
                            val className = javaTypeNameContainingOffset(code, match.range.first)
                            if (className != null) {
                                constants["$className.$name"] = value
                                if (packageName.isNotBlank()) {
                                    constants["$packageName.$className.$name"] = value
                                }
                            }
                        }

                    callPattern.findAll(code)
                        .filter { match ->
                            executableCode
                                .substring(match.range.first, match.range.last + 1)
                                .contains("tryAwardAdvancement")
                        }
                        .forEach { match ->
                            val rawId = match.groupValues[1].trim()
                            val advancementId = when {
                                rawId.startsWith("\"") && rawId.endsWith("\"") -> rawId.trim('"')
                                rawId.contains(".") -> constants[rawId]
                                else -> javaTypeNameContainingOffset(code, match.range.first)?.let { owner ->
                                    constants["$owner.$rawId"]
                                        ?: if (packageName.isNotBlank()) constants["$packageName.$owner.$rawId"] else null
                                }
                            } ?: return@forEach
                            val criterion = match.groupValues[2]
                            result.getOrPut(advancementId) { linkedSetOf() }.add(criterion)
                        }
                }
        }

        return result.mapValues { it.value.toSet() }
    }

    private fun advancementIdFromPath(dataDir: Path, file: Path): String {
        val relative = dataDir.relativize(file).toString().replace('\\', '/')
        val parts = relative.split('/')
        if (parts.size >= 3 && parts[1] == "advancement") {
            val name = parts.drop(2).joinToString("/").removeSuffix(".json")
            return "${parts[0]}:$name"
        }
        return file.fileName.toString().removeSuffix(".json")
    }

    private fun updatePackFormat(file: Path, projectDir: Path) {
        val lexicalProjectRoot = projectDir.toAbsolutePath().normalize()
        val canonicalProjectRoot = runCatching { lexicalProjectRoot.toRealPath() }.getOrNull()
        var content = file.readText()
        // Data pack format = 48, resource pack format = 34 for MC 1.21.1
        // Use 48 as primary (higher value) with supported_formats range
        content = content.replace(
            Regex(""""pack_format"\s*:\s*\d+"""),
            "\"pack_format\": ${targetProfile.dataPackFormat}"
        )
        // Add supported_formats range if not already present
        if (!content.contains("supported_formats")) {
            content = content.replace(
                "\"pack_format\": ${targetProfile.dataPackFormat}",
                "\"pack_format\": ${targetProfile.dataPackFormat}, \"supported_formats\": " +
                    "{\"min_inclusive\": ${targetProfile.resourcePackFormat}, \"max_inclusive\": ${targetProfile.dataPackFormat}}"
            )
        }
        writeOwnedResourceText(file, content, lexicalProjectRoot, canonicalProjectRoot)
    }
}
